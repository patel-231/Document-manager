package com.example.data.extraction

import com.example.domain.extraction.DocumentTextExtractor
import com.example.domain.extraction.ExtractedPage
import com.example.domain.extraction.ExtractionResult
import com.example.domain.extraction.OcrEngine
import com.example.domain.model.DocumentType
import com.example.domain.model.ExtractionStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext

/**
 * Coordinates safe, offline, checkpointed extraction for:
 * - PDFs (embedded text first, per-page OCR fallback only when a page lacks selectable text)
 * - Images (EXIF-aware on-device ML Kit OCR + metadata)
 * - DOCX & XLSX Office XML archives (streaming ZipInputStream + XmlPullParser)
 */
class LocalDocumentTextExtractor(
    private val pdfExtractor: PdfStreamTextExtractor = PdfStreamTextExtractor(),
    private val imageExtractor: ImageInfoExtractor = ImageInfoExtractor(),
    private val docxExtractor: DocxTextExtractor = DocxTextExtractor(),
    private val xlsxExtractor: XlsxTextExtractor = XlsxTextExtractor(),
    private val ocrEngine: OcrEngine? = null
) : DocumentTextExtractor {

    override suspend fun extract(
        file: File,
        mimeType: String,
        resumeFromPage: Int,
        onPageCheckpoint: suspend (page: ExtractedPage, totalPages: Int) -> Unit,
        onProgress: (Float, String) -> Unit
    ): ExtractionResult = withContext(Dispatchers.IO) {
        try {
            when (DocumentType.fromMime(mimeType)) {
                DocumentType.PDF -> extractPdfIncremental(file, resumeFromPage, onPageCheckpoint, onProgress)

                DocumentType.IMAGE -> {
                    val info = imageExtractor.extract(file, onProgress)
                    if (ocrEngine?.isAvailable == true) {
                        coroutineContext.ensureActive()
                        onProgress(0.55f, "Running ${ocrEngine.engineName} on image")
                        val ocrPages = ocrEngine.recognizeText(file, mimeType, onProgress)
                        if (ocrPages.isNotEmpty()) {
                            ocrPages.forEach { page ->
                                coroutineContext.ensureActive()
                                onPageCheckpoint(page, 1)
                            }
                            return@withContext info.copy(
                                status = ExtractionStatus.COMPLETED,
                                pages = ocrPages,
                                note = "Extracted text from image with ${ocrEngine.engineName}."
                            )
                        }
                    }
                    info
                }

                DocumentType.DOCX -> {
                    val res = docxExtractor.extract(file, onPageCheckpoint, onProgress)
                    res.pages.forEach { page ->
                        coroutineContext.ensureActive()
                        if (page.pageNumber > resumeFromPage) {
                            onPageCheckpoint(page, res.pageCount)
                        }
                    }
                    res
                }

                DocumentType.XLSX -> {
                    val res = xlsxExtractor.extract(file, onProgress)
                    res.pages.forEach { page ->
                        coroutineContext.ensureActive()
                        if (page.pageNumber > resumeFromPage) {
                            onPageCheckpoint(page, res.pageCount)
                        }
                    }
                    res
                }

                DocumentType.OTHER -> ExtractionResult(
                    status = ExtractionStatus.NO_TEXT_FOUND,
                    pageCount = 1,
                    pages = emptyList(),
                    note = "Unsupported file format for automatic text extraction."
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: OutOfMemoryError) {
            ExtractionResult(
                status = ExtractionStatus.FAILED,
                pageCount = 0,
                pages = emptyList(),
                note = "Insufficient device memory while extracting this document. Close other apps and retry."
            )
        } catch (_: Throwable) {
            ExtractionResult(
                status = ExtractionStatus.FAILED,
                pageCount = 0,
                pages = emptyList(),
                note = "Local extraction encountered an unexpected error. Your original file remains intact."
            )
        }
    }

    private suspend fun extractPdfIncremental(
        file: File,
        resumeFromPage: Int,
        onPageCheckpoint: suspend (page: ExtractedPage, totalPages: Int) -> Unit,
        onProgress: (Float, String) -> Unit
    ): ExtractionResult {
        val result = pdfExtractor.extract(file, onProgress)
        if (result.status == ExtractionStatus.FAILED) return result

        val embeddedByPage = result.pages.associateBy { it.pageNumber }
        val totalPages = result.pageCount.coerceAtLeast(1)

        // Emit embedded text checkpoints for pages not yet persisted
        if (result.pages.isNotEmpty()) {
            for (page in result.pages.sortedBy { it.pageNumber }) {
                coroutineContext.ensureActive()
                if (page.pageNumber > resumeFromPage) {
                    onPageCheckpoint(page, totalPages)
                }
            }
            return result
        }

        // No embedded text found → fall back to page-by-page on-device OCR with checkpointing!
        if (ocrEngine?.isAvailable == true) {
            val collected = mutableListOf<ExtractedPage>()
            val pagesToScan = totalPages.coerceAtMost(MAX_INCREMENTAL_OCR_PAGES)
            var usedSinglePageApi = false
            for (pageNum in (resumeFromPage + 1)..pagesToScan) {
                coroutineContext.ensureActive()
                val progress = 0.2f + (0.7f * pageNum.toFloat() / pagesToScan.coerceAtLeast(1))
                onProgress(progress, "OCR page $pageNum of $pagesToScan")

                val singlePage = ocrEngine.recognizePdfPage(file, pageNum)
                if (singlePage != null) {
                    usedSinglePageApi = true
                    collected.add(singlePage)
                    onPageCheckpoint(singlePage, totalPages)
                }
            }

            // Support custom/test OcrEngine implementations that only implement recognizeText(...)
            if (collected.isEmpty() && !usedSinglePageApi && resumeFromPage == 0) {
                val bulk = ocrEngine.recognizeText(file, "application/pdf", onProgress)
                for (page in bulk) {
                    coroutineContext.ensureActive()
                    collected.add(page)
                    onPageCheckpoint(page, totalPages)
                }
            }

            return if (collected.isNotEmpty()) {
                val truncatedNote = if (totalPages > MAX_INCREMENTAL_OCR_PAGES) {
                    " (first $MAX_INCREMENTAL_OCR_PAGES pages scanned for battery safety)"
                } else ""
                ExtractionResult(
                    status = ExtractionStatus.COMPLETED,
                    pageCount = totalPages,
                    pages = collected,
                    note = "Extracted text from ${collected.size} of $totalPages page(s) using ${ocrEngine.engineName}$truncatedNote."
                )
            } else {
                ExtractionResult(
                    status = ExtractionStatus.NO_TEXT_FOUND,
                    pageCount = totalPages,
                    pages = emptyList(),
                    note = "No readable text found in embedded PDF content or via ${ocrEngine.engineName}. You can add a manual transcript in the Text tab."
                )
            }
        }

        return result
    }

    companion object {
        private const val MAX_INCREMENTAL_OCR_PAGES = 40
    }
}
