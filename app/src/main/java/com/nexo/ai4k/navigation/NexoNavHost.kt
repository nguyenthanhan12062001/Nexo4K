package com.nexo.ai4k.navigation

import android.content.Intent
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.nexo.ai4k.R
import com.nexo.ai4k.core.designsystem.components.NexoBottomDestination
import com.nexo.ai4k.core.di.NexoAppContainer
import com.nexo.ai4k.core.model.MediaType
import androidx.compose.material3.SnackbarHostState
import com.nexo.ai4k.feature.about.impl.AboutScreen
import com.nexo.ai4k.feature.create.api.CreateEffect
import com.nexo.ai4k.feature.create.impl.CreateScreen
import com.nexo.ai4k.feature.create.impl.CreateViewModel
import com.nexo.ai4k.feature.photo.impl.PhotoStudioScreen
import com.nexo.ai4k.feature.photo.impl.PhotoStudioSheets
import com.nexo.ai4k.feature.photo.impl.PhotoStudioViewModel
import com.nexo.ai4k.feature.processing.impl.ProcessingScreen
import com.nexo.ai4k.feature.processing.impl.ProcessingViewModel
import com.nexo.ai4k.feature.projects.impl.ProjectsScreen
import com.nexo.ai4k.feature.projects.impl.ProjectsViewModel
import com.nexo.ai4k.feature.settings.impl.GeneralSettingsScreen
import com.nexo.ai4k.feature.settings.impl.ModelsScreen
import com.nexo.ai4k.feature.settings.impl.SettingsViewModel
import com.nexo.ai4k.feature.video.impl.VideoStudioScreen
import com.nexo.ai4k.feature.video.impl.VideoStudioViewModel
import com.nexo.ai4k.feature.welcome.impl.WelcomeScreen

object NexoRoutes {
    const val WELCOME = "welcome"
    const val PROJECTS = "projects"
    const val CREATE = "create"
    const val PHOTO = "photo/{projectId}"
    const val VIDEO = "video/{projectId}"
    const val PROCESSING = "processing/{projectId}"
    const val MODELS = "settings/models"
    const val GENERAL = "settings/general"
    const val ABOUT = "settings/about"

    fun photo(projectId: String = "default_photo") = "photo/$projectId"
    fun video(projectId: String = "default_video") = "video/$projectId"
    fun processing(projectId: String = "default_photo") = "processing/$projectId"
}

