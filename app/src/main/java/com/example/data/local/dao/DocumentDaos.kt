package com.example.data.local.dao

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.example.data.local.entity.CategoryEntity
import com.example.data.local.entity.DocumentEntity
import com.example.data.local.entity.DocumentMetadataEntity
import com.example.data.local.entity.DocumentPageEntity
import com.example.data.local.entity.ProcessingJobEntity
import kotlinx.coroutines.flow.Flow

data class CategoryWithCountRow(
    val id: String,
    val name: String,
    @ColumnInfo(name = "color_key") val colorKey: String,
    @ColumnInfo(name = "is_system") val isSystem: Boolean,
    @ColumnInfo(name = "document_count") val documentCount: Int
)

data class DocumentWithCategoryRow(
    val id: String,
    val title: String,
    @ColumnInfo(name = "original_file_name") val originalFileName: String,
    @ColumnInfo(name = "stored_relative_path") val storedRelativePath: String,
    @ColumnInfo(name = "mime_type") val mimeType: String,
    @ColumnInfo(name = "file_size_bytes") val fileSizeBytes: Long,
    @ColumnInfo(name = "sha256_hash") val sha256Hash: String,
    @ColumnInfo(name = "page_count") val pageCount: Int,
    @ColumnInfo(name = "category_id") val categoryId: String,
    @ColumnInfo(name = "category_name") val categoryName: String,
    @ColumnInfo(name = "extraction_status") val extractionStatus: String,
    @ColumnInfo(name = "extraction_note") val extractionNote: String?,
    @ColumnInfo(name = "uploaded_at") val uploadedAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "source_uri_string") val sourceUriString: String?
)

data class PageSearchHitRow(
    @ColumnInfo(name = "document_id") val documentId: String,
    @ColumnInfo(name = "page_number") val pageNumber: Int,
    @ColumnInfo(name = "extracted_text") val extractedText: String
)

@Dao
interface CategoryDao {
    @Query(
        """
        SELECT c.id, c.name, c.color_key, c.is_system, COUNT(d.id) AS document_count
        FROM categories c
        LEFT JOIN documents d ON d.category_id = c.id
        GROUP BY c.id
        ORDER BY c.is_system DESC, c.name ASC
        """
    )
    fun observeAllWithCounts(): Flow<List<CategoryWithCountRow>>

    @Query("SELECT * FROM categories ORDER BY is_system DESC, name ASC")
    suspend fun getAll(): List<CategoryEntity>

