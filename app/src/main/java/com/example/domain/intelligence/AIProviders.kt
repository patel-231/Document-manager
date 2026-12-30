package com.example.domain.intelligence

import com.example.domain.model.AiAnalysisStatus
import com.example.domain.model.AiProviderMode
import com.example.domain.model.DetectedLanguage
import com.example.domain.model.DocumentKind
import com.example.domain.model.ExtractedField
import com.example.domain.model.PageExtractionMethod
import com.example.domain.model.PageOcrStatus

/**
 * Lightweight per-page snapshot passed to AI providers.
 * Streams through pages in bounded chunks to avoid loading huge PDFs into memory at once.
 */
data class AiPageInput(
    val pageNumber: Int,
    val text: String,
    val extractionMethod: PageExtractionMethod = PageExtractionMethod.NATIVE_PDF,
    val ocrStatus: PageOcrStatus = PageOcrStatus.COMPLETED,
    val ocrConfidence: Float? = null
)

data class AiAnalysisRequest(
    val documentId: String,
    val originalFileName: String,
    val totalPages: Int,
    val pages: List<AiPageInput>,
    val forcedKind: DocumentKind? = null
)

data class AiAnalysisOutput(
    val documentType: DocumentKind,
    val suggestedCategoryName: String,
    val generatedTitle: String,
    val summary: String,
    val fields: List<ExtractedField>,
    val keywords: List<String>,
    val overallConfidence: Float,
    val detectedLanguage: DetectedLanguage,
    val status: AiAnalysisStatus,
    val conflictNotes: String?,
    val providerId: String,
    val modelVersion: String
)

/**
 * Explicit consent payload shown to the user before ANY optional cloud AI call.
 * Contains ONLY minimal extracted text snippets — NEVER the original PDF or image bytes.
 */
data class CloudConsentPayload(
    val documentId: String,
    val documentTitle: String,
    val includedPages: List<Int>,
    val excerptPreview: String,
    val totalCharacters: Int,
    val providerName: String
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

interface CloudAIProvider : AIProvider {
    /**
     * Builds the exact minimal text preview that would be sent to the cloud backend
     * so the user can review and explicitly approve or reject before transmission.
     */
    fun buildConsentPayload(
        documentId: String,
        documentTitle: String,
        pages: List<AiPageInput>
    ): CloudConsentPayload

    /**
     * Runs cloud analysis ONLY after explicit one-time user consent for this payload.
     */
    suspend fun analyzeWithConsent(
        request: AiAnalysisRequest,
        consentGranted: Boolean
    ): Result<AiAnalysisOutput>
}

/**
 * Honest default CloudAIProvider stub used when no secure cloud backend is configured.
 * Never invents fake results, never transmits data, never embeds hardcoded API keys.
 */
class UnconfiguredCloudAIProvider : CloudAIProvider {
    override val providerId: String = "CLOUD_UNCONFIGURED"
    override val displayName: String = "Optional Cloud AI"
    override val modelVersion: String = "none"
    override val isAvailable: Boolean = false
    override val unavailableReason: String =
        "No secure cloud backend is connected in this build. Local on-device AI continues to run privately offline."

    override fun buildConsentPayload(
        documentId: String,
        documentTitle: String,
        pages: List<AiPageInput>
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
            providerName = displayName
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
 * Selects the active AI provider according to user privacy mode, device capability,
 * explicit consent, and task requirements. Always falls back safely to LocalAIProvider.
 */
class AIProviderManager(
    val localProvider: LocalAIProvider,
    val cloudProvider: CloudAIProvider
) {
    fun buildCloudConsentPayload(
        documentId: String,
        documentTitle: String,
        pages: List<AiPageInput>
    ): CloudConsentPayload = cloudProvider.buildConsentPayload(documentId, documentTitle, pages)

    suspend fun analyzeDocument(
        request: AiAnalysisRequest,
        mode: AiProviderMode,
        preferCloudWithConsent: Boolean = false
    ): Result<AiAnalysisOutput> {
        if (preferCloudWithConsent &&
            mode == AiProviderMode.ASK_BEFORE_CLOUD &&
            cloudProvider.isAvailable
        ) {
            val cloudResult = cloudProvider.analyzeWithConsent(request, consentGranted = true)
            if (cloudResult.isSuccess) return cloudResult
        }
        return localProvider.analyze(request)
    }
}
