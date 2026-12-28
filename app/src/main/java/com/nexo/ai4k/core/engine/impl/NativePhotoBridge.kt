package com.nexo.ai4k.core.engine.impl

import android.content.Context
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

    @Volatile
    private var shaderLoaded: Boolean = false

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
    private external fun nativeGetBigCoreCount(): Int
    private external fun nativeHasNeon(): Boolean
    private external fun nativeHasVulkanLoader(): Boolean
    private external fun nativeHasNcnnRuntime(): Boolean
    private external fun nativeHasFaceOnnxRuntime(): Boolean
    private external fun nativeRunMicroBenchmark(): Float
    private external fun nativeGetLastBackendUsed(): String
    private external fun nativeGetSdBackendLabel(): String
    private external fun nativeGetSdLiveStatus(): String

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

    private external fun nativeSetPostShaderSpirv(spirvBytes: ByteArray)
    private external fun nativeIsVulkanPostReady(): Boolean
    private external fun nativeRunPostProcessOnly(
        srcBitmap: Bitmap,
        dstBitmap: Bitmap,
        hdrStrength: Float,
        exposure: Float,
        vibrance: Float,
        deband: Float,
        sharpness: Float,
        clarity: Float,
        bloom: Float,
    ): Int
    private external fun nativeReleaseVulkanPostCache()

    private external fun nativeHasLibRawRuntime(): Boolean
    private external fun nativeReadRawDimensions(rawPath: String): IntArray
    private external fun nativeDecodeRawToBitmap(
        rawPath: String,
        dstBitmap: Bitmap,
        useDht: Boolean,
    ): Int

    private external fun nativeReleaseSdContext()
    private external fun nativeInspectTxt2ImgAssets(modelsRootDir: String): BooleanArray
    private external fun nativeGenerateTextToImage(
        requestHandle: Long,
        dstBitmap: Bitmap,
        genWidth: Int,
        genHeight: Int,
        steps: Int,
        cfgScale: Float,
        clipSkip: Int,
        samplerId: Int,
        seed: Long,
        useGpu: Boolean,
        lowMemoryMode: Boolean,
        enableHiResFix: Boolean,
        hiResDenoise: Float,
        useLcmLora: Boolean,
        lcmLoraWeight: Float,
        useCustomVae: Boolean,
        prompt: String,
        negativePrompt: String,
        modelsRootDir: String,
        outSeedArray: LongArray?,
        progressListener: NativeProgressListener?,
    ): Int

    private external fun nativeProcessBitmapEx(
        requestHandle: Long,
        srcBitmap: Bitmap,
        dstBitmap: Bitmap,
        contentType: Int,
        level: Int,
        sharpness: Float,
        denoise: Float,
        denoisingStrength: Float,
        codeFormerWeight: Float,
        preserveLayoutControlNet: Boolean,
        hdrStrength: Float,
        clarity: Float,
        bloom: Float,
        deband: Float,
        vibrance: Float,
        tileSize: Int,
        previewMode: Boolean,
        useGpu: Boolean,
        sdSteps: Int,
        sdCfgScale: Float,
        sdSeed: Long,
        sdResolution: Int,
        prompt: String,
        negativePrompt: String,
        modelsRootDir: String,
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

    fun getBigCoreCount(): Int =
        if (isLoaded) runCatching { nativeGetBigCoreCount() }.getOrDefault(4) else 4

    fun hasNeon(): Boolean =
        if (isLoaded) runCatching { nativeHasNeon() }.getOrDefault(false) else false

    fun hasVulkanLoader(): Boolean =
        if (isLoaded) runCatching { nativeHasVulkanLoader() }.getOrDefault(false) else false

    fun hasNcnnRuntime(): Boolean =
        if (isLoaded) runCatching { nativeHasNcnnRuntime() }.getOrDefault(false) else false

    fun hasFaceOnnxRuntime(): Boolean =
        if (isLoaded) runCatching { nativeHasFaceOnnxRuntime() }.getOrDefault(false) else false

    fun runMicroBenchmark(): Float =
        if (isLoaded) runCatching { nativeRunMicroBenchmark() }.getOrDefault(0f) else 0f

    fun getLastBackendUsed(): String =
        if (isLoaded) runCatching { nativeGetLastBackendUsed() }.getOrDefault("") else ""

    fun getSdBackendLabel(): String =
        if (isLoaded) runCatching { nativeGetSdBackendLabel() }.getOrDefault("SD 1.5 CPU NEON") else "SD 1.5 CPU NEON"

    fun getSdLiveStatus(): String =
        if (isLoaded) runCatching { nativeGetSdLiveStatus() }.getOrDefault("") else ""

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
        modelsRootDir: String = "",
        useGpu: Boolean = true,
        sdSteps: Int = 16,
        sdCfgScale: Float = 6.5f,
        sdSeed: Long = -1L,
        sdResolution: Int = 512,
        prompt: String = "",
        negativePrompt: String = "",
        requestHandle: Long = 0L,
        progressListener: NativeProgressListener? = null,
    ): Result<Bitmap> {
        if (!isLoaded) {
            return Result.failure(
                PhotoProcessingException(
                    PhotoNativeError.RUNTIME_UNAVAILABLE,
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
        val code = nativeProcessBitmapEx(
            requestHandle = requestHandle,
            srcBitmap = srcBitmap,
            dstBitmap = dstBitmap,
            contentType = contentCode,
            level = levelCode,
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
            tileSize = tileSize,
            previewMode = previewMode,
            useGpu = useGpu,
            sdSteps = sdSteps,
            sdCfgScale = sdCfgScale,
            sdSeed = sdSeed,
            sdResolution = sdResolution,
            prompt = prompt,
            negativePrompt = negativePrompt,
            modelsRootDir = modelsRootDir,
            progressListener = progressListener,
        )
        return if (code == 0) {
            Result.success(dstBitmap)
        } else {
            val err = PhotoNativeError.fromNative(code)
            val detail = getLastBackendUsed().takeIf { it.isNotBlank() }
            val msg = if (detail != null) {
                "Native photo engine error: ${err.name} ($detail)"
            } else {
                "Native photo engine error: ${err.name}"
            }
            Result.failure(
                PhotoProcessingException(
                    error = err,
                    message = msg,
                ),
            )
        }
    }

    /**
     * Loads the compiled SPIR-V compute shader (`assets/shaders/photo_post.comp.spv`)
     * into the native Vulkan post-processing dispatcher once per process.
     * Safely no-ops if the shader asset was not generated during the build.
     */
    fun loadPostShaderFromAssets(context: Context) {
        if (!isLoaded || shaderLoaded) return
        synchronized(this) {
            if (shaderLoaded) return
            val loaded = runCatching {
                context.assets.open("shaders/photo_post.comp.spv").use { it.readBytes() }
            }.getOrNull()
            if (loaded != null && loaded.isNotEmpty()) {
                runCatching { nativeSetPostShaderSpirv(loaded) }
            }
            shaderLoaded = true
        }
    }

    fun isVulkanPostReady(): Boolean =
        if (isLoaded) runCatching { nativeIsVulkanPostReady() }.getOrDefault(false) else false

    /**
     * Fast Stage-2 post-processing pass via Vulkan Compute (`photo_post.comp.spv`).
     * Returns failure cleanly when Vulkan loader or shader asset is unavailable so callers
     * fall back to the CPU C++20 AgX/OkLab pipeline seamlessly.
     */
    fun runPostProcessOnly(
        srcBitmap: Bitmap,
        dstBitmap: Bitmap,
        config: PhotoConfig,
        exposure: Float = 1.0f + config.hdrStrength * 0.18f,
    ): Result<Bitmap> {
        if (!isLoaded || !isVulkanPostReady()) {
            return Result.failure(
                PhotoProcessingException(
                    PhotoNativeError.RUNTIME_UNAVAILABLE,
                    "Vulkan compute shader dispatcher unavailable",
                ),
            )
        }
        val code = nativeRunPostProcessOnly(
            srcBitmap = srcBitmap,
            dstBitmap = dstBitmap,
            hdrStrength = config.hdrStrength,
            exposure = exposure,
            vibrance = config.vibrance,
            deband = config.deband,
            sharpness = config.sharpness,
            clarity = config.clarity,
            bloom = config.bloom,
        )
        return if (code == 0) {
            Result.success(dstBitmap)
        } else {
            Result.failure(
                PhotoProcessingException(
                    PhotoNativeError.fromNative(code),
                    "Vulkan post-process unavailable (code=$code)",
                ),
            )
        }
    }

    fun releaseVulkanPostCache() {
        if (isLoaded) {
            runCatching { nativeReleaseVulkanPostCache() }
        }
    }

    fun hasLibRawRuntime(): Boolean =
        if (isLoaded) runCatching { nativeHasLibRawRuntime() }.getOrDefault(false) else false

    fun readRawDimensions(rawPath: String): Pair<Int, Int>? {
        if (!isLoaded || rawPath.isBlank()) return null
        return runCatching {
            val arr = nativeReadRawDimensions(rawPath)
            if (arr.size >= 2 && arr[0] > 0 && arr[1] > 0) arr[0] to arr[1] else null
        }.getOrNull()
    }

    fun decodeRawToBitmap(rawPath: String, dstBitmap: Bitmap, useDht: Boolean = false): Result<Bitmap> {
        if (!isLoaded || !hasLibRawRuntime()) {
            return Result.failure(
                PhotoProcessingException(
                    PhotoNativeError.RUNTIME_UNAVAILABLE,
                    "LibRaw runtime is not compiled into this build",
                ),
            )
        }
        val code = nativeDecodeRawToBitmap(rawPath, dstBitmap, useDht)
        return if (code == 0) {
            Result.success(dstBitmap)
        } else {
            Result.failure(
                PhotoProcessingException(
                    PhotoNativeError.fromNative(code),
                    "LibRaw decode failed (code=$code)",
                ),
            )
        }
    }

    data class Txt2ImgAssetStatus(
        val hasBaseCheckpoint: Boolean = false,
        val hasLcmLora: Boolean = false,
        val hasCustomVae: Boolean = false,
    )

    data class Txt2ImgNativeResult(
        val bitmap: Bitmap,
        val resolvedSeed: Long,
        val backendUsed: String,
    )

    fun releaseSdContext() {
        if (isLoaded) {
            runCatching { nativeReleaseSdContext() }
        }
    }

    fun inspectTxt2ImgAssets(modelsRootDir: String): Txt2ImgAssetStatus {
        if (!isLoaded || modelsRootDir.isBlank()) return Txt2ImgAssetStatus()
        return runCatching {
            val arr = nativeInspectTxt2ImgAssets(modelsRootDir)
            Txt2ImgAssetStatus(
                hasBaseCheckpoint = arr.getOrNull(0) == true,
                hasLcmLora = arr.getOrNull(1) == true,
                hasCustomVae = arr.getOrNull(2) == true,
            )
        }.getOrDefault(Txt2ImgAssetStatus())
    }

    fun generateTextToImage(
        dstBitmap: Bitmap,
        genWidth: Int,
        genHeight: Int,
        steps: Int,
        cfgScale: Float,
        clipSkip: Int,
        samplerId: Int,
        seed: Long,
        useGpu: Boolean,
        lowMemoryMode: Boolean,
        enableHiResFix: Boolean,
        hiResDenoise: Float,
        useLcmLora: Boolean,
        lcmLoraWeight: Float,
        useCustomVae: Boolean,
        prompt: String,
        negativePrompt: String,
        modelsRootDir: String,
        requestHandle: Long = 0L,
        progressListener: NativeProgressListener? = null,
    ): Result<Txt2ImgNativeResult> {
        if (!isLoaded) {
            return Result.failure(
                PhotoProcessingException(
                    PhotoNativeError.RUNTIME_UNAVAILABLE,
                    "Native library nexo4k_native failed to load",
                ),
            )
        }
        val seedOut = LongArray(1) { seed }
        val code = nativeGenerateTextToImage(
            requestHandle = requestHandle,
            dstBitmap = dstBitmap,
            genWidth = genWidth,
            genHeight = genHeight,
            steps = steps,
            cfgScale = cfgScale,
            clipSkip = clipSkip,
            samplerId = samplerId,
            seed = seed,
            useGpu = useGpu,
            lowMemoryMode = lowMemoryMode,
            enableHiResFix = enableHiResFix,
            hiResDenoise = hiResDenoise,
            useLcmLora = useLcmLora,
            lcmLoraWeight = lcmLoraWeight,
            useCustomVae = useCustomVae,
            prompt = prompt,
            negativePrompt = negativePrompt,
            modelsRootDir = modelsRootDir,
            outSeedArray = seedOut,
            progressListener = progressListener,
        )
        return if (code == 0) {
            Result.success(
                Txt2ImgNativeResult(
                    bitmap = dstBitmap,
                    resolvedSeed = seedOut[0],
                    backendUsed = getLastBackendUsed().ifBlank { getSdBackendLabel() },
                ),
            )
        } else {
            val err = PhotoNativeError.fromNative(code)
            val detail = getLastBackendUsed().takeIf { it.isNotBlank() }
            val msg = if (detail != null) {
                "SD Txt2Img error: ${err.name} ($detail)"
            } else {
                "SD Txt2Img error: ${err.name}"
            }
            Result.failure(PhotoProcessingException(error = err, message = msg))
        }
    }
}
