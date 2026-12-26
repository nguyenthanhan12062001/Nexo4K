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

/**
 * Inspects a model pack directory on disk using C++20 std::filesystem + POSIX stat().
 * Hardens binary inspection against 0-byte files, HTML 404 payloads, safetensors
 * header overflow/truncation, and int64 size overflow.
 */
ModelDirStats inspectModelPack(const std::string& modelsRootDir, const std::string& packId);

/**
 * Updates or hits the thread-safe stat()-keyed native model descriptor cache.
 * Automatically invalidates and re-inspects if inode, totalBytes, mtime, or useGpu changed.
 */
bool prepareCachedModel(const std::string& modelsRootDir, const std::string& packId, bool useGpu);

/**
 * Returns true if the given packId currently has a warm validated cache entry.
 */
bool isModelCached(const std::string& packId);

/**
 * Clears the native model cache (e.g. when freeing RAM before 4K video export or clearing GPU cache).
 */
void releaseModelCache();

/**
 * Probes at runtime whether Android's system Vulkan driver (libvulkan.so) loads cleanly.
 */
bool probeVulkanLoader() noexcept;

}  // namespace nexo
