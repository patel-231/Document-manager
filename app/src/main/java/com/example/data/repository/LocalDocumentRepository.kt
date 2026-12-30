package com.example.data.repository

import android.content.Context
import com.example.data.intelligence.DocumentIntelligenceCoordinator
import com.example.data.local.DocVaultDatabase
import com.example.data.local.dao.AiProcessingLogDao
import com.example.data.local.dao.CategoryDao
import com.example.data.local.dao.DocumentDao
import com.example.data.local.dao.DocumentIntelligenceDao
import com.example.data.local.dao.DocumentKeywordDao
import com.example.data.local.dao.DocumentMetadataDao
import com.example.data.local.dao.DocumentPageDao
import com.example.data.local.dao.ExtractedFieldDao
import com.example.data.local.dao.ProcessingJobDao
import com.example.data.local.dao.VisualAnalysisDao
import com.example.data.local.entity.CategoryEntity
import com.example.data.local.entity.DocumentEntity
import com.example.data.local.entity.DocumentIntelligenceEntity
import com.example.data.local.entity.DocumentMetadataEntity
import com.example.data.local.entity.DocumentPageEntity
import com.example.data.local.entity.ExtractedFieldEntity
import com.example.data.local.toDomain
import com.example.data.preferences.SettingsPreferences
import com.example.data.processing.DocumentIntelligenceWorker
import com.example.domain.intelligence.CloudConsentPayload
import com.example.domain.model.AiAnalysisStatus
import com.example.domain.model.Category
import com.example.domain.model.Document
import com.example.domain.model.DocumentDetail
import com.example.domain.model.DocumentIntelligenceBundle
import com.example.domain.model.DocumentKind
import com.example.domain.model.ExtractionStatus
import com.example.domain.model.FieldExtractionMethod
import com.example.domain.model.FieldVerificationStatus
import com.example.domain.model.ImportRequest
import com.example.domain.model.IntegrityReport
import com.example.domain.model.ProcessingJob
import com.example.domain.model.ProcessingQueueSummary
import com.example.domain.model.SearchFilter
import com.example.domain.model.SearchResultItem
import com.example.domain.model.StorageStats
import com.example.domain.model.UploadProgress
import com.example.domain.model.UploadSummary
import com.example.domain.processing.ProcessingManager
import com.example.domain.repository.DocumentRepository
import com.example.domain.search.DocumentSearchEngine
import com.example.domain.storage.FileStorageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.UUID

