package com.example.ui.screens.settings

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.backup.EncryptedBackupManager
import com.example.data.cloud.CloudAccountState
import com.example.data.cloud.CloudDocumentSummary
import com.example.data.cloud.CloudIntelligenceRepository
import com.example.data.intelligence.DeviceAiCapabilityInspector
import com.example.data.preferences.SettingsPreferences
import com.example.domain.intelligence.CloudAIProvider
import com.example.domain.model.AiProviderMode
import com.example.domain.model.Category
import com.example.domain.model.CloudSyncStatus
import com.example.domain.model.DeviceAiCapabilityReport
import com.example.domain.model.IntegrityReport
import com.example.domain.model.ProcessingJob
import com.example.domain.model.StorageStats
import com.example.domain.model.ThemePreference
import com.example.domain.processing.ProcessingManager
import com.example.domain.repository.DocumentRepository
import com.example.firebase.GoogleAuthHelper
import com.example.ui.util.formatFileSize
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SettingsUiState(
    val stats: StorageStats = StorageStats(0, 0, 0L, 0, 0, 0, 0),
    val categories: List<Category> = emptyList(),
    val jobs: List<ProcessingJob> = emptyList(),
    val themePreference: ThemePreference = ThemePreference.SYSTEM,
    val autoExtractEnabled: Boolean = true,
    val autoAnalyzeAiEnabled: Boolean = true,
    val aiProviderMode: AiProviderMode = AiProviderMode.LOCAL_ONLY,
    val deviceAiReport: DeviceAiCapabilityReport? = null,
    val cloudAiAvailable: Boolean = false,
    val cloudAiStatusNote: String = "Gemini Cloud Multimodal AI available on request.",
    val cloudAccount: CloudAccountState = CloudAccountState(),
    val cloudDocuments: List<CloudDocumentSummary> = emptyList(),
    val consentedDatasetCount: Int = 0,
    val isBusy: Boolean = false,
    val statusMessage: String? = null,
    val integrityReport: IntegrityReport? = null
)

