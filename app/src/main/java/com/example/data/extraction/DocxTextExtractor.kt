package com.example.data.extraction

import android.util.Xml
import com.example.domain.extraction.ExtractedPage
import com.example.domain.extraction.ExtractionResult
import com.example.domain.model.ExtractionStatus
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FileInputStream
import java.util.zip.ZipInputStream

/**
 * Pure-Kotlin offline DOCX text extractor using streaming ZipInputStream + XmlPullParser.
 * Never loads the full decompressed document into memory at once and never modifies the original.
 */
class DocxTextExtractor {

    fun extract(
        file: File,
        onPageCheckpoint: suspend (page: ExtractedPage, totalPages: Int) -> Unit,
        onProgress: (Float, String) -> Unit
    ): ExtractionResult {
        return try {
            if (!file.exists()) {
                return ExtractionResult(
                    status = ExtractionStatus.FAILED,
                    pageCount = 0,
                    pages = emptyList(),
                    note = "Original DOCX file could not be located in vault storage."
                )
            }

            onProgress(0.2f, "Reading Word document structure")
            val pages = mutableListOf<ExtractedPage>()
            var foundDocumentXml = false
            var isEncrypted = false

            ZipInputStream(FileInputStream(file).buffered(STREAM_BUFFER_BYTES)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = entry.name.lowercase()
                    if (name == "encryptedpackage" || name == "encryptioninfo") {
                        isEncrypted = true
                        zip.closeEntry()
                        break
                    }
                    if (name == "word/document.xml") {
                        foundDocumentXml = true
                        val extractedChunks = parseDocumentXml(zip)
                        extractedChunks.forEachIndexed { idx, text ->
                            if (text.isNotBlank()) {
                                pages.add(ExtractedPage(pageNumber = idx + 1, text = text))
                            }
                        }
                        zip.closeEntry()
                        break
                    }
                    zip.closeEntry()
                }
            }

            if (isEncrypted) {
                return ExtractionResult(
                    status = ExtractionStatus.FAILED,
                    pageCount = 1,
                    pages = emptyList(),
                    note = "This DOCX file is password-protected or encrypted and cannot be extracted locally."
                )
            }

            if (!foundDocumentXml) {
                return ExtractionResult(
                    status = ExtractionStatus.FAILED,
                    pageCount = 0,
                    pages = emptyList(),
                    note = "Unreadable or unsupported Word file (legacy .doc or corrupt archive)."
                )
            }

            if (pages.isEmpty()) {
                ExtractionResult(
                    status = ExtractionStatus.NO_TEXT_FOUND,
                    pageCount = 1,
                    pages = emptyList(),
                    note = "No readable text found inside this DOCX file."
                )
            } else {
                ExtractionResult(
                    status = ExtractionStatus.COMPLETED,
                    pageCount = pages.size,
                    pages = pages,
                    note = "Extracted text from ${pages.size} section(s) in DOCX."
                )
            }
        } catch (_: OutOfMemoryError) {
            ExtractionResult(
                status = ExtractionStatus.FAILED,
                pageCount = 0,
                pages = emptyList(),
                note = "Insufficient memory while extracting this large DOCX file."
            )
        } catch (_: Throwable) {
            ExtractionResult(
                status = ExtractionStatus.FAILED,
                pageCount = 0,
                pages = emptyList(),
                note = "Corrupt or unreadable DOCX archive. Original file remains safely stored."
            )
        }
    }

    private fun parseDocumentXml(stream: ZipInputStream): List<String> {
        val parser = Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            setInput(stream, "UTF-8")
        }

        val sections = mutableListOf<String>()
        val current = StringBuilder()
        var inTextTag = false
        var event = parser.eventType
        var charCount = 0

        while (event != XmlPullParser.END_DOCUMENT && charCount < MAX_EXTRACTED_CHARS) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (parser.name) {
                        "w:t", "t" -> inTextTag = true
                        "w:tab", "tab" -> current.append('\t')
                        "w:br", "br" -> current.append('\n')
                        "w:lastRenderedPageBreak", "lastRenderedPageBreak" -> {
                            val section = normalize(current.toString())
                            if (section.isNotBlank()) {
                                sections.add(section)
                                current.clear()
                            }
                        }
                    }
                }

                XmlPullParser.TEXT -> {
                    if (inTextTag) {
                        val txt = parser.text.orEmpty()
                        current.append(txt)
                        charCount += txt.length
                    }
                }

                XmlPullParser.END_TAG -> {
                    when (parser.name) {
                        "w:t", "t" -> inTextTag = false
                        "w:p", "p" -> {
                            if (current.isNotEmpty() && current.last() != '\n') {
                                current.append('\n')
                            }
                            // Also split very long Word documents cleanly every ~4000 chars so FTS snippets stay crisp
                            if (current.length >= SECTION_SPLIT_CHARS) {
                                val section = normalize(current.toString())
                                if (section.isNotBlank()) {
                                    sections.add(section)
                                    current.clear()
                                }
                            }
                        }
                    }
                }
            }
            event = parser.next()
        }

        val tail = normalize(current.toString())
        if (tail.isNotBlank()) sections.add(tail)
        return sections
    }

    private fun normalize(raw: String): String = raw
        .replace("\r\n", "\n")
        .replace(Regex("[ \\t]+"), " ")
        .replace(Regex("\\n{3,}"), "\n\n")
        .lines()
        .joinToString("\n") { it.trim() }
        .trim()

    companion object {
        private const val STREAM_BUFFER_BYTES = 16 * 1024
        private const val SECTION_SPLIT_CHARS = 4_000
        private const val MAX_EXTRACTED_CHARS = 2_000_000
    }
}
