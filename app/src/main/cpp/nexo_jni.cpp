#include <android/bitmap.h>
#include <android/log.h>
#include <jni.h>

#include <atomic>
#include <cstdint>
#include <memory>
#include <mutex>
#include <unordered_map>

#include "model_registry.hpp"
#include "photo_filters.hpp"
#include "photo_parallel.hpp"
#include "video_engine.hpp"

#define NEXO_TAG "Nexo4KNative"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, NEXO_TAG, __VA_ARGS__)

namespace {

std::atomic<bool> gCancelRequested{false};
std::mutex gRequestMutex;
int64_t gNextRequestId = 1;
std::unordered_map<int64_t, std::shared_ptr<std::atomic<bool>>> gRequestFlags;

std::shared_ptr<std::atomic<bool>> lookupRequestFlag(jlong handle) {
    if (handle <= 0) return nullptr;
    std::lock_guard<std::mutex> lock(gRequestMutex);
    auto it = gRequestFlags.find(static_cast<int64_t>(handle));
    return it != gRequestFlags.end() ? it->second : nullptr;
}

struct BitmapLockGuard {
    JNIEnv* env = nullptr;
    jobject bitmap = nullptr;
    void* pixels = nullptr;
    AndroidBitmapInfo info{};
    bool locked = false;

    ~BitmapLockGuard() {
        if (locked && env && bitmap) {
            AndroidBitmap_unlockPixels(env, bitmap);
        }
    }

    nexo::ErrorCode lock(JNIEnv* e, jobject bmp) {
        env = e;
        bitmap = bmp;
        if (!bitmap) return nexo::ErrorCode::kInvalidBitmap;
        if (AndroidBitmap_getInfo(env, bitmap, &info) < 0) {
            return nexo::ErrorCode::kInvalidBitmap;
        }
        if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) {
            return nexo::ErrorCode::kUnsupportedFormat;
        }
        if (info.width == 0 || info.height == 0) {
            return nexo::ErrorCode::kInvalidBitmap;
        }
        if (AndroidBitmap_lockPixels(env, bitmap, &pixels) < 0 || !pixels) {
            return nexo::ErrorCode::kInvalidBitmap;
        }
        locked = true;
        return nexo::ErrorCode::kOk;
    }
};

nexo::ContentType toContentType(jint v) noexcept {
    switch (v) {
        case 1: return nexo::ContentType::kLandscape;
        case 2: return nexo::ContentType::kPortrait;
        case 3: return nexo::ContentType::kAnime;
        default: return nexo::ContentType::kAuto;
    }
}

