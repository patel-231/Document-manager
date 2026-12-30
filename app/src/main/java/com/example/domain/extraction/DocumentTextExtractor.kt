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
        onProgress: (Float, String) -> Unit
    ): ExtractionResult
}

/**
 * Future plug-in boundary for local OCR engines (e.g., Tesseract / Gemma vision).
 * Phase 1 ships with no bundled OCR binary; scanned PDFs and images remain honestly flagged.
 */
interface OcrEngine {
    val isAvailable: Boolean
    val engineName: String
    suspend fun recognizeText(
        file: File,
        mimeType: String,
        onProgress: (Float, String) -> Unit = { _, _ -> }
    ): List<ExtractedPage>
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
