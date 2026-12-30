package com.example.ui.screens.processing

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.domain.model.JobStatus
import com.example.domain.model.ProcessingJob
import com.example.domain.model.ProcessingQueueSummary
import com.example.domain.processing.ProcessingManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class ProcessingFilter(val label: String) {
    ALL("All"),
    PROCESSING("Processing"),
    COMPLETED("Completed"),
    FAILED("Failed"),
    CANCELLED("Cancelled")
}

data class ProcessingHistoryUiState(
    val summary: ProcessingQueueSummary = ProcessingQueueSummary(),
    val filter: ProcessingFilter = ProcessingFilter.ALL,
    val filteredJobs: List<ProcessingJob> = emptyList(),
    val allJobs: List<ProcessingJob> = emptyList()
)

class ProcessingHistoryViewModel(
    private val processingManager: ProcessingManager
) : ViewModel() {

    private val selectedFilter = MutableStateFlow(ProcessingFilter.ALL)

    val uiState: StateFlow<ProcessingHistoryUiState> = combine(
        processingManager.activeJobs,
        processingManager.queueSummary,
        selectedFilter
    ) { jobs, summary, filter ->
        val filtered = when (filter) {
            ProcessingFilter.ALL -> jobs
            ProcessingFilter.PROCESSING -> jobs.filter { it.status.isActive }
            ProcessingFilter.COMPLETED -> jobs.filter { it.status == JobStatus.COMPLETED }
            ProcessingFilter.FAILED -> jobs.filter { it.status == JobStatus.FAILED }
            ProcessingFilter.CANCELLED -> jobs.filter { it.status == JobStatus.CANCELLED }
        }
        ProcessingHistoryUiState(
            summary = summary,
            filter = filter,
            filteredJobs = filtered,
            allJobs = jobs
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ProcessingHistoryUiState()
    )

    fun selectFilter(filter: ProcessingFilter) {
        selectedFilter.value = filter
    }

    fun cancelJob(jobId: String) {
        viewModelScope.launch { processingManager.cancelJob(jobId) }
    }

    fun cancelAll() {
        viewModelScope.launch { processingManager.cancelAll() }
    }

    fun retryJob(jobId: String) {
        viewModelScope.launch { processingManager.retryJob(jobId) }
    }

    fun retryFailed() {
        viewModelScope.launch { processingManager.retryFailedJobs() }
    }

    class Factory(private val processingManager: ProcessingManager) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return ProcessingHistoryViewModel(processingManager) as T
        }
    }
}
