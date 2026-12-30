package com.example.data.extraction

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.os.ParcelFileDescriptor
import com.example.domain.extraction.ExtractedPage
import com.example.domain.extraction.OcrEngine
import com.example.domain.extraction.OcrScript
import com.example.domain.extraction.WatermarkAndQualityDetector
import com.example.domain.model.PageExtractionMethod
import com.example.domain.model.PageOcrStatus
import com.example.domain.model.WatermarkStatus
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs

/**
 * 100% offline, on-device OCR powered by bundled Google ML Kit Latin Text Recognition.
 * Requires zero network access, zero API keys, and zero external permissions.
 *
 * Upgraded capabilities:
 * - Hybrid scanned-PDF streaming OCR: skips native-text pages via [targetPageNumbers],
 *   keeps PdfRenderer open ONCE per document, renders & recycles one page at a time.
 * - Low-contrast & rotated-scan recovery: automatically retries enhanced grayscale
 *   and 90°/270° rotated passes when OCR confidence is low on scanned pages.
 * - Multi-pass notebook handwriting OCR with shadow removal, ruled-line suppression,
 *   and baseline-aware line clustering.
 * - Immediate CamScanner watermark filtering + real per-page OCR confidence reporting.
 *
 * Never modifies original files and never writes recognized text to logs.
 */
class MlKitOcrEngine : OcrEngine {

