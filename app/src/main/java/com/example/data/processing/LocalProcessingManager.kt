package com.example.data.processing

import com.example.data.local.DocVaultDatabase
import com.example.data.local.dao.CategoryDao
import com.example.data.local.dao.DocumentDao
import com.example.data.local.dao.DocumentMetadataDao
import com.example.data.local.dao.DocumentPageDao
import com.example.data.local.dao.ProcessingJobDao
import com.example.data.local.entity.DocumentMetadataEntity
import com.example.data.local.entity.DocumentPageEntity
import com.example.data.local.entity.ProcessingJobEntity
import com.example.data.local.toDomain
import com.example.domain.extraction.DocumentMetadataAnalyzer
import com.example.domain.extraction.DocumentTextExtractor
import com.example.domain.model.ExtractionStatus
import com.example.domain.model.JobStatus
import com.example.domain.model.ProcessingJob
import com.example.domain.processing.ProcessingManager
import com.example.domain.storage.FileStorageManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/**
 * Background local document processing queue.
 * Processes extraction jobs sequentially on Dispatchers.IO without blocking UI,
 * updates Room status reactively, and never logs document contents.
 */
class LocalProcessingManager(
    private val documentDao: DocumentDao,
    private val pageDao: DocumentPageDao,
    private val metadataDao: DocumentMetadataDao,
    private val categoryDao: CategoryDao,
    private val jobDao: ProcessingJobDao,
    private val storageManager: FileStorageManager,
    private val textExtractor: DocumentTextExtractor,
    private val metadataAnalyzer: DocumentMetadataAnalyzer
) : ProcessingManager {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val processingMutex = Mutex()

    override val activeJobs: Flow<List<ProcessingJob>> =
        jobDao.observeAll().map { rows -> rows.map { it.toDomain() } }

    override suspend fun enqueueExtraction(documentId: String, documentTitle: String) {
        val now = System.currentTimeMillis()
        val job = ProcessingJobEntity(
            id = UUID.randomUUID().toString(),
            documentId = documentId,
            documentTitle = documentTitle,
            status = JobStatus.QUEUED.name,
            progress = 0.05f,
            message = "Queued for local extraction",
            createdAt = now,
            updatedAt = now
        )
        jobDao.upsert(job)
        scope.launch {
            runJob(job)
        }
    }

    override suspend fun retryFailedJobs() {
        val failed = jobDao.getFailedJobs()
        for (job in failed) {
            enqueueExtraction(job.documentId, job.documentTitle)
        }
    }

    private suspend fun runJob(initialJob: ProcessingJobEntity) {
        processingMutex.withLock {
            val doc = documentDao.getById(initialJob.documentId) ?: return@withLock
            val startNow = System.currentTimeMillis()
            jobDao.upsert(
                initialJob.copy(
                    status = JobStatus.RUNNING.name,
                    progress = 0.1f,
                    message = "Opening local original",
                    updatedAt = startNow
                )
            )
            documentDao.updateExtractionState(
                id = doc.id,
                status = ExtractionStatus.PROCESSING.name,
                note = "Extracting text locally…",
                pageCount = doc.pageCount,
                updatedAt = startNow
            )

            try {
                val file = storageManager.getFile(doc.storedRelativePath)
                val result = textExtractor.extract(file, doc.mimeType) { progress, message ->
                    scope.launch {
                        jobDao.upsert(
                            initialJob.copy(
                                status = JobStatus.RUNNING.name,
                                progress = progress.coerceIn(0.1f, 0.9f),
                                message = message,
                                updatedAt = System.currentTimeMillis()
                            )
                        )
                    }
                }

                // Preserve any manual text entries the user previously saved if auto-extraction found none
                val existingManualPages = pageDao.getByDocumentId(doc.id).filter { it.isManualEntry }
                val finalStatus = if (result.pages.isEmpty() && existingManualPages.isNotEmpty()) {
                    ExtractionStatus.COMPLETED
                } else {
                    result.status
                }

                if (result.pages.isNotEmpty()) {
                    pageDao.deleteByDocumentId(doc.id)
                    pageDao.insertAll(
                        result.pages.map { page ->
                            DocumentPageEntity(
                                documentId = doc.id,
                                pageNumber = page.pageNumber,
                                extractedText = page.text,
                                isManualEntry = false,
                                widthPx = page.widthPx,
                                heightPx = page.heightPx
                            )
                        }
                    )
                }

                val existingMeta = metadataDao.getByDocumentId(doc.id)
                val analyzed = metadataAnalyzer.analyze(
                    documentId = doc.id,
                    originalFileName = doc.originalFileName,
                    pages = result.pages,
                    imageWidthPx = result.imageWidthPx,
                    imageHeightPx = result.imageHeightPx,
                    capturedDate = result.capturedDate
                )

                metadataDao.upsert(
                    DocumentMetadataEntity(
                        documentId = doc.id,
                        detectedType = analyzed.detectedType,
                        suggestedTitle = analyzed.suggestedTitle,
                        keywords = analyzed.keywords,
                        detectedDates = analyzed.detectedDates,
                        referenceNumbers = analyzed.referenceNumbers,
                        imageWidthPx = analyzed.imageWidthPx,
                        imageHeightPx = analyzed.imageHeightPx,
                        capturedDate = analyzed.capturedDate,
                        notes = existingMeta?.notes.orEmpty()
                    )
                )

                // Auto-assign detected category only if document is currently in default General category
                val suggestedCategory = analyzed.detectedType?.let { typeName ->
                    categoryDao.getByName(typeName)
                }
                if (doc.categoryId == DocVaultDatabase.DEFAULT_CATEGORY_ID &&
                    suggestedCategory != null &&
                    suggestedCategory.id != doc.categoryId
                ) {
                    documentDao.updateTitleAndCategory(
                        id = doc.id,
                        title = doc.title,
                        categoryId = suggestedCategory.id,
                        updatedAt = System.currentTimeMillis()
                    )
                }

                val doneNow = System.currentTimeMillis()
                documentDao.updateExtractionState(
                    id = doc.id,
                    status = finalStatus.name,
                    note = result.note,
                    pageCount = result.pageCount.coerceAtLeast(1),
                    updatedAt = doneNow
                )

                jobDao.upsert(
                    initialJob.copy(
                        status = JobStatus.COMPLETED.name,
                        progress = 1f,
                        message = when (finalStatus) {
                            ExtractionStatus.COMPLETED -> "Indexed ${result.pages.size.coerceAtLeast(existingManualPages.size)} page(s)"
                            ExtractionStatus.NO_TEXT_FOUND -> "No embedded text found"
                            else -> result.note ?: "Finished"
                        },
                        updatedAt = doneNow
                    )
                )
            } catch (_: Throwable) {
                val failNow = System.currentTimeMillis()
                documentDao.updateExtractionState(
                    id = doc.id,
                    status = ExtractionStatus.FAILED.name,
                    note = "Local extraction encountered an error. Your original file remains safe.",
                    pageCount = doc.pageCount.coerceAtLeast(1),
                    updatedAt = failNow
                )
                jobDao.upsert(
                    initialJob.copy(
                        status = JobStatus.FAILED.name,
                        progress = 1f,
                        message = "Extraction failed",
                        updatedAt = failNow
                    )
                )
            }
        }
    }
}
