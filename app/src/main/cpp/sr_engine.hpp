#pragma once

#include <cstdint>
#include <functional>
#include <string>

#include "model_registry.hpp"
#include "photo_types.hpp"

namespace nexo {

/**
 * Returns true if libnexo4k_native.so was compiled with Tencent/ncnn Vulkan FP16 support.
 */
bool isNcnnRuntimeCompiled() noexcept;

/**
 * Runs real tiled Real-ESRGAN / AnimeVideoV3 neural super-resolution via ncnn::Net + Vulkan FP16
 * with prepadding=10 and smooth cosine overlap feathering (zero tile seams, low Adreno 642L VRAM).
 * Returns kRuntimeUnavailable if compiled without ncnn, or kModelMissing if .param/.bin are missing.
 */
ErrorCode runNcnnSuperResolution(
    const ImageBuffer& src,
    ImageBuffer& dst,
    const SrModelPaths& model,
    int32_t tileSize,
    bool useGpu,
    const CancelCheck& isCancelled,
    const std::function<void(int32_t done, int32_t total)>& onProgress);

/**
 * Releases any cached ncnn::Net instance and frees Vulkan/CPU buffers.
 */
void releaseSrCache() noexcept;

}  // namespace nexo