nexo::EnhancementLevel toLevel(jint v) noexcept {
    switch (v) {
        case 0: return nexo::EnhancementLevel::kNatural;
        case 2: return nexo::EnhancementLevel::kRecreate;
        default: return nexo::EnhancementLevel::kEnhanced;
    }
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeCreateRequest(
    JNIEnv* /* env */,
    jobject /* thiz */) {
    std::lock_guard<std::mutex> lock(gRequestMutex);
    const int64_t id = gNextRequestId++;
    gRequestFlags.emplace(id, std::make_shared<std::atomic<bool>>(false));
    return static_cast<jlong>(id);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeCancelRequest(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle) {
    if (handle <= 0) {
        gCancelRequested.store(true, std::memory_order_relaxed);
        return;
    }
    if (auto flag = lookupRequestFlag(handle)) {
        flag->store(true, std::memory_order_relaxed);
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeIsRequestCancelled(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle) {
    if (handle <= 0) {
        return gCancelRequested.load(std::memory_order_relaxed) ? JNI_TRUE : JNI_FALSE;
    }
    auto flag = lookupRequestFlag(handle);
    return (flag && flag->load(std::memory_order_relaxed)) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeDestroyRequest(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jlong handle) {
    if (handle <= 0) return;
    std::lock_guard<std::mutex> lock(gRequestMutex);
    gRequestFlags.erase(static_cast<int64_t>(handle));
}

extern "C" JNIEXPORT void JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeCancel(
    JNIEnv* /* env */,
    jobject /* thiz */) {
    gCancelRequested.store(true, std::memory_order_relaxed);
    std::lock_guard<std::mutex> lock(gRequestMutex);
    for (auto& [_, flag] : gRequestFlags) {
        flag->store(true, std::memory_order_relaxed);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeSetWorkerLimit(
    JNIEnv* /* env */,
    jobject /* thiz */,
    jint maxWorkers) {
    nexo::setWorkerLimit(static_cast<int32_t>(maxWorkers));
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeHasNeon(
    JNIEnv* /* env */,
    jobject /* thiz */) {
#if defined(__ARM_NEON) || defined(__ARM_NEON__)
    return JNI_TRUE;
#else
    return JNI_FALSE;
#endif
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeHasVulkanLoader(
    JNIEnv* /* env */,
    jobject /* thiz */) {
    return nexo::probeVulkanLoader() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativePrepareModelCache(
    JNIEnv* env,
    jobject /* thiz */,
    jstring modelsRootDir,
    jstring packId,
    jboolean useGpu) {
    if (!modelsRootDir || !packId) return JNI_FALSE;
    const char* rootChars = env->GetStringUTFChars(modelsRootDir, nullptr);
    const char* packChars = env->GetStringUTFChars(packId, nullptr);
    bool ok = false;
    if (rootChars && packChars) {
        ok = nexo::prepareCachedModel(rootChars, packChars, useGpu == JNI_TRUE);
    }
    if (rootChars) env->ReleaseStringUTFChars(modelsRootDir, rootChars);
    if (packChars) env->ReleaseStringUTFChars(packId, packChars);
    return ok ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeIsModelCached(
    JNIEnv* env,
    jobject /* thiz */,
    jstring packId) {
    if (!packId) return JNI_FALSE;
    const char* packChars = env->GetStringUTFChars(packId, nullptr);
    bool cached = false;
    if (packChars) {
        cached = nexo::isModelCached(packChars);
        env->ReleaseStringUTFChars(packId, packChars);
    }
    return cached ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeReleaseModelCache(
    JNIEnv* /* env */,
    jobject /* thiz */) {
    nexo::releaseModelCache();
}

extern "C" JNIEXPORT jint JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeProcessBitmap(
    JNIEnv* env,
    jobject /* thiz */,
    jlong requestHandle,
    jobject srcBitmap,
    jobject dstBitmap,
    jint contentType,
    jint level,
    jfloat sharpness,
    jfloat denoise,
    jfloat hdrStrength,
    jfloat clarity,
    jfloat bloom,
    jfloat deband,
    jfloat vibrance,
    jint tileSize,
    jboolean previewMode,
    jobject progressListener) {
    try {
        if (requestHandle <= 0 && !previewMode) {
            gCancelRequested.store(false, std::memory_order_relaxed);
        }

        BitmapLockGuard srcGuard;
        nexo::ErrorCode ec = srcGuard.lock(env, srcBitmap);
        if (ec != nexo::ErrorCode::kOk) {
            LOGE("Failed to lock src bitmap: %d", static_cast<int>(ec));
            return static_cast<jint>(ec);
        }

        BitmapLockGuard dstGuard;
        ec = dstGuard.lock(env, dstBitmap);
        if (ec != nexo::ErrorCode::kOk) {
            LOGE("Failed to lock dst bitmap: %d", static_cast<int>(ec));
            return static_cast<jint>(ec);
        }

        jmethodID onProgressMethod = nullptr;
        if (progressListener != nullptr) {
            jclass cls = env->GetObjectClass(progressListener);
            if (cls != nullptr) {
                onProgressMethod = env->GetMethodID(cls, "onProgress", "(IIIIIFI)V");
                env->DeleteLocalRef(cls);
            }
            if (env->ExceptionCheck()) {
                env->ExceptionClear();
                onProgressMethod = nullptr;
            }
        }

        nexo::PhotoParams params{
            .contentType = toContentType(contentType),
            .level = toLevel(level),
            .sharpness = sharpness,
            .denoise = denoise,
            .hdrStrength = hdrStrength,
            .clarity = clarity,
            .bloom = bloom,
            .deband = deband,
            .vibrance = vibrance,
            .tileSize = tileSize,
            .previewMode = (previewMode == JNI_TRUE),
        };

        auto reqFlag = lookupRequestFlag(requestHandle);
        auto cancelCheck = [previewMode, reqFlag]() -> bool {
            if (reqFlag) {
                return reqFlag->load(std::memory_order_relaxed);
            }
            return (!previewMode) && gCancelRequested.load(std::memory_order_relaxed);
        };

        auto progressCb = [&](const nexo::ProgressEvent& ev) {
            if (!progressListener || !onProgressMethod) return;
            env->CallVoidMethod(
                progressListener,
                onProgressMethod,
                static_cast<jint>(ev.stage),
                static_cast<jint>(ev.stageIndex),
                static_cast<jint>(ev.stageCount),
                static_cast<jint>(ev.workDone),
                static_cast<jint>(ev.workTotal),
                static_cast<jfloat>(ev.overallProgress),
                static_cast<jint>(ev.etaSeconds));
            if (env->ExceptionCheck()) {
                env->ExceptionClear();
            }
        };

        ec = nexo::runPhotoPipeline(
            static_cast<const uint8_t*>(srcGuard.pixels),
            static_cast<int32_t>(srcGuard.info.width),
            static_cast<int32_t>(srcGuard.info.height),
            static_cast<int32_t>(srcGuard.info.stride),
            static_cast<uint8_t*>(dstGuard.pixels),
            static_cast<int32_t>(dstGuard.info.width),
            static_cast<int32_t>(dstGuard.info.height),
            static_cast<int32_t>(dstGuard.info.stride),
            params,
            cancelCheck,
            progressCb);

        return static_cast<jint>(ec);
    } catch (...) {
        LOGE("Unhandled native exception in nativeProcessBitmap");
        return static_cast<jint>(nexo::ErrorCode::kInternalError);
    }
}

extern "C" JNIEXPORT jlongArray JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeInspectModelPack(
    JNIEnv* env,
    jobject /* thiz */,
    jstring modelsRootDir,
    jstring packId) {
    jlong out[3] = {0L, 0L, 0L};
    try {
        if (modelsRootDir && packId) {
            const char* rootChars = env->GetStringUTFChars(modelsRootDir, nullptr);
            const char* packChars = env->GetStringUTFChars(packId, nullptr);
            if (rootChars && packChars) {
                const nexo::ModelDirStats st = nexo::inspectModelPack(rootChars, packChars);
                out[0] = static_cast<jlong>(st.fileCount);
                out[1] = static_cast<jlong>(st.totalBytes);
                out[2] = st.hasRequiredFiles ? 1L : 0L;
            }
            if (rootChars) env->ReleaseStringUTFChars(modelsRootDir, rootChars);
            if (packChars) env->ReleaseStringUTFChars(packId, packChars);
        }
    } catch (...) {
        LOGE("Unhandled native exception in nativeInspectModelPack");
    }
    jlongArray arr = env->NewLongArray(3);
    if (arr != nullptr) {
        env->SetLongArrayRegion(arr, 0, 3, out);
    }
    return arr;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativeVideoBridge_nativeEnhanceVideoFrame(
    JNIEnv* env,
    jobject /* thiz */,
    jobject srcBitmap,
    jobject dstBitmap,
    jboolean sharpenAndDeband,
    jboolean hdrBoost,
    jfloat sharpenStrength,
    jfloat hdrStrength,
    jfloat debandStrength) {
    try {
        BitmapLockGuard srcGuard;
        nexo::ErrorCode ec = srcGuard.lock(env, srcBitmap);
        if (ec != nexo::ErrorCode::kOk) return static_cast<jint>(ec);

        BitmapLockGuard dstGuard;
        ec = dstGuard.lock(env, dstBitmap);
        if (ec != nexo::ErrorCode::kOk) return static_cast<jint>(ec);

        if (srcGuard.info.width != dstGuard.info.width ||
            srcGuard.info.height != dstGuard.info.height ||
            srcGuard.info.stride != dstGuard.info.stride) {
            return static_cast<jint>(nexo::ErrorCode::kInvalidBitmap);
        }

        const nexo::VideoFrameParams params{
            .sharpenAndDeband = (sharpenAndDeband == JNI_TRUE),
            .hdrBoost = (hdrBoost == JNI_TRUE),
            .sharpenStrength = sharpenStrength,
            .hdrStrength = hdrStrength,
            .debandStrength = debandStrength,
        };

        ec = nexo::enhanceVideoFrameRgba(
            static_cast<const uint8_t*>(srcGuard.pixels),
            static_cast<uint8_t*>(dstGuard.pixels),
            static_cast<int32_t>(srcGuard.info.width),
            static_cast<int32_t>(srcGuard.info.height),
            static_cast<int32_t>(srcGuard.info.stride),
            params);
        return static_cast<jint>(ec);
    } catch (...) {
        LOGE("Unhandled native exception in nativeEnhanceVideoFrame");
        return static_cast<jint>(nexo::ErrorCode::kInternalError);
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativeVideoBridge_nativeInterpolateVideoFrame(
    JNIEnv* env,
    jobject /* thiz */,
    jobject prevBitmap,
    jobject currBitmap,
    jobject dstBitmap,
    jfloat alpha) {
    try {
        BitmapLockGuard prevGuard;
        nexo::ErrorCode ec = prevGuard.lock(env, prevBitmap);
        if (ec != nexo::ErrorCode::kOk) return static_cast<jint>(ec);

        BitmapLockGuard currGuard;
        ec = currGuard.lock(env, currBitmap);
        if (ec != nexo::ErrorCode::kOk) return static_cast<jint>(ec);

        BitmapLockGuard dstGuard;
        ec = dstGuard.lock(env, dstBitmap);
        if (ec != nexo::ErrorCode::kOk) return static_cast<jint>(ec);

        if (prevGuard.info.width != currGuard.info.width ||
            prevGuard.info.height != currGuard.info.height ||
            prevGuard.info.width != dstGuard.info.width ||
            prevGuard.info.height != dstGuard.info.height ||
            prevGuard.info.stride != currGuard.info.stride ||
            prevGuard.info.stride != dstGuard.info.stride) {
            return static_cast<jint>(nexo::ErrorCode::kInvalidBitmap);
        }

        ec = nexo::interpolateVideoFrameRgba(
            static_cast<const uint8_t*>(prevGuard.pixels),
            static_cast<const uint8_t*>(currGuard.pixels),
            static_cast<uint8_t*>(dstGuard.pixels),
            static_cast<int32_t>(prevGuard.info.width),
            static_cast<int32_t>(prevGuard.info.height),
            static_cast<int32_t>(prevGuard.info.stride),
            alpha);
        return static_cast<jint>(ec);
    } catch (...) {
        LOGE("Unhandled native exception in nativeInterpolateVideoFrame");
        return static_cast<jint>(nexo::ErrorCode::kInternalError);
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativeVideoBridge_nativeConvertBitmapToYuv420(
    JNIEnv* env,
    jobject /* thiz */,
    jobject srcBitmap,
    jbyteArray yuvOut,
    jboolean semiPlanar) {
    try {
        if (!yuvOut) return static_cast<jint>(nexo::ErrorCode::kInvalidBitmap);

        BitmapLockGuard srcGuard;
        nexo::ErrorCode ec = srcGuard.lock(env, srcBitmap);
        if (ec != nexo::ErrorCode::kOk) return static_cast<jint>(ec);

        const int32_t w = static_cast<int32_t>(srcGuard.info.width);
        const int32_t h = static_cast<int32_t>(srcGuard.info.height);
        const jlong needed = static_cast<jlong>(w) * static_cast<jlong>(h) * 3L / 2L;
        if (env->GetArrayLength(yuvOut) < needed) {
            return static_cast<jint>(nexo::ErrorCode::kInvalidBitmap);
        }

        jbyte* outPtr = env->GetByteArrayElements(yuvOut, nullptr);
        if (!outPtr) return static_cast<jint>(nexo::ErrorCode::kInternalError);

        ec = nexo::convertRgbaToYuv420(
            static_cast<const uint8_t*>(srcGuard.pixels),
            reinterpret_cast<uint8_t*>(outPtr),
            w,
            h,
            static_cast<int32_t>(srcGuard.info.stride),
            semiPlanar == JNI_TRUE);

        env->ReleaseByteArrayElements(yuvOut, outPtr, ec == nexo::ErrorCode::kOk ? 0 : JNI_ABORT);
        return static_cast<jint>(ec);
    } catch (...) {
        LOGE("Unhandled native exception in nativeConvertBitmapToYuv420");
        return static_cast<jint>(nexo::ErrorCode::kInternalError);
    }
}
