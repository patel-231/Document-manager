package com.example.ui.screens.files

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.domain.model.Category
import com.example.domain.model.Document
import com.example.domain.model.UploadProgress
import com.example.domain.repository.DocumentRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

enum class SortOrder(val label: String) {
    NEWEST("Newest"),
    OLDEST("Oldest"),
    TITLE("Title A–Z"),
    SIZE("Largest")
}

data class FilesUiState(
    val documents: List<Document> = emptyList(),
    val categories: List<Category> = emptyList(),
    val selectedCategoryId: String? = null,
    val sortOrder: SortOrder = SortOrder.NEWEST,
    val uploadProgress: UploadProgress? = null
)

class FilesViewModel(
    repository: DocumentRepository
) : ViewModel() {

    private val selectedCategoryId = MutableStateFlow<String?>(null)
    private val sortOrder = MutableStateFlow(SortOrder.NEWEST)

    val uiState: StateFlow<FilesUiState> = combine(
        repository.allDocuments,
        repository.categories,
        selectedCategoryId,
        sortOrder,
        repository.uploadProgress
    ) { allDocs, categories, catId, sort, progress ->
        val filtered = if (catId == null) {
            allDocs
        } else {
            allDocs.filter { it.categoryId == catId }
        }
        val sorted = when (sort) {
            SortOrder.NEWEST -> filtered.sortedByDescending { it.uploadedAt }
            SortOrder.OLDEST -> filtered.sortedBy { it.uploadedAt }
            SortOrder.TITLE -> filtered.sortedBy { it.title.lowercase() }
            SortOrder.SIZE -> filtered.sortedByDescending { it.fileSizeBytes }
        }
        FilesUiState(
            documents = sorted,
            categories = categories,
            selectedCategoryId = catId,
            sortOrder = sort,
            uploadProgress = progress
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = FilesUiState()
    )

    fun selectCategory(categoryId: String?) {
        selectedCategoryId.value = categoryId
    }

    fun selectSort(order: SortOrder) {
        sortOrder.value = order
    }

    class Factory(private val repository: DocumentRepository) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return FilesViewModel(repository) as T
        }
    }
}
