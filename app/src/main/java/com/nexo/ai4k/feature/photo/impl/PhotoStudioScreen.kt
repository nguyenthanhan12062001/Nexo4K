package com.nexo.ai4k.feature.photo.impl

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Compare
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WorkspacePremium
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import coil.compose.AsyncImage
import com.nexo.ai4k.R
import com.nexo.ai4k.core.designsystem.components.GradientButton
import com.nexo.ai4k.core.designsystem.components.NexoBottomBar
import com.nexo.ai4k.core.designsystem.components.NexoBottomDestination
import com.nexo.ai4k.core.designsystem.components.NexoTopBar
import com.nexo.ai4k.core.designsystem.components.rememberBottomBarScrollState
import com.nexo.ai4k.core.designsystem.components.SelectableIconTile
import com.nexo.ai4k.core.designsystem.components.SelectableImageTile
import com.nexo.ai4k.core.designsystem.components.SelectablePill
import com.nexo.ai4k.core.designsystem.components.SettingRow
import com.nexo.ai4k.core.designsystem.theme.Nexo4KTheme
import com.nexo.ai4k.core.designsystem.theme.NexoTheme
import com.nexo.ai4k.core.model.ContentType
import com.nexo.ai4k.core.model.EnhancementLevel
import com.nexo.ai4k.feature.photo.api.PhotoSheet
import com.nexo.ai4k.feature.photo.api.PhotoStudioUiState
import kotlinx.coroutines.launch

