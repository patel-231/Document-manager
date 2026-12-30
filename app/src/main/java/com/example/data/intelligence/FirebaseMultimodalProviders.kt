package com.example.data.intelligence

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color as AndroidColor
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.Log
import com.example.domain.intelligence.AiAnalysisOutput
import com.example.domain.intelligence.AiAnalysisRequest
import com.example.domain.intelligence.AiPageInput
import com.example.domain.intelligence.CloudConsentPayload
import com.example.domain.intelligence.CloudTextAIProvider
import com.example.domain.intelligence.CloudVisionProvider
import com.example.domain.intelligence.KeywordRelevanceValidator
import com.example.domain.intelligence.LocalVisionProvider
import com.example.domain.intelligence.MultimodalPageSelector
import com.example.domain.model.AiAnalysisStatus
import com.example.domain.model.ContentType
import com.example.domain.model.DetectedLanguage
import com.example.domain.model.DocumentKind
import com.example.domain.model.DocumentTypeRegistry
import com.example.domain.model.ExtractedField
import com.example.domain.model.FieldExtractionMethod
import com.example.domain.model.FieldVerificationStatus
import com.example.domain.model.KeywordType
import com.example.domain.model.ValidatedKeyword
import com.example.domain.model.VisualAnalysisEntry
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.File
import java.util.Locale

private const val TAG = "MultimodalAI"
private const val PRIMARY_MODEL_NAME = "gemini-4-hydrogen"
private const val FALLBACK_MODEL_NAME = "gemini-3.5-flash-lite"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L
private const val MAX_VISION_EDGE_PX = 1024
private const val MAX_CLOUD_EXCERPT_CHARS = 6_000

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded",
)

/**
 * Honest on-device metadata inspector.
 * Never fabricates visual objects ("sunset", "clock", etc.) from filenames or pixel averages.
 * Reports exact image geometry and flags when Cloud Multimodal Vision is needed to understand pixels.
 */
class HonestLocalVisionProvider : LocalVisionProvider {
    override val providerId: String = "LOCAL_VISION_METADATA"
    override val displayName: String = "On-device Visual Inspector"
    override val modelVersion: String = "local-meta-1.0"
    override val isAvailable: Boolean = true

    override suspend fun inspectVisualMetadata(request: AiAnalysisRequest): List<VisualAnalysisEntry> =
        withContext(Dispatchers.IO) {
            if (!request.mimeType.startsWith("image/", ignoreCase = true)) {
                return@withContext emptyList()
            }
            val file = request.originalFilePath?.let { File(it) }?.takeIf { it.exists() }
                ?: return@withContext emptyList()
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            runCatching { BitmapFactory.decodeFile(file.absolutePath, opts) }
            val w = opts.outWidth
            val h = opts.outHeight
            if (w <= 0 || h <= 0) return@withContext emptyList()

            val orientation = when {
                w > h * 1.15f -> "landscape"
                h > w * 1.15f -> "portrait"
                else -> "square"
            }
            val hasOcrText = request.pages.any { it.text.isNotBlank() }
            val note = if (hasOcrText) {
                "Local metadata only ($w×$h px, $orientation). Text was read offline via OCR; use Cloud Multimodal AI for scene/object understanding."
            } else {
                "Local metadata only ($w×$h px, $orientation) with no readable text detected. Tap Cloud AI to analyze actual image content (objects, scenes, diagrams, or clock time)."
            }
            listOf(
                VisualAnalysisEntry(
                    documentId = request.documentId,
                    pageNumber = 1,
                    mainSubject = "Unanalyzed image ($orientation)",
                    visualDescription = note,
                    detectedObjects = emptyList(),
                    sceneType = orientation,
                    visibleText = request.pages.firstOrNull()?.text?.take(300)?.ifBlank { null },
                    confidence = 0.2f,
                    providerId = providerId,
                    modelVersion = modelVersion,
                    createdAt = System.currentTimeMillis()
                )
            )
        }
}

