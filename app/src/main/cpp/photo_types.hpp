#pragma once

#include <cmath>
#include <cstdint>
#include <functional>
#include <vector>

namespace nexo {

enum class ErrorCode : int32_t {
    kOk = 0,
    kCancelled = 1,
    kInvalidBitmap = 2,
    kUnsupportedFormat = 3,
    kOutOfMemory = 4,
    kInternalError = 5,
};

enum class ContentType : int32_t {
    kAuto = 0,
    kLandscape = 1,
    kPortrait = 2,
    kAnime = 3,
};

enum class EnhancementLevel : int32_t {
    kNatural = 0,
    kEnhanced = 1,
    kRecreate = 2,
};

enum class StageId : int32_t {
    kPrepare = 0,
    kDenoise = 1,
    kUpscale = 2,
    kHdrColor = 3,
    kSharpenCas = 4,
};

struct PhotoParams {
    ContentType contentType = ContentType::kAuto;
    EnhancementLevel level = EnhancementLevel::kEnhanced;
    float sharpness = 0.65f;
    float denoise = 0.45f;
    float hdrStrength = 0.55f;
    float clarity = 0.50f;
    float bloom = 0.25f;
    float deband = 0.40f;
    float vibrance = 0.20f;
    int32_t tileSize = 512;
    bool previewMode = false;
};

struct ImageBuffer {
    int32_t width = 0;
    int32_t height = 0;
    // Linear RGB float channels in [0, 1], row-major, plus alpha byte copy.
    // Using planar or interleaved RGBA float for cache locality on small/tiled passes.
    std::vector<float> r;
    std::vector<float> g;
    std::vector<float> b;
    std::vector<uint8_t> a;

    bool allocate(int32_t w, int32_t h) {
        if (w <= 0 || h <= 0) return false;
        const size_t n = static_cast<size_t>(w) * static_cast<size_t>(h);
        // Guard against absurd allocations (> ~64MP safety cap in C++)
        if (n > 64u * 1024u * 1024u) return false;
        width = w;
        height = h;
        r.assign(n, 0.0f);
        g.assign(n, 0.0f);
        b.assign(n, 0.0f);
        a.assign(n, 255u);
        return true;
    }

    size_t pixelCount() const noexcept {
        return static_cast<size_t>(width) * static_cast<size_t>(height);
    }
};

struct ProgressEvent {
    StageId stage;
    int32_t stageIndex;
    int32_t stageCount;
    int32_t workDone;
    int32_t workTotal;
    float overallProgress;
    int32_t etaSeconds;
};

using ProgressCallback = std::function<void(const ProgressEvent&)>;
using CancelCheck = std::function<bool()>;

struct EffectiveParams {
    float sharpness;
    float denoise;
    float hdrStrength;
    float clarity;
    float bloom;
    float deband;
    float vibrance;
    int32_t tileSize;
};

inline float clampf(float v, float lo, float hi) noexcept {
    return v < lo ? lo : (v > hi ? hi : v);
}

inline float lerpf(float a, float b, float t) noexcept {
    return a + (b - a) * t;
}

inline float srgbToLinear(float s) noexcept {
    return (s <= 0.04045f) ? (s / 12.92f) : std::pow((s + 0.055f) / 1.055f, 2.4f);
}

inline float linearToSrgb(float l) noexcept {
    l = clampf(l, 0.0f, 1.0f);
    return (l <= 0.0031308f) ? (l * 12.92f) : (1.055f * std::pow(l, 1.0f / 2.4f) - 0.055f);
}

}  // namespace nexo
