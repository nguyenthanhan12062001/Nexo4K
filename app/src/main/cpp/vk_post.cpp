#include "vk_post.hpp"

#include <android/log.h>
#include <dlfcn.h>

#define VK_NO_PROTOTYPES
#include <vulkan/vulkan.h>

#include <algorithm>
#include <cstring>
#include <mutex>
#include <vector>

#define VK_TAG "Nexo4KVkPost"
#define VK_LOGI(...) __android_log_print(ANDROID_LOG_INFO, VK_TAG, __VA_ARGS__)
#define VK_LOGW(...) __android_log_print(ANDROID_LOG_WARN, VK_TAG, __VA_ARGS__)

namespace nexo {
namespace {

struct PushParams {
    int32_t width;
    int32_t height;
    float hdrStrength;
    float exposure;
    float vibrance;
    float deband;
    float sharpness;
    float clarity;
    float bloom;
    float pad;
};

struct VkPostState {
    std::mutex mutex;
    std::vector<uint8_t> spirvBytes;
    bool attemptedInit = false;
    bool ready = false;

    void* libHandle = nullptr;
    PFN_vkGetInstanceProcAddr vkGetInstanceProcAddr = nullptr;
    PFN_vkCreateInstance vkCreateInstance = nullptr;
    PFN_vkDestroyInstance vkDestroyInstance = nullptr;
    PFN_vkEnumeratePhysicalDevices vkEnumeratePhysicalDevices = nullptr;
    PFN_vkGetPhysicalDeviceProperties vkGetPhysicalDeviceProperties = nullptr;
    PFN_vkGetPhysicalDeviceQueueFamilyProperties vkGetPhysicalDeviceQueueFamilyProperties = nullptr;
    PFN_vkGetPhysicalDeviceMemoryProperties vkGetPhysicalDeviceMemoryProperties = nullptr;
    PFN_vkCreateDevice vkCreateDevice = nullptr;
    PFN_vkGetDeviceProcAddr vkGetDeviceProcAddr = nullptr;

    PFN_vkDestroyDevice vkDestroyDevice = nullptr;
    PFN_vkGetDeviceQueue vkGetDeviceQueue = nullptr;
    PFN_vkCreateCommandPool vkCreateCommandPool = nullptr;
    PFN_vkDestroyCommandPool vkDestroyCommandPool = nullptr;
    PFN_vkAllocateCommandBuffers vkAllocateCommandBuffers = nullptr;
    PFN_vkFreeCommandBuffers vkFreeCommandBuffers = nullptr;
    PFN_vkBeginCommandBuffer vkBeginCommandBuffer = nullptr;
    PFN_vkEndCommandBuffer vkEndCommandBuffer = nullptr;
    PFN_vkQueueSubmit vkQueueSubmit = nullptr;
    PFN_vkQueueWaitIdle vkQueueWaitIdle = nullptr;
    PFN_vkCreateBuffer vkCreateBuffer = nullptr;
    PFN_vkDestroyBuffer vkDestroyBuffer = nullptr;
    PFN_vkGetBufferMemoryRequirements vkGetBufferMemoryRequirements = nullptr;
    PFN_vkAllocateMemory vkAllocateMemory = nullptr;
    PFN_vkFreeMemory vkFreeMemory = nullptr;
    PFN_vkBindBufferMemory vkBindBufferMemory = nullptr;
    PFN_vkMapMemory vkMapMemory = nullptr;
    PFN_vkUnmapMemory vkUnmapMemory = nullptr;
    PFN_vkCreateImage vkCreateImage = nullptr;
    PFN_vkDestroyImage vkDestroyImage = nullptr;
    PFN_vkGetImageMemoryRequirements vkGetImageMemoryRequirements = nullptr;
    PFN_vkBindImageMemory vkBindImageMemory = nullptr;
    PFN_vkCreateImageView vkCreateImageView = nullptr;
    PFN_vkDestroyImageView vkDestroyImageView = nullptr;
    PFN_vkCreateShaderModule vkCreateShaderModule = nullptr;
    PFN_vkDestroyShaderModule vkDestroyShaderModule = nullptr;
    PFN_vkCreateDescriptorSetLayout vkCreateDescriptorSetLayout = nullptr;
    PFN_vkDestroyDescriptorSetLayout vkDestroyDescriptorSetLayout = nullptr;
    PFN_vkCreatePipelineLayout vkCreatePipelineLayout = nullptr;
    PFN_vkDestroyPipelineLayout vkDestroyPipelineLayout = nullptr;
    PFN_vkCreateComputePipelines vkCreateComputePipelines = nullptr;
    PFN_vkDestroyPipeline vkDestroyPipeline = nullptr;
    PFN_vkCreateDescriptorPool vkCreateDescriptorPool = nullptr;
    PFN_vkDestroyDescriptorPool vkDestroyDescriptorPool = nullptr;
    PFN_vkAllocateDescriptorSets vkAllocateDescriptorSets = nullptr;
    PFN_vkUpdateDescriptorSets vkUpdateDescriptorSets = nullptr;
    PFN_vkCmdPipelineBarrier vkCmdPipelineBarrier = nullptr;
    PFN_vkCmdCopyBufferToImage vkCmdCopyBufferToImage = nullptr;
    PFN_vkCmdCopyImageToBuffer vkCmdCopyImageToBuffer = nullptr;
    PFN_vkCmdBindPipeline vkCmdBindPipeline = nullptr;
    PFN_vkCmdBindDescriptorSets vkCmdBindDescriptorSets = nullptr;
    PFN_vkCmdPushConstants vkCmdPushConstants = nullptr;
    PFN_vkCmdDispatch vkCmdDispatch = nullptr;

