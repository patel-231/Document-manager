package com.example.domain.processing

import com.example.domain.model.ProcessingJob
import kotlinx.coroutines.flow.Flow

interface ProcessingManager {
    val activeJobs: Flow<List<ProcessingJob>>
    suspend fun enqueueExtraction(documentId: String, documentTitle: String)
    suspend fun retryFailedJobs()
}
