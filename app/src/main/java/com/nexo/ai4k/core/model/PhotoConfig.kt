package com.nexo.ai4k.core.model

data class PhotoConfig(
    val projectId: String = "default_photo",
    val photoUri: String? = null,
    val resultUri: String? = null,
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
    val updatedAt: Long = 0L,
)
