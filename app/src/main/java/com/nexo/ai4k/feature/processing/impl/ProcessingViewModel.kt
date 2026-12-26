package com.nexo.ai4k.feature.processing.impl

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexo.ai4k.core.data.DeviceTelemetryReader
import com.nexo.ai4k.core.engine.api.PhotoProcessor
import com.nexo.ai4k.core.engine.api.ProcessingEngine
import com.nexo.ai4k.core.model.DeviceTelemetry
import com.nexo.ai4k.feature.processing.api.ProcessingScreenUiState
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class ProcessingViewModel(
    private val appContext: Context,
    private val engine: ProcessingEngine,
) : ViewModel() {

    private val totalRamGb: Float = DeviceTelemetryReader.readTotalRamGb(appContext)
    private val initialRamGb: Float = DeviceTelemetryReader.readUsedRamGb(appContext)
    private val initialRatio: Float = (initialRamGb / totalRamGb).coerceIn(0.08f, 0.96f)

    private val _uiState = MutableStateFlow(
        ProcessingScreenUiState(
            telemetry = DeviceTelemetry(
                usedRamGb = initialRamGb,
                temperatureCelsius = DeviceTelemetryReader.readTemperatureCelsius(appContext),
                gpuLabel = DeviceTelemetryReader.readGpuLabel(),
                chartSamples = listOf(initialRatio, initialRatio),
            ),
        ),
    )
    val uiState: StateFlow<ProcessingScreenUiState> = _uiState.asStateFlow()

    private var job: Job? = null

    fun start(projectId: String, showTelemetry: Boolean) {
        if (job?.isActive == true) return
        _uiState.update { it.copy(showTelemetry = showTelemetry) }
        job = viewModelScope.launch {
            engine.process(projectId)
                .catch { error ->
                    _uiState.update { current ->
                        current.copy(
                            processingState = current.processingState.copy(
                                errorMessage = error.message ?: "Processing error",
                            ),
                        )
                    }
                }
                .collect { state ->
                    val ram = DeviceTelemetryReader.readUsedRamGb(appContext)
                    val temp = DeviceTelemetryReader.readTemperatureCelsius(appContext)
                    val ramSample = (ram / totalRamGb).coerceIn(0.08f, 0.96f)
                    _uiState.update { current ->
                        val updatedSamples = (current.telemetry.chartSamples + ramSample).takeLast(28)
                        current.copy(
                            processingState = state,
                            telemetry = current.telemetry.copy(
                                usedRamGb = ram,
                                temperatureCelsius = temp,
                                chartSamples = updatedSamples,
                            ),
                        )
                    }
                }
        }
    }

    fun cancelTask() {
        engine.cancel()
        if (engine is PhotoProcessor) {
            engine.cancelCurrent()
        }
        job?.cancel()
        job = null
    }

    override fun onCleared() {
        cancelTask()
        super.onCleared()
    }
}
