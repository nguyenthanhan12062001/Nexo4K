package com.nexo.ai4k.feature.photo.impl

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.nexo.ai4k.R
import com.nexo.ai4k.core.data.PhotoMediaHelper
import com.nexo.ai4k.core.designsystem.components.SelectablePill
import com.nexo.ai4k.core.designsystem.theme.NexoTheme
import com.nexo.ai4k.core.model.ContentType
import com.nexo.ai4k.core.model.EnhancementLevel
import com.nexo.ai4k.core.model.ExportFormat
import com.nexo.ai4k.core.model.ExportResolution
import com.nexo.ai4k.feature.photo.api.PhotoSheet
import com.nexo.ai4k.feature.photo.api.PhotoStudioUiState
import kotlin.math.roundToInt

fun resolvePhotoModel(uriString: String?): Any? =
    PhotoMediaHelper.resolveDisplayModel(uriString)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhotoStudioSheets(
    state: PhotoStudioUiState,
    viewModel: PhotoStudioViewModel,
    hasSd15Model: Boolean = false,
    hasCodeFormerModel: Boolean = false,
    onOpenModels: () -> Unit = {},
) {
    if (state.activeSheet == PhotoSheet.NONE) return

    ModalBottomSheet(
        onDismissRequest = viewModel::dismissSheet,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (state.activeSheet) {
                PhotoSheet.AI_ADVANCED -> {
                    Text(
                        text = stringResource(R.string.photo_row_ai),
                        style = MaterialTheme.typography.titleLarge,
                    )
                    LabeledSlider(
                        label = stringResource(R.string.photo_sheet_sharpness),
                        value = state.sharpness,
                        valueText = "${(state.sharpness * 100).roundToInt()}",
                        onValueChange = viewModel::updateSharpness,
                    )
                    LabeledSlider(
                        label = stringResource(R.string.photo_sheet_denoise),
                        value = state.denoise,
                        valueText = "${(state.denoise * 100).roundToInt()}",
                        onValueChange = viewModel::updateDenoise,
                    )
                    if (state.contentType == ContentType.PORTRAIT || state.contentType == ContentType.AUTO) {
                        LabeledSlider(
                            label = stringResource(R.string.photo_sheet_codeformer),
                            value = state.codeFormerWeight,
                            valueText = String.format("%.2f", state.codeFormerWeight),
                            onValueChange = viewModel::updateCodeFormerWeight,
                        )
                    }
                    if (state.level == EnhancementLevel.RECREATE) {
                        LabeledSlider(
                            label = stringResource(R.string.photo_sheet_denoising_strength),
                            value = state.denoisingStrength,
                            valueText = String.format("%.2f", state.denoisingStrength),
                            onValueChange = viewModel::updateDenoisingStrength,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.photo_sheet_controlnet),
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.weight(1f),
                            )
                            Switch(
                                checked = state.preserveLayoutControlNet,
                                onCheckedChange = viewModel::updateControlNet,
                            )
                        }
                    }
                    val recommendMsg = when {
                        state.level == EnhancementLevel.RECREATE && !hasSd15Model ->
                            stringResource(R.string.photo_recommend_recreate)
                        state.contentType == ContentType.PORTRAIT && !hasCodeFormerModel ->
                            stringResource(R.string.photo_recommend_face)
                        else ->
                            stringResource(R.string.photo_recommend_core_sr)
                    }
                    InlineModelNote(
                        message = recommendMsg,
                        actionLabel = stringResource(R.string.photo_open_models_action),
                        onAction = {
                            viewModel.dismissSheet()
                            onOpenModels()
                        },
                    )
                }

                PhotoSheet.HDR_COLOR -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.photo_row_hdr),
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = viewModel::resetHdr) {
                            Text(stringResource(R.string.photo_sheet_reset))
                        }
                    }
                    LabeledSlider(
                        label = stringResource(R.string.photo_sheet_hdr),
                        value = state.hdrStrength,
                        valueText = "${(state.hdrStrength * 100).roundToInt()}",
                        onValueChange = viewModel::updateHdr,
                    )
                    LabeledSlider(
                        label = stringResource(R.string.photo_sheet_clarity),
                        value = state.clarity,
                        valueText = "${(state.clarity * 100).roundToInt()}",
                        onValueChange = viewModel::updateClarity,
                    )
                    LabeledSlider(
                        label = stringResource(R.string.photo_sheet_bloom),
                        value = state.bloom,
                        valueText = "${(state.bloom * 100).roundToInt()}",
                        onValueChange = viewModel::updateBloom,
                    )
                    LabeledSlider(
                        label = stringResource(R.string.photo_sheet_deband),
                        value = state.deband,
                        valueText = "${(state.deband * 100).roundToInt()}",
                        onValueChange = viewModel::updateDeband,
                    )
                    LabeledSlider(
                        label = stringResource(R.string.photo_sheet_vibrance),
                        value = (state.vibrance + 0.5f).coerceIn(0f, 1f),
                        valueText = "${(state.vibrance * 100).roundToInt()}",
                        onValueChange = { viewModel.updateVibrance(it - 0.5f) },
                    )
                }

                PhotoSheet.COMPARE -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.photo_row_compare),
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.weight(1f),
                        )
                        if (state.sourceWidth > 0 && state.targetWidth > 0) {
                            Text(
                                text = "${state.sourceWidth}×${state.sourceHeight} → ${state.targetWidth}×${state.targetHeight}",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = NexoTheme.extended.outlineActive,
                            )
                        }
                    }
                    Text(
                        text = stringResource(R.string.photo_compare_zoom_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val beforeModel: Any? = state.previewOriginal?.takeIf { !it.isRecycled }
                        ?: resolvePhotoModel(state.photoUri)
                    val afterModel: Any? = state.previewEnhanced?.takeIf { !it.isRecycled }
                        ?: state.resultUri?.let { resolvePhotoModel(it) }
                        ?: beforeModel
                    if (beforeModel != null && afterModel != null) {
                        BeforeAfterSlider(
                            beforeModel = beforeModel,
                            afterModel = afterModel,
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(4f / 3f)
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0xFF0A0A14))
                                .border(1.dp, NexoTheme.extended.outlineSubtle, RoundedCornerShape(14.dp))
                                .padding(20.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = stringResource(R.string.photo_pick_required_msg),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                PhotoSheet.EXPORT -> {
                    Text(
                        text = stringResource(R.string.photo_row_export),
                        style = MaterialTheme.typography.titleLarge,
                    )
                    if (state.sourceWidth > 0 && state.targetWidth > 0) {
                        Text(
                            text = stringResource(
                                R.string.photo_export_dims_format,
                                state.sourceWidth,
                                state.sourceHeight,
                                state.targetWidth,
                                state.targetHeight,
                            ),
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = NexoTheme.extended.outlineActive,
                        )
                    }
                    Text(
                        text = stringResource(R.string.photo_export_resolution),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ExportResolution.entries.forEach { res ->
                            SelectablePill(
                                label = res.label,
                                selected = state.exportResolution == res,
                                onClick = { viewModel.setExportResolution(res) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    Text(
                        text = stringResource(R.string.photo_export_format),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ExportFormat.entries.forEach { fmt ->
                            SelectablePill(
                                label = fmt.label,
                                selected = state.exportFormat == fmt,
                                onClick = { viewModel.setExportFormat(fmt) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    if (state.exportFormat == ExportFormat.HEIF) {
                        Text(
                            text = stringResource(R.string.photo_export_heif_webp_note),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (state.exportFormat != ExportFormat.PNG) {
                        LabeledSlider(
                            label = stringResource(R.string.photo_export_quality, state.exportQuality),
                            value = ((state.exportQuality - 50) / 50f).coerceIn(0f, 1f),
                            valueText = "${state.exportQuality}%",
                            onValueChange = { viewModel.setExportQuality((50 + it * 50).roundToInt()) },
                        )
                    }
                }

                PhotoSheet.NONE -> Unit
            }
        }
    }
}

@Composable
private fun InlineModelNote(
    message: String,
    actionLabel: String,
    onAction: () -> Unit,
) {
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(NexoTheme.extended.surfaceElevated.copy(alpha = 0.7f))
            .border(1.dp, NexoTheme.extended.outlineSubtle, shape)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Info,
            contentDescription = null,
            tint = NexoTheme.extended.outlineActive,
            modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = message,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onAction) {
            Text(
                text = actionLabel,
                color = NexoTheme.extended.outlineActive,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun LabeledSlider(
    label: String,
    value: Float,
    valueText: String,
    onValueChange: (Float) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = NexoTheme.extended.outlineActive,
            )
        }
        Slider(
            value = value.coerceIn(0f, 1f),
            onValueChange = onValueChange,
            colors = SliderDefaults.colors(
                thumbColor = Color.White,
                activeTrackColor = NexoTheme.extended.outlineActive,
                inactiveTrackColor = NexoTheme.extended.surfaceElevated,
            ),
        )
    }
}

@Composable
private fun BeforeAfterSlider(
    beforeModel: Any,
    afterModel: Any,
) {
    var split by remember { mutableFloatStateOf(0.5f) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    val shape = RoundedCornerShape(14.dp)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(4f / 3f)
            .clip(shape)
            .clipToBounds()
            .onSizeChanged { boxSize = it }
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = {
                        if (zoom > 1.05f) {
                            zoom = 1f
                            pan = Offset.Zero
                        } else {
                            zoom = 2.5f
                        }
                    },
                )
            }
            .pointerInput(Unit) {
                detectTransformGestures { _, panChange, zoomChange, _ ->
                    val nextZoom = (zoom * zoomChange).coerceIn(1f, 4f)
                    if (zoomChange != 1f || nextZoom > 1.01f) {
                        zoom = nextZoom
                        val maxX = ((boxSize.width * (nextZoom - 1f)) / 2f).coerceAtLeast(0f)
                        val maxY = ((boxSize.height * (nextZoom - 1f)) / 2f).coerceAtLeast(0f)
                        pan = Offset(
                            x = (pan.x + panChange.x).coerceIn(-maxX, maxX),
                            y = (pan.y + panChange.y).coerceIn(-maxY, maxY),
                        )
                    } else if (boxSize.width > 0) {
                        split = (split + panChange.x / boxSize.width.toFloat()).coerceIn(0.05f, 0.95f)
                    }
                }
            },
    ) {
        val imageTransform = Modifier
            .fillMaxSize()
            .graphicsLayer {
                scaleX = zoom
                scaleY = zoom
                translationX = pan.x
                translationY = pan.y
            }

        AsyncImage(
            model = afterModel,
            contentDescription = stringResource(R.string.cd_photo_result),
            contentScale = ContentScale.Crop,
            modifier = imageTransform,
        )
        AsyncImage(
            model = beforeModel,
            contentDescription = stringResource(R.string.cd_photo_preview),
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                .drawWithContent {
                    clipRect(right = size.width * split) {
                        this@drawWithContent.drawContent()
                    }
                }
                .graphicsLayer {
                    scaleX = zoom
                    scaleY = zoom
                    translationX = pan.x
                    translationY = pan.y
                },
        )
        Canvas(modifier = Modifier.fillMaxSize()) {
            val x = size.width * split
            drawLine(
                color = Color.White,
                start = Offset(x, 0f),
                end = Offset(x, size.height),
                strokeWidth = 3f,
            )
            drawCircle(
                color = Color.White,
                radius = 16f,
                center = Offset(x, size.height / 2f),
            )
        }
        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(8.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xAA0B0B1E))
                .padding(horizontal = 8.dp, vertical = 4.dp),
        ) {
            Text(stringResource(R.string.photo_before), color = Color.White, style = MaterialTheme.typography.labelSmall)
        }
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(8.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xAA0B0B1E))
                .padding(horizontal = 8.dp, vertical = 4.dp),
        ) {
            val afterTag = if (zoom > 1.05f) {
                "${stringResource(R.string.photo_after)} · ${String.format("%.1fx", zoom)}"
            } else {
                stringResource(R.string.photo_after)
            }
            Text(afterTag, color = Color.White, style = MaterialTheme.typography.labelSmall)
        }
    }
    Spacer(modifier = Modifier.height(4.dp))
    Slider(
        value = split,
        onValueChange = { split = it },
        valueRange = 0.05f..0.95f,
    )
}
