package com.example.data.extraction

import android.util.Xml
import com.example.domain.extraction.ExtractedPage
import com.example.domain.extraction.ExtractionResult
import com.example.domain.model.ExtractionStatus
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.util.zip.ZipInputStream

/**
 * Pure-Kotlin offline XLSX text extractor using streaming ZipInputStream + XmlPullParser.
 * Extracts each worksheet as a separate searchable page with its sheet name header.
 */
class XlsxTextExtractor {

    fun extract(
        file: File,
        onProgress: (Float, String) -> Unit
    ): ExtractionResult {
        return try {
            if (!file.exists()) {
                return ExtractionResult(
                    status = ExtractionStatus.FAILED,
                    pageCount = 0,
                    pages = emptyList(),
                    note = "Original XLSX file could not be located in vault storage."
                )
            }

            onProgress(0.2f, "Reading spreadsheet structure")
            var sharedStrings = emptyList<String>()
            val sheetNames = mutableListOf<String>()
            val rawSheets = LinkedHashMap<String, ByteArray>()
            var isEncrypted = false

            // Pass 1: gather sharedStrings, workbook sheet names, and worksheet XML bytes (bounded)
            var totalSheetBytes = 0L
            ZipInputStream(FileInputStream(file).buffered(STREAM_BUFFER_BYTES)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = entry.name.lowercase()
                    when {
                        name == "encryptedpackage" || name == "encryptioninfo" -> {
                            isEncrypted = true
                            zip.closeEntry()
                            break
                        }

                        name == "xl/sharedstrings.xml" -> {
                            sharedStrings = parseSharedStrings(zip)
                        }

                        name == "xl/workbook.xml" -> {
                            sheetNames.addAll(parseWorkbookSheetNames(zip))
                        }

                        name.startsWith("xl/worksheets/sheet") && name.endsWith(".xml") -> {
                            if (totalSheetBytes < MAX_TOTAL_SHEET_BYTES && rawSheets.size < MAX_SHEETS) {
                                val bytes = readBounded(zip, MAX_SINGLE_SHEET_BYTES)
                                totalSheetBytes += bytes.size
                                rawSheets[name] = bytes
                            }
                        }
                    }
                    zip.closeEntry()
                }
            }

            if (isEncrypted) {
                return ExtractionResult(
                    status = ExtractionStatus.FAILED,
                    pageCount = 1,
                    pages = emptyList(),
                    note = "This XLSX workbook is password-protected or encrypted and cannot be extracted locally."
                )
            }

            if (rawSheets.isEmpty()) {
                return ExtractionResult(
                    status = ExtractionStatus.FAILED,
                    pageCount = 0,
                    pages = emptyList(),
                    note = "Unreadable or unsupported spreadsheet file (legacy .xls or corrupt archive)."
                )
            }

            val sortedEntries = rawSheets.entries.sortedBy { extractSheetOrder(it.key) }
            val pages = mutableListOf<ExtractedPage>()
            sortedEntries.forEachIndexed { idx, (_, bytes) ->
                val sheetTitle = sheetNames.getOrNull(idx) ?: "Sheet ${idx + 1}"
                onProgress(
                    0.35f + (0.55f * (idx + 1).toFloat() / sortedEntries.size),
                    "Reading sheet ${idx + 1} of ${sortedEntries.size}"
                )
                val body = parseWorksheet(bytes, sharedStrings)
                if (body.isNotBlank()) {
                    pages.add(ExtractedPage(pageNumber = idx + 1, text = "Sheet: $sheetTitle\n$body"))
                }
            }

            if (pages.isEmpty()) {
                ExtractionResult(
                    status = ExtractionStatus.NO_TEXT_FOUND,
                    pageCount = sortedEntries.size,
                    pages = emptyList(),
                    note = "No readable text values found in ${sortedEntries.size} worksheet(s)."
                )
            } else {
                ExtractionResult(
                    status = ExtractionStatus.COMPLETED,
                    pageCount = sortedEntries.size,
                    pages = pages,
                    note = "Extracted text from ${pages.size} of ${sortedEntries.size} worksheet(s)."
                )
            }
        } catch (_: OutOfMemoryError) {
            ExtractionResult(
                status = ExtractionStatus.FAILED,
                pageCount = 0,
                pages = emptyList(),
                note = "Insufficient memory while extracting this large spreadsheet."
            )
        } catch (_: Throwable) {
            ExtractionResult(
                status = ExtractionStatus.FAILED,
                pageCount = 0,
                pages = emptyList(),
                note = "Corrupt or unreadable XLSX workbook. Original file remains safely stored."
            )
        }
    }

    private fun parseSharedStrings(stream: ZipInputStream): List<String> {
        val parser = Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            setInput(stream, "UTF-8")
        }
        val strings = mutableListOf<String>()
        val current = StringBuilder()
        var inSi = false
        var inText = false
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT && strings.size < MAX_SHARED_STRINGS) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "si" -> { inSi = true; current.clear() }
                    "t" -> if (inSi) inText = true
                }
                XmlPullParser.TEXT -> if (inText) current.append(parser.text.orEmpty())
                XmlPullParser.END_TAG -> when (parser.name) {
                    "t" -> inText = false
                    "si" -> {
                        inSi = false
                        strings.add(current.toString())
                    }
                }
            }
            event = parser.next()
        }
        return strings
    }

    private fun parseWorkbookSheetNames(stream: ZipInputStream): List<String> {
        val parser = Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            setInput(stream, "UTF-8")
        }
        val names = mutableListOf<String>()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name == "sheet") {
                val sheetName = parser.getAttributeValue(null, "name")
                if (!sheetName.isNullOrBlank()) names.add(sheetName)
            }
            event = parser.next()
        }
        return names
    }

    private fun parseWorksheet(bytes: ByteArray, sharedStrings: List<String>): String {
        val parser = Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            setInput(ByteArrayInputStream(bytes), "UTF-8")
        }
        val out = StringBuilder()
        val rowValues = mutableListOf<String>()
        val cellText = StringBuilder()
        var cellType: String? = null
        var inValue = false
        var inInlineText = false
        var event = parser.eventType
        var rowsRead = 0

        while (event != XmlPullParser.END_DOCUMENT && rowsRead < MAX_ROWS_PER_SHEET && out.length < MAX_CHARS_PER_SHEET) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "row" -> rowValues.clear()
                    "c" -> {
                        cellType = parser.getAttributeValue(null, "t")
                        cellText.clear()
                    }
                    "v" -> inValue = true
                    "t" -> inInlineText = true
                }

                XmlPullParser.TEXT -> {
                    if (inValue || inInlineText) {
                        cellText.append(parser.text.orEmpty())
                    }
                }

                XmlPullParser.END_TAG -> when (parser.name) {
                    "v" -> inValue = false
                    "t" -> inInlineText = false
                    "c" -> {
                        val raw = cellText.toString().trim()
                        if (raw.isNotEmpty()) {
                            val resolved = when (cellType) {
                                "s" -> raw.toIntOrNull()?.let { sharedStrings.getOrNull(it) } ?: raw
                                "b" -> if (raw == "1") "TRUE" else "FALSE"
                                else -> raw
                            }.trim()
                            if (resolved.isNotEmpty()) rowValues.add(resolved)
                        }
                        cellType = null
                    }
                    "row" -> {
                        if (rowValues.isNotEmpty()) {
                            out.append(rowValues.joinToString(" | ")).append('\n')
                            rowsRead++
                        }
                    }
                }
            }
            event = parser.next()
        }
        return out.toString().trim()
    }

    private fun readBounded(stream: ZipInputStream, maxBytes: Int): ByteArray {
        val buffer = ByteArray(8192)
        val out = ByteArrayOutputStream()
        var total = 0
        while (total < maxBytes) {
            val read = stream.read(buffer, 0, minOf(buffer.size, maxBytes - total))
            if (read <= 0) break
            out.write(buffer, 0, read)
            total += read
        }
        return out.toByteArray()
    }

    private fun extractSheetOrder(path: String): Int =
        Regex("""sheet(\d+)\.xml$""").find(path)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 999

    companion object {
        private const val STREAM_BUFFER_BYTES = 16 * 1024
        private const val MAX_SHEETS = 30
        private const val MAX_SHARED_STRINGS = 100_000
        private const val MAX_ROWS_PER_SHEET = 5_000
        private const val MAX_CHARS_PER_SHEET = 200_000
        private const val MAX_SINGLE_SHEET_BYTES = 4 * 1024 * 1024
        private const val MAX_TOTAL_SHEET_BYTES = 12 * 1024 * 1024
    }
}
