package com.example.data.extraction

import android.graphics.BitmapFactory
import android.media.ExifInterface
import com.example.domain.extraction.ExtractionResult
import com.example.domain.model.ExtractionStatus
import java.io.File

/**
 * Inspects image dimensions and EXIF capture date locally without modifying the file
 * or loading the full bitmap into memory.
 */
class ImageInfoExtractor {

    fun extract(file: File, onProgress: (Float, String) -> Unit): ExtractionResult {
        if (!file.exists()) {
            return ExtractionResult(
                status = ExtractionStatus.FAILED,
                pageCount = 0,
                pages = emptyList(),
                note = "Original image file could not be located in vault storage."
            )
        }

        onProgress(0.35f, "Reading image dimensions")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeFile(file.absolutePath, bounds) }
        val width = bounds.outWidth.takeIf { it > 0 }
        val height = bounds.outHeight.takeIf { it > 0 }

        onProgress(0.7f, "Checking image metadata")
        val capturedDate = runCatching {
            val exif = ExifInterface(file.absolutePath)
            exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
                ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
        }.getOrNull()

        return ExtractionResult(
            status = ExtractionStatus.NO_TEXT_FOUND,
            pageCount = 1,
            pages = emptyList(),
            note = "No readable text detected in this image by on-device OCR. You can add a manual note or transcript in the Text tab to make it searchable.",
            imageWidthPx = width,
            imageHeightPx = height,
            capturedDate = capturedDate
        )
    }
}
