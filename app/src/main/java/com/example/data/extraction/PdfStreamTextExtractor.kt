package com.example.data.extraction

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.example.domain.extraction.ExtractedPage
import com.example.domain.extraction.ExtractionResult
import com.example.domain.model.ExtractionStatus
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.Charset
import java.util.zip.Inflater

/**
 * Pure-Kotlin, strictly offline PDF text extractor.
 * Never modifies the original PDF and never writes document content to logs.
 *
 * Supports:
 * - Page counting via Android PdfRenderer (with object-header fallback)
 * - Uncompressed and FlateDecode (zlib) PDF content streams
 * - Per-page /Contents resolution for accurate page-by-page indexing
 * - BT/ET text operators: Tj, TJ (with kerning spacing), ', "
 * - Literal string escapes, octal codes, hex strings, UTF-16BE BOM
 * - Basic /ToUnicode CMap tables (beginbfchar / beginbfrange)
 */
class PdfStreamTextExtractor {

    private data class PdfObj(
        val id: Int,
        val dict: String,
        val streamStart: Int?,
        val streamEnd: Int?
    )

    fun extract(file: File, onProgress: (Float, String) -> Unit): ExtractionResult {
        if (!file.exists()) {
            return ExtractionResult(
                status = ExtractionStatus.FAILED,
                pageCount = 0,
                pages = emptyList(),
                note = "Original PDF file could not be located in vault storage."
            )
        }

        val rendererPageCount = readPageCountWithRenderer(file)
        if (file.length() > MAX_IN_MEMORY_PDF_BYTES) {
            return ExtractionResult(
                status = ExtractionStatus.NO_TEXT_FOUND,
                pageCount = rendererPageCount.coerceAtLeast(1),
                pages = emptyList(),
                note = "PDF exceeds fast local text scan limit (${MAX_IN_MEMORY_PDF_BYTES / (1024 * 1024)} MB). Original is safely stored and viewable."
            )
        }

        onProgress(0.15f, "Reading PDF structure")
        val rawBytes = runCatching { file.readBytes() }.getOrElse {
            return ExtractionResult(
                status = ExtractionStatus.FAILED,
                pageCount = rendererPageCount,
                pages = emptyList(),
                note = "Unable to read PDF file bytes. Check available memory or storage."
            )
        }
        val latin1 = String(rawBytes, Charsets.ISO_8859_1)

        if (!latin1.take(1024).contains("%PDF-")) {
            return ExtractionResult(
                status = ExtractionStatus.FAILED,
                pageCount = 0,
                pages = emptyList(),
                note = "Corrupt or invalid PDF file header. Original file remains safely stored."
            )
        }

        if (ENCRYPT_REGEX.containsMatchIn(latin1)) {
            return ExtractionResult(
                status = ExtractionStatus.FAILED,
                pageCount = rendererPageCount.coerceAtLeast(1),
                pages = emptyList(),
                note = "This PDF is password-protected or encrypted and cannot be extracted locally."
            )
        }

        val objects = parseObjects(latin1, rawBytes)
        val cMap = buildCombinedToUnicodeCMap(objects, rawBytes)

        onProgress(0.4f, "Extracting embedded text")
        val pageObjs = objects.values
            .filter { PAGE_TYPE_REGEX.containsMatchIn(it.dict) && !PAGES_TYPE_REGEX.containsMatchIn(it.dict) }
            .sortedBy { it.id }

        val extractedPages = mutableListOf<ExtractedPage>()
        if (pageObjs.isNotEmpty()) {
            pageObjs.forEachIndexed { index, pageObj ->
                val contentRefs = extractContentRefs(pageObj.dict)
                val pageTextBuilder = StringBuilder()
                for (refId in contentRefs) {
                    val streamObj = objects[refId] ?: continue
                    val decoded = decodeStreamBytes(streamObj, rawBytes) ?: continue
                    val text = extractTextFromContentStream(decoded, cMap)
                    if (text.isNotBlank()) {
                        if (pageTextBuilder.isNotEmpty()) pageTextBuilder.append('\n')
                        pageTextBuilder.append(text)
                    }
                }
                val cleaned = normalizeText(pageTextBuilder.toString())
                if (cleaned.isNotBlank()) {
                    extractedPages.add(ExtractedPage(pageNumber = index + 1, text = cleaned))
                }
                val progress = 0.4f + (0.45f * (index + 1).toFloat() / pageObjs.size)
                onProgress(progress, "Scanning page ${index + 1} of ${pageObjs.size}")
            }
        }

        // Fallback if /Type /Page /Contents references couldn't be resolved directly
        if (extractedPages.isEmpty()) {
            val streamTexts = mutableListOf<String>()
            for (obj in objects.values.sortedBy { it.id }) {
                if (obj.streamStart == null || obj.streamEnd == null) continue
                if (obj.dict.contains("/Subtype /Image") || obj.dict.contains("/Subtype/Image")) continue
                val decoded = decodeStreamBytes(obj, rawBytes) ?: continue
                if (!decoded.contains("BT")) continue
                val text = normalizeText(extractTextFromContentStream(decoded, cMap))
                if (text.isNotBlank()) {
                    streamTexts.add(text)
                }
            }
            streamTexts.forEachIndexed { idx, txt ->
                extractedPages.add(ExtractedPage(pageNumber = idx + 1, text = txt))
            }
        }

        val finalPageCount = maxOf(rendererPageCount, pageObjs.size, extractedPages.size, 1)
        val hasRealText = extractedPages.any { it.text.isNotBlank() }

        return if (hasRealText) {
            ExtractionResult(
                status = ExtractionStatus.COMPLETED,
                pageCount = finalPageCount,
                pages = extractedPages,
                note = "Extracted embedded text from ${extractedPages.size} of $finalPageCount page(s)."
            )
        } else {
            ExtractionResult(
                status = ExtractionStatus.NO_TEXT_FOUND,
                pageCount = finalPageCount,
                pages = emptyList(),
                note = "No selectable text found. This appears to be a scanned or image-based PDF. You can add a manual transcript in the Text tab."
            )
        }
    }

