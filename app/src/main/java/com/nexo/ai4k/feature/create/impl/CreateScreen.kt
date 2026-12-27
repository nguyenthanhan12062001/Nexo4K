package com.nexo.ai4k.feature.create.impl

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.nexo.ai4k.R
import com.nexo.ai4k.core.designsystem.components.GradientButton
import com.nexo.ai4k.core.designsystem.components.NexoBottomBar
import com.nexo.ai4k.core.designsystem.components.NexoBottomDestination
import com.nexo.ai4k.core.designsystem.components.NexoTopBar
import com.nexo.ai4k.core.designsystem.components.SelectablePill
import com.nexo.ai4k.core.designsystem.components.rememberBottomBarScrollState
import com.nexo.ai4k.core.designsystem.theme.NexoTheme
import com.nexo.ai4k.core.model.CreateStylePreset
import com.nexo.ai4k.core.model.SdAspectRatio
import com.nexo.ai4k.feature.create.api.CreateUiEvent
import com.nexo.ai4k.feature.create.api.CreateUiState
import kotlin.math.roundToInt

@Composable
fun CreateScreen(
    uiState: CreateUiState,
    snackbarHostState: SnackbarHostState,
    onEvent: (CreateUiEvent) -> Unit,
    onOpenModels: () -> Unit,
    onBottomNavSelect: (NexoBottomDestination) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scrollState = rememberScrollState()
    val bottomBarScroll = rememberBottomBarScrollState(scrollState)
    val density = LocalDensity.current
    val navBarSpacerHeight = if (bottomBarScroll.barHeightPx > 0) {
        with(density) { bottomBarScroll.barHeightPx.toDp() }
    } else {
        68.dp
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.padding(bottom = 148.dp),
            )
        },
        topBar = {
            NexoTopBar(
                title = stringResource(R.string.create_title),
                actions = {
                    IconButton(
                        onClick = onOpenModels,
                        modifier = Modifier.testTag("create_models_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Memory,
                            contentDescription = stringResource(R.string.create_open_models_cta),
                            tint = MaterialTheme.colorScheme.onBackground,
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding())
                .nestedScroll(bottomBarScroll.nestedScrollConnection),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // Model readiness strip or missing-SD15 alert
                if (!uiState.hasSd15Model) {
                    MissingSd15Banner(onOpenModels = onOpenModels)
                } else {
                    AssetReadinessPills(
                        hasSd15 = uiState.hasSd15Model,
                        hasLcm = uiState.hasLcmLoraModel,
                        hasVae = uiState.hasCustomVaeModel,
                        hasSr = uiState.hasSrModel,
                    )
                }

                // Live progress or completed result card
                if (uiState.isGenerating) {
                    CreateGenerationProgressCard(
                        uiState = uiState,
                        onCancel = { onEvent(CreateUiEvent.CancelGeneration) },
                    )
                } else if (uiState.hasResult) {
                    CreateResultCard(
                        uiState = uiState,
                        onEvent = onEvent,
                    )
                }

                // Error notice if last generation failed
                uiState.errorMessage?.let { err ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(NexoTheme.extended.danger.copy(alpha = 0.14f))
                            .border(1.dp, NexoTheme.extended.danger.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = NexoTheme.extended.danger,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = { onEvent(CreateUiEvent.DismissError) }) {
                            Icon(
                                imageVector = Icons.Rounded.Clear,
                                contentDescription = stringResource(R.string.cd_close),
                                tint = NexoTheme.extended.danger,
                            )
                        }
                    }
                }

                // Prompt Input Card
                PromptComposerCard(
                    prompt = uiState.config.prompt,
                    autoEnhance = uiState.config.autoEnhancePrompt,
                    onEvent = onEvent,
                )

                // Style Preset Row
                StylePresetSection(
                    selected = uiState.config.stylePreset,
                    onSelect = { onEvent(CreateUiEvent.SelectStylePreset(it)) },
                )

                // Aspect Ratio Chips
                AspectRatioSection(
                    selected = uiState.config.aspectRatio,
                    onSelect = { onEvent(CreateUiEvent.SelectAspectRatio(it)) },
                )

                // Speed / Quality Preset
                SpeedPresetSection(
                    isFastLcm = uiState.config.useLcmLora || uiState.config.steps <= 10,
                    hasLcmLora = uiState.hasLcmLoraModel,
                    onSelectFast = { onEvent(CreateUiEvent.ApplySpeedPreset(true)) },
                    onSelectQuality = { onEvent(CreateUiEvent.ApplySpeedPreset(false)) },
                )

                // Collapsible Advanced Section
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .border(1.dp, NexoTheme.extended.outlineSubtle, RoundedCornerShape(12.dp))
                        .clickable { onEvent(CreateUiEvent.ToggleAdvanced) }
                        .padding(horizontal = 14.dp, vertical = 12.dp)
                        .testTag("create_advanced_toggle"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = null,
                        tint = NexoTheme.extended.outlineActive,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.create_advanced_title),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        imageVector = if (uiState.showAdvanced) {
                            Icons.Rounded.ExpandLess
                        } else {
                            Icons.Rounded.ExpandMore
                        },
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                AnimatedVisibility(visible = uiState.showAdvanced) {
                    CreateAdvancedSection(
                        uiState = uiState,
                        onEvent = onEvent,
                    )
                }

                // Recent Creations Strip
                CreateHistoryStrip(
                    items = uiState.recentCreations,
                    onLoadItem = { onEvent(CreateUiEvent.LoadFromHistory(it)) },
                    onDeleteItem = { onEvent(CreateUiEvent.DeleteHistory(it)) },
                )

                Spacer(modifier = Modifier.height(78.dp + navBarSpacerHeight))
                Spacer(modifier = Modifier.navigationBarsPadding())
            }

            // Smooth finger-tracked overlay CTA + Bottom Bar matching PhotoStudioScreen
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .clipToBounds(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .offset {
                            val h = bottomBarScroll.barHeightPx
                            val y = if (h > 0) ((1f - bottomBarScroll.visibleFraction) * h).roundToInt() else 0
                            IntOffset(0, y)
                        },
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.background.copy(alpha = 0.96f))
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        GradientButton(
                            text = if (uiState.isGenerating) {
                                stringResource(R.string.create_generating_cta)
                            } else {
                                stringResource(R.string.create_generate_cta)
                            },
                            leadingIcon = Icons.Rounded.AutoAwesome,
                            enabled = !uiState.isGenerating,
                            onClick = { onEvent(CreateUiEvent.Generate) },
                            modifier = Modifier.testTag("create_generate_button"),
                        )
                    }
                    NexoBottomBar(
                        selected = NexoBottomDestination.CREATE,
                        onSelect = onBottomNavSelect,
                        includeNavigationBarsPadding = false,
                        interactive = bottomBarScroll.visibleFraction > 0.25f,
                        modifier = Modifier
                            .onSizeChanged { bottomBarScroll.updateBarHeightPx(it.height) }
                            .graphicsLayer {
                                alpha = (0.3f + 0.7f * bottomBarScroll.visibleFraction).coerceIn(0f, 1f)
                            },
                    )
                }
            }

            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        lerp(
                            MaterialTheme.colorScheme.background,
                            MaterialTheme.colorScheme.surface,
                            bottomBarScroll.visibleFraction,
                        ),
                    )
                    .navigationBarsPadding(),
            )
        }
    }
}

