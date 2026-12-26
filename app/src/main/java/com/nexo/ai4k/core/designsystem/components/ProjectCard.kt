package com.nexo.ai4k.core.designsystem.components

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.SubcomposeAsyncImage
import com.nexo.ai4k.R
import com.nexo.ai4k.core.common.Formatters
import com.nexo.ai4k.core.data.PhotoMediaHelper
import com.nexo.ai4k.core.designsystem.theme.NexoColors
import com.nexo.ai4k.core.designsystem.theme.NexoTheme
import com.nexo.ai4k.core.model.MediaType
import com.nexo.ai4k.core.model.Project

@Composable
fun ProjectCard(
    project: Project,
    onClick: () -> Unit,
    onRenameClick: () -> Unit,
    onDeleteClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(12.dp)
    var menuExpanded by remember { mutableStateOf(false) }
    val imageModel = remember(project.thumbnailUri) {
        PhotoMediaHelper.resolveDisplayModel(project.thumbnailUri)
    }

    val timeLabel = when (val bucket = Formatters.classifyTimestamp(project.createdAt)) {
        is Formatters.DateBucket.Today -> stringResource(R.string.time_today, bucket.time)
        is Formatters.DateBucket.Yesterday -> stringResource(R.string.time_yesterday, bucket.time)
        is Formatters.DateBucket.DateOnly -> bucket.formatted
    }

    val fileCountLabel = if (project.type == MediaType.PHOTO) {
        stringResource(R.string.projects_file_count_photo, project.fileCount)
    } else {
        stringResource(R.string.projects_file_count_video, project.fileCount)
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, NexoTheme.extended.outlineSubtle.copy(alpha = 0.7f), shape)
            .clickable(onClick = onClick)
            .padding(10.dp)
            .testTag("project_card_${project.id}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val thumbModifier = Modifier
            .size(84.dp)
            .clip(RoundedCornerShape(10.dp))

        if (imageModel != null) {
            SubcomposeAsyncImage(
                model = imageModel,
                contentDescription = project.name,
                contentScale = ContentScale.Crop,
                loading = { ProjectEmptyThumb(type = project.type) },
                error = { ProjectEmptyThumb(type = project.type) },
                modifier = thumbModifier,
            )
        } else {
            Box(modifier = thumbModifier) {
                ProjectEmptyThumb(type = project.type)
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = project.name,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            // Media type chip
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(
                        if (project.type == MediaType.PHOTO) NexoColors.ChipPhotoBg else NexoColors.ChipVideoBg,
                    )
                    .padding(horizontal = 7.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = if (project.type == MediaType.PHOTO) Icons.Rounded.Image else Icons.Rounded.Videocam,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(13.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = if (project.type == MediaType.PHOTO) {
                        stringResource(R.string.projects_type_photo)
                    } else {
                        stringResource(R.string.projects_type_video)
                    },
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White,
                    maxLines = 1,
                )
            }
            Text(
                text = timeLabel,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            Text(
                text = fileCountLabel,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        Box {
            IconButton(
                onClick = { menuExpanded = true },
                modifier = Modifier.testTag("project_menu_${project.id}"),
            ) {
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = stringResource(R.string.cd_more_options),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp),
                )
            }
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
            ) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.action_rename)) },
                    onClick = {
                        menuExpanded = false
                        onRenameClick()
                    },
                )
                DropdownMenuItem(
                    text = {
                        Text(
                            text = stringResource(R.string.action_delete),
                            color = NexoTheme.extended.danger,
                        )
                    },
                    onClick = {
                        menuExpanded = false
                        onDeleteClick()
                    },
                )
            }
        }
    }
}

@Composable
private fun ProjectEmptyThumb(type: MediaType) {
    val start = if (type == MediaType.PHOTO) NexoTheme.extended.primaryStart else NexoTheme.extended.primaryEnd
    val end = if (type == MediaType.PHOTO) NexoTheme.extended.primaryEnd else NexoColors.ChipVideoBg
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.linearGradient(
                    listOf(
                        start.copy(alpha = 0.28f),
                        end.copy(alpha = 0.18f),
                    ),
                ),
            )
            .border(1.dp, NexoTheme.extended.outlineSubtle.copy(alpha = 0.7f), RoundedCornerShape(10.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = if (type == MediaType.PHOTO) Icons.Rounded.Image else Icons.Rounded.Videocam,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.85f),
            modifier = Modifier.size(28.dp),
        )
    }
}
