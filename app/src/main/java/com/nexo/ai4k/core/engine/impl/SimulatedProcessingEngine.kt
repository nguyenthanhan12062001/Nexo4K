package com.nexo.ai4k.core.engine.impl

import com.nexo.ai4k.core.engine.api.ProcessingEngine
import com.nexo.ai4k.core.model.ProcessingState
import com.nexo.ai4k.core.model.Step
import com.nexo.ai4k.core.model.StepStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

class SimulatedProcessingEngine(
    private val stepLabels: List<String>,
    private val totalDurationMs: Long = 10_000L,
) : ProcessingEngine {

    override fun process(projectId: String): Flow<ProcessingState> = flow {
        val ticks = 50
        val tickDelay = totalDurationMs / ticks
        val stepCount = stepLabels.size.coerceAtLeast(1)

        for (i in 0..ticks) {
            val progress = i.toFloat() / ticks.toFloat()
            val etaSeconds = (((ticks - i) * tickDelay) / 1000L).toInt().coerceAtLeast(0)
            val activeStepIndex = (progress * stepCount).toInt().coerceAtMost(stepCount - 1)
            val isCompleted = i == ticks

            val steps = stepLabels.mapIndexed { index, label ->
                val status = when {
                    isCompleted || index < activeStepIndex -> StepStatus.DONE
                    index == activeStepIndex -> StepStatus.RUNNING
                    else -> StepStatus.PENDING
                }
                Step(label = label, status = status)
            }

            emit(
                ProcessingState(
                    progress = progress,
                    etaSeconds = if (isCompleted) 0 else etaSeconds,
                    steps = steps,
                    isCompleted = isCompleted,
                ),
            )
            if (!isCompleted) {
                delay(tickDelay)
            }
        }
    }
}
