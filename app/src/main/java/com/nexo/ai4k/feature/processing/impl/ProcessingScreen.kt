package com.nexo.ai4k.feature.processing.impl

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nexo.ai4k.R
import com.nexo.ai4k.core.common.Formatters
import com.nexo.ai4k.core.designsystem.components.GradientButton
import com.nexo.ai4k.core.designsystem.theme.Nexo4KTheme
import com.nexo.ai4k.core.designsystem.theme.NexoColors
import com.nexo.ai4k.core.designsystem.theme.NexoTheme
import com.nexo.ai4k.core.model.DeviceTelemetry
import com.nexo.ai4k.core.model.ProcessingState
import com.nexo.ai4k.core.model.Step
import com.nexo.ai4k.core.model.StepStatus
import com.nexo.ai4k.feature.processing.api.ProcessingScreenUiState
import kotlin.math.roundToInt

@Composable
fun ProcessingScreen(
    uiState: ProcessingScreenUiState,
    onCancelConfirmed: () -> Unit,
    onDoneBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showCancelDialog by remember { mutableStateOf(false) }
    val state = uiState.processingState
    val percent = (state.progress * 100).roundToInt().coerceIn(0, 100)

    BackHandler {
        if (state.isCompleted || state.errorMessage != null) {
            onDoneBack()
        } else {
            showCancelDialog = true
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(modifier = Modifier.height(16.dp))

        Text(
            text = when {
                state.errorMessage != null -> stringResource(R.string.processing_error_title)
                state.isCompleted -> stringResource(R.string.processing_done_title)
                else -> stringResource(R.string.processing_title)
            },
            style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp),
            color = MaterialTheme.colorScheme.onBackground,
        )

        Spacer(modifier = Modifier.height(28.dp))

        // Circular gradient progress ring matching Screen 4 mockup
        Box(
            modifier = Modifier.size(168.dp),
            contentAlignment = Alignment.Center,
        ) {
            val trackColor = NexoTheme.extended.surfaceElevated
            val start = NexoTheme.extended.primaryStart
            val end = NexoTheme.extended.primaryEnd
            Canvas(modifier = Modifier.fillMaxSize()) {
                val stroke = 14.dp.toPx()
                val inset = stroke / 2f
                val arcSize = Size(size.width - stroke, size.height - stroke)
                drawArc(
                    color = trackColor,
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(width = stroke, cap = StrokeCap.Round),
                )
                drawArc(
                    brush = Brush.sweepGradient(listOf(start, end, start)),
                    startAngle = -90f,
                    sweepAngle = 360f * state.progress.coerceIn(0f, 1f),
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(width = stroke, cap = StrokeCap.Round),
                )
            }
            Text(
                text = "$percent%",
                style = MaterialTheme.typography.headlineLarge.copy(
                    fontSize = 36.sp,
                    fontWeight = FontWeight.Bold,
                ),
                color = MaterialTheme.colorScheme.onBackground,
            )
        }

        Spacer(modifier = Modifier.height(18.dp))

        Text(
            text = if (state.isCompleted) {
                stringResource(R.string.processing_eta_done)
            } else {
                stringResource(R.string.processing_eta, Formatters.formatEta(state.etaSeconds))
            },
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )

        if (!state.stageDetail.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = state.stageDetail,
                style = MaterialTheme.typography.labelLarge,
                color = NexoTheme.extended.outlineActive,
                textAlign = TextAlign.Center,
                modifier = Modifier.testTag("processing_stage_detail"),
            )
        }

        if (state.errorMessage != null) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = state.errorMessage,
                style = MaterialTheme.typography.bodyMedium,
                color = NexoTheme.extended.danger,
                textAlign = TextAlign.Center,
            )
        }

        Spacer(modifier = Modifier.height(24.dp))

        // Steps list matching mockup
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            state.steps.forEach { step ->
                StepRow(step = step)
            }
        }

        Spacer(modifier = Modifier.weight(1f))

        // Real-time purple area chart matching mockup
        PurpleAreaChart(
            samples = uiState.telemetry.chartSamples,
            modifier = Modifier
                .fillMaxWidth()
                .height(84.dp),
        )

        Spacer(modifier = Modifier.height(12.dp))

        // 3 metric boxes (RAM, Nhiệt độ, GPU)
        if (uiState.showTelemetry) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MetricBox(
                    label = stringResource(R.string.processing_metric_ram),
                    value = Formatters.formatStorageGb(uiState.telemetry.usedRamGb),
                    modifier = Modifier.weight(1f),
                )
                MetricBox(
                    label = stringResource(R.string.processing_metric_temp),
                    value = "${uiState.telemetry.temperatureCelsius}°C",
                    modifier = Modifier.weight(1f),
                )
                MetricBox(
                    label = stringResource(R.string.processing_metric_gpu),
                    value = uiState.telemetry.gpuLabel,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(modifier = Modifier.height(14.dp))
        }

        if (state.isCompleted || state.errorMessage != null) {
            GradientButton(
                text = stringResource(R.string.processing_done_cta),
                onClick = onDoneBack,
                modifier = Modifier.testTag("processing_done_button"),
            )
        } else {
            val cancelShape = RoundedCornerShape(12.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 50.dp)
                    .clip(cancelShape)
                    .background(MaterialTheme.colorScheme.surface)
                    .border(1.dp, NexoTheme.extended.outlineSubtle, cancelShape)
                    .clickable { showCancelDialog = true }
                    .padding(horizontal = 20.dp, vertical = 12.dp)
                    .testTag("processing_cancel_button"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Stop,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.processing_cancel_cta),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onBackground,
                )
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
    }

    if (showCancelDialog) {
        AlertDialog(
            onDismissRequest = { showCancelDialog = false },
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text(stringResource(R.string.processing_cancel_title)) },
            text = { Text(stringResource(R.string.processing_cancel_msg)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showCancelDialog = false
                        onCancelConfirmed()
                    },
                ) {
                    Text(
                        text = stringResource(R.string.processing_cancel_cta),
                        color = NexoTheme.extended.danger,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showCancelDialog = false }) {
                    Text(stringResource(R.string.processing_keep_waiting))
                }
            },
        )
    }
}

