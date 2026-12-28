package com.nexo.ai4k.core.engine.impl

import android.content.Context
import android.graphics.Bitmap
import com.nexo.ai4k.R
import com.nexo.ai4k.core.data.DeviceTelemetryReader
import com.nexo.ai4k.core.data.PhotoMediaHelper
import com.nexo.ai4k.core.data.ProjectRepository
import com.nexo.ai4k.core.data.SettingsDataStore
import com.nexo.ai4k.core.engine.api.NativeProgressListener
import com.nexo.ai4k.core.engine.api.PhotoNativeError
import com.nexo.ai4k.core.engine.api.PhotoProcessingException
import com.nexo.ai4k.core.engine.api.PhotoProcessor
import com.nexo.ai4k.core.engine.api.PhotoStageId
import com.nexo.ai4k.core.engine.api.ProcessingEngine
import com.nexo.ai4k.core.model.ContentType
import com.nexo.ai4k.core.model.EnhancementLevel
import com.nexo.ai4k.core.model.ExportFormat
import com.nexo.ai4k.core.model.ExportResolution
import com.nexo.ai4k.core.model.GpuBackend
import com.nexo.ai4k.core.model.MediaType
import com.nexo.ai4k.core.model.PhotoConfig
import com.nexo.ai4k.core.model.ProcessingState
import com.nexo.ai4k.core.model.Step
import com.nexo.ai4k.core.model.StepStatus
import android.os.SystemClock
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/**
 * Real native C++20 Photo Processing Engine.
 * Routes Photo projects directly through libnexo4k_native.so (JNI nativeProcessBitmapEx),
 * passing modelsRootDir, useGpu, adaptive tile/worker limits, and emitting live stage labels,
 * real chunk/step progress, real ETA, and honest backendUsed telemetry.
 */
