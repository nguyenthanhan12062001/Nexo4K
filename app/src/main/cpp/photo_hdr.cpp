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

// Fast Interleaved Gradient Noise (Jorge Jimenez) — far smoother perceptually than white hash noise.
inline float interleavedGradientNoise(uint32_t x, uint32_t y) noexcept {
    const float fx = static_cast<float>(x);
    const float fy = static_cast<float>(y);
    const float dot = 0.06711056f * fx + 0.00583715f * fy;
    const float frac = dot - std::floor(dot);
    const float v = 52.9829189f * frac;
    return (v - std::floor(v)) - 0.5f;
}

// Troy Sobotka / Blender AgX Filmic Tone Mapping (prevents neon/skin hue shifts and blown highlights).
inline float agxDefaultContrastApprox(float x) noexcept {
    const float x2 = x * x;
    const float x4 = x2 * x2;
    return +15.5f * x4 * x2
           - 40.14f * x4 * x
           + 31.96f * x4
           - 6.868f * x2 * x
           + 0.4298f * x2
           + 0.1191f * x
           - 0.00232f;
}

inline void agxToneMap(float& r, float& g, float& b, float exposure) noexcept {
    // AgX inset matrix (linear Rec.709 -> AgX working space)
    const float er = std::max(0.0f, r * exposure);
    const float eg = std::max(0.0f, g * exposure);
    const float eb = std::max(0.0f, b * exposure);

    float cr = 0.842479062253094f * er + 0.0784335999999992f * eg + 0.0792237451477643f * eb;
    float cg = 0.0423282422610123f * er + 0.878468636469772f * eg + 0.0791661274605434f * eb;
    float cb = 0.0423756549057051f * er + 0.0784336f * eg + 0.879142973793104f * eb;

    constexpr float minEv = -12.47393f;
    constexpr float maxEv = 4.026069f;
    constexpr float invRange = 1.0f / (maxEv - minEv);

    cr = clampf((std::log2(std::max(cr, 1e-10f)) - minEv) * invRange, 0.0f, 1.0f);
    cg = clampf((std::log2(std::max(cg, 1e-10f)) - minEv) * invRange, 0.0f, 1.0f);
    cb = clampf((std::log2(std::max(cb, 1e-10f)) - minEv) * invRange, 0.0f, 1.0f);

    cr = agxDefaultContrastApprox(cr);
    cg = agxDefaultContrastApprox(cg);
    cb = agxDefaultContrastApprox(cb);

    // Subtle punch look (power + slight saturation boost matching studio AgX "Medium High Contrast")
    const float luma = 0.2126f * cr + 0.7152f * cg + 0.0722f * cb;
    constexpr float sat = 1.08f;
    cr = clampf(luma + (cr - luma) * sat, 0.0f, 1.0f);
    cg = clampf(luma + (cg - luma) * sat, 0.0f, 1.0f);
    cb = clampf(luma + (cb - luma) * sat, 0.0f, 1.0f);

    // AgX outset matrix back to linear Rec.709
    r = clampf(+1.19687900512017f * cr - 0.0980208811401368f * cg - 0.0990297440797205f * cb, 0.0f, 1.0f);
    g = clampf(-0.0528968517574562f * cr + 1.15190312990417f * cg - 0.0989611768448433f * cb, 0.0f, 1.0f);
    b = clampf(-0.0529716355144438f * cr - 0.0980434501171241f * cg + 1.15107367264116f * cb, 0.0f, 1.0f);
}

// Björn Ottosson OkLab perceptual color space conversion (zero hue shift during vibrance adjustment).
inline void linearSrgbToOkLab(float r, float g, float b, float& L, float& a, float& bb) noexcept {
    const float l = 0.4122214708f * r + 0.5363325363f * g + 0.0514459929f * b;
    const float m = 0.2119034982f * r + 0.6806995451f * g + 0.1073969566f * b;
    const float s = 0.0883024619f * r + 0.2817188376f * g + 0.6299787005f * b;

    const float l_ = std::cbrt(std::max(l, 0.0f));
    const float m_ = std::cbrt(std::max(m, 0.0f));
    const float s_ = std::cbrt(std::max(s, 0.0f));

    L = 0.2104542553f * l_ + 0.7936177850f * m_ - 0.0040720468f * s_;
    a = 1.9779984951f * l_ - 2.4285922050f * m_ + 0.4505937099f * s_;
    bb = 0.0259040371f * l_ + 0.7827717662f * m_ - 0.8086757660f * s_;
}

