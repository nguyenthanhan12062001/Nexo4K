#include "face_engine.hpp"
#include "model_registry.hpp"
#include "photo_filters.hpp"
#include "photo_parallel.hpp"
#include "sd_engine.hpp"
#include "sr_engine.hpp"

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
        .codeFormerWeight = clampf(p.codeFormerWeight, 0.0f, 1.0f),
        .hdrStrength = clampf(p.hdrStrength, 0.0f, 1.0f),
        .clarity = clampf(p.clarity, 0.0f, 1.0f),
        .bloom = clampf(p.bloom, 0.0f, 1.0f),
        .deband = clampf(p.deband, 0.0f, 1.0f),
        .vibrance = clampf(p.vibrance, -0.5f, 0.6f),
        .tileSize = std::clamp(p.tileSize, 128, 1024),
    };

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
            break;
        case EnhancementLevel::kRecreate:
            // Light finishing touch after SD 1.5 Img2Img (avoid over-cooking neural output).
            if (!p.previewMode) {
                eff.sharpness = clampf(eff.sharpness * 0.65f, 0.0f, 0.85f);
                eff.hdrStrength = clampf(eff.hdrStrength * 0.55f, 0.0f, 0.70f);
                eff.clarity = clampf(eff.clarity * 0.45f, 0.0f, 0.65f);
                eff.bloom = clampf(eff.bloom * 0.45f, 0.0f, 0.55f);
            } else {
                eff.sharpness = clampf(eff.sharpness * 1.10f + 0.06f, 0.0f, 1.0f);
                eff.hdrStrength = clampf(eff.hdrStrength * 1.15f + 0.06f, 0.0f, 1.0f);
                eff.clarity = clampf(eff.clarity * 1.15f + 0.06f, 0.0f, 1.0f);
                eff.vibrance = clampf(eff.vibrance + 0.06f, -0.5f, 0.6f);
            }
            break;
    }

    switch (p.contentType) {
        case ContentType::kPortrait:
            eff.sharpness *= 0.78f;
            eff.vibrance *= 0.82f;
            eff.clarity *= 0.80f;
            break;
        case ContentType::kAnime:
            eff.deband = clampf(eff.deband + 0.20f, 0.0f, 1.0f);
            eff.sharpness = clampf(eff.sharpness + 0.10f, 0.0f, 1.0f);
            break;
        case ContentType::kLandscape:
            eff.clarity = clampf(eff.clarity + 0.10f, 0.0f, 1.0f);
            eff.hdrStrength = clampf(eff.hdrStrength + 0.08f, 0.0f, 1.0f);
            eff.vibrance = clampf(eff.vibrance + 0.06f, -0.5f, 0.6f);
            break;
        case ContentType::kAuto:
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
    parallelRowWaves(height, std::max(24, height / 12), nullptr, nullptr, 0, 1, [&](int32_t yStart, int32_t yEnd) {
        for (int32_t y = yStart; y < yEnd; ++y) {
            const uint8_t* row = srcRgba + static_cast<size_t>(y) * static_cast<size_t>(stride);
            const size_t dstRow = static_cast<size_t>(y) * width;
            for (int32_t x = 0; x < width; ++x) {
                const uint8_t* px = row + x * 4;
                const size_t i = dstRow + x;
                dst.r[i] = color_lut::srgbByteToLinear(px[0]);
                dst.g[i] = color_lut::srgbByteToLinear(px[1]);
                dst.b[i] = color_lut::srgbByteToLinear(px[2]);
                dst.a[i] = px[3];
            }
        }
    });
}

void packLinearToRgba(
    const ImageBuffer& src,
    uint8_t* dstRgba,
    int32_t width,
    int32_t height,
    int32_t stride) {
    parallelRowWaves(height, std::max(24, height / 12), nullptr, nullptr, 0, 1, [&](int32_t yStart, int32_t yEnd) {
        for (int32_t y = yStart; y < yEnd; ++y) {
            uint8_t* row = dstRgba + static_cast<size_t>(y) * static_cast<size_t>(stride);
            const size_t srcRow = static_cast<size_t>(y) * width;
            for (int32_t x = 0; x < width; ++x) {
                uint8_t* px = row + x * 4;
                const size_t i = srcRow + x;
                px[0] = color_lut::linearToSrgbByte(src.r[i]);
                px[1] = color_lut::linearToSrgbByte(src.g[i]);
                px[2] = color_lut::linearToSrgbByte(src.b[i]);
                px[3] = src.a[i];
            }
        }
    });
}

