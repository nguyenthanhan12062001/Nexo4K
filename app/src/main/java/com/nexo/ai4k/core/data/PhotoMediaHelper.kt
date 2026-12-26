package com.nexo.ai4k.core.data

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.nexo.ai4k.R
import com.nexo.ai4k.core.model.ExportFormat
import com.nexo.ai4k.core.model.ExportResolution
import java.io.File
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
     */
    fun importPhotoToAppStorage(context: Context, sourceUri: Uri, projectId: String): Result<String> =
        runCatching {
            val dir = File(context.filesDir, "sources").apply { mkdirs() }
            val safeId = projectId.replace(Regex("[^a-zA-Z0-9_-]"), "_")
            val dest = File(dir, "${safeId}_${System.currentTimeMillis()}.jpg")
            val input = context.contentResolver.openInputStream(sourceUri)
                ?: error("Cannot open selected image stream")
            input.use { src ->
                FileOutputStream(dest).use { dst ->
                    src.copyTo(dst)
                }
            }
            Uri.fromFile(dest).toString()
        }

    fun decodeOrientedBitmap(
        context: Context,
        uriString: String?,
        maxLongEdge: Int,
    ): Result<Bitmap> = runCatching {
        val sampleRes = resolveSampleDrawable(uriString)
        val rawBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }

        if (sampleRes != null) {
            BitmapFactory.decodeResource(context.resources, sampleRes, rawBounds)
        } else {
            val uri = Uri.parse(uriString!!)
            openStream(context, uri)?.use {
                BitmapFactory.decodeStream(it, null, rawBounds)
            } ?: error("Unable to open image bounds stream")
        }

        val srcW = rawBounds.outWidth
        val srcH = rawBounds.outHeight
        require(srcW > 0 && srcH > 0) { "Invalid image dimensions" }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = computeInSampleSize(srcW, srcH, maxLongEdge)
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inMutable = false
        }

        val decoded = if (sampleRes != null) {
            BitmapFactory.decodeResource(context.resources, sampleRes, decodeOpts)
        } else {
            val uri = Uri.parse(uriString!!)
            openStream(context, uri)?.use {
                BitmapFactory.decodeStream(it, null, decodeOpts)
            }
        } ?: error("Failed to decode bitmap")

        val rotationDeg = if (sampleRes != null) {
            0
        } else {
            val uri = Uri.parse(uriString!!)
            openStream(context, uri)?.use { readExifRotation(it) } ?: 0
        }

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

        // Downscale gently if inSampleSize left the image far larger than maxLongEdge
        val longest = max(oriented.width, oriented.height)
        if (longest > maxLongEdge) {
            val scale = maxLongEdge.toFloat() / longest.toFloat()
            val targetW = (oriented.width * scale).roundToInt().coerceAtLeast(1)
            val targetH = (oriented.height * scale).roundToInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(oriented, targetW, targetH, true).also {
                if (it !== oriented) oriented.recycle()
            }
        } else {
            oriented
        }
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
        val sampleRes = resolveSampleDrawable(uriString)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val rotDeg = if (sampleRes != null) {
            BitmapFactory.decodeResource(context.resources, sampleRes, bounds)
            0
        } else {
            val uri = Uri.parse(uriString ?: return null)
            openStream(context, uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            } ?: return null
            openStream(context, uri)?.use { readExifRotation(it) } ?: 0
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        if (rotDeg == 90 || rotDeg == 270) {
            bounds.outHeight to bounds.outWidth
        } else {
            bounds.outWidth to bounds.outHeight
        }
    }.getOrNull()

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

    private fun resolveSampleDrawable(uriString: String?): Int? = when {
        uriString.isNullOrBlank() -> R.drawable.img_sample_portrait
        uriString == "drawable://portrait" -> R.drawable.img_sample_portrait
        uriString == "drawable://landscape" -> R.drawable.img_sample_landscape
        uriString == "drawable://anime" -> R.drawable.img_sample_anime
        else -> null
    }

    private fun openStream(context: Context, uri: Uri): InputStream? = when (uri.scheme) {
        "file" -> uri.path?.let { File(it).takeIf(File::exists)?.inputStream() }
        else -> context.contentResolver.openInputStream(uri)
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
