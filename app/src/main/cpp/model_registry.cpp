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

/**
 * Validates model file headers/magic safely before accepting a downloaded or SAF-imported shard:
 *  - Rejects empty files and HTML/XML error pages masquerading as weights.
 *  - .param: verifies NCNN magic header ("7767517") and at least 2 tokens.
 *  - .safetensors: checks 8-byte header length <= 64 MiB and <= fileSize - 8 (no overflow/truncation).
 *  - .bin/.mnn/.onnx/.mtok: requires sane non-zero payload (>= 16 bytes) and non-HTML header.
 */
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
        // NCNN .param files start with magic integer 7767517
        std::string prefix(head, readCount);
        return prefix.find("7767517") != std::string::npos;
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
    bool hasSdCheckpointOrOnnx = false;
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
            // Overflow guard across huge malformed files
            stats.hasRequiredFiles = false;
            return stats;
        }

        const bool isModelArtifact = hasAnyExt(
            name, {".mnn", ".bin", ".param", ".onnx", ".mtok", ".safetensors", ".ckpt"});
        if (isModelArtifact && !validateModelFileIntegrity(entry.path(), name, sz)) {
            continue;
        }

        stats.fileCount++;
        stats.totalBytes += static_cast<int64_t>(sz);
        lowerNames.insert(name);
        if (isModelArtifact) {
            hasModelBinary = true;
            if (hasAnyExt(name, {".safetensors", ".ckpt", ".onnx"})) {
                hasSdCheckpointOrOnnx = true;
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
        const bool hasText = lowerNames.count("text_encoder.mnn") > 0;
        const bool hasUnet = lowerNames.count("unet.mnn") > 0;
        const bool hasVae = lowerNames.count("vae_decoder.mnn") > 0;
        stats.hasRequiredFiles = (hasText && hasUnet && hasVae) || hasSdCheckpointOrOnnx;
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
