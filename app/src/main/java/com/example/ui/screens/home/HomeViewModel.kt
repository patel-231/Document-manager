package com.example.ui.screens.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.domain.model.Document
import com.example.domain.model.ProcessingQueueSummary
import com.example.domain.model.StorageStats
import com.example.domain.model.UploadProgress
import com.example.domain.processing.ProcessingManager
import com.example.domain.repository.DocumentRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class HomeUiState(
    val stats: StorageStats = StorageStats(0, 0, 0L, 0, 0, 0, 0),
    val recentDocuments: List<Document> = emptyList(),
    val uploadProgress: UploadProgress? = null,
    val queueSummary: ProcessingQueueSummary = ProcessingQueueSummary()
)

class HomeViewModel(
    repository: DocumentRepository,
    private val processingManager: ProcessingManager
) : ViewModel() {

    val uiState: StateFlow<HomeUiState> = combine(
        repository.storageStats,
        repository.recentDocuments,
        repository.uploadProgress,
        repository.queueSummary
    ) { stats, recent, progress, queue ->
        HomeUiState(
            stats = stats,
            recentDocuments = recent,
            uploadProgress = progress,
            queueSummary = queue
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = HomeUiState()
    )

    fun cancelAllProcessing() {
        viewModelScope.launch { processingManager.cancelAll() }
    }

    fun retryFailedProcessing() {
        viewModelScope.launch { processingManager.retryFailedJobs() }
    }

    class Factory(
        private val repository: DocumentRepository,
        private val processingManager: ProcessingManager
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return HomeViewModel(repository, processingManager) as T
        }
    }
}
