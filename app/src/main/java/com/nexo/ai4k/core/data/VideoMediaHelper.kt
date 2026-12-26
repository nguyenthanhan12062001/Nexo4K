package com.nexo.ai4k.core.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.nexo.ai4k.core.model.VideoMetadata
import com.nexo.ai4k.core.model.VideoOutputResolution
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Android framework helper for Video Studio:
 *  - app-private video import (no broad storage permissions)
 *  - real MediaMetadataRetriever / MediaExtractor metadata & frame extraction
 *  - honest MediaCodecList HEVC / HEVC 10-bit encoder capability detection
 *  - even-dimension output calculation
 *  - zero-permission MediaStore.Video gallery export (Movies/Nexo4K)
 */
object VideoMediaHelper {

    data class EncoderCapabilities(
        val supportsHevc: Boolean,
        val supportsHevc10Bit: Boolean,
        val supportsAvc: Boolean,
    )

    fun importVideoToAppStorage(
        context: Context,
        sourceUri: Uri,
        projectId: String,
    ): Result<String> = runCatching {
        val dir = File(context.filesDir, "video_sources").apply { mkdirs() }
        val safeId = projectId.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val dest = File(dir, "${safeId}_${System.currentTimeMillis()}.mp4")
        val input = context.contentResolver.openInputStream(sourceUri)
            ?: error("Cannot open selected video stream")
        input.use { src ->
            FileOutputStream(dest).use { dst ->
                src.copyTo(dst)
            }
        }
        check(dest.exists() && dest.length() > 0L) { "Imported video file is empty" }
        Uri.fromFile(dest).toString()
    }

    fun readMetadata(context: Context, uriString: String?): VideoMetadata? {
        if (uriString.isNullOrBlank()) return null
        val retriever = MediaMetadataRetriever()
        val extractor = MediaExtractor()
        return runCatching {
            val uri = Uri.parse(uriString)
            setRetrieverDataSource(context, retriever, uri)

            val rawW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val rawH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val hasAudioFlag = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)
            val bitrateBps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull() ?: 0L

            var frameRate = 0f
            var mimeType: String? = null
            var hasAudio = hasAudioFlag.equals("yes", ignoreCase = true)

            runCatching {
                setExtractorDataSource(context, extractor, uri)
                for (i in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(i)
                    val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                    if (mime.startsWith("video/") && mimeType == null) {
                        mimeType = mime
                        if (format.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                            frameRate = format.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat()
                        }
                    } else if (mime.startsWith("audio/")) {
                        hasAudio = true
                    }
                }
            }

            if (frameRate <= 0f) {
                val frameCount = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toLongOrNull() ?: 0L
                } else {
                    0L
                }
                frameRate = if (frameCount > 0L && durationMs > 0L) {
                    (frameCount * 1000f / durationMs).coerceIn(1f, 240f)
                } else {
                    30f
                }
            }

            val (w, h) = if (rot == 90 || rot == 270) rawH to rawW else rawW to rawH
            if (w <= 0 || h <= 0) return@runCatching null

