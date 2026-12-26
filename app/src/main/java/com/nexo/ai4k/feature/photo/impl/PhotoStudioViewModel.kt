package com.nexo.ai4k.feature.photo.impl

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexo.ai4k.core.data.PhotoMediaHelper
import com.nexo.ai4k.core.data.ProjectRepository
import com.nexo.ai4k.core.data.SettingsDataStore
import com.nexo.ai4k.core.engine.impl.NativePhotoBridge
import com.nexo.ai4k.core.model.ContentType
import com.nexo.ai4k.core.model.EnhancementLevel
import com.nexo.ai4k.core.model.ExportFormat
import com.nexo.ai4k.core.model.ExportResolution
import com.nexo.ai4k.core.model.PhotoConfig
import com.nexo.ai4k.feature.photo.api.PhotoSheet
import com.nexo.ai4k.feature.photo.api.PhotoStudioUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PhotoStudioViewModel(
    private val appContext: Context,
    private val projectRepository: ProjectRepository,
    private val settingsDataStore: SettingsDataStore,
) : ViewModel() {

    private val _uiState = MutableStateFlow(PhotoStudioUiState())
    val uiState: StateFlow<PhotoStudioUiState> = _uiState.asStateFlow()

    private var boundProjectId: String? = null
    private var observeJob: Job? = null
    private var previewJob: Job? = null
    private var saveJob: Job? = null
    private var lastRenderedSourceUri: String? = null
    private var cachedSourceBitmap: Bitmap? = null

    fun bindProject(projectId: String) {
        if (boundProjectId == projectId) return
        boundProjectId = projectId
        _uiState.update { it.copy(projectId = projectId) }

        observeJob?.cancel()
        observeJob = viewModelScope.launch {
            // Hydrate once from saved PhotoConfig or project thumbnail
            val project = withContext(Dispatchers.IO) { projectRepository.getProject(projectId) }
            val saved = withContext(Dispatchers.IO) { projectRepository.getPhotoConfig(projectId) }
            val rawUri = saved?.photoUri ?: project?.thumbnailUri
            val validPhoto = rawUri?.takeIf { PhotoMediaHelper.isLocalPhotoReadable(appContext, it) }
            val validResult = saved?.resultUri?.takeIf { PhotoMediaHelper.isLocalPhotoReadable(appContext, it) }
            val initial = (saved ?: PhotoConfig(projectId = projectId)).copy(
                projectId = projectId,
                photoUri = validPhoto,
                resultUri = validResult,
            )
            applyConfig(initial)
            if (validPhoto != null) {
                refreshDimensions(validPhoto, initial.exportResolution)
                schedulePreviewRender(immediate = true)
            } else {
                cachedSourceBitmap = null
                lastRenderedSourceUri = null
                _uiState.update {
                    it.copy(
                        previewOriginal = null,
                        previewEnhanced = null,
                        sourceWidth = 0,
                        sourceHeight = 0,
                        targetWidth = 0,
                        targetHeight = 0,
                        isRenderingPreview = false,
                    )
                }
            }

            // Observe resultUri updates emitted after ProcessingScreen finishes
            projectRepository.observePhotoConfig(projectId).collect { updated ->
                val newResult = updated?.resultUri?.takeIf { PhotoMediaHelper.isLocalPhotoReadable(appContext, it) }
                if (newResult != _uiState.value.resultUri) {
                    _uiState.update { it.copy(resultUri = newResult) }
                }
            }
        }
    }

    private fun applyConfig(config: PhotoConfig) {
        _uiState.update {
            it.copy(
                projectId = config.projectId,
                photoUri = config.photoUri,
                resultUri = config.resultUri,
                contentType = config.contentType,
                level = config.level,
                sharpness = config.sharpness,
                denoise = config.denoise,
                denoisingStrength = config.denoisingStrength,
                codeFormerWeight = config.codeFormerWeight,
                preserveLayoutControlNet = config.preserveLayoutControlNet,
                hdrStrength = config.hdrStrength,
                clarity = config.clarity,
                bloom = config.bloom,
                deband = config.deband,
                vibrance = config.vibrance,
                exportResolution = config.exportResolution,
                exportFormat = config.exportFormat,
                exportQuality = config.exportQuality,
            )
        }
    }

    fun importPickedPhoto(uri: Uri, onError: (String) -> Unit = {}) {
        val projectId = _uiState.value.projectId
        _uiState.update { it.copy(isImporting = true) }
        viewModelScope.launch {
            val imported = withContext(Dispatchers.IO) {
                PhotoMediaHelper.importPhotoToAppStorage(appContext, uri, projectId)
            }
            imported.onSuccess { localUri ->
                saveJob?.cancel()
                previewJob?.cancel()
                cachedSourceBitmap = null
                lastRenderedSourceUri = null
                _uiState.update {
                    it.copy(
                        photoUri = localUri,
                        resultUri = null,
                        previewOriginal = null,
                        previewEnhanced = null,
                        isImporting = false,
                        showingAfter = true,
                    )
                }
                val updatedConfig = _uiState.value.toPhotoConfig().copy(updatedAt = System.currentTimeMillis())
                withContext(Dispatchers.IO) {
                    projectRepository.savePhotoConfig(updatedConfig)
                    projectRepository.updateThumbnail(projectId, localUri)
                }
                refreshDimensions(localUri, _uiState.value.exportResolution)
                schedulePreviewRender(immediate = true)
            }.onFailure { err ->
                _uiState.update { it.copy(isImporting = false) }
                onError(err.message ?: "Cannot import selected photo")
            }
        }
    }

    fun setShowingAfter(after: Boolean) {
        _uiState.update { it.copy(showingAfter = after) }
    }

    fun setContentType(type: ContentType) {
        _uiState.update { it.copy(contentType = type) }
        persistConfig()
        schedulePreviewRender()
    }

    fun setLevel(level: EnhancementLevel) {
        _uiState.update { it.copy(level = level) }
        persistConfig()
        schedulePreviewRender()
    }

    fun openSheet(sheet: PhotoSheet) {
        _uiState.update { it.copy(activeSheet = sheet) }
        if (sheet == PhotoSheet.COMPARE && _uiState.value.previewEnhanced == null) {
            schedulePreviewRender(immediate = true)
        }
    }

    fun dismissSheet() {
        _uiState.update { it.copy(activeSheet = PhotoSheet.NONE) }
    }

    fun updateSharpness(value: Float) = updateParam { it.copy(sharpness = value) }
    fun updateDenoise(value: Float) = updateParam { it.copy(denoise = value) }
    fun updateDenoisingStrength(value: Float) = updateParam { it.copy(denoisingStrength = value) }
    fun updateCodeFormerWeight(value: Float) = updateParam { it.copy(codeFormerWeight = value) }
    fun updateControlNet(enabled: Boolean) = updateParam { it.copy(preserveLayoutControlNet = enabled) }

    fun updateHdr(value: Float) = updateParam { it.copy(hdrStrength = value) }
    fun updateClarity(value: Float) = updateParam { it.copy(clarity = value) }
    fun updateBloom(value: Float) = updateParam { it.copy(bloom = value) }
    fun updateDeband(value: Float) = updateParam { it.copy(deband = value) }
    fun updateVibrance(value: Float) = updateParam { it.copy(vibrance = value) }

    fun resetHdr() = updateParam {
        it.copy(
            hdrStrength = 0.55f,
            clarity = 0.50f,
            bloom = 0.25f,
            deband = 0.40f,
            vibrance = 0.20f,
        )
    }

    fun setExportResolution(res: ExportResolution) {
        _uiState.update { state ->
            val (tw, th) = if (state.sourceWidth > 0 && state.sourceHeight > 0) {
                PhotoMediaHelper.computeTargetDimensions(state.sourceWidth, state.sourceHeight, res)
            } else {
                0 to 0
            }
            state.copy(exportResolution = res, targetWidth = tw, targetHeight = th)
        }
        persistConfig()
    }

    fun setExportFormat(fmt: ExportFormat) {
        _uiState.update { it.copy(exportFormat = fmt) }
        persistConfig()
    }

    fun setExportQuality(q: Int) {
        _uiState.update { it.copy(exportQuality = q) }
        persistConfig()
    }

    fun flushConfigBeforeProcessing(onReady: () -> Unit) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                projectRepository.savePhotoConfig(_uiState.value.toPhotoConfig())
            }
            onReady()
        }
    }

    fun exportToGallery(onComplete: (Result<String>) -> Unit) {
        val current = _uiState.value
        if (current.isExporting) return
        if (!current.hasPhoto) {
            onComplete(Result.failure(IllegalStateException("No source photo selected")))
            return
        }
        val snapshot = current.toPhotoConfig()
        _uiState.update { it.copy(isExporting = true) }

        viewModelScope.launch {
            val result = withContext(Dispatchers.Default) {
                runCatching {
                    val settings = settingsDataStore.settingsFlow.first()
                    val src = PhotoMediaHelper.decodeOrientedBitmap(
                        context = appContext,
                        uriString = snapshot.photoUri,
                        maxLongEdge = 2048,
                    ).getOrThrow()
                    var dst: Bitmap? = null
                    try {
                        val (dstW, dstH) = PhotoMediaHelper.computeTargetDimensions(
                            srcWidth = src.width,
                            srcHeight = src.height,
                            resolution = snapshot.exportResolution,
                        )
                        dst = Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888)
                        val processed = NativePhotoBridge.processBitmap(
                            srcBitmap = src,
                            dstBitmap = dst,
                            config = snapshot,
                            tileSize = settings.tileSize,
                            previewMode = false,
                        ).getOrThrow()

                        // Also cache result locally so Before/After stays synced
                        val cachedUri = PhotoMediaHelper.saveInternalResult(
                            context = appContext,
                            bitmap = processed,
                            projectId = snapshot.projectId,
                            format = snapshot.exportFormat,
                            quality = snapshot.exportQuality,
                        ).getOrNull()
                        if (cachedUri != null) {
                            projectRepository.savePhotoConfig(
                                snapshot.copy(resultUri = cachedUri, updatedAt = System.currentTimeMillis()),
                            )
                            projectRepository.updateThumbnail(snapshot.projectId, cachedUri)
                            projectRepository.incrementFileCount(snapshot.projectId)
                            _uiState.update { it.copy(resultUri = cachedUri) }
                        }

                        PhotoMediaHelper.exportToGallery(
                            context = appContext,
                            bitmap = processed,
                            displayNameBase = "Nexo4K_${snapshot.projectId}",
                            format = snapshot.exportFormat,
                            quality = snapshot.exportQuality,
                        ).getOrThrow()
                    } finally {
                        if (!src.isRecycled) src.recycle()
                        dst?.takeIf { !it.isRecycled }?.recycle()
                    }
                }
            }
            _uiState.update { it.copy(isExporting = false) }
            onComplete(result)
        }
    }

    fun shareEnhancedPhoto(onReady: (Result<Pair<Uri, String>>) -> Unit) {
        val current = _uiState.value
        if (current.isSharing || current.isExporting) return
        if (!current.hasPhoto) {
            onReady(Result.failure(IllegalStateException("No source photo selected")))
            return
        }
        val snapshot = current.toPhotoConfig()
        _uiState.update { it.copy(isSharing = true) }

        viewModelScope.launch {
            val result = withContext(Dispatchers.Default) {
                runCatching {
                    val settings = settingsDataStore.settingsFlow.first()
                    val src = PhotoMediaHelper.decodeOrientedBitmap(
                        context = appContext,
                        uriString = snapshot.photoUri,
                        maxLongEdge = 2048,
                    ).getOrThrow()
                    var dst: Bitmap? = null
                    try {
                        val (dstW, dstH) = PhotoMediaHelper.computeTargetDimensions(
                            srcWidth = src.width,
                            srcHeight = src.height,
                            resolution = snapshot.exportResolution,
                        )
                        dst = Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888)
                        val processed = NativePhotoBridge.processBitmap(
                            srcBitmap = src,
                            dstBitmap = dst,
                            config = snapshot,
                            tileSize = settings.tileSize,
                            previewMode = false,
                        ).getOrThrow()
                        val uriStr = PhotoMediaHelper.exportToGallery(
                            context = appContext,
                            bitmap = processed,
                            displayNameBase = "Nexo4K_share_${snapshot.projectId}",
                            format = snapshot.exportFormat,
                            quality = snapshot.exportQuality,
                        ).getOrThrow()
                        Uri.parse(uriStr) to PhotoMediaHelper.mimeTypeForFormat(snapshot.exportFormat)
                    } finally {
                        if (!src.isRecycled) src.recycle()
                        dst?.takeIf { !it.isRecycled }?.recycle()
                    }
                }
            }
            _uiState.update { it.copy(isSharing = false) }
            onReady(result)
        }
    }

    private fun refreshDimensions(uriString: String?, resolution: ExportResolution) {
        viewModelScope.launch {
            val dims = withContext(Dispatchers.IO) {
                PhotoMediaHelper.readImageDimensions(appContext, uriString)
            } ?: return@launch
            val (tw, th) = PhotoMediaHelper.computeTargetDimensions(dims.first, dims.second, resolution)
            _uiState.update {
                it.copy(
                    sourceWidth = dims.first,
                    sourceHeight = dims.second,
                    targetWidth = tw,
                    targetHeight = th,
                )
            }
        }
    }

    private fun updateParam(transform: (PhotoStudioUiState) -> PhotoStudioUiState) {
        _uiState.update(transform)
        persistConfig()
        schedulePreviewRender()
    }

    private fun persistConfig() {
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(250)
            val snapshot = _uiState.value.toPhotoConfig()
            withContext(Dispatchers.IO) {
                projectRepository.savePhotoConfig(snapshot)
            }
        }
    }

    private fun schedulePreviewRender(immediate: Boolean = false) {
        previewJob?.cancel()
        val photoUri = _uiState.value.photoUri
        if (photoUri.isNullOrBlank() || photoUri.startsWith("drawable://")) {
            _uiState.update {
                it.copy(
                    previewOriginal = null,
                    previewEnhanced = null,
                    isRenderingPreview = false,
                )
            }
            return
        }
        previewJob = viewModelScope.launch {
            if (!immediate) {
                delay(140)
            }
            val state = _uiState.value
            val config = state.toPhotoConfig()
            _uiState.update { it.copy(isRenderingPreview = true) }

            val rendered = withContext(Dispatchers.Default) {
                val uriChanged = lastRenderedSourceUri != config.photoUri
                val src = if (!uriChanged &&
                    cachedSourceBitmap != null &&
                    cachedSourceBitmap?.isRecycled == false
                ) {
                    cachedSourceBitmap!!
                } else {
                    PhotoMediaHelper.decodeOrientedBitmap(
                        context = appContext,
                        uriString = config.photoUri,
                        maxLongEdge = 720,
                    ).getOrNull()?.also { decoded ->
                        cachedSourceBitmap = decoded
                        lastRenderedSourceUri = config.photoUri
                    }
                } ?: return@withContext null

                val dst = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
                val out = NativePhotoBridge.processBitmap(
                    srcBitmap = src,
                    dstBitmap = dst,
                    config = config,
                    tileSize = 256,
                    previewMode = true,
                ).getOrNull()
                if (out == null && !dst.isRecycled) {
                    dst.recycle()
                }
                Triple(src, out, uriChanged)
            }

            if (rendered != null) {
                val (orig, enh, uriChanged) = rendered
                _uiState.update {
                    it.copy(
                        previewOriginal = orig,
                        previewEnhanced = enh ?: if (uriChanged) null else it.previewEnhanced,
                        isRenderingPreview = false,
                    )
                }
            } else {
                _uiState.update { it.copy(isRenderingPreview = false) }
            }
        }
    }

    override fun onCleared() {
        previewJob?.cancel()
        observeJob?.cancel()
        saveJob?.cancel()
        super.onCleared()
    }
}
