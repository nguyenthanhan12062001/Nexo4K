package com.nexo.ai4k.core.data

import android.graphics.Bitmap
import android.os.Build
import android.util.Half
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Pure Kotlin/Java lossless 16-bit RGB encoders (no external native codec dependencies).
 *
 * - [encodePng16]: Spec-compliant 16-bit Truecolor RGB PNG (IHDR bitDepth=16, colorType=2)
 *   with CRC-32 verified chunks, optional Display P3 cHRM/gAMA or sRGB intent metadata,
 *   and row-by-row zlib streaming into 64 KB IDAT chunks to keep Java heap overhead tiny.
 * - [encodeTiff16]: Spec-compliant Little-Endian TIFF 6.0 uncompressed 16-bit RGB (`II`, magic 42)
 *   written row-by-row with ascending-tag IFD entries.
 *
 * Supports both [Bitmap.Config.ARGB_8888] (exact 8->16 promotion `v * 257`) and
 * API 26+ [Bitmap.Config.RGBA_F16] (IEEE-754 half-float -> unsigned 16-bit `[0..65535]`).
 */
object Photo16BitEncoder {

    private val PNG_SIGNATURE = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
    )

    private const val IDAT_CHUNK_SIZE = 64 * 1024

    fun encodePng16(
        bitmap: Bitmap,
        out: OutputStream,
        displayP3: Boolean = false,
    ) {
        val width = bitmap.width
        val height = bitmap.height
        require(width > 0 && height > 0) { "Invalid bitmap dimensions for 16-bit PNG" }

        val bos = BufferedOutputStream(out, IDAT_CHUNK_SIZE)
        bos.write(PNG_SIGNATURE)

        // IHDR (13 bytes)
        val ihdr = ByteArrayOutputStream(13).apply {
            writeIntBE(width)
            writeIntBE(height)
            write(16) // bit depth: 16 bits per channel
            write(2)  // color type: truecolor RGB
            write(0)  // compression: deflate
            write(0)  // filter method: adaptive
            write(0)  // interlace: none
        }.toByteArray()
        writePngChunk(bos, "IHDR", ihdr)

        // Color metadata chunk(s)
        if (displayP3) {
            writePngChunk(bos, "gAMA", intBEBytes(45455)) // 1 / 2.2
            // Display P3 chromaticity (D65 white, scaled by 100000)
            val chrm = ByteArrayOutputStream(32).apply {
                writeIntBE(31270); writeIntBE(32900) // White
                writeIntBE(68000); writeIntBE(32000) // Red
                writeIntBE(26500); writeIntBE(69000) // Green
                writeIntBE(15000); writeIntBE(6000)  // Blue
            }.toByteArray()
            writePngChunk(bos, "cHRM", chrm)
        } else {
            writePngChunk(bos, "sRGB", byteArrayOf(0)) // Perceptual intent
            writePngChunk(bos, "gAMA", intBEBytes(45455))
        }

        // Streamed IDAT chunks
        val idatSink = PngIdatChunkStream(bos, IDAT_CHUNK_SIZE)
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION)
        try {
            DeflaterOutputStream(idatSink, deflater, IDAT_CHUNK_SIZE).use { zos ->
                val rowBytes = ByteArray(1 + width * 6)
                rowBytes[0] = 0 // Filter type: None
                forEachRgb16Row(bitmap) { _, row16 ->
                    var o = 1
                    for (i in 0 until width * 3) {
                        val v = row16[i]
                        rowBytes[o++] = ((v ushr 8) and 0xFF).toByte()
                        rowBytes[o++] = (v and 0xFF).toByte()
                    }
                    zos.write(rowBytes)
                }
                zos.finish()
            }
            idatSink.flushChunk()
        } finally {
            deflater.end()
        }

        writePngChunk(bos, "IEND", ByteArray(0))
        bos.flush()
    }

    fun encodeTiff16(
        bitmap: Bitmap,
        out: OutputStream,
    ) {
        val width = bitmap.width
        val height = bitmap.height
        require(width > 0 && height > 0) { "Invalid bitmap dimensions for 16-bit TIFF" }

        val stripBytesLong = width.toLong() * height.toLong() * 6L
        require(stripBytesLong in 1L..0xFFFF_FFFFL) {
            "Image too large for classic 32-bit TIFF container"
        }

        val bos = BufferedOutputStream(out, IDAT_CHUNK_SIZE)

        // Header (8 bytes, little-endian "II", version 42, IFD0 at offset 8)
        bos.write(byteArrayOf('I'.code.toByte(), 'I'.code.toByte()))
        writeShortLE(bos, 42)
        writeIntLE(bos, 8)

        val ifdCount = 10
        val bitsPerSampleOffset = 8 + 2 + (ifdCount * 12) + 4 // 134
        val pixelDataOffset = bitsPerSampleOffset + 6         // 140

        // IFD0 entries strictly sorted by ascending tag ID (TIFF 6.0 requirement)
        writeShortLE(bos, ifdCount)
        writeIfdEntry(bos, tag = 256, type = 4, count = 1, value = width)               // ImageWidth (LONG)
        writeIfdEntry(bos, tag = 257, type = 4, count = 1, value = height)              // ImageLength (LONG)
        writeIfdEntry(bos, tag = 258, type = 3, count = 3, value = bitsPerSampleOffset) // BitsPerSample (SHORT[3])
        writeIfdEntry(bos, tag = 259, type = 3, count = 1, value = 1)                   // Compression: None
        writeIfdEntry(bos, tag = 262, type = 3, count = 1, value = 2)                   // Photometric: RGB
        writeIfdEntry(bos, tag = 273, type = 4, count = 1, value = pixelDataOffset)     // StripOffsets
        writeIfdEntry(bos, tag = 274, type = 3, count = 1, value = 1)                   // Orientation: Normal
        writeIfdEntry(bos, tag = 277, type = 3, count = 1, value = 3)                   // SamplesPerPixel: 3
        writeIfdEntry(bos, tag = 278, type = 4, count = 1, value = height)              // RowsPerStrip
        writeIfdEntry(bos, tag = 279, type = 4, count = 1, value = stripBytesLong.toInt()) // StripByteCounts
        writeIntLE(bos, 0) // Next IFD offset = 0

        // BitsPerSample[3] = {16, 16, 16} at offset 134
        writeShortLE(bos, 16)
        writeShortLE(bos, 16)
        writeShortLE(bos, 16)

        // Pixel data row-by-row (little-endian 16-bit R, G, B)
        val rowBytes = ByteArray(width * 6)
        forEachRgb16Row(bitmap) { _, row16 ->
            var o = 0
            for (i in 0 until width * 3) {
                val v = row16[i]
                rowBytes[o++] = (v and 0xFF).toByte()
                rowBytes[o++] = ((v ushr 8) and 0xFF).toByte()
            }
            bos.write(rowBytes)
        }
        bos.flush()
    }

    /**
     * Extracts one RGB16 row at a time (`0..65535` stored in [IntArray] of size `width * 3`).
     */
    private fun forEachRgb16Row(bitmap: Bitmap, consumer: (y: Int, row16: IntArray) -> Unit) {
        val width = bitmap.width
        val height = bitmap.height
        val row16 = IntArray(width * 3)

        val isF16Config = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            bitmap.config == Bitmap.Config.RGBA_F16
        val f16ByteCount = width.toLong() * height.toLong() * 8L
        val rt = Runtime.getRuntime()
        val availHeap = rt.maxMemory() - (rt.totalMemory() - rt.freeMemory())
        val canReadF16 = isF16Config && f16ByteCount > 0L && f16ByteCount < (availHeap / 2L)

        if (canReadF16 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val isLinear = runCatching {
                val cs = bitmap.colorSpace
                cs != null && cs.name.contains("Linear", ignoreCase = true)
            }.getOrDefault(false)
            val buf = runCatching {
                ByteBuffer.allocateDirect(f16ByteCount.toInt()).order(ByteOrder.LITTLE_ENDIAN)
            }.getOrNull()
            if (buf != null) {
                bitmap.copyPixelsToBuffer(buf)
                buf.rewind()
                for (y in 0 until height) {
                    var idx = 0
                    for (x in 0 until width) {
                        val r = Half.toFloat(buf.short)
                        val g = Half.toFloat(buf.short)
                        val b = Half.toFloat(buf.short)
                        buf.short // skip alpha
                        row16[idx++] = floatToU16(if (isLinear) linearToSrgb(r) else r)
                        row16[idx++] = floatToU16(if (isLinear) linearToSrgb(g) else g)
                        row16[idx++] = floatToU16(if (isLinear) linearToSrgb(b) else b)
                    }
                    consumer(y, row16)
                }
                return
            }
        }

        // Convert to ARGB_8888 if needed (e.g. hardware or RGB_565 bitmaps), recycling only our temporary copy.
        val readable = if (bitmap.config == Bitmap.Config.ARGB_8888) {
            bitmap
        } else {
            bitmap.copy(Bitmap.Config.ARGB_8888, false)
                ?: error("Cannot convert bitmap to ARGB_8888 for 16-bit encoding")
        }
        try {
            val rowArgb = IntArray(width)
            for (y in 0 until height) {
                readable.getPixels(rowArgb, 0, width, 0, y, width, 1)
                var idx = 0
                for (x in 0 until width) {
                    val px = rowArgb[x]
                    // Exact 8->16 promotion: 255 * 257 = 65535
                    row16[idx++] = ((px ushr 16) and 0xFF) * 257
                    row16[idx++] = ((px ushr 8) and 0xFF) * 257
                    row16[idx++] = (px and 0xFF) * 257
                }
                consumer(y, row16)
            }
        } finally {
            if (readable !== bitmap && !readable.isRecycled) {
                readable.recycle()
            }
        }
    }

    private fun floatToU16(v: Float): Int =
        (v.coerceIn(0f, 1f) * 65535f).roundToInt().coerceIn(0, 65535)

    private fun linearToSrgb(c: Float): Float {
        val x = c.coerceIn(0f, 1f)
        return if (x <= 0.0031308f) {
            x * 12.92f
        } else {
            (1.055f * x.toDouble().pow(1.0 / 2.4) - 0.055).toFloat().coerceIn(0f, 1f)
        }
    }

    private class PngIdatChunkStream(
        private val target: OutputStream,
        chunkCapacity: Int,
    ) : OutputStream() {
        private val buffer = ByteArray(chunkCapacity)
        private var pos = 0

        override fun write(b: Int) {
            buffer[pos++] = b.toByte()
            if (pos == buffer.size) flushChunk()
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            var remaining = len
            var offset = off
            while (remaining > 0) {
                val space = buffer.size - pos
                val toCopy = if (remaining < space) remaining else space
                System.arraycopy(b, offset, buffer, pos, toCopy)
                pos += toCopy
                offset += toCopy
                remaining -= toCopy
                if (pos == buffer.size) flushChunk()
            }
        }

        fun flushChunk() {
            if (pos == 0) return
            writePngChunk(target, "IDAT", buffer, pos)
            pos = 0
        }
    }

    private fun writePngChunk(out: OutputStream, type: String, data: ByteArray, length: Int = data.size) {
        val typeBytes = type.toByteArray(Charsets.US_ASCII)
        val crc = CRC32().apply {
            update(typeBytes)
            if (length > 0) update(data, 0, length)
        }
        writeIntBE(out, length)
        out.write(typeBytes)
        if (length > 0) out.write(data, 0, length)
        writeIntBE(out, crc.value.toInt())
    }

    private fun writeIfdEntry(out: OutputStream, tag: Int, type: Int, count: Int, value: Int) {
        writeShortLE(out, tag)
        writeShortLE(out, type)
        writeIntLE(out, count)
        if (type == 3 && count == 1) {
            // Single SHORT is left-justified in the 4-byte value field in TIFF 6.0 LE.
            writeShortLE(out, value)
            writeShortLE(out, 0)
        } else {
            writeIntLE(out, value)
        }
    }

    private fun writeIntBE(out: OutputStream, v: Int) {
        out.write((v ushr 24) and 0xFF)
        out.write((v ushr 16) and 0xFF)
        out.write((v ushr 8) and 0xFF)
        out.write(v and 0xFF)
    }

    private fun intBEBytes(v: Int): ByteArray = byteArrayOf(
        ((v ushr 24) and 0xFF).toByte(),
        ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(),
        (v and 0xFF).toByte(),
    )

    private fun writeShortLE(out: OutputStream, v: Int) {
        out.write(v and 0xFF)
        out.write((v ushr 8) and 0xFF)
    }

    private fun writeIntLE(out: OutputStream, v: Int) {
        out.write(v and 0xFF)
        out.write((v ushr 8) and 0xFF)
        out.write((v ushr 16) and 0xFF)
        out.write((v ushr 24) and 0xFF)
    }

    private fun ByteArrayOutputStream.writeIntBE(v: Int) = writeIntBE(this, v)
}
