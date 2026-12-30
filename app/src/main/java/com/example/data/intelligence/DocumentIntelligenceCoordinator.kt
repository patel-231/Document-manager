package com.example.data.intelligence

import com.example.data.local.DocVaultDatabase
import com.example.data.local.dao.AiProcessingLogDao
import com.example.data.local.dao.CategoryDao
import com.example.data.local.dao.DocumentDao
import com.example.data.local.dao.DocumentIntelligenceDao
import com.example.data.local.dao.DocumentKeywordDao
import com.example.data.local.dao.DocumentMetadataDao
import com.example.data.local.dao.DocumentPageDao
import com.example.data.local.dao.ExtractedFieldDao
import com.example.data.local.dao.VisualAnalysisDao
import com.example.data.local.entity.AiProcessingLogEntity
import com.example.data.local.entity.DocumentIntelligenceEntity
import com.example.data.local.entity.DocumentKeywordEntity
import com.example.data.local.entity.DocumentMetadataEntity
import com.example.data.local.entity.ExtractedFieldEntity
import com.example.data.local.entity.VisualAnalysisEntity
import com.example.domain.intelligence.AIProviderManager
import com.example.domain.intelligence.AiAnalysisRequest
import com.example.domain.intelligence.AiPageInput
import com.example.domain.intelligence.CloudConsentPayload
import com.example.domain.intelligence.MultimodalPageSelector
import com.example.domain.model.AiAnalysisStatus
import com.example.domain.model.AiProviderMode
import com.example.domain.model.CloudSyncStatus
import com.example.domain.model.DocumentKind
import com.example.domain.model.FieldVerificationStatus
import com.example.domain.model.KeywordType
import com.example.domain.model.PageExtractionMethod
import com.example.domain.model.PageOcrStatus
import com.example.domain.model.ValidatedKeyword
import com.example.domain.storage.FileStorageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Coordinates multimodal Phase 3A Document Intelligence end-to-end against Room:
 * - Reads existing extracted pages in bounded chunks (never re-runs OCR).
 * - Resolves original file path for local visual metadata inspection or consented Gemini vision analysis.
 * - Persists visual_analysis, validated keywords (with type & relevance), and minimal processing logs.
 * - Preserves ALL user-verified/user-edited fields, title/type/category, corrected description, and dataset consent.
 */