private fun buildMultimodalResponseSchema(): Schema = Schema.obj(
    properties = mapOf(
        "contentType" to Schema.enumeration(
            values = ContentType.entries.map { it.name },
            description = "What the upload visually/structurally is. Use SKY_PHOTO/CLOCK_PHOTO/NATURE_PHOTO/BUILDING_PHOTO/PRODUCT_PHOTO/PERSON_PHOTO/SCREENSHOT/DIAGRAM/CHART/MAP for images rather than forcing DOCUMENT."
        ),
        "documentType" to Schema.enumeration(
            values = DocumentKind.entries.map { it.name },
            description = "DocumentKind if it is a document/invoice/bill/agreement/etc., otherwise OTHER."
        ),
        "category" to Schema.string(
            description = "Concise category: Photography, Business, Personal, Finance, Education, Property, Legal, Government, Health, Travel, or Other."
        ),
        "title" to Schema.string(
            description = "Short, meaningful title describing actual content (e.g. 'Cloudy Evening Sky', 'Wall Clock Showing 10:30', or 'ABC Industries — Purchase Invoice — December 2026'). Never use filenames."
        ),
        "mainSubject" to Schema.string(
            description = "One concise phrase naming the main visible or textual subject."
        ),
        "description" to Schema.string(
            description = "Grounded 2-4 sentence description of actual visible scene, objects, layout, and document purpose. Avoid unsupported guesses."
        ),
        "detectedLanguage" to Schema.enumeration(
            values = DetectedLanguage.entries.map { it.name }
        ),
        "overallConfidence" to Schema.double(
            description = "0.0 to 1.0 honest confidence in classification and extraction."
        ),
        "keywords" to Schema.array(
            items = Schema.obj(
                properties = mapOf(
                    "term" to Schema.string(description = "Specific content keyword, NEVER generic words like file, document, data, upload, image, pdf, important."),
                    "type" to Schema.enumeration(values = KeywordType.entries.map { it.name }),
                    "relevance" to Schema.double(description = "0.1 to 1.0 relevance score.")
                )
            ),
            description = "5 to 15 high-signal, grounded keywords describing actual visible or textual content."
        ),
        "extractedFields" to Schema.array(
            items = Schema.obj(
                properties = mapOf(
                    "fieldName" to Schema.string(),
                    "fieldLabel" to Schema.string(),
                    "fieldValue" to Schema.string(nullable = true),
                    "sourcePage" to Schema.integer(nullable = true),
                    "supportingText" to Schema.string(nullable = true),
                    "confidence" to Schema.double(nullable = true)
                ),
                optionalProperties = listOf("fieldValue", "sourcePage", "supportingText", "confidence")
            ),
            description = "Schema-appropriate fields. Return null for unavailable values. For photographs use main_subject, visible_objects, scene_setting, readable_detail (only report clock time if clearly readable), visual_attributes."
        ),
        "visualPages" to Schema.array(
            items = Schema.obj(
                properties = mapOf(
                    "pageNumber" to Schema.integer(),
                    "mainSubject" to Schema.string(),
                    "visualDescription" to Schema.string(),
                    "detectedObjects" to Schema.array(items = Schema.string()),
                    "sceneType" to Schema.string(nullable = true),
                    "visibleText" to Schema.string(nullable = true),
                    "confidence" to Schema.double(nullable = true)
                ),
                optionalProperties = listOf("sceneType", "visibleText", "confidence")
            ),
            description = "Page-level visual understanding for each supplied image/page."
        ),
        "conflictNotes" to Schema.string(
            nullable = true,
            description = "Explain any conflicting dates or amounts found across pages, or null if none."
        )
    ),
    optionalProperties = listOf("conflictNotes")
)

private fun multimodalSystemInstruction(): String = """
You are DocVault's multimodal document and image intelligence engine.
Analyze BOTH the actual image pixels and any extracted OCR/PDF text together.

Strict accuracy rules:
1. For photographs (sky, sunset, clouds, clock, building, product, person, nature), classify contentType accurately (e.g. SKY_PHOTO, CLOCK_PHOTO, BUILDING_PHOTO), set documentType to OTHER, and category to Photography (or appropriate visual category). Do NOT force photographs into document schemas.
2. For a clock image, ONLY report the displayed time if the hands or digits are genuinely readable. Otherwise state that the exact time is unclear.
3. For documents/invoices/bills/agreements/property records/reports, combine visual layout (logos, stamps, tables, diagrams, charts, photos) with text to understand the real purpose and extract structured fields.
4. Generate a short, meaningful title strictly from actual content — never echo filenames like IMG_20261230.pdf.
5. Generate 5–15 specific, high-relevance keywords. NEVER output generic filler words such as: file, document, data, upload, image, photo, pdf, important, information, business, general, copy, scan, camscanner.
6. Ground every field, object, and claim directly in visible pixels or text. Return null when a value is missing or ambiguous.
""".trimIndent()