inline void okLabToLinearSrgb(float L, float a, float bb, float& r, float& g, float& b) noexcept {
    const float l_ = L + 0.3963377774f * a + 0.2158037573f * bb;
    const float m_ = L - 0.1055613458f * a - 0.0638541728f * bb;
    const float s_ = L - 0.0894841775f * a - 1.2914855480f * bb;

    const float l = l_ * l_ * l_;
    const float m = m_ * m_ * m_;
    const float s = s_ * s_ * s_;

    r = clampf(+4.0767416621f * l - 3.3077115913f * m + 0.2309699292f * s, 0.0f, 1.0f);
    g = clampf(-1.2684380046f * l + 2.6097574011f * m - 0.3413193965f * s, 0.0f, 1.0f);
    b = clampf(-0.0041960863f * l - 0.7034186147f * m + 1.7076147010f * s, 0.0f, 1.0f);
}

// Parallel separable box blur (used as fast primitive for Guided Filter & 3-pass Gaussian approx).
void parallelBoxBlur(
    const std::vector<float>& src,
    std::vector<float>& tmp,
    std::vector<float>& dst,
    int32_t w,
    int32_t h,
    int32_t radius) {
    if (radius <= 0) {
        dst = src;
        return;
    }
    const float invK = 1.0f / static_cast<float>(radius * 2 + 1);
    const int32_t rowChunk = std::max(16, h / 16);

    parallelRowWaves(h, rowChunk, nullptr, nullptr, 0, 1, [&](int32_t yStart, int32_t yEnd) {
        for (int32_t y = yStart; y < yEnd; ++y) {
            const size_t row = static_cast<size_t>(y) * w;
            float sum = src[row] * static_cast<float>(radius + 1);
            for (int32_t x = 1; x <= radius; ++x) {
                sum += src[row + clampIdx(x, w)];
            }
            tmp[row] = sum * invK;
            for (int32_t x = 1; x < w; ++x) {
                sum += src[row + clampIdx(x + radius, w)] - src[row + clampIdx(x - radius - 1, w)];
                tmp[row + x] = sum * invK;
            }
        }
    });

    const int32_t colChunk = std::max(32, w / 16);
    parallelRowWaves(w, colChunk, nullptr, nullptr, 0, 1, [&](int32_t xStart, int32_t xEnd) {
        for (int32_t x = xStart; x < xEnd; ++x) {
            float sum = tmp[x] * static_cast<float>(radius + 1);
            for (int32_t y = 1; y <= radius; ++y) {
                sum += tmp[static_cast<size_t>(clampIdx(y, h)) * w + x];
            }
            dst[x] = sum * invK;
            for (int32_t y = 1; y < h; ++y) {
                const size_t yAdd = static_cast<size_t>(clampIdx(y + radius, h)) * w + x;
                const size_t ySub = static_cast<size_t>(clampIdx(y - radius - 1, h)) * w + x;
                sum += tmp[yAdd] - tmp[ySub];
                dst[static_cast<size_t>(y) * w + x] = sum * invK;
            }
        }
    });
}

// Dual-Kawase style 2× downsample / tent upsample for smooth circular lens bloom without blocky halos.
void downsample2x(const std::vector<float>& src, int32_t sw, int32_t sh, std::vector<float>& dst, int32_t dw, int32_t dh) {
    dst.assign(static_cast<size_t>(dw) * dh, 0.0f);
    parallelRowWaves(dh, std::max(16, dh / 8), nullptr, nullptr, 0, 1, [&](int32_t yStart, int32_t yEnd) {
        for (int32_t y = yStart; y < yEnd; ++y) {
            const int32_t sy = y * 2;
            const size_t rowM = static_cast<size_t>(clampIdx(sy - 1, sh)) * sw;
            const size_t row0 = static_cast<size_t>(clampIdx(sy + 0, sh)) * sw;
            const size_t row1 = static_cast<size_t>(clampIdx(sy + 1, sh)) * sw;
            const size_t row2 = static_cast<size_t>(clampIdx(sy + 2, sh)) * sw;
            const size_t dRow = static_cast<size_t>(y) * dw;
            for (int32_t x = 0; x < dw; ++x) {
                const int32_t sx = x * 2;
                const int32_t xm = clampIdx(sx - 1, sw);
                const int32_t x0 = clampIdx(sx + 0, sw);
                const int32_t x1 = clampIdx(sx + 1, sw);
                const int32_t x2 = clampIdx(sx + 2, sw);
                const float c = src[row0 + x0] + src[row0 + x1] + src[row1 + x0] + src[row1 + x1];
                const float o = src[rowM + xm] + src[rowM + x2] + src[row2 + xm] + src[row2 + x2];
                dst[dRow + x] = (c * 0.20f) + (o * 0.05f);
            }
        }
    });
}

