package com.nexo.ai4k.core.di

import android.content.Context
import com.nexo.ai4k.core.data.ModelDownloader
import com.nexo.ai4k.core.data.ModelFileManager
import com.nexo.ai4k.core.data.NexoDatabase
import com.nexo.ai4k.core.data.ProjectRepository
import com.nexo.ai4k.core.data.RoomProjectRepository
import com.nexo.ai4k.core.data.SettingsDataStore
import com.nexo.ai4k.core.engine.api.ProcessingEngine
import com.nexo.ai4k.core.engine.impl.NativePhotoProcessingEngine
import com.nexo.ai4k.core.engine.impl.NativeVideoProcessingEngine
import com.nexo.ai4k.core.model.MediaType
import com.nexo.ai4k.core.model.ProcessingState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow

class NexoAppContainer(context: Context) {
    private val appContext = context.applicationContext

    val database: NexoDatabase = NexoDatabase.getInstance(appContext)
    val projectRepository: ProjectRepository = RoomProjectRepository(
        dao = database.projectDao(),
        photoConfigDao = database.photoConfigDao(),
        videoConfigDao = database.videoConfigDao(),
        txt2ImgConfigDao = database.txt2ImgConfigDao(),
    )
    val settingsDataStore: SettingsDataStore = SettingsDataStore(appContext)
    val modelFileManager: ModelFileManager = ModelFileManager(appContext)
    val modelDownloader: ModelDownloader = ModelDownloader(appContext)

    fun createProcessingEngine(localizedContext: Context): ProcessingEngine {
        val videoEngine = NativeVideoProcessingEngine(
            appContext = appContext,
            localizedContext = localizedContext,
            projectRepository = projectRepository,
        )
        val photoEngine = NativePhotoProcessingEngine(
            appContext = appContext,
            localizedContext = localizedContext,
            projectRepository = projectRepository,
            settingsDataStore = settingsDataStore,
            videoFallbackEngine = videoEngine,
        )
        return CompositeProcessingEngine(
            projectRepository = projectRepository,
            photoEngine = photoEngine,
            videoEngine = videoEngine,
        )
    }

    private class CompositeProcessingEngine(
        private val projectRepository: ProjectRepository,
        private val photoEngine: NativePhotoProcessingEngine,
        private val videoEngine: NativeVideoProcessingEngine,
    ) : ProcessingEngine {

        override fun process(projectId: String): Flow<ProcessingState> = channelFlow {
            val project = projectRepository.getProject(projectId)
            val isVideo = (project?.type == MediaType.VIDEO) || projectId.contains("video", ignoreCase = true)
            if (isVideo) {
                videoEngine.process(projectId).collect { send(it) }
            } else {
                photoEngine.process(projectId).collect { send(it) }
            }
        }

        override fun cancel() {
            photoEngine.cancelCurrent()
            videoEngine.cancel()
        }
    }
}