@Composable
fun PhotoStudioScreen(
    uiState: PhotoStudioUiState,
    onBackClick: () -> Unit,
    onPickPhotoUri: (Uri) -> Unit,
    onToggleAfter: (Boolean) -> Unit,
    onContentTypeChange: (ContentType) -> Unit,
    onLevelChange: (EnhancementLevel) -> Unit,
    onOpenSheet: (PhotoSheet) -> Unit,
    onSaveClick: ((Result<String>) -> Unit) -> Unit = { it(Result.success("")) },
    onShareClick: () -> Unit = {},
    hasSd15Model: Boolean = false,
    hasCodeFormerModel: Boolean = false,
    onOpenModels: () -> Unit = {},
    onProcessClick: () -> Unit,
    onBottomNavSelect: (NexoBottomDestination) -> Unit = {},
    modifier: Modifier = Modifier,
    sheetsContent: @Composable () -> Unit = {},
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val exportingMsg = stringResource(R.string.photo_exporting_msg)
    val exportedMsg = stringResource(R.string.photo_exported_msg)
    val exportErrorPrefix = stringResource(R.string.photo_export_error_msg, "")

    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            onPickPhotoUri(uri)
        }
    }

    val previewModel: Any = if (uiState.showingAfter) {
        uiState.previewEnhanced?.takeIf { !it.isRecycled }
            ?: uiState.resultUri?.let { resolvePhotoModel(it) }
            ?: uiState.previewOriginal?.takeIf { !it.isRecycled }
            ?: resolvePhotoModel(uiState.photoUri)
    } else {
        uiState.previewOriginal?.takeIf { !it.isRecycled }
            ?: resolvePhotoModel(uiState.photoUri)
    }
    val previewPainter = if (LocalInspectionMode.current) {
        painterResource(R.drawable.img_sample_portrait)
    } else {
        null
    }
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
                title = stringResource(R.string.photo_title),
                onBackClick = onBackClick,
                actions = {
                    IconButton(
                        enabled = !uiState.isSharing && !uiState.isExporting,
                        onClick = onShareClick,
                        modifier = Modifier.testTag("photo_share_action"),
                    ) {
                        if (uiState.isSharing) {
                            CircularProgressIndicator(
                                color = NexoTheme.extended.outlineActive,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(20.dp),
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Share,
                                contentDescription = stringResource(R.string.cd_share),
                                tint = MaterialTheme.colorScheme.onBackground,
                                modifier = Modifier.size(21.dp),
                            )
                        }
                    }
                    IconButton(
                        enabled = !uiState.isExporting && !uiState.isSharing,
                        onClick = {
                            scope.launch { snackbarHostState.showSnackbar(exportingMsg) }
                            onSaveClick { result ->
                                scope.launch {
                                    result.onSuccess {
                                        snackbarHostState.showSnackbar(exportedMsg)
                                    }.onFailure { err ->
                                        snackbarHostState.showSnackbar(
                                            exportErrorPrefix + (err.message ?: ""),
                                        )
                                    }
                                }
                            }
                        },
                        modifier = Modifier.testTag("photo_save_action"),
                    ) {
                        if (uiState.isExporting) {
                            CircularProgressIndicator(
                                color = NexoTheme.extended.outlineActive,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(20.dp),
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.SaveAlt,
                                contentDescription = stringResource(R.string.cd_save),
                                tint = MaterialTheme.colorScheme.onBackground,
                                modifier = Modifier.size(22.dp),
                            )
                        }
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
            // Preview card with Trước / Sau buttons matching Screen 2 mockup
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(4f / 2.75f)
                    .clip(RoundedCornerShape(14.dp))
                    .border(1.dp, NexoTheme.extended.outlineSubtle, RoundedCornerShape(14.dp))
                    .clickable {
                        photoPicker.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                        )
                    },
            ) {
                AsyncImage(
                    model = previewModel,
                    contentDescription = stringResource(R.string.cd_photo_preview),
                    placeholder = previewPainter,
                    error = painterResource(R.drawable.img_sample_portrait),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                if (uiState.isRenderingPreview) {
                    CircularProgressIndicator(
                        color = Color.White,
                        strokeWidth = 2.dp,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(10.dp)
                            .size(18.dp),
                    )
                }
                if (uiState.resultUri != null && uiState.showingAfter) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(8.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xAA0B0B1E))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.photo_result_ready),
                            style = MaterialTheme.typography.labelSmall,
                            color = NexoTheme.extended.success,
                        )
                    }
                }
                BeforeAfterOverlayPill(
                    label = stringResource(R.string.photo_before),
                    selected = !uiState.showingAfter,
                    onClick = { onToggleAfter(false) },
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(8.dp)
                        .testTag("photo_before_pill"),
                )
                BeforeAfterOverlayPill(
                    label = stringResource(R.string.photo_after),
                    selected = uiState.showingAfter,
                    onClick = { onToggleAfter(true) },
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(8.dp)
                        .testTag("photo_after_pill"),
                )
            }

            // Content Type row (4 tiles)
            Text(
                text = stringResource(R.string.photo_content_type),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onBackground,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SelectableIconTile(
                    label = stringResource(R.string.photo_content_auto),
                    icon = Icons.Rounded.AutoAwesome,
                    selected = uiState.contentType == ContentType.AUTO,
                    onClick = { onContentTypeChange(ContentType.AUTO) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("content_auto"),
                )
                SelectableImageTile(
                    label = stringResource(R.string.photo_content_landscape),
                    imageResId = R.drawable.img_sample_landscape,
                    selected = uiState.contentType == ContentType.LANDSCAPE,
                    onClick = { onContentTypeChange(ContentType.LANDSCAPE) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("content_landscape"),
                )
                SelectableImageTile(
                    label = stringResource(R.string.photo_content_portrait),
                    imageResId = R.drawable.img_sample_portrait,
                    selected = uiState.contentType == ContentType.PORTRAIT,
                    onClick = { onContentTypeChange(ContentType.PORTRAIT) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("content_portrait"),
                )
                SelectableImageTile(
                    label = stringResource(R.string.photo_content_anime),
                    imageResId = R.drawable.img_sample_anime,
                    selected = uiState.contentType == ContentType.ANIME,
                    onClick = { onContentTypeChange(ContentType.ANIME) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("content_anime"),
                )
            }

            // Enhancement Level row (3 pills)
            Text(
                text = stringResource(R.string.photo_level_title),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onBackground,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SelectablePill(
                    label = stringResource(R.string.photo_level_natural),
                    selected = uiState.level == EnhancementLevel.NATURAL,
                    onClick = { onLevelChange(EnhancementLevel.NATURAL) },
                    modifier = Modifier
                        .weight(0.95f)
                        .testTag("level_natural"),
                )
                SelectablePill(
                    label = stringResource(R.string.photo_level_better),
                    leadingIcon = Icons.Rounded.WorkspacePremium,
                    selected = uiState.level == EnhancementLevel.ENHANCED,
                    onClick = { onLevelChange(EnhancementLevel.ENHANCED) },
                    modifier = Modifier
                        .weight(1.05f)
                        .testTag("level_enhanced"),
                )
                SelectablePill(
                    label = stringResource(R.string.photo_level_recreate),
                    selected = uiState.level == EnhancementLevel.RECREATE,
                    onClick = { onLevelChange(EnhancementLevel.RECREATE) },
                    modifier = Modifier
                        .weight(1.1f)
                        .testTag("level_recreate"),
                )
            }

            // Honest inline notice when optional AI neural packs aren't imported yet
            val needsSd15 = uiState.level == EnhancementLevel.RECREATE && !hasSd15Model
            val needsCodeFormer = uiState.contentType == ContentType.PORTRAIT && !hasCodeFormerModel
            if (needsSd15 || needsCodeFormer) {
                val noticeShape = RoundedCornerShape(12.dp)
                val noticeText = if (needsSd15) {
                    stringResource(R.string.photo_missing_sd15_notice)
                } else {
                    stringResource(R.string.photo_missing_codeformer_notice)
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(noticeShape)
                        .background(MaterialTheme.colorScheme.surface)
                        .border(1.dp, NexoTheme.extended.outlineActive.copy(alpha = 0.4f), noticeShape)
                        .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp)
                        .testTag("photo_missing_model_banner"),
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
                        text = noticeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = onOpenModels,
                        modifier = Modifier.testTag("photo_missing_model_cta"),
                    ) {
                        Text(
                            text = stringResource(R.string.photo_open_models_action),
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = NexoTheme.extended.outlineActive,
                        )
                    }
                }
            }

            // 4 SettingRows matching mockup
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SettingRow(
                    icon = Icons.Rounded.Tune,
                    label = stringResource(R.string.photo_row_ai),
                    onClick = { onOpenSheet(PhotoSheet.AI_ADVANCED) },
                    modifier = Modifier.testTag("photo_row_ai"),
                )
                SettingRow(
                    icon = Icons.Rounded.Palette,
                    label = stringResource(R.string.photo_row_hdr),
                    onClick = { onOpenSheet(PhotoSheet.HDR_COLOR) },
                    modifier = Modifier.testTag("photo_row_hdr"),
                )
                SettingRow(
                    icon = Icons.Rounded.Compare,
                    label = stringResource(R.string.photo_row_compare),
                    onClick = { onOpenSheet(PhotoSheet.COMPARE) },
                    modifier = Modifier.testTag("photo_row_compare"),
                )
                SettingRow(
                    icon = Icons.Rounded.Download,
                    label = stringResource(R.string.photo_row_export),
                    value = "${uiState.exportResolution.label} · ${uiState.exportFormat.label}",
                    onClick = { onOpenSheet(PhotoSheet.EXPORT) },
                    modifier = Modifier.testTag("photo_row_export"),
                )
            }
            Spacer(modifier = Modifier.height(76.dp + navBarSpacerHeight))
            Spacer(modifier = Modifier.navigationBarsPadding())
        }

            // Smooth overlay footer: moves in placement phase without changing scroll maxValue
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
                            text = stringResource(R.string.photo_process_cta),
                            leadingIcon = Icons.Rounded.AutoAwesome,
                            onClick = onProcessClick,
                            modifier = Modifier.testTag("photo_process_button"),
                        )
                    }
                    NexoBottomBar(
                        selected = NexoBottomDestination.PHOTO,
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

    sheetsContent()
}

@Composable
private fun BeforeAfterOverlayPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(if (selected) Color(0xCC24244A) else Color(0x990B0B1E))
            .border(
                width = if (selected) 1.2.dp else 0.8.dp,
                color = if (selected) NexoTheme.extended.outlineActive else Color.White.copy(alpha = 0.28f),
                shape = shape,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Outlined.Visibility,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(16.dp),
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = Color.White,
            maxLines = 1,
        )
    }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 780)
@Composable
private fun PhotoStudioScreenPreview() {
    Nexo4KTheme {
        PhotoStudioScreen(
            uiState = PhotoStudioUiState(),
            onBackClick = {},
            onPickPhotoUri = {},
            onToggleAfter = {},
            onContentTypeChange = {},
            onLevelChange = {},
            onOpenSheet = {},
            onProcessClick = {},
        )
    }
}
