package com.nexo.ai4k

import android.content.ComponentCallbacks2
import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.nexo.ai4k.core.data.LocaleHelper
import com.nexo.ai4k.core.designsystem.theme.Nexo4KTheme
import com.nexo.ai4k.core.di.NexoAppContainer
import com.nexo.ai4k.core.engine.impl.NativePhotoBridge
import com.nexo.ai4k.core.engine.impl.OnnxFaceRestorer
import com.nexo.ai4k.feature.settings.impl.SettingsViewModel
import com.nexo.ai4k.navigation.NexoNavHost
import com.nexo.ai4k.navigation.NexoRoutes
import kotlinx.coroutines.flow.first

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrapContext(newBase))
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        ) {
            NativePhotoBridge.releaseVulkanPostCache()
            NativePhotoBridge.releaseModelCache()
            OnnxFaceRestorer.releaseCache()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = NexoAppContainer(applicationContext)

        setContent {
            val settingsViewModel: SettingsViewModel = viewModel {
                SettingsViewModel(
                    container.settingsDataStore,
                    container.modelFileManager,
                    container.modelDownloader,
                    applicationContext,
                )
            }
            val settingsState by settingsViewModel.uiState.collectAsStateWithLifecycle()

            var startDestination by remember { mutableStateOf<String?>(null) }
            LaunchedEffect(Unit) {
                val initial = container.settingsDataStore.settingsFlow.first()
                startDestination = if (initial.hasSeenWelcome) {
                    NexoRoutes.PROJECTS
                } else {
                    NexoRoutes.WELCOME
                }
            }

            Nexo4KTheme(themeMode = settingsState.settings.themeMode) {
                val resolvedStart = startDestination
                if (resolvedStart == null) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.background),
                    )
                } else {
                    NexoNavHost(
                        container = container,
                        settingsViewModel = settingsViewModel,
                        startDestination = resolvedStart,
                        onLanguageChanged = { recreate() },
                    )
                }
            }
        }
    }
}
