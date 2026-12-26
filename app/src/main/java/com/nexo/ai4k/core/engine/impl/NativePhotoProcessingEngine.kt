package com.nexo.ai4k.core.engine.impl

import android.content.Context
import android.graphics.Bitmap
import com.nexo.ai4k.R
import com.nexo.ai4k.core.data.DeviceTelemetryReader
import com.nexo.ai4k.core.data.PhotoMediaHelper
import com.nexo.ai4k.core.data.ProjectRepository
import com.nexo.ai4k.core.data.SettingsDataStore
import com.nexo.ai4k.core.engine.api.NativeProgressListener
import com.nexo.ai4k.core.engine.api.PhotoProcessor
import com.nexo.ai4k.core.engine.api.PhotoStageId
import com.nexo.ai4k.core.engine.api.ProcessingEngine
import com.nexo.ai4k.core.model.MediaType
import com.nexo.ai4k.core.model.PhotoConfig
import com.nexo.ai4k.core.model.ProcessingState
import com.nexo.ai4k.core.model.Step
import com.nexo.ai4k.core.model.StepStatus
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext

/**
 * Real native C++20 Photo Processing Engine.
 * Routes Photo projects directly through libnexo4k_native.so (JNI), emitting live stage labels,
 * real chunk/tile progress, real ETA, and saving the output image file to app storage + Room.
 * Falls back to SimulatedProcessingEngine only for Video projects until the native Video phase.
 */
class NativePhotoProcessingEngine(
    private val appContext: Context,
    private val localizedContext: Context,
    private val projectRepository: ProjectRepository,
    private val settingsDataStore: SettingsDataStore,
    private val videoFallbackEngine: ProcessingEngine,
) : PhotoProcessor, ProcessingEngine {

    private val stageOrder = listOf(
        PhotoStageId.PREPARE,
        PhotoStageId.DENOISE,
        PhotoStageId.UPSCALE,
        PhotoStageId.HDR_COLOR,
        PhotoStageId.SHARPEN_CAS,
    )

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
        val dst = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        return try {
            NativePhotoBridge.processBitmap(
                srcBitmap = source,
                dstBitmap = dst,
                config = config,
                tileSize = tileSize,
                previewMode = true,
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

            // Decode safely with EXIF orientation (cap input decode at 2048px for predictable RAM on mobile)
            srcBitmap = PhotoMediaHelper.decodeOrientedBitmap(
                context = appContext,
                uriString = config.photoUri,
                maxLongEdge = 2048,
            ).getOrThrow()

            val (dstW, dstH) = PhotoMediaHelper.computeTargetDimensions(
                srcWidth = srcBitmap.width,
                srcHeight = srcBitmap.height,
                resolution = config.exportResolution,
            )
            dstBitmap = Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888)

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
                    val detail = when (stage) {
                        PhotoStageId.PREPARE -> "${srcBitmap?.width ?: 0}×${srcBitmap?.height ?: 0} → ${dstW}×${dstH}"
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
                    trySend(
                        ProcessingState(
                            progress = (overallProgress * 0.94f).coerceIn(0.01f, 0.94f),
                            etaSeconds = etaSeconds.takeIf { it > 0 },
                            steps = buildSteps(stageIndex, completed = false),
                            stageDetail = detail,
                        ),
                    )
                }
            }

            NativePhotoBridge.setWorkerLimit(DeviceTelemetryReader.readMaxWorkerCount())
            val modelsRoot = File(appContext.filesDir, "models").absolutePath
            val packId = if (config.level == com.nexo.ai4k.core.model.EnhancementLevel.RECREATE) "dreamshaper_sd15" else "core_sr"
            NativePhotoBridge.prepareModelCache(
                modelsRootDir = modelsRoot,
                packId = packId,
                useGpu = NativePhotoBridge.hasVulkanLoader(),
            )

            val result = NativePhotoBridge.processBitmap(
                srcBitmap = srcBitmap,
                dstBitmap = dstBitmap,
                config = config,
                tileSize = tileSize,
                previewMode = false,
                requestHandle = exportHandle,
                progressListener = listener,
            )

            val processed = result.getOrThrow()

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
                    stageDetail = "${processed.width}×${processed.height} · ${config.exportFormat.label}",
                    resultUri = savedUri,
                ),
            )
        } catch (ce: CancellationException) {
            NativePhotoBridge.cancelRequest(exportHandle)
            throw ce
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

    private fun labelFor(stage: PhotoStageId): String = when (stage) {
        PhotoStageId.PREPARE -> localizedContext.getString(R.string.native_stage_prepare)
        PhotoStageId.DENOISE -> localizedContext.getString(R.string.native_stage_denoise)
        PhotoStageId.UPSCALE -> localizedContext.getString(R.string.native_stage_upscale)
        PhotoStageId.HDR_COLOR -> localizedContext.getString(R.string.native_stage_hdr)
        PhotoStageId.SHARPEN_CAS -> localizedContext.getString(R.string.native_stage_cas)
    }
}
