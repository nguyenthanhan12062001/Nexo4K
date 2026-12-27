#pragma once

#include <cstdint>
#include <functional>
#include <string>

#include "photo_types.hpp"

namespace nexo {

struct SdImg2ImgRequest {
    std::string modelPath;
    std::string controlNetPath;
    std::string taesdPath;
    std::string prompt;
    std::string negativePrompt;
    int32_t width = 512;
    int32_t height = 512;
    int32_t steps = 16;
    float cfgScale = 6.5f;
    float strength = 0.45f;
    int64_t seed = -1;
    int32_t threads = 4;
    bool useGpu = true;
    bool preserveLayout = true;
    bool lowMemoryMode = false;
};

/**
 * Runs real on-device Stable Diffusion 1.5 Img2Img inference using leejet/stable-diffusion.cpp.
 * Caches the loaded sd_ctx_t across runs until modelPath/useGpu changes or releaseSdContext() is called.
 * Returns kOk on success, kModelMissing if modelPath cannot be opened, kOutOfMemory on allocation failure,
 * or kInternalError if stable-diffusion.cpp reports an error. Never fakes output.
 */
ErrorCode runStableDiffusionImg2Img(
    const ImageBuffer& src,
    ImageBuffer& dst,
    const SdImg2ImgRequest& req,
    std::string* outError,
    const CancelCheck& isCancelled,
    const std::function<void(int32_t step, int32_t totalSteps)>& onStepProgress);

/**
 * Returns true if an sd_ctx_t is currently warm in memory.
 */
bool isSdContextWarm() noexcept;

/**
 * Returns a concise human-readable label of the active SD runtime backend
 * (e.g. "SD 1.5 Vulkan" or "SD 1.5 CPU NEON").
 */
const char* getSdBackendLabel() noexcept;

/**
 * Releases any cached sd_ctx_t and frees all model/VRAM allocations.
 */
void releaseSdContext() noexcept;

}  // namespace nexo
