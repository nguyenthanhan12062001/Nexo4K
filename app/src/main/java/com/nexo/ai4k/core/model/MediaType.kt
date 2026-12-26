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
}

enum class ExportFormat(val label: String) {
    PNG("PNG"),
    JPEG("JPEG"),
    HEIF("HEIF"),
}
