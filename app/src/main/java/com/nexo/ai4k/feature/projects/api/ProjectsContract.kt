package com.nexo.ai4k.feature.projects.api

import com.nexo.ai4k.core.model.Project

enum class ProjectFilter {
    ALL,
    PHOTO,
    VIDEO,
}

sealed interface ProjectsUiState {
    data object Loading : ProjectsUiState
    data class Success(
        val allProjects: List<Project>,
        val filteredProjects: List<Project>,
        val filter: ProjectFilter,
        val searchQuery: String,
        val isSearchVisible: Boolean,
        val totalCount: Int,
        val photoCount: Int,
        val videoCount: Int,
    ) : ProjectsUiState
    data class Error(val message: String) : ProjectsUiState
}