@Composable
fun NexoNavHost(
    container: NexoAppContainer,
    settingsViewModel: SettingsViewModel,
    startDestination: String,
    onLanguageChanged: () -> Unit,
) {
    val navController = rememberNavController()
    val context = LocalContext.current
    val settingsState by settingsViewModel.uiState.collectAsStateWithLifecycle()

    val projectsViewModel: ProjectsViewModel = viewModel {
        ProjectsViewModel(container.projectRepository, container.settingsDataStore)
    }

    val navigateBottomTab: (NexoBottomDestination, NexoBottomDestination) -> Unit = { current, target ->
        if (current != target) {
            val route = when (target) {
                NexoBottomDestination.PROJECTS -> NexoRoutes.PROJECTS
                NexoBottomDestination.CREATE -> NexoRoutes.CREATE
                NexoBottomDestination.PHOTO -> NexoRoutes.photo()
                NexoBottomDestination.VIDEO -> NexoRoutes.video()
                NexoBottomDestination.SETTINGS -> NexoRoutes.MODELS
            }
            navController.navigate(route) {
                popUpTo(NexoRoutes.PROJECTS) {
                    saveState = true
                }
                launchSingleTop = true
                restoreState = true
            }
        }
    }

    NavHost(
        navController = navController,
        startDestination = startDestination,
    ) {
        composable(NexoRoutes.WELCOME) {
            WelcomeScreen(
                onGetStarted = {
                    settingsViewModel.markWelcomeSeen()
                    navController.navigate(NexoRoutes.PROJECTS) {
                        popUpTo(NexoRoutes.WELCOME) { inclusive = true }
                    }
                },
            )
        }

        composable(NexoRoutes.PROJECTS) {
            val projectsState by projectsViewModel.uiState.collectAsStateWithLifecycle()
            ProjectsScreen(
                uiState = projectsState,
                onFilterChange = projectsViewModel::setFilter,
                onToggleSearch = projectsViewModel::toggleSearch,
                onSearchQueryChange = projectsViewModel::updateSearchQuery,
                onOpenProject = { project ->
                    if (project.type == MediaType.PHOTO) {
                        navController.navigate(NexoRoutes.photo(project.id))
                    } else {
                        navController.navigate(NexoRoutes.video(project.id))
                    }
                },
                onCreateProject = { type ->
                    val defaultName = if (type == MediaType.PHOTO) {
                        context.getString(R.string.nav_photo)
                    } else {
                        context.getString(R.string.nav_video)
                    }
                    projectsViewModel.createProject(type, defaultName) { created ->
                        if (type == MediaType.PHOTO) {
                            navController.navigate(NexoRoutes.photo(created.id))
                        } else {
                            navController.navigate(NexoRoutes.video(created.id))
                        }
                    }
                },
                onRenameProject = projectsViewModel::renameProject,
                onDeleteProject = projectsViewModel::deleteProject,
                onBottomNavSelect = { dest ->
                    navigateBottomTab(NexoBottomDestination.PROJECTS, dest)
                },
            )
        }

        composable(NexoRoutes.CREATE) { entry ->
            val vm: CreateViewModel = viewModel(entry) {
                CreateViewModel(
                    appContext = context.applicationContext,
                    projectRepository = container.projectRepository,
                    settingsDataStore = container.settingsDataStore,
                )
            }
            val createState by vm.uiState.collectAsStateWithLifecycle()
            val snackbarHostState = remember { SnackbarHostState() }
            LaunchedEffect(settingsState.modelPacks) {
                vm.refreshAssets()
            }
            LaunchedEffect(vm) {
                vm.effects.collect { effect ->
                    when (effect) {
                        is CreateEffect.ShowMessage -> snackbarHostState.showSnackbar(effect.message)
                        is CreateEffect.OpenPhotoStudio -> navController.navigate(NexoRoutes.photo(effect.projectId))
                        is CreateEffect.ShareImage -> {
                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                type = effect.mimeType
                                putExtra(Intent.EXTRA_STREAM, effect.uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(
                                Intent.createChooser(
                                    shareIntent,
                                    context.getString(R.string.photo_share_chooser_title),
                                ),
                            )
                        }
                        CreateEffect.OpenModels -> navController.navigate(NexoRoutes.MODELS)
                    }
                }
            }
            CreateScreen(
                uiState = createState,
                snackbarHostState = snackbarHostState,
                onEvent = vm::onEvent,
                onOpenModels = { navController.navigate(NexoRoutes.MODELS) },
                onBottomNavSelect = { dest ->
                    navigateBottomTab(NexoBottomDestination.CREATE, dest)
                },
            )
        }

        composable(
            route = NexoRoutes.PHOTO,
            arguments = listOf(navArgument("projectId") { type = NavType.StringType }),
        ) { entry ->
            val projectId = entry.arguments?.getString("projectId") ?: "default_photo"
            val vm: PhotoStudioViewModel = viewModel(entry) {
                PhotoStudioViewModel(
                    appContext = context.applicationContext,
                    projectRepository = container.projectRepository,
                    settingsDataStore = container.settingsDataStore,
                )
            }
            LaunchedEffect(projectId) { vm.bindProject(projectId) }
            val state by vm.uiState.collectAsStateWithLifecycle()
            val hasSd15 = settingsState.modelPacks.any { it.id == "dreamshaper_sd15" && it.hasRequiredFiles }
            val hasCodeFormer = settingsState.modelPacks.any { it.id == "face_codeformer" && it.hasRequiredFiles }

            PhotoStudioScreen(
                uiState = state,
                onBackClick = {
                    if (!navController.popBackStack()) {
                        navigateBottomTab(NexoBottomDestination.PHOTO, NexoBottomDestination.PROJECTS)
                    }
                },
                onPickPhotoUri = { uri, onErr -> vm.importPickedPhoto(uri, onErr) },
                onToggleAfter = vm::setShowingAfter,
                onContentTypeChange = vm::setContentType,
                onLevelChange = vm::setLevel,
                onOpenSheet = vm::openSheet,
                onSaveClick = { done -> vm.exportToGallery(done) },
                onShareClick = {
                    vm.shareEnhancedPhoto { res ->
                        res.onSuccess { (uri, mime) ->
                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                type = mime
                                putExtra(Intent.EXTRA_STREAM, uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(
                                Intent.createChooser(
                                    shareIntent,
                                    context.getString(R.string.photo_share_chooser_title),
                                ),
                            )
                        }.onFailure { err ->
                            Toast.makeText(
                                context,
                                context.getString(R.string.photo_share_error_msg, err.message ?: ""),
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                },
                hasSd15Model = hasSd15,
                hasCodeFormerModel = hasCodeFormer,
                onOpenModels = { navController.navigate(NexoRoutes.MODELS) },
                onProcessClick = {
                    vm.flushConfigBeforeProcessing {
                        navController.navigate(NexoRoutes.processing(projectId))
                    }
                },
                onBottomNavSelect = { dest ->
                    navigateBottomTab(NexoBottomDestination.PHOTO, dest)
                },
                sheetsContent = {
                    PhotoStudioSheets(
                        state = state,
                        viewModel = vm,
                        hasSd15Model = hasSd15,
                        hasCodeFormerModel = hasCodeFormer,
                        onOpenModels = { navController.navigate(NexoRoutes.MODELS) },
                    )
                },
            )
        }

        composable(
            route = NexoRoutes.VIDEO,
            arguments = listOf(navArgument("projectId") { type = NavType.StringType }),
        ) { entry ->
            val projectId = entry.arguments?.getString("projectId") ?: "default_video"
            val vm: VideoStudioViewModel = viewModel(entry) {
                VideoStudioViewModel(
                    appContext = context.applicationContext,
                    projectRepository = container.projectRepository,
                )
            }
            LaunchedEffect(projectId) { vm.bindProject(projectId) }
            val state by vm.uiState.collectAsStateWithLifecycle()
            val hasRife = settingsState.modelPacks.any { it.id == "video_rife" && it.hasRequiredFiles }

            VideoStudioScreen(
                uiState = state,
                hasRifeModel = hasRife,
                onBackClick = {
                    if (!navController.popBackStack()) {
                        navigateBottomTab(NexoBottomDestination.VIDEO, NexoBottomDestination.PROJECTS)
                    }
                },
                onOpenSettings = { navController.navigate(NexoRoutes.GENERAL) },
                onOpenModels = { navController.navigate(NexoRoutes.MODELS) },
                onPickVideoUri = vm::importPickedVideo,
                onTogglePlay = vm::togglePlaying,
                onSetPlaying = vm::setPlaying,
                onSeek = vm::setPlaybackProgress,
                onToggleAfter = vm::setShowingAfter,
                onSharpenChange = vm::setSharpenAndDeband,
                onHdrChange = vm::setHdrBoost,
                onInterpolateChange = vm::setInterpolate60Fps,
                onHevcRowClick = { vm.setShowHevcSheet(true) },
                onDismissHevcSheet = { vm.setShowHevcSheet(false) },
                onResolutionSelect = vm::setOutputResolution,
                onHevcToggle = vm::setExportHevc10Bit,
                onKeepAudioToggle = vm::setKeepOriginalAudio,
                onBitrateChange = vm::setBitrateMbps,
                onFullscreenToggle = vm::setShowFullscreenDialog,
                onSaveClick = { done -> vm.exportToGallery(done) },
                onShareClick = {
                    vm.shareVideo { res ->
                        res.onSuccess { uri ->
                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "video/mp4"
                                putExtra(Intent.EXTRA_STREAM, uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(
                                Intent.createChooser(
                                    shareIntent,
                                    context.getString(R.string.video_share_chooser_title),
                                ),
                            )
                        }.onFailure { err ->
                            Toast.makeText(
                                context,
                                context.getString(R.string.video_share_error_msg, err.message ?: ""),
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                },
                onProcessClick = {
                    vm.flushConfigBeforeProcessing {
                        navController.navigate(NexoRoutes.processing(projectId))
                    }
                },
                onExtractFrameClick = { onResult ->
                    vm.extractCurrentFrameToPhoto { res ->
                        onResult(res)
                        res.onSuccess { photoProjectId ->
                            Toast.makeText(
                                context,
                                context.getString(R.string.video_extract_done),
                                Toast.LENGTH_SHORT,
                            ).show()
                            navController.navigate(NexoRoutes.photo(photoProjectId))
                        }
                    }
                },
                onBottomNavSelect = { dest ->
                    navigateBottomTab(NexoBottomDestination.VIDEO, dest)
                },
            )
        }

        composable(
            route = NexoRoutes.PROCESSING,
            arguments = listOf(navArgument("projectId") { type = NavType.StringType }),
        ) { entry ->
            val projectId = entry.arguments?.getString("projectId") ?: "default_photo"
            val engine = remember(context) { container.createProcessingEngine(context) }
            val vm: ProcessingViewModel = viewModel(entry) {
                ProcessingViewModel(context.applicationContext, engine)
            }
            LaunchedEffect(projectId, settingsState.settings.showTelemetry) {
                vm.start(projectId, settingsState.settings.showTelemetry)
            }
            val state by vm.uiState.collectAsStateWithLifecycle()

            ProcessingScreen(
                uiState = state,
                onCancelConfirmed = {
                    vm.cancelTask()
                    navController.popBackStack()
                },
                onDoneBack = { navController.popBackStack() },
            )
        }

        composable(NexoRoutes.MODELS) {
            LaunchedEffect(Unit) { settingsViewModel.refreshModelStorage() }
            ModelsScreen(
                uiState = settingsState,
                onBackClick = {
                    if (!navController.popBackStack()) {
                        navigateBottomTab(NexoBottomDestination.SETTINGS, NexoBottomDestination.PROJECTS)
                    }
                },
                onOpenGeneralSettings = { navController.navigate(NexoRoutes.GENERAL) },
                onOpenAbout = { navController.navigate(NexoRoutes.ABOUT) },
                onDownloadPack = settingsViewModel::downloadModelPack,
                onCancelDownload = settingsViewModel::cancelModelDownload,
                onImportModelFile = settingsViewModel::importModelFile,
                onDeletePack = settingsViewModel::deleteModelPack,
                onDeleteAllModels = settingsViewModel::deleteAllModels,
                onClearGpuCache = settingsViewModel::clearGpuCache,
                onBottomNavSelect = { dest ->
                    navigateBottomTab(NexoBottomDestination.SETTINGS, dest)
                },
            )
        }

        composable(NexoRoutes.GENERAL) {
            LaunchedEffect(Unit) { settingsViewModel.refreshSocProfile() }
            GeneralSettingsScreen(
                uiState = settingsState,
                onBackClick = { navController.popBackStack() },
                onThemeSelect = settingsViewModel::setThemeMode,
                onLanguageSelect = { mode ->
                    settingsViewModel.setLanguageMode(mode) { onLanguageChanged() }
                },
                onBackendSelect = settingsViewModel::setGpuBackend,
                onTileSizeSelect = settingsViewModel::setTileSize,
                onShowTelemetryChange = settingsViewModel::setShowTelemetry,
                onApplySnap778gProfile = { settingsViewModel.applySnap778gProfile() },
                onRunBenchmark = { settingsViewModel.runMicroBenchmark() },
                onRestoreDefaults = {
                    settingsViewModel.restoreDefaults { onLanguageChanged() }
                },
            )
        }

        composable(NexoRoutes.ABOUT) {
            AboutScreen(
                onBackClick = { navController.popBackStack() },
            )
        }
    }
}
