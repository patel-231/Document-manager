package com.example.ui.screens.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.domain.model.Document
import com.example.domain.model.StorageStats
import com.example.domain.model.UploadProgress
import com.example.domain.repository.DocumentRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

data class HomeUiState(
    val stats: StorageStats = StorageStats(0, 0, 0L, 0, 0, 0, 0),
    val recentDocuments: List<Document> = emptyList(),
    val uploadProgress: UploadProgress? = null
)

class HomeViewModel(
    repository: DocumentRepository
) : ViewModel() {

    val uiState: StateFlow<HomeUiState> = combine(
        repository.storageStats,
        repository.recentDocuments,
        repository.uploadProgress
    ) { stats, recent, progress ->
        HomeUiState(
            stats = stats,
            recentDocuments = recent,
            uploadProgress = progress
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = HomeUiState()
    )

    class Factory(private val repository: DocumentRepository) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return HomeViewModel(repository) as T
        }
    }
}
