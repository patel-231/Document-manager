package com.example

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.intelligence.DocumentIntelligenceCoordinator
import com.example.data.local.DocVaultDatabase
import com.example.data.local.entity.DocumentEntity
import com.example.data.local.entity.DocumentIntelligenceEntity
import com.example.data.local.entity.DocumentPageEntity
import com.example.data.storage.InternalFileStorageManager
import com.example.domain.intelligence.AIProviderManager
import com.example.domain.intelligence.AiPageInput
import com.example.domain.intelligence.KeywordRelevanceValidator
import com.example.domain.intelligence.MultimodalPageSelector
import com.example.domain.intelligence.RuleBasedLocalAIProvider
import com.example.domain.intelligence.UnconfiguredCloudAIProvider
import com.example.domain.model.ContentType
import com.example.domain.model.DocumentKind
import com.example.domain.model.DocumentTypeRegistry
import com.example.domain.model.KeywordType
import com.example.domain.model.ValidatedKeyword
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class MultimodalIntelligenceTest {

    @Test
    fun keywordValidator_rejectsGenericFillerAndKeepsMeaningfulTerms() {
        val candidates = listOf(
            ValidatedKeyword("sunset", KeywordType.VISUAL, 0.95f),
            ValidatedKeyword("clouds", KeywordType.VISUAL, 0.92f),
            ValidatedKeyword("evening sky", KeywordType.SUBJECT, 0.94f),
            ValidatedKeyword("file", KeywordType.TOPIC, 0.9f),
            ValidatedKeyword("document", KeywordType.TOPIC, 0.9f),
            ValidatedKeyword("image", KeywordType.TOPIC, 0.9f),
            ValidatedKeyword("data", KeywordType.TOPIC, 0.9f),
            ValidatedKeyword("upload", KeywordType.TOPIC, 0.9f),
            ValidatedKeyword("pdf", KeywordType.TOPIC, 0.9f),
            ValidatedKeyword("important file", KeywordType.TOPIC, 0.9f),
            ValidatedKeyword("IMG_20261230", KeywordType.TOPIC, 0.9f),
            ValidatedKeyword("CamScanner", KeywordType.TOPIC, 0.9f),
            ValidatedKeyword("20261230", KeywordType.TOPIC, 0.9f)
        )
        val result = KeywordRelevanceValidator.validate(
            candidates = candidates,
            originalFileName = "IMG_20261230.jpg",
            groundingCorpus = "A photograph showing the sun setting beneath a cloudy evening sky."
        ).map { it.keyword }

        assertEquals(listOf("sunset", "evening sky", "clouds"), result)
    }

    @Test
    fun contentSchema_neverForcesInvoiceFieldsOntoPhotographs() {
        val skyFields = DocumentTypeRegistry.fieldsForContent(ContentType.SKY_PHOTO, DocumentKind.OTHER)
            .map { it.key }
        assertTrue("main_subject" in skyFields)
        assertTrue("visible_objects" in skyFields)
        assertFalse("invoice_number" in skyFields)
        assertFalse("gstin" in skyFields)

        val invoiceFields = DocumentTypeRegistry.fieldsForContent(ContentType.DOCUMENT, DocumentKind.PURCHASE_INVOICE)
            .map { it.key }
        assertTrue("invoice_number" in invoiceFields)
        assertTrue("total_amount" in invoiceFields)
    }

    @Test
    fun multimodalPageSelector_caps70PagePdfAtThreePriorityPages() {
        val pages = (1..70).map { p ->
            AiPageInput(
                pageNumber = p,
                text = if (p == 42) "Diagram" else "Dense body text content ".repeat(20)
            )
        }
        val selected = MultimodalPageSelector.selectPriorityPages("application/pdf", 70, pages)
        assertEquals(3, selected.size)
        assertEquals(listOf(1, 42, 70), selected)

        val singleImg = MultimodalPageSelector.selectPriorityPages("image/jpeg", 1, emptyList())
        assertEquals(listOf(1), singleImg)
    }

    @Test
    fun cloudConsentPayload_includesImageCountPagesAndEstimatedBytes() {
        val cloud = UnconfiguredCloudAIProvider()
        val pages = listOf(
            AiPageInput(1, "Header page text"),
            AiPageInput(2, ""),
            AiPageInput(3, "Closing total ₹45,000")
        )
        val payload = cloud.buildConsentPayload(
            documentId = "doc_70",
            documentTitle = "Mixed PDF",
            pages = pages,
            mimeType = "application/pdf",
            totalPages = 3
        )
        assertTrue(payload.includesVisualPixels)
        assertEquals(3, payload.imageCount)
        assertTrue(payload.estimatedBytes > payload.totalCharacters.toLong())
        assertEquals(listOf(1, 2, 3), payload.includedPages)
    }

    @Test
    fun coordinator_preservesUserDescriptionAndDatasetConsentAcrossRegeneration() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = DocVaultDatabase.buildInMemory(context)
        try {
            db.categoryDao().insertAll(DocVaultDatabase.SYSTEM_CATEGORIES)
            val docId = "doc_desc_preserve"
            val now = System.currentTimeMillis()
            db.documentDao().insert(
                DocumentEntity(
                    id = docId,
                    title = "Invoice Scan",
                    originalFileName = "scan.pdf",
                    storedRelativePath = "docs/$docId/original.pdf",
                    mimeType = "application/pdf",
                    fileSizeBytes = 2048L,
                    sha256Hash = "hash_desc_1",
                    pageCount = 1,
                    categoryId = DocVaultDatabase.DEFAULT_CATEGORY_ID,
                    extractionStatus = "COMPLETED",
                    uploadedAt = now,
                    updatedAt = now
                )
            )
            db.documentPageDao().insert(
                DocumentPageEntity(
                    documentId = docId,
                    pageNumber = 1,
                    extractedText = "Purchase Invoice\nABC Industries\nInvoice No: INV-202\nTotal Amount: ₹9,500.00"
                )
            )
            db.documentIntelligenceDao().upsert(
                DocumentIntelligenceEntity(
                    id = DocumentIntelligenceCoordinator.intelId(docId),
                    documentId = docId,
                    documentType = DocumentKind.PURCHASE_INVOICE.name,
                    summary = "Old AI summary",
                    detailedDescription = "Old AI summary",
                    userCorrectedDescription = "My verified supplier invoice description",
                    datasetConsent = true,
                    createdAt = now,
                    updatedAt = now
                )
            )

            val coordinator = DocumentIntelligenceCoordinator(
                categoryDao = db.categoryDao(),
                documentDao = db.documentDao(),
                pageDao = db.documentPageDao(),
                metadataDao = db.documentMetadataDao(),
                intelligenceDao = db.documentIntelligenceDao(),
                extractedFieldDao = db.extractedFieldDao(),
                keywordDao = db.documentKeywordDao(),
                visualAnalysisDao = db.visualAnalysisDao(),
                processingLogDao = db.aiProcessingLogDao(),
                storageManager = InternalFileStorageManager(context),
                providerManager = AIProviderManager(
                    localProvider = RuleBasedLocalAIProvider(),
                    cloudVisionProvider = UnconfiguredCloudAIProvider()
                )
            )

            coordinator.analyzeDocument(docId).getOrThrow()

            val updated = db.documentIntelligenceDao().getByDocumentId(docId)!!
            assertEquals("My verified supplier invoice description", updated.userCorrectedDescription)
            assertTrue(updated.datasetConsent)
            assertTrue(db.aiProcessingLogDao().getByDocumentId(docId).isNotEmpty())
        } finally {
            db.close()
        }
    }

    @Test
    fun roomMigration4To5_addsMultimodalColumnsTablesAndPhotographyCategory() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbFile = File(context.cacheDir, "migration_v4_v5_test.db").apply { delete() }
        val sqlite = android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            sqlite.execSQL(
                "CREATE TABLE categories (id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL, color_key TEXT NOT NULL, is_system INTEGER NOT NULL, created_at INTEGER NOT NULL DEFAULT 0)"
            )
            sqlite.execSQL("INSERT INTO categories VALUES ('cat_general', 'General', 'slate', 1, 0)")
            sqlite.execSQL(
                """
                CREATE TABLE documents (
                    id TEXT PRIMARY KEY NOT NULL, title TEXT NOT NULL, original_file_name TEXT NOT NULL,
                    stored_relative_path TEXT NOT NULL, mime_type TEXT NOT NULL, file_size_bytes INTEGER NOT NULL,
                    sha256_hash TEXT NOT NULL, page_count INTEGER NOT NULL, category_id TEXT NOT NULL,
                    extraction_status TEXT NOT NULL, extraction_note TEXT, uploaded_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL, source_uri_string TEXT
                )
                """.trimIndent()
            )
            sqlite.execSQL(
                """
                CREATE TABLE document_intelligence (
                    id TEXT PRIMARY KEY NOT NULL, document_id TEXT NOT NULL, document_type TEXT NOT NULL,
                    document_type_user_edited INTEGER NOT NULL DEFAULT 0, generated_title TEXT,
                    generated_title_user_edited INTEGER NOT NULL DEFAULT 0, category_id TEXT,
                    category_user_edited INTEGER NOT NULL DEFAULT 0, summary TEXT NOT NULL DEFAULT '',
                    processing_status TEXT NOT NULL DEFAULT 'WAITING', overall_confidence REAL,
                    detected_language TEXT NOT NULL DEFAULT 'UNKNOWN', conflict_notes TEXT,
                    ai_provider TEXT NOT NULL DEFAULT 'LOCAL_RULE_ENGINE', model_version TEXT NOT NULL DEFAULT 'phase3a-local-1.0',
                    error_message TEXT, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL
                )
                """.trimIndent()
            )
            sqlite.execSQL(
                """
                CREATE TABLE document_keywords (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    document_id TEXT NOT NULL,
                    keyword TEXT NOT NULL
                )
                """.trimIndent()
            )
            sqlite.execSQL("INSERT INTO documents VALUES ('d1', 'Sky', 'sky.jpg', 'docs/d1/original.jpg', 'image/jpeg', 123, 'h1', 1, 'cat_general', 'COMPLETED', NULL, 1, 1, NULL)")
            sqlite.execSQL("INSERT INTO document_intelligence VALUES ('intel_d1', 'd1', 'OTHER', 0, 'Sky', 0, 'cat_general', 0, 'Sky photo', 'COMPLETED', 0.5, 'UNKNOWN', NULL, 'LOCAL_RULE_ENGINE', 'phase3a-local-1.0', NULL, 1, 1)")

            val supportDb = FrameworkSQLiteOpenHelperFactory().create(
                SupportSQLiteOpenHelper.Configuration.builder(context)
                    .name(dbFile.absolutePath)
                    .callback(object : SupportSQLiteOpenHelper.Callback(5) {
                        override fun onCreate(db: SupportSQLiteDatabase) {}
                        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                    })
                    .build()
            ).writableDatabase

            DocVaultDatabase.MIGRATION_4_5.migrate(supportDb)

            supportDb.query("SELECT content_type, dataset_consent, cloud_sync_status FROM document_intelligence WHERE document_id = 'd1'").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("DOCUMENT", c.getString(0))
                assertEquals(0, c.getInt(1))
                assertEquals("LOCAL_ONLY", c.getString(2))
            }
            supportDb.query("SELECT COUNT(*) FROM categories WHERE id = 'cat_photography' AND name = 'Photography'").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(1, c.getInt(0))
            }
            supportDb.query("SELECT name FROM sqlite_master WHERE type = 'table' AND name IN ('visual_analysis', 'ai_processing_logs')").use { c ->
                assertEquals(2, c.count)
            }
            supportDb.close()
        } finally {
            sqlite.close()
            dbFile.delete()
        }
    }
}
