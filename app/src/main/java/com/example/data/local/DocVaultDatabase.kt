package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.local.dao.AiProcessingLogDao
import com.example.data.local.dao.CategoryDao
import com.example.data.local.dao.DocumentDao
import com.example.data.local.dao.DocumentIntelligenceDao
import com.example.data.local.dao.DocumentKeywordDao
import com.example.data.local.dao.DocumentMetadataDao
import com.example.data.local.dao.DocumentPageDao
import com.example.data.local.dao.ExtractedFieldDao
import com.example.data.local.dao.ProcessingJobDao
import com.example.data.local.dao.VisualAnalysisDao
import com.example.data.local.entity.AiProcessingLogEntity
import com.example.data.local.entity.CategoryEntity
import com.example.data.local.entity.DocumentEntity
import com.example.data.local.entity.DocumentIntelligenceEntity
import com.example.data.local.entity.DocumentKeywordEntity
import com.example.data.local.entity.DocumentMetadataEntity
import com.example.data.local.entity.DocumentPageEntity
import com.example.data.local.entity.DocumentPageFtsEntity
import com.example.data.local.entity.ExtractedFieldEntity
import com.example.data.local.entity.ProcessingJobEntity
import com.example.data.local.entity.VisualAnalysisEntity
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
        ProcessingJobEntity::class,
        DocumentIntelligenceEntity::class,
        ExtractedFieldEntity::class,
        DocumentKeywordEntity::class,
        VisualAnalysisEntity::class,
        AiProcessingLogEntity::class
    ],
    version = 5,
    exportSchema = false
)
abstract class DocVaultDatabase : RoomDatabase() {
    abstract fun categoryDao(): CategoryDao
    abstract fun documentDao(): DocumentDao
    abstract fun documentPageDao(): DocumentPageDao
    abstract fun documentMetadataDao(): DocumentMetadataDao
    abstract fun processingJobDao(): ProcessingJobDao
    abstract fun documentIntelligenceDao(): DocumentIntelligenceDao
    abstract fun extractedFieldDao(): ExtractedFieldDao
    abstract fun documentKeywordDao(): DocumentKeywordDao
    abstract fun visualAnalysisDao(): VisualAnalysisDao
    abstract fun aiProcessingLogDao(): AiProcessingLogDao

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

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE categories ADD COLUMN created_at INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `document_intelligence` (
                        `id` TEXT NOT NULL,
                        `document_id` TEXT NOT NULL,
                        `document_type` TEXT NOT NULL,
                        `document_type_user_edited` INTEGER NOT NULL DEFAULT 0,
                        `generated_title` TEXT,
                        `generated_title_user_edited` INTEGER NOT NULL DEFAULT 0,
                        `category_id` TEXT,
                        `category_user_edited` INTEGER NOT NULL DEFAULT 0,
                        `summary` TEXT NOT NULL DEFAULT '',
                        `processing_status` TEXT NOT NULL DEFAULT 'WAITING',
                        `overall_confidence` REAL,
                        `detected_language` TEXT NOT NULL DEFAULT 'UNKNOWN',
                        `conflict_notes` TEXT,
                        `ai_provider` TEXT NOT NULL DEFAULT 'LOCAL_RULE_ENGINE',
                        `model_version` TEXT NOT NULL DEFAULT 'phase3a-local-1.0',
                        `error_message` TEXT,
                        `created_at` INTEGER NOT NULL,
                        `updated_at` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`document_id`) REFERENCES `documents`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(`category_id`) REFERENCES `categories`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_document_intelligence_document_id` ON `document_intelligence` (`document_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_document_intelligence_category_id` ON `document_intelligence` (`category_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_document_intelligence_processing_status` ON `document_intelligence` (`processing_status`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `extracted_fields` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `document_id` TEXT NOT NULL,
                        `field_name` TEXT NOT NULL,
                        `field_label` TEXT NOT NULL,
                        `field_value` TEXT,
                        `source_page` INTEGER,
                        `supporting_text` TEXT,
                        `confidence` REAL,
                        `verification_status` TEXT NOT NULL DEFAULT 'AI_SUGGESTED',
                        `extraction_method` TEXT NOT NULL DEFAULT 'LOCAL_PATTERN',
                        `has_conflict` INTEGER NOT NULL DEFAULT 0,
                        `conflict_candidates` TEXT,
                        `updated_at` INTEGER NOT NULL,
                        FOREIGN KEY(`document_id`) REFERENCES `documents`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_extracted_fields_document_id` ON `extracted_fields` (`document_id`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_extracted_fields_document_id_field_name` ON `extracted_fields` (`document_id`, `field_name`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_extracted_fields_verification_status` ON `extracted_fields` (`verification_status`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `document_keywords` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `document_id` TEXT NOT NULL,
                        `keyword` TEXT NOT NULL,
                        FOREIGN KEY(`document_id`) REFERENCES `documents`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_document_keywords_document_id` ON `document_keywords` (`document_id`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_document_keywords_document_id_keyword` ON `document_keywords` (`document_id`, `keyword`)")

                SYSTEM_CATEGORIES.forEach { cat ->
                    db.execSQL(
                        "INSERT OR IGNORE INTO categories (id, name, color_key, is_system, created_at) VALUES (?, ?, ?, ?, ?)",
                        arrayOf<Any>(cat.id, cat.name, cat.colorKey, if (cat.isSystem) 1 else 0, cat.createdAt)
                    )
                }
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE document_intelligence ADD COLUMN content_type TEXT NOT NULL DEFAULT 'DOCUMENT'")
                db.execSQL("ALTER TABLE document_intelligence ADD COLUMN main_subject TEXT")
                db.execSQL("ALTER TABLE document_intelligence ADD COLUMN detailed_description TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE document_intelligence ADD COLUMN user_corrected_description TEXT")
                db.execSQL("ALTER TABLE document_intelligence ADD COLUMN dataset_consent INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE document_intelligence ADD COLUMN dataset_review_status TEXT NOT NULL DEFAULT 'PENDING'")
                db.execSQL("ALTER TABLE document_intelligence ADD COLUMN cloud_sync_status TEXT NOT NULL DEFAULT 'LOCAL_ONLY'")

                db.execSQL("ALTER TABLE document_keywords ADD COLUMN keyword_type TEXT NOT NULL DEFAULT 'TOPIC'")
                db.execSQL("ALTER TABLE document_keywords ADD COLUMN relevance_score REAL NOT NULL DEFAULT 0.7")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `visual_analysis` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `document_id` TEXT NOT NULL,
                        `page_number` INTEGER NOT NULL,
                        `main_subject` TEXT NOT NULL,
                        `visual_description` TEXT NOT NULL,
                        `detected_objects_csv` TEXT NOT NULL DEFAULT '',
                        `scene_type` TEXT,
                        `visible_text` TEXT,
                        `confidence` REAL,
                        `provider_id` TEXT NOT NULL DEFAULT 'LOCAL_VISION_METADATA',
                        `model_version` TEXT NOT NULL DEFAULT 'local-meta-1.0',
                        `created_at` INTEGER NOT NULL,
                        FOREIGN KEY(`document_id`) REFERENCES `documents`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_visual_analysis_document_id` ON `visual_analysis` (`document_id`)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_visual_analysis_document_id_page_number` ON `visual_analysis` (`document_id`, `page_number`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `ai_processing_logs` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `document_id` TEXT NOT NULL,
                        `provider` TEXT NOT NULL,
                        `model` TEXT NOT NULL,
                        `processing_status` TEXT NOT NULL,
                        `processing_duration_ms` INTEGER NOT NULL,
                        `error_code` TEXT,
                        `created_at` INTEGER NOT NULL,
                        FOREIGN KEY(`document_id`) REFERENCES `documents`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_ai_processing_logs_document_id` ON `ai_processing_logs` (`document_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_ai_processing_logs_created_at` ON `ai_processing_logs` (`created_at`)")

                db.execSQL(
                    "INSERT OR IGNORE INTO categories (id, name, color_key, is_system, created_at) VALUES (?, ?, ?, ?, ?)",
                    arrayOf<Any>("cat_photography", "Photography", "teal", 1, 0L)
                )
            }
        }

        val SYSTEM_CATEGORIES = listOf(
            CategoryEntity(id = "cat_general", name = "General", colorKey = "slate", isSystem = true),
            CategoryEntity(id = "cat_photography", name = "Photography", colorKey = "teal", isSystem = true),
            CategoryEntity(id = "cat_business", name = "Business", colorKey = "teal", isSystem = true),
            CategoryEntity(id = "cat_personal", name = "Personal", colorKey = "indigo", isSystem = true),
            CategoryEntity(id = "cat_finance", name = "Finance", colorKey = "sage", isSystem = true),
            CategoryEntity(id = "cat_education", name = "Education", colorKey = "amber", isSystem = true),
            CategoryEntity(id = "cat_property", name = "Property", colorKey = "brass", isSystem = true),
            CategoryEntity(id = "cat_legal", name = "Legal", colorKey = "plum", isSystem = true),
            CategoryEntity(id = "cat_government", name = "Government", colorKey = "slate", isSystem = true),
            CategoryEntity(id = "cat_health", name = "Health", colorKey = "sage", isSystem = true),
            CategoryEntity(id = "cat_travel", name = "Travel", colorKey = "teal", isSystem = true),
            CategoryEntity(id = "cat_other", name = "Other", colorKey = "slate", isSystem = true),
            // Legacy Phase 1/2 categories preserved so existing documents keep valid foreign keys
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
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5)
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