@Composable
private fun MissingSd15Banner(
    onOpenModels: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(NexoTheme.extended.primaryStart.copy(alpha = 0.14f))
            .border(1.dp, NexoTheme.extended.outlineActive.copy(alpha = 0.55f), shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.create_missing_sd15_title),
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onBackground,
        )
        Text(
            text = stringResource(R.string.create_missing_sd15_notice),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(
            onClick = onOpenModels,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag("create_missing_models_cta"),
        ) {
            Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(stringResource(R.string.create_open_models_cta))
        }
    }
}

@Composable
private fun AssetReadinessPills(
    hasSd15: Boolean,
    hasLcm: Boolean,
    hasVae: Boolean,
    hasSr: Boolean,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AssetStatusChip(label = stringResource(R.string.create_asset_sd15), ready = hasSd15)
        AssetStatusChip(label = stringResource(R.string.create_asset_lcm), ready = hasLcm)
        AssetStatusChip(label = stringResource(R.string.create_asset_vae), ready = hasVae)
        AssetStatusChip(label = stringResource(R.string.create_asset_sr), ready = hasSr)
    }
}

@Composable
private fun AssetStatusChip(
    label: String,
    ready: Boolean,
) {
    val bg = if (ready) {
        NexoTheme.extended.success.copy(alpha = 0.14f)
    } else {
        MaterialTheme.colorScheme.surface
    }
    val fg = if (ready) NexoTheme.extended.success else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .border(1.dp, fg.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (ready) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(13.dp),
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
            color = fg,
        )
    }
}