class NativePhotoProcessingEngine(
    private val appContext: Context,
    private val localizedContext: Context,
    private val projectRepository: ProjectRepository,
    private val settingsDataStore: SettingsDataStore,
    private val videoFallbackEngine: ProcessingEngine,
) : PhotoProcessor, ProcessingEngine {

    private val activePreviewHandle = AtomicLong(0L)
    private val activeExportHandle = AtomicLong(0L)

    override fun renderPreview(
        source: Bitmap,
        config: PhotoConfig,
        tileSize: Int,
    ): Result<Bitmap> {
        val handle = NativePhotoBridge.createRequest()
        val prevHandle = activePreviewHandle.getAndSet(handle)
        if (prevHandle > 0L) {
            NativePhotoBridge.cancelRequest(prevHandle)
        }
        val modelsRoot = File(appContext.filesDir, "models").absolutePath
        NativePhotoBridge.loadPostShaderFromAssets(appContext)
        val adaptiveTile = DeviceTelemetryReader.computeAdaptiveTileSize(appContext, tileSize).coerceAtMost(512)
        val settings = runBlocking(Dispatchers.IO) { settingsDataStore.settingsFlow.first() }
        val useGpu = settings.gpuBackend != GpuBackend.CPU_FALLBACK && NativePhotoBridge.hasVulkanLoader()
        val dst = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        return try {
            NativePhotoBridge.processBitmap(
                srcBitmap = source,
                dstBitmap = dst,
                config = config,
                tileSize = adaptiveTile,
                previewMode = true,
                modelsRootDir = modelsRoot,
                useGpu = useGpu,
                requestHandle = handle,
            ).onFailure {
                dst.recycle()
            }
        } finally {
            activePreviewHandle.compareAndSet(handle, 0L)
            NativePhotoBridge.destroyRequest(handle)
        }
    }

    override fun cancelCurrent() {
        val exportHandle = activeExportHandle.get()
        if (exportHandle > 0L) {
            NativePhotoBridge.cancelRequest(exportHandle)
        } else {
            NativePhotoBridge.cancel()
        }
    }

    override fun process(projectId: String): Flow<ProcessingState> = channelFlow {
        val project = projectRepository.getProject(projectId)
        val isVideo = (project?.type == MediaType.VIDEO) || projectId.contains("video", ignoreCase = true)
        if (isVideo) {
            videoFallbackEngine.process(projectId).collect { send(it) }
            return@channelFlow
        }

        val savedConfig = projectRepository.getPhotoConfig(projectId)
        val config = savedConfig ?: PhotoConfig(
            projectId = projectId,
            photoUri = project?.thumbnailUri,
        )
        val settings = settingsDataStore.settingsFlow.first()

        enhancePhoto(
            projectId = projectId,
            config = config,
            tileSize = settings.tileSize,
        ).collect { send(it) }
    }

    override fun enhancePhoto(
        projectId: String,
        config: PhotoConfig,
        tileSize: Int,
    ): Flow<ProcessingState> = channelFlow {
        val stageOrder = buildStageOrder(config)
        val stageLabels = stageOrder.map { labelFor(it) }

        fun buildSteps(activeIdx: Int, completed: Boolean): List<Step> =
            stageLabels.mapIndexed { idx, label ->
                val status = when {
                    completed || idx < activeIdx -> StepStatus.DONE
                    idx == activeIdx -> StepStatus.RUNNING
                    else -> StepStatus.PENDING
                }
                Step(label = label, status = status)
            }

        send(
            ProcessingState(
                progress = 0.01f,
                etaSeconds = null,
                steps = buildSteps(0, completed = false),
                stageDetail = localizedContext.getString(R.string.native_stage_decoding),
            ),
        )

        var srcBitmap: Bitmap? = null
        var dstBitmap: Bitmap? = null
        val exportHandle = NativePhotoBridge.createRequest()
        activeExportHandle.set(exportHandle)
        try {
            if (config.photoUri.isNullOrBlank() || config.photoUri.startsWith("drawable://")) {
                send(
                    ProcessingState(
                        progress = 0f,
                        etaSeconds = null,
                        steps = buildSteps(0, completed = false),
                        errorMessage = localizedContext.getString(R.string.photo_pick_required_msg),
                    ),
                )
                return@channelFlow
            }

            val settings = settingsDataStore.settingsFlow.first()
            val useGpu = settings.gpuBackend != GpuBackend.CPU_FALLBACK && NativePhotoBridge.hasVulkanLoader()
            val adaptiveTile = DeviceTelemetryReader.computeAdaptiveTileSize(appContext, tileSize)
            val adaptiveWorkers = DeviceTelemetryReader.computeAdaptiveWorkerLimit(appContext)
            val maxDecodeEdge = PhotoMediaHelper.computeMaxDecodeEdge(appContext, config.exportResolution)
            val availRam = DeviceTelemetryReader.readAvailableRamGb(appContext)
            val maxOutputEdge = when {
                availRam < 2.2f -> 4096
                availRam >= 6.0f && config.exportResolution == ExportResolution.UHD_12K -> 12288
                else -> 7680
            }

            // Decode safely with EXIF orientation & memory-budgeted edge (no hardcoded 2048px cap on 8GB/12GB+ RAM)
            srcBitmap = PhotoMediaHelper.decodeOrientedBitmap(
                context = appContext,
                uriString = config.photoUri,
                maxLongEdge = maxDecodeEdge,
            ).getOrThrow()

            val (dstW, dstH) = PhotoMediaHelper.computeTargetDimensions(
                srcWidth = srcBitmap.width,
                srcHeight = srcBitmap.height,
                resolution = config.exportResolution,
                maxLongEdge = maxOutputEdge,
            )
            val modelsRoot = File(appContext.filesDir, "models").absolutePath
            val wantsFaceRestore = (config.contentType == ContentType.PORTRAIT || config.contentType == ContentType.AUTO) &&
                config.codeFormerWeight > 0.05f &&
                OnnxFaceRestorer.isCodeFormerAvailable(modelsRoot)
            val wantsF16 = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
                !wantsFaceRestore &&
                availRam >= 3.0f &&
                dstW.toLong() * dstH.toLong() <= 24_000_000L &&
                (config.exportFormat == ExportFormat.PNG_16 ||
                    config.exportFormat == ExportFormat.TIFF_16 ||
                    config.exportFormat == ExportFormat.JPEG_ULTRA_HDR)
            val dstConfig = if (wantsF16 && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                Bitmap.Config.RGBA_F16
            } else {
                Bitmap.Config.ARGB_8888
            }
            dstBitmap = Bitmap.createBitmap(dstW, dstH, dstConfig)

            val isRecreate = config.level == EnhancementLevel.RECREATE
            val sdStartMs = SystemClock.elapsedRealtime()
            val lastDiffusionStage = AtomicReference<PhotoStageId?>(null)
            val lastDiffusionState = AtomicReference<ProcessingState?>(null)
            fun formatLiveDiffusionDetail(workDone: Int, workTotal: Int): String {
                val elapsedSec = ((SystemClock.elapsedRealtime() - sdStartMs) / 1000L).toInt().coerceAtLeast(0)
                val live = NativePhotoBridge.getSdLiveStatus()
                if (live.isNotBlank()) {
                    return "$live · ${elapsedSec}s"
                }
                val fallback = localizedContext.getString(
                    R.string.native_stage_diffusion_step,
                    workDone,
                    workTotal,
                )
                return "$fallback · ${elapsedSec}s"
            }

            val listener = object : NativeProgressListener {
                override fun onProgress(
                    stageCode: Int,
                    stageIndex: Int,
                    stageCount: Int,
                    workDone: Int,
                    workTotal: Int,
                    overallProgress: Float,
                    etaSeconds: Int,
                ) {
                    val stage = PhotoStageId.fromNative(stageCode)
                    lastDiffusionStage.set(stage)
                    val mappedIdx = stageOrder.indexOf(stage).takeIf { it >= 0 }
                        ?: stageIndex.coerceIn(0, stageOrder.lastIndex)
                    val detail = when (stage) {
                        PhotoStageId.PREPARE -> "${srcBitmap?.width ?: 0}×${srcBitmap?.height ?: 0} → ${dstW}×${dstH}"
                        PhotoStageId.DIFFUSION -> formatLiveDiffusionDetail(workDone, workTotal)
                        PhotoStageId.FACE_RESTORE -> localizedContext.getString(R.string.native_stage_face_restore)
                        PhotoStageId.DENOISE,
                        PhotoStageId.UPSCALE,
                        PhotoStageId.SHARPEN_CAS -> localizedContext.getString(
                            R.string.native_stage_chunk_progress,
                            workDone,
                            workTotal,
                        )
                        PhotoStageId.HDR_COLOR -> localizedContext.getString(
                            R.string.native_stage_hdr_pass,
                            workDone,
                            workTotal,
                        )
                    }
                    val state = ProcessingState(
                        progress = (overallProgress * 0.94f).coerceIn(0.01f, 0.94f),
                        etaSeconds = etaSeconds.takeIf { it > 0 },
                        steps = buildSteps(mappedIdx, completed = false),
                        stageDetail = detail,
                    )
                    if (stage == PhotoStageId.DIFFUSION) {
                        lastDiffusionState.set(state)
                    }
                    trySend(state)
                }
            }

            NativePhotoBridge.setWorkerLimit(adaptiveWorkers)
            NativePhotoBridge.loadPostShaderFromAssets(appContext)
            val packId = if (isRecreate) "dreamshaper_sd15" else "core_sr"
            NativePhotoBridge.prepareModelCache(
                modelsRootDir = modelsRoot,
                packId = packId,
                useGpu = useGpu,
            )

            val sdStatusPoller = if (isRecreate) {
                launch(Dispatchers.IO) {
                    while (isActive) {
                        delay(750L)
                        val stage = lastDiffusionStage.get()
                        if (stage != null && stage != PhotoStageId.DIFFUSION) {
                            continue
                        }
                        val live = NativePhotoBridge.getSdLiveStatus()
                        if (live.isBlank()) {
                            continue
                        }
                        val elapsedSec = ((SystemClock.elapsedRealtime() - sdStartMs) / 1000L).toInt().coerceAtLeast(0)
                        val base = lastDiffusionState.get() ?: ProcessingState(
                            progress = 0.09f,
                            etaSeconds = null,
                            steps = buildSteps(
                                stageOrder.indexOf(PhotoStageId.DIFFUSION).coerceAtLeast(0),
                                completed = false,
                            ),
                        )
                        trySend(base.copy(stageDetail = "$live · ${elapsedSec}s"))
                    }
                }
            } else {
                null
            }

            val result = try {
                NativePhotoBridge.processBitmap(
                    srcBitmap = srcBitmap,
                    dstBitmap = dstBitmap,
                    config = config,
                    tileSize = adaptiveTile,
                    previewMode = false,
                    modelsRootDir = modelsRoot,
                    useGpu = useGpu,
                    sdResolution = if (availRam < 2.5f) 384 else 512,
                    requestHandle = exportHandle,
                    progressListener = listener,
                )
            } finally {
                sdStatusPoller?.cancel()
            }

            val processed = result.getOrThrow()
            var backendUsed = NativePhotoBridge.getLastBackendUsed().ifBlank { "AgX + OkLab NEON" }

            // Real ONNX Runtime Mobile CodeFormer + YuNet face restoration pass
            if (wantsFaceRestore &&
                processed.config == Bitmap.Config.ARGB_8888 &&
                !NativePhotoBridge.isRequestCancelled(exportHandle)
            ) {
                val faceStageIdx = stageOrder.indexOf(PhotoStageId.FACE_RESTORE).takeIf { it >= 0 }
                    ?: stageLabels.lastIndex
                send(
                    ProcessingState(
                        progress = 0.945f,
                        etaSeconds = 2,
                        steps = buildSteps(faceStageIdx, completed = false),
                        stageDetail = localizedContext.getString(R.string.native_stage_face_restore),
                    ),
                )
                val faceRes = OnnxFaceRestorer.restoreFacesInPlace(
                    targetBitmap = processed,
                    modelsRootDir = modelsRoot,
                    fidelityWeight = config.codeFormerWeight,
                    threads = adaptiveWorkers,
                    useNnapi = settings.gpuBackend != GpuBackend.CPU_FALLBACK,
                    isCancelled = { NativePhotoBridge.isRequestCancelled(exportHandle) },
                ).getOrNull()
                if (faceRes != null && faceRes.restoredFaces > 0) {
                    backendUsed = "$backendUsed + CodeFormer ONNX (${faceRes.usedDetector})"
                }
            }

            send(
                ProcessingState(
                    progress = 0.96f,
                    etaSeconds = 1,
                    steps = buildSteps(stageLabels.lastIndex, completed = false),
                    stageDetail = localizedContext.getString(R.string.native_stage_saving),
                ),
            )

            val savedUri = PhotoMediaHelper.saveInternalResult(
                context = appContext,
                bitmap = processed,
                projectId = projectId,
                format = config.exportFormat,
                quality = config.exportQuality,
                sourceUriString = config.photoUri,
            ).getOrThrow()

            val updatedConfig = config.copy(
                projectId = projectId,
                resultUri = savedUri,
                updatedAt = System.currentTimeMillis(),
            )
            projectRepository.savePhotoConfig(updatedConfig)
            projectRepository.updateThumbnail(projectId, savedUri)
            projectRepository.incrementFileCount(projectId)

            send(
                ProcessingState(
                    progress = 1f,
                    etaSeconds = 0,
                    steps = buildSteps(stageLabels.lastIndex, completed = true),
                    isCompleted = true,
                    stageDetail = "${processed.width}×${processed.height} · ${config.exportFormat.label} · $backendUsed",
                    resultUri = savedUri,
                ),
            )
        } catch (ce: CancellationException) {
            NativePhotoBridge.cancelRequest(exportHandle)
            throw ce
        } catch (pe: PhotoProcessingException) {
            val friendlyMsg = when (pe.error) {
                PhotoNativeError.MODEL_MISSING -> localizedContext.getString(R.string.native_error_model_missing)
                PhotoNativeError.RUNTIME_UNAVAILABLE -> localizedContext.getString(R.string.native_error_runtime_unavailable)
                PhotoNativeError.OUT_OF_MEMORY -> localizedContext.getString(R.string.native_error_oom)
                PhotoNativeError.CANCELLED -> localizedContext.getString(R.string.processing_cancel_title)
                else -> pe.message ?: localizedContext.getString(R.string.native_stage_error)
            }
            send(
                ProcessingState(
                    progress = 0f,
                    etaSeconds = null,
                    steps = buildSteps(0, completed = false),
                    errorMessage = friendlyMsg,
                ),
            )
        } catch (t: Throwable) {
            send(
                ProcessingState(
                    progress = 0f,
                    etaSeconds = null,
                    steps = buildSteps(0, completed = false),
                    errorMessage = t.message ?: localizedContext.getString(R.string.native_stage_error),
                ),
            )
        } finally {
            activeExportHandle.compareAndSet(exportHandle, 0L)
            NativePhotoBridge.destroyRequest(exportHandle)
            withContext(Dispatchers.Default) {
                srcBitmap?.takeIf { !it.isRecycled }?.recycle()
                dstBitmap?.takeIf { !it.isRecycled }?.recycle()
            }
        }
    }.flowOn(Dispatchers.Default)

    private fun buildStageOrder(config: PhotoConfig): List<PhotoStageId> = buildList {
        add(PhotoStageId.PREPARE)
        if (config.level == EnhancementLevel.RECREATE) {
            add(PhotoStageId.DIFFUSION)
        } else {
            add(PhotoStageId.DENOISE)
        }
        add(PhotoStageId.UPSCALE)
        if ((config.contentType == ContentType.PORTRAIT || config.contentType == ContentType.AUTO) &&
            config.codeFormerWeight > 0.05f
        ) {
            add(PhotoStageId.FACE_RESTORE)
        }
        add(PhotoStageId.HDR_COLOR)
        add(PhotoStageId.SHARPEN_CAS)
    }

    private fun labelFor(stage: PhotoStageId): String = when (stage) {
        PhotoStageId.PREPARE -> localizedContext.getString(R.string.native_stage_prepare)
        PhotoStageId.DENOISE -> localizedContext.getString(R.string.native_stage_denoise)
        PhotoStageId.DIFFUSION -> localizedContext.getString(R.string.native_stage_diffusion)
        PhotoStageId.UPSCALE -> localizedContext.getString(R.string.native_stage_upscale)
        PhotoStageId.FACE_RESTORE -> localizedContext.getString(R.string.native_stage_face_restore)
        PhotoStageId.HDR_COLOR -> localizedContext.getString(R.string.native_stage_hdr)
        PhotoStageId.SHARPEN_CAS -> localizedContext.getString(R.string.native_stage_cas)
    }
}
