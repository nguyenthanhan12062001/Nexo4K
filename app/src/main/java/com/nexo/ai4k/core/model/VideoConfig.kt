package com.nexo.ai4k.core.model

enum class VideoOutputResolution(val maxLongEdge: Int, val label: String) {
    ORIGINAL(1920, "Gốc"),
    P720(1280, "720p"),
    P1080(1920, "1080p"),
}

data class VideoMetadata(
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val frameRate: Float,
    val hasAudio: Boolean,
    val mimeType: String? = null,
    val bitrateBps: Long = 0L,
) {
    val durationSeconds: Int
        get() = ((durationMs + 500L) / 1000L).toInt().coerceAtLeast(0)
}

data class VideoConfig(
    val projectId: String = "default_video",
    val videoUri: String? = null,
    val resultUri: String? = null,
    val sharpenAndDeband: Boolean = true,
    val hdrBoost: Boolean = true,
    val interpolate60Fps: Boolean = true,
    val exportHevc10Bit: Boolean = true,
    val keepOriginalAudio: Boolean = true,
    val bitrateMbps: Int = 20,
    val outputResolution: VideoOutputResolution = VideoOutputResolution.P1080,
    val updatedAt: Long = 0L,
)
