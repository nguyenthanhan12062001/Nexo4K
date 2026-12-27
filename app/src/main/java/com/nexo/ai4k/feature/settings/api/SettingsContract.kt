package com.nexo.ai4k.feature.settings.api

import com.nexo.ai4k.core.data.ModelDownloadProgress
import com.nexo.ai4k.core.data.SettingsDataStore
import com.nexo.ai4k.core.model.AppSettings
import com.nexo.ai4k.core.model.ModelPack
import com.nexo.ai4k.core.model.SocProfile

data class SettingsUiState(
    val settings: AppSettings = AppSettings(),
    val modelPacks: List<ModelPack> = emptyList(),
    val usedStorageGb: Float = 0f,
    val usedStorageBytes: Long = 0L,
    val cacheBytes: Long = 0L,
    val totalStorageGb: Float = SettingsDataStore.TOTAL_MODEL_QUOTA_GB,
    val isModelOpBusy: Boolean = false,
    val isBenchmarking: Boolean = false,
    val activeDownload: ModelDownloadProgress? = null,
    val socProfile: SocProfile? = null,
)
