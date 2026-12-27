#pragma once

#include <cstdint>
#include <string>

#include "photo_types.hpp"

namespace nexo {

/**
 * Returns true when this binary was compiled with LibRaw (`NEXO_ENABLE_LIBRAW=ON`).
 */
bool isLibRawRuntimeCompiled() noexcept;

/**
 * Reads RAW image (DNG/CR2/NEF/ARW/ORF/RW2/RAF) dimensions without full demosaicing.
 */
bool readRawDimensions(const std::string& filePath, int32_t& outWidth, int32_t& outHeight) noexcept;

/**
 * Decodes a RAW image file with LibRaw 16-bit linear AHD (`user_qual=3`) or DHT (`user_qual=11`)
 * demosaicing directly into a caller-allocated RGBA_8888 or RGBA_F16 bitmap buffer.
 */
ErrorCode decodeRawToBitmap(
    const std::string& filePath,
    uint8_t* dstBytes,
    int32_t dstWidth,
    int32_t dstHeight,
    int32_t dstStride,
    bool dstIsF16,
    bool useDhtDemosaic);

}  // namespace nexo
