#pragma once

#include <cstdint>
#include <vector>

#include "photo_types.hpp"

namespace nexo {

/**
 * Dynamically loaded Vulkan 1.1+ compute shader dispatcher for `shaders/photo_post.comp.spv`.
 * Uses `dlopen("libvulkan.so")` + `VK_NO_PROTOTYPES` so APKs run safely on devices without Vulkan.
 */
void setPostShaderSpirvBytes(const uint8_t* data, size_t size);
bool hasPostShaderSpirv() noexcept;
bool isVulkanPostReady() noexcept;

/**
 * Dispatches `photo_post.comp.spv` on packed RGBA_8888 pixels.
 * Performs Clarity + Bloom + Deband (IGN) + AgX Filmic Tone Mapping + OkLab Vibrance + AMD CAS 5-tap on GPU.
 * Reuses cached Vulkan staging buffers/images across frames of identical dimensions.
 * Returns false on any driver/device/shader error so the caller cleanly falls back to CPU NEON.
 */
bool runVulkanPostProcessRgba(
    const uint8_t* srcRgba,
    uint8_t* dstRgba,
    int32_t width,
    int32_t height,
    float hdrStrength,
    float exposure,
    float vibrance,
    float deband,
    float sharpness,
    float clarity,
    float bloom);

void releaseVulkanPostCache() noexcept;

}  // namespace nexo
