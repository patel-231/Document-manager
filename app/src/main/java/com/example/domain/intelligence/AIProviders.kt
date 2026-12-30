package com.example.domain.intelligence

import com.example.domain.model.AiAnalysisStatus
import com.example.domain.model.AiProviderMode
import com.example.domain.model.ContentType
import com.example.domain.model.DetectedLanguage
import com.example.domain.model.DocumentKind
import com.example.domain.model.ExtractedField
import com.example.domain.model.PageExtractionMethod
import com.example.domain.model.PageOcrStatus
import com.example.domain.model.ValidatedKeyword
import com.example.domain.model.VisualAnalysisEntry

/**
 * Lightweight per-page snapshot passed to AI providers.
 * Streams through pages in bounded chunks to avoid loading huge PDFs into memory at once.
 */
data class AiPageInput(
    val pageNumber: Int,
    val text: String,
    val extractionMethod: PageExtractionMethod = PageExtractionMethod.NATIVE_PDF,
    val ocrStatus: PageOcrStatus = PageOcrStatus.COMPLETED,
    val ocrConfidence: Float? = null,
    val widthPx: Int? = null,
    val heightPx: Int? = null
)

data class AiAnalysisRequest(
    val documentId: String,
    val originalFileName: String,
    val mimeType: String = "application/pdf",
    val totalPages: Int,
    val pages: List<AiPageInput>,
    val originalFilePath: String? = null,
    val selectedVisionPages: List<Int> = emptyList(),
    val forcedKind: DocumentKind? = null
)

data class AiAnalysisOutput(
    val documentType: DocumentKind,
    val contentType: ContentType = ContentType.DOCUMENT,
    val mainSubject: String? = null,
    val suggestedCategoryName: String,
    val generatedTitle: String,
    val summary: String,
    val detailedDescription: String = summary,
    val fields: List<ExtractedField>,
    val keywords: List<String>,
    val validatedKeywords: List<ValidatedKeyword> = emptyList(),
    val visualAnalyses: List<VisualAnalysisEntry> = emptyList(),
    val overallConfidence: Float,
    val detectedLanguage: DetectedLanguage,
    val status: AiAnalysisStatus,
    val conflictNotes: String?,
    val providerId: String,
    val modelVersion: String,
    val processingDurationMs: Long = 0L,
    val errorCode: String? = null
)

/**
 * Explicit consent payload shown to the user before ANY optional cloud AI call.
 * Shows the exact pages/images and text excerpt that will be sent.
 */
data class CloudConsentPayload(
    val documentId: String,
    val documentTitle: String,
    val includedPages: List<Int>,
    val excerptPreview: String,
    val totalCharacters: Int,
    val providerName: String,
    val includesVisualPixels: Boolean = false,
    val imageCount: Int = 0,
    val estimatedBytes: Long = 0L,
    val contentSummaryNote: String = ""
)

interface AIProvider {
    val providerId: String
    val displayName: String
    val modelVersion: String
    val isAvailable: Boolean
    val unavailableReason: String?

    suspend fun analyze(request: AiAnalysisRequest): Result<AiAnalysisOutput>
}

interface LocalAIProvider : AIProvider {
    val supportsOffline: Boolean
        get() = true
}

interface LocalTextAIProvider : LocalAIProvider

interface LocalVisionProvider {
    val providerId: String
    val displayName: String
    val modelVersion: String
    val isAvailable: Boolean

    suspend fun inspectVisualMetadata(request: AiAnalysisRequest): List<VisualAnalysisEntry>
}

interface CloudAIProvider : AIProvider {
    fun buildConsentPayload(
        documentId: String,
        documentTitle: String,
        pages: List<AiPageInput>,
        mimeType: String = "application/pdf",
        totalPages: Int = pages.size.coerceAtLeast(1)
    ): CloudConsentPayload

    suspend fun analyzeWithConsent(
        request: AiAnalysisRequest,
        consentGranted: Boolean
    ): Result<AiAnalysisOutput>
}

interface CloudTextAIProvider : CloudAIProvider

interface CloudVisionProvider : CloudAIProvider

/**
 * Selects a small, high-signal set of pages for optional cloud vision analysis so
 * 70+ page scanned PDFs never upload every page unnecessarily.
 */
object MultimodalPageSelector {
    const val MAX_CLOUD_VISION_PAGES = 3

    fun selectPriorityPages(
        mimeType: String,
        totalPages: Int,
        pages: List<AiPageInput>
    ): List<Int> {
        if (mimeType.startsWith("image/", ignoreCase = true)) {
            return listOf(1)
        }
        if (!mimeType.equals("application/pdf", ignoreCase = true)) {
            return emptyList()
        }
        val safeTotal = totalPages.coerceAtLeast(pages.maxOfOrNull { it.pageNumber } ?: 1)
        if (safeTotal <= MAX_CLOUD_VISION_PAGES) {
            return (1..safeTotal).toList()
        }
        val selected = LinkedHashSet<Int>()
        // 1. Cover / first page usually contains title, header, photo, or invoice metadata
        selected.add(1)
        // 2. Lowest-text page (likely diagram, chart, photo, or poorly OCR'd visual page)
        val visualCandidate = pages
            .filter { it.pageNumber in 2 until safeTotal }
            .minByOrNull { it.text.trim().length }
            ?.pageNumber ?: (safeTotal / 2).coerceAtLeast(2)
        selected.add(visualCandidate)
        // 3. Final page often holds totals, signatures, or concluding summary
        selected.add(safeTotal)
        return selected.take(MAX_CLOUD_VISION_PAGES).sorted()
    }
}

