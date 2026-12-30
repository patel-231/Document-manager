package com.example.data.search

import com.example.data.local.dao.DocumentDao
import com.example.data.local.dao.DocumentMetadataDao
import com.example.data.local.dao.DocumentPageDao
import com.example.data.local.toDomain
import com.example.domain.model.DateFilter
import com.example.domain.model.Document
import com.example.domain.model.SearchFilter
import com.example.domain.model.SearchResultItem
import com.example.domain.search.DocumentSearchEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.Locale

class RoomDocumentSearchEngine(
    private val documentDao: DocumentDao,
    private val pageDao: DocumentPageDao,
    private val metadataDao: DocumentMetadataDao
) : DocumentSearchEngine {

    override suspend fun search(filter: SearchFilter): List<SearchResultItem> =
        withContext(Dispatchers.IO) {
            val allDocs = documentDao.getAllWithCategory().map { it.toDomain() }
            val minTimestamp = dateFilterMinTimestamp(filter.dateFilter)

            val filteredDocs = allDocs.filter { doc ->
                val matchesCat = filter.categoryId == null || doc.categoryId == filter.categoryId
                val matchesDate = minTimestamp == null || doc.uploadedAt >= minTimestamp
                matchesCat && matchesDate
            }

            val trimmedQuery = filter.query.trim()
            if (trimmedQuery.isEmpty()) {
                return@withContext filteredDocs.map { doc ->
                    SearchResultItem(
                        document = doc,
                        matchedPageNumber = null,
                        snippet = doc.originalFileName,
                        matchSource = doc.categoryName
                    )
                }
            }

            val docMap = filteredDocs.associateBy { it.id }
            val resultsByDocId = LinkedHashMap<String, SearchResultItem>()

            // 1. FTS4 full-text search across indexed document pages
            val ftsQuery = buildFtsQuery(trimmedQuery, filter.exactPhraseOnly)
            if (ftsQuery.isNotBlank()) {
                val ftsHits = runCatching { pageDao.searchFts(ftsQuery) }.getOrDefault(emptyList())
                for (hit in ftsHits) {
                    val doc = docMap[hit.documentId] ?: continue
                    if (resultsByDocId.containsKey(doc.id)) continue
                    resultsByDocId[doc.id] = SearchResultItem(
                        document = doc,
                        matchedPageNumber = hit.pageNumber,
                        snippet = extractSnippet(hit.extractedText, trimmedQuery),
                        matchSource = "Page ${hit.pageNumber}"
                    )
                }
            }

            // 2. Substring/exact LIKE fallback for punctuation, codes, or partial words
            val escapedQuery = escapeLike(trimmedQuery)
            val likeHits = runCatching { pageDao.searchLike(escapedQuery) }.getOrDefault(emptyList())
            for (hit in likeHits) {
                val doc = docMap[hit.documentId] ?: continue
                if (resultsByDocId.containsKey(doc.id)) continue
                resultsByDocId[doc.id] = SearchResultItem(
                    document = doc,
                    matchedPageNumber = hit.pageNumber,
                    snippet = extractSnippet(hit.extractedText, trimmedQuery),
                    matchSource = "Page ${hit.pageNumber}"
                )
            }

            // 3. Metadata, filename, title, category, keywords, references, dates, and notes match
            val metaByDocId = metadataDao.getAll().associateBy { it.documentId }
            val qLower = trimmedQuery.lowercase(Locale.ROOT)
            for (doc in filteredDocs) {
                if (resultsByDocId.containsKey(doc.id)) continue
                val meta = metaByDocId[doc.id]
                when {
                    doc.title.contains(trimmedQuery, ignoreCase = true) -> {
                        resultsByDocId[doc.id] = SearchResultItem(
                            document = doc,
                            matchedPageNumber = null,
                            snippet = doc.originalFileName,
                            matchSource = "Title match"
                        )
                    }

                    doc.originalFileName.contains(trimmedQuery, ignoreCase = true) -> {
                        resultsByDocId[doc.id] = SearchResultItem(
                            document = doc,
                            matchedPageNumber = null,
                            snippet = doc.originalFileName,
                            matchSource = "Filename match"
                        )
                    }

                    meta != null && meta.referenceNumbers.contains(trimmedQuery, ignoreCase = true) -> {
                        resultsByDocId[doc.id] = SearchResultItem(
                            document = doc,
                            matchedPageNumber = null,
                            snippet = "Ref: ${meta.referenceNumbers}",
                            matchSource = "Reference number"
                        )
                    }

                    meta != null && meta.keywords.lowercase(Locale.ROOT).contains(qLower) -> {
                        resultsByDocId[doc.id] = SearchResultItem(
                            document = doc,
                            matchedPageNumber = null,
                            snippet = "Keywords: ${meta.keywords}",
                            matchSource = "Keywords"
                        )
                    }

                    meta != null && meta.detectedDates.contains(trimmedQuery, ignoreCase = true) -> {
                        resultsByDocId[doc.id] = SearchResultItem(
                            document = doc,
                            matchedPageNumber = null,
                            snippet = "Dates: ${meta.detectedDates}",
                            matchSource = "Detected date"
                        )
                    }

                    meta != null && meta.notes.contains(trimmedQuery, ignoreCase = true) -> {
                        resultsByDocId[doc.id] = SearchResultItem(
                            document = doc,
                            matchedPageNumber = null,
                            snippet = extractSnippet(meta.notes, trimmedQuery),
                            matchSource = "Notes"
                        )
                    }

                    doc.categoryName.contains(trimmedQuery, ignoreCase = true) -> {
                        resultsByDocId[doc.id] = SearchResultItem(
                            document = doc,
                            matchedPageNumber = null,
                            snippet = doc.originalFileName,
                            matchSource = "Category"
                        )
                    }
                }
            }

            resultsByDocId.values.toList()
        }

    private fun buildFtsQuery(raw: String, exactPhraseOnly: Boolean): String {
        val tokens = Regex("""[A-Za-z0-9]+""")
            .findAll(raw)
            .map { it.value }
            .filter { it.isNotBlank() }
            .toList()
        if (tokens.isEmpty()) return ""
        return if (exactPhraseOnly) {
            "\"${tokens.joinToString(" ")}\""
        } else {
            tokens.joinToString(" ") { "$it*" }
        }
    }

    private fun escapeLike(value: String): String = value
        .replace("\\", "\\\\")
        .replace("%", "\\%")
        .replace("_", "\\_")

    private fun extractSnippet(fullText: String, query: String): String {
        val normalized = fullText.replace(Regex("\\s+"), " ").trim()
        if (normalized.isEmpty()) return ""
        val firstTerm = query.split(Regex("\\s+")).firstOrNull { it.isNotBlank() } ?: query
        val matchIdx = normalized.indexOf(firstTerm, ignoreCase = true)
            .takeIf { it >= 0 }
            ?: 0
        val start = (matchIdx - 48).coerceAtLeast(0)
        val end = (matchIdx + firstTerm.length + 96).coerceAtMost(normalized.length)
        val prefix = if (start > 0) "…" else ""
        val suffix = if (end < normalized.length) "…" else ""
        return "$prefix${normalized.substring(start, end)}$suffix"
    }

    private fun dateFilterMinTimestamp(filter: DateFilter): Long? {
        if (filter == DateFilter.ALL) return null
        val cal = Calendar.getInstance()
        return when (filter) {
            DateFilter.ALL -> null
            DateFilter.TODAY -> {
                cal.set(Calendar.HOUR_OF_DAY, 0)
                cal.set(Calendar.MINUTE, 0)
                cal.set(Calendar.SECOND, 0)
                cal.set(Calendar.MILLISECOND, 0)
                cal.timeInMillis
            }
            DateFilter.LAST_7_DAYS -> System.currentTimeMillis() - 7L * 24 * 60 * 60 * 1000
            DateFilter.LAST_30_DAYS -> System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000
            DateFilter.THIS_YEAR -> {
                cal.set(Calendar.DAY_OF_YEAR, 1)
                cal.set(Calendar.HOUR_OF_DAY, 0)
                cal.set(Calendar.MINUTE, 0)
                cal.set(Calendar.SECOND, 0)
                cal.set(Calendar.MILLISECOND, 0)
                cal.timeInMillis
            }
        }
    }
}
