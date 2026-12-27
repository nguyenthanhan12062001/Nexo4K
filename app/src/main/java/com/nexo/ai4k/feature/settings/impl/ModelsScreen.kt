package com.nexo.ai4k.feature.settings.impl

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Cached
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.nexo.ai4k.BuildConfig
import com.nexo.ai4k.R
import com.nexo.ai4k.core.common.Formatters
import com.nexo.ai4k.core.data.ModelDownloadProgress
import com.nexo.ai4k.core.data.ModelFileManager
import com.nexo.ai4k.core.data.ModelImportResult
import com.nexo.ai4k.core.designsystem.components.NexoBottomBar
import com.nexo.ai4k.core.designsystem.components.NexoBottomDestination
import com.nexo.ai4k.core.designsystem.components.NexoLogoImage
import com.nexo.ai4k.core.designsystem.components.NexoTopBar
import com.nexo.ai4k.core.designsystem.components.SettingRow
import com.nexo.ai4k.core.designsystem.theme.Nexo4KTheme
import com.nexo.ai4k.core.designsystem.theme.NexoTheme
import com.nexo.ai4k.core.model.ModelPack
import com.nexo.ai4k.feature.settings.api.SettingsUiState
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelsScreen(
    uiState: SettingsUiState,
    onBackClick: () -> Unit,
    onOpenGeneralSettings: () -> Unit,
    onOpenAbout: () -> Unit,
    onDownloadPack: (ModelPack, (Result<ModelImportResult>) -> Unit) -> Unit,
    onCancelDownload: () -> Unit,
    onImportModelFile: (String, Uri, (Result<ModelImportResult>) -> Unit) -> Unit,
    onDeletePack: (String, (Result<Long>) -> Unit) -> Unit,
    onDeleteAllModels: ((Result<Long>) -> Unit) -> Unit,
    onClearGpuCache: ((Result<Long>) -> Unit) -> Unit,
    onBottomNavSelect: (NexoBottomDestination) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var showPacksSheet by remember { mutableStateOf(false) }
    var showReplacePickerDialog by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var showClearCacheDialog by remember { mutableStateOf(false) }
    var packToDelete by remember { mutableStateOf<ModelPack?>(null) }
    var pendingImportPackId by remember { mutableStateOf<String?>(null) }

    val importSuccessFmt = stringResource(R.string.models_import_success_msg)
    val importErrorFmt = stringResource(R.string.models_import_error_msg)
    val deletedMsgFmt = stringResource(R.string.models_deleted_real_msg)
    val cacheClearedFmt = stringResource(R.string.models_cache_cleared_real_msg)
    val openSourceErrMsg = stringResource(R.string.models_open_source_error)
    val downloadSuccessFmt = stringResource(R.string.models_download_success_msg)
    val downloadErrorFmt = stringResource(R.string.models_download_error_msg)

    val openSourceUrl: (String) -> Unit = { url ->
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            context.startActivity(intent)
        }.onFailure {
            scope.launch { snackbarHostState.showSnackbar(openSourceErrMsg) }
        }
    }

    val safLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        val targetPackId = pendingImportPackId
        pendingImportPackId = null
        if (uri != null && !targetPackId.isNullOrBlank()) {
            onImportModelFile(targetPackId, uri) { res ->
                scope.launch {
                    res.onSuccess { info ->
                        snackbarHostState.showSnackbar(
                            String.format(
                                importSuccessFmt,
                                info.importedFileCount,
                                ModelFileManager.formatBytes(info.totalBytes),
                                info.sha256Preview,
                            ),
                        )
                    }.onFailure { err ->
                        snackbarHostState.showSnackbar(
                            String.format(importErrorFmt, err.message ?: ""),
                        )
                    }
                }
            }
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            NexoTopBar(
                title = stringResource(R.string.models_screen_title),
                onBackClick = onBackClick,
            )
        },
        bottomBar = {
            NexoBottomBar(
                selected = NexoBottomDestination.SETTINGS,
                onSelect = onBottomNavSelect,
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (uiState.isModelOpBusy) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = NexoTheme.extended.outlineActive,
                )
            }

            // Hero card: Quản lý mô hình AI
            val cardShape = RoundedCornerShape(12.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(cardShape)
                    .background(MaterialTheme.colorScheme.surface)
                    .border(1.dp, NexoTheme.extended.outlineActive.copy(alpha = 0.7f), cardShape)
                    .clickable { showPacksSheet = true }
                    .padding(14.dp)
                    .testTag("models_hero_card"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(NexoTheme.extended.primaryGradient),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Memory,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(24.dp),
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.models_card_title),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = stringResource(
                            R.string.models_storage_format,
                            ModelFileManager.formatBytes(uiState.usedStorageBytes),
                            Formatters.formatStorageGb(uiState.totalStorageGb),
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // Core model actions (hero card opens packs sheet directly)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SettingRow(
                    icon = Icons.Rounded.SwapHoriz,
                    label = stringResource(R.string.models_row_replace),
                    onClick = { showReplacePickerDialog = true },
                    modifier = Modifier.testTag("models_replace_row"),
                )
                SettingRow(
                    icon = Icons.Rounded.DeleteOutline,
                    label = stringResource(R.string.models_row_delete),
                    iconContainerColor = NexoTheme.extended.danger.copy(alpha = 0.22f),
                    iconTint = NexoTheme.extended.danger,
                    onClick = { showDeleteDialog = true },
                    modifier = Modifier.testTag("models_delete_row"),
                )
                SettingRow(
                    icon = Icons.Rounded.Cached,
                    label = stringResource(R.string.models_row_clear_cache),
                    value = ModelFileManager.formatBytes(uiState.cacheBytes),
                    onClick = { showClearCacheDialog = true },
                    modifier = Modifier.testTag("models_clear_cache_row"),
                )
            }

            // Entry into General Settings (Screen 6)
            SettingRow(
                icon = Icons.Rounded.Tune,
                label = stringResource(R.string.models_general_entry),
                subtitle = stringResource(R.string.models_general_subtitle),
                onClick = onOpenGeneralSettings,
                modifier = Modifier.testTag("models_general_entry"),
            )

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = stringResource(R.string.models_app_info_header),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onBackground,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(cardShape)
                    .background(MaterialTheme.colorScheme.surface)
                    .border(1.dp, NexoTheme.extended.outlineSubtle.copy(alpha = 0.7f), cardShape)
                    .clickable(onClick = onOpenAbout)
                    .padding(14.dp)
                    .testTag("models_about_card"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NexoLogoImage(modifier = Modifier.size(46.dp))
                Spacer(modifier = Modifier.width(12.dp))
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.app_subtitle),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.models_version_format, BuildConfig.VERSION_NAME),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = stringResource(R.string.models_author_format, stringResource(R.string.app_author)),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }

    if (showPacksSheet) {
        ModalBottomSheet(
            onDismissRequest = { showPacksSheet = false },
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = stringResource(R.string.models_pack_sheet_title),
                    style = MaterialTheme.typography.titleLarge,
                )
                // Starter guide for users who don't know which model to pick
                val guideShape = RoundedCornerShape(12.dp)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(guideShape)
                        .background(NexoTheme.extended.outlineActive.copy(alpha = 0.12f))
                        .border(1.dp, NexoTheme.extended.outlineActive.copy(alpha = 0.45f), guideShape)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = NexoTheme.extended.outlineActive,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(R.string.models_guide_title),
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    Text(
                        text = stringResource(R.string.models_guide_body),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = stringResource(R.string.models_note_manual_import),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                    )
                }
                uiState.modelPacks.forEach { pack ->
                    val packProgress = uiState.activeDownload?.takeIf { it.packId == pack.id }
                    ModelPackRow(
                        pack = pack,
                        downloadProgress = packProgress,
                        anyDownloadActive = uiState.activeDownload != null,
                        onDownloadClick = {
                            onDownloadPack(pack) { res ->
                                scope.launch {
                                    res.onSuccess { info ->
                                        snackbarHostState.showSnackbar(
                                            String.format(
                                                downloadSuccessFmt,
                                                pack.name,
                                                info.importedFileCount,
                                                ModelFileManager.formatBytes(info.totalBytes),
                                            ),
                                        )
                                    }.onFailure { err ->
                                        snackbarHostState.showSnackbar(
                                            String.format(downloadErrorFmt, err.message ?: ""),
                                        )
                                    }
                                }
                            }
                        },
                        onCancelDownloadClick = onCancelDownload,
                        onOpenSourceClick = { openSourceUrl(pack.sourceUrl) },
                        onImportClick = {
                            pendingImportPackId = pack.id
                            safLauncher.launch(arrayOf("*/*"))
                        },
                        onDeleteClick = { packToDelete = pack },
                    )
                }
            }
        }
    }

    packToDelete?.let { target ->
        val packDeletedText = stringResource(R.string.models_pack_deleted_msg, target.name)
        AlertDialog(
            onDismissRequest = { packToDelete = null },
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text(stringResource(R.string.models_pack_delete_title)) },
            text = {
                Text(
                    stringResource(
                        R.string.models_pack_delete_msg,
                        target.name,
                        ModelFileManager.formatBytes(target.installedBytes),
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        packToDelete = null
                        onDeletePack(target.id) { res ->
                            scope.launch {
                                res.onSuccess {
                                    snackbarHostState.showSnackbar(packDeletedText)
                                }
                            }
                        }
                    },
                ) {
                    Text(
                        text = stringResource(R.string.action_delete),
                        color = NexoTheme.extended.danger,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { packToDelete = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    if (showReplacePickerDialog) {
        AlertDialog(
            onDismissRequest = { showReplacePickerDialog = false },
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text(stringResource(R.string.models_row_replace)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = stringResource(R.string.models_replace_real_msg),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    uiState.modelPacks.forEach { pack ->
                        TextButton(
                            onClick = {
                                showReplacePickerDialog = false
                                pendingImportPackId = pack.id
                                safLauncher.launch(arrayOf("*/*"))
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = pack.name,
                                color = NexoTheme.extended.outlineActive,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showReplacePickerDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text(stringResource(R.string.models_delete_confirm_title)) },
            text = { Text(stringResource(R.string.models_delete_confirm_msg)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteDialog = false
                        onDeleteAllModels { res ->
                            scope.launch {
                                val freed = res.getOrDefault(0L)
                                snackbarHostState.showSnackbar(
                                    String.format(deletedMsgFmt, ModelFileManager.formatBytes(freed)),
                                )
                            }
                        }
                    },
                ) {
                    Text(
                        text = stringResource(R.string.action_delete),
                        color = NexoTheme.extended.danger,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    if (showClearCacheDialog) {
        AlertDialog(
            onDismissRequest = { showClearCacheDialog = false },
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text(stringResource(R.string.models_cache_confirm_title)) },
            text = { Text(stringResource(R.string.models_cache_confirm_msg)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearCacheDialog = false
                        onClearGpuCache { res ->
                            scope.launch {
                                val freed = res.getOrDefault(0L)
                                snackbarHostState.showSnackbar(
                                    String.format(cacheClearedFmt, ModelFileManager.formatBytes(freed)),
                                )
                            }
                        }
                    },
                ) {
                    Text(stringResource(R.string.action_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearCacheDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

@Composable
private fun ModelPackRow(
    pack: ModelPack,
    downloadProgress: ModelDownloadProgress?,
    anyDownloadActive: Boolean,
    onDownloadClick: () -> Unit,
    onCancelDownloadClick: () -> Unit,
    onOpenSourceClick: () -> Unit,
    onImportClick: () -> Unit,
    onDeleteClick: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    val hasAnyFiles = pack.fileCount > 0 || pack.installedBytes > 0L
    val isDownloading = downloadProgress != null
    val useCaseRes = when (pack.id) {
        "core_sr" -> R.string.models_usecase_core_sr
        "face_codeformer" -> R.string.models_usecase_face_codeformer
        "pro_upscale" -> R.string.models_usecase_pro_upscale
        "dreamshaper_sd15" -> R.string.models_usecase_dreamshaper_sd15
        "sd15_lcm_lora" -> R.string.models_usecase_sd15_lcm_lora
        "sd15_vae" -> R.string.models_usecase_sd15_vae
        "video_rife" -> R.string.models_usecase_video_rife
        else -> null
    }
    val sizeLine = if (hasAnyFiles) {
        "${ModelFileManager.formatBytes(pack.installedBytes)} · ${pack.fileCount} file · ${pack.backendTag}"
    } else {
        "${Formatters.formatStorageGb(pack.sizeGb)} · ${pack.backendTag}"
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(NexoTheme.extended.surfaceElevated.copy(alpha = 0.6f))
            .border(
                width = 1.dp,
                color = if (pack.isRecommendedForPhoto || isDownloading) {
                    NexoTheme.extended.outlineActive.copy(alpha = 0.5f)
                } else {
                    NexoTheme.extended.outlineSubtle
                },
                shape = shape,
            )
            .padding(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = pack.name,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            if (pack.isRecommendedForPhoto) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(NexoTheme.extended.outlineActive.copy(alpha = 0.2f))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.models_guide_badge),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = NexoTheme.extended.outlineActive,
                    )
                }
            }
            when {
                pack.hasRequiredFiles -> {
                    Text(
                        text = stringResource(R.string.models_pack_installed),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = NexoTheme.extended.success,
                    )
                }
                hasAnyFiles -> {
                    Text(
                        text = stringResource(R.string.models_pack_incomplete),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = Color(0xFFFFB74D),
                    )
                }
            }
        }
        useCaseRes?.let { resId ->
            Text(
                text = stringResource(resId),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.88f),
            )
        }
        Text(
            text = sizeLine,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (pack.requiredFilesHint.isNotBlank()) {
            Text(
                text = stringResource(R.string.models_guide_files_prefix, pack.requiredFilesHint),
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
            )
        }
        if (downloadProgress != null) {
            Spacer(modifier = Modifier.height(2.dp))
            val fraction = downloadProgress.fraction
            if (fraction >= 0f && !downloadProgress.isResolving) {
                LinearProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier.fillMaxWidth().padding(end = 6.dp),
                    color = NexoTheme.extended.outlineActive,
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().padding(end = 6.dp),
                    color = NexoTheme.extended.outlineActive,
                )
            }
            val progressText = if (downloadProgress.isResolving) {
                stringResource(R.string.models_download_resolving)
            } else {
                val dl = ModelFileManager.formatBytes(downloadProgress.bytesDownloaded)
                val tot = if (downloadProgress.totalBytes > 0L) {
                    " / ${ModelFileManager.formatBytes(downloadProgress.totalBytes)}"
                } else {
                    ""
                }
                stringResource(
                    R.string.models_download_progress_fmt,
                    downloadProgress.fileIndex,
                    downloadProgress.fileCount,
                    downloadProgress.fileName,
                    dl + tot,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = progressText,
                    style = MaterialTheme.typography.labelSmall,
                    color = NexoTheme.extended.outlineActive,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onCancelDownloadClick,
                    modifier = Modifier.testTag("model_pack_cancel_${pack.id}"),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = null,
                        tint = NexoTheme.extended.danger,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(2.dp))
                    Text(
                        text = stringResource(R.string.action_cancel),
                        color = NexoTheme.extended.danger,
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End,
            ) {
                if (pack.sourceUrl.isNotBlank()) {
                    TextButton(
                        onClick = onOpenSourceClick,
                        modifier = Modifier.testTag("model_pack_source_${pack.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.OpenInNew,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(
                            text = stringResource(R.string.models_open_source_action),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                TextButton(
                    enabled = !anyDownloadActive,
                    onClick = onImportClick,
                    modifier = Modifier.testTag("model_pack_import_${pack.id}"),
                ) {
                    Text(
                        text = if (hasAnyFiles) {
                            stringResource(R.string.models_pack_add_action)
                        } else {
                            stringResource(R.string.models_pack_import_action)
                        },
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                if (pack.canDownloadInApp) {
                    TextButton(
                        enabled = !anyDownloadActive,
                        onClick = onDownloadClick,
                        modifier = Modifier.testTag("model_pack_download_${pack.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = null,
                            tint = NexoTheme.extended.outlineActive,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(
                            text = if (pack.hasRequiredFiles) {
                                stringResource(R.string.models_download_redownload_action)
                            } else {
                                stringResource(R.string.models_download_action)
                            },
                            color = NexoTheme.extended.outlineActive,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                if (hasAnyFiles) {
                    IconButton(
                        enabled = !anyDownloadActive,
                        onClick = onDeleteClick,
                        modifier = Modifier.testTag("model_pack_delete_${pack.id}"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = stringResource(R.string.action_delete),
                            tint = NexoTheme.extended.danger,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 780)
@Composable
private fun ModelsScreenPreview() {
    Nexo4KTheme {
        ModelsScreen(
            uiState = SettingsUiState(),
            onBackClick = {},
            onOpenGeneralSettings = {},
            onOpenAbout = {},
            onDownloadPack = { _, _ -> },
            onCancelDownload = {},
            onImportModelFile = { _, _, _ -> },
            onDeletePack = { _, _ -> },
            onDeleteAllModels = {},
            onClearGpuCache = {},
        )
    }
}
