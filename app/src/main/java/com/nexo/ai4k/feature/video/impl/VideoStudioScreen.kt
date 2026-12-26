package com.nexo.ai4k.feature.video.impl

import android.net.Uri
import android.widget.VideoView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.HdrOn
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.nexo.ai4k.R
import com.nexo.ai4k.core.common.Formatters
import com.nexo.ai4k.core.designsystem.components.GradientButton
import com.nexo.ai4k.core.designsystem.components.NexoBottomBar
import com.nexo.ai4k.core.designsystem.components.NexoBottomDestination
import com.nexo.ai4k.core.designsystem.components.NexoTopBar
import com.nexo.ai4k.core.designsystem.components.SettingRow
import com.nexo.ai4k.core.designsystem.components.rememberBottomBarScrollState
import com.nexo.ai4k.core.designsystem.theme.Nexo4KTheme
import com.nexo.ai4k.core.designsystem.theme.NexoTheme
import com.nexo.ai4k.core.model.VideoOutputResolution
import com.nexo.ai4k.feature.video.api.VideoStudioUiState
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun VideoStudioScreen(
    uiState: VideoStudioUiState,
    hasRifeModel: Boolean = false,
    onBackClick: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenModels: () -> Unit,
    onPickVideoUri: (String?, (String) -> Unit) -> Unit,
    onTogglePlay: () -> Unit,
    onSetPlaying: (Boolean) -> Unit,
    onSeek: (Float, Boolean) -> Unit,
    onToggleAfter: (Boolean) -> Unit,
    onSharpenChange: (Boolean) -> Unit,
    onHdrChange: (Boolean) -> Unit,
    onInterpolateChange: (Boolean) -> Unit,
    onHevcRowClick: () -> Unit,
    onDismissHevcSheet: () -> Unit,
    onResolutionSelect: (VideoOutputResolution) -> Unit,
    onHevcToggle: (Boolean) -> Unit,
    onKeepAudioToggle: (Boolean) -> Unit,
    onBitrateChange: (Int) -> Unit,
    onFullscreenToggle: (Boolean) -> Unit,
    onSaveClick: ((Result<String>) -> Unit) -> Unit,
    onShareClick: () -> Unit,
    onProcessClick: () -> Unit,
    onExtractFrameClick: ((Result<String>) -> Unit) -> Unit,
    onBottomNavSelect: (NexoBottomDestination) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val pickRequiredMsg = stringResource(R.string.video_pick_required_msg)
    val exportingMsg = stringResource(R.string.video_exporting_msg)
    val exportedMsg = stringResource(R.string.video_exported_msg)
    val exportErrFmt = stringResource(R.string.video_export_error_msg)
    val importErrFmt = stringResource(R.string.video_import_error_msg)
    val extractErrFmt = stringResource(R.string.video_extract_error_msg)

    val videoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            onPickVideoUri(uri.toString()) { err ->
                scope.launch { snackbarHostState.showSnackbar(importErrFmt.format(err)) }
            }
        }
    }

    val openPicker = {
        videoPicker.launch(
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly),
        )
    }

    var activeVideoView by remember { mutableStateOf<VideoView?>(null) }
    val activeUri = uiState.activePlaybackUri

    // Track real playback position while VideoView is playing
    LaunchedEffect(uiState.isPlaying, activeUri, uiState.showFullscreenDialog) {
        if (uiState.isPlaying && !uiState.showFullscreenDialog && !activeUri.isNullOrBlank()) {
            while (uiState.isPlaying) {
                val vv = activeVideoView
                if (vv != null && vv.duration > 0) {
                    val ratio = (vv.currentPosition.toFloat() / vv.duration.toFloat()).coerceIn(0f, 1f)
                    onSeek(ratio, false)
                }
                delay(150L)
            }
        }
    }

    val currentSec = (uiState.playbackProgress * uiState.durationSeconds).roundToInt()
    val scrollState = rememberScrollState()
    val bottomBarScroll = rememberBottomBarScrollState(scrollState)
    val density = LocalDensity.current
    val navBarSpacerHeight = if (bottomBarScroll.barHeightPx > 0) {
        with(density) { bottomBarScroll.barHeightPx.toDp() }
    } else {
        68.dp
    }

    val exportSummary = buildString {
        append(
            when (uiState.outputResolution) {
                VideoOutputResolution.P720 -> "720p"
                VideoOutputResolution.P1080 -> "1080p"
                VideoOutputResolution.ORIGINAL -> stringResource(R.string.video_res_original)
            },
        )
        append(" · ")
        append(uiState.activeEncoderLabel)
        append(" · ")
        append("${uiState.bitrateMbps} Mbps")
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.padding(bottom = navBarSpacerHeight),
            )
        },
        topBar = {
            NexoTopBar(
                title = stringResource(R.string.video_title),
                onBackClick = onBackClick,
                actions = {
                    IconButton(
                        onClick = onShareClick,
                        enabled = uiState.hasVideo && !uiState.isSharing && !uiState.isExporting,
                        modifier = Modifier.testTag("video_share_action"),
                    ) {
                        if (uiState.isSharing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = NexoTheme.extended.outlineActive,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Share,
                                contentDescription = stringResource(R.string.cd_video_share),
                                tint = if (uiState.hasVideo) {
                                    MaterialTheme.colorScheme.onBackground
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                                },
                                modifier = Modifier.size(21.dp),
                            )
                        }
                    }
                    IconButton(
                        onClick = {
                            if (!uiState.hasVideo) {
                                scope.launch { snackbarHostState.showSnackbar(pickRequiredMsg) }
                            } else {
                                scope.launch { snackbarHostState.showSnackbar(exportingMsg) }
                                onSaveClick { res ->
                                    scope.launch {
                                        snackbarHostState.showSnackbar(
                                            res.fold(
                                                onSuccess = { exportedMsg },
                                                onFailure = { exportErrFmt.format(it.message ?: "") },
                                            ),
                                        )
                                    }
                                }
                            }
                        },
                        enabled = uiState.hasVideo && !uiState.isExporting && !uiState.isSharing,
                        modifier = Modifier.testTag("video_save_action"),
                    ) {
                        if (uiState.isExporting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = NexoTheme.extended.outlineActive,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Save,
                                contentDescription = stringResource(R.string.cd_save),
                                tint = if (uiState.hasVideo) {
                                    MaterialTheme.colorScheme.onBackground
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                                },
                                modifier = Modifier.size(21.dp),
                            )
                        }
                    }
                    IconButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.testTag("video_settings_action"),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = stringResource(R.string.cd_settings),
                            tint = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.size(21.dp),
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
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // 16:9 real video preview & playback player
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF0A0A14))
                        .border(1.dp, NexoTheme.extended.outlineSubtle, RoundedCornerShape(14.dp)),
                ) {
                    if (!uiState.hasVideo) {
                        val primaryStart = NexoTheme.extended.primaryStart
                        val primaryEnd = NexoTheme.extended.primaryEnd
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.linearGradient(
                                        listOf(
                                            Color(0xFF0E1022),
                                            Color(0xFF161634),
                                            Color(0xFF0A0C18),
                                        ),
                                    ),
                                )
                                .clickable(onClick = openPicker)
                                .padding(12.dp)
                                .testTag("video_pick_empty"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Canvas(modifier = Modifier.matchParentSize()) {
                                drawCircle(
                                    brush = Brush.radialGradient(
                                        colors = listOf(primaryStart.copy(alpha = 0.24f), Color.Transparent),
                                        center = Offset(size.width * 0.5f, size.height * 0.42f),
                                        radius = size.minDimension * 0.65f,
                                    ),
                                    center = Offset(size.width * 0.5f, size.height * 0.42f),
                                    radius = size.minDimension * 0.65f,
                                )
                                drawRoundRect(
                                    color = primaryEnd.copy(alpha = 0.4f),
                                    cornerRadius = CornerRadius(10.dp.toPx()),
                                    style = Stroke(
                                        width = 1.2.dp.toPx(),
                                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f), 0f),
                                    ),
                                )
                            }
                            Column(
                                modifier = Modifier.padding(horizontal = 16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(54.dp)
                                        .clip(CircleShape)
                                        .background(NexoTheme.extended.primaryGradient)
                                        .border(1.dp, Color.White.copy(alpha = 0.35f), CircleShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (uiState.isImporting) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(24.dp),
                                            strokeWidth = 2.5.dp,
                                            color = Color.White,
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Rounded.VideoLibrary,
                                            contentDescription = stringResource(R.string.video_pick_cta),
                                            tint = Color.White,
                                            modifier = Modifier.size(26.dp),
                                        )
                                    }
                                }
                                Text(
                                    text = if (uiState.isImporting) {
                                        stringResource(R.string.video_importing_label)
                                    } else {
                                        stringResource(R.string.video_pick_cta)
                                    },
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                    color = Color.White,
                                    textAlign = TextAlign.Center,
                                )
                                Text(
                                    text = stringResource(R.string.video_empty_subtitle),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White.copy(alpha = 0.72f),
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    } else if (uiState.isPlaying && !uiState.showFullscreenDialog && !activeUri.isNullOrBlank()) {
                        AndroidView(
                            factory = { ctx ->
                                VideoView(ctx).apply {
                                    activeVideoView = this
                                    tag = activeUri
                                    setVideoURI(Uri.parse(activeUri))
                                    setOnPreparedListener { mp ->
                                        val seekMs = (mp.duration * uiState.playbackProgress).toInt()
                                        seekTo(seekMs)
                                        start()
                                    }
                                    setOnCompletionListener {
                                        onSeek(1f, false)
                                        onSetPlaying(false)
                                    }
                                }
                            },
                            update = { vv ->
                                activeVideoView = vv
                                if (vv.tag != activeUri) {
                                    vv.tag = activeUri
                                    vv.setVideoURI(Uri.parse(activeUri))
                                }
                                if (!vv.isPlaying) {
                                    vv.start()
                                }
                            },
                            modifier = Modifier
                                .fillMaxSize()
                                .clickable(onClick = onTogglePlay),
                        )
                    } else {
                        val frame = if (uiState.showingAfter) {
                            uiState.previewEnhanced ?: uiState.previewOriginal
                        } else {
                            uiState.previewOriginal
                        }
                        if (frame != null && !frame.isRecycled) {
                            Image(
                                bitmap = frame.asImageBitmap(),
                                contentDescription = stringResource(R.string.cd_video_preview),
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(
                                        Brush.linearGradient(
                                            listOf(Color(0xFF0E1022), Color(0xFF171936)),
                                        ),
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Movie,
                                    contentDescription = stringResource(R.string.cd_video_preview),
                                    tint = Color.White.copy(alpha = 0.25f),
                                    modifier = Modifier.size(44.dp),
                                )
                            }
                        }

                        if (uiState.isRenderingPreview || uiState.isImporting) {
                            CircularProgressIndicator(
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .size(30.dp),
                                strokeWidth = 2.5.dp,
                                color = Color.White,
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(56.dp)
                                    .align(Alignment.Center)
                                    .clip(CircleShape)
                                    .background(Color(0x880B0B1E))
                                    .border(1.5.dp, Color.White.copy(alpha = 0.85f), CircleShape)
                                    .clickable(onClick = onTogglePlay)
                                    .testTag("video_center_play"),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.PlayArrow,
                                    contentDescription = stringResource(R.string.cd_play_pause),
                                    tint = Color.White,
                                    modifier = Modifier.size(32.dp),
                                )
                            }
                        }
                    }

                    if (uiState.hasVideo) {
                        // Top gradient scrim
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .align(Alignment.TopCenter)
                                .background(
                                    Brush.verticalGradient(
                                        listOf(Color(0x990B0B1E), Color.Transparent),
                                    ),
                                ),
                        )
                        // Before / After toggle pills
                        Row(
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(8.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(0x990B0B1E)),
                        ) {
                            MiniOverlayPill(
                                label = stringResource(R.string.photo_before),
                                selected = !uiState.showingAfter,
                                onClick = { onToggleAfter(false) },
                                modifier = Modifier.testTag("video_toggle_before"),
                            )
                            MiniOverlayPill(
                                label = stringResource(R.string.photo_after),
                                selected = uiState.showingAfter,
                                onClick = { onToggleAfter(true) },
                                modifier = Modifier.testTag("video_toggle_after"),
                            )
                        }

                        // Change video chip
                        Row(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(8.dp)
                                .heightIn(min = 32.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(0x990B0B1E))
                                .clickable(onClick = openPicker)
                                .padding(horizontal = 8.dp, vertical = 5.dp)
                                .testTag("video_change_button"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SwapHoriz,
                                contentDescription = stringResource(R.string.video_pick_media),
                                tint = Color.White,
                                modifier = Modifier.size(15.dp),
                            )
                            Text(
                                text = stringResource(R.string.video_pick_media),
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White,
                            )
                        }

                        // Bottom gradient + controls
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(56.dp)
                                .align(Alignment.BottomCenter)
                                .background(
                                    Brush.verticalGradient(
                                        listOf(Color.Transparent, Color(0xCC0B0B1E)),
                                    ),
                                ),
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .align(Alignment.BottomCenter)
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(
                                onClick = onTogglePlay,
                                modifier = Modifier.testTag("video_bottom_play"),
                            ) {
                                Icon(
                                    imageVector = if (uiState.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                    contentDescription = stringResource(R.string.cd_play_pause),
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            Slider(
                                value = uiState.playbackProgress,
                                onValueChange = { p ->
                                    if (uiState.isPlaying) {
                                        val vv = activeVideoView
                                        if (vv != null && vv.duration > 0) {
                                            vv.seekTo((vv.duration * p).toInt())
                                        }
                                        onSeek(p, false)
                                    } else {
                                        onSeek(p, true)
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("video_seek_slider"),
                                colors = SliderDefaults.colors(
                                    thumbColor = Color.White,
                                    activeTrackColor = NexoTheme.extended.outlineActive,
                                    inactiveTrackColor = Color.White.copy(alpha = 0.35f),
                                ),
                            )
                            Text(
                                text = "${Formatters.formatDuration(currentSec)} / ${Formatters.formatDuration(uiState.durationSeconds)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White,
                                maxLines = 1,
                            )
                            IconButton(
                                onClick = { onFullscreenToggle(true) },
                                modifier = Modifier.testTag("video_fullscreen_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Fullscreen,
                                    contentDescription = stringResource(R.string.cd_fullscreen),
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }

                // Real video metadata chip row
                val meta = uiState.metadata
                if (meta != null) {
                    val outFps = if (uiState.interpolate60Fps && meta.frameRate <= 45f) {
                        "${meta.frameRate.roundToInt()} → ${(meta.frameRate * 2f).roundToInt().coerceAtMost(60)} fps"
                    } else {
                        "${meta.frameRate.roundToInt()} fps"
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        MetadataChip(label = "${meta.width}×${meta.height}")
                        MetadataChip(label = outFps)
                        MetadataChip(label = Formatters.formatDuration(meta.durationSeconds))
                        MetadataChip(
                            label = if (meta.hasAudio) {
                                stringResource(R.string.video_meta_audio_yes)
                            } else {
                                stringResource(R.string.video_meta_audio_no)
                            },
                            icon = Icons.Rounded.GraphicEq,
                        )
                        if (uiState.hasResult) {
                            MetadataChip(
                                label = stringResource(R.string.video_result_ready_badge),
                                icon = Icons.Rounded.AutoAwesome,
                                highlight = true,
                            )
                        }
                    }
                }

                // Enhancement Features section
                Text(
                    text = stringResource(R.string.video_features_title),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingRow(
                        icon = Icons.Rounded.Tune,
                        label = stringResource(R.string.video_feat_sharpen),
                        showChevron = false,
                        checked = uiState.sharpenAndDeband,
                        onCheckedChange = onSharpenChange,
                        modifier = Modifier.testTag("video_switch_sharpen"),
                    )
                    SettingRow(
                        icon = Icons.Rounded.HdrOn,
                        label = stringResource(R.string.video_feat_hdr),
                        showChevron = false,
                        checked = uiState.hdrBoost,
                        onCheckedChange = onHdrChange,
                        modifier = Modifier.testTag("video_switch_hdr"),
                    )
                    SettingRow(
                        icon = Icons.Rounded.Speed,
                        label = stringResource(R.string.video_feat_interpolate),
                        showChevron = false,
                        checked = uiState.interpolate60Fps,
                        onCheckedChange = onInterpolateChange,
                        modifier = Modifier.testTag("video_switch_interpolate"),
                    )

                    if (uiState.interpolate60Fps && !hasRifeModel) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(NexoTheme.extended.surfaceElevated)
                                .border(1.dp, NexoTheme.extended.outlineSubtle, RoundedCornerShape(10.dp))
                                .padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Info,
                                contentDescription = null,
                                tint = NexoTheme.extended.outlineActive,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = stringResource(R.string.video_rife_fallback_note),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = onOpenModels,
                                modifier = Modifier.testTag("video_open_models_button"),
                            ) {
                                Text(
                                    text = stringResource(R.string.photo_open_models_action),
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                )
                            }
                        }
                    }

                    SettingRow(
                        icon = Icons.Rounded.HighQuality,
                        label = stringResource(R.string.video_row_export),
                        subtitle = exportSummary,
                        onClick = onHevcRowClick,
                        modifier = Modifier.testTag("video_row_hevc"),
                    )
                }

                GradientButton(
                    text = stringResource(R.string.video_process_cta),
                    leadingIcon = Icons.Rounded.PlayArrow,
                    onClick = {
                        if (!uiState.hasVideo) {
                            scope.launch { snackbarHostState.showSnackbar(pickRequiredMsg) }
                            openPicker()
                        } else {
                            onProcessClick()
                        }
                    },
                    modifier = Modifier.testTag("video_process_button"),
                )

                // Real frame extraction section
                Text(
                    text = stringResource(R.string.video_extract_title),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val thumb = if (uiState.showingAfter) {
                        uiState.previewEnhanced ?: uiState.previewOriginal
                    } else {
                        uiState.previewOriginal
                    }
                    Box(
                        modifier = Modifier
                            .width(96.dp)
                            .height(64.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF121224))
                            .border(1.dp, NexoTheme.extended.outlineSubtle, RoundedCornerShape(10.dp)),
                    ) {
                        if (thumb != null && !thumb.isRecycled) {
                            Image(
                                bitmap = thumb.asImageBitmap(),
                                contentDescription = stringResource(R.string.cd_video_frame_thumb),
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(
                                        Brush.linearGradient(
                                            listOf(
                                                NexoTheme.extended.primaryStart.copy(alpha = 0.22f),
                                                NexoTheme.extended.primaryEnd.copy(alpha = 0.14f),
                                            ),
                                        ),
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Image,
                                    contentDescription = stringResource(R.string.cd_video_frame_thumb),
                                    tint = Color.White.copy(alpha = 0.65f),
                                    modifier = Modifier.size(24.dp),
                                )
                            }
                        }
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 52.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .border(1.dp, NexoTheme.extended.outlineSubtle, RoundedCornerShape(12.dp))
                            .clickable(enabled = !uiState.isExtractingFrame) {
                                if (!uiState.hasVideo) {
                                    scope.launch { snackbarHostState.showSnackbar(pickRequiredMsg) }
                                } else {
                                    onExtractFrameClick { res ->
                                        res.onFailure { err ->
                                            scope.launch {
                                                snackbarHostState.showSnackbar(
                                                    extractErrFmt.format(err.message ?: ""),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            .padding(horizontal = 16.dp, vertical = 14.dp)
                            .testTag("video_extract_frame_button"),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (uiState.isExtractingFrame) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = NexoTheme.extended.outlineActive,
                            )
                        } else {
                            Text(
                                text = stringResource(R.string.video_extract_cta),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(12.dp + navBarSpacerHeight))
                Spacer(modifier = Modifier.navigationBarsPadding())
            }

            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .clipToBounds(),
            ) {
                NexoBottomBar(
                    selected = NexoBottomDestination.VIDEO,
                    onSelect = onBottomNavSelect,
                    includeNavigationBarsPadding = false,
                    interactive = bottomBarScroll.visibleFraction > 0.25f,
                    modifier = Modifier
                        .onSizeChanged { bottomBarScroll.updateBarHeightPx(it.height) }
                        .offset {
                            val h = bottomBarScroll.barHeightPx
                            val y = if (h > 0) ((1f - bottomBarScroll.visibleFraction) * h).roundToInt() else 0
                            IntOffset(0, y)
                        }
                        .graphicsLayer {
                            alpha = (0.3f + 0.7f * bottomBarScroll.visibleFraction).coerceIn(0f, 1f)
                        },
                )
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

    if (uiState.showHevcSheet) {
        VideoExportOptionsSheet(
            uiState = uiState,
            onDismiss = onDismissHevcSheet,
            onResolutionSelect = onResolutionSelect,
            onHevcToggle = onHevcToggle,
            onBitrateChange = onBitrateChange,
            onKeepAudioToggle = onKeepAudioToggle,
        )
    }

    if (uiState.showFullscreenDialog && uiState.hasVideo) {
        FullscreenVideoDialog(
            uiState = uiState,
            onTogglePlay = onTogglePlay,
            onSetPlaying = onSetPlaying,
            onDismiss = { onFullscreenToggle(false) },
        )
    }
}

@Composable
private fun MiniOverlayPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (selected) NexoTheme.extended.outlineActive else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = Color.White,
        )
    }
}

@Composable
private fun MetadataChip(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    highlight: Boolean = false,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(
                if (highlight) NexoTheme.extended.outlineActive.copy(alpha = 0.2f)
                else NexoTheme.extended.surfaceElevated,
            )
            .border(
                1.dp,
                if (highlight) NexoTheme.extended.outlineActive else NexoTheme.extended.outlineSubtle,
                RoundedCornerShape(8.dp),
            )
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (highlight) NexoTheme.extended.outlineActive else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(14.dp),
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
            color = if (highlight) NexoTheme.extended.outlineActive else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 780)
@Composable
private fun VideoStudioScreenPreview() {
    Nexo4KTheme {
        VideoStudioScreen(
            uiState = VideoStudioUiState(),
            onBackClick = {},
            onOpenSettings = {},
            onOpenModels = {},
            onPickVideoUri = { _, _ -> },
            onTogglePlay = {},
            onSetPlaying = {},
            onSeek = { _, _ -> },
            onToggleAfter = {},
            onSharpenChange = {},
            onHdrChange = {},
            onInterpolateChange = {},
            onHevcRowClick = {},
            onDismissHevcSheet = {},
            onResolutionSelect = {},
            onHevcToggle = {},
            onKeepAudioToggle = {},
            onBitrateChange = {},
            onFullscreenToggle = {},
            onSaveClick = {},
            onShareClick = {},
            onProcessClick = {},
            onExtractFrameClick = {},
        )
    }
}
