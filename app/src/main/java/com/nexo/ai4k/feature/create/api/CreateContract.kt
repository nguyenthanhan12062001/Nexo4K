package com.nexo.ai4k.feature.create.api

import android.net.Uri
import com.nexo.ai4k.core.model.CreateStylePreset
import com.nexo.ai4k.core.model.ExportResolution
import com.nexo.ai4k.core.model.SdAspectRatio
import com.nexo.ai4k.core.model.SdSampler
import com.nexo.ai4k.core.model.Txt2ImgConfig

data class CreateUiState(
    val config: Txt2ImgConfig = Txt2ImgConfig(),
    val isGenerating: Boolean = false,
    val progress: Float = 0f,
    val step: Int = 0,
    val totalSteps: Int = 0,
    val etaSeconds: Int? = null,
    val stageDetail: String = "",
    val outputWidth: Int = 0,
    val outputHeight: Int = 0,
    val hasSd15Model: Boolean = false,
    val hasLcmLoraModel: Boolean = false,
    val hasCustomVaeModel: Boolean = false,
    val hasSrModel: Boolean = false,
    val hasCodeFormerModel: Boolean = false,
    val showAdvanced: Boolean = false,
    val isExporting: Boolean = false,
    val isSharing: Boolean = false,
    val recentCreations: List<Txt2ImgConfig> = emptyList(),
    val errorMessage: String? = null,
) {
    val hasResult: Boolean
        get() = !config.resultUri.isNullOrBlank()
}

sealed interface CreateUiEvent {
    data class PromptChanged(val prompt: String) : CreateUiEvent
    data class NegativePromptChanged(val negativePrompt: String) : CreateUiEvent
    data object ClearPrompt : CreateUiEvent
    data class ApplySamplePrompt(val prompt: String, val stylePreset: CreateStylePreset) : CreateUiEvent
    data class ToggleAutoEnhance(val enabled: Boolean) : CreateUiEvent
    data class SelectStylePreset(val preset: CreateStylePreset) : CreateUiEvent
    data class SelectAspectRatio(val ratio: SdAspectRatio) : CreateUiEvent
    data class ApplySpeedPreset(val fastLcm: Boolean) : CreateUiEvent
    data class SelectSampler(val sampler: SdSampler) : CreateUiEvent
    data class UpdateSteps(val steps: Int) : CreateUiEvent
    data class UpdateCfgScale(val cfgScale: Float) : CreateUiEvent
    data class UpdateClipSkip(val clipSkip: Int) : CreateUiEvent
    data class UpdateSeedText(val seedText: String) : CreateUiEvent
    data object RandomizeSeed : CreateUiEvent
    data object LockLastSeed : CreateUiEvent
    data class ToggleUseLcmLora(val enabled: Boolean) : CreateUiEvent
    data class ToggleUseCustomVae(val enabled: Boolean) : CreateUiEvent
    data class ToggleHiResFix(val enabled: Boolean) : CreateUiEvent
    data class UpdateHiResDenoise(val denoise: Float) : CreateUiEvent
    data class ToggleAutoUpscale4k(val enabled: Boolean) : CreateUiEvent
    data class SelectUpscaleResolution(val resolution: ExportResolution) : CreateUiEvent
    data class ToggleFaceRestore(val enabled: Boolean) : CreateUiEvent
    data object ToggleAdvanced : CreateUiEvent
    data object Generate : CreateUiEvent
    data object CancelGeneration : CreateUiEvent
    data object RegenerateVariation : CreateUiEvent
    data object SaveToGallery : CreateUiEvent
    data object ShareResult : CreateUiEvent
    data object OpenInPhotoStudio : CreateUiEvent
    data class LoadFromHistory(val item: Txt2ImgConfig) : CreateUiEvent
    data class DeleteHistory(val id: String) : CreateUiEvent
    data object RefreshAssets : CreateUiEvent
    data object DismissError : CreateUiEvent
}

sealed interface CreateEffect {
    data class ShowMessage(val message: String) : CreateEffect
    data class OpenPhotoStudio(val projectId: String) : CreateEffect
    data class ShareImage(val uri: Uri, val mimeType: String) : CreateEffect
    data object OpenModels : CreateEffect
}
