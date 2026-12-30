package com.example.domain.extraction

import com.example.domain.model.DocumentMetadata
import java.util.Locale

/**
 * Deterministic, offline-only metadata analyzer.
 * Infers document type, suggested title, candidate dates, reference numbers, and top keywords
 * directly from real extracted text and filename—never uses cloud APIs or fabricated records.
 */
class RuleBasedMetadataAnalyzer : DocumentMetadataAnalyzer {

    private val dateRegexes = listOf(
        Regex("""\b\d{4}[-/]\d{1,2}[-/]\d{1,2}\b"""),
        Regex("""\b\d{1,2}[-/]\d{1,2}[-/]\d{2,4}\b"""),
        Regex("""\b(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Sept|Oct|Nov|Dec)[a-z]*\.?\s+\d{1,2},?\s+\d{4}\b""", RegexOption.IGNORE_CASE),
        Regex("""\b\d{1,2}\s+(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Sept|Oct|Nov|Dec)[a-z]*\.?\s+\d{4}\b""", RegexOption.IGNORE_CASE)
    )

    private val referenceRegex = Regex(
        """(?i)\b(?:inv(?:oice)?|ref(?:erence)?|acct?|account|policy|order|receipt|agreement|doc|no)\b\.?(?:[ \t]*[:#\-][ \t]*|[ \t]+)([A-Z0-9][A-Z0-9\-/]{3,20})\b"""
    )

    private val stopWords = setOf(
        "the", "and", "for", "that", "this", "with", "from", "your", "have", "will",
        "been", "were", "what", "when", "where", "which", "their", "about", "there",
        "would", "could", "should", "into", "more", "other", "such", "only", "also",
        "than", "then", "them", "they", "some", "date", "page", "total", "amount",
        "number", "please", "thank", "document", "file", "http", "https", "www", "com"
    )

    override fun analyze(
        documentId: String,
        originalFileName: String,
        pages: List<ExtractedPage>,
        imageWidthPx: Int?,
        imageHeightPx: Int?,
        capturedDate: String?
    ): DocumentMetadata {
        val combinedText = pages.joinToString("\n") { it.text }.take(50_000)
        val combinedForDetection = "$originalFileName\n$combinedText".lowercase(Locale.ROOT)

        val detectedType = detectDocumentType(combinedForDetection)
        val suggestedTitle = buildCleanTitle(originalFileName)
        val dates = extractDates(combinedText, capturedDate)
        val refs = extractReferenceNumbers(combinedText)
        val keywords = extractKeywords(combinedText, originalFileName)

        return DocumentMetadata(
            documentId = documentId,
            detectedType = detectedType,
            suggestedTitle = suggestedTitle,
            keywords = keywords.joinToString(", "),
            detectedDates = dates.joinToString(", "),
            referenceNumbers = refs.joinToString(", "),
            imageWidthPx = imageWidthPx,
            imageHeightPx = imageHeightPx,
            capturedDate = capturedDate
        )
    }

    private fun detectDocumentType(text: String): String = when {
        listOf("invoice", "tax invoice", "bill to", "amount due", "subtotal", "gst").any { it in text } -> "Invoice"
        listOf("agreement", "contract", "hereby", "witnesseth", "terms and conditions", "party of the").any { it in text } -> "Agreement"
        listOf("electricity", "water bill", "utility", "meter reading", "billing period", "gas bill", "broadband").any { it in text } -> "Utility"
        listOf("receipt", "paid", "cashier", "card ending", "thank you for shopping").any { it in text } -> "Receipt"
        listOf("passport", "driver license", "national id", "identity card", "date of birth").any { it in text } -> "Identity"
        listOf("report", "executive summary", "findings", "analysis", "quarterly", "annual").any { it in text } -> "Report"
        else -> "General"
    }

    private fun buildCleanTitle(originalFileName: String): String {
        val withoutExt = originalFileName.substringBeforeLast('.')
        val normalized = withoutExt
            .replace(Regex("[_\\-]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return if (normalized.isBlank()) originalFileName else normalized
    }

    private fun extractDates(text: String, capturedDate: String?): List<String> {
        val found = LinkedHashSet<String>()
        if (!capturedDate.isNullOrBlank()) {
            found.add(capturedDate)
        }
        if (text.isNotBlank()) {
            for (regex in dateRegexes) {
                for (match in regex.findAll(text)) {
                    found.add(match.value.trim())
                    if (found.size >= 5) return found.toList()
                }
            }
        }
        return found.toList()
    }

    private fun extractReferenceNumbers(text: String): List<String> {
        if (text.isBlank()) return emptyList()
        val found = LinkedHashSet<String>()
        for (match in referenceRegex.findAll(text)) {
            val value = match.groupValues.getOrNull(1)?.trim().orEmpty()
            if (value.any { it.isDigit() } && value.length >= 4) {
                found.add(value)
            }
            if (found.size >= 5) break
        }
        return found.toList()
    }

    private fun extractKeywords(text: String, filename: String): List<String> {
        val freq = HashMap<String, Int>()
        val source = "$filename $text"
        val words = Regex("""[A-Za-z][A-Za-z0-9]{2,24}""").findAll(source)
        for (match in words) {
            val w = match.value.lowercase(Locale.ROOT)
            if (w in stopWords) continue
            freq[w] = (freq[w] ?: 0) + 1
        }
        return freq.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(8)
            .map { it.key }
    }
}
