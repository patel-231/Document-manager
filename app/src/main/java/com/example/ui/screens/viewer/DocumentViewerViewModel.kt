package com.example.ui.screens.viewer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.domain.model.Category
import com.example.domain.model.DocumentDetail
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
    val deleted: Boolean = false
)

class DocumentViewerViewModel(
    private val documentId: String,
    private val repository: DocumentRepository,
    private val storageManager: FileStorageManager
) : ViewModel() {

    private val feedbackMessage = MutableStateFlow<String?>(null)
    private val deleted = MutableStateFlow(false)

    val uiState: StateFlow<ViewerUiState> = combine(
        repository.observeDocumentDetail(documentId),
        repository.categories,
        feedbackMessage,
        deleted
    ) { detail, categories, msg, isDeleted ->
        val file = detail?.let {
            runCatching { storageManager.getFile(it.document.storedRelativePath) }.getOrNull()
        }
        ViewerUiState(
            detail = detail,
            categories = categories,
            originalFile = file,
            isLoading = false,
            feedbackMessage = msg,
            deleted = isDeleted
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
        private val storageManager: FileStorageManager
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return DocumentViewerViewModel(documentId, repository, storageManager) as T
        }
    }
}
