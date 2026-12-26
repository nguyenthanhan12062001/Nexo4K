#include "photo_filters.hpp"
#include "photo_parallel.hpp"

#include <algorithm>
#include <cmath>
#include <new>

namespace nexo {
namespace {

inline int32_t clampIdx(int32_t x, int32_t maxVal) noexcept {
    return x < 0 ? 0 : (x >= maxVal ? maxVal - 1 : x);
}

inline void catmullRomWeights(float t, float w[4]) noexcept {
    const float t2 = t * t;
    const float t3 = t2 * t;
    w[0] = -0.5f * t + t2 - 0.5f * t3;
    w[1] = 1.0f - 2.5f * t2 + 1.5f * t3;
    w[2] = 0.5f * t + 2.0f * t2 - 1.5f * t3;
    w[3] = -0.5f * t2 + 0.5f * t3;
}

}  // namespace

ErrorCode upscaleCatmullRom(
    const ImageBuffer& src,
    ImageBuffer& dst,
    int32_t dstWidth,
    int32_t dstHeight,
    int32_t tileSize,
    const CancelCheck& isCancelled,
    const std::function<void(int32_t done, int32_t total)>& onProgress) {
    if (src.width <= 0 || src.height <= 0 || dstWidth <= 0 || dstHeight <= 0) {
        return ErrorCode::kInvalidBitmap;
    }

    if (src.width == dstWidth && src.height == dstHeight) {
        dst = src;
        if (onProgress) onProgress(1, 1);
        return ErrorCode::kOk;
    }

    try {
        ImageBuffer horiz;
        if (!horiz.allocate(dstWidth, src.height)) return ErrorCode::kOutOfMemory;
        if (!dst.allocate(dstWidth, dstHeight)) return ErrorCode::kOutOfMemory;

        const int32_t rowChunk = std::max(32, tileSize / 4);
        const int32_t pass1Chunks = (src.height + rowChunk - 1) / rowChunk;
        const int32_t pass2Chunks = (dstHeight + rowChunk - 1) / rowChunk;
        const int32_t totalChunks = pass1Chunks + pass2Chunks;

        const float scaleX = static_cast<float>(src.width) / static_cast<float>(dstWidth);
        const float scaleY = static_cast<float>(src.height) / static_cast<float>(dstHeight);

        std::vector<int32_t> xIdx(static_cast<size_t>(dstWidth) * 4u);
        std::vector<float> xW(static_cast<size_t>(dstWidth) * 4u);
        for (int32_t x = 0; x < dstWidth; ++x) {
            const float sx = (static_cast<float>(x) + 0.5f) * scaleX - 0.5f;
            const int32_t ix = static_cast<int32_t>(std::floor(sx));
            const float frac = sx - static_cast<float>(ix);
            float w[4];
            catmullRomWeights(frac, w);
            for (int k = 0; k < 4; ++k) {
                xIdx[static_cast<size_t>(x) * 4u + k] = clampIdx(ix - 1 + k, src.width);
                xW[static_cast<size_t>(x) * 4u + k] = w[k];
            }
        }

        const bool ok1 = parallelRowWaves(
            src.height,
            rowChunk,
            isCancelled,
            onProgress,
            0,
            totalChunks,
            [&](int32_t yStart, int32_t yEnd) {
                for (int32_t y = yStart; y < yEnd; ++y) {
                    const size_t srcRow = static_cast<size_t>(y) * src.width;
                    const size_t dstRow = static_cast<size_t>(y) * dstWidth;
                    for (int32_t x = 0; x < dstWidth; ++x) {
                        const size_t o = static_cast<size_t>(x) * 4u;
                        float sr = 0.0f, sg = 0.0f, sb = 0.0f, sa = 0.0f;
                        for (int k = 0; k < 4; ++k) {
                            const size_t si = srcRow + xIdx[o + k];
                            const float wk = xW[o + k];
                            sr += src.r[si] * wk;
                            sg += src.g[si] * wk;
                            sb += src.b[si] * wk;
                            sa += static_cast<float>(src.a[si]) * wk;
                        }
                        const size_t di = dstRow + x;
                        horiz.r[di] = clampf(sr, 0.0f, 1.0f);
                        horiz.g[di] = clampf(sg, 0.0f, 1.0f);
                        horiz.b[di] = clampf(sb, 0.0f, 1.0f);
                        horiz.a[di] = static_cast<uint8_t>(clampf(sa + 0.5f, 0.0f, 255.0f));
                    }
                }
            });
        if (!ok1) return ErrorCode::kCancelled;

        const bool ok2 = parallelRowWaves(
            dstHeight,
            rowChunk,
            isCancelled,
            onProgress,
            pass1Chunks,
            totalChunks,
            [&](int32_t yStart, int32_t yEnd) {
                for (int32_t y = yStart; y < yEnd; ++y) {
                    const float sy = (static_cast<float>(y) + 0.5f) * scaleY - 0.5f;
                    const int32_t iy = static_cast<int32_t>(std::floor(sy));
                    const float frac = sy - static_cast<float>(iy);
                    float wy[4];
                    catmullRomWeights(frac, wy);

                    const size_t row0 = static_cast<size_t>(clampIdx(iy - 1, src.height)) * dstWidth;
                    const size_t row1 = static_cast<size_t>(clampIdx(iy + 0, src.height)) * dstWidth;
                    const size_t row2 = static_cast<size_t>(clampIdx(iy + 1, src.height)) * dstWidth;
                    const size_t row3 = static_cast<size_t>(clampIdx(iy + 2, src.height)) * dstWidth;
                    const size_t dstRow = static_cast<size_t>(y) * dstWidth;

                    for (int32_t x = 0; x < dstWidth; ++x) {
                        const float r = horiz.r[row0 + x] * wy[0] + horiz.r[row1 + x] * wy[1] +
                                        horiz.r[row2 + x] * wy[2] + horiz.r[row3 + x] * wy[3];
                        const float g = horiz.g[row0 + x] * wy[0] + horiz.g[row1 + x] * wy[1] +
                                        horiz.g[row2 + x] * wy[2] + horiz.g[row3 + x] * wy[3];
                        const float b = horiz.b[row0 + x] * wy[0] + horiz.b[row1 + x] * wy[1] +
                                        horiz.b[row2 + x] * wy[2] + horiz.b[row3 + x] * wy[3];
                        const float a = static_cast<float>(horiz.a[row0 + x]) * wy[0] +
                                        static_cast<float>(horiz.a[row1 + x]) * wy[1] +
                                        static_cast<float>(horiz.a[row2 + x]) * wy[2] +
                                        static_cast<float>(horiz.a[row3 + x]) * wy[3];
                        const size_t di = dstRow + x;
                        dst.r[di] = clampf(r, 0.0f, 1.0f);
                        dst.g[di] = clampf(g, 0.0f, 1.0f);
                        dst.b[di] = clampf(b, 0.0f, 1.0f);
                        dst.a[di] = static_cast<uint8_t>(clampf(a + 0.5f, 0.0f, 255.0f));
                    }
                }
            });
        if (!ok2) return ErrorCode::kCancelled;

        return ErrorCode::kOk;
    } catch (const std::bad_alloc&) {
        return ErrorCode::kOutOfMemory;
    }
}

ErrorCode applyBilateralDenoise(
    const ImageBuffer& src,
    ImageBuffer& dst,
    float strength,
    int32_t tileSize,
    const CancelCheck& isCancelled,
    const std::function<void(int32_t done, int32_t total)>& onProgress) {
    if (strength <= 0.02f) {
        dst = src;
        if (onProgress) onProgress(1, 1);
        return ErrorCode::kOk;
    }

    try {
        if (!dst.allocate(src.width, src.height)) return ErrorCode::kOutOfMemory;
        const int32_t radius = (strength >= 0.45f) ? 2 : 1;
        const float sigmaSpace = (radius == 2) ? 1.5f : 1.0f;
        const float sigmaRange = lerpf(0.03f, 0.14f, clampf(strength, 0.0f, 1.0f));
        const float invTwoSpace2 = 1.0f / (2.0f * sigmaSpace * sigmaSpace);
        const float invTwoRange2 = 1.0f / (2.0f * sigmaRange * sigmaRange);

        const int32_t kSize = radius * 2 + 1;
        std::vector<float> spatial(static_cast<size_t>(kSize * kSize));
        for (int32_t dy = -radius; dy <= radius; ++dy) {
            for (int32_t dx = -radius; dx <= radius; ++dx) {
                const float d2 = static_cast<float>(dx * dx + dy * dy);
                spatial[(dy + radius) * kSize + (dx + radius)] = std::exp(-d2 * invTwoSpace2);
            }
        }

        const int32_t rowChunk = std::max(24, tileSize / 4);
        const int32_t totalChunks = (src.height + rowChunk - 1) / rowChunk;

        const bool ok = parallelRowWaves(
            src.height,
            rowChunk,
            isCancelled,
            onProgress,
            0,
            totalChunks,
            [&](int32_t yStart, int32_t yEnd) {
                for (int32_t y = yStart; y < yEnd; ++y) {
                    const size_t row = static_cast<size_t>(y) * src.width;
                    for (int32_t x = 0; x < src.width; ++x) {
                        const size_t ci = row + x;
                        const float cr = src.r[ci];
                        const float cg = src.g[ci];
                        const float cb = src.b[ci];
                        const float cLum = 0.2126f * cr + 0.7152f * cg + 0.0722f * cb;

                        float sumR = 0.0f, sumG = 0.0f, sumB = 0.0f, sumW = 0.0f;
                        for (int32_t dy = -radius; dy <= radius; ++dy) {
                            const int32_t ny = clampIdx(y + dy, src.height);
                            const size_t nRow = static_cast<size_t>(ny) * src.width;
                            const int32_t kRow = (dy + radius) * kSize;
                            for (int32_t dx = -radius; dx <= radius; ++dx) {
                                const int32_t nx = clampIdx(x + dx, src.width);
                                const size_t ni = nRow + nx;
                                const float nr = src.r[ni];
                                const float ng = src.g[ni];
                                const float nb = src.b[ni];
                                const float nLum = 0.2126f * nr + 0.7152f * ng + 0.0722f * nb;
                                const float dl = nLum - cLum;
                                const float w = spatial[kRow + (dx + radius)] *
                                                std::exp(-(dl * dl) * invTwoRange2);
                                sumR += nr * w;
                                sumG += ng * w;
                                sumB += nb * w;
                                sumW += w;
                            }
                        }
                        const float invW = sumW > 1e-6f ? (1.0f / sumW) : 1.0f;
                        dst.r[ci] = lerpf(cr, sumR * invW, clampf(strength * 0.9f, 0.0f, 1.0f));
                        dst.g[ci] = lerpf(cg, sumG * invW, clampf(strength * 0.9f, 0.0f, 1.0f));
                        dst.b[ci] = lerpf(cb, sumB * invW, clampf(strength * 0.9f, 0.0f, 1.0f));
                        dst.a[ci] = src.a[ci];
                    }
                }
            });
        return ok ? ErrorCode::kOk : ErrorCode::kCancelled;
    } catch (const std::bad_alloc&) {
        return ErrorCode::kOutOfMemory;
    }
}

}  // namespace nexo
