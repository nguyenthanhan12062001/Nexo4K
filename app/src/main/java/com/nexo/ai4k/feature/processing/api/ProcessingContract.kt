package com.nexo.ai4k.feature.processing.api

import com.nexo.ai4k.core.model.DeviceTelemetry
import com.nexo.ai4k.core.model.ProcessingState

data class ProcessingScreenUiState(
    val processingState: ProcessingState = ProcessingState(
        progress = 0f,
        etaSeconds = 10,
        steps = emptyList(),
    ),
    val telemetry: DeviceTelemetry = DeviceTelemetry(),
    val showTelemetry: Boolean = true,
)
