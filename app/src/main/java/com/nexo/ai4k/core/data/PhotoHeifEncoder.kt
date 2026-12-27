package com.nexo.ai4k.core.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import java.io.File
import java.io.FileInputStream
import java.io.OutputStream
import kotlin.math.roundToInt

/**
 * Hardware-backed native HEIC/HEIF still image encoder using Android's
 * [MediaCodec] (`MIMETYPE_IMAGE_ANDROID_HEIC`) and [MediaMuxer.OutputFormat.MUXER_OUTPUT_HEIF].
 *
 * Requires Android 9 (API 28+) and a device HEIC encoder (e.g. Snapdragon 778G / Adreno 642L).
 * Zero external native libraries required.
 */
object PhotoHeifEncoder {

    fun isSupported(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        return runCatching {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            list.codecInfos.any { info ->
                info.isEncoder && info.supportedTypes.any { type ->
                    type.equals(MediaFormat.MIMETYPE_IMAGE_ANDROID_HEIC, ignoreCase = true)
                }
            }
        }.getOrDefault(false)
    }

    /**
     * Encodes [bitmap] into a real `.heic` container via a temporary cache file and copies the
     * resulting bytes into [out]. Returns failure cleanly if the encoder rejects the frame or
     * is unavailable on the device.
     */
    fun encodeToStream(
        context: Context,
        bitmap: Bitmap,
        quality: Int,
        out: OutputStream,
    ): Result<Unit> = runCatching {
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            "Native HEIC encoding requires Android 9 (API 28+)"
        }
        check(isSupported()) { "Device does not expose a native HEIC encoder" }

        // Hardware HEVC/HEIC encoders require even width and height.
        val encW = ((bitmap.width / 2) * 2).coerceAtLeast(2)
        val encH = ((bitmap.height / 2) * 2).coerceAtLeast(2)
        val q = quality.coerceIn(50, 100)
        // Approximate bitrate proportional to resolution & quality (0.12–0.55 bits/pixel)
        val bpp = 0.12f + ((q - 50) / 50f) * 0.43f
        val bitrate = (encW.toLong() * encH.toLong() * bpp).roundToInt()
            .coerceIn(500_000, 48_000_000)

        val srcDrawable = if (bitmap.config == Bitmap.Config.ARGB_8888) {
            bitmap
        } else {
            bitmap.copy(Bitmap.Config.ARGB_8888, false)
                ?: error("Cannot convert bitmap for HEIC encoding")
        }

        val tmpFile = File.createTempFile("nexo_heic_", ".heic", context.cacheDir)
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var inputSurface: android.view.Surface? = null
        var muxerStarted = false

        try {
            val format = MediaFormat.createVideoFormat(
                MediaFormat.MIMETYPE_IMAGE_ANDROID_HEIC,
                encW,
                encH,
            ).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setFloat(MediaFormat.KEY_FRAME_RATE, 1f)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 0)
                runCatching { setInteger(MediaFormat.KEY_QUALITY, q) }
            }

            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_IMAGE_ANDROID_HEIC)
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            inputSurface = encoder.createInputSurface()
            encoder.start()

            muxer = MediaMuxer(tmpFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_HEIF)
            var trackIndex = -1
            val bufferInfo = MediaCodec.BufferInfo()

            val canvas: Canvas = inputSurface.lockCanvas(null)
            try {
                canvas.drawBitmap(
                    srcDrawable,
                    Rect(0, 0, srcDrawable.width, srcDrawable.height),
                    Rect(0, 0, encW, encH),
                    Paint(Paint.FILTER_BITMAP_FLAG),
                )
            } finally {
                inputSurface.unlockCanvasAndPost(canvas)
            }
            encoder.signalEndOfInputStream()

            var eos = false
            var idleRetries = 0
            while (!eos && idleRetries < 200) {
                val outIdx = encoder.dequeueOutputBuffer(bufferInfo, 25_000L)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        check(!muxerStarted) { "HEIC encoder output format changed twice" }
                        trackIndex = muxer.addTrack(encoder.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    }
                    outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        idleRetries++
                    }
                    outIdx >= 0 -> {
                        idleRetries = 0
                        val encoded = encoder.getOutputBuffer(outIdx)
                        if (encoded != null &&
                            bufferInfo.size > 0 &&
                            (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 &&
                            muxerStarted
                        ) {
                            encoded.position(bufferInfo.offset)
                            encoded.limit(bufferInfo.offset + bufferInfo.size)
                            muxer.writeSampleData(trackIndex, encoded, bufferInfo)
                        }
                        encoder.releaseOutputBuffer(outIdx, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            eos = true
                        }
                    }
                }
            }

            check(muxerStarted && eos && tmpFile.exists() && tmpFile.length() > 0L) {
                "HEIC encoder produced no output"
            }

            if (muxerStarted) {
                muxer.stop()
                muxerStarted = false
            }
            muxer.release()
            muxer = null

            FileInputStream(tmpFile).use { input ->
                input.copyTo(out)
                out.flush()
            }
        } finally {
            runCatching { inputSurface?.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            if (muxerStarted) {
                runCatching { muxer?.stop() }
            }
            runCatching { muxer?.release() }
            runCatching { tmpFile.delete() }
            if (srcDrawable !== bitmap && !srcDrawable.isRecycled) {
                srcDrawable.recycle()
            }
        }
    }
}
