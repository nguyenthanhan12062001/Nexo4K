package com.nexo.ai4k.feature.photo.impl

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexo.ai4k.core.data.DeviceTelemetryReader
import com.nexo.ai4k.core.data.PhotoMediaHelper
import com.nexo.ai4k.core.data.ProjectRepository
import com.nexo.ai4k.core.data.SettingsDataStore
import com.nexo.ai4k.core.engine.impl.NativePhotoBridge
import com.nexo.ai4k.core.engine.impl.OnnxFaceRestorer
import com.nexo.ai4k.core.model.ContentType
import com.nexo.ai4k.core.model.EnhancementLevel
import com.nexo.ai4k.core.model.ExportFormat
import com.nexo.ai4k.core.model.ExportResolution
import com.nexo.ai4k.core.model.GpuBackend
import com.nexo.ai4k.core.model.PhotoConfig
import java.io.File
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

    private data class Stage1Key(
        val uri: String,
        val contentType: ContentType,
        val level: EnhancementLevel,
        val denoiseBucket: Int,
    )

    private var boundProjectId: String? = null
    private var observeJob: Job? = null
    private var previewJob: Job? = null
    private var roiJob: Job? = null
    private var saveJob: Job? = null
    private var lastRenderedSourceUri: String? = null
    private var cachedSourceBitmap: Bitmap? = null
    private var stage1Key: Stage1Key? = null
    private var cachedStage1Bitmap: Bitmap? = null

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
                clearCaches()
                _uiState.update {
                    it.copy(
                        previewOriginal = null,
                        previewEnhanced = null,
                        roiBitmap = null,
                        histogram = PhotoHistogramData(),
                        colorSpaceLabel = "sRGB",
                        hasHdrGainmap = false,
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
                roiJob?.cancel()
                clearCaches()
                _uiState.update {
                    it.copy(
                        photoUri = localUri,
                        resultUri = null,
                        previewOriginal = null,
                        previewEnhanced = null,
                        roiBitmap = null,
                        histogram = PhotoHistogramData(),
                        colorSpaceLabel = "sRGB",
                        hasHdrGainmap = false,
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
        roiJob?.cancel()
        _uiState.update { it.copy(activeSheet = PhotoSheet.NONE, roiBitmap = null) }
    }

    fun toggleClippingZebra() {
        _uiState.update { it.copy(showClippingZebra = !it.showClippingZebra) }
    }

    fun clearRoiPreview() {
        roiJob?.cancel()
        _uiState.update { it.copy(roiBitmap = null) }
    }

    fun requestRoiPreview(normRect: RectF) {
        val state = _uiState.value
        val uri = state.photoUri ?: return
        if (!state.hasPhoto) return
        val config = state.toPhotoConfig()
        roiJob?.cancel()
        roiJob = viewModelScope.launch {
            val roiBmp = withContext(Dispatchers.Default) {
                val settings = settingsDataStore.settingsFlow.first()
                val useGpu = settings.gpuBackend != GpuBackend.CPU_FALLBACK && NativePhotoBridge.hasVulkanLoader()
                val modelsRoot = File(appContext.filesDir, "models").absolutePath
                NativePhotoBridge.loadPostShaderFromAssets(appContext)
                val patch = PhotoMediaHelper.decodeRegionOriented(
                    context = appContext,
                    uriString = uri,
                    normRect = normRect,
                    maxEdge = 720,
                ).getOrNull() ?: return@withContext null
                val dst = Bitmap.createBitmap(patch.width, patch.height, Bitmap.Config.ARGB_8888)
                val out = NativePhotoBridge.processBitmap(
                    srcBitmap = patch,
                    dstBitmap = dst,
                    config = config,
                    tileSize = 256,
                    previewMode = true,
                    modelsRootDir = modelsRoot,
                    useGpu = useGpu,
                ).getOrNull()
                if (!patch.isRecycled) patch.recycle()
                if (out == null && !dst.isRecycled) {
                    dst.recycle()
                    null
                } else {
                    out
                }
            }
            if (roiBmp != null) {
                _uiState.update { it.copy(roiBitmap = roiBmp) }
            }
        }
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
                    val useGpu = settings.gpuBackend != GpuBackend.CPU_FALLBACK && NativePhotoBridge.hasVulkanLoader()
                    val adaptiveTile = DeviceTelemetryReader.computeAdaptiveTileSize(appContext, settings.tileSize)
                    val adaptiveWorkers = DeviceTelemetryReader.computeAdaptiveWorkerLimit(appContext)
                    val maxDecodeEdge = PhotoMediaHelper.computeMaxDecodeEdge(appContext, snapshot.exportResolution)
                    val availRam = DeviceTelemetryReader.readAvailableRamGb(appContext)
                    val maxOutputEdge = when {
                        availRam < 2.2f -> 4096
                        availRam >= 6.0f && snapshot.exportResolution == ExportResolution.UHD_12K -> 12288
                        else -> 7680
                    }
                    val modelsRoot = File(appContext.filesDir, "models").absolutePath

                    NativePhotoBridge.setWorkerLimit(adaptiveWorkers)
                    NativePhotoBridge.loadPostShaderFromAssets(appContext)
                    val src = PhotoMediaHelper.decodeOrientedBitmap(
                        context = appContext,
                        uriString = snapshot.photoUri,
                        maxLongEdge = maxDecodeEdge,
                    ).getOrThrow()
                    var dst: Bitmap? = null
                    try {
                        val (dstW, dstH) = PhotoMediaHelper.computeTargetDimensions(
                            srcWidth = src.width,
                            srcHeight = src.height,
                            resolution = snapshot.exportResolution,
                            maxLongEdge = maxOutputEdge,
                        )
                        val wantsFaceRestore = (snapshot.contentType == ContentType.PORTRAIT || snapshot.contentType == ContentType.AUTO) &&
                            snapshot.codeFormerWeight > 0.05f &&
                            OnnxFaceRestorer.isCodeFormerAvailable(modelsRoot)
                        val wantsF16 = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
                            !wantsFaceRestore &&
                            availRam >= 3.0f &&
                            dstW.toLong() * dstH.toLong() <= 24_000_000L &&
                            (snapshot.exportFormat == ExportFormat.PNG_16 ||
                                snapshot.exportFormat == ExportFormat.TIFF_16 ||
                                snapshot.exportFormat == ExportFormat.JPEG_ULTRA_HDR)
                        val dstConfig = if (wantsF16 && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                            Bitmap.Config.RGBA_F16
                        } else {
                            Bitmap.Config.ARGB_8888
                        }
                        dst = Bitmap.createBitmap(dstW, dstH, dstConfig)
                        val processed = NativePhotoBridge.processBitmap(
                            srcBitmap = src,
                            dstBitmap = dst,
                            config = snapshot,
                            tileSize = adaptiveTile,
                            previewMode = false,
                            modelsRootDir = modelsRoot,
                            useGpu = useGpu,
                            sdResolution = if (availRam < 2.5f) 384 else 512,
                        ).getOrThrow()
                        var backendUsed = NativePhotoBridge.getLastBackendUsed()
                        if (wantsFaceRestore && processed.config == Bitmap.Config.ARGB_8888) {
                            val faceRes = OnnxFaceRestorer.restoreFacesInPlace(
                                targetBitmap = processed,
                                modelsRootDir = modelsRoot,
                                fidelityWeight = snapshot.codeFormerWeight,
                                threads = adaptiveWorkers,
                                useNnapi = settings.gpuBackend != GpuBackend.CPU_FALLBACK,
                            ).getOrNull()
                            if (faceRes != null && faceRes.restoredFaces > 0) {
                                backendUsed = "$backendUsed + CodeFormer ONNX (${faceRes.usedDetector})"
                            }
                        }
                        if (backendUsed.isNotBlank()) {
                            _uiState.update { it.copy(lastBackendUsed = backendUsed) }
                        }

                        // Also cache result locally so Before/After and project thumbnails render cleanly
                        val internalCacheFormat = if (
                            snapshot.exportFormat == ExportFormat.TIFF_16 ||
                            snapshot.exportFormat == ExportFormat.PNG_16
                        ) {
                            ExportFormat.PNG
                        } else {
                            snapshot.exportFormat
                        }
                        val cachedUri = PhotoMediaHelper.saveInternalResult(
                            context = appContext,
                            bitmap = processed,
                            projectId = snapshot.projectId,
                            format = internalCacheFormat,
                            quality = snapshot.exportQuality,
                            sourceUriString = snapshot.photoUri,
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
                            sourceUriString = snapshot.photoUri,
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
                    val useGpu = settings.gpuBackend != GpuBackend.CPU_FALLBACK && NativePhotoBridge.hasVulkanLoader()
                    val adaptiveTile = DeviceTelemetryReader.computeAdaptiveTileSize(appContext, settings.tileSize)
                    val adaptiveWorkers = DeviceTelemetryReader.computeAdaptiveWorkerLimit(appContext)
                    val maxDecodeEdge = PhotoMediaHelper.computeMaxDecodeEdge(appContext, snapshot.exportResolution)
                    val availRam = DeviceTelemetryReader.readAvailableRamGb(appContext)
                    val maxOutputEdge = when {
                        availRam < 2.2f -> 4096
                        availRam >= 6.0f && snapshot.exportResolution == ExportResolution.UHD_12K -> 12288
                        else -> 7680
                    }
                    val modelsRoot = File(appContext.filesDir, "models").absolutePath

                    NativePhotoBridge.setWorkerLimit(adaptiveWorkers)
                    NativePhotoBridge.loadPostShaderFromAssets(appContext)
                    val src = PhotoMediaHelper.decodeOrientedBitmap(
                        context = appContext,
                        uriString = snapshot.photoUri,
                        maxLongEdge = maxDecodeEdge,
                    ).getOrThrow()
                    var dst: Bitmap? = null
                    try {
                        val (dstW, dstH) = PhotoMediaHelper.computeTargetDimensions(
                            srcWidth = src.width,
                            srcHeight = src.height,
                            resolution = snapshot.exportResolution,
                            maxLongEdge = maxOutputEdge,
                        )
                        val wantsFaceRestore = (snapshot.contentType == ContentType.PORTRAIT || snapshot.contentType == ContentType.AUTO) &&
                            snapshot.codeFormerWeight > 0.05f &&
                            OnnxFaceRestorer.isCodeFormerAvailable(modelsRoot)
                        val wantsF16 = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
                            !wantsFaceRestore &&
                            availRam >= 3.0f &&
                            dstW.toLong() * dstH.toLong() <= 24_000_000L &&
                            (snapshot.exportFormat == ExportFormat.PNG_16 ||
                                snapshot.exportFormat == ExportFormat.TIFF_16 ||
                                snapshot.exportFormat == ExportFormat.JPEG_ULTRA_HDR)
                        val dstConfig = if (wantsF16 && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                            Bitmap.Config.RGBA_F16
                        } else {
                            Bitmap.Config.ARGB_8888
                        }
                        dst = Bitmap.createBitmap(dstW, dstH, dstConfig)
                        val processed = NativePhotoBridge.processBitmap(
                            srcBitmap = src,
                            dstBitmap = dst,
                            config = snapshot,
                            tileSize = adaptiveTile,
                            previewMode = false,
                            modelsRootDir = modelsRoot,
                            useGpu = useGpu,
                            sdResolution = if (availRam < 2.5f) 384 else 512,
                        ).getOrThrow()
                        var backendUsed = NativePhotoBridge.getLastBackendUsed()
                        if (wantsFaceRestore && processed.config == Bitmap.Config.ARGB_8888) {
                            val faceRes = OnnxFaceRestorer.restoreFacesInPlace(
                                targetBitmap = processed,
                                modelsRootDir = modelsRoot,
                                fidelityWeight = snapshot.codeFormerWeight,
                                threads = adaptiveWorkers,
                                useNnapi = settings.gpuBackend != GpuBackend.CPU_FALLBACK,
                            ).getOrNull()
                            if (faceRes != null && faceRes.restoredFaces > 0) {
                                backendUsed = "$backendUsed + CodeFormer ONNX (${faceRes.usedDetector})"
                            }
                        }
                        if (backendUsed.isNotBlank()) {
                            _uiState.update { it.copy(lastBackendUsed = backendUsed) }
                        }
                        val uriStr = PhotoMediaHelper.exportToGallery(
                            context = appContext,
                            bitmap = processed,
                            displayNameBase = "Nexo4K_share_${snapshot.projectId}",
                            format = snapshot.exportFormat,
                            quality = snapshot.exportQuality,
                            sourceUriString = snapshot.photoUri,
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
            val meta = withContext(Dispatchers.IO) {
                val dims = PhotoMediaHelper.readImageDimensions(appContext, uriString)
                val colorSpace = PhotoMediaHelper.readColorSpaceLabel(appContext, uriString)
                val gainmap = PhotoMediaHelper.hasHdrGainmap(appContext, uriString)
                Triple(dims, colorSpace, gainmap)
            }
            val dims = meta.first ?: return@launch
            val (tw, th) = PhotoMediaHelper.computeTargetDimensions(dims.first, dims.second, resolution)
            _uiState.update {
                it.copy(
                    sourceWidth = dims.first,
                    sourceHeight = dims.second,
                    targetWidth = tw,
                    targetHeight = th,
                    colorSpaceLabel = meta.second,
                    hasHdrGainmap = meta.third,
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
                val settings = settingsDataStore.settingsFlow.first()
                val useGpu = settings.gpuBackend != GpuBackend.CPU_FALLBACK && NativePhotoBridge.hasVulkanLoader()
                val adaptiveTile = DeviceTelemetryReader.computeAdaptiveTileSize(appContext, settings.tileSize).coerceAtMost(512)
                val modelsRoot = File(appContext.filesDir, "models").absolutePath
                NativePhotoBridge.setWorkerLimit(DeviceTelemetryReader.computeAdaptiveWorkerLimit(appContext))
                NativePhotoBridge.loadPostShaderFromAssets(appContext)

                val uriChanged = lastRenderedSourceUri != config.photoUri
                val src = if (!uriChanged &&
                    cachedSourceBitmap != null &&
                    cachedSourceBitmap?.isRecycled == false
                ) {
                    cachedSourceBitmap!!
                } else {
                    cachedStage1Bitmap = null
                    stage1Key = null
                    PhotoMediaHelper.decodeOrientedBitmap(
                        context = appContext,
                        uriString = config.photoUri,
                        maxLongEdge = 960,
                    ).getOrNull()?.also { decoded ->
                        cachedSourceBitmap = decoded
                        lastRenderedSourceUri = config.photoUri
                    }
                } ?: return@withContext null

                // Two-Stage Preview Cache:
                // Stage 1 caches the denoised base bitmap at 960px keyed by (uri, contentType, level, denoise).
                // Stage 2 reuses it directly via fused Vulkan Compute (all 6 sliders) or CPU post-FX.
                val key = Stage1Key(
                    uri = config.photoUri.orEmpty(),
                    contentType = config.contentType,
                    level = config.level,
                    denoiseBucket = (config.denoise * 100f).toInt(),
                )
                val canTwoStage = config.level != EnhancementLevel.RECREATE && config.denoise > 0.02f
                val stage1Base = if (canTwoStage) {
                    if (stage1Key == key && cachedStage1Bitmap?.isRecycled == false) {
                        cachedStage1Bitmap!!
                    } else {
                        val s1Dst = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
                        val s1Config = config.copy(
                            sharpness = 0f,
                            hdrStrength = 0f,
                            clarity = 0f,
                            bloom = 0f,
                            deband = 0f,
                            vibrance = 0f,
                        )
                        val s1Out = NativePhotoBridge.processBitmap(
                            srcBitmap = src,
                            dstBitmap = s1Dst,
                            config = s1Config,
                            tileSize = adaptiveTile,
                            previewMode = true,
                            modelsRootDir = modelsRoot,
                            useGpu = useGpu,
                        ).getOrNull()
                        if (s1Out != null) {
                            cachedStage1Bitmap = s1Out
                            stage1Key = key
                            s1Out
                        } else {
                            if (!s1Dst.isRecycled) s1Dst.recycle()
                            src
                        }
                    }
                } else {
                    src
                }

                val dst = Bitmap.createBitmap(stage1Base.width, stage1Base.height, Bitmap.Config.ARGB_8888)
                val canUseVulkanPost = useGpu &&
                    canTwoStage &&
                    stage1Base !== src &&
                    NativePhotoBridge.isVulkanPostReady()

                val vkOut = if (canUseVulkanPost) {
                    NativePhotoBridge.runPostProcessOnly(stage1Base, dst, config).getOrNull()
                } else {
                    null
                }
                val out = vkOut ?: NativePhotoBridge.processBitmap(
                    srcBitmap = stage1Base,
                    dstBitmap = dst,
                    config = if (stage1Base !== src) config.copy(denoise = 0f) else config,
                    tileSize = adaptiveTile,
                    previewMode = true,
                    modelsRootDir = modelsRoot,
                    useGpu = useGpu,
                ).getOrNull()

                if (out == null && !dst.isRecycled) {
                    dst.recycle()
                }
                val histogram = computePhotoHistogram(out)
                val backend = NativePhotoBridge.getLastBackendUsed()
                Triple(src, out, Triple(uriChanged, backend, histogram))
            }

            if (rendered != null) {
                val (orig, enh, meta) = rendered
                val (uriChanged, backend, histogram) = meta
                _uiState.update {
                    it.copy(
                        previewOriginal = orig,
                        previewEnhanced = enh ?: if (uriChanged) null else it.previewEnhanced,
                        histogram = if (enh != null) histogram else it.histogram,
                        lastBackendUsed = backend.ifBlank { it.lastBackendUsed },
                        isRenderingPreview = false,
                    )
                }
            } else {
                _uiState.update { it.copy(isRenderingPreview = false) }
            }
        }
    }

    private fun clearCaches() {
        cachedSourceBitmap = null
        cachedStage1Bitmap = null
        stage1Key = null
        lastRenderedSourceUri = null
    }

    override fun onCleared() {
        previewJob?.cancel()
        roiJob?.cancel()
        observeJob?.cancel()
        saveJob?.cancel()
        clearCaches()
        NativePhotoBridge.releaseVulkanPostCache()
        super.onCleared()
    }
}
