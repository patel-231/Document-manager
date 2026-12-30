package com.example.domain.intelligence

import com.example.domain.model.KeywordType
import com.example.domain.model.ValidatedKeyword
import java.util.Locale

/**
 * Validates and ranks keywords so DocVault never stores generic filler words
 * ("file", "document", "image", "data", "upload", "pdf", "important file"),
 * file extensions, camera filename fragments ("IMG_20261230"), or watermarks.
 */
object KeywordRelevanceValidator {

    private val bannedGenericWords = setOf(
        "file", "files", "document", "documents", "doc", "docs", "data", "info", "information",
        "upload", "uploaded", "image", "images", "img", "photo", "photos", "pic", "picture",
        "pdf", "jpg", "jpeg", "png", "webp", "docx", "xlsx", "heic", "bmp", "gif",
        "important", "general", "other", "unknown", "misc", "item", "record", "copy", "original",
        "scanned", "scan", "camscanner", "adobe", "page", "pages", "text", "content", "attachment",
        "untitled", "new", "final", "draft", "version", "sample", "screenshot001", "file001",
        "business", "personal", "details", "summary", "number", "total", "amount", "date",
        "the", "and", "for", "with", "from", "this", "that", "your", "have", "will", "into",
        "http", "https", "www", "com", "org", "net"
    )

    private val cameraNoiseRegex = Regex("""^(?i)(img|dsc|pxl|vid|scr|doc|scan|cam)[_\-\s]?\d+$""")
    private val pureDigitsRegex = Regex("""^\d+$""")
    private val dateStampFileRegex = Regex("""^\d{6,8}$""")

    /**
     * Filters, normalizes, deduplicates, and grounds candidate keywords.
     * Any keyword that fails relevance checks is rejected.
     */
    fun validate(
        candidates: List<ValidatedKeyword>,
        originalFileName: String = "",
        groundingCorpus: String = "",
        maxKeywords: Int = 15
    ): List<ValidatedKeyword> {
        val fileBase = originalFileName.substringBeforeLast('.').lowercase(Locale.ROOT)
        val corpusLower = groundingCorpus.lowercase(Locale.ROOT)
        val hasGrounding = corpusLower.isNotBlank()

        val accepted = LinkedHashMap<String, ValidatedKeyword>()

        for (raw in candidates) {
            val cleaned = raw.keyword
                .replace(Regex("""\s+"""), " ")
                .trim(' ', ',', ';', ':', '.', '"', '\'', '-', '_')
            if (cleaned.length < 3 || cleaned.length > 42) continue

            val lower = cleaned.lowercase(Locale.ROOT)
            if (lower in bannedGenericWords) continue
            if (pureDigitsRegex.matches(lower) || dateStampFileRegex.matches(lower)) continue
            if (cameraNoiseRegex.matches(lower)) continue
            if (fileBase.length >= 6 && lower == fileBase) continue
            if (lower.endsWith(".pdf") || lower.endsWith(".jpg") || lower.endsWith(".png") || lower.endsWith(".jpeg")) {
                continue
            }

            // Single-word generic stop check
            val words = lower.split(" ").filter { it.isNotBlank() }
            if (words.all { it in bannedGenericWords }) continue

            // If we have a grounding corpus, ensure at least one meaningful token appears in it
            // (for high-confidence visual/entity labels provided by Cloud Vision, allow directly).
            if (hasGrounding && raw.keywordType != KeywordType.VISUAL && raw.keywordType != KeywordType.SUBJECT) {
                val meaningfulWords = words.filter { it.length >= 3 && it !in bannedGenericWords }
                if (meaningfulWords.isNotEmpty() && meaningfulWords.none { corpusLower.contains(it) }) {
                    continue
                }
            }

            val existing = accepted[lower]
            val normalizedScore = raw.relevanceScore.coerceIn(0.1f, 1.0f)
            if (existing == null || normalizedScore > existing.relevanceScore) {
                accepted[lower] = raw.copy(
                    keyword = cleaned,
                    relevanceScore = normalizedScore
                )
            }
        }

        return accepted.values
            .sortedByDescending { it.relevanceScore }
            .take(maxKeywords)
    }

    fun isMeaningfulKeyword(keyword: String): Boolean {
        return validate(listOf(ValidatedKeyword(keyword))).isNotEmpty()
    }
}
