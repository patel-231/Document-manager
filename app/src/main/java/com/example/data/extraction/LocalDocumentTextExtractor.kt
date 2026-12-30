package com.example.data.extraction

import com.example.domain.extraction.DocumentTextExtractor
import com.example.domain.extraction.ExtractionResult
import com.example.domain.extraction.OcrEngine
import com.example.domain.model.ExtractionStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class LocalDocumentTextExtractor(
    private val pdfExtractor: PdfStreamTextExtractor = PdfStreamTextExtractor(),
    private val imageExtractor: ImageInfoExtractor = ImageInfoExtractor(),
    private val ocrEngine: OcrEngine? = null
) : DocumentTextExtractor {

    override suspend fun extract(
        file: File,
        mimeType: String,
        onProgress: (Float, String) -> Unit
    ): ExtractionResult = withContext(Dispatchers.IO) {
        when {
            mimeType.equals("application/pdf", ignoreCase = true) -> {
                val result = pdfExtractor.extract(file, onProgress)
                if (result.status == ExtractionStatus.NO_TEXT_FOUND && ocrEngine?.isAvailable == true) {
                    onProgress(0.55f, "Running ${ocrEngine.engineName} on PDF pages")
                    val ocrPages = ocrEngine.recognizeText(file, mimeType, onProgress)
                    if (ocrPages.isNotEmpty()) {
                        return@withContext result.copy(
                            status = ExtractionStatus.COMPLETED,
                            pages = ocrPages,
                            note = "Extracted text from ${ocrPages.size} of ${result.pageCount} page(s) using ${ocrEngine.engineName}."
                        )
                    } else {
                        return@withContext result.copy(
                            note = "No readable text found in embedded PDF content or via ${ocrEngine.engineName}. You can add a manual transcript in the Text tab."
                        )
                    }
                }
                result
            }

            mimeType.startsWith("image/", ignoreCase = true) -> {
                val info = imageExtractor.extract(file, onProgress)
                if (ocrEngine?.isAvailable == true) {
                    onProgress(0.55f, "Running ${ocrEngine.engineName} on image")
                    val ocrPages = ocrEngine.recognizeText(file, mimeType, onProgress)
                    if (ocrPages.isNotEmpty()) {
                        return@withContext info.copy(
                            status = ExtractionStatus.COMPLETED,
                            pages = ocrPages,
                            note = "Extracted text from image with ${ocrEngine.engineName}."
                        )
                    }
                }
                info
            }

            else -> ExtractionResult(
                status = ExtractionStatus.NO_TEXT_FOUND,
                pageCount = 1,
                pages = emptyList(),
                note = "Unsupported file format for automatic text extraction."
            )
        }
    }
}
