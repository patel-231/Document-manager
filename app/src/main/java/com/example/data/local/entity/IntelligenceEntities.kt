package com.example.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "document_intelligence",
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["document_id"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = CategoryEntity::class,
            parentColumns = ["id"],
            childColumns = ["category_id"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [
        Index(value = ["document_id"], unique = true),
        Index(value = ["category_id"]),
        Index(value = ["processing_status"])
    ]
)
data class DocumentIntelligenceEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "document_id") val documentId: String,
    @ColumnInfo(name = "document_type") val documentType: String,
    @ColumnInfo(name = "document_type_user_edited") val documentTypeUserEdited: Boolean = false,
    @ColumnInfo(name = "generated_title") val generatedTitle: String? = null,
    @ColumnInfo(name = "generated_title_user_edited") val generatedTitleUserEdited: Boolean = false,
    @ColumnInfo(name = "category_id") val categoryId: String? = null,
    @ColumnInfo(name = "category_user_edited") val categoryUserEdited: Boolean = false,
    val summary: String = "",
    @ColumnInfo(name = "processing_status") val processingStatus: String = "WAITING",
    @ColumnInfo(name = "overall_confidence") val overallConfidence: Float? = null,
    @ColumnInfo(name = "detected_language") val detectedLanguage: String = "UNKNOWN",
    @ColumnInfo(name = "conflict_notes") val conflictNotes: String? = null,
    @ColumnInfo(name = "ai_provider") val aiProvider: String = "LOCAL_RULE_ENGINE",
    @ColumnInfo(name = "model_version") val modelVersion: String = "phase3a-local-1.0",
    @ColumnInfo(name = "error_message") val errorMessage: String? = null,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long
)

@Entity(
    tableName = "extracted_fields",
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
        Index(value = ["document_id", "field_name"], unique = true),
        Index(value = ["verification_status"])
    ]
)
data class ExtractedFieldEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    @ColumnInfo(name = "document_id") val documentId: String,
    @ColumnInfo(name = "field_name") val fieldName: String,
    @ColumnInfo(name = "field_label") val fieldLabel: String,
    @ColumnInfo(name = "field_value") val fieldValue: String? = null,
    @ColumnInfo(name = "source_page") val sourcePage: Int? = null,
    @ColumnInfo(name = "supporting_text") val supportingText: String? = null,
    val confidence: Float? = null,
    @ColumnInfo(name = "verification_status") val verificationStatus: String = "AI_SUGGESTED",
    @ColumnInfo(name = "extraction_method") val extractionMethod: String = "LOCAL_PATTERN",
    @ColumnInfo(name = "has_conflict") val hasConflict: Boolean = false,
    @ColumnInfo(name = "conflict_candidates") val conflictCandidates: String? = null,
    @ColumnInfo(name = "updated_at") val updatedAt: Long
)

@Entity(
    tableName = "document_keywords",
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
        Index(value = ["document_id", "keyword"], unique = true)
    ]
)
data class DocumentKeywordEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    @ColumnInfo(name = "document_id") val documentId: String,
    val keyword: String
)
