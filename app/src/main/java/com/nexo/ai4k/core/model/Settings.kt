package com.nexo.ai4k.core.model

enum class ThemeMode {
    LIGHT,
    DARK,
    SYSTEM,
}

enum class LanguageMode(val tag: String?) {
    VIETNAMESE("vi"),
    ENGLISH("en"),
    SYSTEM(null),
}

enum class GpuBackend(val displayName: String) {
    MNN_OPENCL("MNN + OpenCL"),
    NCNN_VULKAN("NCNN + Vulkan"),
    CPU_FALLBACK("CPU (NEON)"),
}

data class AppSettings(
    val hasSeenWelcome: Boolean = false,
    val themeMode: ThemeMode = ThemeMode.DARK,
    val languageMode: LanguageMode = LanguageMode.VIETNAMESE,
    val gpuBackend: GpuBackend = GpuBackend.MNN_OPENCL,
    val tileSize: Int = 512,
    val showTelemetry: Boolean = true,
)

data class SocProfile(
    val chipLabel: String = "Unknown",
    val abiLabel: String = "arm64-v8a",
    val isSnapdragon778G: Boolean = false,
    val isQualcomm: Boolean = false,
    val hasNeon: Boolean = false,
    val totalRamGb: Float = 8f,
    val temperatureCelsius: Int = 35,
    val optimalWorkers: Int = 4,
    val thermalThrottled: Boolean = false,
    val recommendedTileSize: Int = 384,
    val recommendedBackend: GpuBackend = GpuBackend.NCNN_VULKAN,
    val preferredVideoEncoder: String = "H.264/AVC",
)

data class ModelFileSource(
    val fileName: String,
    val downloadUrl: String,
)

data class ModelPack(
    val id: String,
    val name: String,
    val sizeGb: Float,
    val backendTag: String,
    val isInstalled: Boolean,
    val installedBytes: Long = 0L,
    val fileCount: Int = 0,
    val hasRequiredFiles: Boolean = false,
    val isRecommendedForPhoto: Boolean = false,
    val requiredFilesHint: String = "",
    val sourceUrl: String = "",
    val directFiles: List<ModelFileSource> = emptyList(),
    val huggingFaceRepoId: String = "",
) {
    val canDownloadInApp: Boolean
        get() = directFiles.isNotEmpty() || huggingFaceRepoId.isNotBlank()
}