class DocumentIntelligenceCoordinator(
    private val categoryDao: CategoryDao,
    private val documentDao: DocumentDao,
    private val pageDao: DocumentPageDao,
    private val metadataDao: DocumentMetadataDao,
    private val intelligenceDao: DocumentIntelligenceDao,
    private val extractedFieldDao: ExtractedFieldDao,
    private val keywordDao: DocumentKeywordDao,
    private val visualAnalysisDao: VisualAnalysisDao,
    private val processingLogDao: AiProcessingLogDao,
    private val storageManager: FileStorageManager,
    private val providerManager: AIProviderManager
) {

    suspend fun buildCloudConsentPreview(documentId: String): CloudConsentPayload? =
        withContext(Dispatchers.IO) {
            val doc = documentDao.getById(documentId) ?: return@withContext null
            val pages = loadBoundedPages(documentId, maxPages = 10)
            val intel = intelligenceDao.getByDocumentId(documentId)
            val title = intel?.generatedTitle?.takeIf { it.isNotBlank() } ?: doc.title
            providerManager.buildCloudConsentPayload(
                documentId = documentId,
                documentTitle = title,
                pages = pages,
                mimeType = doc.mimeType,
                totalPages = doc.pageCount.coerceAtLeast(pages.maxOfOrNull { it.pageNumber } ?: 1)
            )
        }

    suspend fun markWaiting(documentId: String) = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val existing = intelligenceDao.getByDocumentId(documentId)
        if (existing == null) {
            intelligenceDao.upsert(
                DocumentIntelligenceEntity(
                    id = intelId(documentId),
                    documentId = documentId,
                    documentType = DocumentKind.OTHER.name,
                    processingStatus = AiAnalysisStatus.WAITING.name,
                    createdAt = now,
                    updatedAt = now
                )
            )
        } else {
            intelligenceDao.updateStatus(documentId, AiAnalysisStatus.WAITING.name, null, now)
        }
    }

    suspend fun analyzeDocument(
        documentId: String,
        mode: AiProviderMode = AiProviderMode.LOCAL_ONLY,
        preferCloudWithConsent: Boolean = false,
        forcedKindOverride: DocumentKind? = null
    ): Result<AiAnalysisStatus> = withContext(Dispatchers.IO) {
        runCatching {
            val doc = documentDao.getById(documentId)
                ?: throw IllegalStateException("Document no longer exists")
            val existingIntel = intelligenceDao.getByDocumentId(documentId)
            val existingFieldsByName = extractedFieldDao.getByDocumentId(documentId)
                .associateBy { it.fieldName }
            val startNow = System.currentTimeMillis()

            intelligenceDao.upsert(
                (existingIntel ?: DocumentIntelligenceEntity(
                    id = intelId(documentId),
                    documentId = documentId,
                    documentType = DocumentKind.OTHER.name,
                    createdAt = startNow,
                    updatedAt = startNow
                )).copy(
                    processingStatus = AiAnalysisStatus.ANALYZING.name,
                    errorMessage = null,
                    updatedAt = startNow
                )
            )

            val pages = loadBoundedPages(documentId, maxPages = MAX_ANALYZED_PAGES)
            val totalPages = doc.pageCount.coerceAtLeast(pages.maxOfOrNull { it.pageNumber } ?: 1)
            val originalPath = runCatching { storageManager.getFile(doc.storedRelativePath).absolutePath }.getOrNull()
            val selectedVisionPages = if (preferCloudWithConsent) {
                MultimodalPageSelector.selectPriorityPages(doc.mimeType, totalPages, pages)
            } else {
                emptyList()
            }

            val effectiveForcedKind = forcedKindOverride
                ?: if (existingIntel?.documentTypeUserEdited == true) {
                    DocumentKind.fromStored(existingIntel.documentType)
                } else null

            val request = AiAnalysisRequest(
                documentId = documentId,
                originalFileName = doc.originalFileName,
                mimeType = doc.mimeType,
                totalPages = totalPages,
                pages = pages,
                originalFilePath = originalPath,
                selectedVisionPages = selectedVisionPages,
                forcedKind = effectiveForcedKind
            )

            val outputResult = providerManager.analyzeDocument(
                request = request,
                mode = mode,
                preferCloudWithConsent = preferCloudWithConsent
            )

            val output = outputResult.getOrElse { err ->
                val failNow = System.currentTimeMillis()
                intelligenceDao.updateStatus(
                    documentId = documentId,
                    status = AiAnalysisStatus.FAILED.name,
                    errorMessage = err.message?.take(200) ?: "Analysis failed.",
                    updatedAt = failNow
                )
                processingLogDao.insert(
                    AiProcessingLogEntity(
                        documentId = documentId,
                        provider = if (preferCloudWithConsent) providerManager.cloudVisionProvider.providerId else providerManager.localProvider.providerId,
                        model = if (preferCloudWithConsent) providerManager.cloudVisionProvider.modelVersion else providerManager.localProvider.modelVersion,
                        processingStatus = AiAnalysisStatus.FAILED.name,
                        processingDurationMs = (failNow - startNow).coerceAtLeast(0L),
                        errorCode = err::class.java.simpleName.take(80),
                        createdAt = failNow
                    )
                )
                throw err
            }

            val doneNow = System.currentTimeMillis()

            // Respect user-edited type/title/category/description/consent — never overwrite silently!
            val keepType = existingIntel?.documentTypeUserEdited == true && forcedKindOverride == null
            val finalType = if (keepType) existingIntel!!.documentType else output.documentType.name

            val keepTitle = existingIntel?.generatedTitleUserEdited == true
            val finalTitle = if (keepTitle) existingIntel!!.generatedTitle else output.generatedTitle

            val suggestedCategoryId = findOrFallbackCategoryId(output.suggestedCategoryName)
            val keepCategory = existingIntel?.categoryUserEdited == true && existingIntel.categoryId != null
            val finalCategoryId = if (keepCategory) existingIntel!!.categoryId else suggestedCategoryId

            intelligenceDao.upsert(
                DocumentIntelligenceEntity(
                    id = existingIntel?.id ?: intelId(documentId),
                    documentId = documentId,
                    documentType = finalType,
                    documentTypeUserEdited = existingIntel?.documentTypeUserEdited == true || forcedKindOverride != null,
                    contentType = output.contentType.name,
                    mainSubject = output.mainSubject,
                    generatedTitle = finalTitle,
                    generatedTitleUserEdited = keepTitle,
                    categoryId = finalCategoryId,
                    categoryUserEdited = keepCategory,
                    summary = output.summary,
                    detailedDescription = output.detailedDescription.ifBlank { output.summary },
                    userCorrectedDescription = existingIntel?.userCorrectedDescription,
                    processingStatus = output.status.name,
                    overallConfidence = output.overallConfidence,
                    detectedLanguage = output.detectedLanguage.name,
                    conflictNotes = output.conflictNotes,
                    aiProvider = output.providerId,
                    modelVersion = output.modelVersion,
                    datasetConsent = existingIntel?.datasetConsent == true,
                    datasetReviewStatus = existingIntel?.datasetReviewStatus ?: "PENDING",
                    cloudSyncStatus = if (existingIntel?.cloudSyncStatus == CloudSyncStatus.SYNCED.name) {
                        CloudSyncStatus.PENDING_SYNC.name
                    } else {
                        existingIntel?.cloudSyncStatus ?: CloudSyncStatus.LOCAL_ONLY.name
                    },
                    errorMessage = null,
                    createdAt = existingIntel?.createdAt ?: doneNow,
                    updatedAt = doneNow
                )
            )

            // Save extracted fields WITHOUT overwriting USER_VERIFIED or USER_EDITED rows
            val fieldsToKeep = ArrayList<ExtractedFieldEntity>()
            val processedNames = HashSet<String>()

            for (field in output.fields) {
                processedNames.add(field.fieldName)
                val existing = existingFieldsByName[field.fieldName]
                val existingStatus = FieldVerificationStatus.fromStored(existing?.verificationStatus)
                if (existing != null && existingStatus.isProtectedFromOverwrite) {
                    fieldsToKeep.add(existing)
                } else {
                    fieldsToKeep.add(
                        ExtractedFieldEntity(
                            id = existing?.id ?: 0L,
                            documentId = documentId,
                            fieldName = field.fieldName,
                            fieldLabel = field.fieldLabel,
                            fieldValue = field.fieldValue,
                            sourcePage = field.sourcePage,
                            supportingText = field.supportingText,
                            confidence = field.confidence,
                            verificationStatus = FieldVerificationStatus.AI_SUGGESTED.name,
                            extractionMethod = field.extractionMethod.name,
                            hasConflict = field.hasConflict,
                            conflictCandidates = field.conflictCandidates,
                            updatedAt = doneNow
                        )
                    )
                }
            }
            for ((name, existing) in existingFieldsByName) {
                if (name !in processedNames &&
                    FieldVerificationStatus.fromStored(existing.verificationStatus).isProtectedFromOverwrite
                ) {
                    fieldsToKeep.add(existing)
                }
            }

            extractedFieldDao.deleteUnverifiedForDocument(documentId)
            if (fieldsToKeep.isNotEmpty()) {
                extractedFieldDao.upsertAll(fieldsToKeep)
            }

            // Refresh validated keywords table cleanly
            keywordDao.deleteByDocumentId(documentId)
            val kwToSave = output.validatedKeywords.ifEmpty {
                output.keywords.distinct().map { ValidatedKeyword(it, KeywordType.TOPIC, 0.7f) }
            }
            if (kwToSave.isNotEmpty()) {
                keywordDao.insertAll(
                    kwToSave.distinctBy { it.keyword.lowercase() }.map { kw ->
                        DocumentKeywordEntity(
                            documentId = documentId,
                            keyword = kw.keyword,
                            keywordType = kw.keywordType.name,
                            relevanceScore = kw.relevanceScore
                        )
                    }
                )
            }

            // Refresh page-level visual analysis results
            visualAnalysisDao.deleteByDocumentId(documentId)
            if (output.visualAnalyses.isNotEmpty()) {
                visualAnalysisDao.upsertAll(
                    output.visualAnalyses.map { v ->
                        VisualAnalysisEntity(
                            documentId = documentId,
                            pageNumber = v.pageNumber,
                            mainSubject = v.mainSubject,
                            visualDescription = v.visualDescription,
                            detectedObjectsCsv = v.detectedObjects.joinToString("||"),
                            sceneType = v.sceneType,
                            visibleText = v.visibleText,
                            confidence = v.confidence,
                            providerId = v.providerId,
                            modelVersion = v.modelVersion,
                            createdAt = doneNow
                        )
                    }
                )
            }

            // Append minimal operational log (never stores sensitive document text)
            processingLogDao.insert(
                AiProcessingLogEntity(
                    documentId = documentId,
                    provider = output.providerId,
                    model = output.modelVersion,
                    processingStatus = output.status.name,
                    processingDurationMs = output.processingDurationMs.takeIf { it > 0L }
                        ?: (doneNow - startNow).coerceAtLeast(0L),
                    errorCode = output.errorCode,
                    createdAt = doneNow
                )
            )

            // Keep legacy document_metadata synchronized for search/backup
            val existingMeta = metadataDao.getByDocumentId(documentId)
            val dateSummary = fieldsToKeep
                .filter { it.fieldName.contains("date") && !it.fieldValue.isNullOrBlank() }
                .mapNotNull { it.fieldValue }
                .distinct()
                .take(6)
                .joinToString(", ")
            val refSummary = fieldsToKeep
                .filter {
                    (it.fieldName.contains("number") || it.fieldName == "gstin") &&
                        !it.fieldValue.isNullOrBlank()
                }
                .mapNotNull { it.fieldValue }
                .distinct()
                .take(6)
                .joinToString(", ")

            val detectedLabel = if (output.contentType.isVisualOnly && DocumentKind.fromStored(finalType) == DocumentKind.OTHER) {
                output.contentType.label
            } else {
                DocumentKind.fromStored(finalType).label
            }

            metadataDao.upsert(
                DocumentMetadataEntity(
                    documentId = documentId,
                    detectedType = detectedLabel,
                    suggestedTitle = finalTitle,
                    keywords = kwToSave.joinToString(", ") { it.keyword },
                    detectedDates = dateSummary.ifBlank { existingMeta?.detectedDates.orEmpty() },
                    referenceNumbers = refSummary.ifBlank { existingMeta?.referenceNumbers.orEmpty() },
                    imageWidthPx = existingMeta?.imageWidthPx,
                    imageHeightPx = existingMeta?.imageHeightPx,
                    capturedDate = existingMeta?.capturedDate,
                    notes = existingMeta?.notes.orEmpty()
                )
            )

            if (!keepCategory && doc.categoryId == DocVaultDatabase.DEFAULT_CATEGORY_ID &&
                finalCategoryId != null && finalCategoryId != doc.categoryId
            ) {
                docDaoUpdateCategorySafe(doc.id, doc.title, finalCategoryId, doneNow)
            }

            output.status
        }
    }

    private suspend fun docDaoUpdateCategorySafe(
        docId: String,
        title: String,
        categoryId: String,
        now: Long
    ) {
        if (categoryDao.getById(categoryId) != null) {
            documentDao.updateTitleAndCategory(docId, title, categoryId, now)
        }
    }

    private suspend fun findOrFallbackCategoryId(categoryName: String): String? {
        categoryDao.getByName(categoryName)?.let { return it.id }
        categoryDao.getByName("Other")?.let { return it.id }
        return DocVaultDatabase.DEFAULT_CATEGORY_ID.takeIf { categoryDao.getById(it) != null }
    }

    private suspend fun loadBoundedPages(documentId: String, maxPages: Int): List<AiPageInput> {
        val pageNumbers = pageDao.getPageNumbersForDocument(documentId)
        if (pageNumbers.isEmpty()) return emptyList()

        val selected = if (pageNumbers.size <= maxPages) {
            pageNumbers
        } else {
            val headCount = (maxPages - 5).coerceAtLeast(1)
            (pageNumbers.take(headCount) + pageNumbers.takeLast(5)).distinct()
        }

        val out = ArrayList<AiPageInput>(selected.size)
        for (pNum in selected) {
            val row = pageDao.getPage(documentId, pNum) ?: continue
            val clippedText = if (row.extractedText.length > MAX_CHARS_PER_PAGE) {
                row.extractedText.take(MAX_CHARS_PER_PAGE)
            } else row.extractedText
            out.add(
                AiPageInput(
                    pageNumber = row.pageNumber,
                    text = clippedText,
                    extractionMethod = runCatching { PageExtractionMethod.valueOf(row.extractionMethod) }
                        .getOrDefault(PageExtractionMethod.NATIVE_PDF),
                    ocrStatus = runCatching { PageOcrStatus.valueOf(row.ocrStatus) }
                        .getOrDefault(PageOcrStatus.COMPLETED),
                    ocrConfidence = row.ocrConfidence,
                    widthPx = row.widthPx,
                    heightPx = row.heightPx
                )
            )
        }
        return out
    }

    companion object {
        const val MAX_ANALYZED_PAGES = 30
        const val MAX_CHARS_PER_PAGE = 8_000
        fun intelId(documentId: String): String = "intel_$documentId"
    }
}
