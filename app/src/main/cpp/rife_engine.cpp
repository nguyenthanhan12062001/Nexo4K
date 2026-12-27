#include "rife_engine.hpp"
#include "model_registry.hpp"

#include <algorithm>
#include <cmath>
#include <mutex>

#ifdef NEXO_HAVE_NCNN
#include <android/log.h>
#include <net.h>
#include <sys/stat.h>

#define RIFE_TAG "Nexo4KRIFE"
#define RIFE_LOGI(...) __android_log_print(ANDROID_LOG_INFO, RIFE_TAG, __VA_ARGS__)
#define RIFE_LOGE(...) __android_log_print(ANDROID_LOG_ERROR, RIFE_TAG, __VA_ARGS__)
#endif

namespace nexo {

bool isRifeRuntimeCompiled() noexcept {
#ifdef NEXO_HAVE_NCNN
    return true;
#else
    return false;
#endif
}

#ifdef NEXO_HAVE_NCNN
namespace {

struct RifeNetCache {
    ncnn::Net* net = nullptr;
    std::string paramPath;
    std::string binPath;
    int64_t mtimeSec = 0;
    bool useGpu = false;
};

std::mutex gRifeMutex;
RifeNetCache gRifeCache;

bool loadRifeLocked(const RifeModelPaths& model, bool useGpu) {
    struct stat st{};
    if (::stat(model.binPath.c_str(), &st) != 0) return false;
    const int64_t mtime = static_cast<int64_t>(st.st_mtim.tv_sec);

    if (gRifeCache.net &&
        gRifeCache.paramPath == model.paramPath &&
        gRifeCache.binPath == model.binPath &&
        gRifeCache.mtimeSec == mtime &&
        gRifeCache.useGpu == useGpu) {
        return true;
    }

    delete gRifeCache.net;
    gRifeCache = RifeNetCache{};

    auto* net = new ncnn::Net();
    net->opt.use_vulkan_compute = useGpu;
    net->opt.use_fp16_packed = true;
    net->opt.use_fp16_storage = true;
    net->opt.use_fp16_arithmetic = true;
    net->opt.use_packing_layout = true;
    net->opt.lightmode = true;

    if (net->load_param(model.paramPath.c_str()) != 0 ||
        net->load_model(model.binPath.c_str()) != 0) {
        RIFE_LOGE("Failed to load RIFE NCNN model: %s / %s", model.paramPath.c_str(), model.binPath.c_str());
        delete net;
        return false;
    }

    gRifeCache.net = net;
    gRifeCache.paramPath = model.paramPath;
    gRifeCache.binPath = model.binPath;
    gRifeCache.mtimeSec = mtime;
    gRifeCache.useGpu = useGpu;
    RIFE_LOGI("Loaded RIFE NCNN model %s (vulkan=%d)", model.paramPath.c_str(), useGpu ? 1 : 0);
    return true;
}

}  // namespace

ErrorCode runNcnnRifeInterpolation(
    const uint8_t* prevRgba,
    const uint8_t* currRgba,
    uint8_t* dstRgba,
    int32_t width,
    int32_t height,
    int32_t strideBytes,
    float alpha,
    const std::string& modelsRootDir,
    bool useGpu) {
    if (!prevRgba || !currRgba || !dstRgba || width <= 0 || height <= 0 || strideBytes < width * 4) {
        return ErrorCode::kInvalidBitmap;
    }

    const RifeModelPaths model = findRifeModelPaths(modelsRootDir);
    if (model.paramPath.empty() || model.binPath.empty()) {
        return ErrorCode::kModelMissing;
    }

    std::lock_guard<std::mutex> lock(gRifeMutex);
    if (!loadRifeLocked(model, useGpu && probeVulkanLoader())) {
        return ErrorCode::kModelMissing;
    }

    // RIFE requires dimensions divisible by 32.
    const int32_t wPad = ((width + 31) / 32) * 32;
    const int32_t hPad = ((height + 31) / 32) * 32;

    ncnn::Mat in0(wPad, hPad, 3);
    ncnn::Mat in1(wPad, hPad, 3);
    in0.fill(0.0f);
    in1.fill(0.0f);

    float* p0R = in0.channel(0);
    float* p0G = in0.channel(1);
    float* p0B = in0.channel(2);
    float* p1R = in1.channel(0);
    float* p1G = in1.channel(1);
    float* p1B = in1.channel(2);

    const float inv255 = 1.0f / 255.0f;
    for (int32_t y = 0; y < height; ++y) {
        const uint8_t* r0 = prevRgba + static_cast<size_t>(y) * static_cast<size_t>(strideBytes);
        const uint8_t* r1 = currRgba + static_cast<size_t>(y) * static_cast<size_t>(strideBytes);
        const size_t mRow = static_cast<size_t>(y) * static_cast<size_t>(wPad);
        for (int32_t x = 0; x < width; ++x) {
            const uint8_t* px0 = r0 + static_cast<size_t>(x) * 4u;
            const uint8_t* px1 = r1 + static_cast<size_t>(x) * 4u;
            p0R[mRow + x] = px0[0] * inv255;
            p0G[mRow + x] = px0[1] * inv255;
            p0B[mRow + x] = px0[2] * inv255;
            p1R[mRow + x] = px1[0] * inv255;
            p1G[mRow + x] = px1[1] * inv255;
            p1B[mRow + x] = px1[2] * inv255;
        }
    }

    ncnn::Mat timeStep(1);
    timeStep[0] = clampf(alpha, 0.0f, 1.0f);

    const auto inputNames = gRifeCache.net->input_names();
    const auto outputNames = gRifeCache.net->output_names();
    const char* in0Name = inputNames.size() > 0 ? inputNames[0] : "in0";
    const char* in1Name = inputNames.size() > 1 ? inputNames[1] : "in1";
    const char* tName = inputNames.size() > 2 ? inputNames[2] : "in2";
    const char* outName = outputNames.empty() ? "out0" : outputNames.back();

    ncnn::Extractor ex = gRifeCache.net->create_extractor();
    ex.input(in0Name, in0);
    ex.input(in1Name, in1);
    if (inputNames.size() >= 3) {
        ex.input(tName, timeStep);
    }

    ncnn::Mat outMat;
    if (ex.extract(outName, outMat) != 0 || outMat.empty() || outMat.c < 3 || outMat.w < width || outMat.h < height) {
        RIFE_LOGE("RIFE extract failed (%s)", outName);
        return ErrorCode::kInternalError;
    }

    const float* oR = outMat.channel(0);
    const float* oG = outMat.channel(1);
    const float* oB = outMat.channel(2);
    for (int32_t y = 0; y < height; ++y) {
        uint8_t* dstRow = dstRgba + static_cast<size_t>(y) * static_cast<size_t>(strideBytes);
        const size_t oRow = static_cast<size_t>(y) * static_cast<size_t>(outMat.w);
        for (int32_t x = 0; x < width; ++x) {
            uint8_t* px = dstRow + static_cast<size_t>(x) * 4u;
            px[0] = static_cast<uint8_t>(clampf(oR[oRow + x], 0.0f, 1.0f) * 255.0f + 0.5f);
            px[1] = static_cast<uint8_t>(clampf(oG[oRow + x], 0.0f, 1.0f) * 255.0f + 0.5f);
            px[2] = static_cast<uint8_t>(clampf(oB[oRow + x], 0.0f, 1.0f) * 255.0f + 0.5f);
            px[3] = 255u;
        }
    }

    return ErrorCode::kOk;
}

void releaseRifeCache() noexcept {
    std::lock_guard<std::mutex> lock(gRifeMutex);
    delete gRifeCache.net;
    gRifeCache = RifeNetCache{};
}

#else

ErrorCode runNcnnRifeInterpolation(
    const uint8_t* /* prevRgba */,
    const uint8_t* /* currRgba */,
    uint8_t* /* dstRgba */,
    int32_t /* width */,
    int32_t /* height */,
    int32_t /* strideBytes */,
    float /* alpha */,
    const std::string& /* modelsRootDir */,
    bool /* useGpu */) {
    return ErrorCode::kRuntimeUnavailable;
}

void releaseRifeCache() noexcept {}

#endif

}  // namespace nexo
