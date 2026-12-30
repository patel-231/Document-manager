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
 * Upgraded reliability & handwriting quality:
 * - Multi-pass image OCR: compares upright raw photo vs. shadow-removed enhanced grayscale
 *   (and ruled-line-suppressed ink boost in Handwriting Mode) using real ML Kit confidence scoring.
 * - Baseline-aware line clustering keeps slanted/uneven notebook handwriting words in reading order.
 * - Low-confidence stray ruled-line/margin glyph filtering reduces gibberish tokens.
 * - Single-session PdfRenderer streaming for large scanned textbooks prevents native memory spikes.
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

            // Pass 1: Upright original color image (best when lighting & print/ink contrast are already clean)
            onProgress(0.45f, "Scanning image text (pass 1)")
            runCatching {
                val vision = processInputImage(InputImage.fromBitmap(upright, 0))
                scoreVisionText(vision, passLabel = "standard")?.let(candidates::add)
            }

            coroutineContext.ensureActive()

            // Pass 2: Illumination-normalized, shadow-removed enhanced grayscale (huge boost for notebook photos)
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

            // Pass 3: Ruled-line suppression for notebook handwriting (always in handwriting mode, or if confidence is low)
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
                listOf(
                    ExtractedPage(
                        pageNumber = 1,
                        text = winner.text,
                        widthPx = upright.width,
                        heightPx = upright.height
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
     * Opens PdfRenderer ONCE for the entire PDF and processes pages sequentially with
     * low-memory bitmap sizes, immediate recycling, gentle pacing, and per-page OOM isolation.
     */
    override suspend fun recognizePdfPagesStreaming(
        file: File,
        resumeFromPage: Int,
        maxPages: Int,
        paceDelayMs: Long,
        onPageRecognized: suspend (page: ExtractedPage, totalPages: Int) -> Unit,
        onProgress: (Float, String) -> Unit
    ): Pair<Int, Int>? = withContext(Dispatchers.IO) {
        if (!file.exists()) return@withContext null
        var pfd: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null
        var recognizedCount = 0
        var totalPdfPages = 0

        try {
            pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = PdfRenderer(pfd)
            totalPdfPages = renderer.pageCount
            if (totalPdfPages <= 0) return@withContext 0 to 0

            val pagesToProcess = totalPdfPages.coerceAtMost(maxPages)
            val startIndex = resumeFromPage.coerceAtLeast(0)

            for (index in startIndex until pagesToProcess) {
                coroutineContext.ensureActive()
                val pageNum = index + 1
                val progress = 0.15f + (0.80f * pageNum.toFloat() / pagesToProcess.coerceAtLeast(1))
                onProgress(progress, "OCR page $pageNum of $pagesToProcess")

                var pageBitmap: Bitmap? = null
                try {
                    pageBitmap = renderPdfPageSafe(renderer, index, PDF_OCR_RENDER_WIDTH_PX)
                    if (pageBitmap != null) {
                        val visionText = processInputImage(InputImage.fromBitmap(pageBitmap, 0))
                        val candidate = scoreVisionText(visionText, passLabel = "pdf")
                        val formatted = candidate?.text.orEmpty()
                        if (formatted.isNotBlank()) {
                            val ep = ExtractedPage(
                                pageNumber = pageNum,
                                text = formatted,
                                widthPx = pageBitmap.width,
                                heightPx = pageBitmap.height
                            )
                            onPageRecognized(ep, totalPdfPages)
                            recognizedCount++
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: OutOfMemoryError) {
                    // Recycle & recover memory, pause gently, and continue with the next page!
                    pageBitmap?.recycle()
                    pageBitmap = null
                    System.gc()
                    delay(600L)
                } catch (_: Throwable) {
                    // Skip unreadable page without killing the entire textbook job
                } finally {
                    pageBitmap?.recycle()
                }

                if (paceDelayMs > 0L) {
                    delay(paceDelayMs)
                }
            }
            totalPdfPages to recognizedCount
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: OutOfMemoryError) {
            System.gc()
            if (totalPdfPages > 0) totalPdfPages to recognizedCount else null
        } catch (_: Throwable) {
            if (totalPdfPages > 0) totalPdfPages to recognizedCount else null
        } finally {
            runCatching { renderer?.close() }
            runCatching { pfd?.close() }
        }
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
            onPageRecognized = { page, _ -> out.add(page) },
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
                        val visionText = processInputImage(InputImage.fromBitmap(pageBitmap, 0))
                        val formatted = scoreVisionText(visionText, passLabel = "pdf")?.text.orEmpty()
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

    private fun renderPdfPageSafe(renderer: PdfRenderer, index: Int, maxTargetWidth: Int): Bitmap? {
        return try {
            renderer.openPage(index).use { page ->
                val pageW = page.width.coerceAtLeast(1)
                val pageH = page.height.coerceAtLeast(1)
                val scale = (maxTargetWidth.toFloat() / pageW).coerceAtMost(2.5f)
                var targetW = (pageW * scale).toInt().coerceIn(200, maxTargetWidth)
                var targetH = (pageH * scale).toInt().coerceIn(200, MAX_PDF_RENDER_HEIGHT_PX)
                // Bound total bitmap bytes strictly (~8 MB max)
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

    /**
     * Converts ML Kit vision blocks into cleanly ordered lines using vertical baseline clustering
     * so slightly tilted notebook handwriting stays in proper left-to-right reading order,
     * and scores the pass by real confidence + linguistic cleanliness.
     */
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
                // Drop stray low-confidence punctuation/ruled-line noise tokens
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
        private const val MAX_IMAGE_DIMENSION_PX = 2400
        private const val MAX_HANDWRITING_IMAGE_PX = 2800
        private const val PDF_OCR_RENDER_WIDTH_PX = 1280
        private const val MAX_PDF_RENDER_HEIGHT_PX = 2000
        private const val MAX_PDF_BITMAP_PIXELS = 2_100_000L // ~8.4 MB max ARGB_8888
        private const val MAX_OCR_PDF_PAGES_LEGACY = 25

        /**
         * Groups text lines whose vertical centers fall within 0.55 * medianLineHeight
         * so slightly slanted notebook handwriting stays in natural left-to-right order.
         */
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

        /**
         * Scores OCR candidate quality using real confidence, alphanumeric ratio,
         * average word plausibility, and stray symbol penalty.
         */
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
