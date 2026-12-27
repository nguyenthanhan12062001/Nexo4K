#pragma once

#include <cstdint>
#include <string>

namespace nexo {

struct ModelDirStats {
    int32_t fileCount = 0;
    int64_t totalBytes = 0;
    bool hasRequiredFiles = false;
    uint64_t fingerprintInode = 0;
    int64_t fingerprintMtimeSec = 0;
    int64_t fingerprintMtimeNsec = 0;
};

struct SrModelPaths {
    std::string paramPath;
    std::string binPath;
    int32_t scale = 4;
    bool isAnime = false;
};

ModelDirStats inspectModelPack(const std::string& modelsRootDir, const std::string& packId);
bool prepareCachedModel(const std::string& modelsRootDir, const std::string& packId, bool useGpu);
bool isModelCached(const std::string& packId);
void releaseModelCache();
bool probeVulkanLoader() noexcept;

/**
 * Returns the full path to a validated Stable Diffusion 1.5 checkpoint (.gguf, .safetensors, .ckpt)
 * inside `<modelsRootDir>/<packId>/`, or empty string if none is installed.
 */
std::string findSdCheckpointPath(const std::string& modelsRootDir, const std::string& packId);

/**
 * Returns optional ControlNet Tile model path (e.g. `*controlnet*tile*` .safetensors/.pth/.gguf)
 * inside `<modelsRootDir>/<packId>/` for layout-preserving SD 1.5 Img2Img.
 */
std::string findSdControlNetTilePath(const std::string& modelsRootDir, const std::string& packId);

/**
 * Returns optional TAESD (Tiny AutoEncoder) path inside `<modelsRootDir>/<packId>/`
 * for fast low-RAM VAE decoding & sampling preview acceleration.
 */
std::string findSdTaesdPath(const std::string& modelsRootDir, const std::string& packId);

/**
 * Returns optional Custom VAE path (e.g. `vae-ft-mse-840000-ema-pruned.safetensors`)
 * inside `<modelsRootDir>/sd15_vae/` or `<modelsRootDir>/<packId>/`.
 */
std::string findSdVaePath(const std::string& modelsRootDir, const std::string& packId);

/**
 * Returns optional LCM-LoRA path inside `<modelsRootDir>/sd15_lcm_lora/`
 * or `<modelsRootDir>/<packId>/` for 4-6 step fast diffusion.
 */
std::string findSdLcmLoraPath(const std::string& modelsRootDir, const std::string& packId);

/**
 * Returns NCNN Real-ESRGAN (.param + .bin) model paths inside `<modelsRootDir>/core_sr/`,
 * preferring anime model when preferAnime is true.
 */
SrModelPaths findSrModelPaths(const std::string& modelsRootDir, bool preferAnime);

struct RifeModelPaths {
    std::string paramPath;
    std::string binPath;
};

/**
 * Returns NCNN RIFE v4.6 (.param + .bin) model paths inside `<modelsRootDir>/video_rife/`.
 */
RifeModelPaths findRifeModelPaths(const std::string& modelsRootDir);

/**
 * Returns true if both CodeFormer and YuNet ONNX weights exist and pass basic integrity checks.
 */
bool hasCodeFormerOnnxWeights(const std::string& modelsRootDir);

}  // namespace nexo
