package com.nexo.ai4k.core.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.nexo.ai4k.core.engine.impl.NativePhotoBridge
import com.nexo.ai4k.core.model.ExportFormat
import com.nexo.ai4k.core.model.ExportResolution
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Handles safe EXIF-aware Bitmap decoding, app-internal source/result caching,
 * and zero-permission MediaStore gallery export.
 */
object PhotoMediaHelper {

    /**
     * Copies a picked content:// URI into app-private storage so the photo remains
     * readable across restarts without needing persistable URI grants or broad storage permissions.
     * Validates that the copied file is non-empty and decodable (falling back to ImageDecoder
     * conversion on API 28+ for formats like HEIC/AVIF or virtual picker streams).
     */
    fun importPhotoToAppStorage(context: Context, sourceUri: Uri, projectId: String): Result<String> =
        runCatching {
            val dir = File(context.filesDir, "sources").apply { mkdirs() }
            val safeId = projectId.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "photo" }
            val stamp = System.currentTimeMillis()
            val tmpFile = File(dir, "${safeId}_${stamp}.tmp")

            try {
                val input = openInputStreamCompat(context, sourceUri)
                if (input != null) {
                    input.use { src ->
                        FileOutputStream(tmpFile).use { dst ->
                            src.copyTo(dst)
                            dst.flush()
                        }
                    }
                }

                if (tmpFile.exists() && tmpFile.length() > 0L) {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(tmpFile.absolutePath, bounds)
                    if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                        val ext = extensionForMime(bounds.outMimeType)
                        val dest = File(dir, "${safeId}_${stamp}.$ext")
                        if (!tmpFile.renameTo(dest)) {
                            tmpFile.copyTo(dest, overwrite = true)
                            tmpFile.delete()
                        }
                        check(dest.exists() && dest.length() > 0L) { "Imported photo file is empty" }
                        return@runCatching Uri.fromFile(dest).toString()
                    }
                    // Preserve camera RAW files when LibRaw is compiled into the native library.
                    val rawExt = detectRawExtension(context, sourceUri)
                    if (rawExt != null && NativePhotoBridge.hasLibRawRuntime()) {
                        val dest = File(dir, "${safeId}_${stamp}.$rawExt")
                        if (!tmpFile.renameTo(dest)) {
                            tmpFile.copyTo(dest, overwrite = true)
                            tmpFile.delete()
                        }
                        if (NativePhotoBridge.readRawDimensions(dest.absolutePath) != null) {
                            return@runCatching Uri.fromFile(dest).toString()
                        }
                    }
                }