void unpackRgbaF16ToLinear(
    const uint8_t* srcBytes,
    int32_t width,
    int32_t height,
    int32_t stride,
    ImageBuffer& dst) {
    parallelRowWaves(height, std::max(24, height / 12), nullptr, nullptr, 0, 1, [&](int32_t yStart, int32_t yEnd) {
        for (int32_t y = yStart; y < yEnd; ++y) {
            const auto* row = reinterpret_cast<const uint16_t*>(srcBytes + static_cast<size_t>(y) * static_cast<size_t>(stride));
            const size_t dstRow = static_cast<size_t>(y) * width;
            for (int32_t x = 0; x < width; ++x) {
                const uint16_t* px = row + x * 4;
                const size_t i = dstRow + x;
                dst.r[i] = srgbToLinear(clampf(halfToFloat(px[0]), 0.0f, 1.0f));
                dst.g[i] = srgbToLinear(clampf(halfToFloat(px[1]), 0.0f, 1.0f));
                dst.b[i] = srgbToLinear(clampf(halfToFloat(px[2]), 0.0f, 1.0f));
                dst.a[i] = static_cast<uint8_t>(clampf(halfToFloat(px[3]) * 255.0f + 0.5f, 0.0f, 255.0f));
            }
        }
    });
}

void packLinearToRgbaF16(
    const ImageBuffer& src,
    uint8_t* dstBytes,
    int32_t width,
    int32_t height,
    int32_t stride) {
    parallelRowWaves(height, std::max(24, height / 12), nullptr, nullptr, 0, 1, [&](int32_t yStart, int32_t yEnd) {
        for (int32_t y = yStart; y < yEnd; ++y) {
            auto* row = reinterpret_cast<uint16_t*>(dstBytes + static_cast<size_t>(y) * static_cast<size_t>(stride));
            const size_t srcRow = static_cast<size_t>(y) * width;
            for (int32_t x = 0; x < width; ++x) {
                uint16_t* px = row + x * 4;
                const size_t i = srcRow + x;
                // Store linear-to-sRGB FP16 (preserving highlights > 1.0 in headroom for Ultra HDR Gainmap & 16-bit PNG/TIFF).
                const auto enc = [](float l) noexcept -> float {
                    if (l <= 0.0f) return 0.0f;
                    if (l > 1.0f) return std::min(l, 8.0f);
                    return linearToSrgb(l);
                };
                px[0] = floatToHalf(enc(src.r[i]));
                px[1] = floatToHalf(enc(src.g[i]));
                px[2] = floatToHalf(enc(src.b[i]));
                px[3] = floatToHalf(static_cast<float>(src.a[i]) * (1.0f / 255.0f));
            }
        }
    });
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
    const std::string& modelsRootDir,
    std::string* outBackendUsed,
    const CancelCheck& isCancelled,
    const ProgressCallback& onProgress,
    bool srcIsF16,
    bool dstIsF16) {
    if (!srcRgba || !dstRgba || srcWidth <= 0 || srcHeight <= 0 || dstWidth <= 0 || dstHeight <= 0) {
        return ErrorCode::kInvalidBitmap;
    }

    const auto startTime = std::chrono::steady_clock::now();
    constexpr int32_t kStageCount = 5;
    std::string backendUsed = "AgX + OkLab NEON";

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
        // Stage 0: Prepare, parallel LUT unpack sRGB -> Linear float, analyze image statistics
        if (isCancelled && isCancelled()) return ErrorCode::kCancelled;
        emit(StageId::kPrepare, 0, 0, 1, 0.02f);
        ImageBuffer input;
        if (!input.allocate(srcWidth, srcHeight)) return ErrorCode::kOutOfMemory;
        if (srcIsF16) {
            unpackRgbaF16ToLinear(srcRgba, srcWidth, srcHeight, srcStride, input);
        } else {
            unpackRgbaToLinear(srcRgba, srcWidth, srcHeight, srcStride, input);
        }
        const ImageStats stats = analyzeImageStats(input);
        const EffectiveParams eff = resolveParams(params, stats);
        emit(StageId::kPrepare, 0, 1, 1, 0.08f);

        ImageBuffer working;
        ErrorCode ec = ErrorCode::kOk;

        // Stage 1: Real Stable Diffusion 1.5 Img2Img for RECREATE export (ZERO fake fallback!)
        if (params.level == EnhancementLevel::kRecreate && !params.previewMode) {
            const std::string ckptPath = findSdCheckpointPath(modelsRootDir, "dreamshaper_sd15");
            if (ckptPath.empty()) {
                if (outBackendUsed) *outBackendUsed = "SD 1.5 Missing";
                return ErrorCode::kModelMissing;
            }

            const std::string controlNetPath = params.preserveLayoutControlNet
                ? findSdControlNetTilePath(modelsRootDir, "dreamshaper_sd15")
                : std::string();
            const std::string taesdPath = findSdTaesdPath(modelsRootDir, "dreamshaper_sd15");

            SdImg2ImgRequest sdReq{
                .modelPath = ckptPath,
                .controlNetPath = controlNetPath,
                .taesdPath = taesdPath,
                .prompt = params.prompt,
                .negativePrompt = params.negativePrompt,
                .width = std::clamp(params.sdResolution, 384, 768),
                .height = std::clamp(params.sdResolution, 384, 768),
                .steps = std::clamp(params.sdSteps, 6, 40),
                .cfgScale = clampf(params.sdCfgScale, 1.5f, 14.0f),
                .strength = clampf(params.denoisingStrength, 0.08f, 0.88f),
                .seed = params.sdSeed,
                .threads = getBigCoreCount(),
                .useGpu = params.useGpu && probeVulkanLoader(),
                .preserveLayout = params.preserveLayoutControlNet,
                .lowMemoryMode = (params.tileSize <= 384),
            };

            std::string sdErr;
            emit(StageId::kDiffusion, 1, 0, sdReq.steps, 0.10f);
            ec = runStableDiffusionImg2Img(
                input,
                working,
                sdReq,
                &sdErr,
                isCancelled,
                [&](int32_t step, int32_t totalSteps) {
                    const float frac = totalSteps > 0 ? static_cast<float>(step) / totalSteps : 1.0f;
                    emit(StageId::kDiffusion, 1, step, totalSteps, 0.10f + frac * 0.42f);
                });
            if (ec != ErrorCode::kOk) {
                if (outBackendUsed && !sdErr.empty()) *outBackendUsed = sdErr;
                return ec;
            }
            backendUsed = getSdBackendLabel();
            if (!controlNetPath.empty()) backendUsed += " + ControlNet";
            if (!taesdPath.empty()) backendUsed += " + TAESD";
            input.clear();
        } else {
            // Stage 1: Decoupled Luma/Chroma Bilateral Denoise (LUT-accelerated)
            const float denoiseAmt = params.previewMode ? eff.denoise * 0.65f : eff.denoise;
            ec = applyBilateralDenoise(
                input,
                working,
                denoiseAmt,
                eff.tileSize,
                isCancelled,
                [&](int32_t done, int32_t total) {
                    const float frac = total > 0 ? static_cast<float>(done) / total : 1.0f;
                    emit(StageId::kDenoise, 1, done, total, 0.08f + frac * 0.24f);
                });
            if (ec != ErrorCode::kOk) return ec;
            input.clear();
        }

        // Stage 2: Super-Resolution (real NCNN Vulkan Real-ESRGAN when installed & upscaling, else NEON Catmull-Rom)
        ImageBuffer upscaled;
        const bool isUpscaling = (dstWidth > working.width || dstHeight > working.height);
        bool usedNcnn = false;
        if (!params.previewMode && isUpscaling && isNcnnRuntimeCompiled()) {
            const SrModelPaths srModel = findSrModelPaths(modelsRootDir, params.contentType == ContentType::kAnime);
            if (!srModel.paramPath.empty() && !srModel.binPath.empty()) {
                ImageBuffer srOut;
                const ErrorCode srEc = runNcnnSuperResolution(
                    working,
                    srOut,
                    srModel,
                    eff.tileSize,
                    params.useGpu && probeVulkanLoader(),
                    isCancelled,
                    [&](int32_t done, int32_t total) {
                        const float frac = total > 0 ? static_cast<float>(done) / total : 1.0f;
                        emit(StageId::kUpscale, 2, done, total, 0.34f + frac * 0.26f);
                    });
                if (srEc == ErrorCode::kCancelled) return ErrorCode::kCancelled;
                if (srEc == ErrorCode::kOk) {
                    usedNcnn = true;
                    backendUsed = (params.level == EnhancementLevel::kRecreate)
                        ? (std::string(getSdBackendLabel()) + " + NCNN SR")
                        : (srModel.isAnime ? "NCNN AnimeV3 Vulkan" : "NCNN Real-ESRGAN Vulkan");
                    working.clear();
                    ec = upscaleCatmullRom(
                        srOut,
                        upscaled,
                        dstWidth,
                        dstHeight,
                        eff.tileSize,
                        isCancelled,
                        nullptr);
                    if (ec != ErrorCode::kOk) return ec;
                }
            }
        }

        if (!usedNcnn) {
            ec = upscaleCatmullRom(
                working,
                upscaled,
                dstWidth,
                dstHeight,
                eff.tileSize,
                isCancelled,
                [&](int32_t done, int32_t total) {
                    const float frac = total > 0 ? static_cast<float>(done) / total : 1.0f;
                    emit(StageId::kUpscale, 2, done, total, 0.34f + frac * 0.26f);
                });
            if (ec != ErrorCode::kOk) return ec;
            working.clear();
        }

        // Optional Stage 2.5: Honest Portrait Skin-Safe Edge-Preserving Refinement
        if ((params.contentType == ContentType::kPortrait || params.contentType == ContentType::kAuto) &&
            eff.codeFormerWeight > 0.05f && !params.previewMode) {
            emit(StageId::kFaceRestore, 2, 0, 1, 0.59f);
            ec = applyPortraitSkinSafeEnhancement(upscaled, eff.codeFormerWeight, isCancelled);
            if (ec != ErrorCode::kOk) return ec;
            emit(StageId::kFaceRestore, 2, 1, 1, 0.60f);
        }

        // Stage 3: Studio HDR Post-Processing (IGN Deband -> Guided Filter Clarity -> Dual-Kawase Bloom -> AgX + OkLab)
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
        upscaled.clear();

        if (isCancelled && isCancelled()) return ErrorCode::kCancelled;
        if (dstIsF16) {
            packLinearToRgbaF16(finalImg, dstRgba, dstWidth, dstHeight, dstStride);
            backendUsed += " · FP16";
        } else {
            packLinearToRgba(finalImg, dstRgba, dstWidth, dstHeight, dstStride);
        }
        if (outBackendUsed) *outBackendUsed = backendUsed;
        emit(StageId::kSharpenCas, 4, 1, 1, 1.0f);
        return ErrorCode::kOk;
    } catch (const std::bad_alloc&) {
        return ErrorCode::kOutOfMemory;
    } catch (...) {
        return ErrorCode::kInternalError;
    }
}

