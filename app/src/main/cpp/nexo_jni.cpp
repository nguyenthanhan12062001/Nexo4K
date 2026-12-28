#include <android/bitmap.h>
#include <android/log.h>
#include <jni.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>

#include "face_engine.hpp"
#include "model_registry.hpp"
#include "photo_filters.hpp"
#include "photo_parallel.hpp"
#include "raw_decoder.hpp"
#include "rife_engine.hpp"
#include "sd_engine.hpp"
#include "sr_engine.hpp"
#include "video_engine.hpp"
#include "vk_post.hpp"

#define NEXO_TAG "Nexo4KNative"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, NEXO_TAG, __VA_ARGS__)

namespace {

std::atomic<bool> gCancelRequested{false};
std::mutex gRequestMutex;
int64_t gNextRequestId = 1;
std::unordered_map<int64_t, std::shared_ptr<std::atomic<bool>>> gRequestFlags;

std::mutex gLastBackendMutex;
std::string gLastBackendUsed = "AgX + OkLab NEON";

std::string jstringToStd(JNIEnv* env, jstring js) {
    if (!js) return {};
    const char* chars = env->GetStringUTFChars(js, nullptr);
    if (!chars) return {};
    std::string out(chars);
    env->ReleaseStringUTFChars(js, chars);
    return out;
}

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
    bool isF16 = false;

    ~BitmapLockGuard() {
        if (locked && env && bitmap) {
            AndroidBitmap_unlockPixels(env, bitmap);
        }
    }

