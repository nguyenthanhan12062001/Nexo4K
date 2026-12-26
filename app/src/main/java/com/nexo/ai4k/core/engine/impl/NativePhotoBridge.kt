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
 * Supports per-request cancellation handles, stat()-keyed native model cache,
 * runtime Vulkan loader probing, and C++20 photo processing pipelines.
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

    private external fun nativeCreateRequest(): Long
    private external fun nativeCancelRequest(handle: Long)
    private external fun nativeIsRequestCancelled(handle: Long): Boolean
    private external fun nativeDestroyRequest(handle: Long)
    private external fun nativeCancel()

    private external fun nativeSetWorkerLimit(maxWorkers: Int)
    private external fun nativeHasNeon(): Boolean
    private external fun nativeHasVulkanLoader(): Boolean

    private external fun nativePrepareModelCache(
        modelsRootDir: String,
        packId: String,
        useGpu: Boolean,
    ): Boolean

    private external fun nativeIsModelCached(packId: String): Boolean
    private external fun nativeReleaseModelCache()

    private external fun nativeInspectModelPack(
        modelsRootDir: String,
        packId: String,
    ): LongArray

    private external fun nativeProcessBitmap(
        requestHandle: Long,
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

    fun createRequest(): Long =
        if (isLoaded) runCatching { nativeCreateRequest() }.getOrDefault(0L) else 0L

    fun cancelRequest(handle: Long) {
        if (isLoaded && handle > 0L) {
            runCatching { nativeCancelRequest(handle) }
        }
    }

    fun isRequestCancelled(handle: Long): Boolean =
        if (isLoaded && handle > 0L) runCatching { nativeIsRequestCancelled(handle) }.getOrDefault(false) else false

    fun destroyRequest(handle: Long) {
        if (isLoaded && handle > 0L) {
            runCatching { nativeDestroyRequest(handle) }
        }
    }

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

    fun hasVulkanLoader(): Boolean =
        if (isLoaded) runCatching { nativeHasVulkanLoader() }.getOrDefault(false) else false

    fun prepareModelCache(modelsRootDir: String, packId: String, useGpu: Boolean): Boolean =
        if (isLoaded) {
            runCatching { nativePrepareModelCache(modelsRootDir, packId, useGpu) }.getOrDefault(false)
        } else {
            false
        }

    fun isModelCached(packId: String): Boolean =
        if (isLoaded) runCatching { nativeIsModelCached(packId) }.getOrDefault(false) else false

    fun releaseModelCache() {
        if (isLoaded) {
            runCatching { nativeReleaseModelCache() }
        }
    }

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
        requestHandle: Long = 0L,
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
            requestHandle = requestHandle,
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
