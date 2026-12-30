package com.example.ui.screens.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.domain.model.Category
import com.example.domain.model.DateFilter
import com.example.domain.model.SearchFilter
import com.example.domain.model.SearchResultItem
import com.example.domain.repository.DocumentRepository
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SearchUiState(
    val query: String = "",
    val selectedCategoryId: String? = null,
    val dateFilter: DateFilter = DateFilter.ALL,
    val exactPhraseOnly: Boolean = false,
    val categories: List<Category> = emptyList(),
    val results: List<SearchResultItem> = emptyList(),
    val isSearching: Boolean = false
)

@OptIn(FlowPreview::class)
class SearchViewModel(
    private val repository: DocumentRepository
) : ViewModel() {

    private val queryFlow = MutableStateFlow("")
    private val categoryFlow = MutableStateFlow<String?>(null)
    private val dateFlow = MutableStateFlow(DateFilter.ALL)
    private val exactFlow = MutableStateFlow(false)
    private val resultsFlow = MutableStateFlow<List<SearchResultItem>>(emptyList())
    private val searchingFlow = MutableStateFlow(false)

    private val filterFlow = combine(queryFlow, categoryFlow, dateFlow, exactFlow) { q, c, d, e ->
        SearchFilter(query = q, categoryId = c, dateFilter = d, exactPhraseOnly = e)
    }

    init {
        viewModelScope.launch {
            combine(
                filterFlow.debounce(180),
                repository.allDocuments
            ) { filter, _ -> filter }
                .collect { filter ->
                    searchingFlow.value = true
                    resultsFlow.value = repository.search(filter)
                    searchingFlow.value = false
                }
        }
    }

    val uiState: StateFlow<SearchUiState> = combine(
        filterFlow,
        repository.categories,
        resultsFlow,
        searchingFlow
    ) { filter, categories, results, isSearching ->
        SearchUiState(
            query = filter.query,
            selectedCategoryId = filter.categoryId,
            dateFilter = filter.dateFilter,
            exactPhraseOnly = filter.exactPhraseOnly,
            categories = categories,
            results = results,
            isSearching = isSearching
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = SearchUiState()
    )

    fun updateQuery(value: String) {
        queryFlow.value = value
    }

    fun clearQuery() {
        queryFlow.value = ""
    }

    fun toggleCategory(categoryId: String?) {
        categoryFlow.value = if (categoryFlow.value == categoryId) null else categoryId
    }

    fun selectDateFilter(dateFilter: DateFilter) {
        dateFlow.value = dateFilter
    }

    fun toggleExactPhrase() {
        exactFlow.value = !exactFlow.value
    }

    class Factory(private val repository: DocumentRepository) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return SearchViewModel(repository) as T
        }
    }
}
