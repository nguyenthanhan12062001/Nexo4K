package com.nexo.ai4k.core.engine.api

import android.graphics.Bitmap
import com.nexo.ai4k.core.model.PhotoConfig
import com.nexo.ai4k.core.model.ProcessingState
import kotlinx.coroutines.flow.Flow

enum class PhotoStageId(val nativeCode: Int) {
    PREPARE(0),
    DENOISE(1),
    UPSCALE(2),
    HDR_COLOR(3),
    SHARPEN_CAS(4),
    DIFFUSION(5),
    FACE_RESTORE(6),
    ;

    companion object {
        fun fromNative(code: Int): PhotoStageId =
            entries.firstOrNull { it.nativeCode == code } ?: PREPARE
    }
}

enum class PhotoNativeError(val nativeCode: Int) {
    CANCELLED(1),
    INVALID_BITMAP(2),
    UNSUPPORTED_FORMAT(3),
    OUT_OF_MEMORY(4),
    INTERNAL_ERROR(5),
    IO_ERROR(6),
    MODEL_MISSING(7),
    RUNTIME_UNAVAILABLE(8),
    ;

    companion object {
        fun fromNative(code: Int): PhotoNativeError =
            entries.firstOrNull { it.nativeCode == code } ?: INTERNAL_ERROR
    }
}

class PhotoProcessingException(
    val error: PhotoNativeError,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

data class PhotoProgressUpdate(
    val stage: PhotoStageId,
    val stageIndex: Int,
    val stageCount: Int,
    val workDone: Int,
    val workTotal: Int,
    val overallProgress: Float,
    val etaSeconds: Int,
)

data class PhotoEnhanceResult(
    val resultUri: String,
    val width: Int,
    val height: Int,
    val elapsedMs: Long,
)

interface NativeProgressListener {
    fun onProgress(
        stageCode: Int,
        stageIndex: Int,
        stageCount: Int,
        workDone: Int,
        workTotal: Int,
        overallProgress: Float,
        etaSeconds: Int,
    )
}

interface PhotoProcessor {
    fun renderPreview(
        source: Bitmap,
        config: PhotoConfig,
        tileSize: Int,
    ): Result<Bitmap>

    fun enhancePhoto(
        projectId: String,
        config: PhotoConfig,
        tileSize: Int,
    ): Flow<ProcessingState>

    fun cancelCurrent()
}
