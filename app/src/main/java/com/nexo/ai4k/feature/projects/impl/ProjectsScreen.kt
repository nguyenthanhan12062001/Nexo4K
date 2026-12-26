package com.nexo.ai4k.feature.projects.impl

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.nexo.ai4k.R
import com.nexo.ai4k.core.designsystem.components.GradientButton
import com.nexo.ai4k.core.designsystem.components.NexoBottomBar
import com.nexo.ai4k.core.designsystem.components.NexoBottomDestination
import com.nexo.ai4k.core.designsystem.components.NexoLogoImage
import com.nexo.ai4k.core.designsystem.components.ProjectCard
import com.nexo.ai4k.core.designsystem.theme.Nexo4KTheme
import com.nexo.ai4k.core.designsystem.theme.NexoColors
import com.nexo.ai4k.core.designsystem.theme.NexoTheme
import com.nexo.ai4k.core.model.MediaType
import com.nexo.ai4k.core.model.Project
import com.nexo.ai4k.feature.projects.api.ProjectFilter
import com.nexo.ai4k.feature.projects.api.ProjectsUiState

@Composable
fun ProjectsScreen(
    uiState: ProjectsUiState,
    onFilterChange: (ProjectFilter) -> Unit,
    onToggleSearch: () -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onOpenProject: (Project) -> Unit,
    onCreateProject: (MediaType) -> Unit,
    onRenameProject: (String, String) -> Unit,
    onDeleteProject: (String) -> Unit,
    onBottomNavSelect: (NexoBottomDestination) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showCreateDialog by remember { mutableStateOf(false) }
    var showNotifications by remember { mutableStateOf(false) }
    var projectToRename by remember { mutableStateOf<Project?>(null) }
    var projectToDelete by remember { mutableStateOf<Project?>(null) }
    var renameDraft by remember { mutableStateOf("") }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            NexoBottomBar(
                selected = NexoBottomDestination.PROJECTS,
                onSelect = onBottomNavSelect,
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = innerPadding.calculateBottomPadding())
                .statusBarsPadding()
                .padding(horizontal = 16.dp),
        ) {
            Spacer(modifier = Modifier.height(8.dp))
            // Header row matching Screen 1 mockup
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NexoLogoImage(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(9.dp)),
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = stringResource(R.string.app_name),
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.projects_subtitle),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = onToggleSearch,
                    modifier = Modifier.testTag("projects_search_button"),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = stringResource(R.string.cd_search),
                        tint = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.size(22.dp),
                    )
                }
                IconButton(
                    onClick = { showNotifications = true },
                    modifier = Modifier.testTag("projects_notifications_button"),
                ) {
                    Box {
                        Icon(
                            imageVector = Icons.Outlined.Notifications,
                            contentDescription = stringResource(R.string.cd_notifications),
                            tint = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.size(22.dp),
                        )
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .align(Alignment.TopEnd)
                                .offset(x = 1.dp, y = (-1).dp)
                                .clip(CircleShape)
                                .background(NexoColors.NotificationDot),
                        )
                    }
                }
            }

            if (uiState is ProjectsUiState.Success) {
                AnimatedVisibility(visible = uiState.isSearchVisible) {
                    OutlinedTextField(
                        value = uiState.searchQuery,
                        onValueChange = onSearchQueryChange,
                        singleLine = true,
                        placeholder = { Text(stringResource(R.string.projects_search_hint)) },
                        trailingIcon = {
                            IconButton(onClick = onToggleSearch) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = stringResource(R.string.cd_close),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp)
                            .testTag("projects_search_input"),
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            GradientButton(
                text = stringResource(R.string.projects_create_button),
                onClick = { showCreateDialog = true },
                modifier = Modifier.testTag("projects_create_button"),
            )

            Spacer(modifier = Modifier.height(12.dp))

            when (uiState) {
                is ProjectsUiState.Loading -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(color = NexoTheme.extended.outlineActive)
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = stringResource(R.string.projects_loading),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                is ProjectsUiState.Error -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.projects_error),
                            color = NexoTheme.extended.danger,
                            textAlign = TextAlign.Center,
                        )
                    }
                }

                is ProjectsUiState.Success -> {
                    // Filter tabs matching mockup
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterTabChip(
                            label = stringResource(R.string.projects_filter_all, uiState.totalCount),
                            selected = uiState.filter == ProjectFilter.ALL,
                            onClick = { onFilterChange(ProjectFilter.ALL) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("filter_all"),
                        )
                        FilterTabChip(
                            label = stringResource(R.string.projects_filter_photo, uiState.photoCount),
                            selected = uiState.filter == ProjectFilter.PHOTO,
                            onClick = { onFilterChange(ProjectFilter.PHOTO) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("filter_photo"),
                        )
                        FilterTabChip(
                            label = stringResource(R.string.projects_filter_video, uiState.videoCount),
                            selected = uiState.filter == ProjectFilter.VIDEO,
                            onClick = { onFilterChange(ProjectFilter.VIDEO) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("filter_video"),
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    if (uiState.filteredProjects.isEmpty()) {
                        ProjectsEmptyState(
                            hasAnyProjects = uiState.totalCount > 0,
                            onCreatePhoto = { onCreateProject(MediaType.PHOTO) },
                            onCreateVideo = { onCreateProject(MediaType.VIDEO) },
                            onResetFilter = {
                                onFilterChange(ProjectFilter.ALL)
                                if (uiState.searchQuery.isNotEmpty()) {
                                    onSearchQueryChange("")
                                }
                            },
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(bottom = 16.dp),
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            contentPadding = PaddingValues(bottom = 16.dp),
                        ) {
                            items(uiState.filteredProjects, key = { it.id }) { project ->
                                ProjectCard(
                                    project = project,
                                    onClick = { onOpenProject(project) },
                                    onRenameClick = {
                                        renameDraft = project.name
                                        projectToRename = project
                                    },
                                    onDeleteClick = { projectToDelete = project },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        AlertDialog(
            onDismissRequest = { showCreateDialog = false },
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text(stringResource(R.string.projects_create_dialog_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    GradientButton(
                        text = stringResource(R.string.projects_create_photo),
                        leadingIcon = Icons.Rounded.Image,
                        onClick = {
                            showCreateDialog = false
                            onCreateProject(MediaType.PHOTO)
                        },
                    )
                    GradientButton(
                        text = stringResource(R.string.projects_create_video),
                        leadingIcon = Icons.Rounded.Videocam,
                        onClick = {
                            showCreateDialog = false
                            onCreateProject(MediaType.VIDEO)
                        },
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showCreateDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    if (showNotifications) {
        AlertDialog(
            onDismissRequest = { showNotifications = false },
            containerColor = MaterialTheme.colorScheme.surface,
            icon = {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = NexoTheme.extended.outlineActive,
                )
            },
            title = { Text(stringResource(R.string.projects_notifications_title)) },
            text = { Text(stringResource(R.string.projects_notifications_body)) },
            confirmButton = {
                TextButton(onClick = { showNotifications = false }) {
                    Text(stringResource(R.string.action_ok))
                }
            },
        )
    }

    projectToRename?.let { target ->
        AlertDialog(
            onDismissRequest = { projectToRename = null },
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text(stringResource(R.string.projects_rename_dialog_title)) },
            text = {
                OutlinedTextField(
                    value = renameDraft,
                    onValueChange = { renameDraft = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.projects_rename_hint)) },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onRenameProject(target.id, renameDraft)
                        projectToRename = null
                    },
                ) {
                    Text(stringResource(R.string.action_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { projectToRename = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    projectToDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { projectToDelete = null },
            containerColor = MaterialTheme.colorScheme.surface,
            title = { Text(stringResource(R.string.projects_delete_dialog_title)) },
            text = { Text(stringResource(R.string.projects_delete_dialog_msg, target.name)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteProject(target.id)
                        projectToDelete = null
                    },
                ) {
                    Text(
                        text = stringResource(R.string.action_delete),
                        color = NexoTheme.extended.danger,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { projectToDelete = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

@Composable
private fun FilterTabChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .then(
                if (selected) {
                    Modifier.background(NexoTheme.extended.primaryGradient)
                } else {
                    Modifier.background(MaterialTheme.colorScheme.surface)
                },
            )
            .border(
                width = 1.dp,
                color = if (selected) NexoTheme.extended.outlineActive else NexoTheme.extended.outlineSubtle,
                shape = shape,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = if (selected) Color.White else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ProjectsEmptyState(
    hasAnyProjects: Boolean,
    onCreatePhoto: () -> Unit,
    onCreateVideo: () -> Unit,
    onResetFilter: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val primaryStart = NexoTheme.extended.primaryStart
    val primaryEnd = NexoTheme.extended.primaryEnd
    val borderSubtle = NexoTheme.extended.outlineSubtle
    val cardShape = RoundedCornerShape(20.dp)

    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(cardShape)
                .background(
                    Brush.verticalGradient(
                        listOf(
                            MaterialTheme.colorScheme.surface,
                            MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
                        ),
                    ),
                )
                .border(1.dp, borderSubtle.copy(alpha = 0.75f), cardShape)
                .padding(horizontal = 22.dp, vertical = 28.dp),
        ) {
            Canvas(modifier = Modifier.matchParentSize()) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(primaryStart.copy(alpha = 0.16f), Color.Transparent),
                        center = Offset(size.width * 0.5f, size.height * 0.24f),
                        radius = size.minDimension * 0.55f,
                    ),
                    center = Offset(size.width * 0.5f, size.height * 0.24f),
                    radius = size.minDimension * 0.55f,
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(primaryEnd.copy(alpha = 0.12f), Color.Transparent),
                        center = Offset(size.width * 0.85f, size.height * 0.8f),
                        radius = size.minDimension * 0.45f,
                    ),
                    center = Offset(size.width * 0.85f, size.height * 0.8f),
                    radius = size.minDimension * 0.45f,
                )
                drawRoundRect(
                    color = primaryStart.copy(alpha = 0.28f),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(16.dp.toPx()),
                    style = Stroke(
                        width = 1.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 10f), 0f),
                    ),
                )
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(
                            Brush.linearGradient(
                                listOf(
                                    primaryStart.copy(alpha = 0.22f),
                                    primaryEnd.copy(alpha = 0.22f),
                                ),
                            ),
                        )
                        .border(1.2.dp, NexoTheme.extended.primaryGradient, RoundedCornerShape(20.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (hasAnyProjects) Icons.Rounded.SearchOff else Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(34.dp),
                    )
                }

                Spacer(modifier = Modifier.height(18.dp))

                Text(
                    text = stringResource(
                        if (hasAnyProjects) R.string.projects_search_empty_title else R.string.projects_empty_title,
                    ),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onBackground,
                    textAlign = TextAlign.Center,
                )

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = stringResource(
                        if (hasAnyProjects) R.string.projects_search_empty_desc else R.string.projects_empty_desc,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )

                Spacer(modifier = Modifier.height(20.dp))

                if (hasAnyProjects) {
                    Box(
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(NexoTheme.extended.primaryGradient)
                            .clickable(onClick = onResetFilter)
                            .padding(horizontal = 20.dp, vertical = 12.dp)
                            .testTag("projects_reset_filter_button"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.projects_reset_filter_cta),
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White,
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(NexoTheme.extended.primaryGradient)
                                .clickable(onClick = onCreatePhoto)
                                .padding(horizontal = 12.dp, vertical = 12.dp)
                                .testTag("projects_empty_photo_button"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Image,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = stringResource(R.string.projects_empty_photo_cta),
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(NexoTheme.extended.surfaceElevated)
                                .border(1.dp, NexoTheme.extended.outlineActive.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
                                .clickable(onClick = onCreateVideo)
                                .padding(horizontal = 12.dp, vertical = 12.dp)
                                .testTag("projects_empty_video_button"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Videocam,
                                    contentDescription = null,
                                    tint = NexoTheme.extended.outlineActive,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = stringResource(R.string.projects_empty_video_cta),
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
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
    }
}

@Preview(showBackground = true, widthDp = 360, heightDp = 780)
@Composable
private fun ProjectsScreenPreview() {
    Nexo4KTheme {
        ProjectsScreen(
            uiState = ProjectsUiState.Success(
                allProjects = emptyList(),
                filteredProjects = emptyList(),
                filter = ProjectFilter.ALL,
                searchQuery = "",
                isSearchVisible = false,
                totalCount = 0,
                photoCount = 0,
                videoCount = 0,
            ),
            onFilterChange = {},
            onToggleSearch = {},
            onSearchQueryChange = {},
            onOpenProject = {},
            onCreateProject = {},
            onRenameProject = { _, _ -> },
            onDeleteProject = {},
            onBottomNavSelect = {},
        )
    }
}