void upsampleAddBilinear(const std::vector<float>& src, int32_t sw, int32_t sh, std::vector<float>& dst, int32_t dw, int32_t dh, float weight) {
    parallelRowWaves(dh, std::max(16, dh / 8), nullptr, nullptr, 0, 1, [&](int32_t yStart, int32_t yEnd) {
        for (int32_t y = yStart; y < yEnd; ++y) {
            const float fy = (static_cast<float>(y) + 0.5f) * (static_cast<float>(sh) / static_cast<float>(dh)) - 0.5f;
            const int32_t iy = static_cast<int32_t>(std::floor(fy));
            const float ty = fy - static_cast<float>(iy);
            const size_t r0 = static_cast<size_t>(clampIdx(iy, sh)) * sw;
            const size_t r1 = static_cast<size_t>(clampIdx(iy + 1, sh)) * sw;
            const size_t dRow = static_cast<size_t>(y) * dw;
            for (int32_t x = 0; x < dw; ++x) {
                const float fx = (static_cast<float>(x) + 0.5f) * (static_cast<float>(sw) / static_cast<float>(dw)) - 0.5f;
                const int32_t ix = static_cast<int32_t>(std::floor(fx));
                const float tx = fx - static_cast<float>(ix);
                const int32_t x0 = clampIdx(ix, sw);
                const int32_t x1 = clampIdx(ix + 1, sw);
                const float top = lerpf(src[r0 + x0], src[r0 + x1], tx);
                const float bot = lerpf(src[r1 + x0], src[r1 + x1], tx);
                dst[dRow + x] += lerpf(top, bot, ty) * weight;
            }
        }
    });
}

inline float casChannel(float b, float d, float e, float f, float h, float peak) noexcept {
    const float mn = std::min({b, d, e, f, h});
    const float mx = std::max(std::max({b, d, e, f, h}), 1e-5f);
    const float amp = std::sqrt(clampf(std::min(mn, 2.0f - mx) / mx, 0.0f, 1.0f));
    const float w = amp * peak;
    const float denom = 1.0f + 4.0f * w;
    return clampf((w * (b + d + f + h) + e) / (denom > 1e-4f ? denom : 1e-4f), 0.0f, 1.0f);
}

}  // namespace