    VkInstance instance = VK_NULL_HANDLE;
    VkPhysicalDevice physicalDevice = VK_NULL_HANDLE;
    VkPhysicalDeviceMemoryProperties memProps{};
    VkDevice device = VK_NULL_HANDLE;
    uint32_t queueFamilyIndex = 0;
    VkQueue computeQueue = VK_NULL_HANDLE;
    VkCommandPool commandPool = VK_NULL_HANDLE;
    VkDescriptorSetLayout descLayout = VK_NULL_HANDLE;
    VkPipelineLayout pipelineLayout = VK_NULL_HANDLE;
    VkShaderModule shaderModule = VK_NULL_HANDLE;
    VkPipeline pipeline = VK_NULL_HANDLE;

    // Persistent frame buffer/image cache for zero-allocation 60fps preview scrubbing
    int32_t cacheW = 0;
    int32_t cacheH = 0;
    VkDeviceSize cacheBytes = 0;
    VkBuffer srcBuf = VK_NULL_HANDLE;
    VkBuffer dstBuf = VK_NULL_HANDLE;
    VkDeviceMemory srcBufMem = VK_NULL_HANDLE;
    VkDeviceMemory dstBufMem = VK_NULL_HANDLE;
    VkImage srcImg = VK_NULL_HANDLE;
    VkImage dstImg = VK_NULL_HANDLE;
    VkDeviceMemory srcImgMem = VK_NULL_HANDLE;
    VkDeviceMemory dstImgMem = VK_NULL_HANDLE;
    VkImageView srcView = VK_NULL_HANDLE;
    VkImageView dstView = VK_NULL_HANDLE;
    VkDescriptorPool descPool = VK_NULL_HANDLE;
    VkDescriptorSet descSet = VK_NULL_HANDLE;
    VkCommandBuffer cmd = VK_NULL_HANDLE;
};

VkPostState gVk;

uint32_t findMemoryType(uint32_t typeFilter, VkMemoryPropertyFlags props) noexcept {
    for (uint32_t i = 0; i < gVk.memProps.memoryTypeCount; ++i) {
        if ((typeFilter & (1u << i)) &&
            (gVk.memProps.memoryTypes[i].propertyFlags & props) == props) {
            return i;
        }
    }
    return UINT32_MAX;
}

template <typename Fn>
bool loadInstanceFn(Fn& out, const char* name) {
    out = reinterpret_cast<Fn>(gVk.vkGetInstanceProcAddr(gVk.instance, name));
    return out != nullptr;
}

template <typename Fn>
bool loadDeviceFn(Fn& out, const char* name) {
    out = reinterpret_cast<Fn>(gVk.vkGetDeviceProcAddr(gVk.device, name));
    return out != nullptr;
}

bool ensureInitLocked() {
    if (gVk.ready) return true;
    if (gVk.spirvBytes.size() < 20 || (gVk.spirvBytes.size() % 4u) != 0u) return false;
    if (gVk.attemptedInit) return false;
    gVk.attemptedInit = true;

    gVk.libHandle = ::dlopen("libvulkan.so", RTLD_NOW | RTLD_LOCAL);
    if (!gVk.libHandle) return false;
    gVk.vkGetInstanceProcAddr = reinterpret_cast<PFN_vkGetInstanceProcAddr>(
        ::dlsym(gVk.libHandle, "vkGetInstanceProcAddr"));
    if (!gVk.vkGetInstanceProcAddr) return false;

    gVk.vkCreateInstance = reinterpret_cast<PFN_vkCreateInstance>(
        gVk.vkGetInstanceProcAddr(VK_NULL_HANDLE, "vkCreateInstance"));
    if (!gVk.vkCreateInstance) return false;

    VkApplicationInfo appInfo{};
    appInfo.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO;
    appInfo.pApplicationName = "Nexo4K";
    appInfo.apiVersion = VK_API_VERSION_1_1;

    VkInstanceCreateInfo instCi{};
    instCi.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
    instCi.pApplicationInfo = &appInfo;
    if (gVk.vkCreateInstance(&instCi, nullptr, &gVk.instance) != VK_SUCCESS) {
        return false;
    }

    if (!loadInstanceFn(gVk.vkDestroyInstance, "vkDestroyInstance") ||
        !loadInstanceFn(gVk.vkEnumeratePhysicalDevices, "vkEnumeratePhysicalDevices") ||
        !loadInstanceFn(gVk.vkGetPhysicalDeviceProperties, "vkGetPhysicalDeviceProperties") ||
        !loadInstanceFn(gVk.vkGetPhysicalDeviceQueueFamilyProperties, "vkGetPhysicalDeviceQueueFamilyProperties") ||
        !loadInstanceFn(gVk.vkGetPhysicalDeviceMemoryProperties, "vkGetPhysicalDeviceMemoryProperties") ||
        !loadInstanceFn(gVk.vkCreateDevice, "vkCreateDevice") ||
        !loadInstanceFn(gVk.vkGetDeviceProcAddr, "vkGetDeviceProcAddr")) {
        return false;
    }

    uint32_t devCount = 0;
    if (gVk.vkEnumeratePhysicalDevices(gVk.instance, &devCount, nullptr) != VK_SUCCESS || devCount == 0) {
        return false;
    }
    std::vector<VkPhysicalDevice> devices(devCount);
    gVk.vkEnumeratePhysicalDevices(gVk.instance, &devCount, devices.data());

    bool found = false;
    for (VkPhysicalDevice pd : devices) {
        VkPhysicalDeviceProperties props{};
        gVk.vkGetPhysicalDeviceProperties(pd, &props);
        uint32_t qCount = 0;
        gVk.vkGetPhysicalDeviceQueueFamilyProperties(pd, &qCount, nullptr);
        std::vector<VkQueueFamilyProperties> qProps(qCount);
        gVk.vkGetPhysicalDeviceQueueFamilyProperties(pd, &qCount, qProps.data());
        for (uint32_t qi = 0; qi < qCount; ++qi) {
            if (qProps[qi].queueFlags & VK_QUEUE_COMPUTE_BIT) {
                gVk.physicalDevice = pd;
                gVk.queueFamilyIndex = qi;
                gVk.vkGetPhysicalDeviceMemoryProperties(pd, &gVk.memProps);
                found = true;
                VK_LOGI("Selected Vulkan compute device: %s (queue=%u)", props.deviceName, qi);
                break;
            }
        }
        if (found) break;
    }
    if (!found) return false;

    const float queuePrio = 1.0f;
    VkDeviceQueueCreateInfo qCi{};
    qCi.sType = VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO;
    qCi.queueFamilyIndex = gVk.queueFamilyIndex;
    qCi.queueCount = 1;
    qCi.pQueuePriorities = &queuePrio;

    VkDeviceCreateInfo devCi{};
    devCi.sType = VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO;
    devCi.queueCreateInfoCount = 1;
    devCi.pQueueCreateInfos = &qCi;
    if (gVk.vkCreateDevice(gVk.physicalDevice, &devCi, nullptr, &gVk.device) != VK_SUCCESS) {
        return false;
    }

    if (!loadDeviceFn(gVk.vkDestroyDevice, "vkDestroyDevice") ||
        !loadDeviceFn(gVk.vkGetDeviceQueue, "vkGetDeviceQueue") ||
        !loadDeviceFn(gVk.vkCreateCommandPool, "vkCreateCommandPool") ||
        !loadDeviceFn(gVk.vkDestroyCommandPool, "vkDestroyCommandPool") ||
        !loadDeviceFn(gVk.vkAllocateCommandBuffers, "vkAllocateCommandBuffers") ||
        !loadDeviceFn(gVk.vkFreeCommandBuffers, "vkFreeCommandBuffers") ||
        !loadDeviceFn(gVk.vkBeginCommandBuffer, "vkBeginCommandBuffer") ||
        !loadDeviceFn(gVk.vkEndCommandBuffer, "vkEndCommandBuffer") ||
        !loadDeviceFn(gVk.vkQueueSubmit, "vkQueueSubmit") ||
        !loadDeviceFn(gVk.vkQueueWaitIdle, "vkQueueWaitIdle") ||
        !loadDeviceFn(gVk.vkCreateBuffer, "vkCreateBuffer") ||
        !loadDeviceFn(gVk.vkDestroyBuffer, "vkDestroyBuffer") ||
        !loadDeviceFn(gVk.vkGetBufferMemoryRequirements, "vkGetBufferMemoryRequirements") ||
        !loadDeviceFn(gVk.vkAllocateMemory, "vkAllocateMemory") ||
        !loadDeviceFn(gVk.vkFreeMemory, "vkFreeMemory") ||
        !loadDeviceFn(gVk.vkBindBufferMemory, "vkBindBufferMemory") ||
        !loadDeviceFn(gVk.vkMapMemory, "vkMapMemory") ||
        !loadDeviceFn(gVk.vkUnmapMemory, "vkUnmapMemory") ||
        !loadDeviceFn(gVk.vkCreateImage, "vkCreateImage") ||
        !loadDeviceFn(gVk.vkDestroyImage, "vkDestroyImage") ||
        !loadDeviceFn(gVk.vkGetImageMemoryRequirements, "vkGetImageMemoryRequirements") ||
        !loadDeviceFn(gVk.vkBindImageMemory, "vkBindImageMemory") ||
        !loadDeviceFn(gVk.vkCreateImageView, "vkCreateImageView") ||
        !loadDeviceFn(gVk.vkDestroyImageView, "vkDestroyImageView") ||
        !loadDeviceFn(gVk.vkCreateShaderModule, "vkCreateShaderModule") ||
        !loadDeviceFn(gVk.vkDestroyShaderModule, "vkDestroyShaderModule") ||
        !loadDeviceFn(gVk.vkCreateDescriptorSetLayout, "vkCreateDescriptorSetLayout") ||
        !loadDeviceFn(gVk.vkDestroyDescriptorSetLayout, "vkDestroyDescriptorSetLayout") ||
        !loadDeviceFn(gVk.vkCreatePipelineLayout, "vkCreatePipelineLayout") ||
        !loadDeviceFn(gVk.vkDestroyPipelineLayout, "vkDestroyPipelineLayout") ||
        !loadDeviceFn(gVk.vkCreateComputePipelines, "vkCreateComputePipelines") ||
        !loadDeviceFn(gVk.vkDestroyPipeline, "vkDestroyPipeline") ||
        !loadDeviceFn(gVk.vkCreateDescriptorPool, "vkCreateDescriptorPool") ||
        !loadDeviceFn(gVk.vkDestroyDescriptorPool, "vkDestroyDescriptorPool") ||
        !loadDeviceFn(gVk.vkAllocateDescriptorSets, "vkAllocateDescriptorSets") ||
        !loadDeviceFn(gVk.vkUpdateDescriptorSets, "vkUpdateDescriptorSets") ||
        !loadDeviceFn(gVk.vkCmdPipelineBarrier, "vkCmdPipelineBarrier") ||
        !loadDeviceFn(gVk.vkCmdCopyBufferToImage, "vkCmdCopyBufferToImage") ||
        !loadDeviceFn(gVk.vkCmdCopyImageToBuffer, "vkCmdCopyImageToBuffer") ||
        !loadDeviceFn(gVk.vkCmdBindPipeline, "vkCmdBindPipeline") ||
        !loadDeviceFn(gVk.vkCmdBindDescriptorSets, "vkCmdBindDescriptorSets") ||
        !loadDeviceFn(gVk.vkCmdPushConstants, "vkCmdPushConstants") ||
        !loadDeviceFn(gVk.vkCmdDispatch, "vkCmdDispatch")) {
        VK_LOGW("Missing Vulkan device compute entry points");
        return false;
    }

    gVk.vkGetDeviceQueue(gVk.device, gVk.queueFamilyIndex, 0, &gVk.computeQueue);

    VkCommandPoolCreateInfo poolCi{};
    poolCi.sType = VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO;
    poolCi.queueFamilyIndex = gVk.queueFamilyIndex;
    poolCi.flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;
    if (gVk.vkCreateCommandPool(gVk.device, &poolCi, nullptr, &gVk.commandPool) != VK_SUCCESS) {
        return false;
    }

    VkDescriptorSetLayoutBinding bindings[2]{};
    bindings[0].binding = 0;
    bindings[0].descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
    bindings[0].descriptorCount = 1;
    bindings[0].stageFlags = VK_SHADER_STAGE_COMPUTE_BIT;
    bindings[1].binding = 1;
    bindings[1].descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
    bindings[1].descriptorCount = 1;
    bindings[1].stageFlags = VK_SHADER_STAGE_COMPUTE_BIT;

    VkDescriptorSetLayoutCreateInfo dslCi{};
    dslCi.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO;
    dslCi.bindingCount = 2;
    dslCi.pBindings = bindings;
    if (gVk.vkCreateDescriptorSetLayout(gVk.device, &dslCi, nullptr, &gVk.descLayout) != VK_SUCCESS) {
        return false;
    }

    VkPushConstantRange pcRange{};
    pcRange.stageFlags = VK_SHADER_STAGE_COMPUTE_BIT;
    pcRange.offset = 0;
    pcRange.size = sizeof(PushParams);

    VkPipelineLayoutCreateInfo plCi{};
    plCi.sType = VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO;
    plCi.setLayoutCount = 1;
    plCi.pSetLayouts = &gVk.descLayout;
    plCi.pushConstantRangeCount = 1;
    plCi.pPushConstantRanges = &pcRange;
    if (gVk.vkCreatePipelineLayout(gVk.device, &plCi, nullptr, &gVk.pipelineLayout) != VK_SUCCESS) {
        return false;
    }

    VkShaderModuleCreateInfo smCi{};
    smCi.sType = VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO;
    smCi.codeSize = gVk.spirvBytes.size();
    smCi.pCode = reinterpret_cast<const uint32_t*>(gVk.spirvBytes.data());
    if (gVk.vkCreateShaderModule(gVk.device, &smCi, nullptr, &gVk.shaderModule) != VK_SUCCESS) {
        VK_LOGW("Failed to create SPIR-V shader module");
        return false;
    }

    VkPipelineShaderStageCreateInfo stageCi{};
    stageCi.sType = VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO;
    stageCi.stage = VK_SHADER_STAGE_COMPUTE_BIT;
    stageCi.module = gVk.shaderModule;
    stageCi.pName = "main";

    VkComputePipelineCreateInfo cpCi{};
    cpCi.sType = VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO;
    cpCi.stage = stageCi;
    cpCi.layout = gVk.pipelineLayout;
    if (gVk.vkCreateComputePipelines(gVk.device, VK_NULL_HANDLE, 1, &cpCi, nullptr, &gVk.pipeline) != VK_SUCCESS) {
        VK_LOGW("Failed to create compute pipeline");
        return false;
    }

    gVk.ready = true;
    VK_LOGI("Vulkan photo_post.comp pipeline ready (%zu bytes SPIR-V)", gVk.spirvBytes.size());
    return true;
}

bool createStagingBuffer(VkDeviceSize size, VkBufferUsageFlags usage, VkBuffer& buf, VkDeviceMemory& mem) {
    VkBufferCreateInfo ci{};
    ci.sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO;
    ci.size = size;
    ci.usage = usage;
    ci.sharingMode = VK_SHARING_MODE_EXCLUSIVE;
    if (gVk.vkCreateBuffer(gVk.device, &ci, nullptr, &buf) != VK_SUCCESS) return false;

    VkMemoryRequirements req{};
    gVk.vkGetBufferMemoryRequirements(gVk.device, buf, &req);
    const uint32_t typeIdx = findMemoryType(
        req.memoryTypeBits,
        VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
    if (typeIdx == UINT32_MAX) return false;

    VkMemoryAllocateInfo ai{};
    ai.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO;
    ai.allocationSize = req.size;
    ai.memoryTypeIndex = typeIdx;
    if (gVk.vkAllocateMemory(gVk.device, &ai, nullptr, &mem) != VK_SUCCESS) return false;
    return gVk.vkBindBufferMemory(gVk.device, buf, mem, 0) == VK_SUCCESS;
}

bool createStorageImage(
    int32_t w,
    int32_t h,
    VkImageUsageFlags usage,
    VkImage& img,
    VkDeviceMemory& mem,
    VkImageView& view) {
    VkImageCreateInfo ci{};
    ci.sType = VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO;
    ci.imageType = VK_IMAGE_TYPE_2D;
    ci.format = VK_FORMAT_R8G8B8A8_UNORM;
    ci.extent = {static_cast<uint32_t>(w), static_cast<uint32_t>(h), 1u};
    ci.mipLevels = 1;
    ci.arrayLayers = 1;
    ci.samples = VK_SAMPLE_COUNT_1_BIT;
    ci.tiling = VK_IMAGE_TILING_OPTIMAL;
    ci.usage = usage;
    ci.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;
    if (gVk.vkCreateImage(gVk.device, &ci, nullptr, &img) != VK_SUCCESS) return false;

    VkMemoryRequirements req{};
    gVk.vkGetImageMemoryRequirements(gVk.device, img, &req);
    const uint32_t typeIdx = findMemoryType(req.memoryTypeBits, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
    if (typeIdx == UINT32_MAX) return false;

    VkMemoryAllocateInfo ai{};
    ai.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO;
    ai.allocationSize = req.size;
    ai.memoryTypeIndex = typeIdx;
    if (gVk.vkAllocateMemory(gVk.device, &ai, nullptr, &mem) != VK_SUCCESS) return false;
    if (gVk.vkBindImageMemory(gVk.device, img, mem, 0) != VK_SUCCESS) return false;

    VkImageViewCreateInfo vi{};
    vi.sType = VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO;
    vi.image = img;
    vi.viewType = VK_IMAGE_VIEW_TYPE_2D;
    vi.format = VK_FORMAT_R8G8B8A8_UNORM;
    vi.subresourceRange.aspectMask = VK_IMAGE_ASPECT_COLOR_BIT;
    vi.subresourceRange.levelCount = 1;
    vi.subresourceRange.layerCount = 1;
    return gVk.vkCreateImageView(gVk.device, &vi, nullptr, &view) == VK_SUCCESS;
}

void transitionImage(
    VkCommandBuffer cmd,
    VkImage img,
    VkImageLayout oldLayout,
    VkImageLayout newLayout,
    VkAccessFlags srcAccess,
    VkAccessFlags dstAccess,
    VkPipelineStageFlags srcStage,
    VkPipelineStageFlags dstStage) {
    VkImageMemoryBarrier barrier{};
    barrier.sType = VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER;
    barrier.oldLayout = oldLayout;
    barrier.newLayout = newLayout;
    barrier.srcQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    barrier.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
    barrier.image = img;
    barrier.subresourceRange.aspectMask = VK_IMAGE_ASPECT_COLOR_BIT;
    barrier.subresourceRange.levelCount = 1;
    barrier.subresourceRange.layerCount = 1;
    barrier.srcAccessMask = srcAccess;
    barrier.dstAccessMask = dstAccess;
    gVk.vkCmdPipelineBarrier(cmd, srcStage, dstStage, 0, 0, nullptr, 0, nullptr, 1, &barrier);
}

}  // namespace

void setPostShaderSpirvBytes(const uint8_t* data, size_t size) {
    std::lock_guard<std::mutex> lock(gVk.mutex);
    if (!data || size < 20 || (size % 4u) != 0u) return;
    gVk.spirvBytes.assign(data, data + size);
    if (!gVk.ready) {
        gVk.attemptedInit = false;
    }
}

bool hasPostShaderSpirv() noexcept {
    std::lock_guard<std::mutex> lock(gVk.mutex);
    return !gVk.spirvBytes.empty();
}

bool isVulkanPostReady() noexcept {
    std::lock_guard<std::mutex> lock(gVk.mutex);
    return gVk.ready || ensureInitLocked();
}

void releaseFrameCacheLocked() noexcept {
    if (!gVk.device) return;
    if (gVk.cmd) { gVk.vkFreeCommandBuffers(gVk.device, gVk.commandPool, 1, &gVk.cmd); gVk.cmd = VK_NULL_HANDLE; }
    if (gVk.descPool) { gVk.vkDestroyDescriptorPool(gVk.device, gVk.descPool, nullptr); gVk.descPool = VK_NULL_HANDLE; }
    gVk.descSet = VK_NULL_HANDLE;
    if (gVk.srcView) { gVk.vkDestroyImageView(gVk.device, gVk.srcView, nullptr); gVk.srcView = VK_NULL_HANDLE; }
    if (gVk.dstView) { gVk.vkDestroyImageView(gVk.device, gVk.dstView, nullptr); gVk.dstView = VK_NULL_HANDLE; }
    if (gVk.srcImg) { gVk.vkDestroyImage(gVk.device, gVk.srcImg, nullptr); gVk.srcImg = VK_NULL_HANDLE; }
    if (gVk.dstImg) { gVk.vkDestroyImage(gVk.device, gVk.dstImg, nullptr); gVk.dstImg = VK_NULL_HANDLE; }
    if (gVk.srcImgMem) { gVk.vkFreeMemory(gVk.device, gVk.srcImgMem, nullptr); gVk.srcImgMem = VK_NULL_HANDLE; }
    if (gVk.dstImgMem) { gVk.vkFreeMemory(gVk.device, gVk.dstImgMem, nullptr); gVk.dstImgMem = VK_NULL_HANDLE; }
    if (gVk.srcBuf) { gVk.vkDestroyBuffer(gVk.device, gVk.srcBuf, nullptr); gVk.srcBuf = VK_NULL_HANDLE; }
    if (gVk.dstBuf) { gVk.vkDestroyBuffer(gVk.device, gVk.dstBuf, nullptr); gVk.dstBuf = VK_NULL_HANDLE; }
    if (gVk.srcBufMem) { gVk.vkFreeMemory(gVk.device, gVk.srcBufMem, nullptr); gVk.srcBufMem = VK_NULL_HANDLE; }
    if (gVk.dstBufMem) { gVk.vkFreeMemory(gVk.device, gVk.dstBufMem, nullptr); gVk.dstBufMem = VK_NULL_HANDLE; }
    gVk.cacheW = 0;
    gVk.cacheH = 0;
    gVk.cacheBytes = 0;
}

bool ensureFrameCacheLocked(int32_t width, int32_t height, VkDeviceSize byteSize) {
    if (gVk.cacheW == width && gVk.cacheH == height && gVk.cacheBytes == byteSize && gVk.cmd != VK_NULL_HANDLE) {
        return true;
    }
    releaseFrameCacheLocked();

    if (!createStagingBuffer(byteSize, VK_BUFFER_USAGE_TRANSFER_SRC_BIT, gVk.srcBuf, gVk.srcBufMem) ||
        !createStagingBuffer(byteSize, VK_BUFFER_USAGE_TRANSFER_DST_BIT, gVk.dstBuf, gVk.dstBufMem) ||
        !createStorageImage(width, height, VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT, gVk.srcImg, gVk.srcImgMem, gVk.srcView) ||
        !createStorageImage(width, height, VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT, gVk.dstImg, gVk.dstImgMem, gVk.dstView)) {
        releaseFrameCacheLocked();
        return false;
    }

    VkDescriptorPoolSize poolSize{VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, 2};
    VkDescriptorPoolCreateInfo dpCi{};
    dpCi.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO;
    dpCi.maxSets = 1;
    dpCi.poolSizeCount = 1;
    dpCi.pPoolSizes = &poolSize;
    if (gVk.vkCreateDescriptorPool(gVk.device, &dpCi, nullptr, &gVk.descPool) != VK_SUCCESS) {
        releaseFrameCacheLocked();
        return false;
    }

    VkDescriptorSetAllocateInfo dsAi{};
    dsAi.sType = VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO;
    dsAi.descriptorPool = gVk.descPool;
    dsAi.descriptorSetCount = 1;
    dsAi.pSetLayouts = &gVk.descLayout;
    if (gVk.vkAllocateDescriptorSets(gVk.device, &dsAi, &gVk.descSet) != VK_SUCCESS) {
        releaseFrameCacheLocked();
        return false;
    }

    VkDescriptorImageInfo inInfo{VK_NULL_HANDLE, gVk.srcView, VK_IMAGE_LAYOUT_GENERAL};
    VkDescriptorImageInfo outInfo{VK_NULL_HANDLE, gVk.dstView, VK_IMAGE_LAYOUT_GENERAL};
    VkWriteDescriptorSet writes[2]{};
    writes[0].sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;
    writes[0].dstSet = gVk.descSet;
    writes[0].dstBinding = 0;
    writes[0].descriptorCount = 1;
    writes[0].descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
    writes[0].pImageInfo = &inInfo;
    writes[1].sType = VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;
    writes[1].dstSet = gVk.descSet;
    writes[1].dstBinding = 1;
    writes[1].descriptorCount = 1;
    writes[1].descriptorType = VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
    writes[1].pImageInfo = &outInfo;
    gVk.vkUpdateDescriptorSets(gVk.device, 2, writes, 0, nullptr);

    VkCommandBufferAllocateInfo cbAi{};
    cbAi.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO;
    cbAi.commandPool = gVk.commandPool;
    cbAi.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
    cbAi.commandBufferCount = 1;
    if (gVk.vkAllocateCommandBuffers(gVk.device, &cbAi, &gVk.cmd) != VK_SUCCESS) {
        releaseFrameCacheLocked();
        return false;
    }

    gVk.cacheW = width;
    gVk.cacheH = height;
    gVk.cacheBytes = byteSize;
    return true;
}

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
    float bloom) {
    if (!srcRgba || !dstRgba || width <= 0 || height <= 0) return false;
    const VkDeviceSize byteSize = static_cast<VkDeviceSize>(width) * static_cast<VkDeviceSize>(height) * 4u;

    std::lock_guard<std::mutex> lock(gVk.mutex);
    if (!ensureInitLocked()) return false;
    if (!ensureFrameCacheLocked(width, height, byteSize)) return false;

    void* mapped = nullptr;
    if (gVk.vkMapMemory(gVk.device, gVk.srcBufMem, 0, byteSize, 0, &mapped) != VK_SUCCESS || !mapped) {
        return false;
    }
    std::memcpy(mapped, srcRgba, static_cast<size_t>(byteSize));
    gVk.vkUnmapMemory(gVk.device, gVk.srcBufMem);

    VkCommandBufferBeginInfo bi{};
    bi.sType = VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO;
    bi.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
    gVk.vkBeginCommandBuffer(gVk.cmd, &bi);

    transitionImage(gVk.cmd, gVk.srcImg, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 0, VK_ACCESS_TRANSFER_WRITE_BIT, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT);
    transitionImage(gVk.cmd, gVk.dstImg, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL, 0, VK_ACCESS_SHADER_WRITE_BIT, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);

    VkBufferImageCopy region{};
    region.imageSubresource.aspectMask = VK_IMAGE_ASPECT_COLOR_BIT;
    region.imageSubresource.layerCount = 1;
    region.imageExtent = {static_cast<uint32_t>(width), static_cast<uint32_t>(height), 1u};
    gVk.vkCmdCopyBufferToImage(gVk.cmd, gVk.srcBuf, gVk.srcImg, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1, &region);

    transitionImage(gVk.cmd, gVk.srcImg, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_GENERAL, VK_ACCESS_TRANSFER_WRITE_BIT, VK_ACCESS_SHADER_READ_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);

    PushParams pc{width, height, hdrStrength, exposure, vibrance, deband, sharpness, clarity, bloom, 0.0f};
    gVk.vkCmdBindPipeline(gVk.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, gVk.pipeline);
    gVk.vkCmdBindDescriptorSets(gVk.cmd, VK_PIPELINE_BIND_POINT_COMPUTE, gVk.pipelineLayout, 0, 1, &gVk.descSet, 0, nullptr);
    gVk.vkCmdPushConstants(gVk.cmd, gVk.pipelineLayout, VK_SHADER_STAGE_COMPUTE_BIT, 0, sizeof(pc), &pc);
    gVk.vkCmdDispatch(gVk.cmd, (static_cast<uint32_t>(width) + 15u) / 16u, (static_cast<uint32_t>(height) + 15u) / 16u, 1u);

    transitionImage(gVk.cmd, gVk.dstImg, VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, VK_ACCESS_SHADER_WRITE_BIT, VK_ACCESS_TRANSFER_READ_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT);
    gVk.vkCmdCopyImageToBuffer(gVk.cmd, gVk.dstImg, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, gVk.dstBuf, 1, &region);
    gVk.vkEndCommandBuffer(gVk.cmd);

    VkSubmitInfo si{};
    si.sType = VK_STRUCTURE_TYPE_SUBMIT_INFO;
    si.commandBufferCount = 1;
    si.pCommandBuffers = &gVk.cmd;
    bool ok = false;
    if (gVk.vkQueueSubmit(gVk.computeQueue, 1, &si, VK_NULL_HANDLE) == VK_SUCCESS &&
        gVk.vkQueueWaitIdle(gVk.computeQueue) == VK_SUCCESS) {
        void* outMapped = nullptr;
        if (gVk.vkMapMemory(gVk.device, gVk.dstBufMem, 0, byteSize, 0, &outMapped) == VK_SUCCESS && outMapped) {
            std::memcpy(dstRgba, outMapped, static_cast<size_t>(byteSize));
            gVk.vkUnmapMemory(gVk.device, gVk.dstBufMem);
            ok = true;
        }
    }
    return ok;
}

void releaseVulkanPostCache() noexcept {
    std::lock_guard<std::mutex> lock(gVk.mutex);
    releaseFrameCacheLocked();
}

}  // namespace nexo
