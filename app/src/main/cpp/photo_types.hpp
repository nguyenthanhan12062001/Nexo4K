#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <functional>
#include <string>
#include <vector>

namespace nexo {

enum class ErrorCode : int32_t {
    kOk = 0,
    kCancelled = 1,
    kInvalidBitmap = 2,
    kUnsupportedFormat = 3,
    kOutOfMemory = 4,
    kInternalError = 5,
    kIoError = 6,
    kModelMissing = 7,
    kRuntimeUnavailable = 8,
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
    kDiffusion = 5,
    kFaceRestore = 6,
};

struct PhotoParams {
    ContentType contentType = ContentType::kAuto;
    EnhancementLevel level = EnhancementLevel::kEnhanced;
    float sharpness = 0.65f;
    float denoise = 0.45f;
    float denoisingStrength = 0.45f;
    float codeFormerWeight = 0.65f;
    bool preserveLayoutControlNet = true;
    float hdrStrength = 0.55f;
    float clarity = 0.50f;
    float bloom = 0.25f;
    float deband = 0.40f;
    float vibrance = 0.20f;
    int32_t tileSize = 512;
    bool previewMode = false;
    bool useGpu = true;
    int32_t sdSteps = 16;
    float sdCfgScale = 6.5f;
    int64_t sdSeed = -1;
    int32_t sdResolution = 512;
    std::string prompt;
    std::string negativePrompt;
};

struct ImageBuffer {
    int32_t width = 0;
    int32_t height = 0;
    // Linear RGB float channels in [0, 1] (or HDR > 1 before tone map), row-major, plus alpha byte copy.
    std::vector<float> r;
    std::vector<float> g;
    std::vector<float> b;
    std::vector<uint8_t> a;

    bool allocate(int32_t w, int32_t h) {
        if (w <= 0 || h <= 0) return false;
        const size_t n = static_cast<size_t>(w) * static_cast<size_t>(h);
        // Safety cap: 64MP (~8K+) in C++ to guard against corrupted metadata allocations.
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

    void clear() noexcept {
        width = 0;
        height = 0;
        std::vector<float>().swap(r);
        std::vector<float>().swap(g);
        std::vector<float>().swap(b);
        std::vector<uint8_t>().swap(a);
    }
};

// IEEE-754 binary16 (FP16) conversion helpers for compact memory buffers (7 bytes/px vs 13 bytes/px).
inline uint16_t floatToHalf(float value) noexcept {
    uint32_t bits = 0;
    std::memcpy(&bits, &value, sizeof(bits));
    const uint32_t sign = (bits >> 16) & 0x8000u;
    int32_t exp = static_cast<int32_t>((bits >> 23) & 0xFFu) - 127 + 15;
    uint32_t mant = bits & 0x007FFFFFu;

    if (exp <= 0) {
        if (exp < -10) return static_cast<uint16_t>(sign);
        mant |= 0x00800000u;
        const uint32_t shift = static_cast<uint32_t>(14 - exp);
        uint32_t halfMant = mant >> shift;
        if ((mant >> (shift - 1)) & 1u) halfMant += 1u;
        return static_cast<uint16_t>(sign | halfMant);
    }
    if (exp >= 31) {
        return static_cast<uint16_t>(sign | 0x7BFFu);  // clamp to max finite half (~65504)
    }
    uint32_t halfMant = mant >> 13;
    if ((mant & 0x1000u) != 0u) {
        halfMant += 1u;
        if (halfMant == 0x400u) {
            halfMant = 0u;
            ++exp;
            if (exp >= 31) return static_cast<uint16_t>(sign | 0x7BFFu);
        }
    }
    return static_cast<uint16_t>(sign | (static_cast<uint32_t>(exp) << 10) | halfMant);
}

inline float halfToFloat(uint16_t h) noexcept {
    const uint32_t sign = (static_cast<uint32_t>(h) & 0x8000u) << 16;
    uint32_t exp = (static_cast<uint32_t>(h) >> 10) & 0x1Fu;
    uint32_t mant = static_cast<uint32_t>(h) & 0x03FFu;
    uint32_t out = 0;

    if (exp == 0) {
        if (mant == 0) {
            out = sign;
        } else {
            exp = 1;
            while ((mant & 0x0400u) == 0u) {
                mant <<= 1;
                --exp;
            }
            mant &= 0x03FFu;
            out = sign | ((exp + 112u) << 23) | (mant << 13);
        }
    } else if (exp == 31) {
        out = sign | 0x7F800000u | (mant << 13);
    } else {
        out = sign | ((exp + 112u) << 23) | (mant << 13);
    }

    float f = 0.0f;
    std::memcpy(&f, &out, sizeof(f));
    return f;
}

/**
 * Compact FP16 planar image buffer (7 bytes/pixel vs 13 bytes/pixel for FP32).
 * Reduces peak RAM by ~46% for cached source backups and high-resolution tiled stages.
 */
struct HalfImageBuffer {
    int32_t width = 0;
    int32_t height = 0;
    std::vector<uint16_t> r;
    std::vector<uint16_t> g;
    std::vector<uint16_t> b;
    std::vector<uint8_t> a;

