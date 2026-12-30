package com.example.domain.extraction

import com.example.domain.model.DocumentMetadata
import com.example.domain.model.ExtractionStatus
import java.io.File

data class ExtractedPage(
    val pageNumber: Int,
    val text: String,
    val widthPx: Int? = null,
    val heightPx: Int? = null
)

data class ExtractionResult(
    val status: ExtractionStatus,
    val pageCount: Int,
    val pages: List<ExtractedPage>,
    val note: String? = null,
    val imageWidthPx: Int? = null,
    val imageHeightPx: Int? = null,
    val capturedDate: String? = null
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
 * Pluggable boundary for local OCR engines (bundled ML Kit on-device OCR).
 */
interface OcrEngine {
    val isAvailable: Boolean
    val engineName: String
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
     * Returns pair of (totalPdfPages, processedPagesCount).
     */
    suspend fun recognizePdfPagesStreaming(
        file: File,
        resumeFromPage: Int,
        maxPages: Int,
        paceDelayMs: Long,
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
