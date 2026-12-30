package com.example.ui.screens.viewer

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.cloud.CloudAccountState
import com.example.data.cloud.CloudIntelligenceRepository
import com.example.domain.intelligence.CloudAIProvider
import com.example.domain.intelligence.CloudConsentPayload
import com.example.domain.model.Category
import com.example.domain.model.CloudSyncStatus
import com.example.domain.model.DocumentDetail
import com.example.domain.model.DocumentKind
import com.example.domain.repository.DocumentRepository
import com.example.domain.storage.FileStorageManager
import com.example.firebase.GoogleAuthHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

data class ViewerUiState(
    val detail: DocumentDetail? = null,
    val categories: List<Category> = emptyList(),
    val originalFile: File? = null,
    val isLoading: Boolean = true,
    val isCloudBusy: Boolean = false,
    val feedbackMessage: String? = null,
    val deleted: Boolean = false,
    val cloudConsentPayload: CloudConsentPayload? = null,
    val cloudAiAvailable: Boolean = false,
    val cloudAiUnavailableReason: String? = null,
    val cloudAccount: CloudAccountState = CloudAccountState()
)

class DocumentViewerViewModel(
    private val documentId: String,
    private val repository: DocumentRepository,
    private val storageManager: FileStorageManager,
    private val cloudAIProvider: CloudAIProvider? = null,
    private val cloudRepository: CloudIntelligenceRepository? = null
) : ViewModel() {

    private val feedbackMessage = MutableStateFlow<String?>(null)
    private val deleted = MutableStateFlow(false)
    private val cloudConsentPayload = MutableStateFlow<CloudConsentPayload?>(null)
    private val isCloudBusy = MutableStateFlow(false)
    private val fallbackAccount = MutableStateFlow(CloudAccountState())

    val uiState: StateFlow<ViewerUiState> = combine(
        combine(
            repository.observeDocumentDetail(documentId),
            repository.categories,
            feedbackMessage,
            deleted
        ) { detail, categories, msg, isDeleted ->
            ViewerCore(detail, categories, msg, isDeleted)
        },
        cloudConsentPayload,
        isCloudBusy,
        cloudRepository?.accountState ?: fallbackAccount
    ) { core, consent, cloudBusy, account ->
        val file = core.detail?.let {
            runCatching { storageManager.getFile(it.document.storedRelativePath) }.getOrNull()
        }
        ViewerUiState(
            detail = core.detail,
            categories = core.categories,
            originalFile = file,
            isLoading = false,
            isCloudBusy = cloudBusy,
            feedbackMessage = core.msg,
            deleted = core.isDeleted,
            cloudConsentPayload = consent,
            cloudAiAvailable = cloudAIProvider?.isAvailable == true,
            cloudAiUnavailableReason = cloudAIProvider?.unavailableReason,
            cloudAccount = account
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ViewerUiState()
    )

    private data class ViewerCore(
        val detail: DocumentDetail?,
        val categories: List<Category>,
        val msg: String?,
        val isDeleted: Boolean
    )

    fun saveTitleAndCategory(title: String, categoryId: String) {
        viewModelScope.launch {
            repository.updateDocumentTitleAndCategory(documentId, title, categoryId)
            feedbackMessage.value = "Document details updated."
        }
    }

    fun saveManualPageText(pageNumber: Int, text: String) {
        viewModelScope.launch {
            repository.saveManualPageText(documentId, pageNumber, text)
            feedbackMessage.value = "Text saved & indexed for offline search."
        }
    }

    fun saveNotes(notes: String) {
        viewModelScope.launch {
            repository.updateDocumentNotes(documentId, notes)
            feedbackMessage.value = "Notes saved."
        }
    }

    fun saveGeneratedTitle(newTitle: String, applyAsDisplayTitle: Boolean) {
        viewModelScope.launch {
            repository.saveGeneratedTitle(documentId, newTitle, applyAsDisplayTitle)
            feedbackMessage.value = "Generated title saved (original filename unchanged)."
        }
    }

    fun saveUserDescription(newDescription: String) {
        viewModelScope.launch {
            repository.saveUserDescription(documentId, newDescription)
            feedbackMessage.value = "Description saved. Protected from future AI overwrites."
        }
    }

    fun updateDocumentType(kind: DocumentKind) {
        viewModelScope.launch {
            repository.updateIntelligenceType(documentId, kind)
            feedbackMessage.value = "Updated type to ${kind.label}. Verified fields preserved."
        }
    }

    fun updateIntelligenceCategory(categoryId: String) {
        viewModelScope.launch {
            repository.updateIntelligenceCategory(documentId, categoryId)
            feedbackMessage.value = "Category updated."
        }
    }

    fun updateExtractedField(fieldName: String, fieldLabel: String, newValue: String?) {
        viewModelScope.launch {
            repository.updateExtractedField(documentId, fieldName, fieldLabel, newValue)
            feedbackMessage.value = "$fieldLabel saved as User edited."
        }
    }

    fun verifyExtractedField(fieldName: String) {
        viewModelScope.launch {
            repository.verifyExtractedField(documentId, fieldName)
            feedbackMessage.value = "Field marked as User verified."
        }
    }

    fun reAnalyzeLocal() {
        viewModelScope.launch {
            repository.reAnalyzeDocument(documentId, preferCloudWithConsent = false)
            feedbackMessage.value = "Queued local AI analysis (verified fields preserved)."
        }
    }

    fun openCloudConsentPreview() {
        viewModelScope.launch {
            cloudConsentPayload.value = repository.buildCloudConsentPreview(documentId)
        }
    }

    fun dismissCloudConsent() {
        cloudConsentPayload.value = null
    }

    fun confirmCloudAnalysisOnce() {
        viewModelScope.launch {
            cloudConsentPayload.value = null
            if (cloudAIProvider?.isAvailable != true) {
                feedbackMessage.value = cloudAIProvider?.unavailableReason
                    ?: "No cloud backend connected. Local AI remains active."
                return@launch
            }
            repository.reAnalyzeDocument(documentId, preferCloudWithConsent = true)
            feedbackMessage.value = "Gemini multimodal analysis queued with your one-time consent."
        }
    }

    fun syncMetadataToCloud(context: Context) {
        val cloudRepo = cloudRepository ?: run {
            feedbackMessage.value = "Cloud Database is unavailable in this build."
            return
        }
        val detail = uiState.value.detail ?: return
        viewModelScope.launch {
            isCloudBusy.value = true
            try {
                if (!cloudRepo.accountState.value.isSignedIn) {
                    val signInRes = GoogleAuthHelper.signInInteractive(context)
                    if (signInRes.isFailure) {
                        feedbackMessage.value = signInRes.exceptionOrNull()?.message ?: "Sign-in cancelled."
                        return@launch
                    }
                    cloudRepo.refreshAccountState()
                }
                val activeCatName = uiState.value.categories
                    .firstOrNull { it.id == (detail.intelligenceBundle.intelligence?.categoryId ?: detail.document.categoryId) }
                    ?.name ?: detail.document.categoryName
                val res = cloudRepo.syncDocumentIntelligence(detail, activeCatName)
                if (res.isSuccess) {
                    repository.updateCloudSyncStatus(documentId, CloudSyncStatus.SYNCED)
                    feedbackMessage.value = "Document data synced to your Google account (no original file uploaded). It will restore only when you sign in with this same email."
                } else {
                    repository.updateCloudSyncStatus(documentId, CloudSyncStatus.SYNC_ERROR)
                    feedbackMessage.value = res.exceptionOrNull()?.message ?: "Cloud sync failed."
                }
            } finally {
                isCloudBusy.value = false
            }
        }
    }

    fun toggleDatasetConsent(context: Context, optIn: Boolean) {
        val cloudRepo = cloudRepository
        val detail = uiState.value.detail ?: return
        viewModelScope.launch {
            isCloudBusy.value = true
            try {
                if (!optIn) {
                    repository.setDatasetConsent(documentId, false)
                    if (cloudRepo != null && cloudRepo.accountState.value.isSignedIn) {
                        cloudRepo.deleteDatasetExample(documentId)
                    }
                    feedbackMessage.value = "Dataset consent withdrawn and cloud example removed."
                    return@launch
                }

                if (cloudRepo == null) {
                    repository.setDatasetConsent(documentId, true)
                    feedbackMessage.value = "Marked for dataset locally (sign in via Settings to upload)."
                    return@launch
                }

                if (!cloudRepo.accountState.value.isSignedIn) {
                    val signInRes = GoogleAuthHelper.signInInteractive(context)
                    if (signInRes.isFailure) {
                        feedbackMessage.value = signInRes.exceptionOrNull()?.message ?: "Sign-in required to save dataset consent."
                        return@launch
                    }
                    cloudRepo.refreshAccountState()
                }

                val activeCatName = uiState.value.categories
                    .firstOrNull { it.id == (detail.intelligenceBundle.intelligence?.categoryId ?: detail.document.categoryId) }
                    ?.name ?: detail.document.categoryName
                val res = cloudRepo.saveDatasetExample(
                    detail = detail,
                    categoryName = activeCatName,
                    consentGranted = true
                )
                if (res.isSuccess) {
                    repository.setDatasetConsent(documentId, true)
                    feedbackMessage.value = "Saved isolated example to your consented dataset (no original file uploaded)."
                } else {
                    feedbackMessage.value = res.exceptionOrNull()?.message ?: "Could not save dataset example."
                }
            } finally {
                isCloudBusy.value = false
            }
        }
    }

    fun reExtract() {
        viewModelScope.launch {
            repository.reExtractDocument(documentId, enhancedHandwriting = false)
            feedbackMessage.value = "Re-queued for safe low-memory extraction."
        }
    }

    fun reExtractHandwriting() {
        viewModelScope.launch {
            repository.reExtractDocument(documentId, enhancedHandwriting = true)
            feedbackMessage.value = "Queued for enhanced handwriting scan (multi-pass)."
        }
    }

    fun deleteDocument() {
        viewModelScope.launch {
            repository.deleteDocument(documentId)
            deleted.value = true
        }
    }

    fun clearFeedback() {
        feedbackMessage.value = null
    }

    class Factory(
        private val documentId: String,
        private val repository: DocumentRepository,
        private val storageManager: FileStorageManager,
        private val cloudAIProvider: CloudAIProvider? = null,
        private val cloudRepository: CloudIntelligenceRepository? = null
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return DocumentViewerViewModel(
                documentId, repository, storageManager, cloudAIProvider, cloudRepository
            ) as T
        }
    }
}
