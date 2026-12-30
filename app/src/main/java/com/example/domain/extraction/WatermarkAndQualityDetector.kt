package com.example.domain.extraction

import com.example.domain.model.WatermarkStatus
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin smart text evaluator and position-aware repeated watermark detector.
 *
 * Designed specifically for CamScanner and other scanner-app PDFs where a tiny text layer
 * (e.g. "Scanned by CamScanner") tricks naïve extractors into skipping OCR on 70+ scanned pages.
 *
 * Guarantees:
 * - Never deletes body text.
 * - Never blindly deletes all repeated text (protects chapter/unit/section headings).
 * - Uses normalized fuzzy matching, header/footer position, and repetition frequency.
 * - Marks uncertain repeated headers/footers as POSSIBLE (kept searchable for user review).
 */
object WatermarkAndQualityDetector {

    enum class NativeTextVerdict {
        /** Real, substantive selectable text — keep native extraction and skip OCR. */
        SUFFICIENT_NATIVE,
        /** Text layer contains only scanner watermark(s) / page number noise — MUST run OCR. */
        WATERMARK_ONLY,
        /** Empty or too little meaningful text (e.g. stray figure caption on scanned page) — MUST run OCR. */
        INSUFFICIENT_NATIVE
    }

    data class NativeEvaluation(
        val verdict: NativeTextVerdict,
        val meaningfulWordCount: Int,
        val meaningfulCharCount: Int,
        val strippedWatermarkLines: List<String>,
        val cleanedRemainingText: String
    )

    data class EdgeLines(
        val pageNumber: Int,
        val headerLines: List<String>,
        val footerLines: List<String>
    )

    data class CrossPageWatermarkVerdict(
        val confirmedNormalizedKeys: Set<String>,
        val possibleNormalizedKeys: Set<String>,
        val sampleTextByKey: Map<String, String>
    )

    data class CleanedPageResult(
        val cleanedText: String,
        val status: WatermarkStatus,
        val detectedWatermarkText: String?
    )

    private const val MIN_SUFFICIENT_WORDS = 18
    private const val MIN_SUFFICIENT_CHARS = 100
    private const val MAX_WATERMARK_WORDS = 8
    private const val MAX_WATERMARK_CHARS = 68

    private val KNOWN_WATERMARK_PATTERNS = listOf(
        Regex("""scanned\s*(by|with|via|using)?\s*cam\s*scan+er"""),
        Regex("""cam\s*scan+er\b"""),
        Regex("""cs\s+cam\s*scan+er"""),
        Regex("""created\s*(by|with)?\s*cam\s*scan+er"""),
        Regex("""scanned\s*(by|with)\s*adobe\s*scan"""),
        Regex("""adobe\s*scan\b"""),
        Regex("""scanned\s*(by|with)\s*(microsoft|office)\s*lens"""),
        Regex("""scanned\s*(by|with)\s*genius\s*scan"""),
        Regex("""scanned\s*(by|with)\s*tap\s*scan+er"""),
        Regex("""scanned\s*(by|with)\s*tiny\s*scan+er"""),
        Regex("""scanned\s*(by|with)\s*v\s*flat"""),
        Regex("""scanned\s*(by|with)\s*fast\s*scan+er"""),
        Regex("""scanned\s*(by|with)\s*doc\s*scan+er"""),
        Regex("""scanned\s*(by|with)\s*clear\s*scan+er"""),
        Regex("""scanned\s*(by|with)\s*kagaz\s*scan+er"""),
        Regex("""scanned\s*(by|with)\s*ok\s*scan+er"""),
        Regex("""scanned\s*(by|with)\s*turbo\s*scan"""),
        Regex("""generated\s*(by|with)\s*cam\s*scan+er""")
    )

    private val PAGE_NUMBER_ONLY_REGEX = Regex("""^(page\s*)?\d{1,4}(\s*(of|/)\s*\d{1,4})?$""", RegexOption.IGNORE_CASE)
    private val PROTECTED_HEADING_PREFIX_REGEX = Regex(
        """^(chapter|section|unit|part|module|lecture|lesson|exercise|table|figure|fig\.|appendix|lesson|theorem|lemma|contents|index|glossary|references|bibliography|note|warning|copyright|©|\(c\))\b""",
        RegexOption.IGNORE_CASE
    )