    nexo::ErrorCode lock(JNIEnv* e, jobject bmp, bool allowF16 = false) {
        env = e;
        bitmap = bmp;
        isF16 = false;
        if (!bitmap) return nexo::ErrorCode::kInvalidBitmap;
        if (AndroidBitmap_getInfo(env, bitmap, &info) < 0) {
            return nexo::ErrorCode::kInvalidBitmap;
        }
#ifdef ANDROID_BITMAP_FORMAT_RGBA_F16
        if (info.format == ANDROID_BITMAP_FORMAT_RGBA_F16) {
            if (!allowF16) return nexo::ErrorCode::kUnsupportedFormat;
            isF16 = true;
        } else
#endif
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

jint executeProcessBitmap(
    JNIEnv* env,
    jlong requestHandle,
    jobject srcBitmap,
    jobject dstBitmap,
    const nexo::PhotoParams& params,
    const std::string& modelsRootDir,
    jobject progressListener) {
    if (requestHandle <= 0 && !params.previewMode) {
        gCancelRequested.store(false, std::memory_order_relaxed);
    }

    BitmapLockGuard srcGuard;
    nexo::ErrorCode ec = srcGuard.lock(env, srcBitmap, /*allowF16=*/true);
    if (ec != nexo::ErrorCode::kOk) {
        LOGE("Failed to lock src bitmap: %d", static_cast<int>(ec));
        return static_cast<jint>(ec);
    }

    BitmapLockGuard dstGuard;
    ec = dstGuard.lock(env, dstBitmap, /*allowF16=*/true);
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

    auto reqFlag = lookupRequestFlag(requestHandle);
    const bool previewMode = params.previewMode;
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

    std::string backendUsed;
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
        modelsRootDir,
        &backendUsed,
        cancelCheck,
        progressCb,
        srcGuard.isF16,
        dstGuard.isF16);

    if (!backendUsed.empty()) {
        std::lock_guard<std::mutex> lock(gLastBackendMutex);
        gLastBackendUsed = backendUsed;
    }

    return static_cast<jint>(ec);
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeCreateRequest(JNIEnv*, jobject) {
    std::lock_guard<std::mutex> lock(gRequestMutex);
    const int64_t id = gNextRequestId++;
    gRequestFlags.emplace(id, std::make_shared<std::atomic<bool>>(false));
    return static_cast<jlong>(id);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeCancelRequest(JNIEnv*, jobject, jlong handle) {
    if (handle <= 0) {
        gCancelRequested.store(true, std::memory_order_relaxed);
        return;
    }
    if (auto flag = lookupRequestFlag(handle)) {
        flag->store(true, std::memory_order_relaxed);
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeIsRequestCancelled(JNIEnv*, jobject, jlong handle) {
    if (handle <= 0) {
        return gCancelRequested.load(std::memory_order_relaxed) ? JNI_TRUE : JNI_FALSE;
    }
    auto flag = lookupRequestFlag(handle);
    return (flag && flag->load(std::memory_order_relaxed)) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeDestroyRequest(JNIEnv*, jobject, jlong handle) {
    if (handle <= 0) return;
    std::lock_guard<std::mutex> lock(gRequestMutex);
    gRequestFlags.erase(static_cast<int64_t>(handle));
}

extern "C" JNIEXPORT void JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeCancel(JNIEnv*, jobject) {
    gCancelRequested.store(true, std::memory_order_relaxed);
    std::lock_guard<std::mutex> lock(gRequestMutex);
    for (auto& [_, flag] : gRequestFlags) {
        flag->store(true, std::memory_order_relaxed);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeSetWorkerLimit(JNIEnv*, jobject, jint maxWorkers) {
    nexo::setWorkerLimit(static_cast<int32_t>(maxWorkers));
}

extern "C" JNIEXPORT jint JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeGetBigCoreCount(JNIEnv*, jobject) {
    return static_cast<jint>(nexo::getBigCoreCount());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeHasNeon(JNIEnv*, jobject) {
#if defined(__ARM_NEON) || defined(__ARM_NEON__)
    return JNI_TRUE;
#else
    return JNI_FALSE;
#endif
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeHasVulkanLoader(JNIEnv*, jobject) {
    return nexo::probeVulkanLoader() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeHasNcnnRuntime(JNIEnv*, jobject) {
    return nexo::isNcnnRuntimeCompiled() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeHasFaceOnnxRuntime(JNIEnv*, jobject) {
    return nexo::isFaceOnnxRuntimeCompiled() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jfloat JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeRunMicroBenchmark(JNIEnv*, jobject) {
    return static_cast<jfloat>(nexo::runNativeMicroBenchmark());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeGetLastBackendUsed(JNIEnv* env, jobject) {
    std::lock_guard<std::mutex> lock(gLastBackendMutex);
    return env->NewStringUTF(gLastBackendUsed.c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeGetSdBackendLabel(JNIEnv* env, jobject) {
    return env->NewStringUTF(nexo::getSdBackendLabel());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeGetSdLiveStatus(JNIEnv* env, jobject) {
    const std::string status = nexo::getSdLiveStatus();
    return env->NewStringUTF(status.c_str());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativePrepareModelCache(
    JNIEnv* env, jobject, jstring modelsRootDir, jstring packId, jboolean useGpu) {
    if (!modelsRootDir || !packId) return JNI_FALSE;
    const std::string root = jstringToStd(env, modelsRootDir);
    const std::string pack = jstringToStd(env, packId);
    return nexo::prepareCachedModel(root, pack, useGpu == JNI_TRUE) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeIsModelCached(
    JNIEnv* env, jobject, jstring packId) {
    if (!packId) return JNI_FALSE;
    return nexo::isModelCached(jstringToStd(env, packId)) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeReleaseModelCache(JNIEnv*, jobject) {
    nexo::releaseSdContext();
    nexo::releaseSrCache();
    nexo::releaseModelCache();
}

extern "C" JNIEXPORT jint JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeProcessBitmap(
    JNIEnv* env,
    jobject,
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
        return executeProcessBitmap(env, requestHandle, srcBitmap, dstBitmap, params, "", progressListener);
    } catch (...) {
        LOGE("Unhandled native exception in nativeProcessBitmap");
        return static_cast<jint>(nexo::ErrorCode::kInternalError);
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeProcessBitmapEx(
    JNIEnv* env,
    jobject,
    jlong requestHandle,
    jobject srcBitmap,
    jobject dstBitmap,
    jint contentType,
    jint level,
    jfloat sharpness,
    jfloat denoise,
    jfloat denoisingStrength,
    jfloat codeFormerWeight,
    jboolean preserveLayoutControlNet,
    jfloat hdrStrength,
    jfloat clarity,
    jfloat bloom,
    jfloat deband,
    jfloat vibrance,
    jint tileSize,
    jboolean previewMode,
    jboolean useGpu,
    jint sdSteps,
    jfloat sdCfgScale,
    jlong sdSeed,
    jint sdResolution,
    jstring prompt,
    jstring negativePrompt,
    jstring modelsRootDir,
    jobject progressListener) {
    try {
        nexo::PhotoParams params{
            .contentType = toContentType(contentType),
            .level = toLevel(level),
            .sharpness = sharpness,
            .denoise = denoise,
            .denoisingStrength = denoisingStrength,
            .codeFormerWeight = codeFormerWeight,
            .preserveLayoutControlNet = (preserveLayoutControlNet == JNI_TRUE),
            .hdrStrength = hdrStrength,
            .clarity = clarity,
            .bloom = bloom,
            .deband = deband,
            .vibrance = vibrance,
            .tileSize = tileSize,
            .previewMode = (previewMode == JNI_TRUE),
            .useGpu = (useGpu == JNI_TRUE),
            .sdSteps = sdSteps,
            .sdCfgScale = sdCfgScale,
            .sdSeed = static_cast<int64_t>(sdSeed),
            .sdResolution = sdResolution,
            .prompt = jstringToStd(env, prompt),
            .negativePrompt = jstringToStd(env, negativePrompt),
        };
        return executeProcessBitmap(
            env,
            requestHandle,
            srcBitmap,
            dstBitmap,
            params,
            jstringToStd(env, modelsRootDir),
            progressListener);
    } catch (...) {
        LOGE("Unhandled native exception in nativeProcessBitmapEx");
        return static_cast<jint>(nexo::ErrorCode::kInternalError);
    }
}

extern "C" JNIEXPORT jlongArray JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeInspectModelPack(
    JNIEnv* env, jobject, jstring modelsRootDir, jstring packId) {
    jlong out[3] = {0L, 0L, 0L};
    try {
        if (modelsRootDir && packId) {
            const nexo::ModelDirStats st = nexo::inspectModelPack(
                jstringToStd(env, modelsRootDir),
                jstringToStd(env, packId));
            out[0] = static_cast<jlong>(st.fileCount);
            out[1] = static_cast<jlong>(st.totalBytes);
            out[2] = st.hasRequiredFiles ? 1L : 0L;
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
    jobject,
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
    jobject,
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
    jobject,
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

extern "C" JNIEXPORT void JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeSetPostShaderSpirv(
    JNIEnv* env,
    jobject,
    jbyteArray spirvBytes) {
    if (!spirvBytes) return;
    const jsize len = env->GetArrayLength(spirvBytes);
    if (len <= 0) return;
    jbyte* ptr = env->GetByteArrayElements(spirvBytes, nullptr);
    if (!ptr) return;
    nexo::setPostShaderSpirvBytes(reinterpret_cast<const uint8_t*>(ptr), static_cast<size_t>(len));
    env->ReleaseByteArrayElements(spirvBytes, ptr, JNI_ABORT);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeIsVulkanPostReady(JNIEnv*, jobject) {
    return nexo::isVulkanPostReady() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeRunPostProcessOnly(
    JNIEnv* env,
    jobject,
    jobject srcBitmap,
    jobject dstBitmap,
    jfloat hdrStrength,
    jfloat exposure,
    jfloat vibrance,
    jfloat deband,
    jfloat sharpness,
    jfloat clarity,
    jfloat bloom) {
    try {
        BitmapLockGuard srcGuard;
        nexo::ErrorCode ec = srcGuard.lock(env, srcBitmap);
        if (ec != nexo::ErrorCode::kOk) return static_cast<jint>(ec);

        BitmapLockGuard dstGuard;
        ec = dstGuard.lock(env, dstBitmap);
        if (ec != nexo::ErrorCode::kOk) return static_cast<jint>(ec);

        if (srcGuard.info.width != dstGuard.info.width ||
            srcGuard.info.height != dstGuard.info.height ||
            srcGuard.info.stride != srcGuard.info.width * 4u ||
            dstGuard.info.stride != dstGuard.info.width * 4u) {
            return static_cast<jint>(nexo::ErrorCode::kInvalidBitmap);
        }

        const bool usedVk = nexo::runVulkanPostProcessRgba(
            static_cast<const uint8_t*>(srcGuard.pixels),
            static_cast<uint8_t*>(dstGuard.pixels),
            static_cast<int32_t>(srcGuard.info.width),
            static_cast<int32_t>(srcGuard.info.height),
            hdrStrength,
            exposure,
            vibrance,
            deband,
            sharpness,
            clarity,
            bloom);
        if (usedVk) {
            std::lock_guard<std::mutex> lock(gLastBackendMutex);
            gLastBackendUsed = "Vulkan Compute (photo_post.comp)";
            return static_cast<jint>(nexo::ErrorCode::kOk);
        }
        return static_cast<jint>(nexo::ErrorCode::kRuntimeUnavailable);
    } catch (...) {
        return static_cast<jint>(nexo::ErrorCode::kInternalError);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeReleaseVulkanPostCache(JNIEnv*, jobject) {
    nexo::releaseVulkanPostCache();
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeHasLibRawRuntime(JNIEnv*, jobject) {
    return nexo::isLibRawRuntimeCompiled() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jintArray JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeReadRawDimensions(
    JNIEnv* env, jobject, jstring rawPath) {
    jint dims[2] = {0, 0};
    if (rawPath) {
        int32_t w = 0;
        int32_t h = 0;
        if (nexo::readRawDimensions(jstringToStd(env, rawPath), w, h)) {
            dims[0] = w;
            dims[1] = h;
        }
    }
    jintArray arr = env->NewIntArray(2);
    if (arr != nullptr) {
        env->SetIntArrayRegion(arr, 0, 2, dims);
    }
    return arr;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeDecodeRawToBitmap(
    JNIEnv* env, jobject, jstring rawPath, jobject dstBitmap, jboolean useDht) {
    try {
        if (!rawPath || !dstBitmap) return static_cast<jint>(nexo::ErrorCode::kInvalidBitmap);
        BitmapLockGuard dstGuard;
        const nexo::ErrorCode ec = dstGuard.lock(env, dstBitmap, /*allowF16=*/true);
        if (ec != nexo::ErrorCode::kOk) return static_cast<jint>(ec);
        return static_cast<jint>(nexo::decodeRawToBitmap(
            jstringToStd(env, rawPath),
            static_cast<uint8_t*>(dstGuard.pixels),
            static_cast<int32_t>(dstGuard.info.width),
            static_cast<int32_t>(dstGuard.info.height),
            static_cast<int32_t>(dstGuard.info.stride),
            dstGuard.isF16,
            useDht == JNI_TRUE));
    } catch (...) {
        LOGE("Unhandled native exception in nativeDecodeRawToBitmap");
        return static_cast<jint>(nexo::ErrorCode::kInternalError);
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativeVideoBridge_nativeHasRifeRuntime(JNIEnv*, jobject) {
    return nexo::isRifeRuntimeCompiled() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativeVideoBridge_nativeInterpolateVideoFrameEx(
    JNIEnv* env,
    jobject,
    jobject prevBitmap,
    jobject currBitmap,
    jobject dstBitmap,
    jfloat alpha,
    jstring modelsRootDir,
    jboolean useGpu) {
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

        const std::string rootDir = jstringToStd(env, modelsRootDir);
        if (!rootDir.empty() && nexo::isRifeRuntimeCompiled()) {
            const nexo::ErrorCode rifeEc = nexo::runNcnnRifeInterpolation(
                static_cast<const uint8_t*>(prevGuard.pixels),
                static_cast<const uint8_t*>(currGuard.pixels),
                static_cast<uint8_t*>(dstGuard.pixels),
                static_cast<int32_t>(prevGuard.info.width),
                static_cast<int32_t>(prevGuard.info.height),
                static_cast<int32_t>(prevGuard.info.stride),
                alpha,
                rootDir,
                useGpu == JNI_TRUE);
            if (rifeEc == nexo::ErrorCode::kOk) {
                return static_cast<jint>(nexo::ErrorCode::kOk);
            }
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
        LOGE("Unhandled native exception in nativeInterpolateVideoFrameEx");
        return static_cast<jint>(nexo::ErrorCode::kInternalError);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeReleaseSdContext(JNIEnv*, jobject) {
    nexo::releaseSdContext();
}

extern "C" JNIEXPORT jbooleanArray JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeInspectTxt2ImgAssets(
    JNIEnv* env, jobject, jstring modelsRootDir) {
    jboolean flags[3] = {JNI_FALSE, JNI_FALSE, JNI_FALSE};
    try {
        if (modelsRootDir) {
            const std::string root = jstringToStd(env, modelsRootDir);
            flags[0] = nexo::findSdCheckpointPath(root, "dreamshaper_sd15").empty() ? JNI_FALSE : JNI_TRUE;
            flags[1] = nexo::findSdLcmLoraPath(root, "dreamshaper_sd15").empty() ? JNI_FALSE : JNI_TRUE;
            flags[2] = nexo::findSdVaePath(root, "dreamshaper_sd15").empty() ? JNI_FALSE : JNI_TRUE;
        }
    } catch (...) {
        LOGE("Unhandled native exception in nativeInspectTxt2ImgAssets");
    }
    jbooleanArray arr = env->NewBooleanArray(3);
    if (arr != nullptr) {
        env->SetBooleanArrayRegion(arr, 0, 3, flags);
    }
    return arr;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_nexo_ai4k_core_engine_impl_NativePhotoBridge_nativeGenerateTextToImage(
    JNIEnv* env,
    jobject,
    jlong requestHandle,
    jobject dstBitmap,
    jint genWidth,
    jint genHeight,
    jint steps,
    jfloat cfgScale,
    jint clipSkip,
    jint samplerId,
    jlong seed,
    jboolean useGpu,
    jboolean lowMemoryMode,
    jboolean enableHiResFix,
    jfloat hiResDenoise,
    jboolean useLcmLora,
    jfloat lcmLoraWeight,
    jboolean useCustomVae,
    jstring prompt,
    jstring negativePrompt,
    jstring modelsRootDir,
    jlongArray outSeedArray,
    jobject progressListener) {
    try {
        BitmapLockGuard dstGuard;
        nexo::ErrorCode ec = dstGuard.lock(env, dstBitmap, /*allowF16=*/true);
        if (ec != nexo::ErrorCode::kOk) {
            LOGE("Failed to lock dst bitmap in nativeGenerateTextToImage: %d", static_cast<int>(ec));
            return static_cast<jint>(ec);
        }

        const std::string rootDir = jstringToStd(env, modelsRootDir);
        const std::string ckptPath = nexo::findSdCheckpointPath(rootDir, "dreamshaper_sd15");
        if (ckptPath.empty()) {
            std::lock_guard<std::mutex> lock(gLastBackendMutex);
            gLastBackendUsed = "SD 1.5 Missing";
            return static_cast<jint>(nexo::ErrorCode::kModelMissing);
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

        auto reqFlag = lookupRequestFlag(requestHandle);
        auto cancelCheck = [reqFlag]() -> bool {
            if (reqFlag) {
                return reqFlag->load(std::memory_order_relaxed);
            }
            return gCancelRequested.load(std::memory_order_relaxed);
        };

        const auto startTime = std::chrono::steady_clock::now();
        auto emitProgress = [&](int32_t done, int32_t total, float overall) {
            if (!progressListener || !onProgressMethod) return;
            const auto elapsedMs = std::chrono::duration_cast<std::chrono::milliseconds>(
                std::chrono::steady_clock::now() - startTime).count();
            int32_t etaSec = 0;
            if (overall > 0.03f && overall < 0.999f && elapsedMs > 0) {
                const double totalMs = static_cast<double>(elapsedMs) / static_cast<double>(overall);
                etaSec = static_cast<int32_t>(std::max(0.0, (totalMs - static_cast<double>(elapsedMs)) / 1000.0));
            }
            env->CallVoidMethod(
                progressListener,
                onProgressMethod,
                static_cast<jint>(nexo::StageId::kDiffusion),
                static_cast<jint>(0),
                static_cast<jint>(1),
                static_cast<jint>(done),
                static_cast<jint>(std::max(1, total)),
                static_cast<jfloat>(nexo::clampf(overall, 0.0f, 1.0f)),
                static_cast<jint>(etaSec));
            if (env->ExceptionCheck()) {
                env->ExceptionClear();
            }
        };

        const std::string taesdPath = nexo::findSdTaesdPath(rootDir, "dreamshaper_sd15");
        const std::string vaePath = (useCustomVae == JNI_TRUE)
            ? nexo::findSdVaePath(rootDir, "dreamshaper_sd15")
            : std::string();
        std::vector<nexo::SdLoraSpec> loras;
        std::string lcmLoraPath;
        if (useLcmLora == JNI_TRUE) {
            lcmLoraPath = nexo::findSdLcmLoraPath(rootDir, "dreamshaper_sd15");
            if (!lcmLoraPath.empty()) {
                loras.push_back(nexo::SdLoraSpec{
                    .path = lcmLoraPath,
                    .weight = nexo::clampf(lcmLoraWeight, 0.1f, 1.5f),
                });
            }
        }

        std::string samplerName = "euler_a";
        std::string schedulerName = "karras";
        if (samplerId == 1) {
            samplerName = "dpm++2m";
        } else if (samplerId == 2) {
            samplerName = "lcm";
            schedulerName = "lcm";
        }

        nexo::SdGenerateRequest sdReq{
            .modelPath = ckptPath,
            .controlNetPath = "",
            .taesdPath = taesdPath,
            .vaePath = vaePath,
            .prompt = jstringToStd(env, prompt),
            .negativePrompt = jstringToStd(env, negativePrompt),
            .loras = std::move(loras),
            .sampler = samplerName,
            .scheduler = schedulerName,
            .width = static_cast<int32_t>(genWidth),
            .height = static_cast<int32_t>(genHeight),
            .steps = static_cast<int32_t>(steps),
            .cfgScale = static_cast<float>(cfgScale),
            .strength = 1.0f,
            .clipSkip = static_cast<int32_t>(clipSkip),
            .seed = static_cast<int64_t>(seed),
            .threads = nexo::getBigCoreCount(),
            .useGpu = (useGpu == JNI_TRUE) && nexo::probeVulkanLoader(),
            .preserveLayout = false,
            .lowMemoryMode = (lowMemoryMode == JNI_TRUE),
            .enableHiResFix = (enableHiResFix == JNI_TRUE),
            .hiResScale = 1.5f,
            .hiResSteps = std::clamp(static_cast<int32_t>(steps) / 2, 4, 12),
            .hiResDenoise = static_cast<float>(hiResDenoise),
        };

        emitProgress(0, steps, 0.04f);
        nexo::ImageBuffer generated;
        int64_t resolvedSeed = seed;
        std::string sdErr;
        ec = nexo::runStableDiffusionGenerate(
            nullptr,
            generated,
            sdReq,
            &resolvedSeed,
            &sdErr,
            cancelCheck,
            [&](int32_t done, int32_t total) {
                const float frac = total > 0 ? static_cast<float>(done) / static_cast<float>(total) : 1.0f;
                emitProgress(done, total, 0.06f + frac * 0.90f);
            });
        if (ec != nexo::ErrorCode::kOk) {
            if (!sdErr.empty()) {
                std::lock_guard<std::mutex> lock(gLastBackendMutex);
                gLastBackendUsed = sdErr;
            }
            return static_cast<jint>(ec);
        }

        if (outSeedArray != nullptr && env->GetArrayLength(outSeedArray) >= 1) {
            jlong seedVal = static_cast<jlong>(resolvedSeed);
            env->SetLongArrayRegion(outSeedArray, 0, 1, &seedVal);
        }

        const int32_t dstW = static_cast<int32_t>(dstGuard.info.width);
        const int32_t dstH = static_cast<int32_t>(dstGuard.info.height);
        const nexo::ImageBuffer* outBuf = &generated;
        nexo::ImageBuffer scaled;
        if (generated.width != dstW || generated.height != dstH) {
            ec = nexo::upscaleCatmullRom(generated, scaled, dstW, dstH, 512, cancelCheck, nullptr);
            if (ec != nexo::ErrorCode::kOk) return static_cast<jint>(ec);
            outBuf = &scaled;
        }

        const int32_t dstStride = static_cast<int32_t>(dstGuard.info.stride);
        uint8_t* dstBytes = static_cast<uint8_t*>(dstGuard.pixels);
        if (dstGuard.isF16) {
            for (int32_t y = 0; y < dstH; ++y) {
                auto* row = reinterpret_cast<uint16_t*>(dstBytes + static_cast<size_t>(y) * dstStride);
                const size_t srcRow = static_cast<size_t>(y) * static_cast<size_t>(dstW);
                for (int32_t x = 0; x < dstW; ++x) {
                    const size_t idx = srcRow + static_cast<size_t>(x);
                    row[x * 4 + 0] = nexo::floatToHalf(nexo::linearToSrgb(outBuf->r[idx]));
                    row[x * 4 + 1] = nexo::floatToHalf(nexo::linearToSrgb(outBuf->g[idx]));
                    row[x * 4 + 2] = nexo::floatToHalf(nexo::linearToSrgb(outBuf->b[idx]));
                    row[x * 4 + 3] = nexo::floatToHalf(1.0f);
                }
            }
        } else {
            for (int32_t y = 0; y < dstH; ++y) {
                uint8_t* row = dstBytes + static_cast<size_t>(y) * dstStride;
                const size_t srcRow = static_cast<size_t>(y) * static_cast<size_t>(dstW);
                for (int32_t x = 0; x < dstW; ++x) {
                    const size_t idx = srcRow + static_cast<size_t>(x);
                    row[x * 4 + 0] = nexo::color_lut::linearToSrgbByte(outBuf->r[idx]);
                    row[x * 4 + 1] = nexo::color_lut::linearToSrgbByte(outBuf->g[idx]);
                    row[x * 4 + 2] = nexo::color_lut::linearToSrgbByte(outBuf->b[idx]);
                    row[x * 4 + 3] = 255u;
                }
            }
        }

        {
            std::string label = std::string(nexo::getSdBackendLabel()) + " · Txt2Img";
            if (!lcmLoraPath.empty()) label += " + LCM-LoRA";
            if (!vaePath.empty()) label += " + VAE";
            if (enableHiResFix == JNI_TRUE) label += " + HiRes";
            std::lock_guard<std::mutex> lock(gLastBackendMutex);
            gLastBackendUsed = std::move(label);
        }

        emitProgress(steps, steps, 1.0f);
        return static_cast<jint>(nexo::ErrorCode::kOk);
    } catch (const std::bad_alloc&) {
        return static_cast<jint>(nexo::ErrorCode::kOutOfMemory);
    } catch (...) {
        LOGE("Unhandled native exception in nativeGenerateTextToImage");
        return static_cast<jint>(nexo::ErrorCode::kInternalError);
    }
}
