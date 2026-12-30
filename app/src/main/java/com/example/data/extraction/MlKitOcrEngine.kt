package com.example.data.extraction

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.os.ParcelFileDescriptor
import com.example.domain.extraction.ExtractedPage
import com.example.domain.extraction.OcrEngine
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 100% offline, on-device OCR powered by bundled Google ML Kit Latin Text Recognition.
 * Requires zero network access, zero API keys, and zero external permissions.
 *
 * Supports:
 * - Images (JPEG, PNG, WebP, HEIC) with EXIF orientation awareness and safe downsampling
 * - Scanned / image-only PDFs rendered page-by-page via Android PdfRenderer
 *
 * Never modifies original files and never writes recognized text to logs.
 */
class MlKitOcrEngine : OcrEngine {

    override val isAvailable: Boolean = true
    override val engineName: String = "On-device OCR"

    private val recognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    override suspend fun recognizeText(
        file: File,
        mimeType: String,
        onProgress: (Float, String) -> Unit
    ): List<ExtractedPage> = withContext(Dispatchers.IO) {
        if (!file.exists()) return@withContext emptyList()
        when {
            mimeType.startsWith("image/", ignoreCase = true) -> recognizeImage(file, onProgress)
            mimeType.equals("application/pdf", ignoreCase = true) -> recognizePdfPages(file, onProgress)
            else -> emptyList()
        }
    }

    private suspend fun recognizeImage(
        file: File,
        onProgress: (Float, String) -> Unit
    ): List<ExtractedPage> {
        onProgress(0.6f, "Recognizing text in image")
        val rotationDegrees = readExifRotationDegrees(file)
        val bitmap = decodeSampledBitmap(file, MAX_IMAGE_DIMENSION_PX) ?: return emptyList()
        return try {
            val image = InputImage.fromBitmap(bitmap, rotationDegrees)
            val visionText = processInputImage(image)
            val formatted = formatVisionText(visionText)
            if (formatted.isBlank()) {
                emptyList()
            } else {
                listOf(
                    ExtractedPage(
                        pageNumber = 1,
                        text = formatted,
                        widthPx = if (rotationDegrees == 90 || rotationDegrees == 270) bitmap.height else bitmap.width,
                        heightPx = if (rotationDegrees == 90 || rotationDegrees == 270) bitmap.width else bitmap.height
                    )
                )
            }
        } catch (_: Throwable) {
            emptyList()
        } finally {
            bitmap.recycle()
        }
    }

    private suspend fun recognizePdfPages(
        file: File,
        onProgress: (Float, String) -> Unit
    ): List<ExtractedPage> {
        val pagesOut = mutableListOf<ExtractedPage>()
        runCatching {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    val pagesToProcess = renderer.pageCount.coerceAtMost(MAX_OCR_PDF_PAGES)
                    for (index in 0 until pagesToProcess) {
                        val progress = 0.55f + (0.35f * (index + 1).toFloat() / pagesToProcess.coerceAtLeast(1))
                        onProgress(progress, "Running OCR on page ${index + 1} of $pagesToProcess")

                        val pageBitmap = renderer.openPage(index).use { page ->
                            val targetWidth = PDF_OCR_RENDER_WIDTH_PX
                            val scale = targetWidth.toFloat() / page.width.coerceAtLeast(1)
                            val targetHeight = (page.height * scale).toInt().coerceIn(200, 3200)
                            Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888).also { bmp ->
                                bmp.eraseColor(Color.WHITE)
                                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            }
                        }

                        try {
                            val visionText = processInputImage(InputImage.fromBitmap(pageBitmap, 0))
                            val formatted = formatVisionText(visionText)
                            if (formatted.isNotBlank()) {
                                pagesOut.add(
                                    ExtractedPage(
                                        pageNumber = index + 1,
                                        text = formatted,
                                        widthPx = pageBitmap.width,
                                        heightPx = pageBitmap.height
                                    )
                                )
                            }
                        } finally {
                            pageBitmap.recycle()
                        }
                    }
                }
            }
        }
        return pagesOut
    }

    override suspend fun recognizePdfPage(
        file: File,
        pageNumberOneBased: Int
    ): ExtractedPage? = withContext(Dispatchers.IO) {
        if (!file.exists() || pageNumberOneBased < 1) return@withContext null
        runCatching {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    val index = pageNumberOneBased - 1
                    if (index !in 0 until renderer.pageCount) return@withContext null
                    val pageBitmap = renderer.openPage(index).use { page ->
                        val targetWidth = PDF_OCR_RENDER_WIDTH_PX
                        val scale = targetWidth.toFloat() / page.width.coerceAtLeast(1)
                        val targetHeight = (page.height * scale).toInt().coerceIn(200, 3200)
                        Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888).also { bmp ->
                            bmp.eraseColor(Color.WHITE)
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        }
                    }
                    try {
                        val visionText = processInputImage(InputImage.fromBitmap(pageBitmap, 0))
                        val formatted = formatVisionText(visionText)
                        if (formatted.isBlank()) null
                        else ExtractedPage(
                            pageNumber = pageNumberOneBased,
                            text = formatted,
                            widthPx = pageBitmap.width,
                            heightPx = pageBitmap.height
                        )
                    } finally {
                        pageBitmap.recycle()
                    }
                }
            }
        }.getOrNull()
    }

    private suspend fun processInputImage(inputImage: InputImage): Text =
        suspendCancellableCoroutine { cont ->
            recognizer.process(inputImage)
                .addOnSuccessListener { result ->
                    if (cont.isActive) cont.resume(result)
                }
                .addOnFailureListener { error ->
                    if (cont.isActive) cont.resumeWithException(error)
                }
        }

    private fun formatVisionText(visionText: Text): String {
        if (visionText.textBlocks.isEmpty()) return visionText.text.trim()
        val sortedBlocks = visionText.textBlocks.sortedWith(
            compareBy<Text.TextBlock> { it.boundingBox?.top ?: 0 }
                .thenBy { it.boundingBox?.left ?: 0 }
        )
        return sortedBlocks
            .map { block ->
                block.lines
                    .sortedWith(compareBy<Text.Line> { it.boundingBox?.top ?: 0 }.thenBy { it.boundingBox?.left ?: 0 })
                    .joinToString("\n") { it.text.trim() }
                    .trim()
            }
            .filter { it.isNotBlank() }
            .joinToString("\n\n")
            .trim()
    }

    private fun decodeSampledBitmap(file: File, maxDimension: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeFile(file.absolutePath, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sampleSize = 1
        var halfW = bounds.outWidth
        var halfH = bounds.outHeight
        while (halfW > maxDimension || halfH > maxDimension) {
            sampleSize *= 2
            halfW /= 2
            halfH /= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return runCatching { BitmapFactory.decodeFile(file.absolutePath, decodeOpts) }.getOrNull()
    }

    private fun readExifRotationDegrees(file: File): Int {
        return runCatching {
            val exif = ExifInterface(file.absolutePath)
            when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90
                ExifInterface.ORIENTATION_ROTATE_180 -> 180
                ExifInterface.ORIENTATION_ROTATE_270 -> 270
                else -> 0
            }
        }.getOrDefault(0)
    }

    companion object {
        private const val MAX_IMAGE_DIMENSION_PX = 2400
        private const val PDF_OCR_RENDER_WIDTH_PX = 1650
        private const val MAX_OCR_PDF_PAGES = 25
    }
}
