package com.example.ui.screens.viewer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.domain.intelligence.CloudAIProvider
import com.example.domain.intelligence.CloudConsentPayload
import com.example.domain.model.Category
import com.example.domain.model.DocumentDetail
import com.example.domain.model.DocumentKind
import com.example.domain.repository.DocumentRepository
import com.example.domain.storage.FileStorageManager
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
    val feedbackMessage: String? = null,
    val deleted: Boolean = false,
    val cloudConsentPayload: CloudConsentPayload? = null,
    val cloudAiAvailable: Boolean = false,
    val cloudAiUnavailableReason: String? = null
)

class DocumentViewerViewModel(
    private val documentId: String,
    private val repository: DocumentRepository,
    private val storageManager: FileStorageManager,
    private val cloudAIProvider: CloudAIProvider? = null
) : ViewModel() {

    private val feedbackMessage = MutableStateFlow<String?>(null)
    private val deleted = MutableStateFlow(false)
    private val cloudConsentPayload = MutableStateFlow<CloudConsentPayload?>(null)

    val uiState: StateFlow<ViewerUiState> = combine(
        repository.observeDocumentDetail(documentId),
        repository.categories,
        feedbackMessage,
        deleted,
        cloudConsentPayload
    ) { detail, categories, msg, isDeleted, consent ->
        val file = detail?.let {
            runCatching { storageManager.getFile(it.document.storedRelativePath) }.getOrNull()
        }
        ViewerUiState(
            detail = detail,
            categories = categories,
            originalFile = file,
            isLoading = false,
            feedbackMessage = msg,
            deleted = isDeleted,
            cloudConsentPayload = consent,
            cloudAiAvailable = cloudAIProvider?.isAvailable == true,
            cloudAiUnavailableReason = cloudAIProvider?.unavailableReason
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ViewerUiState()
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
            feedbackMessage.value = "Cloud analysis queued with your one-time consent."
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
        private val cloudAIProvider: CloudAIProvider? = null
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return DocumentViewerViewModel(documentId, repository, storageManager, cloudAIProvider) as T
        }
    }
}
