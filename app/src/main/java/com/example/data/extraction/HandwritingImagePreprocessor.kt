package com.example.data.extraction

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure-Kotlin, memory-safe image preprocessor designed specifically for
 * notebook handwriting and phone-captured document photos.
 *
 * Operations (all offline, zero external dependencies):
 * 1. Physical EXIF rotation so line-oriented filters see upright text.
 * 2. Integral-image illumination normalization (removes shadows & yellow paper tint).
 * 3. Adaptive percentile contrast stretching (sharpens faint pencil/pen ink onto clean white paper).
 * 4. Optional horizontal ruled-line suppression (reduces lined-notebook interference).
 * 5. Gentle 3x3 unsharp enhancement to keep cursive loops continuous and crisp.
 */
object HandwritingImagePreprocessor {

    /**
     * Rotates bitmap upright according to EXIF orientation degrees.
     * Caller owns the returned bitmap (may return the same instance if degrees == 0).
     */
    fun rotateUpright(source: Bitmap, rotationDegrees: Int): Bitmap {
        val norm = ((rotationDegrees % 360) + 360) % 360
        if (norm == 0) return source
        return runCatching {
            val matrix = Matrix().apply { postRotate(norm.toFloat()) }
            Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        }.getOrDefault(source)
    }

    /**
     * Creates a shadow-removed, contrast-normalized grayscale bitmap optimized for
     * handwritten pen/pencil strokes on paper. Never modifies [source].
     */
    fun createEnhancedGrayscale(
        source: Bitmap,
        suppressRuledLines: Boolean = false
    ): Bitmap? {
        return try {
            val width = source.width
            val height = source.height
            if (width < 16 || height < 16) return null
            val total = width * height
            val pixels = IntArray(total)
            source.getPixels(pixels, 0, width, 0, 0, width, height)

            val gray = normalizeIlluminationGrayscale(pixels, width, height)
            if (suppressRuledLines) {
                suppressHorizontalNotebookLines(gray, width, height)
            }
            stretchContrastAdaptive(gray)
            val sharpened = applyGentleSharpen(gray, width, height)

            for (i in 0 until total) {
                val v = sharpened[i].coerceIn(0, 255)
                pixels[i] = Color.rgb(v, v, v)
            }

            Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        } catch (_: OutOfMemoryError) {
            System.gc()
            null
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Pure pixel-array version used by both Bitmap pipeline and JVM/Robolectric tests.
     * Divides each pixel's luminance by its local neighborhood average (computed via
     * an integral image in O(W*H)) to flatten shadows and uneven notebook lighting.
     */
    internal fun normalizeIlluminationGrayscale(
        argbPixels: IntArray,
        width: Int,
        height: Int
    ): IntArray {
        val total = width * height
        val lum = IntArray(total)
        // Integral image with 1-pixel zero border for clean O(1) window sums
        val iw = width + 1
        val integral = LongArray(iw * (height + 1))

        for (y in 0 until height) {
            var rowSum = 0L
            val rowOff = y * width
            val iRowOff = (y + 1) * iw
            val iPrevOff = y * iw
            for (x in 0 until width) {
                val c = argbPixels[rowOff + x]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                // Slightly favor red/green channels so faint blue pen ink stands out darker against paper
                val l = (r * 35 + g * 50 + b * 15) / 100
                lum[rowOff + x] = l
                rowSum += l
                integral[iRowOff + x + 1] = integral[iPrevOff + x + 1] + rowSum
            }
        }

        val radius = max(12, min(width, height) / 28).coerceAtMost(48)
        val out = IntArray(total)

        for (y in 0 until height) {
            val y0 = max(0, y - radius)
            val y1 = min(height - 1, y + radius)
            val rowOff = y * width
            val topOff = y0 * iw
            val botOff = (y1 + 1) * iw
            val winH = (y1 - y0 + 1)
            for (x in 0 until width) {
                val x0 = max(0, x - radius)
                val x1 = min(width - 1, x + radius)
                val sum = integral[botOff + x1 + 1] -
                    integral[topOff + x1 + 1] -
                    integral[botOff + x0] +
                    integral[topOff + x0]
                val area = (x1 - x0 + 1) * winH
                val localBg = (sum / area).toInt().coerceAtLeast(32)
                // Paper pixels ≈ localBg -> 248; dark ink pixels stay sharply dark
                val normalized = (lum[rowOff + x] * 246) / localBg
                out[rowOff + x] = normalized.coerceIn(0, 255)
            }
        }
        return out
    }

    /**
     * Suppresses long, thin horizontal notebook ruling lines while preserving thicker
     * handwritten strokes and vertical ascenders/descenders crossing the line.
     */
    internal fun suppressHorizontalNotebookLines(
        gray: IntArray,
        width: Int,
        height: Int
    ) {
        val sampleThreshold = 205
        val bandRadius = 2
        val minLineCoverage = 0.55f

        for (y in bandRadius until height - bandRadius) {
            val rowOff = y * width
            var darkCount = 0
            // Check horizontally in steps of 2 for speed
            var checked = 0
            var x = 0
            while (x < width) {
                if (gray[rowOff + x] < sampleThreshold) darkCount++
                checked++
                x += 2
            }
            val coverage = if (checked > 0) darkCount.toFloat() / checked else 0f
            if (coverage >= minLineCoverage) {
                // Verify it's a thin horizontal line (pixels 2px above & below are mostly paper)
                for (px in 0 until width) {
                    val v = gray[rowOff + px]
                    if (v < sampleThreshold) {
                        val above = gray[(y - bandRadius) * width + px]
                        val below = gray[(y + bandRadius) * width + px]
                        if (above > 212 && below > 212) {
                            // Likely purely ruled line pixel (no letter stroke crossing through)
                            gray[rowOff + px] = ((above + below) / 2).coerceIn(220, 252)
                        }
                    }
                }
            }
        }
    }

    /**
     * Stretches contrast gently between the 2nd percentile (darkest ink) and 80th percentile (paper).
     * Avoids harsh binary thresholding so thin cursive loops remain intact for ML Kit.
     */
    internal fun stretchContrastAdaptive(gray: IntArray) {
        val hist = IntArray(256)
        val step = (gray.size / 150_000).coerceAtLeast(1)
        var sampled = 0
        var i = 0
        while (i < gray.size) {
            hist[gray[i].coerceIn(0, 255)]++
            sampled++
            i += step
        }
        if (sampled == 0) return

        val lowTarget = (sampled * 0.025f).roundToInt()
        val highTarget = (sampled * 0.80f).roundToInt()

        var acc = 0
        var low = 0
        var high = 255
        var foundLow = false
        for (v in 0..255) {
            acc += hist[v]
            if (!foundLow && acc >= lowTarget) {
                low = v
                foundLow = true
            }
            if (acc >= highTarget) {
                high = v
                break
            }
        }

        // Only stretch if dynamic range is reasonably wide (avoid amplifying flat noise)
        val span = (high - low).coerceAtLeast(1)
        if (span < 30 || (low <= 15 && high >= 240)) return

        val lut = IntArray(256) { v ->
            val scaled = ((v - low) * 255f / span).roundToInt()
            // Gentle gamma curve (0.85) keeps mid-tone ink strokes legible
            scaled.coerceIn(0, 255)
        }
        for (idx in gray.indices) {
            gray[idx] = lut[gray[idx].coerceIn(0, 255)]
        }
    }

    /**
     * Mild 3x3 unsharp filter to sharpen blurry camera edges around pen strokes.
     */
    private fun applyGentleSharpen(gray: IntArray, width: Int, height: Int): IntArray {
        val out = gray.copyOf()
        for (y in 1 until height - 1) {
            val rowOff = y * width
            val upOff = (y - 1) * width
            val dnOff = (y + 1) * width
            for (x in 1 until width - 1) {
                val center = gray[rowOff + x]
                val avgNeighbors = (
                    gray[rowOff + x - 1] +
                        gray[rowOff + x + 1] +
                        gray[upOff + x] +
                        gray[dnOff + x]
                    ) / 4
                val diff = center - avgNeighbors
                // Gentle boost capped to avoid halo artifacts
                out[rowOff + x] = (center + (diff * 0.45f).roundToInt()).coerceIn(0, 255)
            }
        }
        return out
    }
}
