#pragma once

#include <functional>
#include <string>

#include "photo_types.hpp"

namespace nexo {

ErrorCode upscaleCatmullRom(
    const ImageBuffer& src,
    ImageBuffer& dst,
    int32_t dstWidth,
    int32_t dstHeight,
    int32_t tileSize,
    const CancelCheck& isCancelled,
    const std::function<void(int32_t done, int32_t total)>& onProgress);

ErrorCode applyBilateralDenoise(
    const ImageBuffer& src,
    ImageBuffer& dst,
    float strength,
    int32_t tileSize,
    const CancelCheck& isCancelled,
    const std::function<void(int32_t done, int32_t total)>& onProgress);

ErrorCode applyHdrPipeline(
    ImageBuffer& img,
    const EffectiveParams& params,
    const CancelCheck& isCancelled,
    const std::function<void(int32_t done, int32_t total)>& onProgress);

ErrorCode applyCasSharpen(
    const ImageBuffer& src,
    ImageBuffer& dst,
    float sharpness,
    const CancelCheck& isCancelled,
    const std::function<void(int32_t done, int32_t total)>& onProgress);

ErrorCode runPhotoPipeline(
    const uint8_t* srcRgba,
    int32_t srcWidth,
    int32_t srcHeight,
    int32_t srcStride,
    uint8_t* dstRgba,
    int32_t dstWidth,
    int32_t dstHeight,
    int32_t dstStride,
    const PhotoParams& params,
    const std::string& modelsRootDir,
    std::string* outBackendUsed,
    const CancelCheck& isCancelled,
    const ProgressCallback& onProgress,
    bool srcIsF16 = false,
    bool dstIsF16 = false);

/**
 * Lightweight native CPU/LUT/NEON throughput benchmark for adaptive device profiling.
 * Returns approximate megapixels processed per second.
 */
float runNativeMicroBenchmark() noexcept;

}  // namespace nexo