ErrorCode applyHdrPipeline(
    ImageBuffer& img,
    const EffectiveParams& params,
    const CancelCheck& isCancelled,
    const std::function<void(int32_t done, int32_t total)>& onProgress) {
    try {
        const int32_t w = img.width;
        const int32_t h = img.height;
        const size_t n = img.pixelCount();
        constexpr int32_t totalSteps = 4;

        // Step 1: Parallel Interleaved-Gradient-Noise Deband on smooth gradients
        if (isCancelled && isCancelled()) return ErrorCode::kCancelled;
        if (params.deband > 0.02f && w > 2 && h > 2) {
            const float threshold = lerpf(0.008f, 0.032f, clampf(params.deband, 0.0f, 1.0f));
            const float strength = clampf(params.deband * 0.65f, 0.0f, 0.7f);
            parallelRowWaves(h - 2, std::max(24, h / 12), isCancelled, nullptr, 0, 1, [&](int32_t yStart, int32_t yEnd) {
                for (int32_t yi = yStart; yi < yEnd; ++yi) {
                    const int32_t y = yi + 1;
                    const size_t row = static_cast<size_t>(y) * w;
                    for (int32_t x = 1; x < w - 1; ++x) {
                        const size_t i = row + x;
                        const float avgR = 0.25f * (img.r[i - 1] + img.r[i + 1] + img.r[i - w] + img.r[i + w]);
                        const float avgG = 0.25f * (img.g[i - 1] + img.g[i + 1] + img.g[i - w] + img.g[i + w]);
                        const float avgB = 0.25f * (img.b[i - 1] + img.b[i + 1] + img.b[i - w] + img.b[i + w]);
                        const float diff = std::max({
                            std::abs(img.r[i] - avgR),
                            std::abs(img.g[i] - avgG),
                            std::abs(img.b[i] - avgB),
                        });
                        if (diff < threshold) {
                            const float dither = interleavedGradientNoise(static_cast<uint32_t>(x), static_cast<uint32_t>(y)) *
                                                 (0.0032f * params.deband);
                            img.r[i] = clampf(lerpf(img.r[i], avgR, strength) + dither, 0.0f, 1.0f);
                            img.g[i] = clampf(lerpf(img.g[i], avgG, strength) + dither, 0.0f, 1.0f);
                            img.b[i] = clampf(lerpf(img.b[i], avgB, strength) + dither, 0.0f, 1.0f);
                        }
                    }
                }
            });
        }
        if (onProgress) onProgress(1, totalSteps);

        // Step 2: Edge-Aware Guided Filter Clarity (eliminates dark/bright silhouette halos)
        if (isCancelled && isCancelled()) return ErrorCode::kCancelled;
        if (params.clarity > 0.02f) {
            std::vector<float> lum(n), tmp(n), meanI(n);
            parallelRowWaves(h, std::max(24, h / 12), nullptr, nullptr, 0, 1, [&](int32_t yStart, int32_t yEnd) {
                for (int32_t y = yStart; y < yEnd; ++y) {
                    const size_t row = static_cast<size_t>(y) * w;
                    for (int32_t x = 0; x < w; ++x) {
                        const size_t i = row + x;
                        lum[i] = 0.2126f * img.r[i] + 0.7152f * img.g[i] + 0.0722f * img.b[i];
                    }
                }
            });
            const int32_t radius = std::clamp(std::min(w, h) / 64, 3, 12);
            parallelBoxBlur(lum, tmp, meanI, w, h, radius);

            std::vector<float> lum2(n);
            parallelRowWaves(h, std::max(24, h / 12), nullptr, nullptr, 0, 1, [&](int32_t yStart, int32_t yEnd) {
                for (int32_t y = yStart; y < yEnd; ++y) {
                    const size_t row = static_cast<size_t>(y) * w;
                    for (int32_t x = 0; x < w; ++x) {
                        const size_t i = row + x;
                        lum2[i] = lum[i] * lum[i];
                    }
                }
            });
            std::vector<float> meanII(n);
            parallelBoxBlur(lum2, tmp, meanII, w, h, radius);
            std::vector<float>().swap(lum2);

            // Reuse meanII as aBuf and meanI as bBuf in-place (peak 5 buffers instead of 9).
            constexpr float eps = 0.015f;
            parallelRowWaves(h, std::max(24, h / 12), nullptr, nullptr, 0, 1, [&](int32_t yStart, int32_t yEnd) {
                for (int32_t y = yStart; y < yEnd; ++y) {
                    const size_t row = static_cast<size_t>(y) * w;
                    for (int32_t x = 0; x < w; ++x) {
                        const size_t i = row + x;
                        const float mI = meanI[i];
                        const float mII = meanII[i];
                        const float var = std::max(0.0f, mII - mI * mI);
                        const float a = var / (var + eps);
                        meanII[i] = a;
                        meanI[i] = mI - a * mI;
                    }
                }
            });
            std::vector<float> meanA(n);
            parallelBoxBlur(meanII, tmp, meanA, w, h, radius);
            std::vector<float>().swap(meanII);

            std::vector<float> meanB(n);
            parallelBoxBlur(meanI, tmp, meanB, w, h, radius);
            std::vector<float>().swap(meanI);
            std::vector<float>().swap(tmp);

            const float gain = params.clarity * 0.68f;
            parallelRowWaves(h, std::max(24, h / 12), nullptr, nullptr, 0, 1, [&](int32_t yStart, int32_t yEnd) {
                for (int32_t y = yStart; y < yEnd; ++y) {
                    const size_t row = static_cast<size_t>(y) * w;
                    for (int32_t x = 0; x < w; ++x) {
                        const size_t i = row + x;
                        const float l = lum[i];
                        const float base = meanA[i] * l + meanB[i];
                        const float midMask = clampf(4.0f * l * (1.0f - l), 0.15f, 1.0f);
                        const float delta = (l - base) * gain * midMask;
                        img.r[i] = clampf(img.r[i] + delta, 0.0f, 1.0f);
                        img.g[i] = clampf(img.g[i] + delta, 0.0f, 1.0f);
                        img.b[i] = clampf(img.b[i] + delta, 0.0f, 1.0f);
                    }
                }
            });
        }
        if (onProgress) onProgress(2, totalSteps);

        // Step 3: Multi-level Dual-Kawase Pyramid Highlight Bloom (smooth radial falloff)
        if (isCancelled && isCancelled()) return ErrorCode::kCancelled;
        if (params.bloom > 0.02f && w >= 16 && h >= 16) {
            std::vector<float> hl(n);
            constexpr float thresh = 0.62f;
            parallelRowWaves(h, std::max(24, h / 12), nullptr, nullptr, 0, 1, [&](int32_t yStart, int32_t yEnd) {
                for (int32_t y = yStart; y < yEnd; ++y) {
                    const size_t row = static_cast<size_t>(y) * w;
                    for (int32_t x = 0; x < w; ++x) {
                        const size_t i = row + x;
                        const float l = 0.2126f * img.r[i] + 0.7152f * img.g[i] + 0.0722f * img.b[i];
                        const float excess = std::max(0.0f, l - thresh);
                        // Soft quadratic knee eliminates harsh bloom threshold edges.
                        hl[i] = (excess * excess) / (excess + 0.18f);
                    }
                }
            });

            const int32_t w1 = std::max(4, w / 2), h1 = std::max(4, h / 2);
            const int32_t w2 = std::max(4, w1 / 2), h2 = std::max(4, h1 / 2);
            const int32_t w3 = std::max(2, w2 / 2), h3 = std::max(2, h2 / 2);
            std::vector<float> l1, l2, l3;
            downsample2x(hl, w, h, l1, w1, h1);
            std::vector<float>().swap(hl);
            downsample2x(l1, w1, h1, l2, w2, h2);
            downsample2x(l2, w2, h2, l3, w3, h3);

            // Recombine pyramid from coarsest to finest, freeing each level once consumed.
            upsampleAddBilinear(l3, w3, h3, l2, w2, h2, 0.70f);
            std::vector<float>().swap(l3);
            upsampleAddBilinear(l2, w2, h2, l1, w1, h1, 0.55f);
            std::vector<float>().swap(l2);

            std::vector<float> bloomFull(n, 0.0f);
            upsampleAddBilinear(l1, w1, h1, bloomFull, w, h, 1.0f);
            std::vector<float>().swap(l1);

            const float bloomGain = params.bloom * 0.28f;
            parallelRowWaves(h, std::max(24, h / 12), nullptr, nullptr, 0, 1, [&](int32_t yStart, int32_t yEnd) {
                for (int32_t y = yStart; y < yEnd; ++y) {
                    const size_t row = static_cast<size_t>(y) * w;
                    for (int32_t x = 0; x < w; ++x) {
                        const size_t i = row + x;
                        const float glow = bloomFull[i] * bloomGain;
                        img.r[i] = clampf(img.r[i] + glow, 0.0f, 1.0f);
                        img.g[i] = clampf(img.g[i] + glow, 0.0f, 1.0f);
                        img.b[i] = clampf(img.b[i] + glow, 0.0f, 1.0f);
                    }
                }
            });
        }
        if (onProgress) onProgress(3, totalSteps);

        // Step 4: Parallel AgX Filmic Tone Mapping + OkLab Perceptual Vibrance
        if (isCancelled && isCancelled()) return ErrorCode::kCancelled;
        const float hdrAmt = clampf(params.hdrStrength, 0.0f, 1.0f);
        const float exposure = lerpf(1.0f, 1.75f, hdrAmt);
        const float vib = clampf(params.vibrance, -0.5f, 0.6f);

        parallelRowWaves(h, std::max(24, h / 12), isCancelled, nullptr, 0, 1, [&](int32_t yStart, int32_t yEnd) {
            for (int32_t y = yStart; y < yEnd; ++y) {
                const size_t row = static_cast<size_t>(y) * w;
                for (int32_t x = 0; x < w; ++x) {
                    const size_t i = row + x;
                    float r = img.r[i];
                    float g = img.g[i];
                    float b = img.b[i];

                    if (hdrAmt > 0.01f) {
                        float ar = r, ag = g, ab = b;
                        agxToneMap(ar, ag, ab, exposure);
                        r = lerpf(r, ar, hdrAmt * 0.72f);
                        g = lerpf(g, ag, hdrAmt * 0.72f);
                        b = lerpf(b, ab, hdrAmt * 0.72f);
                    }

                    if (std::abs(vib) > 0.005f) {
                        float L, a, bb;
                        linearSrgbToOkLab(r, g, b, L, a, bb);
                        const float chroma = std::sqrt(a * a + bb * bb);
                        // Gentle skin-tone protection when increasing vibrance
                        const float skinAtten = (vib > 0.0f && a > 0.01f && bb > 0.01f && a < 0.14f) ? 0.65f : 1.0f;
                        const float satScale = 1.0f + vib * (1.0f - std::min(chroma * 3.0f, 0.85f)) * 1.15f * skinAtten;
                        okLabToLinearSrgb(L, a * satScale, bb * satScale, r, g, b);
                    }

                    img.r[i] = clampf(r, 0.0f, 1.0f);
                    img.g[i] = clampf(g, 0.0f, 1.0f);
                    img.b[i] = clampf(b, 0.0f, 1.0f);
                }
            }
        });

        if (onProgress) onProgress(4, totalSteps);
        return ErrorCode::kOk;
    } catch (const std::bad_alloc&) {
        return ErrorCode::kOutOfMemory;
    }
}

