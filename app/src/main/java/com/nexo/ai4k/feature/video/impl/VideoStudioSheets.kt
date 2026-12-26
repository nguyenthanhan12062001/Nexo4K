package com.nexo.ai4k.feature.video.impl

import android.net.Uri
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.nexo.ai4k.R
import com.nexo.ai4k.core.designsystem.components.SelectablePill
import com.nexo.ai4k.core.designsystem.theme.NexoTheme
import com.nexo.ai4k.core.model.VideoOutputResolution
import com.nexo.ai4k.feature.video.api.VideoStudioUiState
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VideoExportOptionsSheet(
    uiState: VideoStudioUiState,
    onDismiss: () -> Unit,
    onResolutionSelect: (VideoOutputResolution) -> Unit,
    onHevcToggle: (Boolean) -> Unit,
    onBitrateChange: (Int) -> Unit,
    onKeepAudioToggle: (Boolean) -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.video_hevc_sheet_title),
                style = MaterialTheme.typography.titleLarge,
            )

            Text(
                text = stringResource(R.string.video_export_resolution),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                VideoOutputResolution.entries.forEach { res ->
                    SelectablePill(
                        label = when (res) {
                            VideoOutputResolution.P720 -> "720p"
                            VideoOutputResolution.P1080 -> "1080p"
                            VideoOutputResolution.ORIGINAL -> stringResource(R.string.video_res_original)
                        },
                        selected = uiState.outputResolution == res,
                        onClick = { onResolutionSelect(res) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("video_res_${res.name.lowercase()}"),
                    )
                }
            }

            Text(
                text = stringResource(R.string.video_export_codec_label),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SelectablePill(
                    label = stringResource(R.string.video_hevc_codec_hevc),
                    selected = uiState.exportHevc10Bit && uiState.supportsHevc,
                    onClick = { onHevcToggle(true) },
                    enabled = uiState.supportsHevc,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("video_codec_hevc"),
                )
                SelectablePill(
                    label = stringResource(R.string.video_hevc_codec_h264),
                    selected = !uiState.exportHevc10Bit || !uiState.supportsHevc,
                    onClick = { onHevcToggle(false) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("video_codec_h264"),
                )
            }

            val codecNote = when {
                !uiState.supportsHevc -> stringResource(R.string.video_hevc_unsupported_note)
                uiState.supportsHevc10Bit -> stringResource(R.string.video_hevc_10bit_note)
                else -> stringResource(R.string.video_hevc_8bit_note)
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(NexoTheme.extended.surfaceElevated)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Info,
                    contentDescription = null,
                    tint = NexoTheme.extended.outlineActive,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = codecNote,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Text(
                text = stringResource(R.string.video_hevc_bitrate, uiState.bitrateMbps),
                style = MaterialTheme.typography.bodyLarge,
            )
            Slider(
                value = uiState.bitrateMbps.toFloat(),
                onValueChange = { onBitrateChange(it.roundToInt()) },
                valueRange = 10f..60f,
                modifier = Modifier.testTag("video_bitrate_slider"),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.video_hevc_keep_audio),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    if (uiState.metadata != null && !uiState.metadata.hasAudio) {
                        Text(
                            text = stringResource(R.string.video_no_audio_track_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Switch(
                    checked = uiState.keepOriginalAudio && (uiState.metadata?.hasAudio != false),
                    onCheckedChange = onKeepAudioToggle,
                    enabled = uiState.metadata?.hasAudio != false,
                    modifier = Modifier.testTag("video_keep_audio_switch"),
                )
            }
        }
    }
}

@Composable
internal fun FullscreenVideoDialog(
    uiState: VideoStudioUiState,
    onTogglePlay: () -> Unit,
    onSetPlaying: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val activeUri = uiState.activePlaybackUri
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            if (!activeUri.isNullOrBlank()) {
                AndroidView(
                    factory = { ctx ->
                        VideoView(ctx).apply {
                            setVideoURI(Uri.parse(activeUri))
                            setOnPreparedListener { mp ->
                                val seekMs = (mp.duration * uiState.playbackProgress).toInt()
                                seekTo(seekMs)
                                if (uiState.isPlaying) start()
                            }
                            setOnCompletionListener {
                                onSetPlaying(false)
                            }
                        }
                    },
                    update = { vv ->
                        val parsed = Uri.parse(activeUri)
                        if (vv.tag != activeUri) {
                            vv.tag = activeUri
                            vv.setVideoURI(parsed)
                        }
                        if (uiState.isPlaying && !vv.isPlaying) {
                            vv.start()
                        } else if (!uiState.isPlaying && vv.isPlaying) {
                            vv.pause()
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.Center),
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
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(16.dp)
                    .clip(CircleShape)
                    .background(Color(0x88000000))
                    .testTag("video_fullscreen_close"),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.cd_close),
                    tint = Color.White,
                )
            }

            IconButton(
                onClick = onTogglePlay,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 28.dp)
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(Color(0x990B0B1E))
                    .testTag("video_fullscreen_play"),
            ) {
                Icon(
                    imageVector = if (uiState.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = stringResource(R.string.cd_play_pause),
                    tint = Color.White,
                    modifier = Modifier.size(32.dp),
                )
            }
        }
    }
}
