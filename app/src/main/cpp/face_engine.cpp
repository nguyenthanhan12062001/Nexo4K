#include "face_engine.hpp"
#include "photo_parallel.hpp"

#include <algorithm>
#include <cmath>
#include <vector>

namespace nexo {
namespace {

inline float skinToneWeight(float r, float g, float b) noexcept {
    // Soft Rec.709 YCbCr skin locus heuristic (smooth falloff, zero hard masks).
    const float y = 0.299f * r + 0.587f * g + 0.114f * b;
    const float cb = 0.5f - 0.168736f * r - 0.331264f * g + 0.5f * b;
    const float cr = 0.5f + 0.5f * r - 0.418688f * g - 0.081312f * b;
    if (y < 0.08f || y > 0.96f) return 0.0f;
    const float dCb = (cb - 0.415f) / 0.085f;
    const float dCr = (cr - 0.610f) / 0.095f;
    const float d2 = dCb * dCb + dCr * dCr;
    return d2 > 3.0f ? 0.0f : std::exp(-0.5f * d2);
}

}  // namespace

bool isFaceOnnxRuntimeCompiled() noexcept {
#ifdef NEXO_HAVE_ONNXRUNTIME
    return true;
#else
    return false;
#endif
}

ErrorCode applyPortraitSkinSafeEnhancement(
    ImageBuffer& img,
    float codeFormerWeight,
    const CancelCheck& isCancelled) {
    const float w = clampf(codeFormerWeight, 0.0f, 1.0f);
    if (w <= 0.05f || img.width < 5 || img.height < 5) return ErrorCode::kOk;
    if (isCancelled && isCancelled()) return ErrorCode::kCancelled;

    const int32_t width = img.width;
    const int32_t height = img.height;
    const size_t n = img.pixelCount();

    // Smooth skin micro-blotches slightly while keeping eyes/lips/hair edges sharp.
    std::vector<float> smoothR(n), smoothG(n), smoothB(n);
    const float blendStrength = (1.0f - w * 0.45f) * 0.28f;

    parallelRowWaves(height, std::max(24, height / 12), isCancelled, nullptr, 0, 1, [&](int32_t yStart, int32_t yEnd) {
        for (int32_t y = yStart; y < yEnd; ++y) {
            const int32_t ym = std::max(0, y - 1);
            const int32_t yp = std::min(height - 1, y + 1);
            const size_t row = static_cast<size_t>(y) * width;
            const size_t rM = static_cast<size_t>(ym) * width;
            const size_t rP = static_cast<size_t>(yp) * width;

            for (int32_t x = 0; x < width; ++x) {
                const int32_t xm = std::max(0, x - 1);
                const int32_t xp = std::min(width - 1, x + 1);
                const size_t i = row + x;

                const float sr = color_lut::linearToSrgbByte(img.r[i]) / 255.0f;
                const float sg = color_lut::linearToSrgbByte(img.g[i]) / 255.0f;
                const float sb = color_lut::linearToSrgbByte(img.b[i]) / 255.0f;
                const float skinMask = skinToneWeight(sr, sg, sb);

                if (skinMask <= 0.05f) {
                    smoothR[i] = img.r[i];
                    smoothG[i] = img.g[i];
                    smoothB[i] = img.b[i];
                    continue;
                }

                const float avgR = 0.25f * (img.r[row + xm] + img.r[row + xp] + img.r[rM + x] + img.r[rP + x]);
                const float avgG = 0.25f * (img.g[row + xm] + img.g[row + xp] + img.g[rM + x] + img.g[rP + x]);
                const float avgB = 0.25f * (img.b[row + xm] + img.b[row + xp] + img.b[rM + x] + img.b[rP + x]);

                const float edge = std::max({
                    std::abs(img.r[i] - avgR),
                    std::abs(img.g[i] - avgG),
                    std::abs(img.b[i] - avgB),
                });
                // Preserve eyelashes, brows, and facial contours (edges > 0.06 linear).
                const float edgeKeep = clampf(1.0f - edge * 14.0f, 0.0f, 1.0f);
                const float alpha = skinMask * edgeKeep * blendStrength;

                smoothR[i] = lerpf(img.r[i], avgR, alpha);
                smoothG[i] = lerpf(img.g[i], avgG, alpha);
                smoothB[i] = lerpf(img.b[i], avgB, alpha);
            }
        }
    });

    img.r.swap(smoothR);
    img.g.swap(smoothG);
    img.b.swap(smoothB);
    return ErrorCode::kOk;
}

}  // namespace nexo