@Composable
private fun PromptComposerCard(
    prompt: String,
    autoEnhance: Boolean,
    onEvent: (CreateUiEvent) -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    val ideas = listOf(
        Triple(R.string.create_idea_1_label, R.string.create_idea_1_prompt, CreateStylePreset.PHOTOREALISTIC),
        Triple(R.string.create_idea_2_label, R.string.create_idea_2_prompt, CreateStylePreset.CINEMATIC),
        Triple(R.string.create_idea_3_label, R.string.create_idea_3_prompt, CreateStylePreset.STUDIO_PORTRAIT),
        Triple(R.string.create_idea_4_label, R.string.create_idea_4_prompt, CreateStylePreset.ANIME),
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, NexoTheme.extended.outlineSubtle, shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        OutlinedTextField(
            value = prompt,
            onValueChange = { onEvent(CreateUiEvent.PromptChanged(it)) },
            label = { Text(stringResource(R.string.create_prompt_label)) },
            placeholder = { Text(stringResource(R.string.create_prompt_hint)) },
            minLines = 3,
            maxLines = 6,
            trailingIcon = {
                if (prompt.isNotEmpty()) {
                    IconButton(
                        onClick = { onEvent(CreateUiEvent.ClearPrompt) },
                        modifier = Modifier.testTag("create_clear_prompt_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Clear,
                            contentDescription = stringResource(R.string.cd_clear_prompt),
                        )
                    }
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("create_prompt_input"),
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable { onEvent(CreateUiEvent.ToggleAutoEnhance(!autoEnhance)) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.create_auto_enhance),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Switch(
                checked = autoEnhance,
                onCheckedChange = { onEvent(CreateUiEvent.ToggleAutoEnhance(it)) },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = NexoTheme.extended.primaryStart,
                ),
                modifier = Modifier.testTag("create_auto_enhance_switch"),
            )
        }

        Text(
            text = stringResource(R.string.create_ideas_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ideas.forEach { (labelRes, promptRes, preset) ->
                val ideaPrompt = stringResource(promptRes)
                SelectablePill(
                    label = stringResource(labelRes),
                    selected = prompt == ideaPrompt,
                    onClick = { onEvent(CreateUiEvent.ApplySamplePrompt(ideaPrompt, preset)) },
                    modifier = Modifier.testTag("create_idea_${preset.name.lowercase()}"),
                )
            }
        }
    }
}

@Composable
private fun StylePresetSection(
    selected: CreateStylePreset,
    onSelect: (CreateStylePreset) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.create_style_title),
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onBackground,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val items = listOf(
                CreateStylePreset.PHOTOREALISTIC to R.string.create_style_photo,
                CreateStylePreset.ANIME to R.string.create_style_anime,
                CreateStylePreset.CONCEPT_ART to R.string.create_style_concept,
                CreateStylePreset.STUDIO_PORTRAIT to R.string.create_style_portrait,
                CreateStylePreset.CINEMATIC to R.string.create_style_cinema,
            )
            items.forEach { (preset, labelRes) ->
                SelectablePill(
                    label = stringResource(labelRes),
                    selected = selected == preset,
                    onClick = { onSelect(preset) },
                    modifier = Modifier.testTag("create_style_${preset.name.lowercase()}"),
                )
            }
        }
    }
}

@Composable
private fun AspectRatioSection(
    selected: SdAspectRatio,
    onSelect: (SdAspectRatio) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.create_ratio_title),
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onBackground,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SdAspectRatio.entries.forEach { ratio ->
                SelectablePill(
                    label = ratio.label,
                    selected = selected == ratio,
                    onClick = { onSelect(ratio) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("create_ratio_${ratio.name.lowercase()}"),
                )
            }
        }
    }
}

@Composable
private fun SpeedPresetSection(
    isFastLcm: Boolean,
    hasLcmLora: Boolean,
    onSelectFast: () -> Unit,
    onSelectQuality: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.create_speed_title),
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onBackground,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SpeedModeCard(
                title = stringResource(R.string.create_mode_fast_lcm),
                subtitle = if (hasLcmLora) {
                    stringResource(R.string.create_mode_fast_sub)
                } else {
                    stringResource(R.string.create_mode_fast_fallback_sub)
                },
                selected = isFastLcm,
                onClick = onSelectFast,
                modifier = Modifier
                    .weight(1f)
                    .testTag("create_mode_fast"),
            )
            SpeedModeCard(
                title = stringResource(R.string.create_mode_quality),
                subtitle = stringResource(R.string.create_mode_quality_sub),
                selected = !isFastLcm,
                onClick = onSelectQuality,
                modifier = Modifier
                    .weight(1f)
                    .testTag("create_mode_quality"),
            )
        }
    }
}

@Composable
private fun SpeedModeCard(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(12.dp)
    val border = if (selected) NexoTheme.extended.outlineActive else NexoTheme.extended.outlineSubtle
    val bg = if (selected) NexoTheme.extended.primaryStart.copy(alpha = 0.22f) else MaterialTheme.colorScheme.surface
    Row(
        modifier = modifier
            .heightIn(min = 54.dp)
            .clip(shape)
            .background(bg)
            .border(if (selected) 1.5.dp else 1.dp, border, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.Speed,
            contentDescription = null,
            tint = if (selected) NexoTheme.extended.outlineActive else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Column {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
