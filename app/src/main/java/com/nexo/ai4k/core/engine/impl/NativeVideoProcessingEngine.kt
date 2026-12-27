package com.nexo.ai4k.core.engine.impl

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.media.MediaMuxer
import android.os.Build
import com.nexo.ai4k.R
import com.nexo.ai4k.core.data.DeviceTelemetryReader
import com.nexo.ai4k.core.data.ProjectRepository
import com.nexo.ai4k.core.data.VideoMediaHelper
import com.nexo.ai4k.core.engine.api.ProcessingEngine
import com.nexo.ai4k.core.model.ProcessingState
import com.nexo.ai4k.core.model.Step
import com.nexo.ai4k.core.model.StepStatus
import com.nexo.ai4k.core.model.VideoConfig
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Real offline Video Processing Engine backed by:
 *  - MediaMetadataRetriever frame extraction
 *  - C++20 libnexo4k_native.so (Deband + HDR ACES + AMD CAS + 8×8 block-matching interpolation + BT.601 YUV420)
 *  - MediaCodec (H.265/HEVC when supported, honest fallback to H.264/AVC) + MediaMuxer
 *  - Lossless original audio track passthrough via MediaExtractor
 */
class NativeVideoProcessingEngine(
    private val appContext: Context,
    private val localizedContext: Context,
    private val projectRepository: ProjectRepository,
) : ProcessingEngine {

    private val cancelRequested = AtomicBoolean(false)

    override fun cancel() {
        cancelRequested.set(true)
    }

    override fun process(projectId: String): Flow<ProcessingState> = channelFlow {
        cancelRequested.set(false)

        val stepLabels = listOf(
            localizedContext.getString(R.string.video_stage_prepare),
            localizedContext.getString(R.string.video_stage_enhance),
            localizedContext.getString(R.string.video_stage_interpolate),
            localizedContext.getString(R.string.video_stage_encode),
        )

        fun buildSteps(activeIdx: Int, completed: Boolean): List<Step> =
            stepLabels.mapIndexed { idx, label ->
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
                stageDetail = localizedContext.getString(R.string.video_stage_reading_meta),
            ),
        )

        val config = projectRepository.getVideoConfig(projectId) ?: VideoConfig(projectId = projectId)
        val sourceUriStr = config.videoUri
        if (sourceUriStr.isNullOrBlank()) {
            send(
                ProcessingState(
                    progress = 0f,
                    etaSeconds = null,
                    steps = buildSteps(0, completed = false),
                    errorMessage = localizedContext.getString(R.string.video_error_no_source),
                ),
            )
            return@channelFlow
        }

        val metadata = VideoMediaHelper.readMetadata(appContext, sourceUriStr)
        if (metadata == null || metadata.durationMs <= 0L) {
            send(
                ProcessingState(
                    progress = 0f,
                    etaSeconds = null,
                    steps = buildSteps(0, completed = false),
                    errorMessage = localizedContext.getString(R.string.video_error_invalid_meta),
                ),
            )
            return@channelFlow
        }

        val (dstW, dstH) = VideoMediaHelper.computeVideoTargetDimensions(
            srcWidth = metadata.width,
            srcHeight = metadata.height,
            resolution = config.outputResolution,
        )
        val srcFps = metadata.frameRate.coerceIn(10f, 60f)
        val doInterpolate = config.interpolate60Fps && srcFps <= 45f
        val targetFps = if (doInterpolate) (srcFps * 2f).roundToInt().coerceIn(24, 60) else srcFps.roundToInt().coerceIn(15, 60)
        val stepIntervalUs = (1_000_000.0 / srcFps.toDouble()).toLong().coerceAtLeast(16_666L)
        val totalDurationUs = metadata.durationMs * 1000L
        val totalSourceFrames = ((totalDurationUs.toDouble() / stepIntervalUs.toDouble()).toInt()).coerceAtLeast(1)
        val totalOutputFrames = if (doInterpolate && totalSourceFrames > 1) {
            totalSourceFrames * 2 - 1
        } else {
            totalSourceFrames
        }
        val frameDurationUs = (1_000_000.0 / targetFps.toDouble()).toLong().coerceAtLeast(16_666L)

        val encoderCaps = VideoMediaHelper.detectEncoderCapabilities()
        val chosenMime = if (config.exportHevc10Bit && encoderCaps.supportsHevc) {
            MediaFormat.MIMETYPE_VIDEO_HEVC
        } else {
            MediaFormat.MIMETYPE_VIDEO_AVC
        }
        val codecSpec = selectVideoEncoder(chosenMime)
            ?: selectVideoEncoder(MediaFormat.MIMETYPE_VIDEO_AVC)
            ?: run {
                send(
                    ProcessingState(
                        progress = 0f,
                        etaSeconds = null,
                        steps = buildSteps(0, completed = false),
                        errorMessage = localizedContext.getString(R.string.video_error_no_encoder),
                    ),
                )
                return@channelFlow
            }

        val codecLabel = if (codecSpec.mimeType == MediaFormat.MIMETYPE_VIDEO_HEVC) "H.265/HEVC" else "H.264/AVC"
        val outputFile = VideoMediaHelper.createInternalVideoOutputFile(appContext, projectId)
        val yuvBuffer = ByteArray(dstW * dstH * 3 / 2)

        val retriever = MediaMetadataRetriever()
        var audioExtractor: MediaExtractor? = null
        var audioTrackFormat: MediaFormat? = null
        var audioTrackSrcIdx = -1

        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var videoTrackIdx = -1
        var audioTrackOutIdx = -1

        var prevEnhanced: Bitmap? = null
        var currEnhanced: Bitmap? = null
        var interpBitmap: Bitmap? = null
        var thumbSavedUri: String? = null
        var encodedFrames = 0
        val startWallMs = System.currentTimeMillis()
        val bufferInfo = MediaCodec.BufferInfo()

        fun ensureNotCancelled() {
            if (cancelRequested.get()) {
                throw CancellationException("Video processing cancelled by user")
            }
        }

        fun drainEncoder(endOfStream: Boolean) {
            val codec = encoder ?: return
            val mx = muxer ?: return
            if (endOfStream) {
                var eosQueued = false
                for (attempt in 0 until 20) {
                    val inputIndex = codec.dequeueInputBuffer(10_000L)
                    if (inputIndex >= 0) {
                        codec.queueInputBuffer(
                            inputIndex,
                            0,
                            0,
                            encodedFrames * frameDurationUs,
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                        )
                        eosQueued = true
                        break
                    }
                }
                if (!eosQueued) return
            }

            var tryAgainCount = 0
            while (true) {
                val outIndex = codec.dequeueOutputBuffer(bufferInfo, if (endOfStream) 10_000L else 0L)
                when {
                    outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (!endOfStream) break
                        tryAgainCount++
                        if (tryAgainCount >= 120) break
                    }
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (muxerStarted) error("Encoder output format changed twice")
                        videoTrackIdx = mx.addTrack(codec.outputFormat)
                        val aFmt = audioTrackFormat
                        if (aFmt != null) {
                            audioTrackOutIdx = runCatching { mx.addTrack(aFmt) }.getOrDefault(-1)
                        }
                        mx.start()
                        muxerStarted = true
                    }
                    outIndex >= 0 -> {
                        tryAgainCount = 0
                        val outBuf = codec.getOutputBuffer(outIndex)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                            bufferInfo.size = 0
                        }
                        if (bufferInfo.size > 0 && muxerStarted && outBuf != null) {
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            mx.writeSampleData(videoTrackIdx, outBuf, bufferInfo)
                        }
                        codec.releaseOutputBuffer(outIndex, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            break
                        }
                    }
                    else -> break
                }
            }
        }

        fun feedFrame(frameBitmap: Bitmap, ptsUs: Long) {
            ensureNotCancelled()
            val codec = encoder ?: return
            NativeVideoBridge.convertRgbaToYuv420(
                srcBitmap = frameBitmap,
                yuvOut = yuvBuffer,
                semiPlanar = codecSpec.semiPlanar,
            ).getOrThrow()

            var queued = false
            var attempts = 0
            while (!queued && attempts < 200) {
                ensureNotCancelled()
                val inIdx = codec.dequeueInputBuffer(10_000L)
                if (inIdx >= 0) {
                    val inBuf = codec.getInputBuffer(inIdx) ?: error("MediaCodec returned null input buffer")
                    inBuf.clear()
                    val copyLen = minOf(yuvBuffer.size, inBuf.remaining())
                    inBuf.put(yuvBuffer, 0, copyLen)
                    codec.queueInputBuffer(inIdx, 0, copyLen, ptsUs, 0)
                    queued = true
                } else {
                    drainEncoder(endOfStream = false)
                    attempts++
                }
            }
            if (!queued) {
                error("Video encoder input buffer timeout")
            }
            encodedFrames++
            drainEncoder(endOfStream = false)
        }

        try {
            val sourceUri = Uri.parse(sourceUriStr)
            VideoMediaHelper.setRetrieverDataSource(appContext, retriever, sourceUri)

            // Probe optional lossless audio track upfront before muxer.start()
            if (config.keepOriginalAudio && metadata.hasAudio) {
                runCatching {
                    val ex = MediaExtractor()
                    VideoMediaHelper.setExtractorDataSource(appContext, ex, sourceUri)
                    for (i in 0 until ex.trackCount) {
                        val fmt = ex.getTrackFormat(i)
                        val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                        if (mime.startsWith("audio/")) {
                            audioTrackSrcIdx = i
                            audioTrackFormat = fmt
                            ex.selectTrack(i)
                            audioExtractor = ex
                            break
                        }
                    }
                    if (audioExtractor == null) ex.release()
                }
            }

            val bitRateBps = (config.bitrateMbps.coerceIn(5, 60) * 1_000_000)
            val format = MediaFormat.createVideoFormat(codecSpec.mimeType, dstW, dstH).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, codecSpec.colorFormat)
                setInteger(MediaFormat.KEY_BIT_RATE, bitRateBps)
                setInteger(MediaFormat.KEY_FRAME_RATE, targetFps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                setInteger(MediaFormat.KEY_PRIORITY, 0)
                // Clock up hardware VPU encoder for peak batch throughput (not power-saving 30fps)
                runCatching { setInteger(MediaFormat.KEY_OPERATING_RATE, 240) }
            }

            // Saturate all online CPU cores via persistent dynamic work-stealing pool
            NativePhotoBridge.setWorkerLimit(DeviceTelemetryReader.readMaxWorkerCount())

            encoder = MediaCodec.createByCodecName(codecSpec.name).apply {
                configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                start()
            }
            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            val interpDst = if (doInterpolate) {
                Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888)
            } else {
                null
            }
            interpBitmap = interpDst

            val thumbFrameIndex = totalSourceFrames / 2
            var outPtsUs = 0L

            for (frameIdx in 0 until totalSourceFrames) {
                ensureNotCancelled()
                val timeUs = (frameIdx.toLong() * stepIntervalUs).coerceAtMost(totalDurationUs)
                val raw = extractFrameEvenRgba(retriever, timeUs, dstW, dstH)
                val enhanced = Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888)
                try {
                    NativeVideoBridge.enhanceFrame(
                        srcBitmap = raw,
                        dstBitmap = enhanced,
                        sharpenAndDeband = config.sharpenAndDeband,
                        hdrBoost = config.hdrBoost,
                    ).getOrThrow()
                } finally {
                    if (!raw.isRecycled) raw.recycle()
                }

                if (frameIdx == thumbFrameIndex && thumbSavedUri == null) {
                    thumbSavedUri = saveVideoThumbnail(enhanced, projectId)
                }

                val prev = prevEnhanced
                if (doInterpolate && prev != null && interpDst != null) {
                    val modelsRoot = java.io.File(appContext.filesDir, "models").absolutePath
                    NativeVideoBridge.interpolateFrameEx(
                        prevBitmap = prev,
                        currBitmap = enhanced,
                        dstBitmap = interpDst,
                        alpha = 0.5f,
                        modelsRootDir = modelsRoot,
                        useGpu = NativePhotoBridge.hasVulkanLoader(),
                    ).getOrThrow()
                    feedFrame(interpDst, outPtsUs)
                    outPtsUs += frameDurationUs
                }

                feedFrame(enhanced, outPtsUs)
                outPtsUs += frameDurationUs

                prev?.takeIf { !it.isRecycled }?.recycle()
                prevEnhanced = enhanced
                currEnhanced = null

                val frac = (encodedFrames.toFloat() / totalOutputFrames.toFloat()).coerceIn(0.02f, 0.90f)
                val elapsedSec = max(0.2f, (System.currentTimeMillis() - startWallMs) / 1000f)
                val rate = encodedFrames / elapsedSec
                val remaining = (totalOutputFrames - encodedFrames).coerceAtLeast(0)
                val eta = if (rate > 0.1f) (remaining / rate).roundToInt().coerceAtLeast(1) else null
                val stageIdx = if (doInterpolate && prev != null) 2 else 1

                send(
                    ProcessingState(
                        progress = frac,
                        etaSeconds = eta,
                        steps = buildSteps(stageIdx, completed = false),
                        stageDetail = localizedContext.getString(
                            R.string.video_stage_frame_progress,
                            encodedFrames,
                            totalOutputFrames,
                            codecLabel,
                        ),
                    ),
                )
            }

            ensureNotCancelled()
            send(
                ProcessingState(
                    progress = 0.93f,
                    etaSeconds = 1,
                    steps = buildSteps(3, completed = false),
                    stageDetail = localizedContext.getString(R.string.video_stage_muxing, codecLabel),
                ),
            )
            drainEncoder(endOfStream = true)

            // Copy lossless original audio samples if enabled & present
            val aEx = audioExtractor
            val mx = muxer
            if (aEx != null && mx != null && muxerStarted && audioTrackOutIdx >= 0) {
                val maxAudioBuf = runCatching {
                    audioTrackFormat?.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
                }.getOrNull()?.coerceAtLeast(64 * 1024) ?: (256 * 1024)
                val audioBuf = ByteBuffer.allocate(maxAudioBuf)
                val sampleInfo = MediaCodec.BufferInfo()
                while (true) {
                    ensureNotCancelled()
                    audioBuf.clear()
                    val size = aEx.readSampleData(audioBuf, 0)
                    if (size < 0) break
                    sampleInfo.offset = 0
                    sampleInfo.size = size
                    sampleInfo.presentationTimeUs = aEx.sampleTime.coerceAtLeast(0L)
                    sampleInfo.flags = aEx.sampleFlags
                    mx.writeSampleData(audioTrackOutIdx, audioBuf, sampleInfo)
                    if (!aEx.advance()) break
                }
            }

            runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            muxer = null
            muxerStarted = false

            val resultUri = Uri.fromFile(outputFile).toString()
            projectRepository.saveVideoConfig(
                config.copy(
                    projectId = projectId,
                    resultUri = resultUri,
                    updatedAt = System.currentTimeMillis(),
                ),
            )
            if (thumbSavedUri != null) {
                projectRepository.updateThumbnail(projectId, thumbSavedUri)
            }
            projectRepository.incrementFileCount(projectId)

            send(
                ProcessingState(
                    progress = 1f,
                    etaSeconds = 0,
                    steps = buildSteps(stepLabels.lastIndex, completed = true),
                    isCompleted = true,
                    stageDetail = "${dstW}×${dstH} · ${targetFps}fps · $codecLabel",
                    resultUri = resultUri,
                ),
            )
        } catch (ce: CancellationException) {
            runCatching { outputFile.delete() }
            throw ce
        } catch (t: Throwable) {
            runCatching { outputFile.delete() }
            send(
                ProcessingState(
                    progress = 0f,
                    etaSeconds = null,
                    steps = buildSteps(0, completed = false),
                    errorMessage = t.message ?: localizedContext.getString(R.string.video_stage_error),
                ),
            )
        } finally {
            runCatching { retriever.release() }
            runCatching { audioExtractor?.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            if (muxer != null) {
                if (muxerStarted) runCatching { muxer.stop() }
                runCatching { muxer.release() }
            }
            prevEnhanced?.takeIf { !it.isRecycled }?.recycle()
            currEnhanced?.takeIf { !it.isRecycled }?.recycle()
            interpBitmap?.takeIf { !it.isRecycled }?.recycle()
        }
    }.flowOn(Dispatchers.Default)

    private fun extractFrameEvenRgba(
        retriever: MediaMetadataRetriever,
        timeUs: Long,
        dstW: Int,
        dstH: Int,
    ): Bitmap {
        val raw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            retriever.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST, dstW, dstH)
        } else {
            retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
        } ?: retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            ?: error("Unable to read video frame at ${timeUs / 1000}ms")

        val resized = if (raw.width != dstW || raw.height != dstH) {
            Bitmap.createScaledBitmap(raw, dstW, dstH, true).also {
                if (it !== raw) raw.recycle()
            }
        } else {
            raw
        }

        return if (resized.config != Bitmap.Config.ARGB_8888) {
            resized.copy(Bitmap.Config.ARGB_8888, false).also {
                if (it !== resized) resized.recycle()
            }
        } else {
            resized
        }
    }

    private fun saveVideoThumbnail(bitmap: Bitmap, projectId: String): String? = runCatching {
        val dir = File(appContext.filesDir, "results").apply { mkdirs() }
        val safeId = projectId.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val file = File(dir, "${safeId}_vthumb_${System.currentTimeMillis()}.jpg")
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 88, out)
        }
        Uri.fromFile(file).toString()
    }.getOrNull()

    private data class EncoderSpec(
        val name: String,
        val mimeType: String,
        val colorFormat: Int,
        val semiPlanar: Boolean,
    )

    private fun selectVideoEncoder(mimeType: String): EncoderSpec? {
        val infos = runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos }.getOrNull()
            ?: return null
        val candidates = infos
            .filter { info ->
                info.isEncoder && info.supportedTypes.any { it.equals(mimeType, ignoreCase = true) }
            }
            .sortedBy { info ->
                val name = info.name
                val isSoftware = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    info.isSoftwareOnly
                } else {
                    name.startsWith("OMX.google.", ignoreCase = true) ||
                        name.startsWith("c2.android.", ignoreCase = true)
                }
                when {
                    DeviceTelemetryReader.isQualcommCodec(name) -> 0
                    !isSoftware -> 1
                    else -> 2
                }
            }
        // Prefer NV12 (SemiPlanar) first — native zero-swizzle input for Qualcomm Venus/Adreno 642L
        for (info in candidates) {
            val caps = runCatching { info.getCapabilitiesForType(mimeType) }.getOrNull() ?: continue
            val formats = caps.colorFormats
            if (formats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar)) {
                return EncoderSpec(
                    name = info.name,
                    mimeType = mimeType,
                    colorFormat = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar,
                    semiPlanar = true,
                )
            }
        }
        for (info in candidates) {
            val caps = runCatching { info.getCapabilitiesForType(mimeType) }.getOrNull() ?: continue
            if (caps.colorFormats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar)) {
                return EncoderSpec(
                    name = info.name,
                    mimeType = mimeType,
                    colorFormat = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar,
                    semiPlanar = false,
                )
            }
        }
        return null
    }
}