private fun isTransientAiFailure(e: Exception): Boolean {
    if (e is RequestTimeoutException || e is QuotaExceededException) return true
    if (e is ServerException) {
        val message = e.message.orEmpty().lowercase(Locale.ROOT)
        if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
            return false
        }
        return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
            TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
    }
    return false
}

private suspend fun <T> runGeminiWithFallback(
    primary: GenerativeModel,
    fallback: GenerativeModel,
    block: suspend (GenerativeModel, String) -> T
): Pair<T, String> {
    try {
        return withTimeout(PRIMARY_TIMEOUT_MS) {
            block(primary, PRIMARY_MODEL_NAME) to PRIMARY_MODEL_NAME
        }
    } catch (e: TimeoutCancellationException) {
        currentCoroutineContext().ensureActive()
        Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; failing over", e)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        if (!isTransientAiFailure(e)) throw e
        Log.w(TAG, "Primary model transient failure; failing over", e)
    }
    val fallbackResult = withTimeout(FALLBACK_TIMEOUT_MS) {
        block(fallback, FALLBACK_MODEL_NAME)
    }
    return fallbackResult to FALLBACK_MODEL_NAME
}

private fun createMultimodalModel(modelName: String, level: ThinkingLevel): GenerativeModel {
    return Firebase.ai.generativeModel(
        modelName = modelName,
        generationConfig = generationConfig {
            responseMimeType = "application/json"
            responseSchema = buildMultimodalResponseSchema()
            maxOutputTokens = 4096
            thinkingConfig = thinkingConfig {
                thinkingLevel = level
            }
        },
        systemInstruction = content { text(multimodalSystemInstruction()) }
    )
}

/**
 * Downscales local images or PDF pages strictly within memory budget (max 1024px edge)
 * so inline multimodal payloads stay well below Firebase AI's 20 MB limit.
 */
private fun loadDownscaledBitmaps(
    file: File,
    mimeType: String,
    pageNumbers: List<Int>
): List<Pair<Int, Bitmap>> {
    if (!file.exists()) return emptyList()
    if (mimeType.startsWith("image/", ignoreCase = true)) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (maxDim / sample > MAX_VISION_EDGE_PX * 2) {
            sample *= 2
        }
        val decoded = BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = sample }
        ) ?: return emptyList()
        val scaled = scaleDownIfNeeded(decoded)
        if (scaled !== decoded) decoded.recycle()
        return listOf(1 to scaled)
    }

    if (mimeType.equals("application/pdf", ignoreCase = true)) {
        val rendered = mutableListOf<Pair<Int, Bitmap>>()
        runCatching {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    for (pNum in pageNumbers.distinct().take(MultimodalPageSelector.MAX_CLOUD_VISION_PAGES)) {
                        val idx = pNum - 1
                        if (idx !in 0 until renderer.pageCount) continue
                        renderer.openPage(idx).use { page ->
                            val aspect = page.height.toFloat() / page.width.coerceAtLeast(1)
                            val targetW = if (aspect <= 1f) MAX_VISION_EDGE_PX else (MAX_VISION_EDGE_PX / aspect).toInt().coerceAtLeast(240)
                            val targetH = (targetW * aspect).toInt().coerceAtLeast(240)
                            val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                            bmp.eraseColor(AndroidColor.WHITE)
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            rendered.add(pNum to bmp)
                        }
                    }
                }
            }
        }.onFailure { err ->
            Log.e(TAG, "Failed rendering PDF pages for vision analysis", err)
        }
        return rendered
    }
    return emptyList()
}

private fun scaleDownIfNeeded(source: Bitmap): Bitmap {
    val maxDim = maxOf(source.width, source.height)
    if (maxDim <= MAX_VISION_EDGE_PX) return source
    val ratio = MAX_VISION_EDGE_PX.toFloat() / maxDim.toFloat()
    val w = (source.width * ratio).toInt().coerceAtLeast(1)
    val h = (source.height * ratio).toInt().coerceAtLeast(1)
    return Bitmap.createScaledBitmap(source, w, h, true)
}

