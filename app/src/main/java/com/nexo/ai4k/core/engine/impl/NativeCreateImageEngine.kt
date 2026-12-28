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
import com.nexo.ai4k.core.engine.api.PhotoStageId
import com.nexo.ai4k.core.model.EnhancementLevel
import com.nexo.ai4k.core.model.ExportFormat
import com.nexo.ai4k.core.model.ExportResolution
import com.nexo.ai4k.core.model.GpuBackend
import com.nexo.ai4k.core.model.PhotoConfig
import com.nexo.ai4k.core.model.SdSampler
import com.nexo.ai4k.core.model.Txt2ImgConfig
import android.os.SystemClock
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class CreateGenerationProgress(
    val progress: Float = 0f,
    val step: Int = 0,
    val totalSteps: Int = 0,
    val etaSeconds: Int? = null,
    val stageDetail: String = "",
    val isCompleted: Boolean = false,
    val resultUri: String? = null,
    val resolvedSeed: Long = -1L,
    val outputWidth: Int = 0,
    val outputHeight: Int = 0,
    val backendUsed: String = "",
    val errorMessage: String? = null,
)

/**
 * End-to-end offline Text-to-Image engine:
 * 1. Runs `stable-diffusion.cpp` Txt2Img (with optional LCM-LoRA, Custom VAE, CLIP Skip, Hi-Res Fix).
 * 2. On low/mid RAM devices (e.g. 8GB SD 778G), releases `sd_ctx_t` before running NCNN Real-ESRGAN 2K/4K
 *    + CodeFormer ONNX + AgX HDR/CAS post-processing to prevent OOM.
 * 3. Persists the generated PNG and prompt/seed history into Room (`txt2img_configs`).
 */
