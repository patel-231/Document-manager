package com.example.data.processing

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.DocVaultApp
import com.example.domain.model.AiProviderMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * Dedicated WorkManager worker for regenerating or retrying Phase 3A AI Document Intelligence
 * on a document WITHOUT re-running PDF parsing or OCR.
 */
class DocumentIntelligenceWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val docId = inputData.getString(KEY_DOCUMENT_ID) ?: return@withContext Result.failure()
        val preferCloud = inputData.getBoolean(KEY_PREFER_CLOUD, false)
        val app = applicationContext as? DocVaultApp ?: return@withContext Result.failure()
        val container = app.container
        val mode = if (preferCloud) {
            AiProviderMode.ASK_BEFORE_CLOUD
        } else {
            container.settingsPreferences.aiProviderMode.first()
        }

        val outcome = container.intelligenceCoordinator.analyzeDocument(
            documentId = docId,
            mode = mode,
            preferCloudWithConsent = preferCloud
        )
        if (outcome.isSuccess) Result.success() else Result.failure()
    }

    companion object {
        const val KEY_DOCUMENT_ID = "document_id"
        const val KEY_PREFER_CLOUD = "prefer_cloud"

        fun enqueue(context: Context, documentId: String, preferCloudWithConsent: Boolean = false) {
            val req = OneTimeWorkRequestBuilder<DocumentIntelligenceWorker>()
                .setInputData(
                    workDataOf(
                        KEY_DOCUMENT_ID to documentId,
                        KEY_PREFER_CLOUD to preferCloudWithConsent
                    )
                )
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                "docvault_ai_$documentId",
                ExistingWorkPolicy.REPLACE,
                req
            )
        }
    }
}