    fun normalizeForMatch(raw: String): String {
        return raw.lowercase(Locale.ROOT)
            .replace(Regex("""[^a-z0-9\s]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    private fun normalizeForKnownWatermark(raw: String): String {
        return raw.lowercase(Locale.ROOT)
            .replace('0', 'o')
            .replace('1', 'l')
            .replace(Regex("""[^a-z\s]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    fun isKnownWatermarkLine(line: String): Boolean {
        val norm = normalizeForKnownWatermark(line)
        if (norm.isBlank() || norm.length > 90) return false
        return KNOWN_WATERMARK_PATTERNS.any { it.containsMatchIn(norm) }
    }

    fun isShortHeaderOrFooterCandidate(line: String): Boolean {
        val trimmed = line.trim()
        if (trimmed.isBlank() || trimmed.length > MAX_WATERMARK_CHARS) return false
        val words = trimmed.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.isEmpty() || words.size > MAX_WATERMARK_WORDS) return false
        if (PAGE_NUMBER_ONLY_REGEX.matches(trimmed)) return false
        // Never treat legitimate chapter/section/legal lines as watermarks
        if (PROTECTED_HEADING_PREFIX_REGEX.containsMatchIn(trimmed)) return false
        return true
    }

    /**
     * Evaluates a single PDF page's native embedded text layer to decide whether
     * it contains real content or just a scanner watermark / tiny noise snippet.
     */
    fun evaluateNativePageText(rawText: String?): NativeEvaluation {
        if (rawText.isNullOrBlank()) {
            return NativeEvaluation(
                verdict = NativeTextVerdict.INSUFFICIENT_NATIVE,
                meaningfulWordCount = 0,
                meaningfulCharCount = 0,
                strippedWatermarkLines = emptyList(),
                cleanedRemainingText = ""
            )
        }

        val removed = mutableListOf<String>()
        val kept = mutableListOf<String>()
        for (line in rawText.lines()) {
            val trimmed = line.trim()
            if (trimmed.isBlank()) continue
            if (isKnownWatermarkLine(trimmed)) {
                removed.add(trimmed)
            } else {
                kept.add(trimmed)
            }
        }

        val remaining = kept.joinToString("\n").trim()
        val substantiveLines = kept.filter { !PAGE_NUMBER_ONLY_REGEX.matches(it) }
        val substantiveText = substantiveLines.joinToString(" ")
        val meaningfulWords = substantiveText
            .split(Regex("\\s+"))
            .count { token ->
                val alphaOnly = token.filter { it.isLetter() }
                alphaOnly.length >= 2
            }
        val meaningfulChars = substantiveText.count { it.isLetterOrDigit() }

        val verdict = when {
            meaningfulWords >= MIN_SUFFICIENT_WORDS || meaningfulChars >= MIN_SUFFICIENT_CHARS ->
                NativeTextVerdict.SUFFICIENT_NATIVE
            removed.isNotEmpty() ->
                NativeTextVerdict.WATERMARK_ONLY
            else ->
                NativeTextVerdict.INSUFFICIENT_NATIVE
        }

        return NativeEvaluation(
            verdict = verdict,
            meaningfulWordCount = meaningfulWords,
            meaningfulCharCount = meaningfulChars,
            strippedWatermarkLines = removed.distinct(),
            cleanedRemainingText = remaining
        )
    }

    /**
     * Extracts up to 2 header lines and 2 footer lines per page for compact,
     * low-memory cross-page watermark analysis across 70+ page PDFs.
     */
    fun extractEdgeLines(pageNumber: Int, pageText: String): EdgeLines {
        val nonEmpty = pageText.lines().map { it.trim() }.filter { it.isNotBlank() }
        val headerCount = when {
            nonEmpty.size >= 4 -> 2
            nonEmpty.isNotEmpty() -> 1
            else -> 0
        }
        val footerCount = when {
            nonEmpty.size >= 4 -> 2
            nonEmpty.size >= 2 -> 1
            else -> 0
        }
        val header = nonEmpty.take(headerCount)
        val footer = if (footerCount > 0) nonEmpty.takeLast(footerCount) else emptyList()
        return EdgeLines(
            pageNumber = pageNumber,
            headerLines = header,
            footerLines = footer
        )
    }

    /**
     * Detects repeated scanner watermarks across all pages using position (header vs footer),
     * frequency, fuzzy OCR similarity, and heading-protection rules.
     */
    fun detectRepeatedWatermarks(edgePages: List<EdgeLines>): CrossPageWatermarkVerdict {
        val totalPages = edgePages.size
        if (totalPages == 0) {
            return CrossPageWatermarkVerdict(emptySet(), emptySet(), emptyMap())
        }

        data class Cluster(
            val canonicalKey: String,
            val sampleRaw: String,
            val pages: MutableSet<Int>,
            val isKnown: Boolean
        )

        fun analyzeBand(linesProvider: (EdgeLines) -> List<String>): Pair<Set<String>, Pair<Set<String>, Map<String, String>>> {
            val clusters = mutableListOf<Cluster>()
            for (ep in edgePages) {
                for (raw in linesProvider(ep)) {
                    val trimmed = raw.trim()
                    if (trimmed.isBlank()) continue
                    val known = isKnownWatermarkLine(trimmed)
                    if (!known && !isShortHeaderOrFooterCandidate(trimmed)) continue

                    val key = normalizeForMatch(trimmed)
                    if (key.length < 3) continue

                    val matched = clusters.firstOrNull { cluster ->
                        cluster.canonicalKey == key ||
                            (known && cluster.isKnown) ||
                            matchesFuzzyWatermarkKey(cluster.canonicalKey, key)
                    }
                    if (matched != null) {
                        matched.pages.add(ep.pageNumber)
                    } else {
                        clusters.add(Cluster(key, trimmed, mutableSetOf(ep.pageNumber), known))
                    }
                }
            }

            val confirmed = LinkedHashSet<String>()
            val possible = LinkedHashSet<String>()
            val samples = LinkedHashMap<String, String>()

            for (c in clusters) {
                val freq = c.pages.size.toFloat() / totalPages.toFloat()
                samples[c.canonicalKey] = c.sampleRaw
                when {
                    // Known scanner app watermark repeated on 2+ pages (or 1-page exact match) -> CONFIRMED
                    c.isKnown && (c.pages.size >= 2 || totalPages <= 2) -> confirmed.add(c.canonicalKey)
                    // Unknown short header/footer repeated in SAME band on >= 60% of 5+ pages -> CONFIRMED
                    !c.isKnown && totalPages >= 5 && freq >= 0.60f && c.pages.size >= 3 -> confirmed.add(c.canonicalKey)
                    // Uncertain repeated short header/footer (30%..59% of pages) -> POSSIBLE (keep searchable!)
                    !c.isKnown && totalPages >= 5 && freq >= 0.30f && c.pages.size >= 3 -> possible.add(c.canonicalKey)
                }
            }
            return confirmed to (possible to samples)
        }

        val (hConf, hRest) = analyzeBand { it.headerLines }
        val (fConf, fRest) = analyzeBand { it.footerLines }

        val confirmedAll = (hConf + fConf).toSet()
        val possibleAll = (hRest.first + fRest.first - confirmedAll).toSet()
        val sampleMap = LinkedHashMap<String, String>().apply {
            putAll(hRest.second)
            putAll(fRest.second)
        }
        return CrossPageWatermarkVerdict(
            confirmedNormalizedKeys = confirmedAll,
            possibleNormalizedKeys = possibleAll,
            sampleTextByKey = sampleMap
        )
    }

    /**
     * Cleans confirmed watermark lines ONLY from header (first 2 lines) or footer (last 2 lines)
     * or lines explicitly matching a known scanner watermark pattern.
     * Uncertain/POSSIBLE lines are preserved inside searchable text for user review.
     */
    fun cleanPageWatermarks(
        pageText: String,
        verdict: CrossPageWatermarkVerdict
    ): CleanedPageResult {
        val rawLines = pageText.lines().map { it.trim() }.filter { it.isNotBlank() }
        if (rawLines.isEmpty()) {
            return CleanedPageResult("", WatermarkStatus.NONE, null)
        }

        val removed = mutableListOf<String>()
        val flagged = mutableListOf<String>()
        val kept = mutableListOf<String>()
        val headerCount = when {
            rawLines.size >= 4 -> 2
            rawLines.isNotEmpty() -> 1
            else -> 0
        }
        val footerCount = when {
            rawLines.size >= 4 -> 2
            rawLines.size >= 2 -> 1
            else -> 0
        }

        rawLines.forEachIndexed { idx, line ->
            val inEdgeBand = idx < headerCount || idx >= rawLines.size - footerCount
            val key = normalizeForMatch(line)
            val isKnown = isKnownWatermarkLine(line)

            val matchesConfirmed = isKnown || (
                inEdgeBand && verdict.confirmedNormalizedKeys.any { confKey ->
                    matchesFuzzyWatermarkKey(confKey, key)
                }
            )
            val matchesPossible = !matchesConfirmed && inEdgeBand && verdict.possibleNormalizedKeys.any { posKey ->
                matchesFuzzyWatermarkKey(posKey, key)
            }

            when {
                matchesConfirmed -> removed.add(line)
                matchesPossible -> {
                    flagged.add(line)
                    kept.add(line) // Keep uncertain cases searchable & visible for user review!
                }
                else -> kept.add(line)
            }
        }

        val cleaned = kept.joinToString("\n").trim()
        return when {
            removed.isNotEmpty() -> CleanedPageResult(
                cleanedText = cleaned,
                status = WatermarkStatus.CONFIRMED_REMOVED,
                detectedWatermarkText = removed.distinct().joinToString(" · ")
            )
            flagged.isNotEmpty() -> CleanedPageResult(
                cleanedText = cleaned,
                status = WatermarkStatus.POSSIBLE,
                detectedWatermarkText = flagged.distinct().joinToString(" · ")
            )
            else -> CleanedPageResult(
                cleanedText = pageText.trim(),
                status = WatermarkStatus.NONE,
                detectedWatermarkText = null
            )
        }
    }

    /**
     * Combines non-watermark native text with OCR text while suppressing duplicate lines.
     */
    fun mergeAndDeduplicate(nativeCleanText: String, ocrCleanText: String): String {
        val seenKeys = HashSet<String>()
        val out = mutableListOf<String>()

        fun appendUnique(source: String) {
            for (line in source.lines()) {
                val trimmed = line.trim()
                if (trimmed.isBlank()) continue
                if (isKnownWatermarkLine(trimmed)) continue
                val key = normalizeForMatch(trimmed)
                val dedupKey = if (key.length >= 4) key else trimmed.lowercase(Locale.ROOT)
                if (seenKeys.add(dedupKey)) {
                    out.add(trimmed)
                }
            }
        }

        appendUnique(ocrCleanText)
        appendUnique(nativeCleanText)
        return out.joinToString("\n").trim()
    }

    private fun matchesFuzzyWatermarkKey(a: String, b: String): Boolean {
        if (a == b) return true
        val digitsA = a.filter { it.isDigit() }
        val digitsB = b.filter { it.isDigit() }
        if (digitsA != digitsB) return false
        return similarity(a, b) >= 0.86f
    }

    internal fun similarity(a: String, b: String): Float {
        if (a == b) return 1f
        val maxLen = max(a.length, b.length)
        if (maxLen == 0) return 1f
        if (kotlin.math.abs(a.length - b.length) > maxLen * 0.25f) return 0f
        val dist = levenshteinBounded(a, b, (maxLen * 0.25f).toInt() + 1)
        return 1f - (dist.toFloat() / maxLen.toFloat())
    }

    private fun levenshteinBounded(a: String, b: String, maxAllowed: Int): Int {
        val n = a.length
        val m = b.length
        if (kotlin.math.abs(n - m) > maxAllowed) return maxAllowed + 1
        var prev = IntArray(m + 1) { it }
        var curr = IntArray(m + 1)
        for (i in 1..n) {
            curr[0] = i
            var minRow = curr[0]
            val ca = a[i - 1]
            for (j in 1..m) {
                val cost = if (ca == b[j - 1]) 0 else 1
                curr[j] = min(min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
                if (curr[j] < minRow) minRow = curr[j]
            }
            if (minRow > maxAllowed) return maxAllowed + 1
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[m]
    }
}