private fun parseMultimodalJson(
    rawJson: String,
    request: AiAnalysisRequest,
    providerId: String,
    modelName: String,
    durationMs: Long
): AiAnalysisOutput {
    val json = JSONObject(rawJson)
    val now = System.currentTimeMillis()
    val contentType = ContentType.fromStored(json.optString("contentType"))
    val documentType = request.forcedKind ?: DocumentKind.fromStored(json.optString("documentType"))
    val category = json.optString("category").trim()
        .ifBlank { if (contentType.isVisualOnly && documentType == DocumentKind.OTHER) contentType.defaultCategoryName else documentType.defaultCategoryName }
    val title = json.optString("title").trim().ifBlank {
        request.originalFileName.substringBeforeLast('.').replace('_', ' ').trim()
    }
    val mainSubject = json.optString("mainSubject").trim().ifBlank { null }
    val description = json.optString("description").trim()
    val detectedLanguage = DetectedLanguage.fromStored(json.optString("detectedLanguage"))
    val overallConfidence = json.optDouble("overallConfidence", 0.78).toFloat().coerceIn(0f, 1f)
    val conflictNotes = if (json.isNull("conflictNotes")) null else json.optString("conflictNotes").trim().ifBlank { null }

    // Parse & validate keywords (strict anti-generic filter)
    val rawKeywords = mutableListOf<ValidatedKeyword>()
    val kwArray = json.optJSONArray("keywords")
    if (kwArray != null) {
        for (i in 0 until kwArray.length()) {
            val item = kwArray.optJSONObject(i) ?: continue
            val term = item.optString("term").trim()
            if (term.isNotBlank()) {
                rawKeywords.add(
                    ValidatedKeyword(
                        keyword = term,
                        keywordType = KeywordType.fromStored(item.optString("type")),
                        relevanceScore = item.optDouble("relevance", 0.75).toFloat().coerceIn(0.1f, 1f)
                    )
                )
            }
        }
    }
    val grounding = buildString {
        append(title).append(' ')
        append(mainSubject.orEmpty()).append(' ')
        append(description).append(' ')
        request.pages.forEach { append(it.text).append(' ') }
    }
    val validatedKeywords = KeywordRelevanceValidator.validate(
        candidates = rawKeywords,
        originalFileName = request.originalFileName,
        groundingCorpus = grounding,
        maxKeywords = 15
    )

    // Parse structured fields (only schema-relevant; never force invoice fields onto photos)
    val allowedSpecs = DocumentTypeRegistry.fieldsForContent(contentType, documentType)
        .associateBy { it.key }
    val fields = mutableListOf<ExtractedField>()
    val fieldsArray = json.optJSONArray("extractedFields")
    if (fieldsArray != null) {
        for (i in 0 until fieldsArray.length()) {
            val item = fieldsArray.optJSONObject(i) ?: continue
            val key = item.optString("fieldName").trim()
            if (key.isBlank()) continue
            val spec = allowedSpecs[key]
            val value = if (item.isNull("fieldValue")) null else item.optString("fieldValue").trim().ifBlank { null }
            val sourcePage = if (item.isNull("sourcePage")) null else item.optInt("sourcePage").takeIf { it > 0 }
            val supporting = if (item.isNull("supportingText")) null else item.optString("supportingText").trim().ifBlank { null }
            val conf = if (item.isNull("confidence")) null else item.optDouble("confidence").toFloat().coerceIn(0f, 1f)
            fields.add(
                ExtractedField(
                    documentId = request.documentId,
                    fieldName = key,
                    fieldLabel = spec?.label ?: item.optString("fieldLabel").ifBlank { key.replace('_', ' ') },
                    fieldValue = value,
                    sourcePage = sourcePage ?: if (contentType.isVisualOnly) 1 else null,
                    supportingText = supporting,
                    confidence = conf,
                    verificationStatus = FieldVerificationStatus.AI_SUGGESTED,
                    extractionMethod = FieldExtractionMethod.CLOUD_AI,
                    updatedAt = now
                )
            )
        }
    }

    // Parse visual page analyses
    val visuals = mutableListOf<VisualAnalysisEntry>()
    val vArray = json.optJSONArray("visualPages")
    if (vArray != null) {
        for (i in 0 until vArray.length()) {
            val item = vArray.optJSONObject(i) ?: continue
            val pageNum = item.optInt("pageNumber", 1).coerceAtLeast(1)
            val objs = mutableListOf<String>()
            val objArr = item.optJSONArray("detectedObjects")
            if (objArr != null) {
                for (j in 0 until objArr.length()) {
                    val o = objArr.optString(j).trim()
                    if (o.isNotBlank()) objs.add(o)
                }
            }
            visuals.add(
                VisualAnalysisEntry(
                    documentId = request.documentId,
                    pageNumber = pageNum,
                    mainSubject = item.optString("mainSubject").trim().ifBlank { mainSubject ?: title },
                    visualDescription = item.optString("visualDescription").trim().ifBlank { description },
                    detectedObjects = objs.distinct().take(20),
                    sceneType = if (item.isNull("sceneType")) null else item.optString("sceneType").trim().ifBlank { null },
                    visibleText = if (item.isNull("visibleText")) null else item.optString("visibleText").trim().ifBlank { null },
                    confidence = if (item.isNull("confidence")) overallConfidence else item.optDouble("confidence").toFloat().coerceIn(0f, 1f),
                    providerId = providerId,
                    modelVersion = modelName,
                    createdAt = now
                )
            )
        }
    }

    val status = if (!conflictNotes.isNullOrBlank() || overallConfidence < 0.50f) {
        AiAnalysisStatus.NEEDS_REVIEW
    } else {
        AiAnalysisStatus.COMPLETED
    }

    return AiAnalysisOutput(
        documentType = documentType,
        contentType = contentType,
        mainSubject = mainSubject,
        suggestedCategoryName = category,
        generatedTitle = title,
        summary = description.take(600),
        detailedDescription = description,
        fields = fields,
        keywords = validatedKeywords.map { it.keyword },
        validatedKeywords = validatedKeywords,
        visualAnalyses = visuals,
        overallConfidence = overallConfidence,
        detectedLanguage = detectedLanguage,
        status = status,
        conflictNotes = conflictNotes,
        providerId = providerId,
        modelVersion = modelName,
        processingDurationMs = durationMs
    )
}