    private fun readPageCountWithRenderer(file: File): Int {
        return runCatching {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    renderer.pageCount
                }
            }
        }.getOrDefault(0)
    }

    private fun parseObjects(latin1: String, rawBytes: ByteArray): Map<Int, PdfObj> {
        val result = LinkedHashMap<Int, PdfObj>()
        val objMatches = OBJ_HEADER_REGEX.findAll(latin1)
        for (match in objMatches) {
            val id = match.groupValues[1].toIntOrNull() ?: continue
            val bodyStart = match.range.last + 1
            val endObjIdx = latin1.indexOf("endobj", bodyStart)
            if (endObjIdx <= bodyStart) continue

            val streamKeywordIdx = latin1.indexOf("stream", bodyStart)
            val hasStream = streamKeywordIdx in bodyStart until endObjIdx &&
                isStreamKeyword(latin1, streamKeywordIdx)

            if (hasStream) {
                val dict = latin1.substring(bodyStart, streamKeywordIdx)
                var dataStart = streamKeywordIdx + "stream".length
                if (dataStart < rawBytes.size && rawBytes[dataStart] == '\r'.code.toByte()) dataStart++
                if (dataStart < rawBytes.size && rawBytes[dataStart] == '\n'.code.toByte()) dataStart++

                val endStreamIdx = latin1.indexOf("endstream", dataStart)
                val validEnd = if (endStreamIdx in dataStart..endObjIdx) endStreamIdx else null
                val trimmedEnd = validEnd?.let { trimTrailingCrlf(rawBytes, dataStart, it) }

                result[id] = PdfObj(
                    id = id,
                    dict = dict,
                    streamStart = dataStart,
                    streamEnd = trimmedEnd
                )
            } else {
                val dict = latin1.substring(bodyStart, endObjIdx)
                result[id] = PdfObj(id = id, dict = dict, streamStart = null, streamEnd = null)
            }
        }
        return result
    }

    private fun isStreamKeyword(text: String, idx: Int): Boolean {
        val beforeOk = idx == 0 || !text[idx - 1].isLetterOrDigit()
        val afterIdx = idx + "stream".length
        val afterOk = afterIdx < text.length && (text[afterIdx] == '\n' || text[afterIdx] == '\r')
        return beforeOk && afterOk
    }

    private fun trimTrailingCrlf(bytes: ByteArray, start: Int, end: Int): Int {
        var e = end
        if (e > start && bytes[e - 1] == '\n'.code.toByte()) e--
        if (e > start && bytes[e - 1] == '\r'.code.toByte()) e--
        return e
    }

    private fun extractContentRefs(pageDict: String): List<Int> {
        val refs = mutableListOf<Int>()
        val arrayMatch = CONTENTS_ARRAY_REGEX.find(pageDict)
        if (arrayMatch != null) {
            for (refMatch in REF_REGEX.findAll(arrayMatch.groupValues[1])) {
                refMatch.groupValues[1].toIntOrNull()?.let(refs::add)
            }
            return refs
        }
        val singleMatch = CONTENTS_SINGLE_REGEX.find(pageDict)
        if (singleMatch != null) {
            singleMatch.groupValues[1].toIntOrNull()?.let(refs::add)
        }
        return refs
    }

    private fun decodeStreamBytes(obj: PdfObj, rawBytes: ByteArray): String? {
        val start = obj.streamStart ?: return null
        val end = obj.streamEnd ?: return null
        if (end <= start || end > rawBytes.size) return null

        val slice = rawBytes.copyOfRange(start, end)
        val decodedBytes = if (obj.dict.contains("FlateDecode")) {
            inflateZlib(slice) ?: return null
        } else {
            slice
        }
        return String(decodedBytes, Charsets.ISO_8859_1)
    }

    private fun inflateZlib(input: ByteArray): ByteArray? {
        return runCatching {
            val inflater = Inflater()
            inflater.setInput(input)
            val out = ByteArrayOutputStream(input.size.coerceAtMost(64 * 1024) * 2)
            val buf = ByteArray(8192)
            var total = 0
            while (!inflater.finished() && total < MAX_DECOMPRESSED_STREAM_BYTES) {
                val count = inflater.inflate(buf)
                if (count == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                }
                out.write(buf, 0, count)
                total += count
            }
            inflater.end()
            out.toByteArray()
        }.getOrNull()
    }

    private fun buildCombinedToUnicodeCMap(objects: Map<Int, PdfObj>, rawBytes: ByteArray): Map<String, String> {
        val map = HashMap<String, String>()
        for (obj in objects.values) {
            if (obj.streamStart == null || obj.streamEnd == null) continue
            val decoded = decodeStreamBytes(obj, rawBytes) ?: continue
            if (!decoded.contains("beginbfchar") && !decoded.contains("beginbfrange")) continue

            for (match in BFCHAR_REGEX.findAll(decoded)) {
                val srcHex = match.groupValues[1].uppercase()
                val dst = decodeHexToUnicode(match.groupValues[2])
                if (dst.isNotEmpty()) map[srcHex] = dst
            }

            for (match in BFRANGE_REGEX.findAll(decoded)) {
                val startHex = match.groupValues[1].uppercase()
                val endHex = match.groupValues[2].uppercase()
                val targetHex = match.groupValues[3].uppercase()
                val startVal = startHex.toIntOrNull(16) ?: continue
                val endVal = endHex.toIntOrNull(16) ?: continue
                val targetStart = targetHex.toIntOrNull(16) ?: continue
                if (endVal - startVal > 512) continue
                val hexLen = startHex.length
                for (code in startVal..endVal) {
                    val key = code.toString(16).uppercase().padStart(hexLen, '0')
                    val unicodeVal = targetStart + (code - startVal)
                    map[key] = String(Character.toChars(unicodeVal))
                }
            }
        }
        return map
    }

    private fun extractTextFromContentStream(stream: String, cMap: Map<String, String>): String {
        val sb = StringBuilder()
        var cursor = 0
        while (cursor < stream.length) {
            val bt = stream.indexOf("BT", cursor)
            if (bt < 0) break
            val et = stream.indexOf("ET", bt + 2)
            if (et < 0) break
            val block = stream.substring(bt + 2, et)
            parseTextBlock(block, cMap, sb)
            sb.append('\n')
            cursor = et + 2
        }
        return sb.toString()
    }

    private fun parseTextBlock(block: String, cMap: Map<String, String>, out: StringBuilder) {
        var i = 0
        while (i < block.length) {
            val ch = block[i]
            when {
                ch == '(' -> {
                    val (literal, nextIdx) = readLiteralString(block, i)
                    val opLookahead = skipWhitespace(block, nextIdx)
                    if (block.startsWith("Tj", opLookahead) ||
                        block.startsWith("'", opLookahead) ||
                        block.startsWith("\"", opLookahead)
                    ) {
                        out.append(literal)
                        if (block.startsWith("'", opLookahead)) out.append('\n')
                    }
                    i = nextIdx
                }

                ch == '<' && i + 1 < block.length && block[i + 1] != '<' -> {
                    val end = block.indexOf('>', i + 1)
                    if (end < 0) break
                    val hex = block.substring(i + 1, end)
                    val opLookahead = skipWhitespace(block, end + 1)
                    if (block.startsWith("Tj", opLookahead) || block.startsWith("'", opLookahead)) {
                        out.append(decodeHexString(hex, cMap))
                        if (block.startsWith("'", opLookahead)) out.append('\n')
                    }
                    i = end + 1
                }

                ch == '[' -> {
                    val (arrayText, nextIdx) = readTextArray(block, i, cMap)
                    val opLookahead = skipWhitespace(block, nextIdx)
                    if (block.startsWith("TJ", opLookahead)) {
                        out.append(arrayText)
                    }
                    i = nextIdx
                }

                ch == 'T' && i + 1 < block.length && (block[i + 1] == 'd' || block[i + 1] == 'D' || block[i + 1] == '*') -> {
                    if (out.isNotEmpty() && out.last() != '\n' && out.last() != ' ') {
                        out.append('\n')
                    }
                    i += 2
                }

                else -> i++
            }
        }
    }

    private fun readTextArray(block: String, startIdx: Int, cMap: Map<String, String>): Pair<String, Int> {
        val sb = StringBuilder()
        var i = startIdx + 1
        while (i < block.length && block[i] != ']') {
            when {
                block[i] == '(' -> {
                    val (s, next) = readLiteralString(block, i)
                    sb.append(s)
                    i = next
                }

                block[i] == '<' -> {
                    val end = block.indexOf('>', i + 1)
                    if (end < 0) return sb.toString() to block.length
                    sb.append(decodeHexString(block.substring(i + 1, end), cMap))
                    i = end + 1
                }

                block[i] == '-' || block[i].isDigit() -> {
                    val numStart = i
                    if (block[i] == '-') i++
                    while (i < block.length && (block[i].isDigit() || block[i] == '.')) i++
                    val num = block.substring(numStart, i).toFloatOrNull() ?: 0f
                    if (num <= -180f && sb.isNotEmpty() && sb.last() != ' ') {
                        sb.append(' ')
                    }
                }

                else -> i++
            }
        }
        return sb.toString() to (i + 1).coerceAtMost(block.length)
    }

    private fun readLiteralString(block: String, startIdx: Int): Pair<String, Int> {
        val sb = StringBuilder()
        var i = startIdx + 1
        var depth = 1
        while (i < block.length && depth > 0) {
            val c = block[i]
            if (c == '\\' && i + 1 < block.length) {
                val next = block[i + 1]
                when (next) {
                    'n' -> { sb.append('\n'); i += 2 }
                    'r' -> { sb.append('\r'); i += 2 }
                    't' -> { sb.append('\t'); i += 2 }
                    'b' -> { sb.append('\b'); i += 2 }
                    'f' -> { sb.append(' '); i += 2 }
                    '\\', '(', ')' -> { sb.append(next); i += 2 }
                    '\r' -> {
                        i += if (i + 2 < block.length && block[i + 2] == '\n') 3 else 2
                    }
                    '\n' -> i += 2
                    in '0'..'7' -> {
                        var octEnd = i + 2
                        while (octEnd < block.length && octEnd < i + 4 && block[octEnd] in '0'..'7') {
                            octEnd++
                        }
                        val code = block.substring(i + 1, octEnd).toIntOrNull(8) ?: 32
                        sb.append(code.toChar())
                        i = octEnd
                    }
                    else -> { sb.append(next); i += 2 }
                }
            } else if (c == '(') {
                depth++
                sb.append(c)
                i++
            } else if (c == ')') {
                depth--
                if (depth > 0) sb.append(c)
                i++
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString() to i
    }

    private fun decodeHexString(rawHex: String, cMap: Map<String, String>): String {
        val clean = rawHex.replace(Regex("\\s+"), "").uppercase()
        if (clean.isEmpty()) return ""
        val padded = if (clean.length % 2 == 1) "${clean}0" else clean

        if (cMap.isNotEmpty() && padded.length % 4 == 0) {
            val mapped = StringBuilder()
            var allOrMostlyMapped = 0
            val count = padded.length / 4
            for (j in 0 until padded.length step 4) {
                val chunk = padded.substring(j, j + 4)
                val replacement = cMap[chunk]
                if (replacement != null) {
                    mapped.append(replacement)
                    allOrMostlyMapped++
                }
            }
            if (allOrMostlyMapped > 0 && allOrMostlyMapped >= count / 2) {
                return mapped.toString()
            }
        }

        return decodeHexToUnicode(padded)
    }

    private fun decodeHexToUnicode(rawHex: String): String {
        val clean = rawHex.replace(Regex("\\s+"), "")
        if (clean.isEmpty()) return ""
        val padded = if (clean.length % 2 == 1) "${clean}0" else clean
        val bytes = ByteArray(padded.length / 2) { idx ->
            padded.substring(idx * 2, idx * 2 + 2).toIntOrNull(16)?.toByte() ?: 0
        }
        return if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            String(bytes, 2, bytes.size - 2, Charset.forName("UTF-16BE"))
        } else if (bytes.size >= 2 && bytes.size % 2 == 0 && bytes[0] == 0.toByte()) {
            String(bytes, Charset.forName("UTF-16BE"))
        } else {
            String(bytes, Charsets.ISO_8859_1)
        }
    }

    private fun skipWhitespace(s: String, start: Int): Int {
        var i = start
        while (i < s.length && s[i].isWhitespace()) i++
        return i
    }

    private fun normalizeText(raw: String): String {
        return raw
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace(Regex("""[ \t]+"""), " ")
            .replace(Regex("""\n{3,}"""), "\n\n")
            .lines()
            .joinToString("\n") { it.trim() }
            .trim()
    }

    companion object {
        private const val MAX_IN_MEMORY_PDF_BYTES = 24 * 1024 * 1024
        private const val MAX_DECOMPRESSED_STREAM_BYTES = 4 * 1024 * 1024

        private val OBJ_HEADER_REGEX = Regex("""(\d+)\s+\d+\s+obj\b""")
        private val PAGE_TYPE_REGEX = Regex("""/Type\s*/Page\b""")
        private val PAGES_TYPE_REGEX = Regex("""/Type\s*/Pages\b""")
        private val CONTENTS_ARRAY_REGEX = Regex("""/Contents\s*\[([^\]]+)]""")
        private val CONTENTS_SINGLE_REGEX = Regex("""/Contents\s+(\d+)\s+\d+\s+R""")
        private val REF_REGEX = Regex("""(\d+)\s+\d+\s+R""")
        private val BFCHAR_REGEX = Regex("""<([0-9A-Fa-f]+)>\s*<([0-9A-Fa-f]+)>""")
        private val BFRANGE_REGEX = Regex("""<([0-9A-Fa-f]+)>\s*<([0-9A-Fa-f]+)>\s*<([0-9A-Fa-f]+)>""")
        private val ENCRYPT_REGEX = Regex("""/Encrypt\s+\d+\s+\d+\s+R|/Encrypt\s*<<""")
    }
}