    bool packFrom(const ImageBuffer& src) {
        if (src.width <= 0 || src.height <= 0) return false;
        const size_t n = src.pixelCount();
        width = src.width;
        height = src.height;
        r.resize(n);
        g.resize(n);
        b.resize(n);
        a = src.a;
        for (size_t i = 0; i < n; ++i) {
            r[i] = floatToHalf(src.r[i]);
            g[i] = floatToHalf(src.g[i]);
            b[i] = floatToHalf(src.b[i]);
        }
        return true;
    }

    bool unpackTo(ImageBuffer& dst) const {
        if (!dst.allocate(width, height)) return false;
        const size_t n = dst.pixelCount();
        for (size_t i = 0; i < n; ++i) {
            dst.r[i] = halfToFloat(r[i]);
            dst.g[i] = halfToFloat(g[i]);
            dst.b[i] = halfToFloat(b[i]);
            dst.a[i] = a[i];
        }
        return true;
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
    float codeFormerWeight;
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

namespace color_lut {

constexpr int32_t kLinearToSrgbSize = 4096;

inline const std::array<float, 256>& srgbByteToLinearTable() noexcept {
    static const std::array<float, 256> kTable = []() {
        std::array<float, 256> t{};
        for (int32_t i = 0; i < 256; ++i) {
            t[static_cast<size_t>(i)] = srgbToLinear(static_cast<float>(i) * (1.0f / 255.0f));
        }
        return t;
    }();
    return kTable;
}

inline const std::array<uint8_t, kLinearToSrgbSize + 1>& linearToSrgbByteTable() noexcept {
    static const std::array<uint8_t, kLinearToSrgbSize + 1> kTable = []() {
        std::array<uint8_t, kLinearToSrgbSize + 1> t{};
        for (int32_t i = 0; i <= kLinearToSrgbSize; ++i) {
            const float l = static_cast<float>(i) / static_cast<float>(kLinearToSrgbSize);
            const float s = linearToSrgb(l);
            t[static_cast<size_t>(i)] = static_cast<uint8_t>(clampf(s * 255.0f + 0.5f, 0.0f, 255.0f));
        }
        return t;
    }();
    return kTable;
}

inline float srgbByteToLinear(uint8_t v) noexcept {
    return srgbByteToLinearTable()[v];
}

inline uint8_t linearToSrgbByte(float l) noexcept {
    if (l <= 0.0f) return 0u;
    if (l >= 1.0f) return 255u;
    const int32_t idx = static_cast<int32_t>(l * static_cast<float>(kLinearToSrgbSize) + 0.5f);
    return linearToSrgbByteTable()[static_cast<size_t>(idx)];
}

}  // namespace color_lut

}  // namespace nexo
