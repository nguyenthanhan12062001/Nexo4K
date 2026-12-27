#include "sr_engine.hpp"

#include <algorithm>
#include <cmath>
#include <mutex>
#include <vector>

#ifdef NEXO_HAVE_NCNN
#include <android/log.h>
#include <net.h>
#include <sys/stat.h>

#define SR_TAG "Nexo4KSR"
#define SR_LOGI(...) __android_log_print(ANDROID_LOG_INFO, SR_TAG, __VA_ARGS__)
#define SR_LOGE(...) __android_log_print(ANDROID_LOG_ERROR, SR_TAG, __VA_ARGS__)
#endif

namespace nexo {

bool isNcnnRuntimeCompiled() noexcept {
#ifdef NEXO_HAVE_NCNN
    return true;
#else
    return false;
#endif
}

#ifdef NEXO_HAVE_NCNN
namespace {

struct SrNetCache {
    ncnn::Net* net = nullptr;
    std::string paramPath;
    std::string binPath;
    int64_t mtimeSec = 0;
    bool useGpu = false;
};

std::mutex gSrMutex;
SrNetCache gSrCache;

bool loadSrNetLocked(const SrModelPaths& model, bool useGpu) {
    struct stat st{};
    if (::stat(model.binPath.c_str(), &st) != 0) return false;
    const int64_t mtime = static_cast<int64_t>(st.st_mtim.tv_sec);

    if (gSrCache.net &&
        gSrCache.paramPath == model.paramPath &&
        gSrCache.binPath == model.binPath &&
        gSrCache.mtimeSec == mtime &&
        gSrCache.useGpu == useGpu) {
        return true;
    }

    delete gSrCache.net;
    gSrCache = SrNetCache{};

    auto* net = new ncnn::Net();
    net->opt.use_vulkan_compute = useGpu;
    net->opt.use_fp16_packed = true;
    net->opt.use_fp16_storage = true;
    net->opt.use_fp16_arithmetic = true;
    net->opt.use_packing_layout = true;
    net->opt.lightmode = true;

    if (net->load_param(model.paramPath.c_str()) != 0 ||
        net->load_model(model.binPath.c_str()) != 0) {
        SR_LOGE("Failed to load ncnn SR model: %s / %s", model.paramPath.c_str(), model.binPath.c_str());
        delete net;
        return false;
    }

    gSrCache.net = net;
    gSrCache.paramPath = model.paramPath;
    gSrCache.binPath = model.binPath;
    gSrCache.mtimeSec = mtime;
    gSrCache.useGpu = useGpu;
    SR_LOGI("Loaded NCNN SR model %s (vulkan=%d)", model.paramPath.c_str(), useGpu ? 1 : 0);
    return true;
}

}  // namespace

ErrorCode runNcnnSuperResolution(
    const ImageBuffer& src,
    ImageBuffer& dst,
    const SrModelPaths& model,
    int32_t tileSize,
    bool useGpu,
    const CancelCheck& isCancelled,
    const std::function<void(int32_t done, int32_t total)>& onProgress) {
    if (model.paramPath.empty() || model.binPath.empty()) return ErrorCode::kModelMissing;
    if (src.width <= 0 || src.height <= 0) return ErrorCode::kInvalidBitmap;

    const int32_t scale = std::max(2, model.scale);
    const int32_t dstW = src.width * scale;
    const int32_t dstH = src.height * scale;
    if (!dst.allocate(dstW, dstH)) return ErrorCode::kOutOfMemory;

    std::lock_guard<std::mutex> lock(gSrMutex);
    if (!loadSrNetLocked(model, useGpu)) {
        return ErrorCode::kModelMissing;
    }

    // Clamp tile size safely for mobile GPU memory (e.g., Adreno 642L 8GB RAM).
    const int32_t tile = std::clamp(tileSize, 128, 384);
    constexpr int32_t kPrepad = 10;
    const int32_t xTiles = (src.width + tile - 1) / tile;
    const int32_t yTiles = (src.height + tile - 1) / tile;
    const int32_t totalTiles = xTiles * yTiles;
    int32_t doneTiles = 0;

    // Input/output blob names used by Real-ESRGAN NCNN checkpoints ("data" / "output").
    const auto inputNames = gSrCache.net->input_names();
    const auto outputNames = gSrCache.net->output_names();
    const char* inBlob = inputNames.empty() ? "data" : inputNames.front();
    const char* outBlob = outputNames.empty() ? "output" : outputNames.back();

    for (int32_t ty = 0; ty < yTiles; ++ty) {
        for (int32_t tx = 0; tx < xTiles; ++tx) {
            if (isCancelled && isCancelled()) return ErrorCode::kCancelled;

            const int32_t x0 = tx * tile;
            const int32_t y0 = ty * tile;
            const int32_t tw = std::min(tile, src.width - x0);
            const int32_t th = std::min(tile, src.height - y0);

            const int32_t px0 = std::max(0, x0 - kPrepad);
            const int32_t py0 = std::max(0, y0 - kPrepad);
            const int32_t px1 = std::min(src.width, x0 + tw + kPrepad);
            const int32_t py1 = std::min(src.height, y0 + th + kPrepad);
            const int32_t pw = px1 - px0;
            const int32_t ph = py1 - py0;

            ncnn::Mat inMat(pw, ph, 3);
            float* inR = inMat.channel(0);
            float* inG = inMat.channel(1);
            float* inB = inMat.channel(2);

            for (int32_t y = 0; y < ph; ++y) {
                const size_t sRow = static_cast<size_t>(py0 + y) * src.width;
                const size_t mRow = static_cast<size_t>(y) * pw;
                for (int32_t x = 0; x < pw; ++x) {
                    const size_t si = sRow + px0 + x;
                    inR[mRow + x] = linearToSrgb(src.r[si]);
                    inG[mRow + x] = linearToSrgb(src.g[si]);
                    inB[mRow + x] = linearToSrgb(src.b[si]);
                }
            }

            ncnn::Mat outMat;
            ncnn::Extractor ex = gSrCache.net->create_extractor();
            ex.input(inBlob, inMat);
            const int32_t cropX = (x0 - px0) * scale;
            const int32_t cropY = (y0 - py0) * scale;
            const int32_t outTileW = tw * scale;
            const int32_t outTileH = th * scale;
            if (ex.extract(outBlob, outMat) != 0 ||
                outMat.empty() ||
                outMat.c < 3 ||
                outMat.w < (cropX + outTileW) ||
                outMat.h < (cropY + outTileH)) {
                SR_LOGE("NCNN extractor failed on tile (%d,%d)", tx, ty);
                return ErrorCode::kInternalError;
            }

            const float* outR = outMat.channel(0);
            const float* outG = outMat.channel(1);
            const float* outB = outMat.channel(2);

            for (int32_t y = 0; y < outTileH; ++y) {
                const size_t dRow = static_cast<size_t>(y0 * scale + y) * dstW;
                const size_t oRow = static_cast<size_t>(cropY + y) * outMat.w;
                for (int32_t x = 0; x < outTileW; ++x) {
                    const size_t di = dRow + x0 * scale + x;
                    const size_t oi = oRow + cropX + x;
                    dst.r[di] = srgbToLinear(clampf(outR[oi], 0.0f, 1.0f));
                    dst.g[di] = srgbToLinear(clampf(outG[oi], 0.0f, 1.0f));
                    dst.b[di] = srgbToLinear(clampf(outB[oi], 0.0f, 1.0f));
                    dst.a[di] = 255u;
                }
            }

            ++doneTiles;
            if (onProgress) onProgress(doneTiles, totalTiles);
        }
    }

    return ErrorCode::kOk;
}

void releaseSrCache() noexcept {
    std::lock_guard<std::mutex> lock(gSrMutex);
    delete gSrCache.net;
    gSrCache = SrNetCache{};
}

#else

ErrorCode runNcnnSuperResolution(
    const ImageBuffer& /* src */,
    ImageBuffer& /* dst */,
    const SrModelPaths& /* model */,
    int32_t /* tileSize */,
    bool /* useGpu */,
    const CancelCheck& /* isCancelled */,
    const std::function<void(int32_t, int32_t)>& /* onProgress */) {
    return ErrorCode::kRuntimeUnavailable;
}

void releaseSrCache() noexcept {}

#endif

}  // namespace nexo