class LocalDocumentRepository(
    private val context: Context,
    private val categoryDao: CategoryDao,
    private val documentDao: DocumentDao,
    private val pageDao: DocumentPageDao,
    private val metadataDao: DocumentMetadataDao,
    private val jobDao: ProcessingJobDao,
    private val intelligenceDao: DocumentIntelligenceDao,
    private val extractedFieldDao: ExtractedFieldDao,
    private val keywordDao: DocumentKeywordDao,
    private val visualAnalysisDao: VisualAnalysisDao,
    private val processingLogDao: AiProcessingLogDao,
    private val intelligenceCoordinator: DocumentIntelligenceCoordinator,
    private val storageManager: FileStorageManager,
    private val searchEngine: DocumentSearchEngine,
    private val processingManager: ProcessingManager,
    private val settingsPreferences: SettingsPreferences
) : DocumentRepository {

    private val _uploadProgress = MutableStateFlow<UploadProgress?>(null)
    override val uploadProgress: StateFlow<UploadProgress?> = _uploadProgress.asStateFlow()

    override val allDocuments: Flow<List<Document>> =
        documentDao.observeAll().map { rows -> rows.map { it.toDomain() } }

    override val recentDocuments: Flow<List<Document>> =
        documentDao.observeRecent(10).map { rows -> rows.map { it.toDomain() } }

    override val categories: Flow<List<Category>> =
        categoryDao.observeAllWithCounts().map { rows -> rows.map { it.toDomain() } }

    override val processingJobs: Flow<List<ProcessingJob>> = processingManager.activeJobs

    override val queueSummary: Flow<ProcessingQueueSummary> = processingManager.queueSummary

    override val storageStats: Flow<StorageStats> = combine(
        allDocuments,
        pageDao.observeIndexedPageCount(),
        jobDao.observePendingCount()
    ) { docs, indexedPages, pendingJobs ->
        val startOfDay = startOfTodayMillis()
        StorageStats(
            totalDocuments = docs.size,
            addedToday = docs.count { it.uploadedAt >= startOfDay },
            totalBytes = docs.sumOf { it.fileSizeBytes },
            totalPagesIndexed = indexedPages,
            pdfCount = docs.count { it.mimeType.equals("application/pdf", ignoreCase = true) },
            imageCount = docs.count { it.mimeType.startsWith("image/", ignoreCase = true) },
            pendingJobsCount = pendingJobs
        )
    }

    override fun observeDocumentDetail(documentId: String): Flow<DocumentDetail?> {
        val coreFlow = combine(
            documentDao.observeById(documentId),
            pageDao.observeByDocumentId(documentId),
            metadataDao.observeByDocumentId(documentId),
            jobDao.observeLatestForDocument(documentId)
        ) { docRow, pageRows, metaRow, jobRow ->
            docRow?.let {
                DocumentDetail(
                    document = it.toDomain(),
                    pages = pageRows.map { p -> p.toDomain() },
                    metadata = metaRow?.toDomain(),
                    latestJob = jobRow?.toDomain()
                )
            }
        }
        val intelligenceFlow = combine(
            intelligenceDao.observeByDocumentId(documentId),
            extractedFieldDao.observeByDocumentId(documentId),
            keywordDao.observeByDocumentId(documentId),
            visualAnalysisDao.observeByDocumentId(documentId),
            processingLogDao.observeByDocumentId(documentId)
        ) { intel, fields, keywords, visuals, logs ->
            val validated = keywords.map { it.toDomain() }
            DocumentIntelligenceBundle(
                intelligence = intel?.toDomain(),
                fields = fields.map { it.toDomain() },
                keywords = validated.map { it.keyword },
                validatedKeywords = validated,
                visualAnalyses = visuals.map { it.toDomain() },
                processingLogs = logs.map { it.toDomain() }
            )
        }
        return combine(coreFlow, intelligenceFlow) { detail, intelBundle ->
            detail?.copy(intelligenceBundle = intelBundle)
        }
    }

    override fun observeDocumentsByCategory(categoryId: String?): Flow<List<Document>> {
        return if (categoryId == null) {
            allDocuments
        } else {
            documentDao.observeByCategory(categoryId).map { rows -> rows.map { it.toDomain() } }
        }
    }

    override suspend fun importDocuments(requests: List<ImportRequest>): UploadSummary =
        withContext(Dispatchers.IO) {
            if (requests.isEmpty()) {
                return@withContext UploadSummary(0, emptyList(), emptyList())
            }

            // Ensure default system categories exist before FK insert
            categoryDao.insertAll(DocVaultDatabase.SYSTEM_CATEGORIES)
            val autoExtract = settingsPreferences.autoExtractEnabled.first()
            val batchId = UUID.randomUUID().toString()

            var importedCount = 0
            val duplicates = mutableListOf<String>()
            val failures = mutableListOf<String>()

            requests.forEachIndexed { index, req ->
                _uploadProgress.value = UploadProgress(
                    currentFileIndex = index + 1,
                    totalFiles = requests.size,
                    currentFileName = req.displayName,
                    isRunning = true
                )

                val documentId = UUID.randomUUID().toString()
                try {
                    val stored = storageManager.copyFromUri(
                        documentId = documentId,
                        uri = req.uri,
                        originalFileName = req.displayName,
                        mimeType = req.mimeType
                    )

                    val existingByHash = documentDao.getByHash(stored.sha256Hash)
                    if (existingByHash != null) {
                        storageManager.deleteDocumentDirectory(documentId)
                        duplicates.add(req.displayName)
                        return@forEachIndexed
                    }

                    val now = System.currentTimeMillis()
                    val cleanTitle = req.displayName
                        .substringBeforeLast('.')
                        .replace(Regex("[_\\-]+"), " ")
                        .replace(Regex("\\s+"), " ")
                        .trim()
                        .ifBlank { req.displayName }

                    val initialStatus = if (autoExtract) ExtractionStatus.PENDING else ExtractionStatus.NO_TEXT_FOUND
                    val entity = DocumentEntity(
                        id = documentId,
                        title = cleanTitle,
                        originalFileName = req.displayName,
                        storedRelativePath = stored.relativePath,
                        mimeType = req.mimeType,
                        fileSizeBytes = stored.sizeBytes,
                        sha256Hash = stored.sha256Hash,
                        pageCount = 1,
                        categoryId = DocVaultDatabase.DEFAULT_CATEGORY_ID,
                        extractionStatus = initialStatus.name,
                        extractionNote = if (autoExtract) "Queued for local extraction" else "Auto-extraction paused in Settings",
                        uploadedAt = now,
                        updatedAt = now,
                        sourceUriString = req.uri.toString()
                    )

                    documentDao.insert(entity)
                    metadataDao.upsert(DocumentMetadataEntity(documentId = documentId))
                    importedCount++

                    if (autoExtract) {
                        intelligenceCoordinator.markWaiting(documentId)
                        processingManager.enqueueExtraction(documentId, cleanTitle, batchId = batchId)
                    }
                } catch (_: Throwable) {
                    storageManager.deleteDocumentDirectory(documentId)
                    failures.add(req.displayName)
                }
            }

            _uploadProgress.value = null
            UploadSummary(
                importedCount = importedCount,
                duplicateFiles = duplicates,
                failedFiles = failures
            )
        }

    override suspend fun search(filter: SearchFilter): List<SearchResultItem> =
        searchEngine.search(filter)

    override suspend fun updateDocumentTitleAndCategory(
        documentId: String,
        title: String,
        categoryId: String
    ) = withContext(Dispatchers.IO) {
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return@withContext
        documentDao.updateTitleAndCategory(
            id = documentId,
            title = trimmed,
            categoryId = categoryId,
            updatedAt = System.currentTimeMillis()
        )
    }

    override suspend fun saveManualPageText(documentId: String, pageNumber: Int, text: String) =
        withContext(Dispatchers.IO) {
            val existing = pageDao.getPage(documentId, pageNumber)
            val entity = DocumentPageEntity(
                id = existing?.id ?: 0,
                documentId = documentId,
                pageNumber = pageNumber,
                extractedText = text.trim(),
                isManualEntry = true,
                widthPx = existing?.widthPx,
                heightPx = existing?.heightPx,
                extractionMethod = com.example.domain.model.PageExtractionMethod.MANUAL.name,
                ocrStatus = com.example.domain.model.PageOcrStatus.COMPLETED.name,
                ocrConfidence = existing?.ocrConfidence,
                watermarkStatus = existing?.watermarkStatus ?: com.example.domain.model.WatermarkStatus.NONE.name,
                detectedWatermarkText = existing?.detectedWatermarkText,
                processingError = null
            )
            pageDao.insert(entity)

            val doc = documentDao.getById(documentId) ?: return@withContext
            val hasAnyText = pageDao.getByDocumentId(documentId).any { it.extractedText.isNotBlank() }
            documentDao.updateExtractionState(
                id = documentId,
                status = if (hasAnyText) ExtractionStatus.COMPLETED.name else ExtractionStatus.NO_TEXT_FOUND.name,
                note = if (hasAnyText) "Indexed with local text / manual entry." else "No text stored.",
                pageCount = doc.pageCount.coerceAtLeast(pageNumber),
                updatedAt = System.currentTimeMillis()
            )
        }

    override suspend fun updateDocumentNotes(documentId: String, notes: String) =
        withContext(Dispatchers.IO) {
            val existing = metadataDao.getByDocumentId(documentId)
            if (existing == null) {
                metadataDao.upsert(DocumentMetadataEntity(documentId = documentId, notes = notes.trim()))
            } else {
                metadataDao.updateNotes(documentId, notes.trim())
            }
        }

    override suspend fun reExtractDocument(documentId: String, enhancedHandwriting: Boolean) = withContext(Dispatchers.IO) {
        val doc = documentDao.getById(documentId) ?: return@withContext
        processingManager.enqueueExtraction(
            documentId = doc.id,
            documentTitle = doc.title,
            enhancedHandwriting = enhancedHandwriting
        )
    }

    override suspend fun deleteDocument(documentId: String) = withContext(Dispatchers.IO) {
        val doc = documentDao.getById(documentId) ?: return@withContext
        documentDao.deleteById(documentId)
        storageManager.deleteDocumentDirectory(doc.id)
    }

    override suspend fun saveGeneratedTitle(
        documentId: String,
        newTitle: String,
        applyAsDisplayTitle: Boolean
    ) = withContext(Dispatchers.IO) {
        val trimmed = newTitle.trim()
        if (trimmed.isEmpty()) return@withContext
        val now = System.currentTimeMillis()
        val existing = intelligenceDao.getByDocumentId(documentId)
        val updated = (existing ?: DocumentIntelligenceEntity(
            id = DocumentIntelligenceCoordinator.intelId(documentId),
            documentId = documentId,
            documentType = DocumentKind.OTHER.name,
            processingStatus = AiAnalysisStatus.COMPLETED.name,
            createdAt = now,
            updatedAt = now
        )).copy(
            generatedTitle = trimmed,
            generatedTitleUserEdited = true,
            updatedAt = now
        )
        intelligenceDao.upsert(updated)
        if (applyAsDisplayTitle) {
            val doc = documentDao.getById(documentId)
            if (doc != null) {
                documentDao.updateTitleAndCategory(doc.id, trimmed, doc.categoryId, now)
            }
        }
    }

    override suspend fun saveUserDescription(documentId: String, newDescription: String) =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val cleaned = newDescription.trim().ifBlank { null }
            val existing = intelligenceDao.getByDocumentId(documentId) ?: return@withContext
            intelligenceDao.upsert(
                existing.copy(
                    userCorrectedDescription = cleaned,
                    updatedAt = now
                )
            )
        }

    override suspend fun setDatasetConsent(documentId: String, consented: Boolean) =
        withContext(Dispatchers.IO) {
            intelligenceDao.updateDatasetConsent(documentId, consented, System.currentTimeMillis())
        }

    override suspend fun updateCloudSyncStatus(
        documentId: String,
        status: com.example.domain.model.CloudSyncStatus
    ) = withContext(Dispatchers.IO) {
        intelligenceDao.updateCloudSyncStatus(documentId, status.name, System.currentTimeMillis())
    }

    override fun observeConsentedDatasetCount(): Flow<Int> =
        intelligenceDao.observeConsentedDatasetCount()

    override suspend fun updateIntelligenceType(documentId: String, kind: DocumentKind) =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val existing = intelligenceDao.getByDocumentId(documentId)
            intelligenceDao.upsert(
                (existing ?: DocumentIntelligenceEntity(
                    id = DocumentIntelligenceCoordinator.intelId(documentId),
                    documentId = documentId,
                    documentType = kind.name,
                    createdAt = now,
                    updatedAt = now
                )).copy(
                    documentType = kind.name,
                    documentTypeUserEdited = true,
                    updatedAt = now
                )
            )
            // Re-run local extraction using the user-selected document type schema
            // (all USER_VERIFIED / USER_EDITED fields remain strictly protected!)
            intelligenceCoordinator.analyzeDocument(
                documentId = documentId,
                forcedKindOverride = kind
            )
            Unit
        }

    override suspend fun updateIntelligenceCategory(documentId: String, categoryId: String) =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val existing = intelligenceDao.getByDocumentId(documentId)
            intelligenceDao.upsert(
                (existing ?: DocumentIntelligenceEntity(
                    id = DocumentIntelligenceCoordinator.intelId(documentId),
                    documentId = documentId,
                    documentType = DocumentKind.OTHER.name,
                    createdAt = now,
                    updatedAt = now
                )).copy(
                    categoryId = categoryId,
                    categoryUserEdited = true,
                    updatedAt = now
                )
            )
            val doc = documentDao.getById(documentId)
            if (doc != null && categoryDao.getById(categoryId) != null) {
                documentDao.updateTitleAndCategory(doc.id, doc.title, categoryId, now)
            }
        }

    override suspend fun updateExtractedField(
        documentId: String,
        fieldName: String,
        fieldLabel: String,
        newValue: String?
    ) = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val existing = extractedFieldDao.getField(documentId, fieldName)
        val cleanValue = newValue?.trim()?.ifBlank { null }
        extractedFieldDao.upsert(
            ExtractedFieldEntity(
                id = existing?.id ?: 0L,
                documentId = documentId,
                fieldName = fieldName,
                fieldLabel = existing?.fieldLabel ?: fieldLabel,
                fieldValue = cleanValue,
                sourcePage = existing?.sourcePage,
                supportingText = existing?.supportingText,
                confidence = if (cleanValue != null) 1.0f else null,
                verificationStatus = FieldVerificationStatus.USER_EDITED.name,
                extractionMethod = FieldExtractionMethod.USER_MANUAL.name,
                hasConflict = false,
                conflictCandidates = null,
                updatedAt = now
            )
        )
        recomputeReviewStatusIfResolved(documentId, now)
    }

    override suspend fun verifyExtractedField(documentId: String, fieldName: String) =
        withContext(Dispatchers.IO) {
            val existing = extractedFieldDao.getField(documentId, fieldName) ?: return@withContext
            val now = System.currentTimeMillis()
            extractedFieldDao.upsert(
                existing.copy(
                    verificationStatus = FieldVerificationStatus.USER_VERIFIED.name,
                    confidence = 1.0f,
                    hasConflict = false,
                    conflictCandidates = null,
                    updatedAt = now
                )
            )
            recomputeReviewStatusIfResolved(documentId, now)
        }

    private suspend fun recomputeReviewStatusIfResolved(documentId: String, now: Long) {
        val intel = intelligenceDao.getByDocumentId(documentId) ?: return
        if (intel.processingStatus != AiAnalysisStatus.NEEDS_REVIEW.name) return
        val remainingConflicts = extractedFieldDao.getByDocumentId(documentId).any { it.hasConflict }
        if (!remainingConflicts && intel.documentType != DocumentKind.OTHER.name) {
            intelligenceDao.upsert(
                intel.copy(
                    processingStatus = AiAnalysisStatus.COMPLETED.name,
                    conflictNotes = null,
                    updatedAt = now
                )
            )
        }
    }

    override suspend fun reAnalyzeDocument(documentId: String, preferCloudWithConsent: Boolean) =
        withContext(Dispatchers.IO) {
            intelligenceCoordinator.markWaiting(documentId)
            DocumentIntelligenceWorker.enqueue(context, documentId, preferCloudWithConsent)
        }

    override suspend fun buildCloudConsentPreview(documentId: String): CloudConsentPayload? =
        intelligenceCoordinator.buildCloudConsentPreview(documentId)

    override suspend fun addCategory(name: String, colorKey: String): Result<Category> =
        withContext(Dispatchers.IO) {
            runCatching {
                val trimmed = name.trim()
                require(trimmed.length in 2..24) { "Category name must be 2–24 characters" }
                require(categoryDao.getByName(trimmed) == null) { "Category already exists" }
                val entity = CategoryEntity(
                    id = "cat_${UUID.randomUUID().toString().take(8)}",
                    name = trimmed,
                    colorKey = colorKey,
                    isSystem = false
                )
                categoryDao.insert(entity)
                entity.toDomain(0)
            }
        }

    override suspend fun deleteCategory(categoryId: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val cat = categoryDao.getById(categoryId) ?: error("Category not found")
                require(!cat.isSystem) { "Built-in categories cannot be deleted" }
                documentDao.reassignCategory(categoryId, DocVaultDatabase.DEFAULT_CATEGORY_ID)
                categoryDao.deleteCustomCategory(categoryId)
            }
        }

    override suspend fun verifyVaultIntegrity(): IntegrityReport {
        val docs = documentDao.getAllWithCategory().map { it.toDomain() }
        return storageManager.verifyIntegrity(docs)
    }

    override suspend fun clearAllData() = withContext(Dispatchers.IO) {
        jobDao.deleteAll()
        documentDao.deleteAll()
        storageManager.clearAllVaultFiles()
    }

    private fun startOfTodayMillis(): Long {
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }
}
