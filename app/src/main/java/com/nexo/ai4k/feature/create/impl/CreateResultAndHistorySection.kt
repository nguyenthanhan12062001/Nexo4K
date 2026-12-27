package com.nexo.ai4k.feature.create.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.nexo.ai4k.R
import com.nexo.ai4k.core.common.Formatters
import com.nexo.ai4k.core.data.PhotoMediaHelper
import com.nexo.ai4k.core.designsystem.components.SelectablePill
import com.nexo.ai4k.core.designsystem.theme.NexoTheme
import com.nexo.ai4k.core.model.ExportResolution
import com.nexo.ai4k.core.model.SdSampler
import com.nexo.ai4k.core.model.Txt2ImgConfig
import com.nexo.ai4k.feature.create.api.CreateUiEvent
import com.nexo.ai4k.feature.create.api.CreateUiState
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun CreateGenerationProgressCard(
    uiState: CreateUiState,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(NexoTheme.extended.surfaceElevated.copy(alpha = 0.85f))
            .border(1.dp, NexoTheme.extended.outlineActive.copy(alpha = 0.6f), shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = uiState.stageDetail.ifBlank { stringResource(R.string.create_generating_cta) },
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            uiState.etaSeconds?.let { eta ->
                if (eta > 0) {
                    Text(
                        text = Formatters.formatEta(eta),
                        style = MaterialTheme.typography.labelMedium,
                        color = NexoTheme.extended.outlineActive,
                    )
                }
            }
        }
        LinearProgressIndicator(
            progress = { uiState.progress.coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth(),
            color = NexoTheme.extended.primaryStart,
            trackColor = NexoTheme.extended.outlineSubtle,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            val pct = (uiState.progress * 100f).roundToInt().coerceIn(0, 100)
            Text(
                text = if (uiState.totalSteps > 0) {
                    "${uiState.step}/${uiState.totalSteps} · $pct%"
                } else {
                    "$pct%"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(
                onClick = onCancel,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("create_cancel_button"),
            ) {
                Text(
                    text = stringResource(R.string.create_cancel_cta),
                    color = NexoTheme.extended.danger,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
fun CreateResultCard(
    uiState: CreateUiState,
    onEvent: (CreateUiEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val resultModel = PhotoMediaHelper.resolveDisplayModel(uiState.config.resultUri) ?: return
    val shape = RoundedCornerShape(16.dp)
    val aspect = uiState.config.aspectRatio.let { it.width.toFloat() / it.height.toFloat() }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, NexoTheme.extended.outlineActive.copy(alpha = 0.45f), shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.create_result_title),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onBackground,
            )
            if (uiState.outputWidth > 0 && uiState.outputHeight > 0) {
                Text(
                    text = "${uiState.outputWidth}×${uiState.outputHeight}",
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                    color = NexoTheme.extended.outlineActive,
                )
            }
        }

        AsyncImage(
            model = resultModel,
            contentDescription = stringResource(R.string.cd_create_result_image),
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(aspect.coerceIn(0.55f, 1.85f))
                .clip(RoundedCornerShape(12.dp))
                .background(NexoTheme.extended.surfaceElevated)
                .testTag("create_result_image"),
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (uiState.config.lastSeedUsed >= 0L) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(NexoTheme.extended.surfaceElevated)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = stringResource(R.string.create_seed_badge_fmt, uiState.config.lastSeedUsed),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            if (uiState.config.backendUsed.isNotBlank()) {
                Text(
                    text = uiState.config.backendUsed,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = { onEvent(CreateUiEvent.SaveToGallery) },
                enabled = !uiState.isExporting && !uiState.isGenerating,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("create_save_button"),
            ) {
                Icon(Icons.Rounded.SaveAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(stringResource(R.string.create_action_save), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            OutlinedButton(
                onClick = { onEvent(CreateUiEvent.ShareResult) },
                enabled = !uiState.isSharing && !uiState.isGenerating,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("create_share_button"),
            ) {
                Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(stringResource(R.string.create_action_share), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            OutlinedButton(
                onClick = { onEvent(CreateUiEvent.RegenerateVariation) },
                enabled = !uiState.isGenerating,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("create_variation_button"),
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(stringResource(R.string.create_action_variation), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }

        OutlinedButton(
            onClick = { onEvent(CreateUiEvent.OpenInPhotoStudio) },
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = NexoTheme.extended.outlineActive,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("create_open_photo_studio_button"),
        ) {
            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.create_action_photo_studio),
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
fun CreateAdvancedSection(
    uiState: CreateUiState,
    onEvent: (CreateUiEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val config = uiState.config
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, NexoTheme.extended.outlineSubtle, shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Negative Prompt
        OutlinedTextField(
            value = config.negativePrompt,
            onValueChange = { onEvent(CreateUiEvent.NegativePromptChanged(it)) },
            label = { Text(stringResource(R.string.create_negative_label)) },
            minLines = 2,
            maxLines = 4,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("create_negative_prompt_input"),
        )

        // Sampler
        Text(
            text = stringResource(R.string.create_sampler_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val samplers = listOf(
                SdSampler.EULER_A to "Euler A",
                SdSampler.DPM_PP_2M to "DPM++ 2M",
                SdSampler.LCM to "LCM",
            )
            samplers.forEach { (sampler, label) ->
                SelectablePill(
                    label = label,
                    selected = config.sampler == sampler,
                    onClick = { onEvent(CreateUiEvent.SelectSampler(sampler)) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("create_sampler_${sampler.name.lowercase()}"),
                )
            }
        }

        // Steps
        Text(
            text = stringResource(R.string.create_steps_fmt, config.steps),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Slider(
            value = config.steps.toFloat(),
            onValueChange = { onEvent(CreateUiEvent.UpdateSteps(it.roundToInt())) },
            valueRange = 4f..40f,
            steps = 35,
            colors = SliderDefaults.colors(
                thumbColor = NexoTheme.extended.primaryStart,
                activeTrackColor = NexoTheme.extended.primaryStart,
            ),
            modifier = Modifier.testTag("create_steps_slider"),
        )

        // CFG Scale
        val cfgFormatted = String.format(Locale.US, "%.1f", config.cfgScale)
        Text(
            text = stringResource(R.string.create_cfg_fmt, cfgFormatted),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Slider(
            value = config.cfgScale,
            onValueChange = { onEvent(CreateUiEvent.UpdateCfgScale(it)) },
            valueRange = 1.0f..15.0f,
            colors = SliderDefaults.colors(
                thumbColor = NexoTheme.extended.primaryStart,
                activeTrackColor = NexoTheme.extended.primaryStart,
            ),
            modifier = Modifier.testTag("create_cfg_slider"),
        )

        // CLIP Skip
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.create_clip_skip_label),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            listOf(1, 2).forEach { clip ->
                SelectablePill(
                    label = "CLIP $clip",
                    selected = config.clipSkip == clip,
                    onClick = { onEvent(CreateUiEvent.UpdateClipSkip(clip)) },
                    modifier = Modifier
                        .width(88.dp)
                        .testTag("create_clip_$clip"),
                )
            }
        }

        // Seed
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = if (config.seed < 0L) "" else config.seed.toString(),
                onValueChange = { onEvent(CreateUiEvent.UpdateSeedText(it)) },
                label = { Text(stringResource(R.string.create_seed_label)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier
                    .weight(1f)
                    .testTag("create_seed_input"),
            )
            IconButton(
                onClick = { onEvent(CreateUiEvent.RandomizeSeed) },
                modifier = Modifier.testTag("create_seed_random_button"),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Shuffle,
                    contentDescription = stringResource(R.string.create_seed_random),
                )
            }
            if (config.lastSeedUsed >= 0L) {
                IconButton(
                    onClick = { onEvent(CreateUiEvent.LockLastSeed) },
                    modifier = Modifier.testTag("create_seed_lock_button"),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = stringResource(R.string.create_seed_lock_last),
                        tint = NexoTheme.extended.outlineActive,
                    )
                }
            }
        }

        // Optional toggles
        CreateToggleRow(
            label = stringResource(R.string.create_toggle_vae),
            checked = config.useCustomVae,
            enabled = uiState.hasCustomVaeModel,
            onCheckedChange = { onEvent(CreateUiEvent.ToggleUseCustomVae(it)) },
            modifier = Modifier.testTag("create_toggle_vae"),
        )

        CreateToggleRow(
            label = stringResource(R.string.create_toggle_hires),
            checked = config.enableHiResFix,
            enabled = true,
            onCheckedChange = { onEvent(CreateUiEvent.ToggleHiResFix(it)) },
            modifier = Modifier.testTag("create_toggle_hires"),
        )
        if (config.enableHiResFix) {
            val denoiseFmt = String.format(Locale.US, "%.2f", config.hiResDenoise)
            Text(
                text = stringResource(R.string.create_hires_denoise_fmt, denoiseFmt),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Slider(
                value = config.hiResDenoise,
                onValueChange = { onEvent(CreateUiEvent.UpdateHiResDenoise(it)) },
                valueRange = 0.15f..0.75f,
                colors = SliderDefaults.colors(
                    thumbColor = NexoTheme.extended.primaryStart,
                    activeTrackColor = NexoTheme.extended.primaryStart,
                ),
                modifier = Modifier.testTag("create_hires_denoise_slider"),
            )
        }

        CreateToggleRow(
            label = stringResource(R.string.create_toggle_upscale4k),
            checked = config.enableAutoUpscale4k,
            enabled = true,
            onCheckedChange = { onEvent(CreateUiEvent.ToggleAutoUpscale4k(it)) },
            modifier = Modifier.testTag("create_toggle_upscale"),
        )
        if (config.enableAutoUpscale4k) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val resChoices = listOf(
                    ExportResolution.FHD_1080 to "1080p",
                    ExportResolution.QHD_2K to "2K",
                    ExportResolution.UHD_4K to "4K",
                )
                resChoices.forEach { (res, label) ->
                    SelectablePill(
                        label = label,
                        selected = config.upscaleResolution == res,
                        onClick = { onEvent(CreateUiEvent.SelectUpscaleResolution(res)) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("create_upscale_${res.name.lowercase()}"),
                    )
                }
            }
        }

        CreateToggleRow(
            label = stringResource(R.string.create_toggle_face_restore),
            checked = config.enableFaceRestore,
            enabled = uiState.hasCodeFormerModel,
            onCheckedChange = { onEvent(CreateUiEvent.ToggleFaceRestore(it)) },
            modifier = Modifier.testTag("create_toggle_face"),
        )
    }
}

@Composable
private fun CreateToggleRow(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = if (enabled) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
            },
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = checked && enabled,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                checkedTrackColor = NexoTheme.extended.primaryStart,
            ),
        )
    }
}

@Composable
fun CreateHistoryStrip(
    items: List<Txt2ImgConfig>,
    onLoadItem: (Txt2ImgConfig) -> Unit,
    onDeleteItem: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.create_history_title),
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onBackground,
        )
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(items, key = { it.id }) { item ->
                val model = PhotoMediaHelper.resolveDisplayModel(item.resultUri)
                Box(
                    modifier = Modifier
                        .width(124.dp)
                        .height(148.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .border(1.dp, NexoTheme.extended.outlineSubtle, RoundedCornerShape(12.dp))
                        .clickable { onLoadItem(item) }
                        .testTag("create_history_item_${item.id}"),
                ) {
                    if (model != null) {
                        AsyncImage(
                            model = model,
                            contentDescription = item.prompt,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    IconButton(
                        onClick = { onDeleteItem(item.id) },
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .testTag("create_history_delete_${item.id}"),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.78f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = stringResource(R.string.cd_delete_history),
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.82f))
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = item.prompt.ifBlank { item.aspectRatio.label },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
