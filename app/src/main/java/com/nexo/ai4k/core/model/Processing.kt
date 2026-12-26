package com.nexo.ai4k.core.model

enum class StepStatus {
    PENDING,
    RUNNING,
    DONE,
}

data class Step(
    val label: String,
    val status: StepStatus,
)

data class ProcessingState(
    val progress: Float,
    val etaSeconds: Int?,
    val steps: List<Step>,
    val isCompleted: Boolean = false,
    val errorMessage: String? = null,
    val stageDetail: String? = null,
    val resultUri: String? = null,
)

data class DeviceTelemetry(
    val usedRamGb: Float = 0f,
    val temperatureCelsius: Int = 0,
    val gpuLabel: String = "Adreno",
    val chartSamples: List<Float> = emptyList(),
)
