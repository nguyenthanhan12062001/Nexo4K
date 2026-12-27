package com.nexo.ai4k.feature.settings.impl

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexo.ai4k.core.data.DeviceTelemetryReader
import com.nexo.ai4k.core.data.ModelDownloadProgress
import com.nexo.ai4k.core.data.ModelDownloader
import com.nexo.ai4k.core.data.ModelFileManager
import com.nexo.ai4k.core.data.ModelImportResult
import com.nexo.ai4k.core.data.ModelStorageSnapshot
import com.nexo.ai4k.core.data.SettingsDataStore
import com.nexo.ai4k.core.engine.impl.NativePhotoBridge
import com.nexo.ai4k.core.model.GpuBackend
import com.nexo.ai4k.core.model.LanguageMode
import com.nexo.ai4k.core.model.ModelPack
import com.nexo.ai4k.core.model.SocProfile
import com.nexo.ai4k.core.model.ThemeMode
import com.nexo.ai4k.feature.settings.api.SettingsUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettingsViewModel(
    private val settingsDataStore: SettingsDataStore,
    private val modelFileManager: ModelFileManager,
    private val modelDownloader: ModelDownloader,
    private val appContext: Context? = null,
) : ViewModel() {

    private val storageSnapshot = MutableStateFlow(
        ModelStorageSnapshot(
            packs = SettingsDataStore.defaultCatalog(),
            usedBytes = 0L,
            cacheBytes = 0L,
        ),
    )
    private val isBusy = MutableStateFlow(false)
    private val isBenchmarking = MutableStateFlow(false)
    private val activeDownload = MutableStateFlow<ModelDownloadProgress?>(null)
    private val socProfile = MutableStateFlow<SocProfile?>(null)
    private var downloadJob: Job? = null

    val uiState: StateFlow<SettingsUiState> = combine(
        combine(settingsDataStore.settingsFlow, storageSnapshot, isBusy) { s, snap, b -> Triple(s, snap, b) },
        combine(isBenchmarking, activeDownload, socProfile) { bench, dl, prof -> Triple(bench, dl, prof) },
    ) { first, second ->
        val (settings, snapshot, busy) = first
        val (bench, dl, profile) = second
        val usedGb = (snapshot.usedBytes / (1024.0 * 1024.0 * 1024.0)).toFloat()
        SettingsUiState(
            settings = settings,
            modelPacks = snapshot.packs,
            usedStorageGb = usedGb,
            usedStorageBytes = snapshot.usedBytes,
            cacheBytes = snapshot.cacheBytes,
            totalStorageGb = SettingsDataStore.TOTAL_MODEL_QUOTA_GB,
            isModelOpBusy = busy,
            isBenchmarking = bench,
            activeDownload = dl,
            socProfile = profile,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = SettingsUiState(
            modelPacks = SettingsDataStore.defaultCatalog(),
        ),
    )

    init {
        refreshModelStorage()
        refreshSocProfile()
    }

    fun refreshSocProfile() {
        val ctx = appContext ?: return
        viewModelScope.launch {
            val savedBench = withContext(Dispatchers.IO) { settingsDataStore.getBenchmarkMpPerSec() }
            val profile = withContext(Dispatchers.Default) {
                DeviceTelemetryReader.detectSocProfile(
                    context = ctx,
                    hasNeon = NativePhotoBridge.hasNeon(),
                    hasVulkanLoader = NativePhotoBridge.hasVulkanLoader(),
                    hasNcnnRuntime = NativePhotoBridge.hasNcnnRuntime(),
                    hasFaceOnnxRuntime = NativePhotoBridge.hasFaceOnnxRuntime() ||
                        runCatching { Class.forName("ai.onnxruntime.OrtEnvironment") }.isSuccess,
                    sdBackendLabel = NativePhotoBridge.getSdBackendLabel(),
                    lastBackendUsed = NativePhotoBridge.getLastBackendUsed(),
                    bigCoreCount = NativePhotoBridge.getBigCoreCount(),
                    benchmarkMpPerSec = savedBench,
                )
            }
            socProfile.value = profile
        }
    }

    fun runMicroBenchmark(onDone: (Float) -> Unit = {}) {
        val ctx = appContext ?: return
        if (isBenchmarking.value) return
        isBenchmarking.value = true
        viewModelScope.launch {
            val mpPerSec = withContext(Dispatchers.Default) {
                NativePhotoBridge.setWorkerLimit(DeviceTelemetryReader.computeAdaptiveWorkerLimit(ctx))
                NativePhotoBridge.runMicroBenchmark()
            }
            if (mpPerSec > 0f) {
                withContext(Dispatchers.IO) { settingsDataStore.setBenchmarkMpPerSec(mpPerSec) }
            }
            refreshSocProfile()
            isBenchmarking.value = false
            onDone(mpPerSec)
        }
    }

    fun applySnap778gProfile(onApplied: () -> Unit = {}) {
        val ctx = appContext
        viewModelScope.launch {
            val profile = socProfile.value
            val tile = profile?.recommendedTileSize ?: 512
            val backend = profile?.recommendedBackend ?: GpuBackend.NCNN_VULKAN
            settingsDataStore.setGpuBackend(backend)
            settingsDataStore.setTileSize(tile)
            if (ctx != null) {
                NativePhotoBridge.setWorkerLimit(DeviceTelemetryReader.computeAdaptiveWorkerLimit(ctx))
            } else {
                NativePhotoBridge.setWorkerLimit(DeviceTelemetryReader.readMaxWorkerCount())
            }
            refreshSocProfile()
            onApplied()
        }
    }

    fun refreshModelStorage() {
        viewModelScope.launch {
            val scanned = withContext(Dispatchers.IO) {
                modelFileManager.scanCatalog(SettingsDataStore.defaultCatalog())
            }
            storageSnapshot.value = scanned
        }
    }

    fun downloadModelPack(
        pack: ModelPack,
        onComplete: (Result<ModelImportResult>) -> Unit,
    ) {
        if (downloadJob?.isActive == true || isBusy.value) return
        downloadJob = viewModelScope.launch {
            try {
                modelDownloader.downloadPack(pack).collect { progress ->
                    val err = progress.errorMessage
                    val done = progress.completedResult
                    when {
                        err != null -> {
                            activeDownload.value = null
                            onComplete(Result.failure(IllegalStateException(err)))
                        }
                        done != null -> {
                            activeDownload.value = null
                            val scanned = withContext(Dispatchers.IO) {
                                modelFileManager.scanCatalog(SettingsDataStore.defaultCatalog())
                            }
                            storageSnapshot.value = scanned
                            onComplete(Result.success(done))
                        }
                        else -> {
                            activeDownload.value = progress
                        }
                    }
                }
            } catch (ce: CancellationException) {
                activeDownload.value = null
                throw ce
            } finally {
                activeDownload.value = null
            }
        }
    }

    fun cancelModelDownload() {
        downloadJob?.cancel()
        downloadJob = null
        activeDownload.value = null
    }

    fun importModelFile(
        packId: String,
        uri: Uri,
        onComplete: (Result<ModelImportResult>) -> Unit,
    ) {
        if (isBusy.value || downloadJob?.isActive == true) return
        isBusy.value = true
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                modelFileManager.importPackFileOrZip(uri, packId)
            }
            val scanned = withContext(Dispatchers.IO) {
                modelFileManager.scanCatalog(SettingsDataStore.defaultCatalog())
            }
            storageSnapshot.value = scanned
            isBusy.value = false
            onComplete(res)
        }
    }

    fun deleteModelPack(
        packId: String,
        onComplete: (Result<Long>) -> Unit,
    ) {
        if (isBusy.value || downloadJob?.isActive == true) return
        isBusy.value = true
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                modelFileManager.deletePack(packId)
            }
            val scanned = withContext(Dispatchers.IO) {
                modelFileManager.scanCatalog(SettingsDataStore.defaultCatalog())
            }
            storageSnapshot.value = scanned
            isBusy.value = false
            onComplete(res)
        }
    }

    fun deleteAllModels(onComplete: (Result<Long>) -> Unit) {
        if (isBusy.value || downloadJob?.isActive == true) return
        isBusy.value = true
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                modelFileManager.deleteAllModels()
            }
            val scanned = withContext(Dispatchers.IO) {
                modelFileManager.scanCatalog(SettingsDataStore.defaultCatalog())
            }
            storageSnapshot.value = scanned
            isBusy.value = false
            onComplete(res)
        }
    }

    fun clearGpuCache(onComplete: (Result<Long>) -> Unit) {
        if (isBusy.value) return
        isBusy.value = true
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                modelFileManager.clearGpuCache()
            }
            val scanned = withContext(Dispatchers.IO) {
                modelFileManager.scanCatalog(SettingsDataStore.defaultCatalog())
            }
            storageSnapshot.value = scanned
            isBusy.value = false
            onComplete(res)
        }
    }

    fun markWelcomeSeen() {
        viewModelScope.launch { settingsDataStore.setWelcomeSeen() }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { settingsDataStore.setThemeMode(mode) }
    }

    fun setLanguageMode(mode: LanguageMode, onApplied: () -> Unit) {
        viewModelScope.launch {
            settingsDataStore.setLanguageMode(mode)
            onApplied()
        }
    }

    fun setGpuBackend(backend: GpuBackend) {
        viewModelScope.launch { settingsDataStore.setGpuBackend(backend) }
    }

    fun setTileSize(size: Int) {
        viewModelScope.launch { settingsDataStore.setTileSize(size) }
    }

    fun setShowTelemetry(show: Boolean) {
        viewModelScope.launch { settingsDataStore.setShowTelemetry(show) }
    }

    fun restoreDefaults(onRestored: () -> Unit) {
        viewModelScope.launch {
            settingsDataStore.restoreDefaults()
            onRestored()
        }
    }

    override fun onCleared() {
        downloadJob?.cancel()
        super.onCleared()
    }
}
