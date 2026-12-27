package com.nexo.ai4k.feature.settings.impl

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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.ViewComfy
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.nexo.ai4k.R
import com.nexo.ai4k.core.designsystem.components.NexoTopBar
import com.nexo.ai4k.core.designsystem.components.SelectableIconTile
import com.nexo.ai4k.core.designsystem.components.SettingRow
import com.nexo.ai4k.core.designsystem.theme.Nexo4KTheme
import com.nexo.ai4k.core.designsystem.theme.NexoTheme
import com.nexo.ai4k.core.model.GpuBackend
import com.nexo.ai4k.core.model.LanguageMode
import com.nexo.ai4k.core.model.ThemeMode
import com.nexo.ai4k.feature.settings.api.SettingsUiState
import kotlinx.coroutines.launch

@Composable
fun GeneralSettingsScreen(
    uiState: SettingsUiState,
    onBackClick: () -> Unit,
    onThemeSelect: (ThemeMode) -> Unit,
    onLanguageSelect: (LanguageMode) -> Unit,
    onBackendSelect: (GpuBackend) -> Unit,
    onTileSizeSelect: (Int) -> Unit,
    onShowTelemetryChange: (Boolean) -> Unit,
    onApplySnap778gProfile: () -> Unit = {},
    onRunBenchmark: () -> Unit = {},
    onRestoreDefaults: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val resetMsg = stringResource(R.string.settings_reset_done)
    val snapAppliedMsg = stringResource(R.string.settings_snap778g_applied_msg)

    var showBackendDialog by remember { mutableStateOf(false) }
    var showTileDialog by remember { mutableStateOf(false) }
    var showResetDialog by remember { mutableStateOf(false) }

    val settings = uiState.settings

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            NexoTopBar(
                title = stringResource(R.string.settings_title),
                onBackClick = onBackClick,
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Giao diện
            Text(
                text = stringResource(R.string.settings_section_theme),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onBackground,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SelectableIconTile(
                    label = stringResource(R.string.settings_theme_light),
                    icon = Icons.Rounded.LightMode,
                    selected = settings.themeMode == ThemeMode.LIGHT,
                    onClick = { onThemeSelect(ThemeMode.LIGHT) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("theme_light"),
                )
                SelectableIconTile(
                    label = stringResource(R.string.settings_theme_dark),
                    icon = Icons.Rounded.DarkMode,
                    selected = settings.themeMode == ThemeMode.DARK,
                    onClick = { onThemeSelect(ThemeMode.DARK) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("theme_dark"),
                )
                SelectableIconTile(
                    label = stringResource(R.string.settings_theme_system),
                    icon = Icons.Rounded.Settings,
                    selected = settings.themeMode == ThemeMode.SYSTEM,
                    onClick = { onThemeSelect(ThemeMode.SYSTEM) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("theme_system"),
                )
            }

            // Ngôn ngữ
            Text(
                text = stringResource(R.string.settings_section_language),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onBackground,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SelectableIconTile(
                    label = stringResource(R.string.settings_lang_vi),
                    icon = Icons.Rounded.Language,
                    selected = settings.languageMode == LanguageMode.VIETNAMESE,
                    onClick = { onLanguageSelect(LanguageMode.VIETNAMESE) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("lang_vi"),
                )
                SelectableIconTile(
                    label = stringResource(R.string.settings_lang_en),
                    icon = Icons.Rounded.Language,
                    selected = settings.languageMode == LanguageMode.ENGLISH,
                    onClick = { onLanguageSelect(LanguageMode.ENGLISH) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("lang_en"),
                )
                SelectableIconTile(
                    label = stringResource(R.string.settings_lang_system),
                    icon = Icons.Rounded.Settings,
                    selected = settings.languageMode == LanguageMode.SYSTEM,
                    onClick = { onLanguageSelect(LanguageMode.SYSTEM) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("lang_system"),
                )
            }

            // Hiệu năng
            Text(
                text = stringResource(R.string.settings_section_performance),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onBackground,
            )

            // Real SoC hardware profile & adaptive tuning card
            val profile = uiState.socProfile
            if (profile != null) {
                val isOptimized = settings.gpuBackend == profile.recommendedBackend &&
                    settings.tileSize == profile.recommendedTileSize
                val simdLabel = if (profile.hasNeon) "${profile.abiLabel} · NEON" else profile.abiLabel
                val workerLabel = stringResource(
                    R.string.settings_soc_workers_max,
                    profile.optimalWorkers,
                    profile.temperatureCelsius,
                )
                val thermalLabel = when {
                    profile.thermalThrottled || profile.thermalStatusCode >= 2 ->
                        stringResource(R.string.settings_soc_thermal_throttled)
                    profile.thermalStatusCode == 1 || profile.temperatureCelsius >= 39 ->
                        stringResource(R.string.settings_soc_thermal_warm)
                    else ->
                        stringResource(R.string.settings_soc_thermal_normal)
                }
                val ramAvailStr = String.format("%.1f", profile.availableRamGb)
                val ramTotalStr = String.format("%.1f", profile.totalRamGb)
                val vulkanState = if (profile.hasVulkanLoader) "OK" else "N/A"
                val ncnnState = if (profile.hasNcnnRuntime) "OK" else "N/A"
                val faceState = if (profile.hasFaceOnnxRuntime) "ONNX" else "Heuristic"
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(NexoTheme.extended.surfaceElevated)
                        .border(
                            1.dp,
                            if (profile.isSnapdragon778G) NexoTheme.extended.outlineActive else NexoTheme.extended.outlineSubtle,
                            RoundedCornerShape(12.dp),
                        )
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(NexoTheme.extended.primaryStart.copy(alpha = 0.28f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Bolt,
                                contentDescription = null,
                                tint = NexoTheme.extended.outlineActive,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = profile.chipLabel,
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = if (profile.isSnapdragon778G) {
                                    stringResource(R.string.settings_soc_badge_sm7325)
                                } else {
                                    "${profile.tierLabel} · $simdLabel"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = NexoTheme.extended.outlineActive,
                            )
                        }
                    }
                    Text(
                        text = stringResource(
                            R.string.settings_soc_details_fmt,
                            simdLabel,
                            workerLabel,
                            profile.preferredVideoEncoder,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = stringResource(
                            R.string.settings_soc_ram_fmt,
                            ramAvailStr,
                            ramTotalStr,
                            profile.tierLabel,
                            thermalLabel,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = stringResource(
                            R.string.settings_soc_runtimes_fmt,
                            vulkanState,
                            ncnnState,
                            profile.sdBackendLabel,
                            faceState,
                            profile.bigCoreCount,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (profile.lastBackendUsed.isNotBlank()) {
                        Text(
                            text = stringResource(
                                R.string.settings_soc_last_backend_fmt,
                                profile.lastBackendUsed,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = NexoTheme.extended.outlineActive,
                        )
                    }
                    Button(
                        onClick = {
                            onApplySnap778gProfile()
                            scope.launch { snackbarHostState.showSnackbar(snapAppliedMsg) }
                        },
                        enabled = !isOptimized,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("settings_apply_snap778g_button"),
                    ) {
                        Text(
                            text = if (isOptimized) {
                                stringResource(R.string.settings_snap778g_active)
                            } else {
                                stringResource(R.string.settings_snap778g_apply_cta, profile.recommendedTileSize)
                            },
                        )
                    }
                    OutlinedButton(
                        onClick = onRunBenchmark,
                        enabled = !uiState.isBenchmarking,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("settings_benchmark_button"),
                    ) {
                        if (uiState.isBenchmarking) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                color = NexoTheme.extended.outlineActive,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.settings_benchmark_running))
                        } else if (profile.benchmarkMpPerSec > 0f) {
                            Text(
                                stringResource(
                                    R.string.settings_benchmark_result_fmt,
                                    String.format("%.1f", profile.benchmarkMpPerSec),
                                ),
                            )
                        } else {
                            Text(stringResource(R.string.settings_benchmark_cta))
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SettingRow(
                    icon = Icons.Rounded.Memory,
                    label = stringResource(R.string.settings_backend_gpu),
                    value = settings.gpuBackend.displayName,
                    onClick = { showBackendDialog = true },
                    modifier = Modifier.testTag("settings_backend_row"),
                )
                SettingRow(
                    icon = Icons.Rounded.ViewComfy,
                    label = stringResource(R.string.settings_tile_size),
                    value = settings.tileSize.toString(),
                    onClick = { showTileDialog = true },
                    modifier = Modifier.testTag("settings_tile_row"),
                )
                SettingRow(
                    icon = Icons.Rounded.Speed,
                    label = stringResource(R.string.settings_show_telemetry),
                    showChevron = false,
                    checked = settings.showTelemetry,
                    onCheckedChange = onShowTelemetryChange,
                    modifier = Modifier.testTag("settings_telemetry_switch"),
                )
                Spacer(modifier = Modifier.height(4.dp))
                SettingRow(
                    icon = Icons.Rounded.RestartAlt,
                    label = stringResource(R.string.settings_reset_default),
                    onClick = { showResetDialog = true },
                    modifier = Modifier.testTag("settings_reset_row"),
                )
            }
        }
    }

    if (showBackendDialog) {
        AlertDialog(
            onDismissRequest = { showBackendDialog = false },
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text(stringResource(R.string.settings_backend_dialog_title)) },
            text = {
                Column {
                    GpuBackend.entries.forEach { backend ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clickable {
                                    onBackendSelect(backend)
                                    showBackendDialog = false
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = settings.gpuBackend == backend,
                                onClick = {
                                    onBackendSelect(backend)
                                    showBackendDialog = false
                                },
                            )
                            Text(
                                text = backend.displayName,
                                style = MaterialTheme.typography.bodyLarge,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showBackendDialog = false }) {
                    Text(stringResource(R.string.action_ok))
                }
            },
        )
    }

    if (showTileDialog) {
        val options = listOf(128, 256, 384, 512, 1024)
        AlertDialog(
            onDismissRequest = { showTileDialog = false },
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text(stringResource(R.string.settings_tile_dialog_title)) },
            text = {
                Column {
                    options.forEach { tile ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clickable {
                                    onTileSizeSelect(tile)
                                    showTileDialog = false
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = settings.tileSize == tile,
                                onClick = {
                                    onTileSizeSelect(tile)
                                    showTileDialog = false
                                },
                            )
                            Text(
                                text = "${tile}px",
                                style = MaterialTheme.typography.bodyLarge,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showTileDialog = false }) {
                    Text(stringResource(R.string.action_ok))
                }
            },
        )
    }

    if (showResetDialog) {
        AlertDialog(
            onDismissRequest = { showResetDialog = false },
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text(stringResource(R.string.settings_reset_confirm_title)) },
            text = { Text(stringResource(R.string.settings_reset_confirm_msg)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showResetDialog = false
                        onRestoreDefaults()
                        scope.launch { snackbarHostState.showSnackbar(resetMsg) }
                    },
                ) {
                    Text(
                        text = stringResource(R.string.action_confirm),
                        color = NexoTheme.extended.outlineActive,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 780)
@Composable
private fun GeneralSettingsScreenPreview() {
    Nexo4KTheme {
        GeneralSettingsScreen(
            uiState = SettingsUiState(),
            onBackClick = {},
            onThemeSelect = {},
            onLanguageSelect = {},
            onBackendSelect = {},
            onTileSizeSelect = {},
            onShowTelemetryChange = {},
            onRestoreDefaults = {},
        )
    }
}
