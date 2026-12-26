#include "photo_filters.hpp"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <new>

namespace nexo {
namespace {

struct ImageStats {
    float avgLum = 0.5f;
    float contrast = 0.2f;
    float avgSat = 0.25f;
};

ImageStats analyzeImageStats(const ImageBuffer& img) noexcept {
    const size_t n = img.pixelCount();
    if (n == 0) return ImageStats{};
    const size_t stride = std::max<size_t>(1, n / 16384u);
    double sumLum = 0.0;
    double sumLum2 = 0.0;
    double sumSat = 0.0;
    size_t count = 0;

    for (size_t i = 0; i < n; i += stride) {
        const float r = img.r[i];
        const float g = img.g[i];
        const float b = img.b[i];
        const float l = 0.2126f * r + 0.7152f * g + 0.0722f * b;
        const float mx = std::max({r, g, b});
        const float mn = std::min({r, g, b});
        sumLum += l;
        sumLum2 += static_cast<double>(l) * l;
        sumSat += (mx - mn);
        count++;
    }
    if (count == 0) return ImageStats{};
    const double mean = sumLum / count;
    const double var = std::max(0.0, (sumLum2 / count) - (mean * mean));
    return ImageStats{
        .avgLum = static_cast<float>(mean),
        .contrast = static_cast<float>(std::sqrt(var)),
        .avgSat = static_cast<float>(sumSat / count),
    };
}

EffectiveParams resolveParams(const PhotoParams& p, const ImageStats& stats) noexcept {
    EffectiveParams eff{
        .sharpness = clampf(p.sharpness, 0.0f, 1.0f),
        .denoise = clampf(p.denoise, 0.0f, 1.0f),
        .hdrStrength = clampf(p.hdrStrength, 0.0f, 1.0f),
        .clarity = clampf(p.clarity, 0.0f, 1.0f),
        .bloom = clampf(p.bloom, 0.0f, 1.0f),
        .deband = clampf(p.deband, 0.0f, 1.0f),
        .vibrance = clampf(p.vibrance, -0.5f, 0.6f),
        .tileSize = std::clamp(p.tileSize, 128, 1024),
    };

    // Scale preset curves by EnhancementLevel
    switch (p.level) {
        case EnhancementLevel::kNatural:
            eff.sharpness *= 0.55f;
            eff.denoise *= 0.60f;
            eff.hdrStrength *= 0.45f;
            eff.clarity *= 0.40f;
            eff.bloom *= 0.30f;
            eff.vibrance *= 0.55f;
            break;
        case EnhancementLevel::kEnhanced:
            // Baseline balanced preset
            break;
        case EnhancementLevel::kRecreate:
            eff.sharpness = clampf(eff.sharpness * 1.15f + 0.08f, 0.0f, 1.0f);
            eff.hdrStrength = clampf(eff.hdrStrength * 1.25f + 0.10f, 0.0f, 1.0f);
            eff.clarity = clampf(eff.clarity * 1.25f + 0.10f, 0.0f, 1.0f);
            eff.bloom = clampf(eff.bloom * 1.35f + 0.08f, 0.0f, 1.0f);
            eff.vibrance = clampf(eff.vibrance + 0.10f, -0.5f, 0.6f);
            break;
    }

    // Refine delicately per ContentType
    switch (p.contentType) {
        case ContentType::kPortrait:
            // Skin-friendly sharpening & moderate vibrance
            eff.sharpness *= 0.78f;
            eff.vibrance *= 0.80f;
            eff.clarity *= 0.80f;
            break;
        case ContentType::kAnime:
            eff.deband = clampf(eff.deband + 0.20f, 0.0f, 1.0f);
            eff.sharpness = clampf(eff.sharpness + 0.12f, 0.0f, 1.0f);
            break;
        case ContentType::kLandscape:
            eff.clarity = clampf(eff.clarity + 0.10f, 0.0f, 1.0f);
            eff.hdrStrength = clampf(eff.hdrStrength + 0.08f, 0.0f, 1.0f);
            eff.vibrance = clampf(eff.vibrance + 0.06f, -0.5f, 0.6f);
            break;
        case ContentType::kAuto:
            // Adapt gently from measured pixel statistics
            if (stats.avgLum < 0.26f) {
                eff.hdrStrength = clampf(eff.hdrStrength + 0.14f, 0.0f, 1.0f);
                eff.denoise = clampf(eff.denoise + 0.12f, 0.0f, 1.0f);
            }
            if (stats.contrast < 0.16f) {
                eff.clarity = clampf(eff.clarity + 0.14f, 0.0f, 1.0f);
            }
            if (stats.avgSat < 0.18f) {
                eff.vibrance = clampf(eff.vibrance + 0.10f, -0.5f, 0.6f);
            } else if (stats.avgSat > 0.48f) {
                eff.vibrance = clampf(eff.vibrance - 0.08f, -0.5f, 0.6f);
            }
            break;
    }
    return eff;
}

int32_t estimateEtaSeconds(
    std::chrono::steady_clock::time_point startTime,
    float progress) {
    if (progress <= 0.03f || progress >= 0.999f) return 0;
    const auto elapsedMs = std::chrono::duration_cast<std::chrono::milliseconds>(
        std::chrono::steady_clock::now() - startTime).count();
    if (elapsedMs <= 0) return 0;
    const double totalMs = static_cast<double>(elapsedMs) / static_cast<double>(progress);
    const double remSec = (totalMs - static_cast<double>(elapsedMs)) / 1000.0;
    return static_cast<int32_t>(std::max(0.0, std::ceil(remSec)));
}

void unpackRgbaToLinear(
    const uint8_t* srcRgba,
    int32_t width,
    int32_t height,
    int32_t stride,
    ImageBuffer& dst) {
    for (int32_t y = 0; y < height; ++y) {
        const uint8_t* row = srcRgba + static_cast<size_t>(y) * static_cast<size_t>(stride);
        const size_t dstRow = static_cast<size_t>(y) * width;
        for (int32_t x = 0; x < width; ++x) {
            const uint8_t* px = row + x * 4;
            const size_t i = dstRow + x;
            dst.r[i] = srgbToLinear(static_cast<float>(px[0]) / 255.0f);
            dst.g[i] = srgbToLinear(static_cast<float>(px[1]) / 255.0f);
            dst.b[i] = srgbToLinear(static_cast<float>(px[2]) / 255.0f);
            dst.a[i] = px[3];
        }
    }
}

void packLinearToRgba(
    const ImageBuffer& src,
    uint8_t* dstRgba,
    int32_t width,
    int32_t height,
    int32_t stride) {
    for (int32_t y = 0; y < height; ++y) {
        uint8_t* row = dstRgba + static_cast<size_t>(y) * static_cast<size_t>(stride);
        const size_t srcRow = static_cast<size_t>(y) * width;
        for (int32_t x = 0; x < width; ++x) {
            uint8_t* px = row + x * 4;
            const size_t i = srcRow + x;
            px[0] = static_cast<uint8_t>(clampf(linearToSrgb(src.r[i]) * 255.0f + 0.5f, 0.0f, 255.0f));
            px[1] = static_cast<uint8_t>(clampf(linearToSrgb(src.g[i]) * 255.0f + 0.5f, 0.0f, 255.0f));
            px[2] = static_cast<uint8_t>(clampf(linearToSrgb(src.b[i]) * 255.0f + 0.5f, 0.0f, 255.0f));
            px[3] = src.a[i];
        }
    }
}

}  // namespace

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
    const ProgressCallback& onProgress) {
    if (!srcRgba || !dstRgba || srcWidth <= 0 || srcHeight <= 0 || dstWidth <= 0 || dstHeight <= 0) {
        return ErrorCode::kInvalidBitmap;
    }

    const auto startTime = std::chrono::steady_clock::now();
    constexpr int32_t kStageCount = 5;

    auto emit = [&](StageId stage, int32_t idx, int32_t done, int32_t total, float overall) {
        if (!onProgress) return;
        const float p = clampf(overall, 0.0f, 1.0f);
        onProgress(ProgressEvent{
            .stage = stage,
            .stageIndex = idx,
            .stageCount = kStageCount,
            .workDone = done,
            .workTotal = std::max(1, total),
            .overallProgress = p,
            .etaSeconds = estimateEtaSeconds(startTime, p),
        });
    };

    try {
        // Stage 0: Prepare, unpack sRGB -> Linear float, and analyze stats for AUTO mode
        if (isCancelled && isCancelled()) return ErrorCode::kCancelled;
        emit(StageId::kPrepare, 0, 0, 1, 0.02f);
        ImageBuffer input;
        if (!input.allocate(srcWidth, srcHeight)) return ErrorCode::kOutOfMemory;
        unpackRgbaToLinear(srcRgba, srcWidth, srcHeight, srcStride, input);
        const ImageStats stats = analyzeImageStats(input);
        const EffectiveParams eff = resolveParams(params, stats);
        emit(StageId::kPrepare, 0, 1, 1, 0.08f);

        // Stage 1: Bilateral Denoise (run on source res for speed & clean upscaling)
        ImageBuffer denoised;
        const float denoiseAmt = params.previewMode ? eff.denoise * 0.65f : eff.denoise;
        ErrorCode ec = applyBilateralDenoise(
            input,
            denoised,
            denoiseAmt,
            eff.tileSize,
            isCancelled,
            [&](int32_t done, int32_t total) {
                const float frac = total > 0 ? static_cast<float>(done) / total : 1.0f;
                emit(StageId::kDenoise, 1, done, total, 0.08f + frac * 0.27f);
            });
        if (ec != ErrorCode::kOk) return ec;
        input = ImageBuffer{};  // free early to reduce peak RAM

        // Stage 2: Catmull-Rom Bicubic Upscale
        ImageBuffer upscaled;
        ec = upscaleCatmullRom(
            denoised,
            upscaled,
            dstWidth,
            dstHeight,
            eff.tileSize,
            isCancelled,
            [&](int32_t done, int32_t total) {
                const float frac = total > 0 ? static_cast<float>(done) / total : 1.0f;
                emit(StageId::kUpscale, 2, done, total, 0.35f + frac * 0.25f);
            });
        if (ec != ErrorCode::kOk) return ec;
        denoised = ImageBuffer{};  // free early

        // Stage 3: HDR Post-Processing (Deband -> Clarity -> Bloom -> ACES -> Vibrance)
        ec = applyHdrPipeline(
            upscaled,
            eff,
            isCancelled,
            [&](int32_t done, int32_t total) {
                const float frac = total > 0 ? static_cast<float>(done) / total : 1.0f;
                emit(StageId::kHdrColor, 3, done, total, 0.60f + frac * 0.22f);
            });
        if (ec != ErrorCode::kOk) return ec;

        // Stage 4: AMD FidelityFX CAS 5-tap Adaptive Sharpen
        ImageBuffer finalImg;
        ec = applyCasSharpen(
            upscaled,
            finalImg,
            eff.sharpness,
            isCancelled,
            [&](int32_t done, int32_t total) {
                const float frac = total > 0 ? static_cast<float>(done) / total : 1.0f;
                emit(StageId::kSharpenCas, 4, done, total, 0.82f + frac * 0.16f);
            });
        if (ec != ErrorCode::kOk) return ec;
        upscaled = ImageBuffer{};

        if (isCancelled && isCancelled()) return ErrorCode::kCancelled;
        packLinearToRgba(finalImg, dstRgba, dstWidth, dstHeight, dstStride);
        emit(StageId::kSharpenCas, 4, 1, 1, 1.0f);
        return ErrorCode::kOk;
    } catch (const std::bad_alloc&) {
        return ErrorCode::kOutOfMemory;
    } catch (...) {
        return ErrorCode::kInternalError;
    }
}

}  // namespace nexo
