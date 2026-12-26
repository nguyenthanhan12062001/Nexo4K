package com.nexo.ai4k.core.model

data class Project(
    val id: String,
    val name: String,
    val type: MediaType,
    val createdAt: Long,
    val fileCount: Int,
    val thumbnailUri: String? = null,
)
