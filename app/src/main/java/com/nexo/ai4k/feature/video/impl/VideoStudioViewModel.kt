package com.nexo.ai4k.feature.video.impl

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexo.ai4k.core.data.ProjectRepository
import com.nexo.ai4k.core.data.VideoMediaHelper
import com.nexo.ai4k.core.engine.impl.NativeVideoBridge
import com.nexo.ai4k.core.model.PhotoConfig
import com.nexo.ai4k.core.model.VideoOutputResolution
import com.nexo.ai4k.feature.video.api.VideoStudioUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

class VideoStudioViewModel(
    private val appContext: Context,
    private val projectRepository: ProjectRepository,
) : ViewModel() {

    private val encoderCaps = VideoMediaHelper.detectEncoderCapabilities()
    private val _uiState = MutableStateFlow(
        VideoStudioUiState(
            supportsHevc = encoderCaps.supportsHevc,
            supportsHevc10Bit = encoderCaps.supportsHevc10Bit,
            exportHevc10Bit = encoderCaps.supportsHevc,
        ),
    )
    val uiState: StateFlow<VideoStudioUiState> = _uiState.asStateFlow()

    private var boundProjectId: String? = null
    private var previewJob: Job? = null
    private var frameExtractJob: Job? = null
    private var persistJob: Job? = null
    private var lastExtractedTimeMs: Long = -1L

    fun bindProject(projectId: String) {
        if (boundProjectId == projectId) {
            // Re-sync resultUri when returning from ProcessingScreen
            viewModelScope.launch {
                val cfg = withContext(Dispatchers.IO) { projectRepository.getVideoConfig(projectId) }
                if (cfg != null && cfg.resultUri != _uiState.value.resultUri) {
                    val validResult = cfg.resultUri?.takeIf { isLocalFileReadable(it) }
                    _uiState.update {
                        it.copy(
                            resultUri = validResult,
                            showingAfter = validResult != null || it.showingAfter,
                        )
                    }
                }
            }
            return
        }
        boundProjectId = projectId
        lastExtractedTimeMs = -1L

        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) {
                projectRepository.getVideoConfig(projectId)
            }
            val validVideo = saved?.videoUri?.takeIf { isLocalFileReadable(it) }
            val validResult = saved?.resultUri?.takeIf { isLocalFileReadable(it) }
            val meta = if (validVideo != null) {
                withContext(Dispatchers.IO) { VideoMediaHelper.readMetadata(appContext, validVideo) }
            } else {
                null
            }

            _uiState.update { current ->
                current.copy(
                    projectId = projectId,
                    videoUri = validVideo,
                    resultUri = validResult,
                    metadata = meta,
                    durationSeconds = meta?.durationSeconds ?: 0,
                    playbackProgress = 0f,
                    isPlaying = false,
                    sharpenAndDeband = saved?.sharpenAndDeband ?: true,
                    hdrBoost = saved?.hdrBoost ?: true,
                    interpolate60Fps = saved?.interpolate60Fps ?: true,
                    exportHevc10Bit = (saved?.exportHevc10Bit ?: encoderCaps.supportsHevc) && encoderCaps.supportsHevc,
                    keepOriginalAudio = saved?.keepOriginalAudio ?: true,
                    bitrateMbps = (saved?.bitrateMbps ?: 20).coerceIn(10, 60),
                    outputResolution = saved?.outputResolution ?: VideoOutputResolution.P1080,
                )
            }
            if (validVideo != null) {
                scheduleFrameExtractAndPreview(debounceMs = 0L)
            }
        }
    }

    fun importPickedVideo(uriString: String?, onError: (String) -> Unit = {}) {
        if (uriString.isNullOrBlank()) return
        val projectId = _uiState.value.projectId
        _uiState.update { it.copy(isImporting = true, isPlaying = false) }
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val importedUri = VideoMediaHelper.importVideoToAppStorage(
                        context = appContext,
                        sourceUri = Uri.parse(uriString),
                        projectId = projectId,
                    ).getOrThrow()
                    val meta = VideoMediaHelper.readMetadata(appContext, importedUri)
                        ?: error("Could not read video metadata")
                    val thumb = VideoMediaHelper.extractFrameAt(
                        context = appContext,
                        uriString = importedUri,
                        timeUs = 0L,
                        targetWidth = 640,
                        targetHeight = 360,
                    ).getOrNull()
                    val thumbUri = thumb?.let { bmp ->
                        val uri = VideoMediaHelper.saveExtractedFrameForPhoto(appContext, bmp, "thumb_$projectId").getOrNull()
                        if (!bmp.isRecycled) bmp.recycle()
                        uri
                    }
                    Triple(importedUri, meta, thumbUri)
                }
            }
            res.onSuccess { (importedUri, meta, thumbUri) ->
                lastExtractedTimeMs = -1L
                _uiState.update {
                    it.copy(
                        videoUri = importedUri,
                        resultUri = null,
                        metadata = meta,
                        durationSeconds = meta.durationSeconds,
                        playbackProgress = 0f,
                        isPlaying = false,
                        isImporting = false,
                        showingAfter = true,
                    )
                }
                if (thumbUri != null) {
                    withContext(Dispatchers.IO) {
                        projectRepository.updateThumbnail(projectId, thumbUri)
                    }
                }
                persistConfig()
                scheduleFrameExtractAndPreview(debounceMs = 0L)
            }.onFailure { err ->
                _uiState.update { it.copy(isImporting = false) }
                onError(err.message ?: "Failed to import video")
            }
        }
    }

    fun togglePlaying() {
        val state = _uiState.value
        if (!state.hasVideo) return
        val nextPlay = !state.isPlaying
        _uiState.update { it.copy(isPlaying = nextPlay) }
        if (!nextPlay) {
            scheduleFrameExtractAndPreview(debounceMs = 50L)
        }
    }

    fun setPlaying(playing: Boolean) {
        if (_uiState.value.isPlaying == playing) return
        _uiState.update { it.copy(isPlaying = playing) }
        if (!playing) {
            scheduleFrameExtractAndPreview(debounceMs = 50L)
        }
    }

    fun setPlaybackProgress(p: Float, extractFrame: Boolean = true) {
        val clamped = p.coerceIn(0f, 1f)
        _uiState.update { it.copy(playbackProgress = clamped) }
        if (extractFrame && !_uiState.value.isPlaying && _uiState.value.hasVideo) {
            scheduleFrameExtractAndPreview(debounceMs = 120L)
        }
    }

    fun setShowingAfter(after: Boolean) {
        _uiState.update { it.copy(showingAfter = after) }
    }

    fun setSharpenAndDeband(v: Boolean) {
        _uiState.update { it.copy(sharpenAndDeband = v) }
        persistConfig()
        schedulePreviewFilterOnly()
    }

    fun setHdrBoost(v: Boolean) {
        _uiState.update { it.copy(hdrBoost = v) }
        persistConfig()
        schedulePreviewFilterOnly()
    }

    fun setInterpolate60Fps(v: Boolean) {
        _uiState.update { it.copy(interpolate60Fps = v) }
        persistConfig()
    }

    fun setExportHevc10Bit(v: Boolean) {
        val allowed = v && _uiState.value.supportsHevc
        _uiState.update { it.copy(exportHevc10Bit = allowed) }
        persistConfig()
    }

    fun setKeepOriginalAudio(v: Boolean) {
        _uiState.update { it.copy(keepOriginalAudio = v) }
        persistConfig()
    }

    fun setBitrateMbps(v: Int) {
        _uiState.update { it.copy(bitrateMbps = v.coerceIn(10, 60)) }
        persistConfig()
    }

    fun setOutputResolution(res: VideoOutputResolution) {
        _uiState.update { it.copy(outputResolution = res) }
        persistConfig()
    }

    fun setShowHevcSheet(show: Boolean) {
        _uiState.update { it.copy(showHevcSheet = show) }
    }

    fun setShowFullscreenDialog(show: Boolean) {
        _uiState.update { it.copy(showFullscreenDialog = show) }
    }

    fun flushConfigBeforeProcessing(onReady: () -> Unit) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                projectRepository.saveVideoConfig(_uiState.value.toVideoConfig())
            }
            onReady()
        }
    }

    fun exportToGallery(onComplete: (Result<String>) -> Unit) {
        val state = _uiState.value
        val targetUri = state.resultUri ?: state.videoUri
        if (targetUri.isNullOrBlank() || state.isExporting) return

        _uiState.update { it.copy(isExporting = true) }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                VideoMediaHelper.exportVideoToGallery(
                    context = appContext,
                    sourceUriString = targetUri,
                    displayNameBase = "Nexo4K_${state.projectId}",
                )
            }
            _uiState.update { it.copy(isExporting = false) }
            onComplete(result)
        }
    }

    fun shareVideo(onReady: (Result<Uri>) -> Unit) {
        val state = _uiState.value
        val targetUri = state.resultUri ?: state.videoUri
        if (targetUri.isNullOrBlank() || state.isSharing || state.isExporting) return

        _uiState.update { it.copy(isSharing = true) }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                VideoMediaHelper.exportVideoToGallery(
                    context = appContext,
                    sourceUriString = targetUri,
                    displayNameBase = "Nexo4K_share_${state.projectId}",
                ).map { Uri.parse(it) }
            }
            _uiState.update { it.copy(isSharing = false) }
            onReady(result)
        }
    }

    fun extractCurrentFrameToPhoto(onReady: (Result<String>) -> Unit) {
        val state = _uiState.value
        val videoUri = state.videoUri
        if (videoUri.isNullOrBlank() || state.isExtractingFrame) return

        _uiState.update { it.copy(isExtractingFrame = true, isPlaying = false) }
        val photoProjectId = "frame_${state.projectId}"
        val timeUs = ((state.metadata?.durationMs ?: 0L) * state.playbackProgress).toLong() * 1000L

        viewModelScope.launch {
            val result = withContext(Dispatchers.Default) {
                runCatching {
                    val meta = state.metadata
                    val maxEdge = 1920
                    val (w, h) = if (meta != null && meta.width > 0 && meta.height > 0) {
                        val scale = if (max(meta.width, meta.height) > maxEdge) {
                            maxEdge.toFloat() / max(meta.width, meta.height).toFloat()
                        } else {
                            1f
                        }
                        (meta.width * scale).roundToInt().coerceAtLeast(2) to
                            (meta.height * scale).roundToInt().coerceAtLeast(2)
                    } else {
                        1280 to 720
                    }

                    val frame = VideoMediaHelper.extractFrameAt(
                        context = appContext,
                        uriString = videoUri,
                        timeUs = timeUs,
                        targetWidth = w,
                        targetHeight = h,
                    ).getOrThrow()

                    val savedUri = try {
                        VideoMediaHelper.saveExtractedFrameForPhoto(appContext, frame, state.projectId)
                            .getOrThrow()
                    } finally {
                        if (!frame.isRecycled) frame.recycle()
                    }

                    projectRepository.savePhotoConfig(
                        PhotoConfig(
                            projectId = photoProjectId,
                            photoUri = savedUri,
                            updatedAt = System.currentTimeMillis(),
                        ),
                    )
                    photoProjectId
                }
            }
            _uiState.update { it.copy(isExtractingFrame = false) }
            onReady(result)
        }
    }

    private fun scheduleFrameExtractAndPreview(debounceMs: Long) {
        val state = _uiState.value
        val uri = state.videoUri ?: return
        val durationMs = state.metadata?.durationMs ?: 0L
        val targetTimeMs = (durationMs * state.playbackProgress).toLong().coerceAtLeast(0L)

        if (targetTimeMs == lastExtractedTimeMs && state.previewOriginal != null) {
            schedulePreviewFilterOnly()
            return
        }

        frameExtractJob?.cancel()
        frameExtractJob = viewModelScope.launch {
            if (debounceMs > 0L) delay(debounceMs)
            _uiState.update { it.copy(isRenderingPreview = true) }

            val meta = state.metadata
            val (pw, ph) = computePreviewSize(meta?.width ?: 1280, meta?.height ?: 720)
            val original = withContext(Dispatchers.IO) {
                VideoMediaHelper.extractFrameAt(
                    context = appContext,
                    uriString = uri,
                    timeUs = targetTimeMs * 1000L,
                    targetWidth = pw,
                    targetHeight = ph,
                ).getOrNull()
            }
            if (original != null) {
                lastExtractedTimeMs = targetTimeMs
                val oldOrig = _uiState.value.previewOriginal
                _uiState.update { it.copy(previewOriginal = original) }
                if (oldOrig != null && oldOrig !== original && !oldOrig.isRecycled) {
                    oldOrig.recycle()
                }
                schedulePreviewFilterOnly()
            } else {
                _uiState.update { it.copy(isRenderingPreview = false) }
            }
        }
    }

    private fun schedulePreviewFilterOnly() {
        val state = _uiState.value
        val src = state.previewOriginal ?: run {
            _uiState.update { it.copy(isRenderingPreview = false) }
            return
        }
        val sharpen = state.sharpenAndDeband
        val hdr = state.hdrBoost

        previewJob?.cancel()
        previewJob = viewModelScope.launch {
            _uiState.update { it.copy(isRenderingPreview = true) }
            val enhanced = withContext(Dispatchers.Default) {
                if (src.isRecycled) return@withContext null
                val dst = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
                val res = NativeVideoBridge.enhanceFrame(
                    srcBitmap = src,
                    dstBitmap = dst,
                    sharpenAndDeband = sharpen,
                    hdrBoost = hdr,
                )
                if (res.isSuccess) {
                    dst
                } else {
                    if (!dst.isRecycled) dst.recycle()
                    null
                }
            }
            val oldEnh = _uiState.value.previewEnhanced
            _uiState.update {
                it.copy(
                    previewEnhanced = enhanced ?: it.previewEnhanced,
                    isRenderingPreview = false,
                )
            }
            if (enhanced != null && oldEnh != null && oldEnh !== enhanced && !oldEnh.isRecycled) {
                oldEnh.recycle()
            }
        }
    }

    private fun persistConfig() {
        persistJob?.cancel()
        persistJob = viewModelScope.launch {
            delay(250L)
            withContext(Dispatchers.IO) {
                projectRepository.saveVideoConfig(_uiState.value.toVideoConfig())
            }
        }
    }

    private fun computePreviewSize(srcW: Int, srcH: Int): Pair<Int, Int> {
        val maxEdge = 720
        val safeW = srcW.coerceAtLeast(2)
        val safeH = srcH.coerceAtLeast(2)
        val longest = max(safeW, safeH)
        val scale = if (longest > maxEdge) maxEdge.toFloat() / longest.toFloat() else 1f
        return VideoMediaHelper.makeEven((safeW * scale).roundToInt()) to
            VideoMediaHelper.makeEven((safeH * scale).roundToInt())
    }

    private fun isLocalFileReadable(uriString: String): Boolean {
        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return false
        return if (uri.scheme == "file") {
            val path = uri.path ?: return false
            File(path).let { it.exists() && it.length() > 0L }
        } else {
            true
        }
    }

    override fun onCleared() {
        previewJob?.cancel()
        frameExtractJob?.cancel()
        persistJob?.cancel()
        _uiState.value.previewOriginal?.takeIf { !it.isRecycled }?.recycle()
        _uiState.value.previewEnhanced?.takeIf { !it.isRecycled }?.recycle()
        super.onCleared()
    }
}