/**
 * Honest stub CloudAIProvider retained for unit tests or offline-only builds.
 * Never fabricates results or embeds API keys.
 */
class UnconfiguredCloudAIProvider : CloudVisionProvider, CloudTextAIProvider {
    override val providerId: String = "CLOUD_UNCONFIGURED"
    override val displayName: String = "Optional Cloud AI"
    override val modelVersion: String = "none"
    override val isAvailable: Boolean = false
    override val unavailableReason: String =
        "No secure cloud backend is connected in this build. Local on-device AI continues to run privately offline."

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
        val visualPages = MultimodalPageSelector.selectPriorityPages(mimeType, totalPages, pages)
        return CloudConsentPayload(
            documentId = documentId,
            documentTitle = documentTitle,
            includedPages = (included + visualPages).distinct().sorted(),
            excerptPreview = text,
            totalCharacters = text.length,
            providerName = displayName,
            includesVisualPixels = visualPages.isNotEmpty(),
            imageCount = visualPages.size,
            estimatedBytes = text.length.toLong() + (visualPages.size * 140_000L),
            contentSummaryNote = if (visualPages.isNotEmpty()) {
                "Would send ${visualPages.size} downscaled preview image(s) (max 1024px) plus extracted text excerpt."
            } else {
                "Would send only extracted text excerpt."
            }
        )
    }

    override suspend fun analyze(request: AiAnalysisRequest): Result<AiAnalysisOutput> {
        return Result.failure(IllegalStateException(unavailableReason))
    }

    override suspend fun analyzeWithConsent(
        request: AiAnalysisRequest,
        consentGranted: Boolean
    ): Result<AiAnalysisOutput> {
        if (!consentGranted) {
            return Result.failure(SecurityException("Cloud analysis cancelled — user consent was not granted."))
        }
        return Result.failure(IllegalStateException(unavailableReason))
    }

    companion object {
        const val MAX_CLOUD_EXCERPT_CHARS = 6_000
    }
}

/**
 * Coordinates LocalVisionProvider, LocalTextAIProvider, CloudVisionProvider, and CloudTextAIProvider.
 * Strict local-first privacy: never calls cloud providers unless consent is explicitly granted.
 */
class AIProviderManager(
    val localProvider: LocalTextAIProvider,
    val localVisionProvider: LocalVisionProvider? = null,
    val cloudVisionProvider: CloudVisionProvider,
    val cloudTextProvider: CloudTextAIProvider? = null
) {
    // Compatibility alias for existing callers
    val cloudProvider: CloudAIProvider get() = cloudVisionProvider

    fun buildCloudConsentPayload(
        documentId: String,
        documentTitle: String,
        pages: List<AiPageInput>,
        mimeType: String = "application/pdf",
        totalPages: Int = pages.size.coerceAtLeast(1)
    ): CloudConsentPayload = cloudVisionProvider.buildConsentPayload(
        documentId = documentId,
        documentTitle = documentTitle,
        pages = pages,
        mimeType = mimeType,
        totalPages = totalPages
    )

    suspend fun analyzeDocument(
        request: AiAnalysisRequest,
        mode: AiProviderMode,
        preferCloudWithConsent: Boolean = false
    ): Result<AiAnalysisOutput> {
        val isVisualInput = request.mimeType.startsWith("image/", ignoreCase = true) ||
            request.mimeType.equals("application/pdf", ignoreCase = true)

        if (preferCloudWithConsent && mode == AiProviderMode.ASK_BEFORE_CLOUD) {
            if (isVisualInput && cloudVisionProvider.isAvailable && !request.originalFilePath.isNullOrBlank()) {
                val visionResult = cloudVisionProvider.analyzeWithConsent(request, consentGranted = true)
                if (visionResult.isSuccess) return visionResult
                // Surface genuine cloud error transparently when user explicitly tapped Cloud AI
                return visionResult
            }
            val textCloud = cloudTextProvider
            if (textCloud != null && textCloud.isAvailable) {
                return textCloud.analyzeWithConsent(request, consentGranted = true)
            }
            return Result.failure(
                IllegalStateException(
                    cloudVisionProvider.unavailableReason
                        ?: "Cloud AI is not available right now. Local AI remains active."
                )
            )
        }

        val localResult = localProvider.analyze(request)
        val localVision = localVisionProvider
        if (localResult.isSuccess && localVision != null) {
            val base = localResult.getOrThrow()
            val localVisual = runCatching { localVision.inspectVisualMetadata(request) }
                .getOrDefault(emptyList())
            val contentType = when {
                request.mimeType.startsWith("image/", ignoreCase = true) &&
                    base.documentType == DocumentKind.OTHER -> ContentType.OTHER_IMAGE
                request.mimeType.equals("application/pdf", ignoreCase = true) &&
                    localVisual.isNotEmpty() &&
                    request.pages.any { it.text.isBlank() } -> ContentType.MIXED_PDF
                else -> base.contentType
            }
            return Result.success(
                base.copy(
                    contentType = contentType,
                    visualAnalyses = base.visualAnalyses.ifEmpty { localVisual }
                )
            )
        }
        return localResult
    }
}