float runNativeMicroBenchmark() noexcept {
    try {
        constexpr int32_t kW = 512;
        constexpr int32_t kH = 512;
        ImageBuffer buf;
        if (!buf.allocate(kW, kH)) return 0.0f;
        const size_t n = buf.pixelCount();
        for (size_t i = 0; i < n; ++i) {
            const float v = static_cast<float>(i & 255u) / 255.0f;
            buf.r[i] = color_lut::srgbByteToLinear(static_cast<uint8_t>(i & 255u));
            buf.g[i] = v * 0.8f;
            buf.b[i] = v * 0.6f;
        }
        EffectiveParams eff{
            .sharpness = 0.5f,
            .denoise = 0.0f,
            .codeFormerWeight = 0.0f,
            .hdrStrength = 0.5f,
            .clarity = 0.4f,
            .bloom = 0.2f,
            .deband = 0.3f,
            .vibrance = 0.2f,
            .tileSize = 512,
        };
        const auto t0 = std::chrono::steady_clock::now();
        applyHdrPipeline(buf, eff, nullptr, nullptr);
        const auto t1 = std::chrono::steady_clock::now();
        const double ms = std::chrono::duration<double, std::milli>(t1 - t0).count();
        if (ms <= 0.1) return 100.0f;
        const double mp = static_cast<double>(n) / 1e6;
        return static_cast<float>(mp / (ms / 1000.0));
    } catch (...) {
        return 0.0f;
    }
}

}  // namespace nexo
