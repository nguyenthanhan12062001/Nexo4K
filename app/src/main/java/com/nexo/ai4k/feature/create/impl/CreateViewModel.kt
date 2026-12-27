package com.nexo.ai4k.feature.create.impl

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexo.ai4k.R
import com.nexo.ai4k.core.data.LocaleHelper
import com.nexo.ai4k.core.data.PhotoMediaHelper
import com.nexo.ai4k.core.data.ProjectRepository
import com.nexo.ai4k.core.data.SettingsDataStore
import com.nexo.ai4k.core.engine.impl.NativeCreateImageEngine
import com.nexo.ai4k.core.engine.impl.NativePhotoBridge
import com.nexo.ai4k.core.engine.impl.OnnxFaceRestorer
import com.nexo.ai4k.core.model.CreateStylePreset
import com.nexo.ai4k.core.model.ExportFormat
import com.nexo.ai4k.core.model.MediaType
import com.nexo.ai4k.core.model.PhotoConfig
import com.nexo.ai4k.core.model.Project
import com.nexo.ai4k.core.model.SdSampler
import com.nexo.ai4k.core.model.Txt2ImgConfig
import com.nexo.ai4k.feature.create.api.CreateEffect
import com.nexo.ai4k.feature.create.api.CreateUiEvent
import com.nexo.ai4k.feature.create.api.CreateUiState
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class CreateViewModel(
    private val appContext: Context,
    private val projectRepository: ProjectRepository,
    private val settingsDataStore: SettingsDataStore,
) : ViewModel() {

    private val _uiState = MutableStateFlow(CreateUiState())
    val uiState: StateFlow<CreateUiState> = _uiState.asStateFlow()

    private val _effects = Channel<CreateEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    private var activeEngine: NativeCreateImageEngine? = null
    private var generateJob: Job? = null
    private var persistJob: Job? = null

    init {
        hydrateInitialConfig()
        observeRecentHistory()
        refreshAssets()
    }

    private fun localizedContext(): Context = LocaleHelper.wrapContext(appContext)

    private fun hydrateInitialConfig() {
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) {
                projectRepository.getTxt2ImgConfig(DEFAULT_CREATE_ID)
            }
            if (saved != null) {
                val validUri = saved.resultUri?.takeIf {
                    PhotoMediaHelper.isLocalPhotoReadable(appContext, it)
                }
                val dims = validUri?.let {
                    withContext(Dispatchers.IO) { PhotoMediaHelper.readImageDimensions(appContext, it) }
                }
                _uiState.update {
                    it.copy(
                        config = saved.copy(id = DEFAULT_CREATE_ID, resultUri = validUri),
                        outputWidth = dims?.first ?: 0,
                        outputHeight = dims?.second ?: 0,
                    )
                }
            }
        }
    }

    private fun observeRecentHistory() {
        viewModelScope.launch {
            projectRepository.observeRecentTxt2ImgConfigs(limit = 16).collect { all ->
                val history = all.filter { item ->
                    item.id != DEFAULT_CREATE_ID &&
                        !item.resultUri.isNullOrBlank() &&
                        PhotoMediaHelper.isLocalPhotoReadable(appContext, item.resultUri)
                }
                _uiState.update { it.copy(recentCreations = history) }
            }
        }
    }

    fun refreshAssets() {
        viewModelScope.launch {
            val snapshot = withContext(Dispatchers.IO) {
                val modelsRoot = File(appContext.filesDir, "models").absolutePath
                val sdAssets = NativePhotoBridge.inspectTxt2ImgAssets(modelsRoot)
                val srStats = NativePhotoBridge.inspectModelPack(modelsRoot, "core_sr")
                val codeFormerReady = OnnxFaceRestorer.isCodeFormerAvailable(modelsRoot)
                AssetSnapshot(
                    hasSd15 = sdAssets.hasBaseCheckpoint,
                    hasLcmLora = sdAssets.hasLcmLora,
                    hasCustomVae = sdAssets.hasCustomVae,
                    hasSr = srStats?.hasRequiredFiles == true,
                    hasCodeFormer = codeFormerReady,
                )
            }
            _uiState.update { state ->
                val syncedConfig = if (!snapshot.hasLcmLora && state.config.useLcmLora) {
                    state.config.copy(
                        useLcmLora = false,
                        sampler = if (state.config.sampler == SdSampler.LCM) SdSampler.DPM_PP_2M else state.config.sampler,
                    )
                } else {
                    state.config
                }
                state.copy(
                    config = syncedConfig,
                    hasSd15Model = snapshot.hasSd15,
                    hasLcmLoraModel = snapshot.hasLcmLora,
                    hasCustomVaeModel = snapshot.hasCustomVae,
                    hasSrModel = snapshot.hasSr,
                    hasCodeFormerModel = snapshot.hasCodeFormer,
                )
            }
        }
    }

    fun onEvent(event: CreateUiEvent) {
        when (event) {
            is CreateUiEvent.PromptChanged -> updateConfig { it.copy(prompt = event.prompt) }
            is CreateUiEvent.NegativePromptChanged -> updateConfig { it.copy(negativePrompt = event.negativePrompt) }
            CreateUiEvent.ClearPrompt -> updateConfig { it.copy(prompt = "") }
            is CreateUiEvent.ApplySamplePrompt -> {
                updateConfig {
                    it.copy(
                        prompt = event.prompt,
                        stylePreset = event.stylePreset,
                        clipSkip = event.stylePreset.recommendedClipSkip,
                    )
                }
            }
            is CreateUiEvent.ToggleAutoEnhance -> updateConfig { it.copy(autoEnhancePrompt = event.enabled) }
            is CreateUiEvent.SelectStylePreset -> {
                val clip = event.preset.recommendedClipSkip
                updateConfig { it.copy(stylePreset = event.preset, clipSkip = clip) }
            }
            is CreateUiEvent.SelectAspectRatio -> updateConfig { it.copy(aspectRatio = event.ratio) }
            is CreateUiEvent.ApplySpeedPreset -> applySpeedPreset(event.fastLcm)
            is CreateUiEvent.SelectSampler -> {
                val nextLcm = event.sampler == SdSampler.LCM && _uiState.value.hasLcmLoraModel
                updateConfig {
                    it.copy(
                        sampler = event.sampler,
                        useLcmLora = nextLcm,
                        steps = if (event.sampler == SdSampler.LCM) it.steps.coerceIn(4, 10) else it.steps.coerceAtLeast(12),
                        cfgScale = if (event.sampler == SdSampler.LCM) 1.5f else 7.0f,
                    )
                }
            }
            is CreateUiEvent.UpdateSteps -> updateConfig { it.copy(steps = event.steps.coerceIn(4, 40)) }
            is CreateUiEvent.UpdateCfgScale -> updateConfig { it.copy(cfgScale = event.cfgScale.coerceIn(1.0f, 15.0f)) }
            is CreateUiEvent.UpdateClipSkip -> updateConfig { it.copy(clipSkip = event.clipSkip.coerceIn(1, 2)) }
            is CreateUiEvent.UpdateSeedText -> {
                val parsed = event.seedText.trim().toLongOrNull() ?: -1L
                updateConfig { it.copy(seed = parsed.coerceAtLeast(-1L)) }
            }
            CreateUiEvent.RandomizeSeed -> updateConfig { it.copy(seed = -1L) }
            CreateUiEvent.LockLastSeed -> {
                val lastSeed = _uiState.value.config.lastSeedUsed
                if (lastSeed >= 0L) {
                    updateConfig { it.copy(seed = lastSeed) }
                }
            }
            is CreateUiEvent.ToggleUseLcmLora -> applySpeedPreset(event.enabled)
            is CreateUiEvent.ToggleUseCustomVae -> updateConfig { it.copy(useCustomVae = event.enabled) }
            is CreateUiEvent.ToggleHiResFix -> updateConfig { it.copy(enableHiResFix = event.enabled) }
            is CreateUiEvent.UpdateHiResDenoise -> updateConfig {
                it.copy(hiResDenoise = event.denoise.coerceIn(0.15f, 0.75f))
            }
            is CreateUiEvent.ToggleAutoUpscale4k -> updateConfig { it.copy(enableAutoUpscale4k = event.enabled) }
            is CreateUiEvent.SelectUpscaleResolution -> updateConfig { it.copy(upscaleResolution = event.resolution) }
            is CreateUiEvent.ToggleFaceRestore -> updateConfig { it.copy(enableFaceRestore = event.enabled) }
            CreateUiEvent.ToggleAdvanced -> _uiState.update { it.copy(showAdvanced = !it.showAdvanced) }
            CreateUiEvent.Generate -> startGeneration(forceNewSeed = false)
            CreateUiEvent.CancelGeneration -> cancelGeneration()
            CreateUiEvent.RegenerateVariation -> startGeneration(forceNewSeed = true)
            CreateUiEvent.SaveToGallery -> saveResultToGallery()
            CreateUiEvent.ShareResult -> shareCurrentResult()
            CreateUiEvent.OpenInPhotoStudio -> openCurrentInPhotoStudio()
            is CreateUiEvent.LoadFromHistory -> loadHistoryItem(event.item)
            is CreateUiEvent.DeleteHistory -> deleteHistoryItem(event.id)
            CreateUiEvent.RefreshAssets -> refreshAssets()
            CreateUiEvent.DismissError -> _uiState.update { it.copy(errorMessage = null) }
        }
    }

    private fun applySpeedPreset(fastLcm: Boolean) {
        val state = _uiState.value
        if (fastLcm) {
            if (!state.hasLcmLoraModel) {
                viewModelScope.launch {
                    _effects.send(
                        CreateEffect.ShowMessage(
                            localizedContext().getString(R.string.create_lcm_missing_hint),
                        ),
                    )
                }
            }
            updateConfig {
                it.copy(
                    useLcmLora = state.hasLcmLoraModel,
                    sampler = if (state.hasLcmLoraModel) SdSampler.LCM else SdSampler.DPM_PP_2M,
                    steps = if (state.hasLcmLoraModel) 6 else 12,
                    cfgScale = if (state.hasLcmLoraModel) 1.5f else 6.0f,
                )
            }
        } else {
            updateConfig {
                it.copy(
                    useLcmLora = false,
                    sampler = SdSampler.DPM_PP_2M,
                    steps = 18,
                    cfgScale = 7.0f,
                )
            }
        }
    }

    private fun startGeneration(forceNewSeed: Boolean) {
        val state = _uiState.value
        if (state.isGenerating) return

        val loc = localizedContext()
        if (!state.hasSd15Model) {
            viewModelScope.launch {
                _effects.send(CreateEffect.ShowMessage(loc.getString(R.string.create_missing_sd15_notice)))
                _effects.send(CreateEffect.OpenModels)
            }
            return
        }
        if (state.config.prompt.isBlank()) {
            viewModelScope.launch {
                _effects.send(CreateEffect.ShowMessage(loc.getString(R.string.create_prompt_required_msg)))
            }
            return
        }

        val activeDraft = if (forceNewSeed) {
            state.config.copy(seed = -1L)
        } else {
            state.config
        }
        val historyId = "gen_${System.currentTimeMillis()}"
        val runConfig = activeDraft.copy(id = historyId)

        generateJob?.cancel()
        activeEngine = NativeCreateImageEngine(
            appContext = appContext,
            localizedContext = loc,
            projectRepository = projectRepository,
            settingsDataStore = settingsDataStore,
        )

        _uiState.update {
            it.copy(
                config = activeDraft,
                isGenerating = true,
                progress = 0.02f,
                step = 0,
                totalSteps = activeDraft.steps,
                etaSeconds = null,
                stageDetail = loc.getString(R.string.create_stage_loading_model),
                errorMessage = null,
            )
        }

        generateJob = viewModelScope.launch {
            activeEngine?.generate(runConfig)?.collect { prog ->
                if (prog.errorMessage != null) {
                    _uiState.update {
                        it.copy(
                            isGenerating = false,
                            errorMessage = prog.errorMessage,
                            stageDetail = "",
                        )
                    }
                    _effects.send(CreateEffect.ShowMessage(prog.errorMessage))
                } else if (prog.isCompleted && prog.resultUri != null) {
                    val updatedDraft = _uiState.value.config.copy(
                        lastSeedUsed = prog.resolvedSeed,
                        resultUri = prog.resultUri,
                        backendUsed = prog.backendUsed,
                        updatedAt = System.currentTimeMillis(),
                    )
                    withContext(Dispatchers.IO) {
                        projectRepository.saveTxt2ImgConfig(updatedDraft.copy(id = DEFAULT_CREATE_ID))
                    }
                    _uiState.update {
                        it.copy(
                            config = updatedDraft,
                            isGenerating = false,
                            progress = 1f,
                            step = prog.totalSteps,
                            totalSteps = prog.totalSteps,
                            etaSeconds = 0,
                            stageDetail = prog.stageDetail,
                            outputWidth = prog.outputWidth,
                            outputHeight = prog.outputHeight,
                            errorMessage = null,
                        )
                    }
                    _effects.send(CreateEffect.ShowMessage(loc.getString(R.string.create_done_toast)))
                } else {
                    _uiState.update {
                        it.copy(
                            isGenerating = true,
                            progress = prog.progress,
                            step = prog.step,
                            totalSteps = prog.totalSteps,
                            etaSeconds = prog.etaSeconds,
                            stageDetail = prog.stageDetail,
                        )
                    }
                }
            }
            _uiState.update { it.copy(isGenerating = false) }
        }
    }

    private fun cancelGeneration() {
        activeEngine?.cancel()
        generateJob?.cancel()
        generateJob = null
        _uiState.update {
            it.copy(
                isGenerating = false,
                stageDetail = "",
                progress = 0f,
            )
        }
    }

    private fun saveResultToGallery() {
        val state = _uiState.value
        val uriStr = state.config.resultUri ?: return
        if (state.isExporting || state.isSharing) return
        val loc = localizedContext()
        _uiState.update { it.copy(isExporting = true) }

        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val bmp = PhotoMediaHelper.decodeOrientedBitmap(
                        context = appContext,
                        uriString = uriStr,
                        maxLongEdge = 8192,
                    ).getOrThrow()
                    try {
                        PhotoMediaHelper.exportToGallery(
                            context = appContext,
                            bitmap = bmp,
                            displayNameBase = "Nexo4K_AI_${System.currentTimeMillis()}",
                            format = ExportFormat.PNG,
                            quality = 100,
                            sourceUriString = null,
                        ).getOrThrow()
                    } finally {
                        if (!bmp.isRecycled) bmp.recycle()
                    }
                }
            }
            _uiState.update { it.copy(isExporting = false) }
            val msg = if (res.isSuccess) {
                loc.getString(R.string.photo_exported_msg)
            } else {
                loc.getString(R.string.photo_export_error_msg, res.exceptionOrNull()?.message ?: "")
            }
            _effects.send(CreateEffect.ShowMessage(msg))
        }
    }

    private fun shareCurrentResult() {
        val state = _uiState.value
        val uriStr = state.config.resultUri ?: return
        if (state.isExporting || state.isSharing) return
        val loc = localizedContext()
        _uiState.update { it.copy(isSharing = true) }

        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val bmp = PhotoMediaHelper.decodeOrientedBitmap(
                        context = appContext,
                        uriString = uriStr,
                        maxLongEdge = 8192,
                    ).getOrThrow()
                    try {
                        val contentUri = PhotoMediaHelper.exportToGallery(
                            context = appContext,
                            bitmap = bmp,
                            displayNameBase = "Nexo4K_AI_share_${System.currentTimeMillis()}",
                            format = ExportFormat.PNG,
                            quality = 100,
                            sourceUriString = null,
                        ).getOrThrow()
                        Uri.parse(contentUri)
                    } finally {
                        if (!bmp.isRecycled) bmp.recycle()
                    }
                }
            }
            _uiState.update { it.copy(isSharing = false) }
            res.onSuccess { shareUri ->
                _effects.send(CreateEffect.ShareImage(shareUri, "image/png"))
            }.onFailure { err ->
                _effects.send(
                    CreateEffect.ShowMessage(
                        loc.getString(R.string.photo_share_error_msg, err.message ?: ""),
                    ),
                )
            }
        }
    }

    private fun openCurrentInPhotoStudio() {
        val state = _uiState.value
        val uriStr = state.config.resultUri ?: return
        val loc = localizedContext()

        viewModelScope.launch {
            val projectId = withContext(Dispatchers.IO) {
                val id = "ai_${System.currentTimeMillis()}"
                val title = state.config.prompt.trim()
                    .take(28)
                    .ifBlank { loc.getString(R.string.create_title) }
                projectRepository.saveProject(
                    Project(
                        id = id,
                        name = title,
                        type = MediaType.PHOTO,
                        createdAt = System.currentTimeMillis(),
                        fileCount = 1,
                        thumbnailUri = uriStr,
                    ),
                )
                projectRepository.savePhotoConfig(
                    PhotoConfig(
                        projectId = id,
                        photoUri = uriStr,
                        contentType = state.config.stylePreset.recommendedContentType,
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
                id
            }
            _effects.send(CreateEffect.OpenPhotoStudio(projectId))
        }
    }

    private fun loadHistoryItem(item: Txt2ImgConfig) {
        viewModelScope.launch {
            val dims = item.resultUri?.let {
                withContext(Dispatchers.IO) { PhotoMediaHelper.readImageDimensions(appContext, it) }
            }
            val loaded = item.copy(id = DEFAULT_CREATE_ID)
            _uiState.update {
                it.copy(
                    config = loaded,
                    outputWidth = dims?.first ?: 0,
                    outputHeight = dims?.second ?: 0,
                    errorMessage = null,
                )
            }
            withContext(Dispatchers.IO) {
                projectRepository.saveTxt2ImgConfig(loaded)
            }
        }
    }

    private fun deleteHistoryItem(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            projectRepository.deleteTxt2ImgConfig(id)
        }
    }

    private fun updateConfig(transform: (Txt2ImgConfig) -> Txt2ImgConfig) {
        _uiState.update { state ->
            state.copy(config = transform(state.config))
        }
        persistJob?.cancel()
        persistJob = viewModelScope.launch {
            delay(250)
            val snapshot = _uiState.value.config.copy(
                id = DEFAULT_CREATE_ID,
                updatedAt = System.currentTimeMillis(),
            )
            withContext(Dispatchers.IO) {
                projectRepository.saveTxt2ImgConfig(snapshot)
            }
        }
    }

    override fun onCleared() {
        activeEngine?.cancel()
        generateJob?.cancel()
        persistJob?.cancel()
        super.onCleared()
    }

    private data class AssetSnapshot(
        val hasSd15: Boolean,
        val hasLcmLora: Boolean,
        val hasCustomVae: Boolean,
        val hasSr: Boolean,
        val hasCodeFormer: Boolean,
    )

    companion object {
        const val DEFAULT_CREATE_ID = "default_create"
    }
}
