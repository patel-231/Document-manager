package com.example.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.example.data.local.entity.AiProcessingLogEntity
import com.example.data.local.entity.DocumentIntelligenceEntity
import com.example.data.local.entity.DocumentKeywordEntity
import com.example.data.local.entity.ExtractedFieldEntity
import com.example.data.local.entity.VisualAnalysisEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface DocumentIntelligenceDao {
    @Query("SELECT * FROM document_intelligence WHERE document_id = :documentId LIMIT 1")
    fun observeByDocumentId(documentId: String): Flow<DocumentIntelligenceEntity?>

    @Query("SELECT * FROM document_intelligence WHERE document_id = :documentId LIMIT 1")
    suspend fun getByDocumentId(documentId: String): DocumentIntelligenceEntity?

    @Query("SELECT * FROM document_intelligence")
    suspend fun getAll(): List<DocumentIntelligenceEntity>

    @Query("SELECT * FROM document_intelligence WHERE processing_status IN ('WAITING', 'ANALYZING', 'FAILED')")
    suspend fun getPendingOrFailed(): List<DocumentIntelligenceEntity>

    @Query("SELECT COUNT(*) FROM document_intelligence WHERE dataset_consent = 1")
    fun observeConsentedDatasetCount(): Flow<Int>

    @Query("UPDATE document_intelligence SET processing_status = :status, error_message = :errorMessage, updated_at = :updatedAt WHERE document_id = :documentId")
    suspend fun updateStatus(documentId: String, status: String, errorMessage: String?, updatedAt: Long)

    @Query("UPDATE document_intelligence SET cloud_sync_status = :syncStatus, updated_at = :updatedAt WHERE document_id = :documentId")
    suspend fun updateCloudSyncStatus(documentId: String, syncStatus: String, updatedAt: Long)

    @Query("UPDATE document_intelligence SET dataset_consent = :consent, updated_at = :updatedAt WHERE document_id = :documentId")
    suspend fun updateDatasetConsent(documentId: String, consent: Boolean, updatedAt: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(intelligence: DocumentIntelligenceEntity)

    @Query("DELETE FROM document_intelligence WHERE document_id = :documentId")
    suspend fun deleteByDocumentId(documentId: String)
}

@Dao
interface ExtractedFieldDao {
    @Query("SELECT * FROM extracted_fields WHERE document_id = :documentId ORDER BY id ASC")
    fun observeByDocumentId(documentId: String): Flow<List<ExtractedFieldEntity>>

    @Query("SELECT * FROM extracted_fields WHERE document_id = :documentId ORDER BY id ASC")
    suspend fun getByDocumentId(documentId: String): List<ExtractedFieldEntity>

    @Query("SELECT * FROM extracted_fields WHERE document_id = :documentId AND field_name = :fieldName LIMIT 1")
    suspend fun getField(documentId: String, fieldName: String): ExtractedFieldEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(field: ExtractedFieldEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(fields: List<ExtractedFieldEntity>)

    @Query("DELETE FROM extracted_fields WHERE document_id = :documentId AND verification_status = 'AI_SUGGESTED'")
    suspend fun deleteUnverifiedForDocument(documentId: String)

    @Query("DELETE FROM extracted_fields WHERE document_id = :documentId")
    suspend fun deleteAllForDocument(documentId: String)
}

@Dao
interface DocumentKeywordDao {
    @Query("SELECT * FROM document_keywords WHERE document_id = :documentId ORDER BY relevance_score DESC, id ASC")
    fun observeByDocumentId(documentId: String): Flow<List<DocumentKeywordEntity>>

    @Query("SELECT keyword FROM document_keywords WHERE document_id = :documentId ORDER BY relevance_score DESC, id ASC")
    suspend fun getKeywordsForDocument(documentId: String): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(keywords: List<DocumentKeywordEntity>)

    @Query("DELETE FROM document_keywords WHERE document_id = :documentId")
    suspend fun deleteByDocumentId(documentId: String)
}

@Dao
interface VisualAnalysisDao {
    @Query("SELECT * FROM visual_analysis WHERE document_id = :documentId ORDER BY page_number ASC")
    fun observeByDocumentId(documentId: String): Flow<List<VisualAnalysisEntity>>

    @Query("SELECT * FROM visual_analysis WHERE document_id = :documentId ORDER BY page_number ASC")
    suspend fun getByDocumentId(documentId: String): List<VisualAnalysisEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entries: List<VisualAnalysisEntity>)

    @Query("DELETE FROM visual_analysis WHERE document_id = :documentId")
    suspend fun deleteByDocumentId(documentId: String)
}

@Dao
interface AiProcessingLogDao {
    @Query("SELECT * FROM ai_processing_logs WHERE document_id = :documentId ORDER BY created_at DESC LIMIT 20")
    fun observeByDocumentId(documentId: String): Flow<List<AiProcessingLogEntity>>

    @Query("SELECT * FROM ai_processing_logs WHERE document_id = :documentId ORDER BY created_at DESC LIMIT 20")
    suspend fun getByDocumentId(documentId: String): List<AiProcessingLogEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(log: AiProcessingLogEntity)

    @Query("DELETE FROM ai_processing_logs WHERE document_id = :documentId")
    suspend fun deleteByDocumentId(documentId: String)
}