class SettingsViewModel(
    private val repository: DocumentRepository,
    private val backupManager: EncryptedBackupManager,
    private val preferences: SettingsPreferences,
    private val processingManager: ProcessingManager,
    private val capabilityInspector: DeviceAiCapabilityInspector? = null,
    private val cloudAIProvider: CloudAIProvider? = null,
    private val cloudRepository: CloudIntelligenceRepository? = null
) : ViewModel() {

    private val isBusy = MutableStateFlow(false)
    private val statusMessage = MutableStateFlow<String?>(null)
    private val integrityReport = MutableStateFlow<IntegrityReport?>(null)
    private val fallbackAccount = MutableStateFlow(CloudAccountState())
    private val cachedAiReport = capabilityInspector?.inspect()

    val uiState: StateFlow<SettingsUiState> = combine(
        combine(
            repository.storageStats,
            repository.categories,
            repository.processingJobs,
            preferences.themePreference,
            preferences.autoExtractEnabled
        ) { stats, cats, jobs, theme, autoExtract ->
            SettingsCore(stats, cats, jobs, theme, autoExtract)
        },
        combine(
            preferences.autoAnalyzeAiEnabled,
            preferences.aiProviderMode,
            repository.observeConsentedDatasetCount(),
            cloudRepository?.accountState ?: fallbackAccount,
            cloudRepository?.observeCloudDocuments() ?: flowOf(emptyList())
        ) { autoAi, mode, datasetCount, account, cloudDocs ->
            AiAndCloudPrefs(autoAi, mode, datasetCount, account, cloudDocs)
        },
        isBusy,
        statusMessage,
        integrityReport
    ) { core, aiPrefs, busy, msg, report ->
        SettingsUiState(
            stats = core.stats,
            categories = core.categories,
            jobs = core.jobs,
            themePreference = core.themePreference,
            autoExtractEnabled = core.autoExtractEnabled,
            autoAnalyzeAiEnabled = aiPrefs.autoAi,
            aiProviderMode = aiPrefs.mode,
            deviceAiReport = cachedAiReport,
            cloudAiAvailable = cloudAIProvider?.isAvailable == true,
            cloudAiStatusNote = cloudAIProvider?.unavailableReason
                ?: "Gemini Multimodal AI ready (explicit consent required before any upload).",
            cloudAccount = aiPrefs.account,
            cloudDocuments = aiPrefs.cloudDocs,
            consentedDatasetCount = aiPrefs.datasetCount,
            isBusy = busy,
            statusMessage = msg,
            integrityReport = report
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = SettingsUiState(deviceAiReport = cachedAiReport)
    )

    private data class SettingsCore(
        val stats: StorageStats,
        val categories: List<Category>,
        val jobs: List<ProcessingJob>,
        val themePreference: ThemePreference,
        val autoExtractEnabled: Boolean
    )

    private data class AiAndCloudPrefs(
        val autoAi: Boolean,
        val mode: AiProviderMode,
        val datasetCount: Int,
        val account: CloudAccountState,
        val cloudDocs: List<CloudDocumentSummary>
    )

    fun setThemePreference(pref: ThemePreference) {
        viewModelScope.launch { preferences.setThemePreference(pref) }
    }

    fun setAutoExtractEnabled(enabled: Boolean) {
        viewModelScope.launch { preferences.setAutoExtractEnabled(enabled) }
    }

    fun setAutoAnalyzeAiEnabled(enabled: Boolean) {
        viewModelScope.launch { preferences.setAutoAnalyzeAiEnabled(enabled) }
    }

    fun setAiProviderMode(mode: AiProviderMode) {
        viewModelScope.launch { preferences.setAiProviderMode(mode) }
    }

    fun signInWithGoogle(context: Context) {
        viewModelScope.launch {
            isBusy.value = true
            val res = GoogleAuthHelper.signInInteractive(context)
            cloudRepository?.refreshAccountState()
            statusMessage.value = res.fold(
                onSuccess = { user -> "Signed in as ${user.email ?: user.displayName ?: "Google user"}." },
                onFailure = { it.message ?: "Google Sign-In failed." }
            )
            isBusy.value = false
        }
    }

    fun signOutGoogle(context: Context) {
        viewModelScope.launch {
            isBusy.value = true
            GoogleAuthHelper.signOut(context)
            cloudRepository?.refreshAccountState()
            statusMessage.value = "Signed out of Cloud Database. Local vault stays on this device."
            isBusy.value = false
        }
    }

    fun syncAllAnalyzedMetadataToCloud() {
        val cloudRepo = cloudRepository ?: return
        viewModelScope.launch {
            isBusy.value = true
            try {
                if (!cloudRepo.accountState.value.isSignedIn) {
                    statusMessage.value = "Sign in with Google first to sync your metadata."
                    return@launch
                }
                val docs = repository.allDocuments.first()
                val cats = repository.categories.first()
                var synced = 0
                var skipped = 0
                var failed = 0
                for (doc in docs) {
                    val detail = repository.observeDocumentDetail(doc.id).first() ?: continue
                    val intel = detail.intelligenceBundle.intelligence
                    if (intel == null) {
                        skipped++
                        continue
                    }
                    val catName = cats.firstOrNull { it.id == (intel.categoryId ?: doc.categoryId) }?.name
                        ?: doc.categoryName
                    val res = cloudRepo.syncDocumentIntelligence(detail, catName)
                    if (res.isSuccess) {
                        repository.updateCloudSyncStatus(doc.id, CloudSyncStatus.SYNCED)
                        synced++
                    } else {
                        repository.updateCloudSyncStatus(doc.id, CloudSyncStatus.SYNC_ERROR)
                        failed++
                    }
                }
                statusMessage.value = buildString {
                    append("Synced $synced record(s) to your Google account (no original files uploaded).")
                    if (skipped > 0) append(" Skipped $skipped unanalyzed.")
                    if (failed > 0) append(" $failed failed.")
                }
            } finally {
                isBusy.value = false
            }
        }
    }

    fun deleteCloudDocumentRecord(localDocumentId: String) {
        val cloudRepo = cloudRepository ?: return
        viewModelScope.launch {
            isBusy.value = true
            val res = cloudRepo.deleteCloudDocument(localDocumentId)
            statusMessage.value = res.fold(
                onSuccess = {
                    repository.updateCloudSyncStatus(localDocumentId, CloudSyncStatus.LOCAL_ONLY)
                    "Removed cloud metadata record. Local file stays on this device."
                },
                onFailure = { it.message ?: "Could not remove cloud record." }
            )
            isBusy.value = false
        }
    }

    fun deleteAllCloudDatasetExamples() {
        val cloudRepo = cloudRepository ?: return
        viewModelScope.launch {
            isBusy.value = true
            val res = cloudRepo.deleteAllUserDatasetExamples()
            statusMessage.value = res.fold(
                onSuccess = { count -> "Deleted $count consented dataset example(s) from your cloud account." },
                onFailure = { it.message ?: "Could not delete dataset examples." }
            )
            isBusy.value = false
        }
    }

    fun verifyIntegrity() {
        viewModelScope.launch {
            isBusy.value = true
            val report = repository.verifyVaultIntegrity()
            integrityReport.value = report
            statusMessage.value = if (report.corruptedFiles.isEmpty()) {
                "Integrity verified: all ${report.validCount} original file(s) match SHA-256."
            } else {
                "Integrity check found ${report.corruptedFiles.size} issue(s)."
            }
            isBusy.value = false
        }
    }

    fun exportBackup(destinationUri: Uri, passphrase: String) {
        viewModelScope.launch {
            isBusy.value = true
            val result = backupManager.exportEncryptedBackup(destinationUri, passphrase)
            statusMessage.value = result.fold(
                onSuccess = {
                    "Encrypted backup saved (${it.exportedDocuments} files, ${formatFileSize(it.totalBytes)})."
                },
                onFailure = { it.message ?: "Backup export failed." }
            )
            isBusy.value = false
        }
    }

    fun restoreBackup(sourceUri: Uri, passphrase: String) {
        viewModelScope.launch {
            isBusy.value = true
            val result = backupManager.restoreEncryptedBackup(sourceUri, passphrase)
            statusMessage.value = result.fold(
                onSuccess = {
                    "Restored ${it.restoredDocuments} file(s), skipped ${it.skippedDuplicates} duplicate(s)."
                },
                onFailure = { it.message ?: "Restore failed. Verify your passphrase." }
            )
            isBusy.value = false
        }
    }

    fun addCategory(name: String, colorKey: String) {
        viewModelScope.launch {
            val res = repository.addCategory(name, colorKey)
            statusMessage.value = res.fold(
                onSuccess = { "Added category \"${it.name}\"." },
                onFailure = { it.message ?: "Could not add category." }
            )
        }
    }

    fun deleteCategory(categoryId: String) {
        viewModelScope.launch {
            val res = repository.deleteCategory(categoryId)
            statusMessage.value = res.fold(
                onSuccess = { "Category removed. Its documents moved to General." },
                onFailure = { it.message ?: "Could not remove category." }
            )
        }
    }

    fun retryFailedJobs() {
        viewModelScope.launch {
            processingManager.retryFailedJobs()
            statusMessage.value = "Re-queued failed extraction jobs."
        }
    }

    fun clearVault() {
        viewModelScope.launch {
            isBusy.value = true
            repository.clearAllData()
            integrityReport.value = null
            statusMessage.value = "Local vault cleared."
            isBusy.value = false
        }
    }

    fun dismissStatusMessage() {
        statusMessage.value = null
    }

    class Factory(
        private val repository: DocumentRepository,
        private val backupManager: EncryptedBackupManager,
        private val preferences: SettingsPreferences,
        private val processingManager: ProcessingManager,
        private val capabilityInspector: DeviceAiCapabilityInspector? = null,
        private val cloudAIProvider: CloudAIProvider? = null,
        private val cloudRepository: CloudIntelligenceRepository? = null
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return SettingsViewModel(
                repository,
                backupManager,
                preferences,
                processingManager,
                capabilityInspector,
                cloudAIProvider,
                cloudRepository
            ) as T
        }
    }
}
