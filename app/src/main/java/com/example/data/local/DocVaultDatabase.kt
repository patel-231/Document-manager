package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.local.dao.CategoryDao
import com.example.data.local.dao.DocumentDao
import com.example.data.local.dao.DocumentMetadataDao
import com.example.data.local.dao.DocumentPageDao
import com.example.data.local.dao.ProcessingJobDao
import com.example.data.local.entity.CategoryEntity
import com.example.data.local.entity.DocumentEntity
import com.example.data.local.entity.DocumentMetadataEntity
import com.example.data.local.entity.DocumentPageEntity
import com.example.data.local.entity.DocumentPageFtsEntity
import com.example.data.local.entity.ProcessingJobEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

import androidx.room.migration.Migration

@Database(
    entities = [
        CategoryEntity::class,
        DocumentEntity::class,
        DocumentPageEntity::class,
        DocumentPageFtsEntity::class,
        DocumentMetadataEntity::class,
        ProcessingJobEntity::class
    ],
    version = 3,
    exportSchema = false
)
abstract class DocVaultDatabase : RoomDatabase() {
    abstract fun categoryDao(): CategoryDao
    abstract fun documentDao(): DocumentDao
    abstract fun documentPageDao(): DocumentPageDao
    abstract fun documentMetadataDao(): DocumentMetadataDao
    abstract fun processingJobDao(): ProcessingJobDao

    companion object {
        const val DATABASE_NAME = "docvault_local.db"
        const val DEFAULT_CATEGORY_ID = "cat_general"

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE processing_jobs ADD COLUMN total_pages INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE processing_jobs ADD COLUMN processed_pages INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE processing_jobs ADD COLUMN start_time INTEGER")
                db.execSQL("ALTER TABLE processing_jobs ADD COLUMN completion_time INTEGER")
                db.execSQL("ALTER TABLE processing_jobs ADD COLUMN error_details TEXT")
                db.execSQL("ALTER TABLE processing_jobs ADD COLUMN retry_count INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE processing_jobs ADD COLUMN batch_id TEXT")
                db.execSQL("ALTER TABLE processing_jobs ADD COLUMN file_size_bytes INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_processing_jobs_created_at ON processing_jobs (created_at)")
                db.execSQL("UPDATE processing_jobs SET status = 'WAITING' WHERE status = 'QUEUED'")
                db.execSQL("UPDATE processing_jobs SET status = 'EXTRACTING' WHERE status = 'RUNNING'")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE document_pages ADD COLUMN extraction_method TEXT NOT NULL DEFAULT 'NATIVE_PDF'")
                db.execSQL("ALTER TABLE document_pages ADD COLUMN ocr_status TEXT NOT NULL DEFAULT 'COMPLETED'")
                db.execSQL("ALTER TABLE document_pages ADD COLUMN ocr_confidence REAL")
                db.execSQL("ALTER TABLE document_pages ADD COLUMN watermark_status TEXT NOT NULL DEFAULT 'NONE'")
                db.execSQL("ALTER TABLE document_pages ADD COLUMN detected_watermark_text TEXT")
                db.execSQL("ALTER TABLE document_pages ADD COLUMN processing_error TEXT")
                db.execSQL("UPDATE document_pages SET extraction_method = 'MANUAL' WHERE is_manual_entry = 1")
            }
        }

        val SYSTEM_CATEGORIES = listOf(
            CategoryEntity(id = "cat_general", name = "General", colorKey = "slate", isSystem = true),
            CategoryEntity(id = "cat_invoice", name = "Invoice", colorKey = "teal", isSystem = true),
            CategoryEntity(id = "cat_agreement", name = "Agreement", colorKey = "brass", isSystem = true),
            CategoryEntity(id = "cat_utility", name = "Utility", colorKey = "sage", isSystem = true),
            CategoryEntity(id = "cat_receipt", name = "Receipt", colorKey = "amber", isSystem = true),
            CategoryEntity(id = "cat_identity", name = "Identity", colorKey = "indigo", isSystem = true),
            CategoryEntity(id = "cat_report", name = "Report", colorKey = "plum", isSystem = true)
        )

        fun build(context: Context): DocVaultDatabase {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            var instance: DocVaultDatabase? = null
            val db = Room.databaseBuilder(
                context.applicationContext,
                DocVaultDatabase::class.java,
                DATABASE_NAME
            )
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                .addCallback(object : Callback() {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        super.onCreate(db)
                        scope.launch {
                            instance?.categoryDao()?.insertAll(SYSTEM_CATEGORIES)
                        }
                    }

                    override fun onOpen(db: SupportSQLiteDatabase) {
                        super.onOpen(db)
                        scope.launch {
                            instance?.categoryDao()?.insertAll(SYSTEM_CATEGORIES)
                        }
                    }
                })
                .build()
            instance = db
            return db
        }

        fun buildInMemory(context: Context): DocVaultDatabase {
            return Room.inMemoryDatabaseBuilder(
                context.applicationContext,
                DocVaultDatabase::class.java
            ).allowMainThreadQueries().build()
        }
    }
}