/**
 * Production CloudVisionProvider powered by Firebase AI Logic (Gemini multimodal).
 * No hardcoded API keys — authenticated automatically via Firebase App Check.
 */
class FirebaseGeminiVisionProvider : CloudVisionProvider {
    override val providerId: String = PROVIDER_ID
    override val displayName: String = "Gemini Cloud Multimodal AI"
    override val modelVersion: String = PRIMARY_MODEL_NAME
    override val isAvailable: Boolean = true
    override val unavailableReason: String? = null

    private val primaryModel by lazy { createMultimodalModel(PRIMARY_MODEL_NAME, ThinkingLevel.LOW) }
    private val fallbackModel by lazy { createMultimodalModel(FALLBACK_MODEL_NAME, ThinkingLevel.MINIMAL) }

    override fun buildConsentPayload(
        documentId: String,
        documentTitle: String,
        pages: List<AiPageInput>,
        mimeType: String,
        totalPages: Int
    ): CloudConsentPayload {
        val visualPages = MultimodalPageSelector.selectPriorityPages(mimeType, totalPages, pages)
        val excerptBuilder = StringBuilder()
        val includedTextPages = mutableListOf<Int>()
        for (page in pages) {
            if (page.text.isBlank()) continue
            val remaining = MAX_CLOUD_EXCERPT_CHARS - excerptBuilder.length
            if (remaining <= 0) break
            val slice = page.text.trim().take(minOf(remaining, 1_500))
            if (excerptBuilder.isNotEmpty()) excerptBuilder.append("\n\n")
            excerptBuilder.append("[Page ${page.pageNumber}]\n").append(slice)
            includedTextPages.add(page.pageNumber)
        }
        val text = excerptBuilder.toString()
        val estimatedImgBytes = visualPages.size * 140_000L
        val note = when {
            mimeType.startsWith("image/", ignoreCase = true) ->
                "Sends 1 downscaled image preview (max 1024px) plus any OCR text to Gemini via Firebase AI Logic. Your original file stays on-device."
            visualPages.isNotEmpty() ->
                "Sends ${visualPages.size} prioritized downscaled PDF page image(s) (pages ${visualPages.joinToString(", ")}, max 1024px) plus extracted text excerpt. Original PDF stays on-device."
            else ->
                "Sends only the extracted text excerpt below. Original file stays on-device."
        }
        return CloudConsentPayload(
            documentId = documentId,
            documentTitle = documentTitle,
            includedPages = (includedTextPages + visualPages).distinct().sorted(),
            excerptPreview = text,
            totalCharacters = text.length,
            providerName = displayName,
            includesVisualPixels = visualPages.isNotEmpty(),
            imageCount = visualPages.size,
            estimatedBytes = text.length.toLong() + estimatedImgBytes,
            contentSummaryNote = note
        )
    }

