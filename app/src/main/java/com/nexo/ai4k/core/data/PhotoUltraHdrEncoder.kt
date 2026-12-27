package com.nexo.ai4k.core.data

import android.graphics.Bitmap
import android.graphics.Gainmap
import android.os.Build
import android.util.Half
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Native Android 14+ (API 34+) ISO 21496-1 / MPF Ultra HDR JPEG encoder using [android.graphics.Gainmap].
 *
 * - When given an [Bitmap.Config.RGBA_F16] bitmap with true linear headroom (`> 1.0`), extracts
 *   actual HDR peak luminance into the 1/4-resolution Gainmap (`ratioMax = 4.0`) and encodes the
 *   clamped SDR base alongside it.
 * - When given an [Bitmap.Config.ARGB_8888] bitmap, computes a highlight-recovery Gainmap
 *   (`ratioMax = 2.5`) targeting specular highlights above 0.68 luma while leaving skin tones and
 *   shadows intact.
 * - On API < 34, gracefully writes a standard high-quality JPEG.
 */
object PhotoUltraHdrEncoder {

    fun isSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    fun encode(
        bitmap: Bitmap,
        quality: Int,
        out: OutputStream,
    ) {
        val q = quality.coerceIn(50, 100)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val sdr = ensureArgb8888Mutable(bitmap)
            try {
                check(sdr.compress(Bitmap.CompressFormat.JPEG, q, out)) { "JPEG compress failed" }
            } finally {
                if (sdr !== bitmap && !sdr.isRecycled) sdr.recycle()
            }
            return
        }

        val w = bitmap.width
        val h = bitmap.height
        val gmW = (w / 4).coerceAtLeast(16)
        val gmH = (h / 4).coerceAtLeast(16)

        val isF16 = bitmap.config == Bitmap.Config.RGBA_F16
        val sdrBase: Bitmap
        val gainmapBmp: Bitmap
        val ratioMax: Float

        if (isF16) {
            val extracted = extractSdrAndGainmapFromF16(bitmap, gmW, gmH)
            sdrBase = extracted.first
            gainmapBmp = extracted.second
            ratioMax = 4.0f
        } else {
            sdrBase = ensureArgb8888Mutable(bitmap)
            gainmapBmp = buildHighlightGainmapFromArgb(sdrBase, gmW, gmH)
            ratioMax = 2.5f
        }

        try {
            val gainmap = Gainmap(gainmapBmp).apply {
                setRatioMin(1.0f, 1.0f, 1.0f)
                setRatioMax(ratioMax, ratioMax, ratioMax)
                setGamma(1.0f, 1.0f, 1.0f)
                setEpsilonSdr(0.0f, 0.0f, 0.0f)
                setEpsilonHdr(0.0f, 0.0f, 0.0f)
                setMinDisplayRatioForHdrTransition(1.0f)
                setDisplayRatioForFullHdr(ratioMax)
            }
            sdrBase.setGainmap(gainmap)
            check(sdrBase.compress(Bitmap.CompressFormat.JPEG, q, out)) {
                "Ultra HDR JPEG compress failed"
            }
        } finally {
            if (!gainmapBmp.isRecycled) gainmapBmp.recycle()
            if (sdrBase !== bitmap && !sdrBase.isRecycled) sdrBase.recycle()
        }
    }

    private fun extractSdrAndGainmapFromF16(
        src: Bitmap,
        gmW: Int,
        gmH: Int,
    ): Pair<Bitmap, Bitmap> {
        val w = src.width
        val h = src.height
        val buf = ByteBuffer.allocateDirect(w * h * 8).order(ByteOrder.LITTLE_ENDIAN)
        src.copyPixelsToBuffer(buf)
        buf.rewind()

        val sdrPixels = IntArray(w * h)
        val gmAccum = FloatArray(gmW * gmH)
        val gmCounts = IntArray(gmW * gmH)
        val invLog4 = 1.0f / ln(4.0f)

        val sx = gmW.toFloat() / w.toFloat()
        val sy = gmH.toFloat() / h.toFloat()

        for (y in 0 until h) {
            val gy = (y * sy).toInt().coerceIn(0, gmH - 1)
            val rowOff = y * w
            for (x in 0 until w) {
                val r = Half.toFloat(buf.short).coerceAtLeast(0f)
                val g = Half.toFloat(buf.short).coerceAtLeast(0f)
                val b = Half.toFloat(buf.short).coerceAtLeast(0f)
                val a = Half.toFloat(buf.short).coerceIn(0f, 1f)

                val sr = (r.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
                val sg = (g.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
                val sb = (b.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
                val sa = (a * 255f).roundToInt().coerceIn(0, 255)
                sdrPixels[rowOff + x] = (sa shl 24) or (sr shl 16) or (sg shl 8) or sb

                val peak = max(r, max(g, b))
                val gainNorm = if (peak > 1.0f) {
                    (ln(peak.coerceAtMost(4.0f)) * invLog4).coerceIn(0f, 1f)
                } else {
                    0f
                }
                val gx = (x * sx).toInt().coerceIn(0, gmW - 1)
                val gi = gy * gmW + gx
                gmAccum[gi] += gainNorm
                gmCounts[gi]++
            }
        }

        val sdrBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        sdrBmp.setPixels(sdrPixels, 0, w, 0, 0, w, h)

        val gmPixels = IntArray(gmW * gmH)
        for (i in gmPixels.indices) {
            val c = gmCounts[i]
            val v = if (c > 0) ((gmAccum[i] / c) * 255f).roundToInt().coerceIn(0, 255) else 0
            gmPixels[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        val gmBmp = Bitmap.createBitmap(gmPixels, gmW, gmH, Bitmap.Config.ARGB_8888)
        return sdrBmp to gmBmp
    }

    private fun buildHighlightGainmapFromArgb(src: Bitmap, gmW: Int, gmH: Int): Bitmap {
        val scaled = Bitmap.createScaledBitmap(src, gmW, gmH, true)
        val px = IntArray(gmW * gmH)
        scaled.getPixels(px, 0, gmW, 0, 0, gmW, gmH)
        if (scaled !== src) scaled.recycle()

        for (i in px.indices) {
            val c = px[i]
            val r = ((c ushr 16) and 0xFF) / 255f
            val g = ((c ushr 8) and 0xFF) / 255f
            val b = (c and 0xFF) / 255f
            val luma = 0.2126f * r + 0.7152f * g + 0.0722f * b
            val t = ((luma - 0.68f) / 0.32f).coerceIn(0f, 1f)
            val lift = t.toDouble().pow(1.6).toFloat()
            val v = (lift * 255f).roundToInt().coerceIn(0, 255)
            px[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        return Bitmap.createBitmap(px, gmW, gmH, Bitmap.Config.ARGB_8888)
    }

    private fun ensureArgb8888Mutable(src: Bitmap): Bitmap =
        if (src.config == Bitmap.Config.ARGB_8888 && src.isMutable) {
            src
        } else {
            src.copy(Bitmap.Config.ARGB_8888, true)
                ?: error("Cannot create mutable ARGB_8888 bitmap for JPEG encoding")
        }
}
