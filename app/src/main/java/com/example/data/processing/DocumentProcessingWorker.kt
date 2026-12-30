package com.example.data.processing

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.StatFs
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.example.DocVaultApp
import com.example.data.local.DocVaultDatabase
import com.example.data.local.entity.DocumentMetadataEntity
import com.example.data.local.entity.DocumentPageEntity
import com.example.domain.model.ExtractionStatus
import com.example.domain.model.JobStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * Long-running WorkManager CoroutineWorker that processes queued documents sequentially
 * in the background with a live foreground notification and per-page checkpointing.
 *
 * Strictly privacy-safe: never logs extracted text or document content.
 */
class DocumentProcessingWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    @Volatile
    private var lastNotificationTimeMs: Long = 0L

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext as? DocVaultApp ?: return@withContext Result.failure()
        val container = app.container
        val db = container.database
        val jobDao = db.processingJobDao()
        val docDao = db.documentDao()
        val pageDao = db.documentPageDao()
        val metaDao = db.documentMetadataDao()
        val categoryDao = db.categoryDao()
        val storage = container.fileStorageManager
        val extractor = container.textExtractor
        val analyzer = container.metadataAnalyzer

        // Recover any jobs left in PREPARING / EXTRACTING by prior process death
        val nowStart = System.currentTimeMillis()
        jobDao.reconcileStaleRunningJobs(nowStart)

        val initialPending = jobDao.getAllPendingJobs()
        if (initialPending.isEmpty()) {
            ProcessingNotificationHelper.clearOngoing(applicationContext)
            return@withContext Result.success()
        }

        val sessionTotalDocs = initialPending.size
        var sessionCompleted = 0
        var sessionFailed = 0
        var sessionCancelled = 0
        var currentIndex = 0
        var shouldRetryWorker = false

        // Promote to foreground worker on Android 14+ with dataSync type
        promoteToForegroundSafely(
            activeTitle = initialPending.first().documentTitle,
            docNumber = 1,
            totalDocs = sessionTotalDocs,
            currentPage = 0,
            totalPages = initialPending.first().totalPages,
            overallPercent = 0,
            completedCount = 0
        )

        try {
            while (!isStopped) {
                val job = jobDao.getNextWaitingJob() ?: break
                val doc = docDao.getById(job.documentId)
                if (doc == null) {
                    val missingNow = System.currentTimeMillis()
                    jobDao.upsert(
                        job.copy(
                            status = JobStatus.FAILED.name,
                            progress = 1f,
                            message = "Document record no longer exists",
                            errorDetails = "Original record was deleted before processing started.",
                            completionTime = missingNow,
                            updatedAt = missingNow
                        )
                    )
                    sessionFailed++
                    continue
                }

                currentIndex++
                val prepNow = System.currentTimeMillis()
                val startTime = job.startTime ?: prepNow

                // Guard against critically low internal storage before extracting/writing checkpoints
                if (!hasMinimumStorage(applicationContext.filesDir.absolutePath)) {
                    jobDao.upsert(
                        job.copy(
                            status = JobStatus.FAILED.name,
                            progress = job.progress,
                            message = "Low device storage",
                            errorDetails = "Less than 50 MB free storage available. Free space and retry.",
                            startTime = startTime,
                            completionTime = prepNow,
                            updatedAt = prepNow
                        )
                    )
                    docDao.updateExtractionState(
                        id = doc.id,
                        status = ExtractionStatus.FAILED.name,
                        note = "Paused due to low storage. Original file remains safe.",
                        pageCount = doc.pageCount.coerceAtLeast(1),
                        updatedAt = prepNow
                    )
                    sessionFailed++
                    continue
                }

                jobDao.upsert(
                    job.copy(
                        status = JobStatus.PREPARING.name,
                        message = "Preparing local original…",
                        startTime = startTime,
                        fileSizeBytes = doc.fileSizeBytes,
                        updatedAt = prepNow
                    )
                )
                docDao.updateExtractionState(
                    id = doc.id,
                    status = ExtractionStatus.PROCESSING.name,
                    note = "Extracting text in background…",
                    pageCount = doc.pageCount.coerceAtLeast(1),
                    updatedAt = prepNow
                )

                val resumeFromPage = job.processedPages.coerceAtLeast(0)
                val baseOverall = ((currentIndex - 1).toFloat() / sessionTotalDocs.coerceAtLeast(1))
                updateNotificationThrottled(
                    force = true,
                    activeTitle = doc.title,
                    docNumber = currentIndex,
                    totalDocs = sessionTotalDocs,
                    currentPage = resumeFromPage,
                    totalPages = job.totalPages.coerceAtLeast(doc.pageCount),
                    overallPercent = (baseOverall * 100).toInt(),
                    completedCount = sessionCompleted
                )

                try {
                    val file = storage.getFile(doc.storedRelativePath)
                    var latestProcessedPages = resumeFromPage
                    var latestTotalPages = job.totalPages.coerceAtLeast(doc.pageCount)
                    jobDao.upsert(
                        job.copy(
                            status = JobStatus.EXTRACTING.name,
                            message = if (resumeFromPage > 0) {
                                "Resuming from page ${resumeFromPage + 1}…"
                            } else {
                                "Extracting text…"
                            },
                            startTime = startTime,
                            fileSizeBytes = doc.fileSizeBytes,
                            updatedAt = System.currentTimeMillis()
                        )
                    )

                    val isHandwritingMode = job.message.contains("handwriting", ignoreCase = true)
                    val result = extractor.extract(
                        file = file,
                        mimeType = doc.mimeType,
                        resumeFromPage = resumeFromPage,
                        enhancedHandwriting = isHandwritingMode,
                        onPageCheckpoint = { page, totalPages ->
                            // Verify job was not cancelled externally mid-document
                            val fresh = jobDao.getById(job.id)
                            if (fresh == null || JobStatus.fromStored(fresh.status) == JobStatus.CANCELLED || isStopped) {
                                throw CancellationException("Processing job cancelled")
                            }

                            val existingPage = pageDao.getPage(doc.id, page.pageNumber)
                            pageDao.insert(
                                DocumentPageEntity(
                                    id = existingPage?.id ?: 0,
                                    documentId = doc.id,
                                    pageNumber = page.pageNumber,
                                    extractedText = page.text,
                                    isManualEntry = false,
                                    widthPx = page.widthPx,
                                    heightPx = page.heightPx,
                                    extractionMethod = page.extractionMethod.name,
                                    ocrStatus = page.ocrStatus.name,
                                    ocrConfidence = page.ocrConfidence,
                                    watermarkStatus = page.watermarkStatus.name,
                                    detectedWatermarkText = page.detectedWatermarkText,
                                    processingError = page.processingError
                                )
                            )

                            val safeTotal = totalPages.coerceAtLeast(page.pageNumber)
                            latestProcessedPages = page.pageNumber
                            latestTotalPages = safeTotal
                            val docFrac = (page.pageNumber.toFloat() / safeTotal).coerceIn(0f, 1f)
                            jobDao.updateCheckpoint(
                                id = job.id,
                                totalPages = safeTotal,
                                processedPages = page.pageNumber,
                                progress = docFrac,
                                message = "Page ${page.pageNumber} of $safeTotal",
                                updatedAt = System.currentTimeMillis()
                            )

                            val overallPct = (((currentIndex - 1) + docFrac) / sessionTotalDocs.coerceAtLeast(1) * 100).toInt()
                            updateNotificationThrottled(
                                force = false,
                                activeTitle = doc.title,
                                docNumber = currentIndex,
                                totalDocs = sessionTotalDocs,
                                currentPage = page.pageNumber,
                                totalPages = safeTotal,
                                overallPercent = overallPct,
                                completedCount = sessionCompleted
                            )
                        },
                        onProgress = { docProgress, _ ->
                            val clamped = docProgress.coerceIn(0.05f, 0.98f)
                            val overallPct = (((currentIndex - 1) + clamped) / sessionTotalDocs.coerceAtLeast(1) * 100).toInt()
                            updateNotificationThrottled(
                                force = false,
                                activeTitle = doc.title,
                                docNumber = currentIndex,
                                totalDocs = sessionTotalDocs,
                                currentPage = latestProcessedPages,
                                totalPages = latestTotalPages,
                                overallPercent = overallPct,
                                completedCount = sessionCompleted
                            )
                        }
                    )

                    // Check if cancelled while finishing
                    val postFresh = jobDao.getById(job.id)
                    if (postFresh == null || JobStatus.fromStored(postFresh.status) == JobStatus.CANCELLED || isStopped) {
                        sessionCancelled++
                        continue
                    }

                    // Cross-page repeated header/footer watermark detection & cleanup (low memory: edge lines only)
                    val savedPageNumbers = pageDao.getPageNumbersForDocument(doc.id)
                    if (savedPageNumbers.size >= 2) {
                        val edgeList = ArrayList<com.example.domain.extraction.WatermarkAndQualityDetector.EdgeLines>(savedPageNumbers.size)
                        for (pNum in savedPageNumbers) {
                            val row = pageDao.getPage(doc.id, pNum) ?: continue
                            if (row.isManualEntry || row.extractedText.isBlank()) continue
                            edgeList.add(com.example.domain.extraction.WatermarkAndQualityDetector.extractEdgeLines(pNum, row.extractedText))
                        }
                        val wmVerdict = com.example.domain.extraction.WatermarkAndQualityDetector.detectRepeatedWatermarks(edgeList)
                        if (wmVerdict.confirmedNormalizedKeys.isNotEmpty() || wmVerdict.possibleNormalizedKeys.isNotEmpty()) {
                            for (pNum in savedPageNumbers) {
                                val row = pageDao.getPage(doc.id, pNum) ?: continue
                                if (row.isManualEntry || row.extractedText.isBlank()) continue
                                val cleaned = com.example.domain.extraction.WatermarkAndQualityDetector.cleanPageWatermarks(row.extractedText, wmVerdict)
                                val combinedWmText = buildList {
                                    row.detectedWatermarkText?.split(" · ")?.map(String::trim)?.filter(String::isNotBlank)?.let(::addAll)
                                    cleaned.detectedWatermarkText?.split(" · ")?.map(String::trim)?.filter(String::isNotBlank)?.let(::addAll)
                                }.distinct().joinToString(" · ").ifBlank { null }
                                val mergedWmStatus = when {
                                    cleaned.status == com.example.domain.model.WatermarkStatus.CONFIRMED_REMOVED ||
                                        row.watermarkStatus == com.example.domain.model.WatermarkStatus.CONFIRMED_REMOVED.name ->
                                        com.example.domain.model.WatermarkStatus.CONFIRMED_REMOVED.name
                                    cleaned.status == com.example.domain.model.WatermarkStatus.POSSIBLE ->
                                        com.example.domain.model.WatermarkStatus.POSSIBLE.name
                                    else -> row.watermarkStatus
                                }
                                if (cleaned.cleanedText != row.extractedText || mergedWmStatus != row.watermarkStatus || combinedWmText != row.detectedWatermarkText) {
                                    pageDao.insert(
                                        row.copy(
                                            extractedText = cleaned.cleanedText,
                                            watermarkStatus = mergedWmStatus,
                                            detectedWatermarkText = combinedWmText
                                        )
                                    )
                                }
                            }
                        }
                    }

                    // Reload only first 5 pages for metadata analysis so huge textbooks never spike RAM
                    val samplePageEntities = pageDao.getSamplePages(doc.id, 5)
                    val indexedPagesCount = pageDao.countIndexedPagesForDocument(doc.id)
                    val maxSavedPageNum = pageDao.getMaxPageNumber(doc.id) ?: 0
                    val persistedCount = pageDao.countPagesForDocument(doc.id)
                    val watermarkCleanedCount = pageDao.countWatermarkCleanedForDocument(doc.id)
                    val failedOcrCount = pageDao.countFailedOcrPagesForDocument(doc.id)
                    val domainPages = samplePageEntities.map {
                        com.example.domain.extraction.ExtractedPage(
                            pageNumber = it.pageNumber,
                            text = it.extractedText,
                            widthPx = it.widthPx,
                            heightPx = it.heightPx
                        )
                    }

                    val finalStatus = when {
                        result.status == ExtractionStatus.FAILED && persistedCount == 0 -> ExtractionStatus.FAILED
                        indexedPagesCount > 0 -> ExtractionStatus.COMPLETED
                        else -> result.status
                    }

                    val existingMeta = metaDao.getByDocumentId(doc.id)
                    val analyzed = analyzer.analyze(
                        documentId = doc.id,
                        originalFileName = doc.originalFileName,
                        pages = domainPages,
                        imageWidthPx = result.imageWidthPx ?: existingMeta?.imageWidthPx,
                        imageHeightPx = result.imageHeightPx ?: existingMeta?.imageHeightPx,
                        capturedDate = result.capturedDate ?: existingMeta?.capturedDate
                    )

                    metaDao.upsert(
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

                    // Auto-assign detected category only if still in default General category
                    val suggestedCategory = analyzed.detectedType?.let { categoryDao.getByName(it) }
                    if (doc.categoryId == DocVaultDatabase.DEFAULT_CATEGORY_ID &&
                        suggestedCategory != null &&
                        suggestedCategory.id != doc.categoryId
                    ) {
                        docDao.updateTitleAndCategory(
                            id = doc.id,
                            title = doc.title,
                            categoryId = suggestedCategory.id,
                            updatedAt = System.currentTimeMillis()
                        )
                    }

                    val doneNow = System.currentTimeMillis()
                    val finalPageCount = maxOf(result.pageCount, maxSavedPageNum, 1)
                    val enhancedNote = buildString {
                        append(result.note ?: "Extraction finished")
                        if (watermarkCleanedCount > 0 && !contains("watermark", ignoreCase = true)) {
                            append(" · $watermarkCleanedCount watermark page(s) cleaned")
                        }
                        if (failedOcrCount > 0 && !contains("could not be read", ignoreCase = true)) {
                            append(" · $failedOcrCount page(s) failed OCR")
                        }
                    }
                    docDao.updateExtractionState(
                        id = doc.id,
                        status = finalStatus.name,
                        note = enhancedNote,
                        pageCount = finalPageCount,
                        updatedAt = doneNow
                    )

                    val shouldAutoAnalyze = runCatching {
                        container.settingsPreferences.autoAnalyzeAiEnabled.first()
                    }.getOrDefault(true)
                    if (finalStatus != ExtractionStatus.FAILED && shouldAutoAnalyze && !isStopped) {
                        updateNotificationThrottled(
                            force = true,
                            activeTitle = doc.title,
                            docNumber = currentIndex,
                            totalDocs = sessionTotalDocs,
                            currentPage = finalPageCount,
                            totalPages = finalPageCount,
                            overallPercent = ((((currentIndex - 1) + 0.96f) / sessionTotalDocs.coerceAtLeast(1)) * 100).toInt(),
                            completedCount = sessionCompleted
                        )
                        val aiMode = runCatching {
                            container.settingsPreferences.aiProviderMode.first()
                        }.getOrDefault(com.example.domain.model.AiProviderMode.LOCAL_ONLY)
                        runCatching {
                            container.intelligenceCoordinator.analyzeDocument(
                                documentId = doc.id,
                                mode = aiMode
                            )
                        }
                    }

                    if (finalStatus == ExtractionStatus.FAILED) {
                        jobDao.upsert(
                            job.copy(
                                status = JobStatus.FAILED.name,
                                progress = 1f,
                                totalPages = finalPageCount,
                                processedPages = persistedCount,
                                message = "Extraction failed",
                                errorDetails = result.note ?: "File could not be extracted locally.",
                                startTime = startTime,
                                completionTime = doneNow,
                                fileSizeBytes = doc.fileSizeBytes,
                                updatedAt = doneNow
                            )
                        )
                        sessionFailed++
                    } else {
                        jobDao.upsert(
                            job.copy(
                                status = JobStatus.COMPLETED.name,
                                progress = 1f,
                                totalPages = finalPageCount,
                                processedPages = finalPageCount,
                                message = when (finalStatus) {
                                    ExtractionStatus.COMPLETED -> "Indexed $indexedPagesCount of $finalPageCount page(s)"
                                    ExtractionStatus.NO_TEXT_FOUND -> "No readable text found"
                                    else -> result.note ?: "Completed"
                                },
                                errorDetails = null,
                                startTime = startTime,
                                completionTime = doneNow,
                                fileSizeBytes = doc.fileSizeBytes,
                                updatedAt = doneNow
                            )
                        )
                        sessionCompleted++
                    }
                } catch (_: CancellationException) {
                    val cancelNow = System.currentTimeMillis()
                    val current = jobDao.getById(job.id)
                    if (current != null && JobStatus.fromStored(current.status) == JobStatus.CANCELLED) {
                        docDao.updateExtractionState(
                            id = doc.id,
                            status = ExtractionStatus.PENDING.name,
                            note = "Processing cancelled. Original file remains safe.",
                            pageCount = doc.pageCount.coerceAtLeast(1),
                            updatedAt = cancelNow
                        )
                        sessionCancelled++
                    } else {
                        // Worker was preempted by OS; keep job WAITING so it resumes at saved checkpoint!
                        jobDao.upsert(
                            (current ?: job).copy(
                                status = JobStatus.WAITING.name,
                                message = "Paused by system — will resume automatically",
                                updatedAt = cancelNow
                            )
                        )
                        shouldRetryWorker = true
                    }
                } catch (e: OutOfMemoryError) {
                    val failNow = System.currentTimeMillis()
                    jobDao.upsert(
                        job.copy(
                            status = JobStatus.FAILED.name,
                            message = "Insufficient memory",
                            errorDetails = "Device ran low on memory while processing this file. Tap retry when idle.",
                            startTime = startTime,
                            completionTime = failNow,
                            updatedAt = failNow
                        )
                    )
                    docDao.updateExtractionState(
                        id = doc.id,
                        status = ExtractionStatus.FAILED.name,
                        note = "Insufficient memory during extraction. Original file remains safe.",
                        pageCount = doc.pageCount.coerceAtLeast(1),
                        updatedAt = failNow
                    )
                    sessionFailed++
                } catch (t: Throwable) {
                    val failNow = System.currentTimeMillis()
                    if (job.retryCount < MAX_AUTO_RETRIES && isTransientFailure(t)) {
                        jobDao.upsert(
                            job.copy(
                                status = JobStatus.WAITING.name,
                                retryCount = job.retryCount + 1,
                                message = "Retrying after temporary error…",
                                errorDetails = t.javaClass.simpleName,
                                updatedAt = failNow
                            )
                        )
                        shouldRetryWorker = true
                    } else {
                        jobDao.upsert(
                            job.copy(
                                status = JobStatus.FAILED.name,
                                message = "Extraction failed",
                                errorDetails = "Unexpected local error (${t.javaClass.simpleName}). Original file remains safe.",
                                startTime = startTime,
                                completionTime = failNow,
                                updatedAt = failNow
                            )
                        )
                        docDao.updateExtractionState(
                            id = doc.id,
                            status = ExtractionStatus.FAILED.name,
                            note = "Extraction failed. Original file remains safe.",
                            pageCount = doc.pageCount.coerceAtLeast(1),
                            updatedAt = failNow
                        )
                        sessionFailed++
                    }
                }
            }
        } finally {
            ProcessingNotificationHelper.clearOngoing(applicationContext)
        }

        return@withContext if (shouldRetryWorker && runAttemptCount < MAX_AUTO_RETRIES) {
            Result.retry()
        } else {
            if (sessionCompleted + sessionFailed + sessionCancelled > 0) {
                ProcessingNotificationHelper.showSummaryNotification(
                    context = applicationContext,
                    completedCount = sessionCompleted,
                    failedCount = sessionFailed,
                    cancelledCount = sessionCancelled
                )
            }
            Result.success()
        }
    }

    private suspend fun promoteToForegroundSafely(
        activeTitle: String,
        docNumber: Int,
        totalDocs: Int,
        currentPage: Int,
        totalPages: Int,
        overallPercent: Int,
        completedCount: Int
    ) {
        runCatching {
            val notification = ProcessingNotificationHelper.buildOngoingNotification(
                context = applicationContext,
                activeDocumentTitle = activeTitle,
                currentDocNumber = docNumber,
                totalDocs = totalDocs,
                currentPage = currentPage,
                totalPages = totalPages,
                overallPercent = overallPercent,
                completedCount = completedCount
            )
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ForegroundInfo(
                    ProcessingNotificationHelper.ONGOING_NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                ForegroundInfo(
                    ProcessingNotificationHelper.ONGOING_NOTIFICATION_ID,
                    notification
                )
            }
            setForeground(info)
        }
    }

    private fun updateNotificationThrottled(
        force: Boolean,
        activeTitle: String,
        docNumber: Int,
        totalDocs: Int,
        currentPage: Int,
        totalPages: Int,
        overallPercent: Int,
        completedCount: Int
    ) {
        val now = System.currentTimeMillis()
        if (!force && (now - lastNotificationTimeMs) < NOTIFICATION_THROTTLE_MS) return
        lastNotificationTimeMs = now
        val notification = ProcessingNotificationHelper.buildOngoingNotification(
            context = applicationContext,
            activeDocumentTitle = activeTitle,
            currentDocNumber = docNumber,
            totalDocs = totalDocs,
            currentPage = currentPage,
            totalPages = totalPages,
            overallPercent = overallPercent,
            completedCount = completedCount
        )
        ProcessingNotificationHelper.notifyOngoingIfPermitted(applicationContext, notification)
    }

    private fun hasMinimumStorage(path: String): Boolean = runCatching {
        val stat = StatFs(path)
        stat.availableBytes >= MIN_FREE_STORAGE_BYTES
    }.getOrDefault(true)

    private fun isTransientFailure(t: Throwable): Boolean =
        t is java.io.InterruptedIOException || t is java.io.IOException

    companion object {
        const val UNIQUE_WORK_NAME = "docvault_document_processing_queue"
        private const val NOTIFICATION_THROTTLE_MS = 450L
        private const val MAX_AUTO_RETRIES = 3
        private const val MIN_FREE_STORAGE_BYTES = 50L * 1024L * 1024L
    }
}
