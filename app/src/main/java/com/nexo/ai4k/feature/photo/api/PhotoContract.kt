package com.nexo.ai4k.feature.photo.api

import android.graphics.Bitmap
import com.nexo.ai4k.core.model.ContentType
import com.nexo.ai4k.core.model.EnhancementLevel
import com.nexo.ai4k.core.model.ExportFormat
import com.nexo.ai4k.core.model.ExportResolution
import com.nexo.ai4k.core.model.PhotoConfig
import com.nexo.ai4k.feature.photo.impl.PhotoHistogramData

enum class PhotoSheet {
    NONE,
    AI_ADVANCED,
    HDR_COLOR,
    COMPARE,
    EXPORT,
}

data class PhotoStudioUiState(
    val projectId: String = "default_photo",
    val photoUri: String? = null,
    val resultUri: String? = null,
    val previewOriginal: Bitmap? = null,
    val previewEnhanced: Bitmap? = null,
    val roiBitmap: Bitmap? = null,
    val histogram: PhotoHistogramData = PhotoHistogramData(),
    val showClippingZebra: Boolean = false,
    val colorSpaceLabel: String = "sRGB",
    val hasHdrGainmap: Boolean = false,
    val isRenderingPreview: Boolean = false,
    val isImporting: Boolean = false,
    val isExporting: Boolean = false,
    val isSharing: Boolean = false,
    val sourceWidth: Int = 0,
    val sourceHeight: Int = 0,
    val targetWidth: Int = 0,
    val targetHeight: Int = 0,
    val showingAfter: Boolean = true,
    val contentType: ContentType = ContentType.AUTO,
    val level: EnhancementLevel = EnhancementLevel.ENHANCED,
    val sharpness: Float = 0.65f,
    val denoise: Float = 0.45f,
    val denoisingStrength: Float = 0.45f,
    val codeFormerWeight: Float = 0.65f,
    val preserveLayoutControlNet: Boolean = true,
    val hdrStrength: Float = 0.55f,
    val clarity: Float = 0.50f,
    val bloom: Float = 0.25f,
    val deband: Float = 0.40f,
    val vibrance: Float = 0.20f,
    val exportResolution: ExportResolution = ExportResolution.QHD_2K,
    val exportFormat: ExportFormat = ExportFormat.PNG,
    val exportQuality: Int = 92,
    val lastBackendUsed: String = "",
    val activeSheet: PhotoSheet = PhotoSheet.NONE,
) {
    val hasPhoto: Boolean
        get() = !photoUri.isNullOrBlank() && !photoUri.startsWith("drawable://")

    val hasResult: Boolean
        get() = !resultUri.isNullOrBlank() && !resultUri.startsWith("drawable://")

    fun toPhotoConfig(): PhotoConfig = PhotoConfig(
        projectId = projectId,
        photoUri = photoUri,
        resultUri = resultUri,
        contentType = contentType,
        level = level,
        sharpness = sharpness,
        denoise = denoise,
        denoisingStrength = denoisingStrength,
        codeFormerWeight = codeFormerWeight,
        preserveLayoutControlNet = preserveLayoutControlNet,
        hdrStrength = hdrStrength,
        clarity = clarity,
        bloom = bloom,
        deband = deband,
        vibrance = vibrance,
        exportResolution = exportResolution,
        exportFormat = exportFormat,
        exportQuality = exportQuality,
    )
}