    override val isAvailable: Boolean = true
    override val engineName: String = "On-device OCR"
    override val supportedScripts: Set<OcrScript> = setOf(OcrScript.LATIN)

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
            mimeType.startsWith("image/", ignoreCase = true) ->
                recognizeImage(file = file, enhancedHandwriting = false, onProgress = onProgress)
            mimeType.equals("application/pdf", ignoreCase = true) ->
                recognizePdfPagesLegacy(file, onProgress)
            else -> emptyList()
        }
    }

    override suspend fun recognizeImage(
        file: File,
        enhancedHandwriting: Boolean,
        onProgress: (Float, String) -> Unit
    ): List<ExtractedPage> = withContext(Dispatchers.IO) {
        if (!file.exists()) return@withContext emptyList()
        onProgress(0.30f, "Loading & orienting image")
        val rotationDegrees = readExifRotationDegrees(file)
        val rawDecoded = decodeSampledBitmap(file, if (enhancedHandwriting) MAX_HANDWRITING_IMAGE_PX else MAX_IMAGE_DIMENSION_PX)
            ?: return@withContext emptyList()

        val upright = HandwritingImagePreprocessor.rotateUpright(rawDecoded, rotationDegrees)
        if (upright !== rawDecoded) {
            rawDecoded.recycle()
        }

        return@withContext try {
            val candidates = mutableListOf<OcrCandidate>()

            onProgress(0.45f, "Scanning image text (pass 1)")
            runCatching {
                val vision = processInputImage(InputImage.fromBitmap(upright, 0))
                scoreVisionText(vision, passLabel = "standard")?.let(candidates::add)
            }

            coroutineContext.ensureActive()

            onProgress(0.65f, "Enhancing shadows & ink contrast (pass 2)")
            val shadowRemoved = HandwritingImagePreprocessor.createEnhancedGrayscale(
                source = upright,
                suppressRuledLines = false
            )
            if (shadowRemoved != null) {
                try {
                    val vision = processInputImage(InputImage.fromBitmap(shadowRemoved, 0))
                    scoreVisionText(vision, passLabel = "enhanced")?.let(candidates::add)
                } finally {
                    shadowRemoved.recycle()
                }
            }

            coroutineContext.ensureActive()

            val bestSoFar = candidates.maxByOrNull { it.qualityScore }
            val runRuledLinePass = enhancedHandwriting || bestSoFar == null || bestSoFar.avgConfidence < 0.72f
            if (runRuledLinePass) {
                onProgress(0.82f, "Suppressing notebook lines & rescanning (pass 3)")
                val lineSuppressed = HandwritingImagePreprocessor.createEnhancedGrayscale(
                    source = upright,
                    suppressRuledLines = true
                )
                if (lineSuppressed != null) {
                    try {
                        val vision = processInputImage(InputImage.fromBitmap(lineSuppressed, 0))
                        scoreVisionText(vision, passLabel = "handwriting")?.let(candidates::add)
                    } finally {
                        lineSuppressed.recycle()
                    }
                }
            }

            val winner = candidates.maxByOrNull { it.qualityScore }
            if (winner == null || winner.text.isBlank()) {
                emptyList()
            } else {
                val eval = WatermarkAndQualityDetector.evaluateNativePageText(winner.text)
                val finalText = eval.cleanedRemainingText.ifBlank { winner.text }
                val wmStatus = if (eval.strippedWatermarkLines.isNotEmpty()) {
                    WatermarkStatus.CONFIRMED_REMOVED
                } else {
                    WatermarkStatus.NONE
                }
                val ocrStatus = if (winner.avgConfidence < LOW_CONFIDENCE_THRESHOLD) {
                    PageOcrStatus.LOW_CONFIDENCE
                } else {
                    PageOcrStatus.COMPLETED
                }
                listOf(
                    ExtractedPage(
                        pageNumber = 1,
                        text = finalText,
                        widthPx = upright.width,
                        heightPx = upright.height,
                        extractionMethod = PageExtractionMethod.OCR,
                        ocrStatus = ocrStatus,
                        ocrConfidence = winner.avgConfidence,
                        watermarkStatus = wmStatus,
                        detectedWatermarkText = eval.strippedWatermarkLines.joinToString(" · ").ifBlank { null }
                    )
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: OutOfMemoryError) {
            System.gc()
            emptyList()
        } catch (_: Throwable) {
            emptyList()
        } finally {
            upright.recycle()
        }
    }

    /**
     * Opens PdfRenderer ONCE for the entire PDF and processes only [targetPageNumbers]
     * (or all pages from [resumeFromPage]+1 when null). One bitmap in RAM at a time,
     * recycled immediately, with automatic low-contrast & rotation fallback plus per-page error isolation.
     */
    override suspend fun recognizePdfPagesStreaming(
        file: File,
        resumeFromPage: Int,
        maxPages: Int,
        paceDelayMs: Long,
        targetPageNumbers: Set<Int>?,
        onPageRecognized: suspend (page: ExtractedPage, totalPages: Int) -> Unit,
        onProgress: (Float, String) -> Unit
    ): Pair<Int, Int>? = withContext(Dispatchers.IO) {
        if (!file.exists()) return@withContext null
        var pfd: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null
        var processedCount = 0
        var totalPdfPages = 0

        try {
            pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = PdfRenderer(pfd)
            totalPdfPages = renderer.pageCount
            if (totalPdfPages <= 0) return@withContext 0 to 0

            val pagesToProcess = totalPdfPages.coerceAtMost(maxPages)
            val startIndex = resumeFromPage.coerceAtLeast(0)
            val targets = targetPageNumbers
                ?.filter { it in (startIndex + 1)..pagesToProcess }
                ?.sorted()
                ?: ((startIndex + 1)..pagesToProcess).toList()

            val targetCount = targets.size.coerceAtLeast(1)

            targets.forEachIndexed { pos, pageNum ->
                coroutineContext.ensureActive()
                val index = pageNum - 1
                val progress = 0.18f + (0.76f * (pos + 1).toFloat() / targetCount)
                onProgress(progress, "OCR page $pageNum of $totalPdfPages")

                var pageBitmap: Bitmap? = null
                try {
                    pageBitmap = renderPdfPageSafe(renderer, index, PDF_OCR_RENDER_WIDTH_PX)
                    if (pageBitmap == null) {
                        onPageRecognized(
                            ExtractedPage(
                                pageNumber = pageNum,
                                text = "",
                                extractionMethod = PageExtractionMethod.OCR,
                                ocrStatus = PageOcrStatus.FAILED,
                                processingError = "Page $pageNum could not be rendered (low memory or corrupt page)."
                            ),
                            totalPdfPages
                        )
                    } else {
                        val best = runAdaptiveScannedPageOcr(pageBitmap)
                        if (best == null || best.text.isBlank()) {
                            onPageRecognized(
                                ExtractedPage(
                                    pageNumber = pageNum,
                                    text = "",
                                    widthPx = pageBitmap.width,
                                    heightPx = pageBitmap.height,
                                    extractionMethod = PageExtractionMethod.OCR,
                                    ocrStatus = PageOcrStatus.FAILED,
                                    ocrConfidence = 0f,
                                    processingError = "No readable text recognized on page $pageNum."
                                ),
                                totalPdfPages
                            )
                        } else {
                            // Strip known CamScanner/scanner footer lines immediately before indexing
                            val eval = WatermarkAndQualityDetector.evaluateNativePageText(best.text)
                            val cleanText = eval.cleanedRemainingText
                            val wmStatus = if (eval.strippedWatermarkLines.isNotEmpty()) {
                                WatermarkStatus.CONFIRMED_REMOVED
                            } else {
                                WatermarkStatus.NONE
                            }
                            val ocrStatus = when {
                                cleanText.isBlank() -> PageOcrStatus.FAILED
                                best.avgConfidence < LOW_CONFIDENCE_THRESHOLD -> PageOcrStatus.LOW_CONFIDENCE
                                else -> PageOcrStatus.COMPLETED
                            }
                            val errorMsg = if (cleanText.isBlank()) {
                                "Only watermark text was visible on page $pageNum."
                            } else null

                            onPageRecognized(
                                ExtractedPage(
                                    pageNumber = pageNum,
                                    text = cleanText,
                                    widthPx = pageBitmap.width,
                                    heightPx = pageBitmap.height,
                                    extractionMethod = PageExtractionMethod.OCR,
                                    ocrStatus = ocrStatus,
                                    ocrConfidence = best.avgConfidence,
                                    watermarkStatus = wmStatus,
                                    detectedWatermarkText = eval.strippedWatermarkLines.joinToString(" · ").ifBlank { null },
                                    processingError = errorMsg
                                ),
                                totalPdfPages
                            )
                            if (cleanText.isNotBlank()) processedCount++
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: OutOfMemoryError) {
                    pageBitmap?.recycle()
                    pageBitmap = null
                    System.gc()
                    onPageRecognized(
                        ExtractedPage(
                            pageNumber = pageNum,
                            text = "",
                            extractionMethod = PageExtractionMethod.OCR,
                            ocrStatus = PageOcrStatus.FAILED,
                            processingError = "Low memory on page $pageNum. Retry to process this page."
                        ),
                        totalPdfPages
                    )
                    delay(500L)
                } catch (t: Throwable) {
                    onPageRecognized(
                        ExtractedPage(
                            pageNumber = pageNum,
                            text = "",
                            extractionMethod = PageExtractionMethod.OCR,
                            ocrStatus = PageOcrStatus.FAILED,
                            processingError = "OCR error on page $pageNum (${t.javaClass.simpleName})."
                        ),
                        totalPdfPages
                    )
                } finally {
                    pageBitmap?.recycle()
                }

                if (paceDelayMs > 0L) {
                    delay(paceDelayMs)
                }
            }
            totalPdfPages to processedCount
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: OutOfMemoryError) {
            System.gc()
            if (totalPdfPages > 0) totalPdfPages to processedCount else null
        } catch (_: Throwable) {
            if (totalPdfPages > 0) totalPdfPages to processedCount else null
        } finally {
            runCatching { renderer?.close() }
            runCatching { pfd?.close() }
        }
    }

    /**
     * Runs fast upright OCR first; if result is empty or low-confidence, retries with
     * shadow/contrast enhancement, and if still very poor, checks 90° and 270° rotated scans.
     */
    private suspend fun runAdaptiveScannedPageOcr(pageBitmap: Bitmap): OcrCandidate? {
        val candidates = mutableListOf<OcrCandidate>()

        // Pass 1: Standard upright page image (fast & clean for clear scans)
        runCatching {
            val vision = processInputImage(InputImage.fromBitmap(pageBitmap, 0))
            scoreVisionText(vision, passLabel = "pdf_std")?.let(candidates::add)
        }

        val first = candidates.firstOrNull()
        val firstCleanWords = first?.text?.split(Regex("\\s+"))?.count { it.any(Char::isLetter) } ?: 0
        if (first != null && first.avgConfidence >= 0.68f && firstCleanWords >= 10) {
            return first
        }

        coroutineContext.ensureActive()

        // Pass 2: Illumination-normalized contrast boost for faded/shadowed CamScanner pages
        val enhanced = HandwritingImagePreprocessor.createEnhancedGrayscale(
            source = pageBitmap,
            suppressRuledLines = false
        )
        if (enhanced != null) {
            try {
                val vision = processInputImage(InputImage.fromBitmap(enhanced, 0))
                scoreVisionText(vision, passLabel = "pdf_enhanced")?.let(candidates::add)
            } finally {
                enhanced.recycle()
            }
        }

        val bestAfterEnhancement = candidates.maxByOrNull { it.qualityScore }
        val enhancedWords = bestAfterEnhancement?.text?.split(Regex("\\s+"))?.count { it.any(Char::isLetter) } ?: 0
        if (bestAfterEnhancement != null && bestAfterEnhancement.avgConfidence >= 0.55f && enhancedWords >= 8) {
            return bestAfterEnhancement
        }

        // Pass 3: Check rotated scans (90° and 270°) when upright orientation looks unreadable
        for (angle in listOf(90, 270)) {
            coroutineContext.ensureActive()
            runCatching {
                val vision = processInputImage(InputImage.fromBitmap(pageBitmap, angle))
                scoreVisionText(vision, passLabel = "pdf_rot_$angle")?.let(candidates::add)
            }
        }

        return candidates.maxByOrNull { it.qualityScore }
    }

    private suspend fun recognizePdfPagesLegacy(
        file: File,
        onProgress: (Float, String) -> Unit
    ): List<ExtractedPage> {
        val out = mutableListOf<ExtractedPage>()
        recognizePdfPagesStreaming(
            file = file,
            resumeFromPage = 0,
            maxPages = MAX_OCR_PDF_PAGES_LEGACY,
            paceDelayMs = 180L,
            targetPageNumbers = null,
            onPageRecognized = { page, _ -> if (page.text.isNotBlank()) out.add(page) },
            onProgress = onProgress
        )
        return out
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
                    val pageBitmap = renderPdfPageSafe(renderer, index, PDF_OCR_RENDER_WIDTH_PX) ?: return@withContext null
                    try {
                        val best = runAdaptiveScannedPageOcr(pageBitmap) ?: return@withContext null
                        val eval = WatermarkAndQualityDetector.evaluateNativePageText(best.text)
                        val clean = eval.cleanedRemainingText
                        if (clean.isBlank()) null
                        else ExtractedPage(
                            pageNumber = pageNumberOneBased,
                            text = clean,
                            widthPx = pageBitmap.width,
                            heightPx = pageBitmap.height,
                            extractionMethod = PageExtractionMethod.OCR,
                            ocrStatus = if (best.avgConfidence < LOW_CONFIDENCE_THRESHOLD) PageOcrStatus.LOW_CONFIDENCE else PageOcrStatus.COMPLETED,
                            ocrConfidence = best.avgConfidence,
                            watermarkStatus = if (eval.strippedWatermarkLines.isNotEmpty()) WatermarkStatus.CONFIRMED_REMOVED else WatermarkStatus.NONE,
                            detectedWatermarkText = eval.strippedWatermarkLines.joinToString(" · ").ifBlank { null }
                        )
                    } finally {
                        pageBitmap.recycle()
                    }
                }
            }
        }.getOrNull()
    }

    private fun renderPdfPageSafe(renderer: PdfRenderer, index: Int, maxTargetWidth: Int): Bitmap? {
        return try {
            renderer.openPage(index).use { page ->
                val pageW = page.width.coerceAtLeast(1)
                val pageH = page.height.coerceAtLeast(1)
                val scale = (maxTargetWidth.toFloat() / pageW).coerceAtMost(2.5f)
                var targetW = (pageW * scale).toInt().coerceIn(200, maxTargetWidth)
                var targetH = (pageH * scale).toInt().coerceIn(200, MAX_PDF_RENDER_HEIGHT_PX)
                val maxPixels = MAX_PDF_BITMAP_PIXELS
                if (targetW.toLong() * targetH.toLong() > maxPixels) {
                    val shrink = kotlin.math.sqrt(maxPixels.toDouble() / (targetW.toDouble() * targetH.toDouble()))
                    targetW = (targetW * shrink).toInt().coerceAtLeast(200)
                    targetH = (targetH * shrink).toInt().coerceAtLeast(200)
                }
                Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888).also { bmp ->
                    bmp.eraseColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                }
            }
        } catch (_: OutOfMemoryError) {
            System.gc()
            null
        }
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

    private fun scoreVisionText(visionText: Text, passLabel: String): OcrCandidate? {
        val rawLines = visionText.textBlocks.flatMap { it.lines }
        if (rawLines.isEmpty()) {
            val plain = visionText.text.trim()
            if (plain.isBlank()) return null
            return OcrCandidate(text = plain, avgConfidence = 0.4f, qualityScore = plain.length * 0.1f, passLabel = passLabel)
        }

        val lineBoxes = rawLines.mapNotNull { line ->
            val filteredTokens = line.elements.mapNotNull { el ->
                val txt = el.text.trim()
                if (txt.isEmpty()) return@mapNotNull null
                val conf = el.confidence ?: 0.65f
                if (txt.length == 1 && !txt[0].isLetterOrDigit() && conf < 0.45f) {
                    null
                } else {
                    txt to conf
                }
            }
            if (filteredTokens.isEmpty()) return@mapNotNull null
            val cleanedLine = filteredTokens.joinToString(" ") { it.first }
                .replace(Regex("""\s+([,.;:!?])"""), "$1")
                .trim()
            if (cleanedLine.isBlank()) return@mapNotNull null
            val box = line.boundingBox
            LineEntry(
                text = cleanedLine,
                centerY = box?.centerY() ?: 0,
                left = box?.left ?: 0,
                height = box?.height()?.coerceAtLeast(8) ?: 24,
                tokenCount = filteredTokens.size,
                confidenceSum = filteredTokens.sumOf { it.second.toDouble() }.toFloat()
            )
        }

        if (lineBoxes.isEmpty()) return null

        val orderedText = clusterLinesByBaseline(lineBoxes)
        val totalTokens = lineBoxes.sumOf { it.tokenCount }.coerceAtLeast(1)
        val avgConf = (lineBoxes.sumOf { it.confidenceSum.toDouble() } / totalTokens).toFloat()
        val quality = computeTextQualityScore(orderedText, avgConf)

        return OcrCandidate(
            text = orderedText,
            avgConfidence = avgConf,
            qualityScore = quality,
            passLabel = passLabel
        )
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

    data class LineEntry(
        val text: String,
        val centerY: Int,
        val left: Int,
        val height: Int,
        val tokenCount: Int = 1,
        val confidenceSum: Float = 0.7f
    )

    private data class OcrCandidate(
        val text: String,
        val avgConfidence: Float,
        val qualityScore: Float,
        val passLabel: String
    )

    companion object {
        const val LOW_CONFIDENCE_THRESHOLD = 0.55f
        private const val MAX_IMAGE_DIMENSION_PX = 2400
        private const val MAX_HANDWRITING_IMAGE_PX = 2800
        private const val PDF_OCR_RENDER_WIDTH_PX = 1400
        private const val MAX_PDF_RENDER_HEIGHT_PX = 2100
        private const val MAX_PDF_BITMAP_PIXELS = 2_250_000L // ~9 MB max ARGB_8888
        private const val MAX_OCR_PDF_PAGES_LEGACY = 25

        internal fun clusterLinesByBaseline(entries: List<LineEntry>): String {
            if (entries.isEmpty()) return ""
            val heights = entries.map { it.height }.sorted()
            val medianHeight = heights[heights.size / 2].coerceAtLeast(12)
            val rowTolerance = (medianHeight * 0.55f).toInt().coerceAtLeast(10)

            val sortedByY = entries.sortedBy { it.centerY }
            val rows = mutableListOf<MutableList<LineEntry>>()
            for (entry in sortedByY) {
                val targetRow = rows.lastOrNull { row ->
                    val rowCenter = row.sumOf { it.centerY } / row.size
                    abs(entry.centerY - rowCenter) <= rowTolerance
                }
                if (targetRow != null) {
                    targetRow.add(entry)
                } else {
                    rows.add(mutableListOf(entry))
                }
            }

            return rows.joinToString("\n") { row ->
                row.sortedBy { it.left }.joinToString(" ") { it.text.trim() }.trim()
            }.trim()
        }

        internal fun computeTextQualityScore(text: String, avgConfidence: Float): Float {
            if (text.isBlank()) return 0f
            val compact = text.filter { !it.isWhitespace() }
            if (compact.isEmpty()) return 0f

            val alnumCount = compact.count { it.isLetterOrDigit() }
            val alnumRatio = alnumCount.toFloat() / compact.length

            val words = text.split(Regex("\\s+")).filter { it.isNotBlank() }
            val realWords = words.count { w ->
                val clean = w.trim { !it.isLetterOrDigit() }
                clean.length >= 2 && clean.any { it.isLetter() }
            }
            val straySymbols = words.count { w ->
                w.length == 1 && !w[0].isLetterOrDigit()
            }

            return (avgConfidence * 55f) +
                (alnumRatio * 25f) +
                (realWords * 1.4f).coerceAtMost(45f) -
                (straySymbols * 2.5f)
        }
    }
}
