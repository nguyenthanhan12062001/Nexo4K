package com.nexo.ai4k.core.engine.api

import com.nexo.ai4k.core.model.ProcessingState
import kotlinx.coroutines.flow.Flow

interface ProcessingEngine {
    fun process(projectId: String): Flow<ProcessingState>
    fun cancel() {}
}
