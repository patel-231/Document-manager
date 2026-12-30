package com.example.data.processing

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.example.data.local.dao.DocumentDao
import com.example.data.local.dao.ProcessingJobDao
import com.example.data.local.entity.ProcessingJobEntity
import com.example.data.local.toDomain
import com.example.domain.model.JobStatus
import com.example.domain.model.ProcessingJob
import com.example.domain.model.ProcessingQueueSummary
import com.example.domain.processing.ProcessingManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * WorkManager-backed persistent processing queue.
 * - Prevents duplicate active jobs per document
 * - Uses unique WorkManager work name to guarantee single sequential queue runner
 * - Reconciles stale jobs after process death or device restart
 * - Supports safe cancellation and checkpoint-based retry/resumption
 */
class LocalProcessingManager(
    private val context: Context,
    private val documentDao: DocumentDao,
    private val jobDao: ProcessingJobDao
) : ProcessingManager {

    private val workManager: WorkManager by lazy { WorkManager.getInstance(context) }

    override val activeJobs: Flow<List<ProcessingJob>> =
        jobDao.observeAll().map { rows -> rows.map { it.toDomain() } }

    override val queueSummary: Flow<ProcessingQueueSummary> =
        activeJobs.map { jobs -> buildQueueSummary(jobs) }

    override suspend fun enqueueExtraction(
        documentId: String,
        documentTitle: String,
        batchId: String?,
        enhancedHandwriting: Boolean
    ) = withContext(Dispatchers.IO) {
        // Prevent duplicate active jobs for the same document
        val existingActive = jobDao.getActiveJobForDocument(documentId)
        if (existingActive != null) {
            scheduleQueueWorker()
            return@withContext
        }

        val doc = documentDao.getById(documentId)
        val now = System.currentTimeMillis()
        val job = ProcessingJobEntity(
            id = UUID.randomUUID().toString(),
            documentId = documentId,
            documentTitle = documentTitle,
            status = JobStatus.WAITING.name,
            progress = 0f,
            message = if (enhancedHandwriting) {
                "Queued for handwriting OCR (multi-pass)"
            } else {
                "Waiting in background queue"
            },
            totalPages = doc?.pageCount ?: 0,
            processedPages = 0,
            fileSizeBytes = doc?.fileSizeBytes ?: 0L,
            batchId = batchId,
            createdAt = now,
            updatedAt = now
        )
        jobDao.upsert(job)
        scheduleQueueWorker()
    }

    override suspend fun cancelJob(jobId: String) = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val target = jobDao.getById(jobId) ?: return@withContext
        val wasRunning = JobStatus.fromStored(target.status) in setOf(JobStatus.PREPARING, JobStatus.EXTRACTING)
        jobDao.markCancelled(jobId, now, now)

        val remainingPending = jobDao.getAllPendingJobs()
        if (remainingPending.isEmpty()) {
            workManager.cancelUniqueWork(DocumentProcessingWorker.UNIQUE_WORK_NAME)
            ProcessingNotificationHelper.clearOngoing(context)
        } else if (wasRunning) {
            // Restart unique worker cleanly so it picks up the next waiting job
            workManager.cancelUniqueWork(DocumentProcessingWorker.UNIQUE_WORK_NAME)
            scheduleQueueWorker(replace = true)
        }
    }

    override suspend fun cancelAll() = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        jobDao.cancelAllPending(now, now)
        workManager.cancelUniqueWork(DocumentProcessingWorker.UNIQUE_WORK_NAME)
        ProcessingNotificationHelper.clearOngoing(context)
    }

    override suspend fun retryJob(jobId: String) = withContext(Dispatchers.IO) {
        val job = jobDao.getById(jobId) ?: return@withContext
        if (JobStatus.fromStored(job.status) == JobStatus.COMPLETED) return@withContext
        jobDao.resetForRetry(jobId, System.currentTimeMillis())
        scheduleQueueWorker()
    }

    override suspend fun retryFailedJobs() = withContext(Dispatchers.IO) {
        val failed = jobDao.getFailedJobs()
        if (failed.isEmpty()) return@withContext
        val now = System.currentTimeMillis()
        for (job in failed) {
            jobDao.resetForRetry(job.id, now)
        }
        scheduleQueueWorker()
    }

    override suspend fun reconcileAndResumeIfNeeded() = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        jobDao.reconcileStaleRunningJobs(now)
        val pending = jobDao.getAllPendingJobs()
        if (pending.isNotEmpty()) {
            scheduleQueueWorker()
        } else {
            ProcessingNotificationHelper.clearOngoing(context)
        }
    }

    private fun scheduleQueueWorker(replace: Boolean = false) {
        val request = OneTimeWorkRequestBuilder<DocumentProcessingWorker>()
            .setBackoffCriteria(
                BackoffPolicy.EXPONENTIAL,
                30L,
                TimeUnit.SECONDS
            )
            .build()

        val policy = if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
        workManager.enqueueUniqueWork(
            DocumentProcessingWorker.UNIQUE_WORK_NAME,
            policy,
            request
        )
    }

    companion object {
        fun buildQueueSummary(jobs: List<ProcessingJob>): ProcessingQueueSummary {
            if (jobs.isEmpty()) return ProcessingQueueSummary()
            val waiting = jobs.count { it.status == JobStatus.WAITING }
            val running = jobs.count { it.status == JobStatus.PREPARING || it.status == JobStatus.EXTRACTING }
            val completed = jobs.count { it.status == JobStatus.COMPLETED }
            val failed = jobs.count { it.status == JobStatus.FAILED }
            val cancelled = jobs.count { it.status == JobStatus.CANCELLED }
            val activeJob = jobs.firstOrNull { it.status == JobStatus.EXTRACTING }
                ?: jobs.firstOrNull { it.status == JobStatus.PREPARING }
                ?: jobs.firstOrNull { it.status == JobStatus.WAITING }

            // Focus overall progress on the active batch when busy, otherwise overall history
            val scopeJobs = if (activeJob?.batchId != null) {
                jobs.filter { it.batchId == activeJob.batchId }
            } else if (running + waiting > 0) {
                val activeList = jobs.filter { it.status.isActive }
                val latestBatch = activeList.mapNotNull { it.batchId }.firstOrNull()
                if (latestBatch != null) jobs.filter { it.batchId == latestBatch } else activeList
            } else {
                jobs
            }

            val progressSum = scopeJobs.sumOf { job ->
                when (job.status) {
                    JobStatus.COMPLETED, JobStatus.FAILED, JobStatus.CANCELLED -> 1.0
                    JobStatus.PREPARING, JobStatus.EXTRACTING -> job.progress.coerceIn(0f, 0.99f).toDouble()
                    JobStatus.WAITING -> 0.0
                }
            }
            val overall = if (scopeJobs.isEmpty()) 0f else (progressSum / scopeJobs.size).toFloat().coerceIn(0f, 1f)

            return ProcessingQueueSummary(
                activeJob = activeJob,
                waitingCount = waiting,
                runningCount = running,
                completedCount = completed,
                failedCount = failed,
                cancelledCount = cancelled,
                totalCount = jobs.size,
                overallProgress = overall
            )
        }
    }
}
