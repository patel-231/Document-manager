package com.example.data.extraction

import com.example.domain.extraction.DocumentTextExtractor
import com.example.domain.extraction.ExtractedPage
import com.example.domain.extraction.ExtractionResult
import com.example.domain.extraction.OcrEngine
import com.example.domain.extraction.WatermarkAndQualityDetector
import com.example.domain.model.DocumentType
import com.example.domain.model.ExtractionStatus
import com.example.domain.model.PageExtractionMethod
import com.example.domain.model.PageOcrStatus
import com.example.domain.model.WatermarkStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext

/**
 * Coordinates safe, offline, low-memory, HYBRID extraction:
 *
 * For PDFs (including 70+ page CamScanner PDFs & mixed digital/scanned PDFs):
 * 1. Fast streaming RandomAccessFile pass evaluates EVERY page's native text layer
 *    using WatermarkAndQualityDetector.
 * 2. Pages with meaningful selectable text are saved immediately as NATIVE_PDF (OCR skipped).
 * 3. Pages that are blank, image-only, OR contain ONLY scanner watermarks (like
 *    "Scanned by CamScanner") are queued into targetPageNumbers for single-session offline OCR.
 * 4. Native captions & OCR results are merged and deduplicated cleanly, confirmed scanner
 *    watermarks are stripped from searchable text, and per-page OCR confidence, method,
 *    watermark status, and error details are persisted after every single page.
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
                DocumentType.PDF -> extractPdfHybrid(file, resumeFromPage, onPageCheckpoint, onProgress)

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
                                ocrPagesCount = ocrPages.size,
                                watermarksRemovedCount = ocrPages.count { it.watermarkStatus == WatermarkStatus.CONFIRMED_REMOVED },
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
                    val mapped = res.pages.map {
                        it.copy(
                            extractionMethod = PageExtractionMethod.OFFICE_XML,
                            ocrStatus = PageOcrStatus.SKIPPED
                        )
                    }
                    mapped.forEach { page ->
                        coroutineContext.ensureActive()
                        if (page.pageNumber > resumeFromPage) {
                            onPageCheckpoint(page, res.pageCount)
                        }
                    }
                    res.copy(pages = mapped, nativePagesCount = mapped.size)
                }

                DocumentType.XLSX -> {
                    val res = xlsxExtractor.extract(file, onProgress)
                    val mapped = res.pages.map {
                        it.copy(
                            extractionMethod = PageExtractionMethod.OFFICE_XML,
                            ocrStatus = PageOcrStatus.SKIPPED
                        )
                    }
                    mapped.forEach { page ->
                        coroutineContext.ensureActive()
                        if (page.pageNumber > resumeFromPage) {
                            onPageCheckpoint(page, res.pageCount)
                        }
                    }
                    res.copy(pages = mapped, nativePagesCount = mapped.size)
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

    private suspend fun extractPdfHybrid(
        file: File,
        resumeFromPage: Int,
        onPageCheckpoint: suspend (page: ExtractedPage, totalPages: Int) -> Unit,
        onProgress: (Float, String) -> Unit
    ): ExtractionResult {
        val nativeSufficientPages = HashSet<Int>()
        val nativeWeakProbes = HashMap<Int, WatermarkAndQualityDetector.NativeEvaluation>()
        val samplePages = mutableListOf<ExtractedPage>()
        var nativeSavedCount = 0
        var ocrSavedCount = 0
        var failedCount = 0
        var watermarksCleaned = 0
        var estimatedTotalPages = 1

        // Pass 1: Fast streaming native PDF inspection per page.
        // Crucially, WATERMARK_ONLY pages (like "Scanned by CamScanner") are NOT accepted as done!
        val embeddedResult = pdfExtractor.extractStreaming(
            file = file,
            resumeFromPage = resumeFromPage,
            onPageCheckpoint = { rawPage, totalPages ->
                coroutineContext.ensureActive()
                estimatedTotalPages = maxOf(estimatedTotalPages, totalPages)
                val eval = WatermarkAndQualityDetector.evaluateNativePageText(rawPage.text)
                if (eval.verdict == WatermarkAndQualityDetector.NativeTextVerdict.SUFFICIENT_NATIVE) {
                    nativeSufficientPages.add(rawPage.pageNumber)
                    val wmRemoved = eval.strippedWatermarkLines.isNotEmpty()
                    if (wmRemoved) watermarksCleaned++
                    val cleanPage = rawPage.copy(
                        text = eval.cleanedRemainingText,
                        extractionMethod = PageExtractionMethod.NATIVE_PDF,
                        ocrStatus = PageOcrStatus.SKIPPED,
                        watermarkStatus = if (wmRemoved) WatermarkStatus.CONFIRMED_REMOVED else WatermarkStatus.NONE,
                        detectedWatermarkText = eval.strippedWatermarkLines.joinToString(" · ").ifBlank { null }
                    )
                    onPageCheckpoint(cleanPage, totalPages)
                    nativeSavedCount++
                    if (samplePages.size < 5) samplePages.add(cleanPage)
                } else {
                    // Store only tiny non-watermark text/watermark info for merge after OCR!
                    nativeWeakProbes[rawPage.pageNumber] = eval
                }
            },
            onProgress = { p, msg ->
                onProgress(p * 0.18f, msg)
            },
            paceDelayMs = PDF_EMBEDDED_PACE_MS
        )

        if (embeddedResult.status == ExtractionStatus.FAILED) return embeddedResult

        val totalPages = maxOf(
            embeddedResult.pageCount,
            estimatedTotalPages,
            nativeSufficientPages.maxOrNull() ?: 0,
            nativeWeakProbes.keys.maxOrNull() ?: 0,
            1
        )

        // Build exact list of EVERY page missing meaningful native text (blank, image-only, or CamScanner watermark-only!)
        val pagesNeedingOcr = ((resumeFromPage + 1)..totalPages)
            .filter { it !in nativeSufficientPages }
            .toSet()

        // Pass 2: Hybrid single-session OCR strictly for scanned / watermark-only pages
        if (pagesNeedingOcr.isNotEmpty() && ocrEngine?.isAvailable == true) {
            val streamingOutcome = ocrEngine.recognizePdfPagesStreaming(
                file = file,
                resumeFromPage = resumeFromPage,
                maxPages = MAX_STREAMING_OCR_PAGES,
                paceDelayMs = PDF_OCR_PACE_MS,
                targetPageNumbers = pagesNeedingOcr,
                onPageRecognized = { ocrPage, pdfTotal ->
                    coroutineContext.ensureActive()
                    val effectiveTotal = maxOf(totalPages, pdfTotal)
                    val weakProbe = nativeWeakProbes[ocrPage.pageNumber]

                    val mergedText = if (weakProbe != null && weakProbe.cleanedRemainingText.isNotBlank() && ocrPage.text.isNotBlank()) {
                        WatermarkAndQualityDetector.mergeAndDeduplicate(weakProbe.cleanedRemainingText, ocrPage.text)
                    } else if (ocrPage.text.isNotBlank()) {
                        ocrPage.text
                    } else {
                        weakProbe?.cleanedRemainingText.orEmpty()
                    }

                    val combinedWatermarks = buildList {
                        weakProbe?.strippedWatermarkLines?.let(::addAll)
                        ocrPage.detectedWatermarkText
                            ?.split(" · ")
                            ?.map { it.trim() }
                            ?.filter { it.isNotBlank() }
                            ?.let(::addAll)
                    }.distinct()

                    val method = when {
                        weakProbe != null && weakProbe.cleanedRemainingText.isNotBlank() && ocrPage.text.isNotBlank() ->
                            PageExtractionMethod.HYBRID
                        else -> PageExtractionMethod.OCR
                    }

                    val wmStatus = if (combinedWatermarks.isNotEmpty()) {
                        watermarksCleaned++
                        WatermarkStatus.CONFIRMED_REMOVED
                    } else {
                        ocrPage.watermarkStatus
                    }

                    val finalPage = ocrPage.copy(
                        text = mergedText,
                        extractionMethod = method,
                        watermarkStatus = wmStatus,
                        detectedWatermarkText = combinedWatermarks.joinToString(" · ").ifBlank { null }
                    )

                    onPageCheckpoint(finalPage, effectiveTotal)

                    if (finalPage.ocrStatus == PageOcrStatus.FAILED || finalPage.text.isBlank()) {
                        failedCount++
                    } else {
                        ocrSavedCount++
                        if (samplePages.size < 5) samplePages.add(finalPage)
                    }
                },
                onProgress = onProgress
            )

            // Fallback for custom/test OcrEngine implementations that only implement recognizeText(...)
            if (streamingOutcome == null && resumeFromPage == 0) {
                val bulk = ocrEngine.recognizeText(file, "application/pdf", onProgress)
                for (ocrPage in bulk) {
                    coroutineContext.ensureActive()
                    if (ocrPage.pageNumber in nativeSufficientPages) continue
                    val eval = WatermarkAndQualityDetector.evaluateNativePageText(ocrPage.text)
                    val finalPage = ocrPage.copy(
                        text = eval.cleanedRemainingText,
                        extractionMethod = PageExtractionMethod.OCR,
                        ocrStatus = if (eval.cleanedRemainingText.isBlank()) PageOcrStatus.FAILED else PageOcrStatus.COMPLETED,
                        watermarkStatus = if (eval.strippedWatermarkLines.isNotEmpty()) {
                            watermarksCleaned++
                            WatermarkStatus.CONFIRMED_REMOVED
                        } else WatermarkStatus.NONE,
                        detectedWatermarkText = eval.strippedWatermarkLines.joinToString(" · ").ifBlank { null }
                    )
                    onPageCheckpoint(finalPage, totalPages)
                    if (finalPage.text.isNotBlank()) {
                        ocrSavedCount++
                        if (samplePages.size < 5) samplePages.add(finalPage)
                    }
                }
            }
        } else if (pagesNeedingOcr.isNotEmpty()) {
            // No OCR engine available: persist weak/watermark-only info cleanly
            for (pageNum in pagesNeedingOcr) {
                val weak = nativeWeakProbes[pageNum] ?: continue
                if (weak.cleanedRemainingText.isNotBlank() || weak.strippedWatermarkLines.isNotEmpty()) {
                    onPageCheckpoint(
                        ExtractedPage(
                            pageNumber = pageNum,
                            text = weak.cleanedRemainingText,
                            extractionMethod = PageExtractionMethod.NATIVE_PDF,
                            ocrStatus = PageOcrStatus.FAILED,
                            watermarkStatus = if (weak.strippedWatermarkLines.isNotEmpty()) WatermarkStatus.CONFIRMED_REMOVED else WatermarkStatus.NONE,
                            detectedWatermarkText = weak.strippedWatermarkLines.joinToString(" · ").ifBlank { null },
                            processingError = "Scanned page requires offline OCR."
                        ),
                        totalPages
                    )
                    failedCount++
                }
            }
        }

        val totalIndexed = nativeSavedCount + ocrSavedCount
        val note = buildString {
            if (ocrSavedCount > 0 && nativeSavedCount > 0) {
                append("Hybrid extraction: $ocrSavedCount OCR page(s), $nativeSavedCount native text page(s)")
            } else if (ocrSavedCount > 0) {
                append("Extracted text from $ocrSavedCount scanned page(s) using offline OCR")
            } else if (nativeSavedCount > 0) {
                append("Extracted native text from $nativeSavedCount of $totalPages page(s)")
            } else {
                append("No readable text found in embedded content or scanned images")
            }
            if (watermarksCleaned > 0) {
                append(" · $watermarksCleaned watermark(s) cleaned")
            }
            if (failedCount > 0) {
                append(" · $failedCount page(s) could not be read")
            }
            if (totalPages > MAX_STREAMING_OCR_PAGES) {
                append(" (first $MAX_STREAMING_OCR_PAGES pages processed per safe session)")
            }
            append(".")
        }

        val finalStatus = when {
            totalIndexed > 0 -> ExtractionStatus.COMPLETED
            failedCount > 0 -> ExtractionStatus.NO_TEXT_FOUND
            else -> ExtractionStatus.NO_TEXT_FOUND
        }

        return ExtractionResult(
            status = finalStatus,
            pageCount = totalPages,
            pages = samplePages,
            note = note,
            nativePagesCount = nativeSavedCount,
            ocrPagesCount = ocrSavedCount,
            failedPagesCount = failedCount,
            watermarksRemovedCount = watermarksCleaned
        )
    }

    companion object {
        private const val PDF_EMBEDDED_PACE_MS = 18L
        private const val PDF_OCR_PACE_MS = 180L
        private const val MAX_STREAMING_OCR_PAGES = 500
    }
}