@Composable
private fun StepRow(step: Step) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (step.status) {
            StepStatus.DONE -> {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(NexoTheme.extended.success),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(15.dp),
                    )
                }
            }
            StepStatus.RUNNING -> {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(NexoTheme.extended.primaryStart),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
            StepStatus.PENDING -> {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .border(1.8.dp, MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f), CircleShape),
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = step.label,
            style = MaterialTheme.typography.bodyLarge.copy(
                fontWeight = if (step.status == StepStatus.RUNNING) FontWeight.SemiBold else FontWeight.Normal,
            ),
            color = if (step.status == StepStatus.PENDING) {
                MaterialTheme.colorScheme.onSurfaceVariant
            } else {
                MaterialTheme.colorScheme.onBackground
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PurpleAreaChart(
    samples: List<Float>,
    modifier: Modifier = Modifier,
) {
    val lineStart = NexoTheme.extended.primaryStart
    val lineEnd = NexoTheme.extended.primaryEnd
    Canvas(modifier = modifier) {
        val data = if (samples.size < 2) listOf(0.3f, 0.5f, 0.4f, 0.65f, 0.5f, 0.7f) else samples
        val stepX = size.width / (data.size - 1).coerceAtLeast(1)

        val linePath = Path()
        val fillPath = Path()

        data.forEachIndexed { i, v ->
            val x = i * stepX
            val y = size.height - (v.coerceIn(0.05f, 0.98f) * size.height)
            if (i == 0) {
                linePath.moveTo(x, y)
                fillPath.moveTo(x, size.height)
                fillPath.lineTo(x, y)
            } else {
                val prevX = (i - 1) * stepX
                val prevY = size.height - (data[i - 1].coerceIn(0.05f, 0.98f) * size.height)
                val cx = (prevX + x) / 2f
                linePath.cubicTo(cx, prevY, cx, y, x, y)
                fillPath.cubicTo(cx, prevY, cx, y, x, y)
            }
        }
        fillPath.lineTo(size.width, size.height)
        fillPath.close()

        drawPath(
            path = fillPath,
            brush = Brush.verticalGradient(
                listOf(NexoColors.ChartFillTop, NexoColors.ChartFillBottom),
            ),
        )
        drawPath(
            path = linePath,
            brush = Brush.horizontalGradient(listOf(lineStart, lineEnd)),
            style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round),
        )
    }
}

@Composable
private fun MetricBox(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(10.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, NexoTheme.extended.outlineSubtle.copy(alpha = 0.8f), shape)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 780)
@Composable
private fun ProcessingScreenPreview() {
    Nexo4KTheme {
        ProcessingScreen(
            uiState = ProcessingScreenUiState(
                processingState = ProcessingState(
                    progress = 0.68f,
                    etaSeconds = 45,
                    steps = listOf(
                        Step("Đang làm nét ảnh", StepStatus.DONE),
                        Step("Khử nhiễu & tăng chi tiết", StepStatus.DONE),
                        Step("Đang xử lý HDR", StepStatus.RUNNING),
                        Step("Đang hoàn thiện…", StepStatus.PENDING),
                    ),
                ),
                telemetry = DeviceTelemetry(
                    usedRamGb = 2.8f,
                    temperatureCelsius = 42,
                    gpuLabel = "Adreno",
                    chartSamples = listOf(0.25f, 0.45f, 0.35f, 0.62f, 0.42f, 0.58f, 0.72f, 0.55f, 0.68f, 0.82f),
                ),
                showTelemetry = true,
            ),
            onCancelConfirmed = {},
            onDoneBack = {},
        )
    }
}
