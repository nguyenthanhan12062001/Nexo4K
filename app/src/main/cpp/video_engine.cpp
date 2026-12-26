#include "video_engine.hpp"

#include <algorithm>
#include <cmath>
#include <cstddef>
#include <cstring>
#include <vector>

#include "photo_parallel.hpp"

#if defined(__ARM_NEON) || defined(__ARM_NEON__)
#include <arm_neon.h>
#define NEXO_HAS_NEON 1
#else
#define NEXO_HAS_NEON 0
#endif

namespace nexo {
namespace {

inline float byteToUnit(uint8_t v) noexcept {
    return static_cast<float>(v) * (1.0f / 255.0f);
}

inline uint8_t unitToByte(float v) noexcept {
    return static_cast<uint8_t>(clampf(v, 0.0f, 1.0f) * 255.0f + 0.5f);
}

inline float acesFilmic(float x) noexcept {
    x = clampf(x, 0.0f, 4.0f);
    const float num = x * (2.51f * x + 0.03f);
    const float den = x * (2.43f * x + 0.59f) + 0.14f;
    return clampf(num / den, 0.0f, 1.0f);
}

inline int lumaFast(const uint8_t* px) noexcept {
    return (77 * px[0] + 150 * px[1] + 29 * px[2]) >> 8;
}

inline void readSample(
    const uint8_t* base,
    int32_t w,
    int32_t h,
    int32_t stride,
    int32_t x,
    int32_t y,
    float& r,
    float& g,
    float& b) noexcept {
    x = std::clamp(x, 0, w - 1);
    y = std::clamp(y, 0, h - 1);
    const uint8_t* p = base + static_cast<size_t>(y) * static_cast<size_t>(stride) + static_cast<size_t>(x) * 4u;
    r = byteToUnit(p[0]);
    g = byteToUnit(p[1]);
    b = byteToUnit(p[2]);
}

inline void sampleBilinearRgba(
    const uint8_t* base,
    int32_t w,
    int32_t h,
    int32_t stride,
    float fx,
    float fy,
    float& outR,
    float& outG,
    float& outB) noexcept {
    fx = clampf(fx, 0.0f, static_cast<float>(w - 1));
    fy = clampf(fy, 0.0f, static_cast<float>(h - 1));
    const int32_t x0 = static_cast<int32_t>(fx);
    const int32_t y0 = static_cast<int32_t>(fy);
    const int32_t x1 = std::min(x0 + 1, w - 1);
    const int32_t y1 = std::min(y0 + 1, h - 1);
    const float tx = fx - static_cast<float>(x0);
    const float ty = fy - static_cast<float>(y0);

    const uint8_t* p00 = base + static_cast<size_t>(y0) * stride + static_cast<size_t>(x0) * 4u;
    const uint8_t* p10 = base + static_cast<size_t>(y0) * stride + static_cast<size_t>(x1) * 4u;
    const uint8_t* p01 = base + static_cast<size_t>(y1) * stride + static_cast<size_t>(x0) * 4u;
    const uint8_t* p11 = base + static_cast<size_t>(y1) * stride + static_cast<size_t>(x1) * 4u;

    const float w00 = (1.0f - tx) * (1.0f - ty);
    const float w10 = tx * (1.0f - ty);
    const float w01 = (1.0f - tx) * ty;
    const float w11 = tx * ty;

    outR = w00 * p00[0] + w10 * p10[0] + w01 * p01[0] + w11 * p11[0];
    outG = w00 * p00[1] + w10 * p10[1] + w01 * p01[1] + w11 * p11[1];
    outB = w00 * p00[2] + w10 * p10[2] + w01 * p01[2] + w11 * p11[2];
}

int32_t blockSad(
    const uint8_t* aLuma,
    const uint8_t* bLuma,
    int32_t w,
    int32_t h,
    int32_t ax,
    int32_t ay,
    int32_t bx,
    int32_t by,
    int32_t bs) noexcept {
    int32_t sad = 0;
    for (int32_t dy = 0; dy < bs; dy += 2) {
        const int32_t yA = std::clamp(ay + dy, 0, h - 1);
        const int32_t yB = std::clamp(by + dy, 0, h - 1);
        const uint8_t* rowA = aLuma + static_cast<size_t>(yA) * w;
        const uint8_t* rowB = bLuma + static_cast<size_t>(yB) * w;
        for (int32_t dx = 0; dx < bs; dx += 2) {
            const int32_t xA = std::clamp(ax + dx, 0, w - 1);
            const int32_t xB = std::clamp(bx + dx, 0, w - 1);
            sad += std::abs(static_cast<int32_t>(rowA[xA]) - static_cast<int32_t>(rowB[xB]));
        }
    }
    return sad;
}

}  // namespace

ErrorCode enhanceVideoFrameRgba(
    const uint8_t* srcRgba,
    uint8_t* dstRgba,
    int32_t width,
    int32_t height,
    int32_t strideBytes,
    const VideoFrameParams& params) {
    if (!srcRgba || !dstRgba || width <= 0 || height <= 0 || strideBytes < width * 4) {
        return ErrorCode::kInvalidBitmap;
    }

    const bool doSharpen = params.sharpenAndDeband && params.sharpenStrength > 0.01f;
    const bool doDeband = params.sharpenAndDeband && params.debandStrength > 0.01f;
    const bool doHdr = params.hdrBoost && params.hdrStrength > 0.01f;

    if (!doSharpen && !doDeband && !doHdr) {
        if (srcRgba != dstRgba) {
            std::memcpy(dstRgba, srcRgba, static_cast<size_t>(strideBytes) * static_cast<size_t>(height));
        }
        return ErrorCode::kOk;
    }

    // Pass 1: Deband + HDR ACES tone mapping into temporary buffer if CAS follows, else directly to dst.
    std::vector<uint8_t> tmp;
    uint8_t* pass1Out = dstRgba;
    int32_t pass1Stride = strideBytes;
    if (doSharpen) {
        tmp.resize(static_cast<size_t>(strideBytes) * static_cast<size_t>(height));
        pass1Out = tmp.data();
    }

    const float hdrMix = clampf(params.hdrStrength, 0.0f, 1.0f);
    const float debandThresh = lerpf(0.012f, 0.045f, clampf(params.debandStrength, 0.0f, 1.0f));
    const float vibranceAmt = 0.22f * hdrMix;
    const float exposure = lerpf(1.0f, 1.18f, hdrMix);

    const auto pass1Body = [&](int32_t yStart, int32_t yEnd) {
        for (int32_t y = yStart; y < yEnd; ++y) {
        uint8_t* outRow = pass1Out + static_cast<size_t>(y) * static_cast<size_t>(pass1Stride);
        const uint8_t* inRow = srcRgba + static_cast<size_t>(y) * static_cast<size_t>(strideBytes);
        for (int32_t x = 0; x < width; ++x) {
            const uint8_t* px = inRow + static_cast<size_t>(x) * 4u;
            float r = byteToUnit(px[0]);
            float g = byteToUnit(px[1]);
            float b = byteToUnit(px[2]);

            if (doDeband) {
                float nr, ng, nb, sr, sg, sb, wr, wg, wb, er, eg, eb;
                readSample(srcRgba, width, height, strideBytes, x, y - 2, nr, ng, nb);
                readSample(srcRgba, width, height, strideBytes, x, y + 2, sr, sg, sb);
                readSample(srcRgba, width, height, strideBytes, x - 2, y, wr, wg, wb);
                readSample(srcRgba, width, height, strideBytes, x + 2, y, er, eg, eb);
                const float ar = 0.25f * (nr + sr + wr + er);
                const float ag = 0.25f * (ng + sg + wg + eg);
                const float ab = 0.25f * (nb + sb + wb + eb);
                const float diff = std::max({std::fabs(r - ar), std::fabs(g - ag), std::fabs(b - ab)});
                if (diff < debandThresh) {
                    const float w = (1.0f - diff / debandThresh) * 0.65f * params.debandStrength;
                    r = lerpf(r, ar, w);
                    g = lerpf(g, ag, w);
                    b = lerpf(b, ab, w);
                }
            }

            if (doHdr) {
                // Fast perceptual shadow-lift + Narkowicz ACES Filmic curve + gentle vibrance
                const float luma = 0.2126f * r + 0.7152f * g + 0.0722f * b;
                const float lift = (1.0f - clampf(luma, 0.0f, 1.0f)) * 0.08f * hdrMix;
                float hr = acesFilmic((r + lift) * exposure);
                float hg = acesFilmic((g + lift) * exposure);
                float hb = acesFilmic((b + lift) * exposure);
                r = lerpf(r, hr, 0.68f * hdrMix);
                g = lerpf(g, hg, 0.68f * hdrMix);
                b = lerpf(b, hb, 0.68f * hdrMix);

                const float maxC = std::max({r, g, b});
                const float minC = std::min({r, g, b});
                const float sat = maxC - minC;
                const float gray = 0.2126f * r + 0.7152f * g + 0.0722f * b;
                const float vibScale = 1.0f + vibranceAmt * (1.0f - sat);
                r = gray + (r - gray) * vibScale;
                g = gray + (g - gray) * vibScale;
                b = gray + (b - gray) * vibScale;
            }

            uint8_t* dstPx = outRow + static_cast<size_t>(x) * 4u;
            dstPx[0] = unitToByte(r);
            dstPx[1] = unitToByte(g);
            dstPx[2] = unitToByte(b);
            dstPx[3] = px[3];
        }
        }
    };

    parallelRowWaves(height, 8, {}, {}, 0, 1, pass1Body);

    if (!doSharpen) {
        return ErrorCode::kOk;
    }

    // Pass 2: AMD FidelityFX CAS 5-tap cross sharpen (MIT formula)
    const float sharp = clampf(params.sharpenStrength, 0.0f, 1.0f);
    const float casPeak = -1.0f / lerpf(8.0f, 5.0f, sharp);

    const auto casBody = [&](int32_t yStart, int32_t yEnd) {
        for (int32_t y = yStart; y < yEnd; ++y) {
        uint8_t* outRow = dstRgba + static_cast<size_t>(y) * static_cast<size_t>(strideBytes);
        const uint8_t* midRow = pass1Out + static_cast<size_t>(y) * static_cast<size_t>(pass1Stride);
        for (int32_t x = 0; x < width; ++x) {
            float er, eg, eb, br, bg, bb, dr, dg, db, fr, fg, fb, hr, hg, hb;
            readSample(pass1Out, width, height, pass1Stride, x, y, er, eg, eb);
            readSample(pass1Out, width, height, pass1Stride, x, y - 1, br, bg, bb);
            readSample(pass1Out, width, height, pass1Stride, x - 1, y, dr, dg, db);
            readSample(pass1Out, width, height, pass1Stride, x + 1, y, fr, fg, fb);
            readSample(pass1Out, width, height, pass1Stride, x, y + 1, hr, hg, hb);

            auto casChannel = [&](float e, float b, float d, float f, float h) noexcept {
                const float mn = std::min({e, b, d, f, h});
                const float mx = std::max({e, b, d, f, h});
                const float denom = std::max(mx, 1e-4f);
                const float amp = std::sqrt(clampf(std::min(mn, 2.0f - mx) / denom, 0.0f, 1.0f));
                const float w = amp * casPeak;
                return clampf((w * (b + d + f + h) + e) / (1.0f + 4.0f * w), 0.0f, 1.0f);
            };

            uint8_t* dstPx = outRow + static_cast<size_t>(x) * 4u;
            dstPx[0] = unitToByte(casChannel(er, br, dr, fr, hr));
            dstPx[1] = unitToByte(casChannel(eg, bg, dg, fg, hg));
            dstPx[2] = unitToByte(casChannel(eb, bb, db, fb, hb));
            dstPx[3] = midRow[static_cast<size_t>(x) * 4u + 3u];
        }
        }
    };

    parallelRowWaves(height, 8, {}, {}, 0, 1, casBody);
    return ErrorCode::kOk;
}

ErrorCode interpolateVideoFrameRgba(
    const uint8_t* prevRgba,
    const uint8_t* currRgba,
    uint8_t* dstRgba,
    int32_t width,
    int32_t height,
    int32_t strideBytes,
    float alpha) {
    if (!prevRgba || !currRgba || !dstRgba || width <= 0 || height <= 0 || strideBytes < width * 4) {
        return ErrorCode::kInvalidBitmap;
    }

    const float t = clampf(alpha, 0.0f, 1.0f);
    const size_t nPix = static_cast<size_t>(width) * static_cast<size_t>(height);

    // Precompute fast luma buffers for block matching
    std::vector<uint8_t> prevLuma(nPix);
    std::vector<uint8_t> currLuma(nPix);
    for (int32_t y = 0; y < height; ++y) {
        const uint8_t* pRow = prevRgba + static_cast<size_t>(y) * strideBytes;
        const uint8_t* cRow = currRgba + static_cast<size_t>(y) * strideBytes;
        uint8_t* pL = prevLuma.data() + static_cast<size_t>(y) * width;
        uint8_t* cL = currLuma.data() + static_cast<size_t>(y) * width;
        for (int32_t x = 0; x < width; ++x) {
            pL[x] = static_cast<uint8_t>(lumaFast(pRow + static_cast<size_t>(x) * 4u));
            cL[x] = static_cast<uint8_t>(lumaFast(cRow + static_cast<size_t>(x) * 4u));
        }
    }

    constexpr int32_t kBlock = 8;
    constexpr int32_t kSearch = 6;
    const int32_t blocksX = (width + kBlock - 1) / kBlock;
    const int32_t blocksY = (height + kBlock - 1) / kBlock;

    struct MotionVec {
        int8_t dx = 0;
        int8_t dy = 0;
        bool valid = false;
    };
    std::vector<MotionVec> mvs(static_cast<size_t>(blocksX) * static_cast<size_t>(blocksY));

    // Step 1: Block-matching motion estimation (coarse step 2, refine ±1)
    auto estimateRow = [&](int32_t byStart, int32_t byEnd) {
        for (int32_t byIdx = byStart; byIdx < byEnd; ++byIdx) {
        const int32_t by = byIdx * kBlock;
        for (int32_t bxIdx = 0; bxIdx < blocksX; ++bxIdx) {
            const int32_t bx = bxIdx * kBlock;
            int32_t bestDx = 0;
            int32_t bestDy = 0;
            int32_t bestSad = blockSad(prevLuma.data(), currLuma.data(), width, height, bx, by, bx, by, kBlock);

            if (bestSad > 120) {
                for (int32_t dy = -kSearch; dy <= kSearch; dy += 2) {
                    for (int32_t dx = -kSearch; dx <= kSearch; dx += 2) {
                        if (dx == 0 && dy == 0) continue;
                        const int32_t sad = blockSad(
                            prevLuma.data(), currLuma.data(), width, height,
                            bx, by, bx + dx, by + dy, kBlock);
                        if (sad < bestSad) {
                            bestSad = sad;
                            bestDx = dx;
                            bestDy = dy;
                        }
                    }
                }
                const int32_t baseDx = bestDx;
                const int32_t baseDy = bestDy;
                for (int32_t dy = -1; dy <= 1; ++dy) {
                    for (int32_t dx = -1; dx <= 1; ++dx) {
                        if (dx == 0 && dy == 0) continue;
                        const int32_t cdx = std::clamp(baseDx + dx, -kSearch, kSearch);
                        const int32_t cdy = std::clamp(baseDy + dy, -kSearch, kSearch);
                        const int32_t sad = blockSad(
                            prevLuma.data(), currLuma.data(), width, height,
                            bx, by, bx + cdx, by + cdy, kBlock);
                        if (sad < bestSad) {
                            bestSad = sad;
                            bestDx = cdx;
                            bestDy = cdy;
                        }
                    }
                }
            }
            // Scene-cut / occlusion guard: ~16 samples * 32 avg diff = 512
            mvs[static_cast<size_t>(byIdx) * blocksX + bxIdx] = MotionVec{
                static_cast<int8_t>(bestDx),
                static_cast<int8_t>(bestDy),
                bestSad < 560,
            };
        }
        }
    };
    parallelRowWaves(blocksY, 2, {}, {}, 0, 1, estimateRow);

    // Step 2: Motion-compensated bidirectional synthesis
    auto synthRow = [&](int32_t yStart, int32_t yEnd) {
        for (int32_t y = yStart; y < yEnd; ++y) {
        const int32_t byIdx = y / kBlock;
        uint8_t* dstRow = dstRgba + static_cast<size_t>(y) * strideBytes;
        for (int32_t x = 0; x < width; ++x) {
            const int32_t bxIdx = x / kBlock;
            const MotionVec mv = mvs[static_cast<size_t>(byIdx) * blocksX + bxIdx];
            float pr, pg, pb, cr, cg, cb;
            if (mv.valid) {
                sampleBilinearRgba(
                    prevRgba, width, height, strideBytes,
                    static_cast<float>(x) - mv.dx * t,
                    static_cast<float>(y) - mv.dy * t,
                    pr, pg, pb);
                sampleBilinearRgba(
                    currRgba, width, height, strideBytes,
                    static_cast<float>(x) + mv.dx * (1.0f - t),
                    static_cast<float>(y) + mv.dy * (1.0f - t),
                    cr, cg, cb);
            } else {
                const uint8_t* pPx = prevRgba + static_cast<size_t>(y) * strideBytes + static_cast<size_t>(x) * 4u;
                const uint8_t* cPx = currRgba + static_cast<size_t>(y) * strideBytes + static_cast<size_t>(x) * 4u;
                pr = pPx[0]; pg = pPx[1]; pb = pPx[2];
                cr = cPx[0]; cg = cPx[1]; cb = cPx[2];
            }
            uint8_t* outPx = dstRow + static_cast<size_t>(x) * 4u;
            outPx[0] = static_cast<uint8_t>(clampf(lerpf(pr, cr, t), 0.0f, 255.0f) + 0.5f);
            outPx[1] = static_cast<uint8_t>(clampf(lerpf(pg, cg, t), 0.0f, 255.0f) + 0.5f);
            outPx[2] = static_cast<uint8_t>(clampf(lerpf(pb, cb, t), 0.0f, 255.0f) + 0.5f);
            outPx[3] = 255u;
        }
        }
    };
    parallelRowWaves(height, 8, {}, {}, 0, 1, synthRow);
    return ErrorCode::kOk;
}

ErrorCode convertRgbaToYuv420(
    const uint8_t* srcRgba,
    uint8_t* yuvOut,
    int32_t width,
    int32_t height,
    int32_t srcStrideBytes,
    bool semiPlanar) {
    if (!srcRgba || !yuvOut || width <= 0 || height <= 0 || (width & 1) != 0 || (height & 1) != 0) {
        return ErrorCode::kInvalidBitmap;
    }

    const size_t ySize = static_cast<size_t>(width) * static_cast<size_t>(height);
    const size_t uvPlaneSize = ySize / 4u;
    uint8_t* yPlane = yuvOut;
    uint8_t* uPlane = yuvOut + ySize;
    uint8_t* vPlane = uPlane + uvPlaneSize;

    // Parallel BT.601 studio-swing integer conversion with ARM NEON SIMD (16 px/iter on even rows)
    const int32_t halfW = width >> 1;
    auto convertRows = [&](int32_t yStart, int32_t yEnd) {
        for (int32_t y = yStart; y < yEnd; ++y) {
            const uint8_t* row = srcRgba + static_cast<size_t>(y) * static_cast<size_t>(srcStrideBytes);
            uint8_t* yRow = yPlane + static_cast<size_t>(y) * static_cast<size_t>(width);
            const bool sampleUv = (y & 1) == 0;
            const int32_t uvRowIdx = y >> 1;
            int32_t x = 0;

#if NEXO_HAS_NEON
            const uint8x8_t kY66 = vdup_n_u8(66);
            const uint8x8_t kY129 = vdup_n_u8(129);
            const uint8x8_t kY25 = vdup_n_u8(25);
            const uint16x8_t kRound = vdupq_n_u16(128);
            const uint8x8_t kYOff = vdup_n_u8(16);

            if (sampleUv) {
                const int16x8_t kU_R = vdupq_n_s16(-38);
                const int16x8_t kU_G = vdupq_n_s16(-74);
                const int16x8_t kU_B = vdupq_n_s16(112);
                const int16x8_t kV_R = vdupq_n_s16(112);
                const int16x8_t kV_G = vdupq_n_s16(-94);
                const int16x8_t kV_B = vdupq_n_s16(-18);
                const int16x8_t kS128 = vdupq_n_s16(128);

                for (; x + 16 <= width; x += 16) {
                    const uint8x8x4_t p0 = vld4_u8(row + static_cast<size_t>(x) * 4u);
                    const uint8x8x4_t p1 = vld4_u8(row + static_cast<size_t>(x + 8) * 4u);

                    uint16x8_t y0 = vmull_u8(p0.val[0], kY66);
                    y0 = vmlal_u8(y0, p0.val[1], kY129);
                    y0 = vmlal_u8(y0, p0.val[2], kY25);
                    vst1_u8(yRow + x, vqadd_u8(vshrn_n_u16(vaddq_u16(y0, kRound), 8), kYOff));

                    uint16x8_t y1 = vmull_u8(p1.val[0], kY66);
                    y1 = vmlal_u8(y1, p1.val[1], kY129);
                    y1 = vmlal_u8(y1, p1.val[2], kY25);
                    vst1_u8(yRow + x + 8, vqadd_u8(vshrn_n_u16(vaddq_u16(y1, kRound), 8), kYOff));

                    // Subsample even columns (0, 2, 4, ..., 14)
                    const uint8x8_t rEven = vuzp_u8(p0.val[0], p1.val[0]).val[0];
                    const uint8x8_t gEven = vuzp_u8(p0.val[1], p1.val[1]).val[0];
                    const uint8x8_t bEven = vuzp_u8(p0.val[2], p1.val[2]).val[0];

                    const int16x8_t rS = vreinterpretq_s16_u16(vmovl_u8(rEven));
                    const int16x8_t gS = vreinterpretq_s16_u16(vmovl_u8(gEven));
                    const int16x8_t bS = vreinterpretq_s16_u16(vmovl_u8(bEven));

                    int16x8_t uAcc = vmulq_s16(rS, kU_R);
                    uAcc = vmlaq_s16(uAcc, gS, kU_G);
                    uAcc = vmlaq_s16(uAcc, bS, kU_B);
                    uAcc = vaddq_s16(vshrq_n_s16(vaddq_s16(uAcc, kS128), 8), kS128);

                    int16x8_t vAcc = vmulq_s16(rS, kV_R);
                    vAcc = vmlaq_s16(vAcc, gS, kV_G);
                    vAcc = vmlaq_s16(vAcc, bS, kV_B);
                    vAcc = vaddq_s16(vshrq_n_s16(vaddq_s16(vAcc, kS128), 8), kS128);

                    const uint8x8_t uOut = vqmovun_s16(uAcc);
                    const uint8x8_t vOut = vqmovun_s16(vAcc);
                    const size_t uvIdx = static_cast<size_t>(uvRowIdx) * static_cast<size_t>(halfW) +
                                         static_cast<size_t>(x >> 1);
                    if (semiPlanar) {
                        uint8x8x2_t uvInterleaved;
                        uvInterleaved.val[0] = uOut;
                        uvInterleaved.val[1] = vOut;
                        vst2_u8(uPlane + uvIdx * 2u, uvInterleaved);
                    } else {
                        vst1_u8(uPlane + uvIdx, uOut);
                        vst1_u8(vPlane + uvIdx, vOut);
                    }
                }
            } else {
                for (; x + 8 <= width; x += 8) {
                    const uint8x8x4_t p0 = vld4_u8(row + static_cast<size_t>(x) * 4u);
                    uint16x8_t y0 = vmull_u8(p0.val[0], kY66);
                    y0 = vmlal_u8(y0, p0.val[1], kY129);
                    y0 = vmlal_u8(y0, p0.val[2], kY25);
                    vst1_u8(yRow + x, vqadd_u8(vshrn_n_u16(vaddq_u16(y0, kRound), 8), kYOff));
                }
            }
#endif

            for (; x < width; ++x) {
                const uint8_t* px = row + static_cast<size_t>(x) * 4u;
                const int32_t r = px[0];
                const int32_t g = px[1];
                const int32_t b = px[2];
                const int32_t yVal = ((66 * r + 129 * g + 25 * b + 128) >> 8) + 16;
                yRow[x] = static_cast<uint8_t>(std::clamp(yVal, 0, 255));

                if (sampleUv && (x & 1) == 0) {
                    const int32_t uVal = ((-38 * r - 74 * g + 112 * b + 128) >> 8) + 128;
                    const int32_t vVal = ((112 * r - 94 * g - 18 * b + 128) >> 8) + 128;
                    const size_t uvIdx = static_cast<size_t>(uvRowIdx) * static_cast<size_t>(halfW) +
                                         static_cast<size_t>(x >> 1);
                    if (semiPlanar) {
                        uPlane[uvIdx * 2u] = static_cast<uint8_t>(std::clamp(uVal, 0, 255));
                        uPlane[uvIdx * 2u + 1u] = static_cast<uint8_t>(std::clamp(vVal, 0, 255));
                    } else {
                        uPlane[uvIdx] = static_cast<uint8_t>(std::clamp(uVal, 0, 255));
                        vPlane[uvIdx] = static_cast<uint8_t>(std::clamp(vVal, 0, 255));
                    }
                }
            }
        }
    };

    // Even chunk height (16 rows) keeps UV rows aligned while balancing A78 + A55 via work-stealing
    parallelRowWaves(height, 16, {}, {}, 0, 1, convertRows);
    return ErrorCode::kOk;
}

}  // namespace nexo
