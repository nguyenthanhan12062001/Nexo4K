#include "sd_engine.hpp"

#include <android/log.h>
#include <stable-diffusion.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <mutex>
#include <sys/stat.h>
#include <vector>

#define SD_LOG_TAG "Nexo4KSD"
#define SD_LOGI(...) __android_log_print(ANDROID_LOG_INFO, SD_LOG_TAG, __VA_ARGS__)
#define SD_LOGE(...) __android_log_print(ANDROID_LOG_ERROR, SD_LOG_TAG, __VA_ARGS__)

namespace fs = std::filesystem;

namespace nexo {
namespace {

struct SdContextCache {
    sd_ctx_t* ctx = nullptr;
    std::string modelPath;
    std::string vaePath;
    std::string controlNetPath;
    std::string taesdPath;
    uint64_t inode = 0;
    int64_t mtimeSec = 0;
    int64_t fileSize = 0;
    bool useGpu = false;
    bool lowMemoryMode = false;
};

struct ProgressBridgeState {
    sd_ctx_t* ctx = nullptr;
    const CancelCheck* isCancelled = nullptr;
    const std::function<void(int32_t, int32_t)>* callback = nullptr;
    int32_t fallbackTotal = 16;
};

std::mutex gSdMutex;
std::mutex gSdStatusMutex;
std::string gSdLiveStatus;
std::once_flag gSdLogOnce;
std::atomic<bool> gVulkanFaulted{false};
std::atomic<bool> gSdActiveUseGpu{false};
std::atomic<bool> gSdActiveHasCtx{false};
std::atomic<int32_t> gSdActiveThreads{0};
// 0=load, 1=vae_enc, 2=clip, 3=unet, 4=hires, 5=vae_dec, 6=fallback
std::atomic<int32_t> gSdCurrentPhase{0};
std::atomic<int32_t> gSdLastStep{0};
std::atomic<int32_t> gSdLastTotalSteps{0};
std::atomic<int32_t> gSdTileCount{0};
SdContextCache gSdCache;

void setSdLiveStatus(const char* stageDetail) {
    if (!stageDetail || stageDetail[0] == '\0') {
        std::lock_guard<std::mutex> statusLock(gSdStatusMutex);
        gSdLiveStatus.clear();
        return;
    }
    char backendTag[48];
#ifdef NEXO_SD_VULKAN
    if (gSdActiveUseGpu.load(std::memory_order_relaxed)) {
        std::snprintf(backendTag, sizeof(backendTag), "Vulkan0");
    } else {
        const int32_t threads = gSdActiveThreads.load(std::memory_order_relaxed);
        if (threads > 0) {
            std::snprintf(backendTag, sizeof(backendTag), "CPU NEON %dT", threads);
        } else {
            std::snprintf(backendTag, sizeof(backendTag), "CPU NEON");
        }
    }
#else
    const int32_t threads = gSdActiveThreads.load(std::memory_order_relaxed);
    if (threads > 0) {
        std::snprintf(backendTag, sizeof(backendTag), "CPU NEON %dT", threads);
    } else {
        std::snprintf(backendTag, sizeof(backendTag), "CPU NEON");
    }
#endif
    char full[192];
    if (gSdCurrentPhase.load(std::memory_order_relaxed) == 6) {
        std::snprintf(full, sizeof(full), "%s", stageDetail);
    } else {
        std::snprintf(full, sizeof(full), "%s · %s", backendTag, stageDetail);
    }
    std::lock_guard<std::mutex> statusLock(gSdStatusMutex);
    gSdLiveStatus.assign(full);
}

struct SdStatusScopeGuard {
    ~SdStatusScopeGuard() {
        gSdCurrentPhase.store(0, std::memory_order_relaxed);
        gSdLastStep.store(0, std::memory_order_relaxed);
        gSdLastTotalSteps.store(0, std::memory_order_relaxed);
        gSdTileCount.store(0, std::memory_order_relaxed);
        std::lock_guard<std::mutex> statusLock(gSdStatusMutex);
        gSdLiveStatus.clear();
    }
};

void sdLogBridge(enum sd_log_level_t level, const char* text, void* /* data */) {
    if (!text) return;
    if (std::strstr(text, "ErrorDeviceLost") != nullptr ||
        std::strstr(text, "device lost") != nullptr ||
        std::strstr(text, "createComputePipeline") != nullptr ||
        std::strstr(text, "Failed to link shaders") != nullptr) {
        gVulkanFaulted.store(true);
        gSdCurrentPhase.store(6, std::memory_order_relaxed);
        setSdLiveStatus("Vulkan lỗi shader → đang chuyển CPU NEON…");
    } else if (std::strstr(text, "Initializing backend: Vulkan0") != nullptr) {
        gSdActiveUseGpu.store(true, std::memory_order_relaxed);
        gSdCurrentPhase.store(0, std::memory_order_relaxed);
        setSdLiveStatus("Khởi tạo GPU Adreno Vulkan0…");
    } else if (std::strstr(text, "Initializing backend: CPU") != nullptr) {
        gSdActiveUseGpu.store(false, std::memory_order_relaxed);
        gSdCurrentPhase.store(0, std::memory_order_relaxed);
        setSdLiveStatus("Khởi tạo backend CPU NEON…");
    } else if (std::strstr(text, "conv2d direct auto:") != nullptr) {
        setSdLiveStatus("Đang đo tối ưu Conv2D…");
    } else if (std::strstr(text, "conv3d direct auto:") != nullptr) {
        setSdLiveStatus("Đang đo tối ưu Conv3D…");
    } else if (std::strstr(text, "auto-fit plan:") != nullptr) {
        setSdLiveStatus("Lập kế hoạch bộ nhớ mô hình…");
    } else if (std::strstr(text, "VAE encode tile size:") != nullptr) {
        gSdCurrentPhase.store(1, std::memory_order_relaxed);
        gSdTileCount.store(0, std::memory_order_relaxed);
        setSdLiveStatus("Chuẩn bị mã hóa ảnh gốc (VAE Encode)…");
    } else if (const char* procPtr = std::strstr(text, "processing ")) {
        if (std::strstr(procPtr, " tiles") != nullptr) {
            const int32_t tiles = std::atoi(procPtr + 11);
            if (tiles > 0) {
                gSdTileCount.store(tiles, std::memory_order_relaxed);
                char buf[96];
                if (gSdCurrentPhase.load(std::memory_order_relaxed) <= 1) {
                    std::snprintf(buf, sizeof(buf), "VAE Encode ảnh gốc (%d ô)…", tiles);
                } else {
                    std::snprintf(buf, sizeof(buf), "VAE Decode xuất ảnh (%d ô)…", tiles);
                }
                setSdLiveStatus(buf);
            }
        }
    } else if (std::strstr(text, "clip executing segment") != nullptr) {
        gSdCurrentPhase.store(2, std::memory_order_relaxed);
        setSdLiveStatus("CLIP đang mã hóa prompt…");
    } else if (std::strstr(text, "encode_prompt completed") != nullptr) {
        setSdLiveStatus("CLIP mã hóa prompt xong");
    } else if (const char* sampPtr = std::strstr(text, "sampling started:")) {
        gSdCurrentPhase.store(3, std::memory_order_relaxed);
        gSdLastStep.store(0, std::memory_order_relaxed);
        if (const char* stepsPtr = std::strstr(sampPtr, "steps=")) {
            const int32_t total = std::atoi(stepsPtr + 6);
            if (total > 0) {
                gSdLastTotalSteps.store(total, std::memory_order_relaxed);
                char buf[96];
                std::snprintf(buf, sizeof(buf), "UNet bắt đầu bước 1/%d…", total);
                setSdLiveStatus(buf);
            } else {
                setSdLiveStatus("UNet bắt đầu khử nhiễu…");
            }
        } else {
            setSdLiveStatus("UNet bắt đầu khử nhiễu…");
        }
    } else if (std::strstr(text, "unet executing segment") != nullptr) {
        gSdCurrentPhase.store(3, std::memory_order_relaxed);
        const int32_t total = gSdLastTotalSteps.load(std::memory_order_relaxed);
        const int32_t last = gSdLastStep.load(std::memory_order_relaxed);
        if (total > 0) {
            const int32_t activeStep = std::clamp(last + 1, 1, total);
            char buf[96];
            std::snprintf(buf, sizeof(buf), "UNet đang tính bước %d/%d…", activeStep, total);
            setSdLiveStatus(buf);
        } else {
            setSdLiveStatus("UNet đang tính toán…");
        }
    } else if (std::strstr(text, "vae executing segment") != nullptr) {
        const int32_t tiles = gSdTileCount.load(std::memory_order_relaxed);
        char buf[96];
        if (gSdCurrentPhase.load(std::memory_order_relaxed) <= 1) {
            if (tiles > 0) {
                std::snprintf(buf, sizeof(buf), "VAE Encode đang chạy (%d ô)…", tiles);
            } else {
                std::snprintf(buf, sizeof(buf), "VAE Encode đang chạy…");
            }
        } else {
            gSdCurrentPhase.store(5, std::memory_order_relaxed);
            if (tiles > 0) {
                std::snprintf(buf, sizeof(buf), "VAE Decode đang xuất ảnh (%d ô)…", tiles);
            } else {
                std::snprintf(buf, sizeof(buf), "VAE Decode đang xuất ảnh…");
            }
        }
        setSdLiveStatus(buf);
    } else if (std::strstr(text, "loading tensors completed") != nullptr) {
        const int32_t phase = gSdCurrentPhase.load(std::memory_order_relaxed);
        if (phase == 0) {
            setSdLiveStatus("Đã nạp trọng số mô hình…");
        } else if (phase == 3) {
            setSdLiveStatus("Đã nạp trọng số UNet…");
        }
    }
    const int prio = (level == SD_LOG_ERROR) ? ANDROID_LOG_ERROR
                   : (level == SD_LOG_WARN) ? ANDROID_LOG_WARN
                                            : ANDROID_LOG_INFO;
    __android_log_print(prio, SD_LOG_TAG, "%s", text);
}

void sdProgressBridge(const sd_generation_progress_t* progress, void* data) {
    auto* state = static_cast<ProgressBridgeState*>(data);
    if (!progress || !state) return;
    if (state->ctx && state->isCancelled && (*state->isCancelled) && (*state->isCancelled)()) {
        sd_cancel_generation(state->ctx, SD_CANCEL_ALL);
    }
    const char* stageName = progress->stage ? progress->stage : "";
    const bool isSampling = (std::strcmp(stageName, "sampling") == 0);
    if (!isSampling) {
        if (stageName[0] != '\0') {
            char buf[96];
            const char* prettyStage = stageName;
            if (std::strstr(stageName, "clip") != nullptr || std::strstr(stageName, "prompt") != nullptr) {
                gSdCurrentPhase.store(2, std::memory_order_relaxed);
                prettyStage = "CLIP mã hóa prompt";
            } else if (std::strstr(stageName, "vae_encode") != nullptr) {
                gSdCurrentPhase.store(1, std::memory_order_relaxed);
                prettyStage = "VAE Encode";
            } else if (std::strstr(stageName, "vae_decode") != nullptr) {
                gSdCurrentPhase.store(5, std::memory_order_relaxed);
                prettyStage = "VAE Decode";
            } else if (std::strstr(stageName, "vae") != nullptr) {
                prettyStage = (gSdCurrentPhase.load(std::memory_order_relaxed) <= 1) ? "VAE Encode" : "VAE Decode";
            } else if (std::strstr(stageName, "hires") != nullptr) {
                gSdCurrentPhase.store(4, std::memory_order_relaxed);
                prettyStage = "Hi-Res Fix";
            }
            if (progress->total > 0) {
                std::snprintf(
                    buf,
                    sizeof(buf),
                    "%s %lld/%lld",
                    prettyStage,
                    static_cast<long long>(std::clamp<int64_t>(progress->completed, 0, progress->total)),
                    static_cast<long long>(progress->total));
            } else {
                std::snprintf(buf, sizeof(buf), "%s…", prettyStage);
            }
            setSdLiveStatus(buf);
        }
        return;
    }

    const int32_t safeTotal = progress->total > 0
        ? static_cast<int32_t>(std::min<int64_t>(progress->total, 1000000))
        : state->fallbackTotal;
    const int32_t safeStep = std::clamp(
        static_cast<int32_t>(std::clamp<int64_t>(progress->completed, 0, safeTotal)),
        0,
        safeTotal);
    gSdCurrentPhase.store(3, std::memory_order_relaxed);
    gSdLastStep.store(safeStep, std::memory_order_relaxed);
    gSdLastTotalSteps.store(safeTotal, std::memory_order_relaxed);
    {
        char buf[96];
        if (safeStep <= 0) {
            std::snprintf(buf, sizeof(buf), "UNet đang tính bước 1/%d…", safeTotal);
        } else {
            std::snprintf(buf, sizeof(buf), "UNet xong bước %d/%d", safeStep, safeTotal);
        }
        setSdLiveStatus(buf);
    }
    if (!state->callback || !(*state->callback)) return;
    (*state->callback)(safeStep, safeTotal);
}

// Single sd_opt_t* helpers (sd_ctx_opt_t and sd_img_gen_opt_t are aliases of sd_opt_t).
inline void trySetBool(sd_opt_t* opt, const char* key, bool value) noexcept {
    if (sd_opt_set_bool(opt, key, value) != SD_STATUS_OK) {
        SD_LOGI("Optional bool key '%s' skipped", key);
    }
}

inline void trySetString(sd_opt_t* opt, const char* key, const char* value) noexcept {
    if (!value) return;
    if (sd_opt_set_string(opt, key, value) != SD_STATUS_OK) {
        SD_LOGI("Optional string key '%s' skipped", key);
    }
}

inline void trySetInt(sd_opt_t* opt, const char* key, int64_t value) noexcept {
    if (sd_opt_set_int(opt, key, value) != SD_STATUS_OK) {
        SD_LOGI("Optional int key '%s' skipped", key);
    }
}

inline void trySetFloat(sd_opt_t* opt, const char* key, double value) noexcept {
    if (sd_opt_set_float(opt, key, value) != SD_STATUS_OK) {
        SD_LOGI("Optional float key '%s' skipped", key);
    }
}

int32_t alignTo64(int32_t v, int32_t minV, int32_t maxV) noexcept {
    const int32_t clamped = std::clamp(v, minV, maxV);
    return std::max(minV, (clamped / 64) * 64);
}

void resizeToRgbU8(const ImageBuffer& src, int32_t dstW, int32_t dstH, std::vector<uint8_t>& outRgb) {
    outRgb.resize(static_cast<size_t>(dstW) * static_cast<size_t>(dstH) * 3u);
    const float sx = static_cast<float>(src.width) / static_cast<float>(dstW);
    const float sy = static_cast<float>(src.height) / static_cast<float>(dstH);

    for (int32_t y = 0; y < dstH; ++y) {
        const float fy = (static_cast<float>(y) + 0.5f) * sy - 0.5f;
        const int32_t y0 = std::clamp(static_cast<int32_t>(std::floor(fy)), 0, src.height - 1);
        const int32_t y1 = std::min(y0 + 1, src.height - 1);
        const float wy = clampf(fy - static_cast<float>(y0), 0.0f, 1.0f);
        const size_t r0 = static_cast<size_t>(y0) * src.width;
        const size_t r1 = static_cast<size_t>(y1) * src.width;

        for (int32_t x = 0; x < dstW; ++x) {
            const float fx = (static_cast<float>(x) + 0.5f) * sx - 0.5f;
            const int32_t x0 = std::clamp(static_cast<int32_t>(std::floor(fx)), 0, src.width - 1);
            const int32_t x1 = std::min(x0 + 1, src.width - 1);
            const float wx = clampf(fx - static_cast<float>(x0), 0.0f, 1.0f);

            const float r = lerpf(lerpf(src.r[r0 + x0], src.r[r0 + x1], wx),
                                  lerpf(src.r[r1 + x0], src.r[r1 + x1], wx), wy);
            const float g = lerpf(lerpf(src.g[r0 + x0], src.g[r0 + x1], wx),
                                  lerpf(src.g[r1 + x0], src.g[r1 + x1], wx), wy);
            const float b = lerpf(lerpf(src.b[r0 + x0], src.b[r0 + x1], wx),
                                  lerpf(src.b[r1 + x0], src.b[r1 + x1], wx), wy);

            const size_t di = (static_cast<size_t>(y) * dstW + x) * 3u;
            outRgb[di + 0] = color_lut::linearToSrgbByte(r);
            outRgb[di + 1] = color_lut::linearToSrgbByte(g);
            outRgb[di + 2] = color_lut::linearToSrgbByte(b);
        }
    }
}

bool unpackTensorU8ToLinear(
    const uint8_t* pixels, int32_t channels, int32_t w, int32_t h, ImageBuffer& dst) {
    if (!pixels || channels < 3 || w <= 0 || h <= 0) return false;
    if (!dst.allocate(w, h)) return false;
    const size_t n = dst.pixelCount();
    const size_t stride = static_cast<size_t>(channels);
    for (size_t i = 0; i < n; ++i) {
        const size_t base = i * stride;
        dst.r[i] = color_lut::srgbByteToLinear(pixels[base + 0]);
        dst.g[i] = color_lut::srgbByteToLinear(pixels[base + 1]);
        dst.b[i] = color_lut::srgbByteToLinear(pixels[base + 2]);
        dst.a[i] = channels >= 4 ? pixels[base + 3] : 255u;
    }
    return true;
}

bool ensureContextLocked(const SdGenerateRequest& req, std::string* outError) {
    struct stat st{};
    if (::stat(req.modelPath.c_str(), &st) != 0 || st.st_size < 1024L * 1024L) {
        if (outError) *outError = "SD 1.5 checkpoint file is missing or incomplete";
        return false;
    }

    const uint64_t inode = static_cast<uint64_t>(st.st_ino);
    const int64_t mtimeSec = static_cast<int64_t>(st.st_mtim.tv_sec);
    const int64_t fsize = static_cast<int64_t>(st.st_size);

    std::error_code ec;
    const std::string effectiveVae = (!req.vaePath.empty() && fs::is_regular_file(req.vaePath, ec))
        ? req.vaePath
        : std::string();
    const std::string effectiveControlNet = (req.preserveLayout && !req.controlNetPath.empty())
        ? req.controlNetPath
        : std::string();
    const bool effectiveUseGpu = req.useGpu && !gVulkanFaulted.load();
    const bool hit = gSdCache.ctx != nullptr &&
                     gSdCache.modelPath == req.modelPath &&
                     gSdCache.vaePath == effectiveVae &&
                     gSdCache.controlNetPath == effectiveControlNet &&
                     gSdCache.taesdPath == req.taesdPath &&
                     gSdCache.inode == inode &&
                     gSdCache.mtimeSec == mtimeSec &&
                     gSdCache.fileSize == fsize &&
                     gSdCache.useGpu == effectiveUseGpu &&
                     gSdCache.lowMemoryMode == req.lowMemoryMode;
    gSdActiveThreads.store(std::clamp(req.threads, 1, 8), std::memory_order_relaxed);
    if (hit) {
        gSdActiveUseGpu.store(gSdCache.useGpu, std::memory_order_relaxed);
        gSdActiveHasCtx.store(true, std::memory_order_relaxed);
        setSdLiveStatus("Mô hình sẵn sàng, đang khởi chạy…");
        return true;
    }

    if (gSdCache.ctx != nullptr) {
        sd_ctx_free(gSdCache.ctx);
        gSdCache = SdContextCache{};
        gSdActiveHasCtx.store(false, std::memory_order_relaxed);
    }

    std::call_once(gSdLogOnce, []() {
        sd_set_log_callback(sdLogBridge, nullptr, false);
    });

    sd_ctx_opt_t* ctxOpt = sd_ctx_opt_create();
    if (!ctxOpt) {
        if (outError) *outError = "Failed to allocate sd_ctx_opt_t";
        return false;
    }

    if (sd_opt_set_string(ctxOpt, "model_path", req.modelPath.c_str()) != SD_STATUS_OK ||
        sd_opt_set_int(ctxOpt, "n_threads", std::clamp(req.threads, 1, 8)) != SD_STATUS_OK) {
        const char* err = sd_get_last_error();
        sd_opt_free(ctxOpt);
        if (outError) *outError = err ? err : "Failed to set SD context options";
        return false;
    }

    // Memory-saving options crucial for 8GB Android phones (e.g., Snapdragon 778G / Adreno 642L)
    trySetBool(ctxOpt, "enable_mmap", true);
    if (!effectiveVae.empty()) {
        trySetString(ctxOpt, "vae_path", effectiveVae.c_str());
    }
    if (!req.taesdPath.empty()) {
        trySetString(ctxOpt, "taesd_path", req.taesdPath.c_str());
        // Keep TAESD for fast previews while decoding final output with the full VAE.
        trySetBool(ctxOpt, "tae_preview_only", true);
    }
    if (!effectiveControlNet.empty()) {
        trySetString(ctxOpt, "control_net_path", effectiveControlNet.c_str());
    }
    if (req.lowMemoryMode) {
        trySetString(ctxOpt, "segmented_compute", "on");
    }
    if (!effectiveUseGpu) {
        trySetString(ctxOpt, "backend", "cpu");
        trySetString(ctxOpt, "params_backend", "cpu");
    }

#ifdef NEXO_SD_VULKAN
    // Adreno 642L (EV031.35.01.12) fails to link ggml-vulkan's flash_attn_f32_f16_aligned shader.
    // Use standard attention on Vulkan while keeping auto flash attention enabled on CPU NEON.
    trySetString(ctxOpt, "attn_type", effectiveUseGpu ? "off" : "auto");
#endif

    SD_LOGI("Loading SD 1.5 checkpoint: %s (threads=%d, gpu=%d, backend=%s, lowMem=%d, vae=%d, cn=%d, taesd=%d)",
            req.modelPath.c_str(), req.threads, effectiveUseGpu ? 1 : 0, effectiveUseGpu ? "auto" : "cpu",
            req.lowMemoryMode ? 1 : 0, effectiveVae.empty() ? 0 : 1,
            effectiveControlNet.empty() ? 0 : 1, req.taesdPath.empty() ? 0 : 1);

    gSdActiveUseGpu.store(effectiveUseGpu, std::memory_order_relaxed);
    gSdCurrentPhase.store(0, std::memory_order_relaxed);
    setSdLiveStatus("Đang nạp mô hình SD 1.5…");

    sd_ctx_t* created = nullptr;
    const sd_status_t stCreate = sd_ctx_create(ctxOpt, &created);
    sd_opt_free(ctxOpt);

    if (stCreate != SD_STATUS_OK || !created) {
        const char* err = sd_get_last_error();
        SD_LOGE("sd_ctx_create failed: %s", err ? err : "unknown error");
        if (outError) *outError = err ? err : "stable-diffusion.cpp failed to load checkpoint";
        return false;
    }

    gSdCache.ctx = created;
    gSdCache.modelPath = req.modelPath;
    gSdCache.vaePath = effectiveVae;
    gSdCache.controlNetPath = effectiveControlNet;
    gSdCache.taesdPath = req.taesdPath;
    gSdCache.inode = inode;
    gSdCache.mtimeSec = mtimeSec;
    gSdCache.fileSize = fsize;
    gSdCache.useGpu = effectiveUseGpu;
    gSdCache.lowMemoryMode = req.lowMemoryMode;
    gSdActiveUseGpu.store(effectiveUseGpu, std::memory_order_relaxed);
    gSdActiveHasCtx.store(true, std::memory_order_relaxed);
    setSdLiveStatus("Đã nạp mô hình SD 1.5…");
    return true;
}

const char* normalizeSamplerName(const std::string& raw) noexcept {
    if (raw == "lcm") return "lcm";
    if (raw == "dpm++2m") return "dpm++2m";
    if (raw == "euler") return "euler";
    return "euler_a";
}

const char* normalizeSchedulerName(const std::string& raw, const char* samplerName) noexcept {
    if (std::strcmp(samplerName, "lcm") == 0) return "lcm";
    if (raw == "lcm") return "lcm";
    if (raw == "ays") return "ays";
    if (raw == "discrete") return "discrete";
    return "karras";
}

}  // namespace

ErrorCode runStableDiffusionGenerate(
    const ImageBuffer* initSrc,
    ImageBuffer& dst,
    const SdGenerateRequest& req,
    int64_t* outResolvedSeed,
    std::string* outError,
    const CancelCheck& isCancelled,
    const std::function<void(int32_t step, int32_t totalSteps)>& onStepProgress) {
    if (req.modelPath.empty()) {
        if (outError) *outError = "No SD 1.5 checkpoint installed";
        return ErrorCode::kModelMissing;
    }
    std::error_code ec;
    if (!fs::is_regular_file(req.modelPath, ec)) {
        if (outError) *outError = "SD 1.5 checkpoint not found on disk";
        return ErrorCode::kModelMissing;
    }
    if (isCancelled && isCancelled()) return ErrorCode::kCancelled;

    std::lock_guard<std::mutex> lock(gSdMutex);
    SdStatusScopeGuard statusScope;
    gSdActiveThreads.store(std::clamp(req.threads, 1, 8), std::memory_order_relaxed);
    gSdLastStep.store(0, std::memory_order_relaxed);
    gSdLastTotalSteps.store(std::clamp(req.steps, 4, 40), std::memory_order_relaxed);
    gSdTileCount.store(0, std::memory_order_relaxed);
    gSdCurrentPhase.store(0, std::memory_order_relaxed);
    gSdActiveUseGpu.store(req.useGpu && !gVulkanFaulted.load(), std::memory_order_relaxed);
    setSdLiveStatus("Đang khởi động engine SD 1.5…");

    for (int attempt = 0; attempt < 2; ++attempt) {
        if (!ensureContextLocked(req, outError)) {
            if (attempt == 0 && req.useGpu && gVulkanFaulted.load()) {
                if (gSdCache.ctx != nullptr) {
                    sd_ctx_free(gSdCache.ctx);
                    gSdCache = SdContextCache{};
                    gSdActiveHasCtx.store(false, std::memory_order_relaxed);
                }
                gSdActiveUseGpu.store(false, std::memory_order_relaxed);
                gSdCurrentPhase.store(6, std::memory_order_relaxed);
                setSdLiveStatus("Vulkan lỗi → tự động chuyển CPU NEON…");
                SD_LOGE("Vulkan context init failed; latching CPU NEON fallback and retrying once");
                continue;
            }
            return ErrorCode::kInternalError;
        }
        if (isCancelled && isCancelled()) return ErrorCode::kCancelled;

    const bool hasInit = (initSrc != nullptr && initSrc->width > 0 && initSrc->height > 0);
    const int32_t maxGrid = req.lowMemoryMode ? 576 : 768;
    int32_t sdW = alignTo64(req.width, 256, maxGrid);
    int32_t sdH = alignTo64(req.height, 256, maxGrid);
    if (hasInit) {
        const int32_t maxEdge = alignTo64(req.width, 384, req.lowMemoryMode ? 512 : 768);
        const float srcAspect = static_cast<float>(initSrc->width) / static_cast<float>(std::max(1, initSrc->height));
        sdW = maxEdge;
        sdH = maxEdge;
        if (srcAspect >= 1.0f) {
            sdH = alignTo64(static_cast<int32_t>(std::round(maxEdge / srcAspect)), 384, maxEdge);
        } else {
            sdW = alignTo64(static_cast<int32_t>(std::round(maxEdge * srcAspect)), 384, maxEdge);
        }
    }

    sd_img_gen_opt_t* imgOpt = sd_img_gen_opt_create();
    if (!imgOpt) {
        if (outError) *outError = "Failed to allocate sd_img_gen_opt_t";
        return ErrorCode::kOutOfMemory;
    }

    const std::string effectivePrompt = req.prompt.empty()
        ? "ultra detailed photograph, natural lighting, sharp focus, crisp texture, balanced colors, 4k"
        : req.prompt;
    const std::string effectiveNeg = req.negativePrompt.empty()
        ? "blurry, lowres, jpeg artifacts, distorted, deformed, oversaturated, cartoon, watermark"
        : req.negativePrompt;

    const char* samplerName = normalizeSamplerName(req.sampler);
    const char* schedulerName = normalizeSchedulerName(req.scheduler, samplerName);
    const int32_t steps = std::clamp(req.steps, 4, 40);
    const float cfg = clampf(req.cfgScale, 1.0f, 14.0f);
    const int32_t clipSkip = std::clamp(req.clipSkip, 1, 2);
    const int64_t seed = req.seed >= 0
        ? req.seed
        : static_cast<int64_t>(std::chrono::steady_clock::now().time_since_epoch().count() & 0x7FFFFFFFLL);
    if (outResolvedSeed) {
        *outResolvedSeed = seed;
    }

    if (sd_opt_set_string(imgOpt, "prompt", effectivePrompt.c_str()) != SD_STATUS_OK) {
        const char* err = sd_get_last_error();
        sd_opt_free(imgOpt);
        if (outError) *outError = err ? err : "Failed to set prompt";
        return ErrorCode::kInternalError;
    }
    trySetString(imgOpt, "negative_prompt", effectiveNeg.c_str());
    trySetInt(imgOpt, "width", sdW);
    trySetInt(imgOpt, "height", sdH);
    trySetInt(imgOpt, "seed", seed);
    trySetInt(imgOpt, "clip_skip", clipSkip);
    trySetInt(imgOpt, "sample.steps", steps);
    trySetFloat(imgOpt, "sample.guidance.txt_cfg", static_cast<double>(cfg));
    trySetString(imgOpt, "sample.method", samplerName);
    trySetString(imgOpt, "sample.scheduler", schedulerName);
    trySetBool(imgOpt, "vae_tiling.enabled", true);

    if (!req.loras.empty()) {
        std::vector<sd_lora_t> activeLoras;
        activeLoras.reserve(req.loras.size());
        for (const auto& l : req.loras) {
            if (l.path.empty() || l.weight <= 0.01f) continue;
            if (!fs::is_regular_file(l.path, ec)) continue;
            sd_lora_t lora{};
            lora.is_high_noise = false;
            lora.multiplier = clampf(l.weight, 0.05f, 1.5f);
            lora.path = l.path.c_str();
            activeLoras.push_back(lora);
        }
        if (!activeLoras.empty()) {
            if (sd_opt_set_loras(imgOpt, "loras", activeLoras.data(), activeLoras.size()) != SD_STATUS_OK) {
                SD_LOGI("Optional LoRA binding skipped: %s",
                        sd_get_last_error() ? sd_get_last_error() : "unsupported");
            }
        }
    }

    if (req.enableHiResFix) {
        trySetBool(imgOpt, "hires.enabled", true);
        trySetString(imgOpt, "hires.upscaler", "latent");
        trySetFloat(imgOpt, "hires.scale", static_cast<double>(clampf(req.hiResScale, 1.25f, 2.0f)));
        trySetInt(imgOpt, "hires.steps", std::clamp(req.hiResSteps, 4, 24));
        trySetFloat(imgOpt, "hires.denoising_strength", static_cast<double>(clampf(req.hiResDenoise, 0.15f, 0.65f)));
    }

    if (hasInit) {
        std::vector<uint8_t> initRgb;
        resizeToRgbU8(*initSrc, sdW, sdH, initRgb);

        int64_t shape[3] = {3, sdW, sdH};
        sd_tensor_t* initTensor = sd_tensor_create(
            SD_TENSOR_U8, 3, shape, initRgb.data(), initRgb.size());
        if (!initTensor) {
            sd_opt_free(imgOpt);
            if (outError) *outError = "Failed to allocate init_image tensor";
            return ErrorCode::kOutOfMemory;
        }

        const float strength = clampf(req.strength, 0.08f, req.preserveLayout ? 0.58f : 0.88f);
        trySetFloat(imgOpt, "strength", static_cast<double>(strength));

        const sd_status_t setInitStatus = sd_opt_set_tensor(imgOpt, "init_image", initTensor);
        if (req.preserveLayout && !gSdCache.controlNetPath.empty()) {
            trySetFloat(imgOpt, "control_strength", 0.78);
            if (sd_opt_set_tensor(imgOpt, "control_image", initTensor) != SD_STATUS_OK) {
                SD_LOGI("Optional control_image tensor key skipped");
            }
        }
        sd_tensor_free(initTensor);
        if (setInitStatus != SD_STATUS_OK) {
            const char* err = sd_get_last_error();
            sd_opt_free(imgOpt);
            if (outError) *outError = err ? err : "Failed to bind init_image tensor for Img2Img";
            return ErrorCode::kInternalError;
        }
    }

    sd_cancel_generation(gSdCache.ctx, SD_CANCEL_RESET);
    ProgressBridgeState progressState{
        gSdCache.ctx,
        isCancelled ? &isCancelled : nullptr,
        onStepProgress ? &onStepProgress : nullptr,
        steps,
    };
    sd_ctx_set_progress_callback(gSdCache.ctx, sdProgressBridge, &progressState, nullptr);

    if (hasInit) {
        gSdCurrentPhase.store(1, std::memory_order_relaxed);
        setSdLiveStatus("Đang chuẩn bị ảnh gốc cho Img2Img…");
    } else {
        gSdCurrentPhase.store(2, std::memory_order_relaxed);
        setSdLiveStatus("Đang chuẩn bị mã hóa prompt…");
    }

    sd_result_t* result = nullptr;
    const sd_status_t genStatus = sd_generate_image(gSdCache.ctx, imgOpt, &result);
    sd_ctx_set_progress_callback(gSdCache.ctx, nullptr, nullptr, nullptr);
    sd_opt_free(imgOpt);

    if (genStatus == SD_STATUS_CANCELLED) {
        if (result) sd_result_free(result);
        return ErrorCode::kCancelled;
    }

    if (genStatus != SD_STATUS_OK || !result || sd_result_get_image_count(result) == 0) {
        const char* err = sd_get_last_error();
        SD_LOGE("sd_generate_image failed: %s", err ? err : "no output image");
        if (result) sd_result_free(result);
        if (attempt == 0 && gSdCache.useGpu && gVulkanFaulted.load() && !(isCancelled && isCancelled())) {
            sd_ctx_free(gSdCache.ctx);
            gSdCache = SdContextCache{};
            gSdActiveHasCtx.store(false, std::memory_order_relaxed);
            gSdActiveUseGpu.store(false, std::memory_order_relaxed);
            gSdCurrentPhase.store(6, std::memory_order_relaxed);
            setSdLiveStatus("Vulkan lỗi shader → đang chuyển CPU NEON…");
            SD_LOGE("Vulkan execution failed (shader/device lost); latching session CPU NEON fallback and retrying once");
            continue;
        }
        if (outError) *outError = err ? err : "Stable Diffusion returned no image";
        return ErrorCode::kInternalError;
    }

    const sd_tensor_t* outTensor = sd_result_get_image(result, 0);
    if (!outTensor ||
        sd_tensor_type(outTensor) != SD_TENSOR_U8 ||
        sd_tensor_rank(outTensor) != 3) {
        sd_result_free(result);
        if (outError) *outError = "SD output tensor has invalid type or rank";
        return ErrorCode::kInternalError;
    }

    const int64_t outC = sd_tensor_dim(outTensor, 0);
    const int64_t outW = sd_tensor_dim(outTensor, 1);
    const int64_t outH = sd_tensor_dim(outTensor, 2);
    const size_t outBytes = sd_tensor_byte_size(outTensor);
    const uint8_t* outPixels = static_cast<const uint8_t*>(sd_tensor_data(outTensor));
    const size_t expectedBytes = (outC >= 3 && outW > 0 && outH > 0)
        ? static_cast<size_t>(outC) * static_cast<size_t>(outW) * static_cast<size_t>(outH)
        : 0u;
    if (!outPixels || expectedBytes == 0 || outBytes < expectedBytes) {
        sd_result_free(result);
        if (outError) *outError = "SD output tensor buffer is null or truncated";
        return ErrorCode::kInternalError;
    }

    if (!unpackTensorU8ToLinear(
            outPixels,
            static_cast<int32_t>(outC),
            static_cast<int32_t>(outW),
            static_cast<int32_t>(outH),
            dst)) {
        sd_result_free(result);
        if (outError) *outError = "Out of memory allocating SD output buffer";
        return ErrorCode::kOutOfMemory;
    }
    sd_result_free(result);

    if (isCancelled && isCancelled()) return ErrorCode::kCancelled;
    return ErrorCode::kOk;
    }
    return ErrorCode::kInternalError;
}

ErrorCode runStableDiffusionImg2Img(
    const ImageBuffer& src,
    ImageBuffer& dst,
    const SdImg2ImgRequest& req,
    std::string* outError,
    const CancelCheck& isCancelled,
    const std::function<void(int32_t step, int32_t totalSteps)>& onStepProgress) {
    SdGenerateRequest gen{
        .modelPath = req.modelPath,
        .controlNetPath = req.controlNetPath,
        .taesdPath = req.taesdPath,
        .vaePath = req.vaePath,
        .prompt = req.prompt,
        .negativePrompt = req.negativePrompt,
        .sampler = "euler_a",
        .scheduler = "karras",
        .width = req.width,
        .height = req.height,
        .steps = req.steps,
        .cfgScale = req.cfgScale,
        .strength = req.strength,
        .clipSkip = req.clipSkip,
        .seed = req.seed,
        .threads = req.threads,
        .useGpu = req.useGpu,
        .preserveLayout = req.preserveLayout,
        .lowMemoryMode = req.lowMemoryMode,
    };
    return runStableDiffusionGenerate(&src, dst, gen, nullptr, outError, isCancelled, onStepProgress);
}

bool isSdContextWarm() noexcept {
    std::lock_guard<std::mutex> lock(gSdMutex);
    return gSdCache.ctx != nullptr;
}

const char* getSdBackendLabel() noexcept {
#ifdef NEXO_SD_VULKAN
    return (gSdActiveHasCtx.load(std::memory_order_relaxed) && !gSdActiveUseGpu.load(std::memory_order_relaxed))
        ? "SD 1.5 CPU NEON"
        : "SD 1.5 Vulkan";
#else
    return "SD 1.5 CPU NEON";
#endif
}

std::string getSdLiveStatus() {
    std::lock_guard<std::mutex> statusLock(gSdStatusMutex);
    return gSdLiveStatus;
}

void releaseSdContext() noexcept {
    std::lock_guard<std::mutex> lock(gSdMutex);
    if (gSdCache.ctx != nullptr) {
        sd_ctx_free(gSdCache.ctx);
        gSdCache = SdContextCache{};
    }
    gSdActiveHasCtx.store(false, std::memory_order_relaxed);
    std::lock_guard<std::mutex> statusLock(gSdStatusMutex);
    gSdLiveStatus.clear();
}

}  // namespace nexo