    @Query("SELECT * FROM categories WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): CategoryEntity?

    @Query("SELECT * FROM categories WHERE LOWER(name) = LOWER(:name) LIMIT 1")
    suspend fun getByName(name: String): CategoryEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(categories: List<CategoryEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(category: CategoryEntity)

    @Query("DELETE FROM categories WHERE id = :id AND is_system = 0")
    suspend fun deleteCustomCategory(id: String)
}

@Dao
interface DocumentDao {
    @Query(
        """
        SELECT d.*, c.name AS category_name
        FROM documents d
        INNER JOIN categories c ON c.id = d.category_id
        ORDER BY d.uploaded_at DESC
        """
    )
    fun observeAll(): Flow<List<DocumentWithCategoryRow>>

    @Query(
        """
        SELECT d.*, c.name AS category_name
        FROM documents d
        INNER JOIN categories c ON c.id = d.category_id
        ORDER BY d.uploaded_at DESC
        LIMIT :limit
        """
    )
    fun observeRecent(limit: Int): Flow<List<DocumentWithCategoryRow>>

    @Query(
        """
        SELECT d.*, c.name AS category_name
        FROM documents d
        INNER JOIN categories c ON c.id = d.category_id
        WHERE d.category_id = :categoryId
        ORDER BY d.uploaded_at DESC
        """
    )
    fun observeByCategory(categoryId: String): Flow<List<DocumentWithCategoryRow>>

    @Query(
        """
        SELECT d.*, c.name AS category_name
        FROM documents d
        INNER JOIN categories c ON c.id = d.category_id
        WHERE d.id = :id
        LIMIT 1
        """
    )
    fun observeById(id: String): Flow<DocumentWithCategoryRow?>

    @Query("SELECT * FROM documents WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): DocumentEntity?

    @Query("SELECT * FROM documents WHERE sha256_hash = :hash LIMIT 1")
    suspend fun getByHash(hash: String): DocumentEntity?

    @Query("SELECT * FROM documents ORDER BY uploaded_at DESC")
    suspend fun getAll(): List<DocumentEntity>

    @Query(
        """
        SELECT d.*, c.name AS category_name
        FROM documents d
        INNER JOIN categories c ON c.id = d.category_id
        ORDER BY d.uploaded_at DESC
        """
    )
    suspend fun getAllWithCategory(): List<DocumentWithCategoryRow>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(document: DocumentEntity)

    @Update
    suspend fun update(document: DocumentEntity)

    @Query(
        """
        UPDATE documents
        SET title = :title, category_id = :categoryId, updated_at = :updatedAt
        WHERE id = :id
        """
    )
    suspend fun updateTitleAndCategory(id: String, title: String, categoryId: String, updatedAt: Long)

    @Query(
        """
        UPDATE documents
        SET extraction_status = :status, extraction_note = :note, page_count = :pageCount, updated_at = :updatedAt
        WHERE id = :id
        """
    )
    suspend fun updateExtractionState(
        id: String,
        status: String,
        note: String?,
        pageCount: Int,
        updatedAt: Long
    )

    @Query("UPDATE documents SET category_id = :fallbackCategoryId WHERE category_id = :oldCategoryId")
    suspend fun reassignCategory(oldCategoryId: String, fallbackCategoryId: String)

    @Query("DELETE FROM documents WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM documents")
    suspend fun deleteAll()
}

@Dao
interface DocumentPageDao {
    @Query("SELECT * FROM document_pages WHERE document_id = :documentId ORDER BY page_number ASC")
    fun observeByDocumentId(documentId: String): Flow<List<DocumentPageEntity>>

    @Query("SELECT * FROM document_pages WHERE document_id = :documentId ORDER BY page_number ASC")
    suspend fun getByDocumentId(documentId: String): List<DocumentPageEntity>

    @Query("SELECT * FROM document_pages WHERE document_id = :documentId ORDER BY page_number ASC LIMIT :limit")
    suspend fun getSamplePages(documentId: String, limit: Int): List<DocumentPageEntity>

    @Query("SELECT COUNT(*) FROM document_pages WHERE document_id = :documentId AND LENGTH(TRIM(extracted_text)) > 0")
    suspend fun countIndexedPagesForDocument(documentId: String): Int

    @Query("SELECT COUNT(*) FROM document_pages WHERE document_id = :documentId")
    suspend fun countPagesForDocument(documentId: String): Int

    @Query("SELECT MAX(page_number) FROM document_pages WHERE document_id = :documentId")
    suspend fun getMaxPageNumber(documentId: String): Int?

    @Query("SELECT page_number FROM document_pages WHERE document_id = :documentId ORDER BY page_number ASC")
    suspend fun getPageNumbersForDocument(documentId: String): List<Int>

    @Query("SELECT COUNT(*) FROM document_pages WHERE document_id = :documentId AND watermark_status = 'CONFIRMED_REMOVED'")
    suspend fun countWatermarkCleanedForDocument(documentId: String): Int

    @Query("SELECT COUNT(*) FROM document_pages WHERE document_id = :documentId AND ocr_status = 'FAILED'")
    suspend fun countFailedOcrPagesForDocument(documentId: String): Int

    @Query("SELECT COUNT(*) FROM document_pages WHERE LENGTH(TRIM(extracted_text)) > 0")
    fun observeIndexedPageCount(): Flow<Int>

    @Query("SELECT * FROM document_pages WHERE document_id = :documentId AND page_number = :pageNumber LIMIT 1")
    suspend fun getPage(documentId: String, pageNumber: Int): DocumentPageEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(pages: List<DocumentPageEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(page: DocumentPageEntity)

    @Query("DELETE FROM document_pages WHERE document_id = :documentId")
    suspend fun deleteByDocumentId(documentId: String)

    @Query(
        """
        SELECT p.document_id, p.page_number, p.extracted_text
        FROM document_pages p
        INNER JOIN document_pages_fts fts ON fts.rowid = p.id
        WHERE document_pages_fts MATCH :ftsQuery
        LIMIT 200
        """
    )
    suspend fun searchFts(ftsQuery: String): List<PageSearchHitRow>

    @Query(
        """
        SELECT document_id, page_number, extracted_text
        FROM document_pages
        WHERE extracted_text LIKE '%' || :query || '%' ESCAPE '\'
        LIMIT 200
        """
    )
    suspend fun searchLike(query: String): List<PageSearchHitRow>
}

@Dao
interface DocumentMetadataDao {
    @Query("SELECT * FROM document_metadata WHERE document_id = :documentId LIMIT 1")
    fun observeByDocumentId(documentId: String): Flow<DocumentMetadataEntity?>

    @Query("SELECT * FROM document_metadata WHERE document_id = :documentId LIMIT 1")
    suspend fun getByDocumentId(documentId: String): DocumentMetadataEntity?

    @Query("SELECT * FROM document_metadata")
    suspend fun getAll(): List<DocumentMetadataEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(metadata: DocumentMetadataEntity)

    @Query("UPDATE document_metadata SET notes = :notes WHERE document_id = :documentId")
    suspend fun updateNotes(documentId: String, notes: String)
}

@Dao
interface ProcessingJobDao {
    @Query("SELECT * FROM processing_jobs ORDER BY updated_at DESC LIMIT 200")
    fun observeAll(): Flow<List<ProcessingJobEntity>>

    @Query("SELECT * FROM processing_jobs WHERE document_id = :documentId ORDER BY updated_at DESC LIMIT 1")
    fun observeLatestForDocument(documentId: String): Flow<ProcessingJobEntity?>

    @Query("SELECT COUNT(*) FROM processing_jobs WHERE status IN ('WAITING', 'PREPARING', 'EXTRACTING', 'QUEUED', 'RUNNING')")
    fun observePendingCount(): Flow<Int>

    @Query("SELECT * FROM processing_jobs WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ProcessingJobEntity?

    @Query(
        """
        SELECT * FROM processing_jobs
        WHERE document_id = :documentId
          AND status IN ('WAITING', 'PREPARING', 'EXTRACTING', 'QUEUED', 'RUNNING')
        ORDER BY created_at DESC
        LIMIT 1
        """
    )
    suspend fun getActiveJobForDocument(documentId: String): ProcessingJobEntity?

    @Query(
        """
        SELECT * FROM processing_jobs
        WHERE status IN ('WAITING', 'QUEUED')
        ORDER BY created_at ASC
        LIMIT 1
        """
    )
    suspend fun getNextWaitingJob(): ProcessingJobEntity?

    @Query("SELECT * FROM processing_jobs WHERE status IN ('WAITING', 'PREPARING', 'EXTRACTING', 'QUEUED', 'RUNNING') ORDER BY created_at ASC")
    suspend fun getAllPendingJobs(): List<ProcessingJobEntity>

    @Query("SELECT * FROM processing_jobs WHERE batch_id = :batchId")
    suspend fun getJobsForBatch(batchId: String): List<ProcessingJobEntity>

    @Query("SELECT * FROM processing_jobs WHERE status = 'FAILED' ORDER BY created_at ASC")
    suspend fun getFailedJobs(): List<ProcessingJobEntity>

    @Query(
        """
        UPDATE processing_jobs
        SET total_pages = :totalPages,
            processed_pages = :processedPages,
            progress = :progress,
            message = :message,
            updated_at = :updatedAt
        WHERE id = :id
        """
    )
    suspend fun updateCheckpoint(
        id: String,
        totalPages: Int,
        processedPages: Int,
        progress: Float,
        message: String,
        updatedAt: Long
    )

    @Query(
        """
        UPDATE processing_jobs
        SET status = 'CANCELLED',
            message = 'Cancelled by user',
            completion_time = :completionTime,
            updated_at = :updatedAt
        WHERE id = :id AND status IN ('WAITING', 'PREPARING', 'EXTRACTING', 'QUEUED', 'RUNNING')
        """
    )
    suspend fun markCancelled(id: String, completionTime: Long, updatedAt: Long)

    @Query(
        """
        UPDATE processing_jobs
        SET status = 'CANCELLED',
            message = 'Cancelled by user',
            completion_time = :completionTime,
            updated_at = :updatedAt
        WHERE status IN ('WAITING', 'PREPARING', 'EXTRACTING', 'QUEUED', 'RUNNING')
        """
    )
    suspend fun cancelAllPending(completionTime: Long, updatedAt: Long)

    @Query(
        """
        UPDATE processing_jobs
        SET status = 'WAITING',
            message = 'Resuming from checkpoint after interruption',
            updated_at = :updatedAt
        WHERE status IN ('PREPARING', 'EXTRACTING', 'RUNNING')
        """
    )
    suspend fun reconcileStaleRunningJobs(updatedAt: Long): Int

    @Query(
        """
        UPDATE processing_jobs
        SET status = 'WAITING',
            message = 'Queued for retry',
            error_details = NULL,
            completion_time = NULL,
            retry_count = retry_count + 1,
            updated_at = :updatedAt
        WHERE id = :id
        """
    )
    suspend fun resetForRetry(id: String, updatedAt: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(job: ProcessingJobEntity)

    @Query("DELETE FROM processing_jobs")
    suspend fun deleteAll()
}
