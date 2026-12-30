package com.example.domain.extraction

import com.example.domain.model.DocumentMetadata
import com.example.domain.model.ExtractionStatus
import com.example.domain.model.PageExtractionMethod
import com.example.domain.model.PageOcrStatus
import com.example.domain.model.WatermarkStatus
import java.io.File

/**
 * Extensible script identifier for multi-language OCR backends.
 * Bundled ML Kit currently provides offline Latin (English) recognition.
 * A Gujarati engine (e.g., Tesseract guj.traineddata or a dedicated script model)
 * can be plugged into OcrEngine later without modifying workers or database schemas.
 */
enum class OcrScript(val label: String) {
    LATIN("English / Latin"),
    GUJARATI("Gujarati (future plugin)")
}

data class ExtractedPage(
    val pageNumber: Int,
    val text: String,
    val widthPx: Int? = null,
    val heightPx: Int? = null,
    val extractionMethod: PageExtractionMethod = PageExtractionMethod.NATIVE_PDF,
    val ocrStatus: PageOcrStatus = PageOcrStatus.COMPLETED,
    val ocrConfidence: Float? = null,
    val watermarkStatus: WatermarkStatus = WatermarkStatus.NONE,
    val detectedWatermarkText: String? = null,
    val processingError: String? = null
)

data class ExtractionResult(
    val status: ExtractionStatus,
    val pageCount: Int,
    val pages: List<ExtractedPage>,
    val note: String? = null,
    val imageWidthPx: Int? = null,
    val imageHeightPx: Int? = null,
    val capturedDate: String? = null,
    val nativePagesCount: Int = 0,
    val ocrPagesCount: Int = 0,
    val failedPagesCount: Int = 0,
    val watermarksRemovedCount: Int = 0
)

interface DocumentTextExtractor {
    suspend fun extract(
        file: File,
        mimeType: String,
        resumeFromPage: Int = 0,
        enhancedHandwriting: Boolean = false,
        onPageCheckpoint: suspend (page: ExtractedPage, totalPages: Int) -> Unit = { _, _ -> },
        onProgress: (Float, String) -> Unit
    ): ExtractionResult
}

/**
 * Pluggable boundary for offline OCR engines (bundled ML Kit on-device OCR for Latin today;
 * extensible for Gujarati or Tesseract-backed engines in the future).
 */
interface OcrEngine {
    val isAvailable: Boolean
    val engineName: String
    val supportedScripts: Set<OcrScript>
        get() = setOf(OcrScript.LATIN)

    suspend fun recognizeText(
        file: File,
        mimeType: String,
        onProgress: (Float, String) -> Unit = { _, _ -> }
    ): List<ExtractedPage>

    suspend fun recognizeImage(
        file: File,
        enhancedHandwriting: Boolean,
        onProgress: (Float, String) -> Unit = { _, _ -> }
    ): List<ExtractedPage> = recognizeText(file, "image/*", onProgress)

    suspend fun recognizePdfPage(
        file: File,
        pageNumberOneBased: Int
    ): ExtractedPage? = null

    /**
     * Single-session streaming PDF OCR that keeps PdfRenderer open once and emits each page
     * immediately with gentle pacing so large scanned textbooks don't spike native memory.
     * Supports skipping pages that already have sufficient native text via [targetPageNumbers].
     * Returns pair of (totalPdfPages, processedPagesCount).
     */
    suspend fun recognizePdfPagesStreaming(
        file: File,
        resumeFromPage: Int,
        maxPages: Int,
        paceDelayMs: Long,
        targetPageNumbers: Set<Int>? = null,
        onPageRecognized: suspend (page: ExtractedPage, totalPages: Int) -> Unit,
        onProgress: (Float, String) -> Unit
    ): Pair<Int, Int>? = null
}

interface DocumentMetadataAnalyzer {
    fun analyze(
        documentId: String,
        originalFileName: String,
        pages: List<ExtractedPage>,
        imageWidthPx: Int? = null,
        imageHeightPx: Int? = null,
        capturedDate: String? = null
    ): DocumentMetadata
}
