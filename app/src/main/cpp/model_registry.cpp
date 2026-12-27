#include "model_registry.hpp"

#include <algorithm>
#include <cctype>
#include <cstring>
#include <dlfcn.h>
#include <filesystem>
#include <fstream>
#include <limits>
#include <mutex>
#include <sys/stat.h>
#include <unordered_set>
#include <vector>

namespace fs = std::filesystem;

namespace nexo {
namespace {

std::string toLower(std::string s) {
    std::transform(s.begin(), s.end(), s.begin(), [](unsigned char c) {
        return static_cast<char>(std::tolower(c));
    });
    return s;
}

bool endsWith(const std::string& lowerName, const std::string& ext) {
    return lowerName.size() >= ext.size() &&
           lowerName.compare(lowerName.size() - ext.size(), ext.size(), ext) == 0;
}

bool hasAnyExt(const std::string& lowerName, const std::vector<std::string>& exts) {
    for (const auto& ext : exts) {
        if (endsWith(lowerName, ext)) return true;
    }
    return false;
}

bool looksLikeHtmlError(const char* buf, size_t n) {
    if (n < 5) return false;
    std::string head(buf, std::min<size_t>(n, 64));
    std::string lower = toLower(head);
    return lower.find("<!doc") != std::string::npos ||
           lower.find("<html") != std::string::npos ||
           lower.find("<?xml") != std::string::npos;
}

bool validateModelFileIntegrity(const fs::path& filePath, const std::string& lowerName, uint64_t fileSize) {
    std::ifstream in(filePath, std::ios::binary);
    if (!in) return false;

    char head[128] = {};
    in.read(head, sizeof(head));
    const auto readCount = static_cast<size_t>(in.gcount());
    if (readCount == 0 || looksLikeHtmlError(head, readCount)) {
        return false;
    }

    if (endsWith(lowerName, ".param")) {
        std::string prefix(head, readCount);
        return prefix.find("7767517") != std::string::npos;
    }

    if (endsWith(lowerName, ".gguf")) {
        // GGUF magic header bytes: "GGUF"
        return fileSize >= 24ULL && readCount >= 4 && std::memcmp(head, "GGUF", 4) == 0;
    }

    if (endsWith(lowerName, ".safetensors")) {
        constexpr uint64_t kMaxSafetensorsHeader = 64ULL * 1024ULL * 1024ULL;
        if (fileSize < 16ULL || readCount < 8) return false;
        uint64_t headerSize = 0;
        std::memcpy(&headerSize, head, sizeof(uint64_t));
        if (headerSize == 0 || headerSize > kMaxSafetensorsHeader || headerSize > fileSize - 8ULL) {
            return false;
        }
        return true;
    }

    if (hasAnyExt(lowerName, {".mnn", ".bin", ".onnx", ".mtok", ".ckpt"})) {
        return fileSize >= 16ULL;
    }

    return true;
}

struct CachedModelEntry {
    std::string modelsRootDir;
    std::string packId;
    bool useGpu = false;
    ModelDirStats stats{};
};

std::mutex gCacheMutex;
CachedModelEntry gCachedModel;

}  // namespace

ModelDirStats inspectModelPack(const std::string& modelsRootDir, const std::string& packId) {
    ModelDirStats stats;
    if (modelsRootDir.empty() || packId.empty()) return stats;

    std::error_code ec;
    const fs::path packDir = fs::path(modelsRootDir) / packId;
    if (!fs::exists(packDir, ec) || !fs::is_directory(packDir, ec)) {
        return stats;
    }

    std::unordered_set<std::string> lowerNames;
    bool hasModelBinary = false;
    bool hasSdCheckpoint = false;
    bool primaryCaptured = false;

    for (const auto& entry : fs::recursive_directory_iterator(packDir, ec)) {
        if (ec) break;
        if (!entry.is_regular_file(ec)) continue;
        const std::string name = toLower(entry.path().filename().string());
        if (name == "manifest.json" || name.ends_with(".part") || name.ends_with(".tmp")) continue;

        const uint64_t sz = entry.file_size(ec);
        if (ec || sz == 0 || sz > static_cast<uint64_t>(std::numeric_limits<int64_t>::max())) {
            continue;
        }
        if (stats.totalBytes > std::numeric_limits<int64_t>::max() - static_cast<int64_t>(sz)) {
            stats.hasRequiredFiles = false;
            return stats;
        }

        const bool isModelArtifact = hasAnyExt(
            name, {".mnn", ".bin", ".param", ".onnx", ".mtok", ".safetensors", ".ckpt", ".gguf"});
        if (isModelArtifact && !validateModelFileIntegrity(entry.path(), name, sz)) {
            continue;
        }

        stats.fileCount++;
        stats.totalBytes += static_cast<int64_t>(sz);
        lowerNames.insert(name);
        if (isModelArtifact) {
            hasModelBinary = true;
            if (hasAnyExt(name, {".gguf", ".safetensors", ".ckpt"})) {
                hasSdCheckpoint = true;
            }
            struct stat st{};
            if (::stat(entry.path().c_str(), &st) == 0) {
                const int64_t mSec = static_cast<int64_t>(st.st_mtim.tv_sec);
                const int64_t mNsec = static_cast<int64_t>(st.st_mtim.tv_nsec);
                if (!primaryCaptured ||
                    mSec > stats.fingerprintMtimeSec ||
                    (mSec == stats.fingerprintMtimeSec && mNsec > stats.fingerprintMtimeNsec)) {
                    stats.fingerprintInode = static_cast<uint64_t>(st.st_ino);
                    stats.fingerprintMtimeSec = mSec;
                    stats.fingerprintMtimeNsec = mNsec;
                    primaryCaptured = true;
                }
            }
        }
    }

    if (stats.fileCount == 0 || !hasModelBinary) {
        stats.hasRequiredFiles = false;
        return stats;
    }

    if (packId == "dreamshaper_sd15") {
        // stable-diffusion.cpp natively loads .gguf / .safetensors / .ckpt single-file checkpoints.
        stats.hasRequiredFiles = hasSdCheckpoint;
    } else if (packId == "sd15_lcm_lora" || packId == "sd15_vae") {
        stats.hasRequiredFiles = hasSdCheckpoint || hasModelBinary;
    } else if (packId == "core_sr") {
        const bool hasX4Param = lowerNames.count("realesrgan-x4plus.param") > 0 &&
                                lowerNames.count("realesrgan-x4plus.bin") > 0;
        const bool hasAnimeV3 = lowerNames.count("realesr-animevideov3-x4.param") > 0 &&
                                lowerNames.count("realesr-animevideov3-x4.bin") > 0;
        stats.hasRequiredFiles = hasX4Param || hasAnimeV3;
    } else {
        stats.hasRequiredFiles = hasModelBinary;
    }

    return stats;
}

std::string findSdCheckpointPath(const std::string& modelsRootDir, const std::string& packId) {
    if (modelsRootDir.empty() || packId.empty()) return {};
    std::error_code ec;
    const fs::path packDir = fs::path(modelsRootDir) / packId;
    if (!fs::exists(packDir, ec) || !fs::is_directory(packDir, ec)) return {};

    // Prefer quantized .gguf first (lowest RAM on mobile), then .safetensors, then .ckpt.
    std::string bestGguf;
    std::string bestSafetensors;
    std::string bestCkpt;

    for (const auto& entry : fs::recursive_directory_iterator(packDir, ec)) {
        if (ec || !entry.is_regular_file(ec)) continue;
        const std::string lower = toLower(entry.path().filename().string());
        const uint64_t sz = entry.file_size(ec);
        if (ec || sz < 1024ULL * 1024ULL) continue;  // Skip tiny metadata/corrupt files
        if (!validateModelFileIntegrity(entry.path(), lower, sz)) continue;

        const bool isAux = lower.find("controlnet") != std::string::npos ||
                           lower.find("control_v11") != std::string::npos ||
                           lower.find("taesd") != std::string::npos ||
                           lower.find("lora") != std::string::npos ||
                           lower.find("vae") != std::string::npos;
        if (isAux) continue;

        if (endsWith(lower, ".gguf") && bestGguf.empty()) {
            bestGguf = entry.path().string();
        } else if (endsWith(lower, ".safetensors") && bestSafetensors.empty()) {
            bestSafetensors = entry.path().string();
        } else if (endsWith(lower, ".ckpt") && bestCkpt.empty()) {
            bestCkpt = entry.path().string();
        }
    }

    if (!bestGguf.empty()) return bestGguf;
    if (!bestSafetensors.empty()) return bestSafetensors;
    return bestCkpt;
}

std::string findSdControlNetTilePath(const std::string& modelsRootDir, const std::string& packId) {
    if (modelsRootDir.empty() || packId.empty()) return {};
    std::error_code ec;
    const fs::path packDir = fs::path(modelsRootDir) / packId;
    if (!fs::exists(packDir, ec) || !fs::is_directory(packDir, ec)) return {};

    for (const auto& entry : fs::recursive_directory_iterator(packDir, ec)) {
        if (ec || !entry.is_regular_file(ec)) continue;
        const std::string lower = toLower(entry.path().filename().string());
        const uint64_t sz = entry.file_size(ec);
        if (ec || sz < 1024ULL * 1024ULL) continue;
        if (!hasAnyExt(lower, {".safetensors", ".pth", ".gguf", ".ckpt"})) continue;
        const bool isControlNet = lower.find("controlnet") != std::string::npos ||
                                  lower.find("control_v11") != std::string::npos;
        if (!isControlNet) continue;
        if (!validateModelFileIntegrity(entry.path(), lower, sz)) continue;
        return entry.path().string();
    }
    return {};
}

std::string findSdTaesdPath(const std::string& modelsRootDir, const std::string& packId) {
    if (modelsRootDir.empty() || packId.empty()) return {};
    std::error_code ec;
    const fs::path packDir = fs::path(modelsRootDir) / packId;
    if (!fs::exists(packDir, ec) || !fs::is_directory(packDir, ec)) return {};

    for (const auto& entry : fs::recursive_directory_iterator(packDir, ec)) {
        if (ec || !entry.is_regular_file(ec)) continue;
        const std::string lower = toLower(entry.path().filename().string());
        const uint64_t sz = entry.file_size(ec);
        if (ec || sz < 64ULL * 1024ULL) continue;
        if (!hasAnyExt(lower, {".safetensors", ".bin", ".pth", ".gguf"})) continue;
        if (lower.find("taesd") == std::string::npos) continue;
        if (!validateModelFileIntegrity(entry.path(), lower, sz)) continue;
        return entry.path().string();
    }
    return {};
}

std::string findSdVaePath(const std::string& modelsRootDir, const std::string& packId) {
    if (modelsRootDir.empty()) return {};
    std::error_code ec;
    const fs::path roots[2] = {
        fs::path(modelsRootDir) / "sd15_vae",
        packId.empty() ? fs::path() : (fs::path(modelsRootDir) / packId),
    };
    for (int idx = 0; idx < 2; ++idx) {
        const fs::path& dir = roots[idx];
        if (dir.empty() || !fs::exists(dir, ec) || !fs::is_directory(dir, ec)) continue;
        for (const auto& entry : fs::recursive_directory_iterator(dir, ec)) {
            if (ec || !entry.is_regular_file(ec)) continue;
            const std::string lower = toLower(entry.path().filename().string());
            const uint64_t sz = entry.file_size(ec);
            if (ec || sz < 16ULL * 1024ULL * 1024ULL) continue;
            if (!hasAnyExt(lower, {".safetensors", ".ckpt", ".gguf", ".pt"})) continue;
            if (idx == 1 && lower.find("vae") == std::string::npos) continue;
            if (!validateModelFileIntegrity(entry.path(), lower, sz)) continue;
            return entry.path().string();
        }
    }
    return {};
}

std::string findSdLcmLoraPath(const std::string& modelsRootDir, const std::string& packId) {
    if (modelsRootDir.empty()) return {};
    std::error_code ec;
    const fs::path roots[2] = {
        fs::path(modelsRootDir) / "sd15_lcm_lora",
        packId.empty() ? fs::path() : (fs::path(modelsRootDir) / packId),
    };
    for (int idx = 0; idx < 2; ++idx) {
        const fs::path& dir = roots[idx];
        if (dir.empty() || !fs::exists(dir, ec) || !fs::is_directory(dir, ec)) continue;
        for (const auto& entry : fs::recursive_directory_iterator(dir, ec)) {
            if (ec || !entry.is_regular_file(ec)) continue;
            const std::string lower = toLower(entry.path().filename().string());
            const uint64_t sz = entry.file_size(ec);
            if (ec || sz < 1024ULL * 1024ULL) continue;
            if (!hasAnyExt(lower, {".safetensors", ".ckpt", ".gguf"})) continue;
            if (idx == 1 && lower.find("lcm") == std::string::npos && lower.find("lora") == std::string::npos) {
                continue;
            }
            if (!validateModelFileIntegrity(entry.path(), lower, sz)) continue;
            return entry.path().string();
        }
    }
    return {};
}

SrModelPaths findSrModelPaths(const std::string& modelsRootDir, bool preferAnime) {
    SrModelPaths out;
    if (modelsRootDir.empty()) return out;
    std::error_code ec;
    const fs::path packDir = fs::path(modelsRootDir) / "core_sr";
    if (!fs::exists(packDir, ec) || !fs::is_directory(packDir, ec)) return out;

    const fs::path animeParam = packDir / "realesr-animevideov3-x4.param";
    const fs::path animeBin = packDir / "realesr-animevideov3-x4.bin";
    const fs::path photoParam = packDir / "realesrgan-x4plus.param";
    const fs::path photoBin = packDir / "realesrgan-x4plus.bin";

    auto validPair = [](const fs::path& p, const fs::path& b) -> bool {
        std::error_code e1, e2;
        if (!fs::is_regular_file(p, e1) || !fs::is_regular_file(b, e2)) return false;
        const uint64_t ps = fs::file_size(p, e1);
        const uint64_t bs = fs::file_size(b, e2);
        return !e1 && !e2 &&
               validateModelFileIntegrity(p, toLower(p.filename().string()), ps) &&
               validateModelFileIntegrity(b, toLower(b.filename().string()), bs);
    };

    if (preferAnime && validPair(animeParam, animeBin)) {
        out.paramPath = animeParam.string();
        out.binPath = animeBin.string();
        out.scale = 4;
        out.isAnime = true;
        return out;
    }
    if (validPair(photoParam, photoBin)) {
        out.paramPath = photoParam.string();
        out.binPath = photoBin.string();
        out.scale = 4;
        out.isAnime = false;
        return out;
    }
    if (validPair(animeParam, animeBin)) {
        out.paramPath = animeParam.string();
        out.binPath = animeBin.string();
        out.scale = 4;
        out.isAnime = true;
    }
    return out;
}

RifeModelPaths findRifeModelPaths(const std::string& modelsRootDir) {
    RifeModelPaths out;
    if (modelsRootDir.empty()) return out;
    std::error_code ec;
    const fs::path packDir = fs::path(modelsRootDir) / "video_rife";
    if (!fs::exists(packDir, ec) || !fs::is_directory(packDir, ec)) return out;

    std::string paramFile;
    std::string binFile;
    for (const auto& entry : fs::recursive_directory_iterator(packDir, ec)) {
        if (ec || !entry.is_regular_file(ec)) continue;
        const std::string lower = toLower(entry.path().filename().string());
        const uint64_t sz = entry.file_size(ec);
        if (ec || sz == 0u || !validateModelFileIntegrity(entry.path(), lower, sz)) continue;
        if (endsWith(lower, ".param")) {
            if (lower.find("flownet") != std::string::npos || paramFile.empty()) {
                paramFile = entry.path().string();
            }
        } else if (endsWith(lower, ".bin")) {
            if (lower.find("flownet") != std::string::npos || binFile.empty()) {
                binFile = entry.path().string();
            }
        }
    }
    if (!paramFile.empty() && !binFile.empty()) {
        out.paramPath = paramFile;
        out.binPath = binFile;
    }
    return out;
}

bool hasCodeFormerOnnxWeights(const std::string& modelsRootDir) {
    if (modelsRootDir.empty()) return false;
    std::error_code ec;
    const fs::path dir = fs::path(modelsRootDir) / "face_codeformer";
    if (!fs::exists(dir, ec) || !fs::is_directory(dir, ec)) return false;
    const fs::path cf = dir / "codeformer.onnx";
    const fs::path yn = dir / "face_detection_yunet_2023mar.onnx";
    return fs::is_regular_file(cf, ec) && fs::file_size(cf, ec) > 1024u * 1024u &&
           fs::is_regular_file(yn, ec) && fs::file_size(yn, ec) > 16u * 1024u;
}

bool prepareCachedModel(const std::string& modelsRootDir, const std::string& packId, bool useGpu) {
    const ModelDirStats current = inspectModelPack(modelsRootDir, packId);
    std::lock_guard<std::mutex> lock(gCacheMutex);
    if (!current.hasRequiredFiles) {
        if (gCachedModel.packId == packId) {
            gCachedModel = CachedModelEntry{};
        }
        return false;
    }

    const bool cacheHit =
        !gCachedModel.packId.empty() &&
        gCachedModel.modelsRootDir == modelsRootDir &&
        gCachedModel.packId == packId &&
        gCachedModel.useGpu == useGpu &&
        gCachedModel.stats.totalBytes == current.totalBytes &&
        gCachedModel.stats.fileCount == current.fileCount &&
        gCachedModel.stats.fingerprintInode == current.fingerprintInode &&
        gCachedModel.stats.fingerprintMtimeSec == current.fingerprintMtimeSec &&
        gCachedModel.stats.fingerprintMtimeNsec == current.fingerprintMtimeNsec;

    if (!cacheHit) {
        gCachedModel = CachedModelEntry{
            .modelsRootDir = modelsRootDir,
            .packId = packId,
            .useGpu = useGpu,
            .stats = current,
        };
    }
    return true;
}

bool isModelCached(const std::string& packId) {
    std::lock_guard<std::mutex> lock(gCacheMutex);
    return !gCachedModel.packId.empty() &&
           gCachedModel.packId == packId &&
           gCachedModel.stats.hasRequiredFiles;
}

void releaseModelCache() {
    std::lock_guard<std::mutex> lock(gCacheMutex);
    gCachedModel = CachedModelEntry{};
}

bool probeVulkanLoader() noexcept {
    void* handle = ::dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
    if (!handle) {
        return false;
    }
    const bool hasEntry = ::dlsym(handle, "vkGetInstanceProcAddr") != nullptr;
    ::dlclose(handle);
    return hasEntry;
}

}  // namespace nexo
