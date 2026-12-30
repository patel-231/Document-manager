package com.example.domain.repository

import com.example.domain.model.Category
import com.example.domain.model.Document
import com.example.domain.model.DocumentDetail
import com.example.domain.model.ImportRequest
import com.example.domain.model.IntegrityReport
import com.example.domain.model.ProcessingJob
import com.example.domain.model.ProcessingQueueSummary
import com.example.domain.model.SearchFilter
import com.example.domain.model.SearchResultItem
import com.example.domain.model.StorageStats
import com.example.domain.model.UploadProgress
import com.example.domain.model.UploadSummary
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

interface DocumentRepository {
    val uploadProgress: StateFlow<UploadProgress?>
    val allDocuments: Flow<List<Document>>
    val recentDocuments: Flow<List<Document>>
    val categories: Flow<List<Category>>
    val storageStats: Flow<StorageStats>
    val processingJobs: Flow<List<ProcessingJob>>
    val queueSummary: Flow<ProcessingQueueSummary>

    fun observeDocumentDetail(documentId: String): Flow<DocumentDetail?>
    fun observeDocumentsByCategory(categoryId: String?): Flow<List<Document>>

    suspend fun importDocuments(requests: List<ImportRequest>): UploadSummary
    suspend fun search(filter: SearchFilter): List<SearchResultItem>
    suspend fun updateDocumentTitleAndCategory(documentId: String, title: String, categoryId: String)
    suspend fun saveManualPageText(documentId: String, pageNumber: Int, text: String)
    suspend fun updateDocumentNotes(documentId: String, notes: String)
    suspend fun reExtractDocument(documentId: String, enhancedHandwriting: Boolean = false)
    suspend fun deleteDocument(documentId: String)

    suspend fun addCategory(name: String, colorKey: String): Result<Category>
    suspend fun deleteCategory(categoryId: String): Result<Unit>

    suspend fun verifyVaultIntegrity(): IntegrityReport
    suspend fun clearAllData()
}
