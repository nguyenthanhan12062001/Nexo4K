package com.nexo.ai4k.core.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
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

    fun computeTargetDimensions(
        srcWidth: Int,
        srcHeight: Int,
        resolution: ExportResolution,
    ): Pair<Int, Int> {
        val longest = max(srcWidth, srcHeight).coerceAtLeast(1)
        val targetLong = when (resolution) {
            ExportResolution.ORIGINAL -> longest.coerceAtMost(4096)
            ExportResolution.P1024 -> 1024
            ExportResolution.QHD_2K -> 2048
            ExportResolution.UHD_4K -> 3840
        }
        val scale = targetLong.toFloat() / longest.toFloat()
        val dstW = (srcWidth * scale).roundToInt().coerceIn(1, 4096)
        val dstH = (srcHeight * scale).roundToInt().coerceIn(1, 4096)
        return dstW to dstH
    }

    fun readImageDimensions(
        context: Context,
        uriString: String?,
    ): Pair<Int, Int>? = runCatching {
        if (uriString.isNullOrBlank() || uriString.startsWith("drawable://")) return null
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
    ): Result<String> = runCatching {
        val dir = File(context.filesDir, "results").apply { mkdirs() }
        val safeId = projectId.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val spec = resolveCompressSpec(format)
        val file = File(dir, "${safeId}_${System.currentTimeMillis()}.${spec.extension}")
        FileOutputStream(file).use { out ->
            val ok = bitmap.compress(spec.compressFormat, quality.coerceIn(50, 100), out)
            check(ok) { "Failed to compress output bitmap" }
        }
        Uri.fromFile(file).toString()
    }

    fun exportToGallery(
        context: Context,
        bitmap: Bitmap,
        displayNameBase: String,
        format: ExportFormat,
        quality: Int,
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
                val ok = bitmap.compress(spec.compressFormat, quality.coerceIn(50, 100), it)
                check(ok) { "Bitmap compress failed" }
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

    private data class CompressSpec(
        val compressFormat: Bitmap.CompressFormat,
        val mimeType: String,
        val extension: String,
    )

    private fun resolveCompressSpec(format: ExportFormat): CompressSpec = when (format) {
        ExportFormat.PNG -> CompressSpec(Bitmap.CompressFormat.PNG, "image/png", "png")
        ExportFormat.JPEG -> CompressSpec(Bitmap.CompressFormat.JPEG, "image/jpeg", "jpg")
        // Android Bitmap.compress lacks native HEIF encoding; use modern WebP fallback honestly.
        ExportFormat.HEIF -> {
            val fmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
            CompressSpec(fmt, "image/webp", "webp")
        }
    }

    private fun extensionForMime(mimeType: String?): String = when (mimeType?.lowercase()) {
        "image/png" -> "png"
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
