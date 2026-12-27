#include "photo_filters.hpp"
#include "photo_parallel.hpp"

#include <algorithm>
#include <array>
#include <cmath>
#include <new>

#if defined(__ARM_NEON) || defined(__ARM_NEON__)
#include <arm_neon.h>
#endif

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

constexpr int32_t kRangeLutSize = 512;
constexpr float kRangeLutMaxDiff2 = 1.0f;

std::array<float, kRangeLutSize + 1> buildRangeGaussianLut(float sigmaRange) noexcept {
    std::array<float, kRangeLutSize + 1> lut{};
    const float invTwoSigma2 = 1.0f / (2.0f * std::max(1e-4f, sigmaRange * sigmaRange));
    for (int32_t i = 0; i <= kRangeLutSize; ++i) {
        const float d2 = (static_cast<float>(i) / static_cast<float>(kRangeLutSize)) * kRangeLutMaxDiff2;
        lut[static_cast<size_t>(i)] = std::exp(-d2 * invTwoSigma2);
    }
    return lut;
}

inline float lookupRangeWeight(const std::array<float, kRangeLutSize + 1>& lut, float diff2) noexcept {
    if (diff2 >= kRangeLutMaxDiff2) return lut[kRangeLutSize];
    if (diff2 <= 0.0f) return 1.0f;
    const int32_t idx = static_cast<int32_t>(diff2 * static_cast<float>(kRangeLutSize));
    return lut[static_cast<size_t>(std::clamp(idx, 0, kRangeLutSize))];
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

        const int32_t rowChunk = std::max(24, tileSize / 8);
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
                        const size_t i0 = srcRow + xIdx[o + 0];
                        const size_t i1 = srcRow + xIdx[o + 1];
                        const size_t i2 = srcRow + xIdx[o + 2];
                        const size_t i3 = srcRow + xIdx[o + 3];
                        const float w0 = xW[o + 0], w1 = xW[o + 1], w2 = xW[o + 2], w3 = xW[o + 3];
                        const size_t di = dstRow + x;
                        horiz.r[di] = clampf(src.r[i0] * w0 + src.r[i1] * w1 + src.r[i2] * w2 + src.r[i3] * w3, 0.0f, 1.0f);
                        horiz.g[di] = clampf(src.g[i0] * w0 + src.g[i1] * w1 + src.g[i2] * w2 + src.g[i3] * w3, 0.0f, 1.0f);
                        horiz.b[di] = clampf(src.b[i0] * w0 + src.b[i1] * w1 + src.b[i2] * w2 + src.b[i3] * w3, 0.0f, 1.0f);
                        const float sa = static_cast<float>(src.a[i0]) * w0 + static_cast<float>(src.a[i1]) * w1 +
                                         static_cast<float>(src.a[i2]) * w2 + static_cast<float>(src.a[i3]) * w3;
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

                    int32_t x = 0;
#if defined(__ARM_NEON) || defined(__ARM_NEON__)
                    const float32x4_t vwy0 = vdupq_n_f32(wy[0]);
                    const float32x4_t vwy1 = vdupq_n_f32(wy[1]);
                    const float32x4_t vwy2 = vdupq_n_f32(wy[2]);
                    const float32x4_t vwy3 = vdupq_n_f32(wy[3]);
                    const float32x4_t vzero = vdupq_n_f32(0.0f);
                    const float32x4_t vone = vdupq_n_f32(1.0f);
                    for (; x + 4 <= dstWidth; x += 4) {
                        float32x4_t vr = vmulq_f32(vld1q_f32(horiz.r.data() + row0 + x), vwy0);
                        vr = vmlaq_f32(vr, vld1q_f32(horiz.r.data() + row1 + x), vwy1);
                        vr = vmlaq_f32(vr, vld1q_f32(horiz.r.data() + row2 + x), vwy2);
                        vr = vmlaq_f32(vr, vld1q_f32(horiz.r.data() + row3 + x), vwy3);
                        vst1q_f32(dst.r.data() + dstRow + x, vminq_f32(vmaxq_f32(vr, vzero), vone));

                        float32x4_t vg = vmulq_f32(vld1q_f32(horiz.g.data() + row0 + x), vwy0);
                        vg = vmlaq_f32(vg, vld1q_f32(horiz.g.data() + row1 + x), vwy1);
                        vg = vmlaq_f32(vg, vld1q_f32(horiz.g.data() + row2 + x), vwy2);
                        vg = vmlaq_f32(vg, vld1q_f32(horiz.g.data() + row3 + x), vwy3);
                        vst1q_f32(dst.g.data() + dstRow + x, vminq_f32(vmaxq_f32(vg, vzero), vone));

                        float32x4_t vb = vmulq_f32(vld1q_f32(horiz.b.data() + row0 + x), vwy0);
                        vb = vmlaq_f32(vb, vld1q_f32(horiz.b.data() + row1 + x), vwy1);
                        vb = vmlaq_f32(vb, vld1q_f32(horiz.b.data() + row2 + x), vwy2);
                        vb = vmlaq_f32(vb, vld1q_f32(horiz.b.data() + row3 + x), vwy3);
                        vst1q_f32(dst.b.data() + dstRow + x, vminq_f32(vmaxq_f32(vb, vzero), vone));

                        for (int k = 0; k < 4; ++k) {
                            const size_t xi = static_cast<size_t>(x + k);
                            const float a = static_cast<float>(horiz.a[row0 + xi]) * wy[0] +
                                            static_cast<float>(horiz.a[row1 + xi]) * wy[1] +
                                            static_cast<float>(horiz.a[row2 + xi]) * wy[2] +
                                            static_cast<float>(horiz.a[row3 + xi]) * wy[3];
                            dst.a[dstRow + xi] = static_cast<uint8_t>(clampf(a + 0.5f, 0.0f, 255.0f));
                        }
                    }
#endif
                    for (; x < dstWidth; ++x) {
                        const size_t di = dstRow + x;
                        dst.r[di] = clampf(
                            horiz.r[row0 + x] * wy[0] + horiz.r[row1 + x] * wy[1] +
                            horiz.r[row2 + x] * wy[2] + horiz.r[row3 + x] * wy[3], 0.0f, 1.0f);
                        dst.g[di] = clampf(
                            horiz.g[row0 + x] * wy[0] + horiz.g[row1 + x] * wy[1] +
                            horiz.g[row2 + x] * wy[2] + horiz.g[row3 + x] * wy[3], 0.0f, 1.0f);
                        dst.b[di] = clampf(
                            horiz.b[row0 + x] * wy[0] + horiz.b[row1 + x] * wy[1] +
                            horiz.b[row2 + x] * wy[2] + horiz.b[row3 + x] * wy[3], 0.0f, 1.0f);
                        const float a = static_cast<float>(horiz.a[row0 + x]) * wy[0] +
                                        static_cast<float>(horiz.a[row1 + x]) * wy[1] +
                                        static_cast<float>(horiz.a[row2 + x]) * wy[2] +
                                        static_cast<float>(horiz.a[row3 + x]) * wy[3];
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

/**
 * Decoupled Luma / Chroma Bilateral Denoise using precomputed spatial & range Gaussian LUTs.
 * Eliminates per-pixel std::exp() calls and suppresses color speckle aggressively while
 * preserving crisp luminance texture.
 */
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
        const int32_t w = src.width;
        const int32_t h = src.height;
        const size_t n = src.pixelCount();
        if (!dst.allocate(w, h)) return ErrorCode::kOutOfMemory;

        const float s = clampf(strength, 0.0f, 1.0f);
        const int32_t radius = (s >= 0.45f) ? 2 : 1;
        const float sigmaSpace = (radius == 2) ? 1.5f : 1.0f;
        const float sigmaLuma = lerpf(0.025f, 0.11f, s);
        const float sigmaChroma = lerpf(0.05f, 0.22f, s);
        const float invTwoSpace2 = 1.0f / (2.0f * sigmaSpace * sigmaSpace);

        const auto lumaLut = buildRangeGaussianLut(sigmaLuma);
        const auto chromaLut = buildRangeGaussianLut(sigmaChroma);

        const int32_t kSize = radius * 2 + 1;
        std::vector<float> spatial(static_cast<size_t>(kSize * kSize));
        for (int32_t dy = -radius; dy <= radius; ++dy) {
            for (int32_t dx = -radius; dx <= radius; ++dx) {
                const float d2 = static_cast<float>(dx * dx + dy * dy);
                spatial[static_cast<size_t>((dy + radius) * kSize + (dx + radius))] = std::exp(-d2 * invTwoSpace2);
            }
        }

        // Precompute Y, Co, Cg (fast reversible linear opponent space) for decoupled filtering.
        std::vector<float> lum(n), co(n), cg(n);
        const int32_t rowChunk = std::max(24, tileSize / 8);
        const int32_t yChunks = (h + rowChunk - 1) / rowChunk;

        const bool okPrep = parallelRowWaves(
            h,
            rowChunk * 2,
            isCancelled,
            nullptr,
            0,
            1,
            [&](int32_t yStart, int32_t yEnd) {
                for (int32_t y = yStart; y < yEnd; ++y) {
                    const size_t row = static_cast<size_t>(y) * w;
                    for (int32_t x = 0; x < w; ++x) {
                        const size_t i = row + x;
                        const float r = src.r[i];
                        const float g = src.g[i];
                        const float b = src.b[i];
                        lum[i] = 0.2126f * r + 0.7152f * g + 0.0722f * b;
                        co[i] = r - b;
                        cg[i] = g - 0.5f * (r + b);
                    }
                }
            });
        if (!okPrep) return ErrorCode::kCancelled;

        const float blendLuma = clampf(s * 0.78f, 0.0f, 0.85f);
        const float blendChroma = clampf(s * 1.15f, 0.0f, 0.96f);

        const bool ok = parallelRowWaves(
            h,
            rowChunk,
            isCancelled,
            onProgress,
            0,
            yChunks,
            [&](int32_t yStart, int32_t yEnd) {
                for (int32_t y = yStart; y < yEnd; ++y) {
                    const size_t row = static_cast<size_t>(y) * w;
                    for (int32_t x = 0; x < w; ++x) {
                        const size_t ci = row + x;
                        const float cY = lum[ci];
                        const float cCo = co[ci];
                        const float cCg = cg[ci];

                        float sumY = 0.0f, sumWY = 0.0f;
                        float sumCo = 0.0f, sumCg = 0.0f, sumWC = 0.0f;

                        for (int32_t dy = -radius; dy <= radius; ++dy) {
                            const int32_t ny = clampIdx(y + dy, h);
                            const size_t nRow = static_cast<size_t>(ny) * w;
                            const int32_t kRow = (dy + radius) * kSize;
                            for (int32_t dx = -radius; dx <= radius; ++dx) {
                                const int32_t nx = clampIdx(x + dx, w);
                                const size_t ni = nRow + nx;
                                const float ws = spatial[static_cast<size_t>(kRow + (dx + radius))];
                                const float dl = lum[ni] - cY;
                                const float dl2 = dl * dl;
                                const float wy = ws * lookupRangeWeight(lumaLut, dl2);
                                const float dco = co[ni] - cCo;
                                const float dcg = cg[ni] - cCg;
                                const float wc = ws * lookupRangeWeight(chromaLut, dl2 * 0.5f + dco * dco + dcg * dcg);

                                sumY += lum[ni] * wy;
                                sumWY += wy;
                                sumCo += co[ni] * wc;
                                sumCg += cg[ni] * wc;
                                sumWC += wc;
                            }
                        }

                        const float outY = lerpf(cY, sumWY > 1e-6f ? (sumY / sumWY) : cY, blendLuma);
                        const float outCo = lerpf(cCo, sumWC > 1e-6f ? (sumCo / sumWC) : cCo, blendChroma);
                        const float outCg = lerpf(cCg, sumWC > 1e-6f ? (sumCg / sumWC) : cCg, blendChroma);

                        // Reconstruct linear RGB from filtered (Y, Co, Cg) preserving exact Rec.709 luminance.
                        // Y = 0.2126*R + 0.7152*G + 0.0722*B, Co = R - B, Cg = G - 0.5*(R + B)
                        const float rbHalf = outY - 0.7152f * outCg - 0.0702f * outCo;
                        const float r = rbHalf + 0.5f * outCo;
                        const float b = rbHalf - 0.5f * outCo;
                        const float g = outCg + rbHalf;

                        dst.r[ci] = clampf(r, 0.0f, 1.0f);
                        dst.g[ci] = clampf(g, 0.0f, 1.0f);
                        dst.b[ci] = clampf(b, 0.0f, 1.0f);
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