    override suspend fun analyze(request: AiAnalysisRequest): Result<AiAnalysisOutput> {
        return Result.failure(SecurityException("Explicit user consent is required before sending content to Cloud Multimodal AI."))
    }

    override suspend fun analyzeWithConsent(
        request: AiAnalysisRequest,
        consentGranted: Boolean
    ): Result<AiAnalysisOutput> = withContext(Dispatchers.IO) {
        if (!consentGranted) {
            return@withContext Result.failure(SecurityException("Cloud analysis cancelled — user consent was not granted."))
        }
        val startMs = System.currentTimeMillis()
        val bitmaps = mutableListOf<Pair<Int, Bitmap>>()
        try {
            val file = request.originalFilePath?.let { File(it) }
            val pagesToRender = request.selectedVisionPages.ifEmpty {
                MultimodalPageSelector.selectPriorityPages(request.mimeType, request.totalPages, request.pages)
            }
            if (file != null && file.exists() && pagesToRender.isNotEmpty()) {
                bitmaps.addAll(loadDownscaledBitmaps(file, request.mimeType, pagesToRender))
            }

            val textSample = buildString {
                request.pages.take(12).forEach { p ->
                    if (p.text.isNotBlank()) {
                        append("[Page ").append(p.pageNumber).append("]\n")
                        append(p.text.take(1_200)).append("\n\n")
                    }
                }
            }.take(MAX_CLOUD_EXCERPT_CHARS)

            val promptContent = content {
                text(
                    buildString {
                        append("Analyze this upload (total pages: ${request.totalPages}, mime: ${request.mimeType}). ")
                        if (request.forcedKind != null) {
                            append("User specified documentType = ${request.forcedKind.name}. ")
                        }
                        append("Return structured JSON following the responseSchema strictly. ")
                        append("Prioritize accurate visual understanding of the attached images alongside any extracted text.\n")
                        if (textSample.isNotBlank()) {
                            append("\nExtracted text excerpt:\n").append(textSample)
                        } else {
                            append("\nNo extracted text was found — rely primarily on visual pixel analysis.")
                        }
                    }
                )
                for ((pNum, bmp) in bitmaps) {
                    text("Attached image for page $pNum:")
                    image(bmp)
                }
            }

            val (rawJson, usedModel) = runGeminiWithFallback(primaryModel, fallbackModel) { model, _ ->
                val buffer = StringBuilder()
                model.generateContentStream(promptContent).collect { chunk ->
                    buffer.append(chunk.text.orEmpty())
                }
                buffer.toString()
            }

            if (rawJson.isBlank()) {
                return@withContext Result.failure(IllegalStateException("Gemini returned an empty response."))
            }

            val durationMs = System.currentTimeMillis() - startMs
            Result.success(
                parseMultimodalJson(
                    rawJson = rawJson,
                    request = request,
                    providerId = providerId,
                    modelName = usedModel,
                    durationMs = durationMs
                )
            )
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Cloud multimodal analysis timed out", e)
            Result.failure(Exception("Cloud analysis timed out. Please retry or keep local results."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Cloud multimodal analysis failed", e)
            Result.failure(e)
        } finally {
            bitmaps.forEach { (_, bmp) -> runCatching { if (!bmp.isRecycled) bmp.recycle() } }
        }
    }

    companion object {
        const val PROVIDER_ID = "GEMINI_CLOUD_MULTIMODAL"
    }
}

/**
 * Production CloudTextAIProvider powered by Firebase AI Logic (Gemini) for text-only documents (DOCX/XLSX).
 */
class FirebaseGeminiTextProvider : CloudTextAIProvider {
    override val providerId: String = PROVIDER_ID
    override val displayName: String = "Gemini Cloud Text AI"
    override val modelVersion: String = PRIMARY_MODEL_NAME
    override val isAvailable: Boolean = true
    override val unavailableReason: String? = null

    private val primaryModel by lazy { createMultimodalModel(PRIMARY_MODEL_NAME, ThinkingLevel.LOW) }
    private val fallbackModel by lazy { createMultimodalModel(FALLBACK_MODEL_NAME, ThinkingLevel.MINIMAL) }

    override fun buildConsentPayload(
        documentId: String,
        documentTitle: String,
        pages: List<AiPageInput>,
        mimeType: String,
        totalPages: Int
    ): CloudConsentPayload {
        val excerptBuilder = StringBuilder()
        val included = mutableListOf<Int>()
        for (page in pages) {
            if (page.text.isBlank()) continue
            val remaining = MAX_CLOUD_EXCERPT_CHARS - excerptBuilder.length
            if (remaining <= 0) break
            val slice = page.text.trim().take(minOf(remaining, 1_500))
            if (excerptBuilder.isNotEmpty()) excerptBuilder.append("\n\n")
            excerptBuilder.append("[Page ${page.pageNumber}]\n").append(slice)
            included.add(page.pageNumber)
        }
        val text = excerptBuilder.toString()
        return CloudConsentPayload(
            documentId = documentId,
            documentTitle = documentTitle,
            includedPages = included,
            excerptPreview = text,
            totalCharacters = text.length,
            providerName = displayName,
            includesVisualPixels = false,
            imageCount = 0,
            estimatedBytes = text.length.toLong(),
            contentSummaryNote = "Sends only extracted text excerpt to Gemini via Firebase AI Logic. Original file stays on-device."
        )
    }

    override suspend fun analyze(request: AiAnalysisRequest): Result<AiAnalysisOutput> {
        return Result.failure(SecurityException("Explicit user consent is required before sending text to Cloud AI."))
    }

    override suspend fun analyzeWithConsent(
        request: AiAnalysisRequest,
        consentGranted: Boolean
    ): Result<AiAnalysisOutput> = withContext(Dispatchers.IO) {
        if (!consentGranted) {
            return@withContext Result.failure(SecurityException("Cloud analysis cancelled — user consent was not granted."))
        }
        val startMs = System.currentTimeMillis()
        try {
            val textSample = buildString {
                request.pages.take(15).forEach { p ->
                    if (p.text.isNotBlank()) {
                        append("[Page ").append(p.pageNumber).append("]\n")
                        append(p.text.take(1_200)).append("\n\n")
                    }
                }
            }.take(MAX_CLOUD_EXCERPT_CHARS)
            if (textSample.isBlank()) {
                return@withContext Result.failure(IllegalStateException("No extracted text available for Cloud Text AI."))
            }
            val prompt = "Analyze this document (total sections/pages: ${request.totalPages}, mime: ${request.mimeType}). " +
                "Return structured JSON strictly following the responseSchema.\n\n$textSample"

            val (rawJson, usedModel) = runGeminiWithFallback(primaryModel, fallbackModel) { model, _ ->
                val buffer = StringBuilder()
                model.generateContentStream(prompt).collect { chunk ->
                    buffer.append(chunk.text.orEmpty())
                }
                buffer.toString()
            }
            if (rawJson.isBlank()) {
                return@withContext Result.failure(IllegalStateException("Gemini returned an empty response."))
            }
            Result.success(
                parseMultimodalJson(
                    rawJson = rawJson,
                    request = request,
                    providerId = providerId,
                    modelName = usedModel,
                    durationMs = System.currentTimeMillis() - startMs
                )
            )
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Cloud text analysis timed out", e)
            Result.failure(Exception("Cloud text analysis timed out. Please retry."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Cloud text analysis failed", e)
            Result.failure(e)
        }
    }

    companion object {
        const val PROVIDER_ID = "GEMINI_CLOUD_TEXT"
    }
}