ErrorCode applyCasSharpen(
    const ImageBuffer& src,
    ImageBuffer& dst,
    float sharpness,
    const CancelCheck& isCancelled,
    const std::function<void(int32_t done, int32_t total)>& onProgress) {
    if (sharpness <= 0.01f || src.width < 3 || src.height < 3) {
        dst = src;
        if (onProgress) onProgress(1, 1);
        return ErrorCode::kOk;
    }

    try {
        const int32_t w = src.width;
        const int32_t h = src.height;
        if (!dst.allocate(w, h)) return ErrorCode::kOutOfMemory;

        const float peak = -1.0f / lerpf(8.0f, 5.0f, clampf(sharpness, 0.0f, 1.0f));
        const int32_t rowChunk = 48;
        const int32_t totalChunks = (h + rowChunk - 1) / rowChunk;

        const bool ok = parallelRowWaves(
            h,
            rowChunk,
            isCancelled,
            onProgress,
            0,
            totalChunks,
            [&](int32_t yStart, int32_t yEnd) {
                for (int32_t y = yStart; y < yEnd; ++y) {
                    const int32_t ym = clampIdx(y - 1, h);
                    const int32_t yp = clampIdx(y + 1, h);
                    const size_t row = static_cast<size_t>(y) * w;
                    const size_t rowM = static_cast<size_t>(ym) * w;
                    const size_t rowP = static_cast<size_t>(yp) * w;
                    for (int32_t x = 0; x < w; ++x) {
                        const int32_t xm = clampIdx(x - 1, w);
                        const int32_t xp = clampIdx(x + 1, w);
                        const size_t i = row + x;
                        dst.r[i] = casChannel(src.r[rowM + x], src.r[row + xm], src.r[i], src.r[row + xp], src.r[rowP + x], peak);
                        dst.g[i] = casChannel(src.g[rowM + x], src.g[row + xm], src.g[i], src.g[row + xp], src.g[rowP + x], peak);
                        dst.b[i] = casChannel(src.b[rowM + x], src.b[row + xm], src.b[i], src.b[row + xp], src.b[rowP + x], peak);
                        dst.a[i] = src.a[i];
                    }
                }
            });
        return ok ? ErrorCode::kOk : ErrorCode::kCancelled;
    } catch (const std::bad_alloc&) {
        return ErrorCode::kOutOfMemory;
    }
}

}  // namespace nexo