                // Fallback for exotic formats (e.g. HEIC/AVIF/virtual content streams) on API 28+
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    val decoded = decodeViaImageDecoder(
                        context = context,
                        file = tmpFile.takeIf { it.exists() && it.length() > 0L },
                        uri = sourceUri,
                    )
                    if (decoded != null) {
                        val dest = File(dir, "${safeId}_${stamp}.jpg")
                        try {
                            FileOutputStream(dest).use { out ->
                                check(decoded.compress(Bitmap.CompressFormat.JPEG, 96, out)) {
                                    "Failed to encode imported photo"
                                }
                                out.flush()
                            }
                        } finally {
                            if (!decoded.isRecycled) decoded.recycle()
                        }
                        tmpFile.delete()
                        check(dest.exists() && dest.length() > 0L) { "Imported photo file is empty" }
                        return@runCatching Uri.fromFile(dest).toString()
                    }
                }

                error("Cannot decode selected image file")
            } catch (t: Throwable) {
                runCatching { tmpFile.delete() }
                throw t
            }
        }

    fun decodeOrientedBitmap(
        context: Context,
        uriString: String?,
        maxLongEdge: Int,
    ): Result<Bitmap> = runCatching {
        require(!uriString.isNullOrBlank() && !uriString.startsWith("drawable://")) {
            "No source photo selected"
        }

        val localFile = resolveLocalFile(uriString)
        val uri = Uri.parse(uriString)
        val rawBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }

        val openedBounds = openStream(context, uriString)?.use {
            BitmapFactory.decodeStream(it, null, rawBounds)
            true
        } ?: false

        var srcW = rawBounds.outWidth
        var srcH = rawBounds.outHeight

        if (!openedBounds || srcW <= 0 || srcH <= 0) {
            if (localFile != null && isRawFile(localFile) && NativePhotoBridge.hasLibRawRuntime()) {
                val rawDims = NativePhotoBridge.readRawDimensions(localFile.absolutePath)
                if (rawDims != null) {
                    val (rw, rh) = rawDims
                    val longest = max(rw, rh).coerceAtLeast(1)
                    val scale = if (longest > maxLongEdge) maxLongEdge.toFloat() / longest.toFloat() else 1f
                    val targetW = (rw * scale).roundToInt().coerceAtLeast(1)
                    val targetH = (rh * scale).roundToInt().coerceAtLeast(1)
                    val cfg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                        targetW.toLong() * targetH.toLong() <= 16_000_000L
                    ) {
                        Bitmap.Config.RGBA_F16
                    } else {
                        Bitmap.Config.ARGB_8888
                    }
                    val rawBmp = Bitmap.createBitmap(targetW, targetH, cfg)
                    val decodedRaw = NativePhotoBridge.decodeRawToBitmap(
                        rawPath = localFile.absolutePath,
                        dstBitmap = rawBmp,
                        useDht = true,
                    )
                    if (decodedRaw.isSuccess) {
                        return@runCatching rawBmp
                    }
                    if (!rawBmp.isRecycled) rawBmp.recycle()
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val fallback = decodeViaImageDecoder(context, localFile, uri)
                if (fallback != null) {
                    return@runCatching scaleIfNeeded(fallback, maxLongEdge)
                }
            }
            if (!openedBounds) {
                error("Unable to open image bounds stream")
            }
            error("Invalid image dimensions")
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = computeInSampleSize(srcW, srcH, maxLongEdge)
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inMutable = false
        }

        val decoded = openStream(context, uriString)?.use {
            BitmapFactory.decodeStream(it, null, decodeOpts)
        } ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            decodeViaImageDecoder(context, localFile, uri)
        } else {
            null
        } ?: error("Failed to decode bitmap")

        val rotationDeg = openStream(context, uriString)?.use { readExifRotation(it) } ?: 0

        val argb = if (decoded.config != Bitmap.Config.ARGB_8888) {
            decoded.copy(Bitmap.Config.ARGB_8888, false).also {
                if (it !== decoded) decoded.recycle()
            }
        } else {
            decoded
        }

        val oriented = if (rotationDeg != 0) {
            val matrix = Matrix().apply { postRotate(rotationDeg.toFloat()) }
            Bitmap.createBitmap(argb, 0, 0, argb.width, argb.height, matrix, true).also {
                if (it !== argb) argb.recycle()
            }
        } else {
            argb
        }

        scaleIfNeeded(oriented, maxLongEdge)
    }

    /**
     * Memory-budgeted maximum input decode long edge.
     * Lifts the old hardcoded 2048px cap on 8GB/12GB+ devices while preventing OOM on low-RAM devices.
     */
    fun computeMaxDecodeEdge(context: Context, resolution: ExportResolution): Int {
        val totalRam = DeviceTelemetryReader.readTotalRamGb(context)
        val availRam = DeviceTelemetryReader.readAvailableRamGb(context)
        val lowMem = DeviceTelemetryReader.isLowMemory(context)
        val deviceCap = when {
            lowMem || availRam < 1.3f -> 2048
            totalRam >= 10.5f && availRam >= 3.8f -> 6144
            totalRam >= 7.0f && availRam >= 2.2f -> 4096
            else -> 3072
        }
        val targetCap = when (resolution) {
            ExportResolution.P1024 -> 2048
            ExportResolution.QHD_2K -> 3072
            ExportResolution.UHD_4K -> 4096
            ExportResolution.UHD_8K, ExportResolution.UHD_12K, ExportResolution.ORIGINAL -> 6144
        }
        return targetCap.coerceAtMost(deviceCap)
    }

    fun computeTargetDimensions(
        srcWidth: Int,
        srcHeight: Int,
        resolution: ExportResolution,
        maxLongEdge: Int = 12288,
    ): Pair<Int, Int> {
        val safeW = srcWidth.coerceAtLeast(1)
        val safeH = srcHeight.coerceAtLeast(1)
        val longest = max(safeW, safeH)
        val safeCap = maxLongEdge.coerceIn(512, 12288)
        val targetLong = when (resolution) {
            ExportResolution.ORIGINAL -> longest.coerceAtMost(safeCap)
            ExportResolution.P1024 -> 1024
            ExportResolution.QHD_2K -> 2048
            ExportResolution.UHD_4K -> 3840
            ExportResolution.UHD_8K -> 7680.coerceAtMost(safeCap)
            ExportResolution.UHD_12K -> 12288.coerceAtMost(safeCap)
        }
        var scale = targetLong.toDouble() / longest.toDouble()
        var dstW = (safeW * scale).roundToInt().coerceIn(1, safeCap)
        var dstH = (safeH * scale).roundToInt().coerceIn(1, safeCap)

        // Guard total pixel allocation at 64MP matching the C++ ImageBuffer cap.
        val maxPixels = 64_000_000.0
        val pixels = dstW.toDouble() * dstH.toDouble()
        if (pixels > maxPixels) {
            scale *= kotlin.math.sqrt(maxPixels / pixels)
            dstW = (safeW * scale).roundToInt().coerceIn(1, safeCap)
            dstH = (safeH * scale).roundToInt().coerceIn(1, safeCap)
        }
        return dstW to dstH
    }

    fun readImageDimensions(
        context: Context,
        uriString: String?,
    ): Pair<Int, Int>? = runCatching {
        if (uriString.isNullOrBlank() || uriString.startsWith("drawable://")) return null
        val local = resolveLocalFile(uriString)
        if (local != null && isRawFile(local) && NativePhotoBridge.hasLibRawRuntime()) {
            NativePhotoBridge.readRawDimensions(local.absolutePath)?.let { return@runCatching it }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        openStream(context, uriString)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        } ?: return null
        val rotDeg = openStream(context, uriString)?.use { readExifRotation(it) } ?: 0
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        if (rotDeg == 90 || rotDeg == 270) {
            bounds.outHeight to bounds.outWidth
        } else {
            bounds.outWidth to bounds.outHeight
        }
    }.getOrNull()

    /**
     * Reads the embedded color space label (e.g. "Display P3", "Adobe RGB", "sRGB")
     * without decoding full pixel buffers.
     */
    fun readColorSpaceLabel(context: Context, uriString: String?): String {
        if (uriString.isNullOrBlank() || uriString.startsWith("drawable://")) return "sRGB"
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return "sRGB"
        return runCatching {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            openStream(context, uriString)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            }
            val cs = opts.outColorSpace ?: return@runCatching "sRGB"
            when {
                cs == ColorSpace.get(ColorSpace.Named.DISPLAY_P3) || cs.name.contains("P3", ignoreCase = true) -> "Display P3"
                cs == ColorSpace.get(ColorSpace.Named.ADOBE_RGB) || cs.name.contains("Adobe", ignoreCase = true) -> "Adobe RGB"
                cs == ColorSpace.get(ColorSpace.Named.BT2020) || cs.name.contains("2020", ignoreCase = true) -> "Rec.2020"
                cs.isWideGamut -> cs.name.ifBlank { "Wide Gamut" }
                else -> "sRGB"
            }
        }.getOrDefault("sRGB")
    }

    /**
     * Detects whether a JPEG photo carries an Ultra HDR / ISO 21496-1 Gainmap (Android 14+ / API 34+).
     */
    fun hasHdrGainmap(context: Context, uriString: String?): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return false
        if (uriString.isNullOrBlank() || uriString.startsWith("drawable://")) return false
        return runCatching {
            val opts = BitmapFactory.Options().apply {
                inSampleSize = 8
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val sample = openStream(context, uriString)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            } ?: return@runCatching false
            try {
                sample.hasGainmap()
            } finally {
                if (!sample.isRecycled) sample.recycle()
            }
        }.getOrDefault(false)
    }

    /**
     * Decodes a true high-resolution ROI patch from disk via [BitmapRegionDecoder] for 100% pixel-peeping
     * loupe inspection without loading the entire 8K/50MP image into Java heap memory.
     * Coordinates in [normRect] are normalized [0..1] in oriented display space.
     */
    fun decodeRegionOriented(
        context: Context,
        uriString: String?,
        normRect: RectF,
        maxEdge: Int = 960,
    ): Result<Bitmap> = runCatching {
        require(!uriString.isNullOrBlank() && !uriString.startsWith("drawable://")) {
            "No source photo selected"
        }
        val rotDeg = openStream(context, uriString)?.use { readExifRotation(it) } ?: 0
        val stream = openStream(context, uriString) ?: error("Unable to open region stream")
        val decoder = stream.use {
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                BitmapRegionDecoder.newInstance(it)
            } else {
                BitmapRegionDecoder.newInstance(it, false)
            }
        } ?: error("BitmapRegionDecoder unavailable for this image format")

        try {
            val rawW = decoder.width.coerceAtLeast(1)
            val rawH = decoder.height.coerceAtLeast(1)
            val l = normRect.left.coerceIn(0f, 0.98f)
            val t = normRect.top.coerceIn(0f, 0.98f)
            val r = normRect.right.coerceIn(l + 0.02f, 1f)
            val b = normRect.bottom.coerceIn(t + 0.02f, 1f)

            // Map display-space normalized rect back to raw sensor coordinates before decodeRegion.
            val rawNorm = when (rotDeg) {
                90 -> RectF(t, 1f - r, b, 1f - l)
                180 -> RectF(1f - r, 1f - b, 1f - l, 1f - t)
                270 -> RectF(1f - b, l, 1f - t, r)
                else -> RectF(l, t, r, b)
            }
            val region = Rect(
                (rawNorm.left * rawW).roundToInt().coerceIn(0, rawW - 1),
                (rawNorm.top * rawH).roundToInt().coerceIn(0, rawH - 1),
                (rawNorm.right * rawW).roundToInt().coerceIn(1, rawW),
                (rawNorm.bottom * rawH).roundToInt().coerceIn(1, rawH),
            )
            if (region.width() <= 0 || region.height() <= 0) {
                error("Invalid ROI region")
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = computeInSampleSize(region.width(), region.height(), maxEdge)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val patch = decoder.decodeRegion(region, opts) ?: error("Region decode failed")
            val oriented = if (rotDeg != 0) {
                val matrix = Matrix().apply { postRotate(rotDeg.toFloat()) }
                Bitmap.createBitmap(patch, 0, 0, patch.width, patch.height, matrix, true).also {
                    if (it !== patch) patch.recycle()
                }
            } else {
                patch
            }
            scaleIfNeeded(oriented, maxEdge)
        } finally {
            decoder.recycle()
        }
    }

    fun isLocalPhotoReadable(context: Context, uriString: String?): Boolean {
        if (uriString.isNullOrBlank() || uriString.startsWith("drawable://")) return false
        val local = resolveLocalFile(uriString)
        if (local != null) {
            return local.exists() && local.length() > 0L
        }
        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return false
        return if (uri.scheme == "file") {
            val path = uri.path ?: return false
            File(path).let { it.exists() && it.length() > 0L }
        } else {
            runCatching { openInputStreamCompat(context, uri)?.use { true } }.getOrDefault(false) == true
        }
    }

    fun resolveDisplayModel(uriString: String?): Any? {
        if (uriString.isNullOrBlank() || uriString.startsWith("drawable://")) return null
        val local = resolveLocalFile(uriString)
        if (local != null) {
            return local.takeIf { it.exists() && it.length() > 0L }
        }
        return uriString
    }

    fun mimeTypeForFormat(format: ExportFormat): String = resolveCompressSpec(format).mimeType

    fun saveInternalResult(
        context: Context,
        bitmap: Bitmap,
        projectId: String,
        format: ExportFormat,
        quality: Int,
        sourceUriString: String? = null,
    ): Result<String> = runCatching {
        val dir = File(context.filesDir, "results").apply { mkdirs() }
        val safeId = projectId.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val spec = resolveCompressSpec(format)
        val file = File(dir, "${safeId}_${System.currentTimeMillis()}.${spec.extension}")
        FileOutputStream(file).use { out ->
            writeEncodedBitmap(context, bitmap, format, quality, sourceUriString, out)
        }
        if ((format == ExportFormat.JPEG || format == ExportFormat.JPEG_ULTRA_HDR) && !sourceUriString.isNullOrBlank()) {
            copyJpegExifFromSource(context, sourceUriString, file)
        }
        Uri.fromFile(file).toString()
    }

    fun exportToGallery(
        context: Context,
        bitmap: Bitmap,
        displayNameBase: String,
        format: ExportFormat,
        quality: Int,
        sourceUriString: String? = null,
    ): Result<String> = runCatching {
        val spec = resolveCompressSpec(format)
        val safeBase = displayNameBase.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "nexo4k" }
        val filename = "${safeBase}_${System.currentTimeMillis()}.${spec.extension}"
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, filename)
            put(MediaStore.Images.Media.MIME_TYPE, spec.mimeType)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Nexo4K")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("MediaStore insert returned null")
        try {
            val out = resolver.openOutputStream(uri) ?: error("Cannot open MediaStore output stream")
            out.use {
                writeEncodedBitmap(context, bitmap, format, quality, sourceUriString, it)
            }
            if ((format == ExportFormat.JPEG || format == ExportFormat.JPEG_ULTRA_HDR) && !sourceUriString.isNullOrBlank()) {
                copyJpegExifToUri(context, sourceUriString, uri)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val doneValues = ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }
                resolver.update(uri, doneValues, null, null)
            }
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
        uri.toString()
    }

    private val PRESERVED_EXIF_TAGS = arrayOf(
        ExifInterface.TAG_MAKE,
        ExifInterface.TAG_MODEL,
        ExifInterface.TAG_SOFTWARE,
        ExifInterface.TAG_ARTIST,
        ExifInterface.TAG_COPYRIGHT,
        ExifInterface.TAG_DATETIME,
        ExifInterface.TAG_DATETIME_ORIGINAL,
        ExifInterface.TAG_DATETIME_DIGITIZED,
        ExifInterface.TAG_EXPOSURE_TIME,
        ExifInterface.TAG_F_NUMBER,
        ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
        ExifInterface.TAG_FOCAL_LENGTH,
        ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
        ExifInterface.TAG_FLASH,
        ExifInterface.TAG_WHITE_BALANCE,
        ExifInterface.TAG_GPS_LATITUDE,
        ExifInterface.TAG_GPS_LATITUDE_REF,
        ExifInterface.TAG_GPS_LONGITUDE,
        ExifInterface.TAG_GPS_LONGITUDE_REF,
        ExifInterface.TAG_GPS_ALTITUDE,
        ExifInterface.TAG_GPS_ALTITUDE_REF,
    )

    private fun copyJpegExifFromSource(context: Context, srcUriString: String, dstFile: File) {
        runCatching {
            val srcExif = openStream(context, srcUriString)?.use { ExifInterface(it) } ?: return
            val dstExif = ExifInterface(dstFile.absolutePath)
            applyExifTags(srcExif, dstExif)
        }
    }

    private fun copyJpegExifToUri(context: Context, srcUriString: String, dstUri: Uri) {
        runCatching {
            val srcExif = openStream(context, srcUriString)?.use { ExifInterface(it) } ?: return
            context.contentResolver.openFileDescriptor(dstUri, "rw")?.use { pfd ->
                val dstExif = ExifInterface(pfd.fileDescriptor)
                applyExifTags(srcExif, dstExif)
            }
        }
    }

    private fun applyExifTags(src: ExifInterface, dst: ExifInterface) {
        var copied = 0
        for (tag in PRESERVED_EXIF_TAGS) {
            val value = src.getAttribute(tag)
            if (!value.isNullOrBlank()) {
                dst.setAttribute(tag, value)
                copied++
            }
        }
        // Output pixels are already oriented upright.
        dst.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
        if (copied > 0) {
            dst.saveAttributes()
        }
    }

    private data class CompressSpec(
        val compressFormat: Bitmap.CompressFormat,
        val mimeType: String,
        val extension: String,
    )

    private fun writeEncodedBitmap(
        context: Context,
        bitmap: Bitmap,
        format: ExportFormat,
        quality: Int,
        sourceUriString: String?,
        out: java.io.OutputStream,
    ) {
        when (format) {
            ExportFormat.PNG_16 -> {
                val isP3 = !sourceUriString.isNullOrBlank() &&
                    readColorSpaceLabel(context, sourceUriString) == "Display P3"
                Photo16BitEncoder.encodePng16(bitmap, out, displayP3 = isP3)
            }
            ExportFormat.TIFF_16 -> {
                Photo16BitEncoder.encodeTiff16(bitmap, out)
            }
            ExportFormat.JPEG_ULTRA_HDR -> {
                PhotoUltraHdrEncoder.encode(bitmap, quality, out)
            }
            ExportFormat.HEIF -> {
                if (PhotoHeifEncoder.isSupported()) {
                    val encoded = PhotoHeifEncoder.encodeToStream(context, bitmap, quality, out)
                    if (encoded.isSuccess) return
                }
                val fallbackFmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Bitmap.CompressFormat.WEBP_LOSSY
                } else {
                    @Suppress("DEPRECATION")
                    Bitmap.CompressFormat.WEBP
                }
                val ok = bitmap.compress(fallbackFmt, quality.coerceIn(50, 100), out)
                check(ok) { "Failed to compress WebP fallback bitmap" }
            }
            else -> {
                val spec = resolveCompressSpec(format)
                val ok = bitmap.compress(spec.compressFormat, quality.coerceIn(50, 100), out)
                check(ok) { "Failed to compress output bitmap" }
            }
        }
    }

    private fun resolveCompressSpec(format: ExportFormat): CompressSpec = when (format) {
        ExportFormat.PNG -> CompressSpec(Bitmap.CompressFormat.PNG, "image/png", "png")
        ExportFormat.PNG_16 -> CompressSpec(Bitmap.CompressFormat.PNG, "image/png", "png")
        ExportFormat.TIFF_16 -> CompressSpec(Bitmap.CompressFormat.PNG, "image/tiff", "tiff")
        ExportFormat.JPEG -> CompressSpec(Bitmap.CompressFormat.JPEG, "image/jpeg", "jpg")
        ExportFormat.JPEG_ULTRA_HDR -> CompressSpec(Bitmap.CompressFormat.JPEG, "image/jpeg", "jpg")
        ExportFormat.HEIF -> {
            if (PhotoHeifEncoder.isSupported()) {
                CompressSpec(Bitmap.CompressFormat.PNG, "image/heic", "heic")
            } else {
                val fmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Bitmap.CompressFormat.WEBP_LOSSY
                } else {
                    @Suppress("DEPRECATION")
                    Bitmap.CompressFormat.WEBP
                }
                CompressSpec(fmt, "image/webp", "webp")
            }
        }
    }

    private val RAW_EXTENSIONS = setOf("dng", "raw", "cr2", "cr3", "nef", "arw", "orf", "rw2", "raf", "pef", "srw")

    private fun isRawFile(file: File): Boolean = file.extension.lowercase() in RAW_EXTENSIONS

    private fun detectRawExtension(context: Context, uri: Uri): String? {
        val name = runCatching {
            context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment.orEmpty()
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext.takeIf { it in RAW_EXTENSIONS }
    }

    private fun extensionForMime(mimeType: String?): String = when (mimeType?.lowercase()) {
        "image/png" -> "png"
        "image/tiff" -> "tiff"
        "image/heic", "image/heif" -> "heic"
        "image/webp" -> "webp"
        else -> "jpg"
    }

    private fun resolveLocalFile(uriString: String): File? {
        if (uriString.startsWith("/")) {
            return File(uriString)
        }
        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return null
        return if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            File(uri.path!!)
        } else {
            null
        }
    }

    private fun openStream(context: Context, uriString: String): InputStream? {
        val local = resolveLocalFile(uriString)
        if (local != null) {
            return local.takeIf { it.exists() && it.length() > 0L }?.let(::FileInputStream)
        }
        val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return null
        return openInputStreamCompat(context, uri)
    }

    private fun openInputStreamCompat(context: Context, uri: Uri): InputStream? {
        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            return File(uri.path!!).takeIf { it.exists() && it.length() > 0L }?.let(::FileInputStream)
        }
        val resolver = context.contentResolver
        runCatching { resolver.openInputStream(uri) }.getOrNull()?.let { return it }
        runCatching { resolver.openAssetFileDescriptor(uri, "r")?.createInputStream() }.getOrNull()?.let { return it }
        return runCatching {
            resolver.openTypedAssetFileDescriptor(uri, "image/*", null)?.createInputStream()
        }.getOrNull()
    }

    private fun decodeViaImageDecoder(
        context: Context,
        file: File?,
        uri: Uri,
    ): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
        return runCatching {
            val source = if (file != null && file.exists() && file.length() > 0L) {
                ImageDecoder.createSource(file)
            } else {
                ImageDecoder.createSource(context.contentResolver, uri)
            }
            val bmp = ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isMutableRequired = false
            }
            if (bmp.config != Bitmap.Config.ARGB_8888) {
                bmp.copy(Bitmap.Config.ARGB_8888, false).also {
                    if (it !== bmp) bmp.recycle()
                }
            } else {
                bmp
            }
        }.getOrNull()
    }

    private fun scaleIfNeeded(bitmap: Bitmap, maxLongEdge: Int): Bitmap {
        val longest = max(bitmap.width, bitmap.height)
        return if (longest > maxLongEdge) {
            val scale = maxLongEdge.toFloat() / longest.toFloat()
            val targetW = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
            val targetH = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(bitmap, targetW, targetH, true).also {
                if (it !== bitmap) bitmap.recycle()
            }
        } else {
            bitmap
        }
    }

    private fun readExifRotation(stream: InputStream): Int = runCatching {
        val exif = ExifInterface(stream)
        when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
        }
    }.getOrDefault(0)

    private fun computeInSampleSize(width: Int, height: Int, maxLongEdge: Int): Int {
        var sample = 1
        val longest = max(width, height)
        while ((longest / (sample * 2)) >= maxLongEdge) {
            sample *= 2
        }
        return sample
    }
}
