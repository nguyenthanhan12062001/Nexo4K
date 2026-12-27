package com.nexo.ai4k.core.engine.impl

import android.graphics.Bitmap
import com.nexo.ai4k.core.engine.api.PhotoNativeError
import com.nexo.ai4k.core.engine.api.PhotoProcessingException

/**
 * Thin JNI gateway to C++20 video frame routines inside libnexo4k_native.so:
 *  - parallel Deband + HDR ACES Filmic + AMD FidelityFX CAS sharpen
 *  - bidirectional 8×8 block-matching temporal frame interpolation
 *  - BT.601 studio-swing RGBA_8888 → YUV420 (NV12 / I420) conversion
 */
object NativeVideoBridge {

    private val isLoaded: Boolean get() = NativePhotoBridge.isLoaded

    private external fun nativeEnhanceVideoFrame(
        srcBitmap: Bitmap,
        dstBitmap: Bitmap,
        sharpenAndDeband: Boolean,
        hdrBoost: Boolean,
        sharpenStrength: Float,
        hdrStrength: Float,
        debandStrength: Float,
    ): Int

    private external fun nativeInterpolateVideoFrame(
        prevBitmap: Bitmap,
        currBitmap: Bitmap,
        dstBitmap: Bitmap,
        alpha: Float,
    ): Int

    private external fun nativeHasRifeRuntime(): Boolean

    private external fun nativeInterpolateVideoFrameEx(
        prevBitmap: Bitmap,
        currBitmap: Bitmap,
        dstBitmap: Bitmap,
        alpha: Float,
        modelsRootDir: String,
        useGpu: Boolean,
    ): Int

    private external fun nativeConvertBitmapToYuv420(
        srcBitmap: Bitmap,
        yuvOut: ByteArray,
        semiPlanar: Boolean,
    ): Int

    fun hasRifeRuntime(): Boolean =
        if (isLoaded) runCatching { nativeHasRifeRuntime() }.getOrDefault(false) else false

    fun enhanceFrame(
        srcBitmap: Bitmap,
        dstBitmap: Bitmap,
        sharpenAndDeband: Boolean,
        hdrBoost: Boolean,
        sharpenStrength: Float = 0.62f,
        hdrStrength: Float = 0.52f,
        debandStrength: Float = 0.35f,
    ): Result<Bitmap> {
        if (!isLoaded) {
            return Result.failure(
                PhotoProcessingException(
                    PhotoNativeError.INTERNAL_ERROR,
                    "Native library nexo4k_native failed to load",
                ),
            )
        }
        val code = nativeEnhanceVideoFrame(
            srcBitmap = srcBitmap,
            dstBitmap = dstBitmap,
            sharpenAndDeband = sharpenAndDeband,
            hdrBoost = hdrBoost,
            sharpenStrength = sharpenStrength,
            hdrStrength = hdrStrength,
            debandStrength = debandStrength,
        )
        return if (code == 0) {
            Result.success(dstBitmap)
        } else {
            val err = PhotoNativeError.fromNative(code)
            Result.failure(
                PhotoProcessingException(err, "Native video enhance error: ${err.name}"),
            )
        }
    }

    fun interpolateFrame(
        prevBitmap: Bitmap,
        currBitmap: Bitmap,
        dstBitmap: Bitmap,
        alpha: Float = 0.5f,
    ): Result<Bitmap> {
        if (!isLoaded) {
            return Result.failure(
                PhotoProcessingException(
                    PhotoNativeError.INTERNAL_ERROR,
                    "Native library nexo4k_native failed to load",
                ),
            )
        }
        val code = nativeInterpolateVideoFrame(
            prevBitmap = prevBitmap,
            currBitmap = currBitmap,
            dstBitmap = dstBitmap,
            alpha = alpha,
        )
        return if (code == 0) {
            Result.success(dstBitmap)
        } else {
            val err = PhotoNativeError.fromNative(code)
            Result.failure(
                PhotoProcessingException(err, "Native video interpolate error: ${err.name}"),
            )
        }
    }

    fun interpolateFrameEx(
        prevBitmap: Bitmap,
        currBitmap: Bitmap,
        dstBitmap: Bitmap,
        alpha: Float = 0.5f,
        modelsRootDir: String = "",
        useGpu: Boolean = true,
    ): Result<Bitmap> {
        if (!isLoaded) {
            return Result.failure(
                PhotoProcessingException(
                    PhotoNativeError.INTERNAL_ERROR,
                    "Native library nexo4k_native failed to load",
                ),
            )
        }
        val code = runCatching {
            nativeInterpolateVideoFrameEx(
                prevBitmap = prevBitmap,
                currBitmap = currBitmap,
                dstBitmap = dstBitmap,
                alpha = alpha,
                modelsRootDir = modelsRootDir,
                useGpu = useGpu,
            )
        }.getOrElse {
            nativeInterpolateVideoFrame(prevBitmap, currBitmap, dstBitmap, alpha)
        }
        return if (code == 0) {
            Result.success(dstBitmap)
        } else {
            val err = PhotoNativeError.fromNative(code)
            Result.failure(
                PhotoProcessingException(err, "Native video interpolate error: ${err.name}"),
            )
        }
    }

    fun convertRgbaToYuv420(
        srcBitmap: Bitmap,
        yuvOut: ByteArray,
        semiPlanar: Boolean,
    ): Result<Unit> {
        if (!isLoaded) {
            return Result.failure(
                PhotoProcessingException(
                    PhotoNativeError.INTERNAL_ERROR,
                    "Native library nexo4k_native failed to load",
                ),
            )
        }
        val code = nativeConvertBitmapToYuv420(
            srcBitmap = srcBitmap,
            yuvOut = yuvOut,
            semiPlanar = semiPlanar,
        )
        return if (code == 0) {
            Result.success(Unit)
        } else {
            val err = PhotoNativeError.fromNative(code)
            Result.failure(
                PhotoProcessingException(err, "Native RGBA->YUV420 error: ${err.name}"),
            )
        }
    }
}
