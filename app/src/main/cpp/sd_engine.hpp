#pragma once

#include <cstdint>
#include <functional>
#include <string>
#include <vector>

#include "photo_types.hpp"

namespace nexo {

struct SdLoraSpec {
    std::string path;
    float weight = 1.0f;
};

struct SdImg2ImgRequest {
    std::string modelPath;
    std::string controlNetPath;
    std::string taesdPath;
    std::string vaePath;
    std::string prompt;
    std::string negativePrompt;
    int32_t width = 512;
    int32_t height = 512;
    int32_t steps = 16;
    float cfgScale = 6.5f;
    float strength = 0.45f;
    int32_t clipSkip = 1;
    int64_t seed = -1;
    int32_t threads = 4;
    bool useGpu = true;
    bool preserveLayout = true;
    bool lowMemoryMode = false;
};

struct SdGenerateRequest {
    std::string modelPath;
    std::string controlNetPath;
    std::string taesdPath;
    std::string vaePath;
    std::string prompt;
    std::string negativePrompt;
    std::vector<SdLoraSpec> loras;
    std::string sampler = "euler_a";      // "euler_a", "dpm++2m", "lcm"
    std::string scheduler = "karras";     // "karras", "lcm", "discrete"
    int32_t width = 512;
    int32_t height = 512;
    int32_t steps = 18;
    float cfgScale = 7.0f;
    float strength = 0.45f;               // Used only when initSrc != nullptr
    int32_t clipSkip = 1;                 // 1 = photorealistic, 2 = anime
    int64_t seed = -1;
    int32_t threads = 4;
    bool useGpu = true;
    bool preserveLayout = false;
    bool lowMemoryMode = false;
    bool enableHiResFix = false;
    float hiResScale = 1.5f;
    int32_t hiResSteps = 8;
    float hiResDenoise = 0.35f;
};

/**
 * Unified Stable Diffusion 1.5 generator (Txt2Img when initSrc == nullptr, Img2Img otherwise)
 * using leejet/stable-diffusion.cpp C API (`sd_ctx_opt_t` / `sd_img_gen_opt_t`).
 */
ErrorCode runStableDiffusionGenerate(
    const ImageBuffer* initSrc,
    ImageBuffer& dst,
    const SdGenerateRequest& req,
    int64_t* outResolvedSeed,
    std::string* outError,
    const CancelCheck& isCancelled,
    const std::function<void(int32_t step, int32_t totalSteps)>& onStepProgress);

/**
 * Runs real on-device Stable Diffusion 1.5 Img2Img inference using leejet/stable-diffusion.cpp.
 * Caches the loaded sd_ctx_t across runs until modelPath/useGpu/vaePath changes or releaseSdContext() is called.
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
 * Returns a real-time, non-blocking snapshot of the active SD backend and stage
 * (e.g. "CPU NEON · 8T · UNet đang tính bước 1/12"). Safe to poll during inference.
 */
std::string getSdLiveStatus();

/**
 * Releases any cached sd_ctx_t and frees all model/VRAM allocations.
 */
void releaseSdContext() noexcept;

}  // namespace nexo
