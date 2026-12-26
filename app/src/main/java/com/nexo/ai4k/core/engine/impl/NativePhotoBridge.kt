package com.nexo.ai4k.core.engine.impl

import android.graphics.Bitmap
import com.nexo.ai4k.core.engine.api.NativeProgressListener
import com.nexo.ai4k.core.engine.api.PhotoNativeError
import com.nexo.ai4k.core.engine.api.PhotoProcessingException
import com.nexo.ai4k.core.model.ContentType
import com.nexo.ai4k.core.model.EnhancementLevel
import com.nexo.ai4k.core.model.PhotoConfig

/**
 * Thin JNI gateway to libnexo4k_native.so (C++20).
 * Pixel math, HDR/ACES, Deband, Clarity, Bloom, Vibrance, bilateral denoise,
 * Catmull-Rom upscale, and AMD FidelityFX CAS all execute natively in C++.
 */
object NativePhotoBridge {

    val isLoaded: Boolean by lazy {
        runCatching { System.loadLibrary("nexo4k_native") }.isSuccess
    }

    data class ModelPackDiskStats(
        val fileCount: Int,
        val totalBytes: Long,
        val hasRequiredFiles: Boolean,
    )

    private external fun nativeCancel()

    private external fun nativeSetWorkerLimit(maxWorkers: Int)

    private external fun nativeHasNeon(): Boolean

    private external fun nativeInspectModelPack(
        modelsRootDir: String,
        packId: String,
    ): LongArray

    private external fun nativeProcessBitmap(
        srcBitmap: Bitmap,
        dstBitmap: Bitmap,
        contentType: Int,
        level: Int,
        sharpness: Float,
        denoise: Float,
        hdrStrength: Float,
        clarity: Float,
        bloom: Float,
        deband: Float,
        vibrance: Float,
        tileSize: Int,
        previewMode: Boolean,
        progressListener: NativeProgressListener?,
    ): Int

    fun cancel() {
        if (isLoaded) {
            runCatching { nativeCancel() }
        }
    }

    fun setWorkerLimit(maxWorkers: Int) {
        if (isLoaded) {
            runCatching { nativeSetWorkerLimit(maxWorkers.coerceIn(0, 8)) }
        }
    }

    fun hasNeon(): Boolean =
        if (isLoaded) runCatching { nativeHasNeon() }.getOrDefault(false) else false

    fun inspectModelPack(modelsRootDir: String, packId: String): ModelPackDiskStats? {
        if (!isLoaded) return null
        return runCatching {
            val arr = nativeInspectModelPack(modelsRootDir, packId)
            if (arr.size >= 3) {
                ModelPackDiskStats(
                    fileCount = arr[0].toInt().coerceAtLeast(0),
                    totalBytes = arr[1].coerceAtLeast(0L),
                    hasRequiredFiles = arr[2] != 0L,
                )
            } else {
                null
            }
        }.getOrNull()
    }

    fun processBitmap(
        srcBitmap: Bitmap,
        dstBitmap: Bitmap,
        config: PhotoConfig,
        tileSize: Int,
        previewMode: Boolean,
        progressListener: NativeProgressListener? = null,
    ): Result<Bitmap> {
        if (!isLoaded) {
            return Result.failure(
                PhotoProcessingException(
                    PhotoNativeError.INTERNAL_ERROR,
                    "Native library nexo4k_native failed to load",
                ),
            )
        }
        val contentCode = when (config.contentType) {
            ContentType.AUTO -> 0
            ContentType.LANDSCAPE -> 1
            ContentType.PORTRAIT -> 2
            ContentType.ANIME -> 3
        }
        val levelCode = when (config.level) {
            EnhancementLevel.NATURAL -> 0
            EnhancementLevel.ENHANCED -> 1
            EnhancementLevel.RECREATE -> 2
        }
        val code = nativeProcessBitmap(
            srcBitmap = srcBitmap,
            dstBitmap = dstBitmap,
            contentType = contentCode,
            level = levelCode,
            sharpness = config.sharpness,
            denoise = config.denoise,
            hdrStrength = config.hdrStrength,
            clarity = config.clarity,
            bloom = config.bloom,
            deband = config.deband,
            vibrance = config.vibrance,
            tileSize = tileSize,
            previewMode = previewMode,
            progressListener = progressListener,
        )
        return if (code == 0) {
            Result.success(dstBitmap)
        } else {
            val err = PhotoNativeError.fromNative(code)
            Result.failure(
                PhotoProcessingException(
                    error = err,
                    message = "Native photo engine error: ${err.name}",
                ),
            )
        }
    }
}
