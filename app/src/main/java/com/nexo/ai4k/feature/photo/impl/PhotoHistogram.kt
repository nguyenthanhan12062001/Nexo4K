package com.nexo.ai4k.feature.photo.impl

import android.graphics.Bitmap
import kotlin.math.max

data class PhotoHistogramData(
    val red: FloatArray = FloatArray(64),
    val green: FloatArray = FloatArray(64),
    val blue: FloatArray = FloatArray(64),
    val luma: FloatArray = FloatArray(64),
    val shadowClipPercent: Float = 0f,
    val highlightClipPercent: Float = 0f,
) {
    val isEmpty: Boolean
        get() = luma.all { it <= 0f }
}

/**
 * Computes a normalized 64-bin RGB + Luma histogram and clipping percentages
 * directly from the active preview Bitmap (real pixel statistics, zero mock data).
 */
fun computePhotoHistogram(bitmap: Bitmap?): PhotoHistogramData {
    if (bitmap == null || bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
        return PhotoHistogramData()
    }
    val bins = 64
    val rCount = IntArray(bins)
    val gCount = IntArray(bins)
    val bCount = IntArray(bins)
    val lCount = IntArray(bins)

    val w = bitmap.width
    val h = bitmap.height
    val step = max(1, max(w, h) / 240)
    val rowPixels = IntArray(w)
    var total = 0
    var shadowClip = 0
    var highlightClip = 0

    var y = 0
    while (y < h) {
        bitmap.getPixels(rowPixels, 0, w, 0, y, w, 1)
        var x = 0
        while (x < w) {
            val px = rowPixels[x]
            val r = (px shr 16) and 0xFF
            val g = (px shr 8) and 0xFF
            val b = px and 0xFF
            val luma = ((77 * r + 150 * g + 29 * b) shr 8).coerceIn(0, 255)
            rCount[r shr 2]++
            gCount[g shr 2]++
            bCount[b shr 2]++
            lCount[luma shr 2]++
            if (luma <= 4) shadowClip++
            if (luma >= 251) highlightClip++
            total++
            x += step
        }
        y += step
    }

    if (total == 0) return PhotoHistogramData()
    val maxBin = max(
        1,
        max(
            max(rCount.maxOrNull() ?: 1, gCount.maxOrNull() ?: 1),
            max(bCount.maxOrNull() ?: 1, lCount.maxOrNull() ?: 1),
        ),
    ).toFloat()

    return PhotoHistogramData(
        red = FloatArray(bins) { rCount[it] / maxBin },
        green = FloatArray(bins) { gCount[it] / maxBin },
        blue = FloatArray(bins) { bCount[it] / maxBin },
        luma = FloatArray(bins) { lCount[it] / maxBin },
        shadowClipPercent = (shadowClip * 100f) / total,
        highlightClipPercent = (highlightClip * 100f) / total,
    )
}

/**
 * Generates a lightweight ARGB_8888 clipping overlay mask (<= 240px long edge) directly from
 * the real enhanced preview pixels: blue highlights shadow crush (luma <= 4),
 * red highlights blown-out highlights (luma >= 251).
 */
fun buildZebraOverlayBitmap(src: Bitmap?): Bitmap? {
    if (src == null || src.isRecycled || src.width <= 0 || src.height <= 0) return null
    val longest = max(src.width, src.height)
    val scale = if (longest > 240) 240f / longest.toFloat() else 1f
    val mw = (src.width * scale).toInt().coerceAtLeast(1)
    val mh = (src.height * scale).toInt().coerceAtLeast(1)
    val scaled = if (mw != src.width || mh != src.height) {
        Bitmap.createScaledBitmap(src, mw, mh, true)
    } else {
        src
    }
    val px = IntArray(mw * mh)
    scaled.getPixels(px, 0, mw, 0, 0, mw, mh)
    if (scaled !== src && !scaled.isRecycled) scaled.recycle()

    val mask = IntArray(mw * mh)
    val shadowColor = 0xAA3B82F6.toInt()
    val highlightColor = 0xAAEF4444.toInt()
    var anyClipped = false
    for (i in px.indices) {
        val c = px[i]
        val r = (c shr 16) and 0xFF
        val g = (c shr 8) and 0xFF
        val b = c and 0xFF
        val luma = (77 * r + 150 * g + 29 * b) shr 8
        when {
            luma <= 4 -> {
                mask[i] = shadowColor
                anyClipped = true
            }
            luma >= 251 -> {
                mask[i] = highlightColor
                anyClipped = true
            }
            else -> mask[i] = 0
        }
    }
    if (!anyClipped) return null
    return Bitmap.createBitmap(mask, mw, mh, Bitmap.Config.ARGB_8888)
}