            VideoMetadata(
                width = w,
                height = h,
                durationMs = durationMs.coerceAtLeast(0L),
                frameRate = frameRate,
                hasAudio = hasAudio,
                mimeType = mimeType,
                bitrateBps = bitrateBps,
            )
        }.also {
            runCatching { retriever.release() }
            runCatching { extractor.release() }
        }.getOrNull()
    }

    fun extractFrameAt(
        context: Context,
        uriString: String?,
        timeUs: Long,
        targetWidth: Int,
        targetHeight: Int,
    ): Result<Bitmap> = runCatching {
        require(!uriString.isNullOrBlank()) { "Video URI is empty" }
        val retriever = MediaMetadataRetriever()
        try {
            val uri = Uri.parse(uriString)
            setRetrieverDataSource(context, retriever, uri)
            val safeTime = timeUs.coerceAtLeast(0L)
            val raw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1 && targetWidth > 0 && targetHeight > 0) {
                retriever.getScaledFrameAtTime(
                    safeTime,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    targetWidth,
                    targetHeight,
                )
            } else {
                retriever.getFrameAtTime(safeTime, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } ?: retriever.getFrameAtTime(safeTime, MediaMetadataRetriever.OPTION_PREVIOUS_SYNC)
                ?: error("Unable to decode frame at ${safeTime / 1000}ms")

            val scaled = if (targetWidth > 0 && targetHeight > 0 && (raw.width != targetWidth || raw.height != targetHeight)) {
                Bitmap.createScaledBitmap(raw, targetWidth, targetHeight, true).also {
                    if (it !== raw) raw.recycle()
                }
            } else {
                raw
            }

            if (scaled.config != Bitmap.Config.ARGB_8888) {
                scaled.copy(Bitmap.Config.ARGB_8888, false).also {
                    if (it !== scaled) scaled.recycle()
                }
            } else {
                scaled
            }
        } finally {
            runCatching { retriever.release() }
        }
    }

    fun saveExtractedFrameForPhoto(
        context: Context,
        bitmap: Bitmap,
        videoProjectId: String,
    ): Result<String> = runCatching {
        val dir = File(context.filesDir, "sources").apply { mkdirs() }
        val safeId = videoProjectId.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val file = File(dir, "frame_${safeId}_${System.currentTimeMillis()}.png")
        FileOutputStream(file).use { out ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                "Failed to save extracted video frame"
            }
        }
        Uri.fromFile(file).toString()
    }

    fun computeVideoTargetDimensions(
        srcWidth: Int,
        srcHeight: Int,
        resolution: VideoOutputResolution,
    ): Pair<Int, Int> {
        val safeW = srcWidth.coerceAtLeast(2)
        val safeH = srcHeight.coerceAtLeast(2)
        val longest = max(safeW, safeH)
        val maxEdge = resolution.maxLongEdge
        val scale = if (longest > maxEdge) maxEdge.toFloat() / longest.toFloat() else 1f
        val dstW = makeEven((safeW * scale).roundToInt().coerceIn(2, 1920))
        val dstH = makeEven((safeH * scale).roundToInt().coerceIn(2, 1920))
        return dstW to dstH
    }

    fun makeEven(value: Int): Int {
        val v = value.coerceAtLeast(2)
        return if ((v and 1) == 0) v else (v - 1).coerceAtLeast(2)
    }

    fun detectEncoderCapabilities(): EncoderCapabilities {
        val list = runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos }.getOrNull()
            ?: return EncoderCapabilities(supportsHevc = false, supportsHevc10Bit = false, supportsAvc = true)
        var hevc = false
        var hevc10 = false
        var avc = false
        for (info in list) {
            if (!info.isEncoder) continue
            for (type in info.supportedTypes) {
                if (type.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, ignoreCase = true)) {
                    hevc = true
                    runCatching {
                        val caps = info.getCapabilitiesForType(type)
                        val hasMain10 = caps.profileLevels.any { pl ->
                            pl.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 ||
                                pl.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10
                        }
                        if (hasMain10) hevc10 = true
                    }
                } else if (type.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true)) {
                    avc = true
                }
            }
        }
        return EncoderCapabilities(
            supportsHevc = hevc,
            supportsHevc10Bit = hevc10,
            supportsAvc = avc,
        )
    }

    fun createInternalVideoOutputFile(context: Context, projectId: String): File {
        val dir = File(context.filesDir, "video_results").apply { mkdirs() }
        val safeId = projectId.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        return File(dir, "${safeId}_${System.currentTimeMillis()}.mp4")
    }

    fun exportVideoToGallery(
        context: Context,
        sourceUriString: String,
        displayNameBase: String,
    ): Result<String> = runCatching {
        val uri = Uri.parse(sourceUriString)
        val input = openInputStream(context, uri) ?: error("Cannot open video file for export")
        val safeBase = displayNameBase.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "nexo4k_video" }
        val filename = "${safeBase}_${System.currentTimeMillis()}.mp4"
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, filename)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/Nexo4K")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        }
        val destUri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("MediaStore video insert returned null")
        try {
            input.use { src ->
                val out = resolver.openOutputStream(destUri)
                    ?: error("Cannot open MediaStore video output stream")
                out.use { dst ->
                    src.copyTo(dst)
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val doneValues = ContentValues().apply {
                    put(MediaStore.Video.Media.IS_PENDING, 0)
                }
                resolver.update(destUri, doneValues, null, null)
            }
        } catch (t: Throwable) {
            runCatching { resolver.delete(destUri, null, null) }
            throw t
        }
        destUri.toString()
    }

    fun setRetrieverDataSource(
        context: Context,
        retriever: MediaMetadataRetriever,
        uri: Uri,
    ) {
        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            retriever.setDataSource(uri.path)
        } else {
            retriever.setDataSource(context, uri)
        }
    }

    fun setExtractorDataSource(
        context: Context,
        extractor: MediaExtractor,
        uri: Uri,
    ) {
        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            extractor.setDataSource(uri.path!!)
        } else {
            extractor.setDataSource(context, uri, null)
        }
    }

    private fun openInputStream(context: Context, uri: Uri) = when (uri.scheme) {
        "file" -> uri.path?.let { File(it).takeIf(File::exists)?.let(::FileInputStream) }
        else -> context.contentResolver.openInputStream(uri)
    }
}
