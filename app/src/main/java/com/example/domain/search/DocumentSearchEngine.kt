package com.example.domain.search

import com.example.domain.model.SearchFilter
import com.example.domain.model.SearchResultItem

interface DocumentSearchEngine {
    suspend fun search(filter: SearchFilter): List<SearchResultItem>
}
