package com.example.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "categories",
    indices = [Index(value = ["name"], unique = true)]
)
data class CategoryEntity(
    @PrimaryKey val id: String,
    val name: String,
    @ColumnInfo(name = "color_key") val colorKey: String,
    @ColumnInfo(name = "is_system") val isSystem: Boolean = false,
    @ColumnInfo(name = "created_at") val createdAt: Long = 0L
)

@Entity(
    tableName = "documents",
    foreignKeys = [
        ForeignKey(
            entity = CategoryEntity::class,
            parentColumns = ["id"],
            childColumns = ["category_id"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [
        Index(value = ["sha256_hash"], unique = true),
        Index(value = ["category_id"]),
        Index(value = ["uploaded_at"])
    ]
)
data class DocumentEntity(
    @PrimaryKey val id: String,
    val title: String,
    @ColumnInfo(name = "original_file_name") val originalFileName: String,
    @ColumnInfo(name = "stored_relative_path") val storedRelativePath: String,
    @ColumnInfo(name = "mime_type") val mimeType: String,
    @ColumnInfo(name = "file_size_bytes") val fileSizeBytes: Long,
    @ColumnInfo(name = "sha256_hash") val sha256Hash: String,
    @ColumnInfo(name = "page_count") val pageCount: Int = 0,
    @ColumnInfo(name = "category_id") val categoryId: String,
    @ColumnInfo(name = "extraction_status") val extractionStatus: String,
    @ColumnInfo(name = "extraction_note") val extractionNote: String? = null,
    @ColumnInfo(name = "uploaded_at") val uploadedAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "source_uri_string") val sourceUriString: String? = null
)

@Entity(
    tableName = "document_pages",
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["document_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["document_id", "page_number"], unique = true),
        Index(value = ["document_id"])
    ]
)
data class DocumentPageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "document_id") val documentId: String,
    @ColumnInfo(name = "page_number") val pageNumber: Int,
    @ColumnInfo(name = "extracted_text") val extractedText: String,
    @ColumnInfo(name = "is_manual_entry") val isManualEntry: Boolean = false,
    @ColumnInfo(name = "width_px") val widthPx: Int? = null,
    @ColumnInfo(name = "height_px") val heightPx: Int? = null,
    @ColumnInfo(name = "extraction_method") val extractionMethod: String = "NATIVE_PDF",
    @ColumnInfo(name = "ocr_status") val ocrStatus: String = "COMPLETED",
    @ColumnInfo(name = "ocr_confidence") val ocrConfidence: Float? = null,
    @ColumnInfo(name = "watermark_status") val watermarkStatus: String = "NONE",
    @ColumnInfo(name = "detected_watermark_text") val detectedWatermarkText: String? = null,
    @ColumnInfo(name = "processing_error") val processingError: String? = null
)

/**
 * SQLite FTS4 virtual table backed by document_pages.
 * FTS4 is chosen for universal support across Android API 24-37 (including devices without FTS5).
 * Room automatically maintains sync triggers with document_pages.
 */
@Fts4(contentEntity = DocumentPageEntity::class)
@Entity(tableName = "document_pages_fts")
data class DocumentPageFtsEntity(
    @ColumnInfo(name = "extracted_text") val extractedText: String
)

@Entity(
    tableName = "document_metadata",
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["document_id"],
            onDelete = ForeignKey.CASCADE
        )
    ]
)
data class DocumentMetadataEntity(
    @PrimaryKey
    @ColumnInfo(name = "document_id") val documentId: String,
    @ColumnInfo(name = "detected_type") val detectedType: String? = null,
    @ColumnInfo(name = "suggested_title") val suggestedTitle: String? = null,
    val keywords: String = "",
    @ColumnInfo(name = "detected_dates") val detectedDates: String = "",
    @ColumnInfo(name = "reference_numbers") val referenceNumbers: String = "",
    @ColumnInfo(name = "image_width_px") val imageWidthPx: Int? = null,
    @ColumnInfo(name = "image_height_px") val imageHeightPx: Int? = null,
    @ColumnInfo(name = "captured_date") val capturedDate: String? = null,
    val notes: String = ""
)

@Entity(
    tableName = "processing_jobs",
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["document_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["document_id"]),
        Index(value = ["status"]),
        Index(value = ["created_at"])
    ]
)
data class ProcessingJobEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "document_id") val documentId: String,
    @ColumnInfo(name = "document_title") val documentTitle: String,
    val status: String,
    val progress: Float,
    val message: String,
    @ColumnInfo(name = "total_pages") val totalPages: Int = 0,
    @ColumnInfo(name = "processed_pages") val processedPages: Int = 0,
    @ColumnInfo(name = "start_time") val startTime: Long? = null,
    @ColumnInfo(name = "completion_time") val completionTime: Long? = null,
    @ColumnInfo(name = "error_details") val errorDetails: String? = null,
    @ColumnInfo(name = "retry_count") val retryCount: Int = 0,
    @ColumnInfo(name = "batch_id") val batchId: String? = null,
    @ColumnInfo(name = "file_size_bytes") val fileSizeBytes: Long = 0L,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long
)
