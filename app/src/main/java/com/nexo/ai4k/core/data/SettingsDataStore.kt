package com.nexo.ai4k.core.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.nexo.ai4k.core.model.AppSettings
import com.nexo.ai4k.core.model.GpuBackend
import com.nexo.ai4k.core.model.LanguageMode
import com.nexo.ai4k.core.model.ModelPack
import com.nexo.ai4k.core.model.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.nexoDataStore by preferencesDataStore(name = "nexo4k_prefs")

class SettingsDataStore(
    private val context: Context,
) {
    private object Keys {
        val HAS_SEEN_WELCOME = booleanPreferencesKey("has_seen_welcome")
        val PROJECTS_SEEDED = booleanPreferencesKey("projects_seeded")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val LANGUAGE_MODE = stringPreferencesKey("language_mode")
        val GPU_BACKEND = stringPreferencesKey("gpu_backend")
        val TILE_SIZE = intPreferencesKey("tile_size")
        val SHOW_TELEMETRY = booleanPreferencesKey("show_telemetry")
        val BENCHMARK_MP_PER_SEC = floatPreferencesKey("benchmark_mp_per_sec")
    }

    val settingsFlow: Flow<AppSettings> = context.nexoDataStore.data.map { prefs ->
        AppSettings(
            hasSeenWelcome = prefs[Keys.HAS_SEEN_WELCOME] ?: false,
            themeMode = prefs[Keys.THEME_MODE]?.let {
                runCatching { ThemeMode.valueOf(it) }.getOrNull()
            } ?: ThemeMode.DARK,
            languageMode = prefs[Keys.LANGUAGE_MODE]?.let {
                runCatching { LanguageMode.valueOf(it) }.getOrNull()
            } ?: LanguageMode.VIETNAMESE,
            gpuBackend = prefs[Keys.GPU_BACKEND]?.let {
                runCatching { GpuBackend.valueOf(it) }.getOrNull()
            } ?: GpuBackend.MNN_OPENCL,
            tileSize = prefs[Keys.TILE_SIZE] ?: 512,
            showTelemetry = prefs[Keys.SHOW_TELEMETRY] ?: true,
        )
    }

    suspend fun isProjectsSeeded(): Boolean =
        context.nexoDataStore.data.first()[Keys.PROJECTS_SEEDED] ?: false

    suspend fun markProjectsSeeded() {
        context.nexoDataStore.edit { it[Keys.PROJECTS_SEEDED] = true }
    }

    suspend fun setWelcomeSeen() {
        context.nexoDataStore.edit { it[Keys.HAS_SEEN_WELCOME] = true }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.nexoDataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setLanguageMode(mode: LanguageMode) {
        LocaleHelper.saveLanguageTag(context, mode.tag)
        context.nexoDataStore.edit { it[Keys.LANGUAGE_MODE] = mode.name }
    }

    suspend fun setGpuBackend(backend: GpuBackend) {
        context.nexoDataStore.edit { it[Keys.GPU_BACKEND] = backend.name }
    }

    suspend fun setTileSize(size: Int) {
        context.nexoDataStore.edit { it[Keys.TILE_SIZE] = size }
    }

    suspend fun setShowTelemetry(show: Boolean) {
        context.nexoDataStore.edit { it[Keys.SHOW_TELEMETRY] = show }
    }

    suspend fun getBenchmarkMpPerSec(): Float =
        context.nexoDataStore.data.first()[Keys.BENCHMARK_MP_PER_SEC] ?: 0f

    suspend fun setBenchmarkMpPerSec(mpPerSec: Float) {
        context.nexoDataStore.edit { it[Keys.BENCHMARK_MP_PER_SEC] = mpPerSec.coerceAtLeast(0f) }
    }

    suspend fun restoreDefaults() {
        LocaleHelper.saveLanguageTag(context, LanguageMode.VIETNAMESE.tag)
        context.nexoDataStore.edit { prefs ->
            prefs[Keys.THEME_MODE] = ThemeMode.DARK.name
            prefs[Keys.LANGUAGE_MODE] = LanguageMode.VIETNAMESE.name
            prefs[Keys.GPU_BACKEND] = GpuBackend.MNN_OPENCL.name
            prefs[Keys.TILE_SIZE] = 512
            prefs[Keys.SHOW_TELEMETRY] = true
        }
    }

    companion object {
        const val TOTAL_MODEL_QUOTA_GB = 6.0f

        fun defaultCatalog(): List<ModelPack> = listOf(
            ModelPack(
                id = "core_sr",
                name = "Real-ESRGAN & Real-CUGAN",
                sizeGb = 0.04f,
                backendTag = "MNN / NCNN",
                isInstalled = false,
                isRecommendedForPhoto = true,
                requiredFilesHint = "realesrgan-x4plus.{param,bin}",
                sourceUrl = "https://huggingface.co/edgetools/realesrgan",
                directFiles = listOf(
                    com.nexo.ai4k.core.model.ModelFileSource(
                        fileName = "realesrgan-x4plus.param",
                        downloadUrl = "https://huggingface.co/edgetools/realesrgan/resolve/main/realesrgan-x4plus.param",
                    ),
                    com.nexo.ai4k.core.model.ModelFileSource(
                        fileName = "realesrgan-x4plus.bin",
                        downloadUrl = "https://huggingface.co/edgetools/realesrgan/resolve/main/realesrgan-x4plus.bin",
                    ),
                ),
            ),
            ModelPack(
                id = "face_codeformer",
                name = "CodeFormer + YuNet",
                sizeGb = 0.36f,
                backendTag = "ONNX / FP16",
                isInstalled = false,
                isRecommendedForPhoto = true,
                requiredFilesHint = "codeformer.onnx + face_detection_yunet_2023mar.onnx",
                sourceUrl = "https://github.com/sczhou/CodeFormer",
                directFiles = listOf(
                    com.nexo.ai4k.core.model.ModelFileSource(
                        fileName = "codeformer.onnx",
                        downloadUrl = "https://huggingface.co/facefusion/models-3.0.0/resolve/main/codeformer.onnx",
                    ),
                    com.nexo.ai4k.core.model.ModelFileSource(
                        fileName = "face_detection_yunet_2023mar.onnx",
                        downloadUrl = "https://huggingface.co/opencv/face_detection_yunet/resolve/main/face_detection_yunet_2023mar.onnx",
                    ),
                ),
            ),
            ModelPack(
                id = "pro_upscale",
                name = "4x-UltraSharp (FP16)",
                sizeGb = 0.04f,
                backendTag = "ONNX / MNN",
                isInstalled = false,
                isRecommendedForPhoto = false,
                requiredFilesHint = "4x-UltraSharp-fp16-opset17.onnx",
                sourceUrl = "https://huggingface.co/Kim2091/UltraSharp",
                directFiles = listOf(
                    com.nexo.ai4k.core.model.ModelFileSource(
                        fileName = "4x-UltraSharp-fp16-opset17.onnx",
                        downloadUrl = "https://huggingface.co/Kim2091/UltraSharp/resolve/main/ONNX/4x-UltraSharp-fp16-opset17.onnx",
                    ),
                ),
            ),
            ModelPack(
                id = "dreamshaper_sd15",
                name = "Stable Diffusion 1.5",
                sizeGb = 1.57f,
                backendTag = "GGUF / SAF",
                isInstalled = false,
                isRecommendedForPhoto = true,
                requiredFilesHint = "stable-diffusion-v1-5-pruned-emaonly-Q4_0.gguf (hoặc *.safetensors / *.ckpt)",
                sourceUrl = "https://huggingface.co/second-state/stable-diffusion-v1-5-GGUF",
                directFiles = listOf(
                    com.nexo.ai4k.core.model.ModelFileSource(
                        fileName = "stable-diffusion-v1-5-pruned-emaonly-Q4_0.gguf",
                        downloadUrl = "https://huggingface.co/second-state/stable-diffusion-v1-5-GGUF/resolve/main/stable-diffusion-v1-5-pruned-emaonly-Q4_0.gguf",
                    ),
                ),
            ),
            ModelPack(
                id = "sd15_lcm_lora",
                name = "LCM-LoRA SD 1.5 (Nhanh 4–6 bước)",
                sizeGb = 0.13f,
                backendTag = "LoRA / SAF",
                isInstalled = false,
                isRecommendedForPhoto = true,
                requiredFilesHint = "pytorch_lora_weights.safetensors",
                sourceUrl = "https://huggingface.co/latent-consistency/lcm-lora-sdv1-5",
                directFiles = listOf(
                    com.nexo.ai4k.core.model.ModelFileSource(
                        fileName = "pytorch_lora_weights.safetensors",
                        downloadUrl = "https://huggingface.co/latent-consistency/lcm-lora-sdv1-5/resolve/main/pytorch_lora_weights.safetensors",
                    ),
                ),
            ),
            ModelPack(
                id = "sd15_vae",
                name = "VAE ft-mse-840000 (Màu chuẩn)",
                sizeGb = 0.31f,
                backendTag = "VAE / SAF",
                isInstalled = false,
                isRecommendedForPhoto = false,
                requiredFilesHint = "vae-ft-mse-840000-ema-pruned.safetensors",
                sourceUrl = "https://huggingface.co/stabilityai/sd-vae-ft-mse-original",
                directFiles = listOf(
                    com.nexo.ai4k.core.model.ModelFileSource(
                        fileName = "vae-ft-mse-840000-ema-pruned.safetensors",
                        downloadUrl = "https://huggingface.co/stabilityai/sd-vae-ft-mse-original/resolve/main/vae-ft-mse-840000-ema-pruned.safetensors",
                    ),
                ),
            ),
            ModelPack(
                id = "video_rife",
                name = "RIFE v4.6 (30→60fps)",
                sizeGb = 0.02f,
                backendTag = "NCNN / Vulkan",
                isInstalled = false,
                isRecommendedForPhoto = false,
                requiredFilesHint = "flownet.param, flownet.bin",
                sourceUrl = "https://huggingface.co/TalasCloud/RIFE-v4.6-ncnn-Vulkan",
                huggingFaceRepoId = "TalasCloud/RIFE-v4.6-ncnn-Vulkan",
            ),
        )
    }
}
