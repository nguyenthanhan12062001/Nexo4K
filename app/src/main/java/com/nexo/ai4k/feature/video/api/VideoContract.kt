package com.nexo.ai4k.feature.video.api

import android.graphics.Bitmap
import com.nexo.ai4k.core.model.VideoConfig
import com.nexo.ai4k.core.model.VideoMetadata
import com.nexo.ai4k.core.model.VideoOutputResolution

data class VideoStudioUiState(
    val projectId: String = "default_video",
    val videoUri: String? = null,
    val resultUri: String? = null,
    val metadata: VideoMetadata? = null,
    val isPlaying: Boolean = false,
    val playbackProgress: Float = 0f,
    val durationSeconds: Int = 0,
    val previewOriginal: Bitmap? = null,
    val previewEnhanced: Bitmap? = null,
    val showingAfter: Boolean = true,
    val isImporting: Boolean = false,
    val isRenderingPreview: Boolean = false,
    val isExporting: Boolean = false,
    val isSharing: Boolean = false,
    val isExtractingFrame: Boolean = false,
    val sharpenAndDeband: Boolean = true,
    val hdrBoost: Boolean = true,
    val interpolate60Fps: Boolean = true,
    val exportHevc10Bit: Boolean = true,
    val keepOriginalAudio: Boolean = true,
    val bitrateMbps: Int = 20,
    val outputResolution: VideoOutputResolution = VideoOutputResolution.P1080,
    val supportsHevc: Boolean = false,
    val supportsHevc10Bit: Boolean = false,
    val showHevcSheet: Boolean = false,
    val showFullscreenDialog: Boolean = false,
) {
    val activeEncoderLabel: String
        get() = if (exportHevc10Bit && supportsHevc) "H.265/HEVC" else "H.264/AVC"

    val hasVideo: Boolean
        get() = !videoUri.isNullOrBlank()

    val hasResult: Boolean
        get() = !resultUri.isNullOrBlank()

    val activePlaybackUri: String?
        get() = if (showingAfter && !resultUri.isNullOrBlank()) resultUri else videoUri

    fun toVideoConfig(): VideoConfig = VideoConfig(
        projectId = projectId,
        videoUri = videoUri,
        resultUri = resultUri,
        sharpenAndDeband = sharpenAndDeband,
        hdrBoost = hdrBoost,
        interpolate60Fps = interpolate60Fps,
        exportHevc10Bit = exportHevc10Bit,
        keepOriginalAudio = keepOriginalAudio,
        bitrateMbps = bitrateMbps,
        outputResolution = outputResolution,
        updatedAt = System.currentTimeMillis(),
    )
}
