#pragma once

#include <cstdint>

#include "photo_types.hpp"

namespace nexo {

struct VideoFrameParams {
    bool sharpenAndDeband = true;
    bool hdrBoost = true;
    float sharpenStrength = 0.60f;
    float hdrStrength = 0.50f;
    float debandStrength = 0.35f;
};

/**
 * Enhances a single packed RGBA_8888 video frame in-place/into dst using parallel C++20 waves:
 * optional deband smoothing, adaptive HDR ACES Filmic tone mapping + vibrance, and AMD FidelityFX CAS.
 */
ErrorCode enhanceVideoFrameRgba(
    const uint8_t* srcRgba,
    uint8_t* dstRgba,
    int32_t width,
    int32_t height,
    int32_t strideBytes,
    const VideoFrameParams& params);

/**
 * Motion-compensated temporal frame interpolation between prevRgba and currRgba (alpha in [0, 1]).
 * Uses bidirectional 8x8 block matching with diamond/cross search and occlusion-aware SAD blending.
 */
ErrorCode interpolateVideoFrameRgba(
    const uint8_t* prevRgba,
    const uint8_t* currRgba,
    uint8_t* dstRgba,
    int32_t width,
    int32_t height,
    int32_t strideBytes,
    float alpha);

/**
 * Converts packed RGBA_8888 pixels into BT.601 limited-range YUV420 bytes for MediaCodec encoders.
 * semiPlanar = true  -> NV12 (Y plane, interleaved UV plane)
 * semiPlanar = false -> I420 (Y plane, U plane, V plane)
 */
ErrorCode convertRgbaToYuv420(
    const uint8_t* srcRgba,
    uint8_t* yuvOut,
    int32_t width,
    int32_t height,
    int32_t srcStrideBytes,
    bool semiPlanar);

}  // namespace nexo
