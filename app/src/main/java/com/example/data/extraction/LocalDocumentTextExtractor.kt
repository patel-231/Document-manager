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
 * Coordinates safe, offline, low-memory, checkpointed extraction for:
 * - Large PDFs (streaming RandomAccessFile embedded text first, then single-session paced OCR)
 * - Images (multi-pass EXIF-aware shadow-removed & ruled-line-suppressed on-device OCR)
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
        enhancedHandwriting: Boolean,
        onPageCheckpoint: suspend (page: ExtractedPage, totalPages: Int) -> Unit,
        onProgress: (Float, String) -> Unit
    ): ExtractionResult = withContext(Dispatchers.IO) {
        try {
            when (DocumentType.fromMime(mimeType)) {
                DocumentType.PDF -> extractPdfStreaming(file, resumeFromPage, onPageCheckpoint, onProgress)

                DocumentType.IMAGE -> {
                    val info = imageExtractor.extract(file, onProgress)
                    if (ocrEngine?.isAvailable == true) {
                        coroutineContext.ensureActive()
                        val modeLabel = if (enhancedHandwriting) "Enhanced handwriting OCR" else ocrEngine.engineName
                        onProgress(0.35f, "Running $modeLabel on image")
                        val ocrPages = ocrEngine.recognizeImage(
                            file = file,
                            enhancedHandwriting = enhancedHandwriting,
                            onProgress = onProgress
                        )
                        if (ocrPages.isNotEmpty()) {
                            ocrPages.forEach { page ->
                                coroutineContext.ensureActive()
                                onPageCheckpoint(page, 1)
                            }
                            return@withContext info.copy(
                                status = ExtractionStatus.COMPLETED,
                                pages = ocrPages,
                                note = if (enhancedHandwriting) {
                                    "Scanned with multi-pass handwriting mode (shadow removal + notebook line suppression). Review & edit any uncertain words in the Text tab."
                                } else {
                                    "Extracted text from image with multi-pass ${ocrEngine.engineName}. For notebook handwriting, tap 'Handwriting scan' to suppress lined paper."
                                }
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
            System.gc()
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

    private suspend fun extractPdfStreaming(
        file: File,
        resumeFromPage: Int,
        onPageCheckpoint: suspend (page: ExtractedPage, totalPages: Int) -> Unit,
        onProgress: (Float, String) -> Unit
    ): ExtractionResult {
        // Step 1: Streaming, low-memory embedded text extraction with per-page checkpoints
        val embeddedResult = pdfExtractor.extractStreaming(
            file = file,
            resumeFromPage = resumeFromPage,
            onPageCheckpoint = onPageCheckpoint,
            onProgress = onProgress,
            paceDelayMs = PDF_EMBEDDED_PACE_MS
        )

        if (embeddedResult.status == ExtractionStatus.FAILED) return embeddedResult
        if (embeddedResult.status == ExtractionStatus.COMPLETED || embeddedResult.pages.isNotEmpty()) {
            return embeddedResult
        }

        // Step 2: Scanned/image-only PDF -> single-session, gently paced OCR (never re-opens PdfRenderer per page!)
        val totalPages = embeddedResult.pageCount.coerceAtLeast(1)
        if (ocrEngine?.isAvailable == true) {
            val samplePages = mutableListOf<ExtractedPage>()
            val streamingOutcome = ocrEngine.recognizePdfPagesStreaming(
                file = file,
                resumeFromPage = resumeFromPage,
                maxPages = MAX_STREAMING_OCR_PAGES,
                paceDelayMs = PDF_OCR_PACE_MS,
                onPageRecognized = { page, pdfTotal ->
                    coroutineContext.ensureActive()
                    onPageCheckpoint(page, pdfTotal)
                    if (samplePages.size < 5) {
                        samplePages.add(page)
                    }
                },
                onProgress = onProgress
            )

            if (streamingOutcome != null) {
                val (pdfTotal, recognizedCount) = streamingOutcome
                val effectiveTotal = maxOf(pdfTotal, totalPages)
                return if (recognizedCount > 0) {
                    val capNote = if (effectiveTotal > MAX_STREAMING_OCR_PAGES) {
                        " (first $MAX_STREAMING_OCR_PAGES pages processed per safe session)"
                    } else ""
                    ExtractionResult(
                        status = ExtractionStatus.COMPLETED,
                        pageCount = effectiveTotal,
                        pages = samplePages,
                        note = "Extracted text from $recognizedCount of $effectiveTotal page(s) using paced ${ocrEngine.engineName}$capNote."
                    )
                } else {
                    ExtractionResult(
                        status = ExtractionStatus.NO_TEXT_FOUND,
                        pageCount = effectiveTotal,
                        pages = emptyList(),
                        note = "No readable text found in embedded PDF content or via ${ocrEngine.engineName}. You can add a manual transcript in the Text tab."
                    )
                }
            }

            // Fallback for custom/test OcrEngine implementations that only implement recognizeText(...)
            val collected = mutableListOf<ExtractedPage>()
            if (resumeFromPage == 0) {
                val bulk = ocrEngine.recognizeText(file, "application/pdf", onProgress)
                for (page in bulk) {
                    coroutineContext.ensureActive()
                    collected.add(page)
                    onPageCheckpoint(page, totalPages)
                }
            }

            return if (collected.isNotEmpty()) {
                ExtractionResult(
                    status = ExtractionStatus.COMPLETED,
                    pageCount = totalPages,
                    pages = collected,
                    note = "Extracted text from ${collected.size} of $totalPages page(s) using ${ocrEngine.engineName}."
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

        return embeddedResult
    }

    companion object {
        private const val PDF_EMBEDDED_PACE_MS = 25L
        private const val PDF_OCR_PACE_MS = 220L
        private const val MAX_STREAMING_OCR_PAGES = 500
    }
}
