#include "raw_decoder.hpp"

#include <algorithm>
#include <cmath>
#include <cstdint>

#ifdef NEXO_HAVE_LIBRAW
#include <libraw/libraw.h>
#endif

namespace nexo {

bool isLibRawRuntimeCompiled() noexcept {
#ifdef NEXO_HAVE_LIBRAW
    return true;
#else
    return false;
#endif
}

bool readRawDimensions(const std::string& filePath, int32_t& outWidth, int32_t& outHeight) noexcept {
    outWidth = 0;
    outHeight = 0;
#ifdef NEXO_HAVE_LIBRAW
    if (filePath.empty()) return false;
    libraw_data_t* raw = libraw_init(0);
    if (!raw) return false;
    bool ok = false;
    if (libraw_open_file(raw, filePath.c_str()) == LIBRAW_SUCCESS) {
        const int32_t w = raw->sizes.iwidth > 0 ? raw->sizes.iwidth : raw->sizes.width;
        const int32_t h = raw->sizes.iheight > 0 ? raw->sizes.iheight : raw->sizes.height;
        if (w > 0 && h > 0) {
            const int flip = raw->sizes.flip;
            if (flip == 5 || flip == 6) {
                outWidth = h;
                outHeight = w;
            } else {
                outWidth = w;
                outHeight = h;
            }
            ok = true;
        }
    }
    libraw_close(raw);
    return ok;
#else
    (void)filePath;
    return false;
#endif
}

ErrorCode decodeRawToBitmap(
    const std::string& filePath,
    uint8_t* dstBytes,
    int32_t dstWidth,
    int32_t dstHeight,
    int32_t dstStride,
    bool dstIsF16,
    bool useDhtDemosaic) {
#ifdef NEXO_HAVE_LIBRAW
    if (filePath.empty() || !dstBytes || dstWidth <= 0 || dstHeight <= 0) {
        return ErrorCode::kInvalidBitmap;
    }

    libraw_data_t* raw = libraw_init(0);
    if (!raw) return ErrorCode::kOutOfMemory;

    // 16-bit linear camera-WB demosaic with AHD (3) or DHT (11)
    raw->params.use_camera_wb = 1;
    raw->params.use_auto_wb = 0;
    raw->params.output_bps = 16;
    raw->params.output_color = 1;  // sRGB primaries (linear gamma below)
    raw->params.gamm[0] = 1.0;
    raw->params.gamm[1] = 1.0;
    raw->params.no_auto_bright = 1;
    raw->params.user_qual = useDhtDemosaic ? 11 : 3;
    raw->params.highlight = 1;     // Recover unclipped highlights smoothly

    int ret = libraw_open_file(raw, filePath.c_str());
    if (ret != LIBRAW_SUCCESS) {
        libraw_close(raw);
        return ErrorCode::kIoError;
    }
    ret = libraw_unpack(raw);
    if (ret != LIBRAW_SUCCESS) {
        libraw_recycle(raw);
        libraw_close(raw);
        return ErrorCode::kIoError;
    }
    ret = libraw_dcraw_process(raw);
    if (ret != LIBRAW_SUCCESS) {
        libraw_recycle(raw);
        libraw_close(raw);
        return ErrorCode::kInternalError;
    }

    int errCode = 0;
    libraw_processed_image_t* img = libraw_dcraw_make_mem_image(raw, &errCode);
    if (!img || img->type != LIBRAW_IMAGE_BITMAP || img->colors < 3 || img->bits != 16) {
        if (img) libraw_dcraw_clear_mem(img);
        libraw_recycle(raw);
        libraw_close(raw);
        return ErrorCode::kInternalError;
    }

    const int32_t srcW = img->width;
    const int32_t srcH = img->height;
    const int32_t ch = img->colors;
    const auto* src16 = reinterpret_cast<const uint16_t*>(img->data);
    constexpr float kInv65535 = 1.0f / 65535.0f;

    for (int32_t y = 0; y < dstHeight; ++y) {
        const float sy = (static_cast<float>(y) + 0.5f) * static_cast<float>(srcH) / static_cast<float>(dstHeight) - 0.5f;
        const int32_t y0 = std::clamp(static_cast<int32_t>(std::floor(sy)), 0, srcH - 1);
        const int32_t y1 = std::min(y0 + 1, srcH - 1);
        const float wy = clampf(sy - static_cast<float>(y0), 0.0f, 1.0f);

        uint8_t* dstRow = dstBytes + static_cast<size_t>(y) * static_cast<size_t>(dstStride);
        for (int32_t x = 0; x < dstWidth; ++x) {
            const float sx = (static_cast<float>(x) + 0.5f) * static_cast<float>(srcW) / static_cast<float>(dstWidth) - 0.5f;
            const int32_t x0 = std::clamp(static_cast<int32_t>(std::floor(sx)), 0, srcW - 1);
            const int32_t x1 = std::min(x0 + 1, srcW - 1);
            const float wx = clampf(sx - static_cast<float>(x0), 0.0f, 1.0f);

            const auto sampleLin = [&](int32_t c) noexcept -> float {
                const float v00 = src16[(static_cast<size_t>(y0) * srcW + x0) * ch + c] * kInv65535;
                const float v10 = src16[(static_cast<size_t>(y0) * srcW + x1) * ch + c] * kInv65535;
                const float v01 = src16[(static_cast<size_t>(y1) * srcW + x0) * ch + c] * kInv65535;
                const float v11 = src16[(static_cast<size_t>(y1) * srcW + x1) * ch + c] * kInv65535;
                return lerpf(lerpf(v00, v10, wx), lerpf(v01, v11, wx), wy);
            };

            const float r = sampleLin(0);
            const float g = sampleLin(1);
            const float b = sampleLin(2);

            if (dstIsF16) {
                auto* out16 = reinterpret_cast<uint16_t*>(dstRow) + x * 4;
                out16[0] = floatToHalf(linearToSrgb(r));
                out16[1] = floatToHalf(linearToSrgb(g));
                out16[2] = floatToHalf(linearToSrgb(b));
                out16[3] = floatToHalf(1.0f);
            } else {
                uint8_t* out8 = dstRow + x * 4;
                out8[0] = color_lut::linearToSrgbByte(r);
                out8[1] = color_lut::linearToSrgbByte(g);
                out8[2] = color_lut::linearToSrgbByte(b);
                out8[3] = 255u;
            }
        }
    }

    libraw_dcraw_clear_mem(img);
    libraw_recycle(raw);
    libraw_close(raw);
    return ErrorCode::kOk;
#else
    (void)filePath;
    (void)dstBytes;
    (void)dstWidth;
    (void)dstHeight;
    (void)dstStride;
    (void)dstIsF16;
    (void)useDhtDemosaic;
    return ErrorCode::kRuntimeUnavailable;
#endif
}

}  // namespace nexo
