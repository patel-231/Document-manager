package com.example.domain.model

import android.net.Uri

enum class ExtractionStatus(val label: String) {
    PENDING("Pending"),
    PROCESSING("Extracting"),
    COMPLETED("Indexed"),
    NO_TEXT_FOUND("No embedded text"),
    FAILED("Failed")
}

enum class JobStatus(val label: String) {
    WAITING("Waiting"),
    PREPARING("Preparing"),
    EXTRACTING("Extracting"),
    COMPLETED("Completed"),
    FAILED("Failed"),
    CANCELLED("Cancelled");

    val isActive: Boolean
        get() = this == WAITING || this == PREPARING || this == EXTRACTING

    companion object {
        fun fromStored(raw: String): JobStatus = when (raw.uppercase()) {
            "QUEUED", "WAITING" -> WAITING
            "PREPARING" -> PREPARING
            "RUNNING", "EXTRACTING" -> EXTRACTING
            "COMPLETED" -> COMPLETED
            "FAILED" -> FAILED
            "CANCELLED", "CANCELED" -> CANCELLED
            else -> WAITING
        }
    }
}

enum class DocumentType(val label: String) {
    PDF("PDF"),
    IMAGE("Image"),
    DOCX("DOCX"),
    XLSX("XLSX"),
    OTHER("File");

    companion object {
        fun fromMime(mimeType: String): DocumentType = when {
            mimeType.equals("application/pdf", ignoreCase = true) -> PDF
            mimeType.startsWith("image/", ignoreCase = true) -> IMAGE
            mimeType.contains("wordprocessingml", ignoreCase = true) ||
                mimeType.equals("application/msword", ignoreCase = true) -> DOCX
            mimeType.contains("spreadsheetml", ignoreCase = true) ||
                mimeType.equals("application/vnd.ms-excel", ignoreCase = true) -> XLSX
            else -> OTHER
        }
    }
}

enum class ThemePreference(val label: String) {
    SYSTEM("System"),
    LIGHT("Light"),
    DARK("Dark")
}

enum class DateFilter(val label: String) {
    ALL("Any date"),
    TODAY("Today"),
    LAST_7_DAYS("Last 7 days"),
    LAST_30_DAYS("Last 30 days"),
    THIS_YEAR("This year")
}

data class Category(
    val id: String,
    val name: String,
    val colorKey: String,
    val isSystem: Boolean = false,
    val documentCount: Int = 0
)

data class Document(
    val id: String,
    val title: String,
    val originalFileName: String,
    val storedRelativePath: String,
    val mimeType: String,
    val fileSizeBytes: Long,
    val sha256Hash: String,
    val pageCount: Int,
    val categoryId: String,
    val categoryName: String,
    val extractionStatus: ExtractionStatus,
    val extractionNote: String? = null,
    val uploadedAt: Long,
    val updatedAt: Long,
    val sourceUriString: String? = null,
    val documentType: DocumentType = DocumentType.fromMime(mimeType)
)

enum class PageExtractionMethod(val label: String) {
    NATIVE_PDF("Native"),
    OCR("OCR"),
    HYBRID("Hybrid"),
    MANUAL("Manual"),
    OFFICE_XML("Office")
}

enum class PageOcrStatus(val label: String) {
    PENDING("Pending"),
    COMPLETED("Completed"),
    LOW_CONFIDENCE("Low confidence"),
    FAILED("Failed"),
    SKIPPED("Native text")
}

enum class WatermarkStatus(val label: String) {
    NONE("None"),
    POSSIBLE("Possible watermark"),
    CONFIRMED_REMOVED("Watermark removed")
}

data class DocumentPage(
    val id: Long = 0,
    val documentId: String,
    val pageNumber: Int,
    val extractedText: String,
    val isManualEntry: Boolean = false,
    val widthPx: Int? = null,
    val heightPx: Int? = null,
    val extractionMethod: PageExtractionMethod = PageExtractionMethod.NATIVE_PDF,
    val ocrStatus: PageOcrStatus = PageOcrStatus.COMPLETED,
    val ocrConfidence: Float? = null,
    val watermarkStatus: WatermarkStatus = WatermarkStatus.NONE,
    val detectedWatermarkText: String? = null,
    val processingError: String? = null
)

data class DocumentMetadata(
    val documentId: String,
    val detectedType: String? = null,
    val suggestedTitle: String? = null,
    val keywords: String = "",
    val detectedDates: String = "",
    val referenceNumbers: String = "",
    val imageWidthPx: Int? = null,
    val imageHeightPx: Int? = null,
    val capturedDate: String? = null,
    val notes: String = ""
)

data class ProcessingJob(
    val id: String,
    val documentId: String,
    val documentTitle: String,
    val status: JobStatus,
    val progress: Float,
    val message: String,
    val totalPages: Int = 0,
    val processedPages: Int = 0,
    val startTime: Long? = null,
    val completionTime: Long? = null,
    val errorDetails: String? = null,
    val retryCount: Int = 0,
    val batchId: String? = null,
    val fileSizeBytes: Long = 0L,
    val createdAt: Long,
    val updatedAt: Long
)

data class ProcessingQueueSummary(
    val activeJob: ProcessingJob? = null,
    val waitingCount: Int = 0,
    val runningCount: Int = 0,
    val completedCount: Int = 0,
    val failedCount: Int = 0,
    val cancelledCount: Int = 0,
    val totalCount: Int = 0,
    val overallProgress: Float = 0f
) {
    val pendingCount: Int get() = waitingCount + runningCount
    val isBusy: Boolean get() = pendingCount > 0
}

data class DocumentDetail(
    val document: Document,
    val pages: List<DocumentPage>,
    val metadata: DocumentMetadata?,
    val latestJob: ProcessingJob?,
    val intelligenceBundle: DocumentIntelligenceBundle = DocumentIntelligenceBundle()
)

data class UploadProgress(
    val currentFileIndex: Int,
    val totalFiles: Int,
    val currentFileName: String,
    val isRunning: Boolean
)

data class UploadSummary(
    val importedCount: Int,
    val duplicateFiles: List<String>,
    val failedFiles: List<String>
)

data class SearchFilter(
    val query: String = "",
    val categoryId: String? = null,
    val dateFilter: DateFilter = DateFilter.ALL,
    val exactPhraseOnly: Boolean = false
)

data class SearchResultItem(
    val document: Document,
    val matchedPageNumber: Int?,
    val snippet: String,
    val matchSource: String
)

data class StorageStats(
    val totalDocuments: Int,
    val addedToday: Int,
    val totalBytes: Long,
    val totalPagesIndexed: Int,
    val pdfCount: Int,
    val imageCount: Int,
    val pendingJobsCount: Int
)

data class IntegrityReport(
    val checkedCount: Int,
    val validCount: Int,
    val missingCount: Int,
    val corruptedFiles: List<String>,
    val checkedAt: Long
)

data class BackupSummary(
    val exportedDocuments: Int,
    val totalBytes: Long
)

data class RestoreSummary(
    val restoredDocuments: Int,
    val skippedDuplicates: Int,
    val failedDocuments: Int
)

data class ImportRequest(
    val uri: Uri,
    val displayName: String,
    val mimeType: String
)
