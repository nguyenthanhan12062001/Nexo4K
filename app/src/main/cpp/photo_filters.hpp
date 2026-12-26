#pragma once

#include <cmath>
#include <vector>

#include "photo_types.hpp"

namespace nexo {

// Note: photo_types.hpp uses std::vector and std::pow, so ensure includes precede it in consumers.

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
    const CancelCheck& isCancelled,
    const ProgressCallback& onProgress);

}  // namespace nexo
