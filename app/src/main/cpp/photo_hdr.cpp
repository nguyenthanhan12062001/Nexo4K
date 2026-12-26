#include "photo_filters.hpp"
#include "photo_parallel.hpp"

#include <algorithm>
#include <cmath>
#include <new>

namespace nexo {
namespace {

// Krzysztof Narkowicz ACES Filmic Tone Mapping curve fit (linear RGB input >= 0).
inline float acesFilmic(float x) noexcept {
    constexpr float a = 2.51f;
    constexpr float b = 0.03f;
    constexpr float c = 2.43f;
    constexpr float d = 0.59f;
    constexpr float e = 0.14f;
    const float v = (x * (a * x + b)) / (x * (c * x + d) + e);
    return clampf(v, 0.0f, 1.0f);
}

inline int32_t clampIdx(int32_t x, int32_t maxVal) noexcept {
    return x < 0 ? 0 : (x >= maxVal ? maxVal - 1 : x);
}

// Fast separable sliding-sum box blur on planar float channel.
void boxBlurChannel(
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

    // Horizontal
    for (int32_t y = 0; y < h; ++y) {
        const size_t row = static_cast<size_t>(y) * w;
        float sum = src[row] * static_cast<float>(radius + 1);
        for (int32_t x = 1; x <= radius; ++x) {
            sum += src[row + clampIdx(x, w)];
        }
        tmp[row] = sum * invK;
        for (int32_t x = 1; x < w; ++x) {
            const int32_t xAdd = clampIdx(x + radius, w);
            const int32_t xSub = clampIdx(x - radius - 1, w);
            sum += src[row + xAdd] - src[row + xSub];
            tmp[row + x] = sum * invK;
        }
    }

    // Vertical
    for (int32_t x = 0; x < w; ++x) {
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
}

inline float casChannel(float b, float d, float e, float f, float h, float peak) noexcept {
    const float mn = std::min({b, d, e, f, h});
    const float mx = std::max(std::max({b, d, e, f, h}), 1e-5f);
    const float amp = std::sqrt(clampf(std::min(mn, 2.0f - mx) / mx, 0.0f, 1.0f));
    const float w = amp * peak;
    const float denom = 1.0f + 4.0f * w;
    return clampf((w * (b + d + f + h) + e) / (denom > 1e-4f ? denom : 1e-4f), 0.0f, 1.0f);
}

inline float hashNoise(uint32_t x, uint32_t y) noexcept {
    uint32_t n = x * 374761393u + y * 668265263u;
    n = (n ^ (n >> 13u)) * 1274126177u;
    n = n ^ (n >> 16u);
    return (static_cast<float>(n & 0xFFFFu) / 65535.0f) - 0.5f;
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

        // Step 1: Deband smooth gradients
        if (isCancelled && isCancelled()) return ErrorCode::kCancelled;
        if (params.deband > 0.02f) {
            const float threshold = lerpf(0.008f, 0.032f, clampf(params.deband, 0.0f, 1.0f));
            const float strength = clampf(params.deband * 0.65f, 0.0f, 0.7f);
            for (int32_t y = 1; y < h - 1; ++y) {
                const size_t row = static_cast<size_t>(y) * w;
                for (int32_t x = 1; x < w - 1; ++x) {
                    const size_t i = row + x;
                    const float avgR = 0.25f * (img.r[i - 1] + img.r[i + 1] + img.r[i - w] + img.r[i + w]);
                    const float avgG = 0.25f * (img.g[i - 1] + img.g[i + 1] + img.g[i - w] + img.g[i + w]);
                    const float avgB = 0.25f * (img.b[i - 1] + img.b[i + 1] + img.b[i - w] + img.b[i + w]);
                    const float diff = std::max({std::abs(img.r[i] - avgR), std::abs(img.g[i] - avgG), std::abs(img.b[i] - avgB)});
                    if (diff < threshold) {
                        const float dither = hashNoise(static_cast<uint32_t>(x), static_cast<uint32_t>(y)) * (0.003f * params.deband);
                        img.r[i] = clampf(lerpf(img.r[i], avgR, strength) + dither, 0.0f, 1.0f);
                        img.g[i] = clampf(lerpf(img.g[i], avgG, strength) + dither, 0.0f, 1.0f);
                        img.b[i] = clampf(lerpf(img.b[i], avgB, strength) + dither, 0.0f, 1.0f);
                    }
                }
            }
        }
        if (onProgress) onProgress(1, totalSteps);

        // Step 2: Local contrast (Clarity) via fast separable blur
        if (isCancelled && isCancelled()) return ErrorCode::kCancelled;
        std::vector<float> tmp;
        std::vector<float> blurBuf;
        if (params.clarity > 0.02f || params.bloom > 0.02f) {
            tmp.resize(n);
            blurBuf.resize(n);
        }
        if (params.clarity > 0.02f) {
            std::vector<float> lum(n);
            for (size_t i = 0; i < n; ++i) {
                lum[i] = 0.2126f * img.r[i] + 0.7152f * img.g[i] + 0.0722f * img.b[i];
            }
            const int32_t radius = std::clamp(std::min(w, h) / 48, 3, 14);
            boxBlurChannel(lum, tmp, blurBuf, w, h, radius);
            const float gain = params.clarity * 0.55f;
            for (size_t i = 0; i < n; ++i) {
                const float l = lum[i];
                const float midMask = clampf(4.0f * l * (1.0f - l), 0.15f, 1.0f);
                const float delta = (l - blurBuf[i]) * gain * midMask;
                img.r[i] = clampf(img.r[i] + delta, 0.0f, 1.0f);
                img.g[i] = clampf(img.g[i] + delta, 0.0f, 1.0f);
                img.b[i] = clampf(img.b[i] + delta, 0.0f, 1.0f);
            }
        }
        if (onProgress) onProgress(2, totalSteps);

        // Step 3: Highlight Bloom / Glow
        if (isCancelled && isCancelled()) return ErrorCode::kCancelled;
        if (params.bloom > 0.02f) {
            std::vector<float> hl(n);
            constexpr float thresh = 0.65f;
            for (size_t i = 0; i < n; ++i) {
                const float l = 0.2126f * img.r[i] + 0.7152f * img.g[i] + 0.0722f * img.b[i];
                hl[i] = (l > thresh) ? (l - thresh) / (1.0f - thresh) : 0.0f;
            }
            const int32_t radius = std::clamp(std::min(w, h) / 36, 4, 20);
            boxBlurChannel(hl, tmp, blurBuf, w, h, radius);
            const float bloomGain = params.bloom * 0.30f;
            for (size_t i = 0; i < n; ++i) {
                const float glow = blurBuf[i] * bloomGain;
                img.r[i] = clampf(img.r[i] + glow, 0.0f, 1.0f);
                img.g[i] = clampf(img.g[i] + glow, 0.0f, 1.0f);
                img.b[i] = clampf(img.b[i] + glow, 0.0f, 1.0f);
            }
        }
        if (onProgress) onProgress(3, totalSteps);

        // Step 4: ACES Filmic Tone Mapping + Adaptive Vibrance
        if (isCancelled && isCancelled()) return ErrorCode::kCancelled;
        const float hdrAmt = clampf(params.hdrStrength, 0.0f, 1.0f);
        const float exposure = lerpf(1.0f, 1.48f, hdrAmt);
        const float vib = clampf(params.vibrance, -0.5f, 0.6f);

        for (size_t i = 0; i < n; ++i) {
            float r = img.r[i];
            float g = img.g[i];
            float b = img.b[i];

            if (hdrAmt > 0.01f) {
                // Blend linear pixel with ACES Filmic curve (Narkowicz fit, pre-scaled for pleasing dynamic range).
                const float ar = acesFilmic(r * exposure);
                const float ag = acesFilmic(g * exposure);
                const float ab = acesFilmic(b * exposure);
                r = lerpf(r, ar, hdrAmt * 0.72f);
                g = lerpf(g, ag, hdrAmt * 0.72f);
                b = lerpf(b, ab, hdrAmt * 0.72f);
            }

            if (std::abs(vib) > 0.005f) {
                const float maxC = std::max({r, g, b});
                const float minC = std::min({r, g, b});
                const float sat = maxC - minC;
                const float lum = 0.2126f * r + 0.7152f * g + 0.0722f * b;
                const float boost = 1.0f + vib * (1.0f - sat * 0.85f) * 1.35f;
                r = lum + (r - lum) * boost;
                g = lum + (g - lum) * boost;
                b = lum + (b - lum) * boost;
            }

            img.r[i] = clampf(r, 0.0f, 1.0f);
            img.g[i] = clampf(g, 0.0f, 1.0f);
            img.b[i] = clampf(b, 0.0f, 1.0f);
        }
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

        // AMD CAS peak parameter mapping: sharpness 0 -> -1/8, sharpness 1 -> -1/5
        const float peak = -1.0f / lerpf(8.0f, 5.0f, clampf(sharpness, 0.0f, 1.0f));
        const int32_t rowChunk = 64;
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
