package com.nexo.ai4k.core.model

enum class MediaType {
    PHOTO,
    VIDEO,
}

enum class ContentType {
    AUTO,
    LANDSCAPE,
    PORTRAIT,
    ANIME,
}

enum class EnhancementLevel {
    NATURAL,
    ENHANCED,
    RECREATE,
}

enum class ExportResolution(val label: String) {
    ORIGINAL("Original"),
    P1024("1024px"),
    QHD_2K("2K"),
    UHD_4K("4K"),
    UHD_8K("8K"),
    UHD_12K("12K"),
}

enum class ExportFormat(val label: String) {
    PNG("PNG"),
    JPEG("JPEG"),
    HEIF("HEIF"),
    PNG_16("PNG 16-bit"),
    TIFF_16("TIFF 16-bit"),
    JPEG_ULTRA_HDR("Ultra HDR"),
}
