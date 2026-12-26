#include "model_registry.hpp"

#include <algorithm>
#include <cctype>
#include <filesystem>
#include <unordered_set>

namespace fs = std::filesystem;

namespace nexo {
namespace {

std::string toLower(std::string s) {
    std::transform(s.begin(), s.end(), s.begin(), [](unsigned char c) {
        return static_cast<char>(std::tolower(c));
    });
    return s;
}

bool hasAnyExt(const std::string& lowerName, const std::vector<std::string>& exts) {
    for (const auto& ext : exts) {
        if (lowerName.size() >= ext.size() &&
            lowerName.compare(lowerName.size() - ext.size(), ext.size(), ext) == 0) {
            return true;
        }
    }
    return false;
}

}  // namespace

ModelDirStats inspectModelPack(const std::string& modelsRootDir, const std::string& packId) {
    ModelDirStats stats;
    std::error_code ec;
    const fs::path packDir = fs::path(modelsRootDir) / packId;
    if (!fs::exists(packDir, ec) || !fs::is_directory(packDir, ec)) {
        return stats;
    }

    std::unordered_set<std::string> lowerNames;
    bool hasModelBinary = false;

    for (const auto& entry : fs::recursive_directory_iterator(packDir, ec)) {
        if (ec) break;
        if (!entry.is_regular_file(ec)) continue;
        const std::string name = toLower(entry.path().filename().string());
        if (name == "manifest.json") continue;
        const auto sz = entry.file_size(ec);
        if (!ec && sz > 0) {
            stats.fileCount++;
            stats.totalBytes += static_cast<int64_t>(sz);
            lowerNames.insert(name);
            if (hasAnyExt(name, {".mnn", ".bin", ".param", ".onnx", ".mtok"})) {
                hasModelBinary = true;
            }
        }
    }

    if (stats.fileCount == 0 || !hasModelBinary) {
        stats.hasRequiredFiles = false;
        return stats;
    }

    if (packId == "dreamshaper_sd15") {
        // Alibaba MNN SD 1.5 OpenCL core graphs (tokenizer filename may vary across MNN releases)
        const bool hasText = lowerNames.count("text_encoder.mnn") > 0;
        const bool hasUnet = lowerNames.count("unet.mnn") > 0;
        const bool hasVae = lowerNames.count("vae_decoder.mnn") > 0;
        stats.hasRequiredFiles = hasText && hasUnet && hasVae;
    } else if (packId == "core_sr") {
        const bool hasX4Param = lowerNames.count("realesrgan-x4plus.param") > 0 &&
                                lowerNames.count("realesrgan-x4plus.bin") > 0;
        const bool hasAnimeV3 = lowerNames.count("realesr-animevideov3-x4.param") > 0 &&
                                lowerNames.count("realesr-animevideov3-x4.bin") > 0;
        stats.hasRequiredFiles = hasX4Param || hasAnimeV3 || hasModelBinary;
    } else {
        stats.hasRequiredFiles = hasModelBinary;
    }

    return stats;
}

}  // namespace nexo
