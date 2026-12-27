#pragma once

#include <cstdint>
#include <string>

#include "photo_types.hpp"

namespace nexo {

/**
 * Returns true if libnexo4k_native.so was compiled with NCNN RIFE v4.6 support.
 */
bool isRifeRuntimeCompiled() noexcept;

/**
 * Runs real NCNN RIFE v4.6 frame interpolation between packed RGBA_8888 frames.
 * Returns kRuntimeUnavailable when NCNN isn't linked, or kModelMissing when flownet.param/.bin
 * are not present in <modelsRootDir>/video_rife/.
 */
ErrorCode runNcnnRifeInterpolation(
    const uint8_t* prevRgba,
    const uint8_t* currRgba,
    uint8_t* dstRgba,
    int32_t width,
    int32_t height,
    int32_t strideBytes,
    float alpha,
    const std::string& modelsRootDir,
    bool useGpu);

void releaseRifeCache() noexcept;

}  // namespace nexo
