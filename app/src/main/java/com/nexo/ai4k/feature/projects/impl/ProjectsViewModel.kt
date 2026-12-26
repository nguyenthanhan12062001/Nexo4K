package com.nexo.ai4k.feature.projects.impl

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexo.ai4k.core.data.ProjectRepository
import com.nexo.ai4k.core.data.SettingsDataStore
import com.nexo.ai4k.core.model.MediaType
import com.nexo.ai4k.core.model.Project
import com.nexo.ai4k.feature.projects.api.ProjectFilter
import com.nexo.ai4k.feature.projects.api.ProjectsUiState
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class ProjectsViewModel(
    private val projectRepository: ProjectRepository,
    private val settingsDataStore: SettingsDataStore,
) : ViewModel() {

    private val filterFlow = MutableStateFlow(ProjectFilter.ALL)
    private val queryFlow = MutableStateFlow("")
    private val searchVisibleFlow = MutableStateFlow(false)

    init {
        viewModelScope.launch {
            val seeded = settingsDataStore.isProjectsSeeded()
            projectRepository.seedInitialIfNeeded(seeded) {
                settingsDataStore.markProjectsSeeded()
            }
        }
    }

    val uiState: StateFlow<ProjectsUiState> = combine(
        projectRepository.observeProjects(),
        filterFlow,
        queryFlow,
        searchVisibleFlow,
    ) { projects, filter, query, searchVisible ->
        val photoCount = projects.count { it.type == MediaType.PHOTO }
        val videoCount = projects.count { it.type == MediaType.VIDEO }
        val byFilter = when (filter) {
            ProjectFilter.ALL -> projects
            ProjectFilter.PHOTO -> projects.filter { it.type == MediaType.PHOTO }
            ProjectFilter.VIDEO -> projects.filter { it.type == MediaType.VIDEO }
        }
        val trimmed = query.trim()
        val filtered = if (trimmed.isEmpty()) {
            byFilter
        } else {
            byFilter.filter { it.name.contains(trimmed, ignoreCase = true) }
        }
        ProjectsUiState.Success(
            allProjects = projects,
            filteredProjects = filtered,
            filter = filter,
            searchQuery = query,
            isSearchVisible = searchVisible,
            totalCount = projects.size,
            photoCount = photoCount,
            videoCount = videoCount,
        ) as ProjectsUiState
    }
        .catch { emit(ProjectsUiState.Error(it.message ?: "Error")) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = ProjectsUiState.Loading,
        )

    fun setFilter(filter: ProjectFilter) {
        filterFlow.value = filter
    }

    fun toggleSearch() {
        val next = !searchVisibleFlow.value
        searchVisibleFlow.value = next
        if (!next) queryFlow.value = ""
    }

    fun updateSearchQuery(query: String) {
        queryFlow.value = query
    }

    fun createProject(type: MediaType, defaultName: String, onCreated: (Project) -> Unit) {
        viewModelScope.launch {
            val newProject = Project(
                id = UUID.randomUUID().toString(),
                name = defaultName,
                type = type,
                createdAt = System.currentTimeMillis(),
                fileCount = 1,
                thumbnailUri = if (type == MediaType.PHOTO) "drawable://portrait" else "drawable://landscape",
            )
            projectRepository.saveProject(newProject)
            onCreated(newProject)
        }
    }

    fun renameProject(id: String, newName: String) {
        if (newName.isBlank()) return
        viewModelScope.launch {
            projectRepository.renameProject(id, newName)
        }
    }

    fun deleteProject(id: String) {
        viewModelScope.launch {
            projectRepository.deleteProject(id)
        }
    }
}
