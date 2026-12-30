package com.example.domain.processing

import com.example.domain.model.ProcessingJob
import com.example.domain.model.ProcessingQueueSummary
import kotlinx.coroutines.flow.Flow

/**
 * Clean background processing boundary so WorkManager can be swapped
 * for a dedicated foreground service adapter in the future if OS quotas require it.
 */
interface ProcessingManager {
    val activeJobs: Flow<List<ProcessingJob>>
    val queueSummary: Flow<ProcessingQueueSummary>

    suspend fun enqueueExtraction(
        documentId: String,
        documentTitle: String,
        batchId: String? = null,
        enhancedHandwriting: Boolean = false
    )
    suspend fun cancelJob(jobId: String)
    suspend fun cancelAll()
    suspend fun retryJob(jobId: String)
    suspend fun retryFailedJobs()
    suspend fun reconcileAndResumeIfNeeded()
}
