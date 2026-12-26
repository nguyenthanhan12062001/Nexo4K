#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace nexo {

struct ModelDirStats {
    int32_t fileCount = 0;
    int64_t totalBytes = 0;
    bool hasRequiredFiles = false;
};

/**
 * Inspects a model pack directory on disk using C++20 std::filesystem.
 * Required filename conventions match official open-source repositories:
 *  - core_sr: realesr-animevideov3-x4.{param,bin} OR realesrgan-x4plus.{param,bin} (or .mnn)
 *  - pro_upscale: realesrgan-x4plus.{param,bin} OR *.mnn / *.onnx
 *  - face_codeformer: codeformer.{mnn,onnx,bin} (or yunet)
 *  - dreamshaper_sd15: text_encoder.mnn, unet.mnn, vae_decoder.mnn, tokenizer.mtok (Alibaba MNN SD1.5)
 *  - video_rife: *.param/*.bin or *.mnn
 */
ModelDirStats inspectModelPack(const std::string& modelsRootDir, const std::string& packId);

}  // namespace nexo