class NativeCreateImageEngine(
    private val appContext: Context,
    private val localizedContext: Context,
    private val projectRepository: ProjectRepository,
    private val settingsDataStore: SettingsDataStore,
) {
    private val activeHandle = AtomicLong(0L)

    fun cancel() {
        val h = activeHandle.get()
        if (h > 0L) {
            NativePhotoBridge.cancelRequest(h)
        } else {
            NativePhotoBridge.cancel()
        }
    }

    fun generate(config: Txt2ImgConfig): Flow<CreateGenerationProgress> = channelFlow {
        val handle = NativePhotoBridge.createRequest()
        val prev = activeHandle.getAndSet(handle)
        if (prev > 0L) {
            NativePhotoBridge.cancelRequest(prev)
        }

        var sdBitmap: Bitmap? = null
        var upscaledBitmap: Bitmap? = null
        try {
            val modelsRoot = File(appContext.filesDir, "models").absolutePath
            val settings = settingsDataStore.settingsFlow.first()
            val availRam = DeviceTelemetryReader.readAvailableRamGb(appContext)
            val isLowMem = availRam < 2.6f || DeviceTelemetryReader.isLowMemory(appContext)
            val adaptiveWorkers = DeviceTelemetryReader.computeAdaptiveWorkerLimit(appContext)
            val adaptiveTile = DeviceTelemetryReader.computeAdaptiveTileSize(appContext, settings.tileSize)
            val useGpu = settings.gpuBackend != GpuBackend.CPU_FALLBACK && NativePhotoBridge.hasVulkanLoader()

            NativePhotoBridge.setWorkerLimit(adaptiveWorkers)

            val rawPrompt = config.prompt.trim()
            val effectivePrompt = if (config.autoEnhancePrompt) {
                if (rawPrompt.isBlank()) {
                    config.stylePreset.promptSuffix
                } else {
                    "$rawPrompt, ${config.stylePreset.promptSuffix}"
                }
            } else {
                rawPrompt
            }
            val effectiveNeg = if (config.autoEnhancePrompt) {
                val baseNeg = config.negativePrompt.trim().ifBlank { Txt2ImgConfig.DEFAULT_NEGATIVE_PROMPT }
                "$baseNeg, ${config.stylePreset.negativeBoost}"
            } else {
                config.negativePrompt.trim()
            }

            val baseW = config.aspectRatio.width
            val baseH = config.aspectRatio.height
            val targetGenW = if (config.enableHiResFix) ((baseW * 1.5f).roundToInt() / 64) * 64 else baseW
            val targetGenH = if (config.enableHiResFix) ((baseH * 1.5f).roundToInt() / 64) * 64 else baseH

            send(
                CreateGenerationProgress(
                    progress = 0.02f,
                    step = 0,
                    totalSteps = config.steps,
                    stageDetail = localizedContext.getString(R.string.create_stage_loading_model),
                ),
            )

            sdBitmap = Bitmap.createBitmap(targetGenW, targetGenH, Bitmap.Config.ARGB_8888)

            val hasPostUpscale = config.enableAutoUpscale4k
            val sdWeightInFlow = if (hasPostUpscale) 0.72f else 0.96f

            val sdStartMs = SystemClock.elapsedRealtime()
            val lastSnapshot = AtomicReference(
                CreateGenerationProgress(
                    progress = 0.02f,
                    step = 0,
                    totalSteps = config.steps,
                    stageDetail = localizedContext.getString(R.string.create_stage_loading_model),
                ),
            )
            fun formatLiveSdDetail(workDone: Int, workTotal: Int): String {
                val elapsedSec = ((SystemClock.elapsedRealtime() - sdStartMs) / 1000L).toInt().coerceAtLeast(0)
                val live = NativePhotoBridge.getSdLiveStatus().ifBlank {
                    if (workTotal > 0 && workDone > 0) {
                        localizedContext.getString(
                            R.string.create_stage_sampling_fmt,
                            workDone.coerceAtMost(workTotal),
                            workTotal,
                        )
                    } else {
                        localizedContext.getString(R.string.create_stage_loading_model)
                    }
                }
                return "$live · ${elapsedSec}s"
            }

            val sdListener = object : NativeProgressListener {
                override fun onProgress(
                    stageCode: Int,
                    stageIndex: Int,
                    stageCount: Int,
                    workDone: Int,
                    workTotal: Int,
                    overallProgress: Float,
                    etaSeconds: Int,
                ) {
                    val snapshot = CreateGenerationProgress(
                        progress = (overallProgress * sdWeightInFlow).coerceIn(0.02f, sdWeightInFlow),
                        step = workDone,
                        totalSteps = workTotal,
                        etaSeconds = etaSeconds.takeIf { it > 0 },
                        stageDetail = formatLiveSdDetail(workDone, workTotal),
                    )
                    lastSnapshot.set(snapshot)
                    trySend(snapshot)
                }
            }

            val statusPoller = launch(Dispatchers.IO) {
                while (isActive) {
                    delay(750L)
                    val snap = lastSnapshot.get()
                    trySend(
                        snap.copy(
                            stageDetail = formatLiveSdDetail(snap.step, snap.totalSteps),
                        ),
                    )
                }
            }

            val effectiveSampler = if (config.useLcmLora) SdSampler.LCM else config.sampler
            val sdResult = try {
                NativePhotoBridge.generateTextToImage(
                    dstBitmap = sdBitmap,
                    genWidth = baseW,
                    genHeight = baseH,
                    steps = config.steps,
                    cfgScale = config.cfgScale,
                    clipSkip = config.clipSkip,
                    samplerId = effectiveSampler.nativeId,
                    seed = config.seed,
                    useGpu = useGpu,
                    lowMemoryMode = isLowMem,
                    enableHiResFix = config.enableHiResFix,
                    hiResDenoise = config.hiResDenoise,
                    useLcmLora = config.useLcmLora || effectiveSampler == SdSampler.LCM,
                    lcmLoraWeight = config.lcmLoraWeight,
                    useCustomVae = config.useCustomVae,
                    prompt = effectivePrompt,
                    negativePrompt = effectiveNeg,
                    modelsRootDir = modelsRoot,
                    requestHandle = handle,
                    progressListener = sdListener,
                ).getOrThrow()
            } finally {
                statusPoller.cancel()
            }

            var finalBitmap = sdResult.bitmap
            var backendUsed = sdResult.backendUsed

            if (hasPostUpscale && !NativePhotoBridge.isRequestCancelled(handle)) {
                // Free SD context before loading Real-ESRGAN NCNN + CodeFormer ONNX on <=8GB phones.
                val ramAfterSd = DeviceTelemetryReader.readAvailableRamGb(appContext)
                if (ramAfterSd < 3.0f) {
                    NativePhotoBridge.releaseSdContext()
                }

                val targetLongEdge = computeSafeUpscaleEdge(
                    requested = config.upscaleResolution,
                    availRamGb = ramAfterSd,
                )
                val curMax = max(finalBitmap.width, finalBitmap.height).coerceAtLeast(1)
                val scale = max(1f, targetLongEdge.toFloat() / curMax.toFloat())
                val dstW = (finalBitmap.width * scale).roundToInt().coerceAtLeast(finalBitmap.width)
                val dstH = (finalBitmap.height * scale).roundToInt().coerceAtLeast(finalBitmap.height)

                upscaledBitmap = Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888)
                val postConfig = PhotoConfig(
                    contentType = config.stylePreset.recommendedContentType,
                    level = EnhancementLevel.ENHANCED,
                    sharpness = 0.52f,
                    denoise = 0.20f,
                    codeFormerWeight = if (config.enableFaceRestore) 0.65f else 0f,
                    hdrStrength = 0.42f,
                    clarity = 0.35f,
                    bloom = 0.18f,
                    deband = 0.35f,
                    vibrance = 0.14f,
                    exportResolution = config.upscaleResolution,
                    exportFormat = ExportFormat.PNG,
                    exportQuality = 96,
                )

                send(
                    CreateGenerationProgress(
                        progress = 0.75f,
                        step = config.steps,
                        totalSteps = config.steps,
                        stageDetail = localizedContext.getString(R.string.create_stage_upscale_4k),
                    ),
                )

                val postListener = object : NativeProgressListener {
                    override fun onProgress(
                        stageCode: Int,
                        stageIndex: Int,
                        stageCount: Int,
                        workDone: Int,
                        workTotal: Int,
                        overallProgress: Float,
                        etaSeconds: Int,
                    ) {
                        val stageName = when (PhotoStageId.fromNative(stageCode)) {
                            PhotoStageId.UPSCALE -> localizedContext.getString(R.string.create_stage_upscale_4k)
                            PhotoStageId.FACE_RESTORE -> localizedContext.getString(R.string.native_stage_face_restore)
                            PhotoStageId.HDR_COLOR, PhotoStageId.SHARPEN_CAS ->
                                localizedContext.getString(R.string.native_stage_hdr)
                            else -> localizedContext.getString(R.string.create_stage_upscale_4k)
                        }
                        trySend(
                            CreateGenerationProgress(
                                progress = (0.74f + overallProgress * 0.22f).coerceIn(0.74f, 0.96f),
                                step = workDone,
                                totalSteps = workTotal,
                                etaSeconds = etaSeconds.takeIf { it > 0 },
                                stageDetail = stageName,
                            ),
                        )
                    }
                }

                val postRes = NativePhotoBridge.processBitmap(
                    srcBitmap = finalBitmap,
                    dstBitmap = upscaledBitmap,
                    config = postConfig,
                    tileSize = adaptiveTile,
                    previewMode = false,
                    modelsRootDir = modelsRoot,
                    useGpu = useGpu,
                    requestHandle = handle,
                    progressListener = postListener,
                ).getOrThrow()

                val postBackend = NativePhotoBridge.getLastBackendUsed()
                if (postBackend.isNotBlank()) {
                    backendUsed = "$backendUsed → $postBackend"
                }

                if (config.enableFaceRestore && !NativePhotoBridge.isRequestCancelled(handle)) {
                    val faceRes = OnnxFaceRestorer.restoreFacesInPlace(
                        targetBitmap = postRes,
                        modelsRootDir = modelsRoot,
                        fidelityWeight = 0.65f,
                        threads = adaptiveWorkers,
                        useNnapi = settings.gpuBackend != GpuBackend.CPU_FALLBACK,
                        isCancelled = { NativePhotoBridge.isRequestCancelled(handle) },
                    ).getOrNull()
                    if (faceRes != null && faceRes.restoredFaces > 0) {
                        backendUsed = "$backendUsed + CodeFormer ONNX"
                    }
                }
                finalBitmap = postRes
            } else if (config.enableFaceRestore && !NativePhotoBridge.isRequestCancelled(handle)) {
                val faceRes = OnnxFaceRestorer.restoreFacesInPlace(
                    targetBitmap = finalBitmap,
                    modelsRootDir = modelsRoot,
                    fidelityWeight = 0.65f,
                    threads = adaptiveWorkers,
                    useNnapi = settings.gpuBackend != GpuBackend.CPU_FALLBACK,
                    isCancelled = { NativePhotoBridge.isRequestCancelled(handle) },
                ).getOrNull()
                if (faceRes != null && faceRes.restoredFaces > 0) {
                    backendUsed = "$backendUsed + CodeFormer ONNX"
                }
            }

            if (NativePhotoBridge.isRequestCancelled(handle)) {
                throw PhotoProcessingException(PhotoNativeError.CANCELLED, "Cancelled")
            }

            send(
                CreateGenerationProgress(
                    progress = 0.97f,
                    step = config.steps,
                    totalSteps = config.steps,
                    stageDetail = localizedContext.getString(R.string.native_stage_saving),
                ),
            )

            val savedUri = PhotoMediaHelper.saveInternalResult(
                context = appContext,
                bitmap = finalBitmap,
                projectId = "create_${config.id}",
                format = ExportFormat.PNG,
                quality = 100,
                sourceUriString = null,
            ).getOrThrow()

            val persisted = config.copy(
                lastSeedUsed = sdResult.resolvedSeed,
                resultUri = savedUri,
                backendUsed = backendUsed,
                updatedAt = System.currentTimeMillis(),
            )
            projectRepository.saveTxt2ImgConfig(persisted)

            send(
                CreateGenerationProgress(
                    progress = 1f,
                    step = config.steps,
                    totalSteps = config.steps,
                    etaSeconds = 0,
                    stageDetail = "${finalBitmap.width}×${finalBitmap.height} · $backendUsed",
                    isCompleted = true,
                    resultUri = savedUri,
                    resolvedSeed = sdResult.resolvedSeed,
                    outputWidth = finalBitmap.width,
                    outputHeight = finalBitmap.height,
                    backendUsed = backendUsed,
                ),
            )
        } catch (ce: CancellationException) {
            NativePhotoBridge.cancelRequest(handle)
            throw ce
        } catch (pe: PhotoProcessingException) {
            val msg = when (pe.error) {
                PhotoNativeError.MODEL_MISSING -> localizedContext.getString(R.string.create_missing_sd15_notice)
                PhotoNativeError.RUNTIME_UNAVAILABLE -> localizedContext.getString(R.string.native_error_runtime_unavailable)
                PhotoNativeError.OUT_OF_MEMORY -> localizedContext.getString(R.string.native_error_oom)
                PhotoNativeError.CANCELLED -> localizedContext.getString(R.string.processing_cancel_title)
                else -> pe.message ?: localizedContext.getString(R.string.native_stage_error)
            }
            send(
                CreateGenerationProgress(
                    errorMessage = msg,
                ),
            )
        } catch (t: Throwable) {
            send(
                CreateGenerationProgress(
                    errorMessage = t.message ?: localizedContext.getString(R.string.native_stage_error),
                ),
            )
        } finally {
            sdBitmap?.recycle()
            if (upscaledBitmap !== sdBitmap) {
                upscaledBitmap?.recycle()
            }
            activeHandle.compareAndSet(handle, 0L)
            NativePhotoBridge.destroyRequest(handle)
        }
    }.flowOn(Dispatchers.Default)

    private fun computeSafeUpscaleEdge(
        requested: ExportResolution,
        availRamGb: Float,
    ): Int {
        val rawTarget = when (requested) {
            ExportResolution.ORIGINAL -> 1024
            ExportResolution.P1024 -> 1024
            ExportResolution.QHD_2K -> 2048
            ExportResolution.UHD_4K -> 3840
            ExportResolution.UHD_8K, ExportResolution.UHD_12K -> 4096
        }
        return when {
            availRamGb in 0.1f..2.0f -> rawTarget.coerceAtMost(2048)
            availRamGb in 2.0f..3.5f -> rawTarget.coerceAtMost(3840)
            else -> rawTarget
        }
    }
}
