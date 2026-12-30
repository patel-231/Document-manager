package com.example

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.intelligence.DocumentIntelligenceCoordinator
import com.example.data.local.DocVaultDatabase
import com.example.data.local.entity.DocumentEntity
import com.example.data.local.entity.DocumentPageEntity
import com.example.data.local.entity.ExtractedFieldEntity
import com.example.domain.intelligence.AIProviderManager
import com.example.domain.intelligence.AiAnalysisRequest
import com.example.domain.intelligence.AiPageInput
import com.example.domain.intelligence.RuleBasedLocalAIProvider
import com.example.domain.intelligence.UnconfiguredCloudAIProvider
import com.example.domain.model.AiAnalysisStatus
import com.example.domain.model.AiProviderMode
import com.example.domain.model.DetectedLanguage
import com.example.domain.model.DocumentKind
import com.example.domain.model.FieldVerificationStatus
import com.example.domain.model.PageExtractionMethod
import com.example.domain.model.PageOcrStatus
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class DocumentIntelligenceTest {

    private val localProvider = RuleBasedLocalAIProvider()
    private val cloudProvider = UnconfiguredCloudAIProvider()
    private val providerManager = AIProviderManager(
        localProvider = localProvider,
        cloudVisionProvider = cloudProvider
    )

    @Test
    fun scenario1_and_3_purchaseInvoice_classifiesExtractsFieldsTitleSummaryKeywords() = runTest {
        val text = """
            ABC Industries Pvt Ltd
            Purchase Invoice
            GSTIN: 24AABCU9603R1ZM
            Invoice No: INV-1025
            Invoice Date: 30 Dec 2026
            Due Date: 15 Jan 2027
            Bill To: Patel Trading Co
            Subtotal: ₹38,135.59
            GST Amount: ₹6,864.41
            Total Amount: ₹45,000.00
        """.trimIndent()

        val result = localProvider.analyze(
            AiAnalysisRequest(
                documentId = "doc_inv",
                originalFileName = "IMG_20261230.pdf",
                mimeType = "application/pdf",
                totalPages = 1,
                pages = listOf(AiPageInput(1, text))
            )
        ).getOrThrow()

        assertEquals(DocumentKind.PURCHASE_INVOICE, result.documentType)
        assertEquals("Business", result.suggestedCategoryName)
        assertTrue(result.generatedTitle.contains("ABC Industries", ignoreCase = true))
        assertTrue(result.generatedTitle.contains("Purchase Invoice"))
        assertTrue(result.generatedTitle.contains("Dec 2026"))
        assertEquals(AiAnalysisStatus.COMPLETED, result.status)
        assertTrue(result.keywords.size in 5..15)
        assertTrue(result.summary.contains("ABC Industries"))
        assertTrue(result.summary.contains("45,000"))

        val fields = result.fields.associateBy { it.fieldName }
        assertEquals("INV-1025", fields["invoice_number"]?.fieldValue)
        assertEquals(1, fields["invoice_number"]?.sourcePage)
        assertEquals("24AABCU9603R1ZM", fields["gstin"]?.fieldValue)
        assertEquals("₹45,000.00", fields["total_amount"]?.fieldValue)
        assertEquals("INR", fields["currency"]?.fieldValue)
        assertNotNull(fields["invoice_number"]?.supportingText)
    }

    @Test
    fun scenario2_70PageCamScannerPdf_analyzesWithoutCrashingOrIncludingWatermark() = runTest {
        val pages = (1..70).map { p ->
            AiPageInput(
                pageNumber = p,
                text = if (p == 1) {
                    "University Physics Textbook\nChapter 1 Motion and Inertia\nSemester 2 syllabus and exercises."
                } else {
                    "Exercise $p explaining acceleration, momentum, and Newton laws across mechanical systems."
                },
                extractionMethod = PageExtractionMethod.OCR,
                ocrConfidence = 0.87f
            )
        }
        val res = localProvider.analyze(
            AiAnalysisRequest(
                documentId = "cam_70",
                originalFileName = "CamScanner_01.pdf",
                mimeType = "application/pdf",
                totalPages = 70,
                pages = pages
            )
        ).getOrThrow()

        assertEquals(DocumentKind.EDUCATIONAL_DOCUMENT, res.documentType)
        assertEquals("Education", res.suggestedCategoryName)
        assertFalse(res.keywords.any { it.contains("camscanner", ignoreCase = true) })
        assertTrue(res.summary.contains("70 page(s)"))
    }

    @Test
    fun scenario4_electricityBill_extractsBillSpecificSchemaOnly() = runTest {
        val text = """
            Torrent Power Limited
            Electricity Bill
            Consumer No: 400219834
            Customer Name: Rajesh Mehta
            Billing Period: 01 Nov 2026 to 30 Nov 2026
            Bill Date: 02 Dec 2026
            Due Date: 18 Dec 2026
            Units Consumed: 240 kWh
            Amount Payable: ₹2,180.00
        """.trimIndent()

        val res = localProvider.analyze(
            AiAnalysisRequest("elec_1", "scan_bill.pdf", "application/pdf", 1, listOf(AiPageInput(1, text)))
        ).getOrThrow()

        assertEquals(DocumentKind.ELECTRICITY_BILL, res.documentType)
        assertEquals("Personal", res.suggestedCategoryName)
        val fields = res.fields.associateBy { it.fieldName }
        assertTrue("Bills must not include invoice_number", "invoice_number" !in fields)
        assertEquals("400219834", fields["consumer_number"]?.fieldValue)
        assertEquals("₹2,180.00", fields["amount_payable"]?.fieldValue)
        assertEquals("18 Dec 2026", fields["due_date"]?.fieldValue)
    }

    @Test
    fun scenario5_bankStatement_extractsOpeningAndClosingBalances() = runTest {
        val text = """
            HDFC Bank
            Statement of Account
            Account Holder: Neha Shah
            Statement Period: 01 Oct 2026 to 31 Dec 2026
            IFSC: HDFC0001234
            Opening Balance: ₹12,500.00
            Closing Balance: ₹54,200.50
        """.trimIndent()

        val res = localProvider.analyze(
            AiAnalysisRequest("bank_1", "stmt.pdf", "application/pdf", 1, listOf(AiPageInput(1, text)))
        ).getOrThrow()

        assertEquals(DocumentKind.BANK_STATEMENT, res.documentType)
        assertEquals("Finance", res.suggestedCategoryName)
        val fields = res.fields.associateBy { it.fieldName }
        assertEquals("₹12,500.00", fields["opening_balance"]?.fieldValue)
        assertEquals("₹54,200.50", fields["closing_balance"]?.fieldValue)
    }

    @Test
    fun scenario6_businessAgreement_extractsPartiesAndTermDates() = runTest {
        val text = """
            Master Services Agreement
            This agreement is made between Alpha Tech Pvt Ltd and Horizon Logistics LLP.
            Effective Date: 01 Jan 2027
            Expiry Date: 31 Dec 2027
            Reference No: AGR-2027-09
            Hereby agree to the terms below.
        """.trimIndent()

        val res = localProvider.analyze(
            AiAnalysisRequest("agr_1", "contract.pdf", "application/pdf", 1, listOf(AiPageInput(1, text)))
        ).getOrThrow()

        assertEquals(DocumentKind.AGREEMENT, res.documentType)
        assertEquals("Legal", res.suggestedCategoryName)
        val fields = res.fields.associateBy { it.fieldName }
        assertEquals("AGR-2027-09", fields["reference_number"]?.fieldValue)
        assertNotNull(fields["parties_involved"]?.fieldValue)
        assertEquals("01 Jan 2027", fields["effective_date"]?.fieldValue)
        assertEquals("31 Dec 2027", fields["expiry_date"]?.fieldValue)
    }

    @Test
    fun scenario7_certificate_extractsAuthorityHolderAndCertNumber() = runTest {
        val text = """
            Certificate of Completion
            This is to certify that Priya Desai has completed the course.
            Issuing Authority: National Skill Institute
            Holder Name: Priya Desai
            Certificate No: CERT-99812
            Issue Date: 20 Nov 2026
        """.trimIndent()

        val res = localProvider.analyze(
            AiAnalysisRequest("cert_1", "cert_scan.jpg", "image/jpeg", 1, listOf(AiPageInput(1, text)))
        ).getOrThrow()

        assertEquals(DocumentKind.CERTIFICATE, res.documentType)
        assertEquals("Education", res.suggestedCategoryName)
        val fields = res.fields.associateBy { it.fieldName }
        assertEquals("CERT-99812", fields["certificate_number"]?.fieldValue)
        assertEquals("Priya Desai", fields["holder_name"]?.fieldValue)
    }

    @Test
    fun scenario9_gujaratiDocument_detectsLanguageAndKeywords() = runTest {
        val text = """
            વીજળી બિલ
            ગ્રાહક નંબર: 98765432
            ચૂકવવાની રકમ: ₹1,450.00
            અંતિમ તારીખ: 25 Dec 2026
        """.trimIndent()

        val res = localProvider.analyze(
            AiAnalysisRequest("guj_1", "guj_bill.jpg", "image/jpeg", 1, listOf(AiPageInput(1, text)))
        ).getOrThrow()

        assertEquals(DetectedLanguage.GUJARATI, res.detectedLanguage)
        assertEquals(DocumentKind.ELECTRICITY_BILL, res.documentType)
        assertTrue(res.summary.contains("Gujarati", ignoreCase = true))
    }

    @Test
    fun scenario10_incompleteDocument_returnsNullForMissingFieldsWithoutInventing() = runTest {
        val text = "Tax Invoice\nInvoice No: INV-77\nSubtotal: ₹500"
        val res = localProvider.analyze(
            AiAnalysisRequest("inc_1", "partial.pdf", "application/pdf", 1, listOf(AiPageInput(1, text)))
        ).getOrThrow()
        val fields = res.fields.associateBy { it.fieldName }
        assertNull("Missing GSTIN must be null, never invented", fields["gstin"]?.fieldValue)
        assertNull("Missing due_date must be null", fields["due_date"]?.fieldValue)
    }

    @Test
    fun scenario11_conflictingAmountsAcrossPages_flagsConflictAndNeedsReview() = runTest {
        val p1 = AiPageInput(1, "Purchase Invoice\nInvoice No: INV-501\nTotal Amount: ₹45,000.00")
        val p2 = AiPageInput(2, "Summary Page\nTotal Amount: ₹48,000.00")

        val res = localProvider.analyze(
            AiAnalysisRequest("conf_1", "conflict_inv.pdf", "application/pdf", 2, listOf(p1, p2))
        ).getOrThrow()

        assertEquals(AiAnalysisStatus.NEEDS_REVIEW, res.status)
        val totalField = res.fields.first { it.fieldName == "total_amount" }
        assertTrue(totalField.hasConflict)
        val candidates = totalField.conflictCandidates.orEmpty()
        assertTrue(candidates.contains("p.1"))
        assertTrue(candidates.contains("p.2"))
        assertNotNull(res.conflictNotes)
    }

    @Test
    fun scenario12_lowQualityScan_reducesConfidence() = runTest {
        val res = localProvider.analyze(
            AiAnalysisRequest(
                "low_1",
                "blurry.jpg",
                "image/jpeg",
                1,
                listOf(
                    AiPageInput(
                        pageNumber = 1,
                        text = "Tax Invoice\nInvoice No: INV-333\nTotal Amount: ₹999.00",
                        extractionMethod = PageExtractionMethod.OCR,
                        ocrStatus = PageOcrStatus.LOW_CONFIDENCE,
                        ocrConfidence = 0.42f
                    )
                )
            )
        ).getOrThrow()

        val invField = res.fields.first { it.fieldName == "invoice_number" }
        assertTrue("OCR confidence must scale field confidence down", (invField.confidence ?: 1f) < 0.55f)
    }

    @Test
    fun scenario13_veryLargeDocument_samplesSafelyAndCompletes() = runTest {
        val largePages = (1..120).map { p ->
            AiPageInput(p, "Quarterly Business Report section $p. Revenue analysis and findings ".repeat(80))
        }
        val res = localProvider.analyze(
            AiAnalysisRequest("big_1", "annual_120.pdf", "application/pdf", 120, largePages)
        ).getOrThrow()
        assertEquals(DocumentKind.BUSINESS_REPORT, res.documentType)
        assertTrue(res.summary.contains("120 page(s)"))
    }

    @Test
    fun scenario14_and_15_emptyAndUnclassifiableDocuments_returnOtherAndNeedsReview() = runTest {
        val emptyRes = localProvider.analyze(
            AiAnalysisRequest("emp_1", "blank.pdf", "application/pdf", 1, listOf(AiPageInput(1, "   ")))
        ).getOrThrow()
        assertEquals(DocumentKind.OTHER, emptyRes.documentType)
        assertEquals(AiAnalysisStatus.NEEDS_REVIEW, emptyRes.status)

        val unknownRes = localProvider.analyze(
            AiAnalysisRequest("unk_1", "random.txt", "text/plain", 1, listOf(AiPageInput(1, "Blue skies over quiet hills on Sunday afternoon.")))
        ).getOrThrow()
        assertEquals(DocumentKind.OTHER, unknownRes.documentType)
        assertEquals(AiAnalysisStatus.NEEDS_REVIEW, unknownRes.status)
    }

    @Test
    fun cloudConsentAndOfflineFallback_neverUploadsOrInventsResults() = runTest {
        val payload = cloudProvider.buildConsentPayload(
            documentId = "d1",
            documentTitle = "ABC Invoice",
            pages = listOf(AiPageInput(1, "Purchase Invoice ABC Industries ₹45,000"))
        )
        assertEquals(listOf(1), payload.includedPages)
        assertTrue(payload.excerptPreview.contains("ABC Industries"))

        val rejected = cloudProvider.analyzeWithConsent(
            AiAnalysisRequest("d1", "inv.pdf", "application/pdf", 1, listOf(AiPageInput(1, "text"))),
            consentGranted = false
        )
        assertTrue(rejected.isFailure)

        // When cloud is unconfigured and user explicitly asks for Cloud AI, surface honest error
        val cloudAttempt = providerManager.analyzeDocument(
            AiAnalysisRequest("d1", "inv.pdf", "application/pdf", 1, listOf(AiPageInput(1, "Purchase Invoice\nInvoice No: INV-99\nTotal: ₹1,000"))),
            mode = AiProviderMode.ASK_BEFORE_CLOUD,
            preferCloudWithConsent = true
        )
        assertTrue(cloudAttempt.isFailure)

        // Default LOCAL_ONLY mode always runs offline on-device AI cleanly
        val localRun = providerManager.analyzeDocument(
            AiAnalysisRequest("d1", "inv.pdf", "application/pdf", 1, listOf(AiPageInput(1, "Purchase Invoice\nInvoice No: INV-99\nTotal: ₹1,000"))),
            mode = AiProviderMode.LOCAL_ONLY,
            preferCloudWithConsent = false
        ).getOrThrow()
        assertEquals(RuleBasedLocalAIProvider.PROVIDER_ID, localRun.providerId)
    }

    @Test
    fun coordinator_preservesUserVerifiedAndEditedFieldsAcrossRegeneration() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = DocVaultDatabase.buildInMemory(context)
        try {
            db.categoryDao().insertAll(DocVaultDatabase.SYSTEM_CATEGORIES)
            val docId = "doc_protect_1"
            val now = System.currentTimeMillis()
            db.documentDao().insert(
                DocumentEntity(
                    id = docId,
                    title = "IMG_001",
                    originalFileName = "IMG_001.pdf",
                    storedRelativePath = "docs/$docId/original.pdf",
                    mimeType = "application/pdf",
                    fileSizeBytes = 1024L,
                    sha256Hash = "hash_protect_1",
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
                    extractedText = "Purchase Invoice\nInvoice No: INV-100\nTotal Amount: ₹5,000.00"
                )
            )

            // User already edited invoice_number before AI re-runs
            db.extractedFieldDao().upsert(
                ExtractedFieldEntity(
                    documentId = docId,
                    fieldName = "invoice_number",
                    fieldLabel = "Invoice number",
                    fieldValue = "INV-100-CORRECTED",
                    sourcePage = 1,
                    confidence = 1.0f,
                    verificationStatus = FieldVerificationStatus.USER_EDITED.name,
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
                storageManager = com.example.data.storage.InternalFileStorageManager(context),
                providerManager = providerManager
            )

            coordinator.analyzeDocument(docId).getOrThrow()

            val invField = db.extractedFieldDao().getField(docId, "invoice_number")
            assertEquals("INV-100-CORRECTED", invField?.fieldValue)
            assertEquals(FieldVerificationStatus.USER_EDITED.name, invField?.verificationStatus)

            val totalField = db.extractedFieldDao().getField(docId, "total_amount")
            assertEquals("₹5,000.00", totalField?.fieldValue)
            assertEquals(FieldVerificationStatus.AI_SUGGESTED.name, totalField?.verificationStatus)

            // Original filename must remain untouched
            val docAfter = db.documentDao().getById(docId)
            assertEquals("IMG_001.pdf", docAfter?.originalFileName)
        } finally {
            db.close()
        }
    }

    @Test
    fun roomMigration3To4_createsIntelligenceTablesAndSeedsPhase3CategoriesPreservingData() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbFile = File(context.cacheDir, "migration_v3_v4_test.db").apply { delete() }
        val sqlite = android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            sqlite.execSQL(
                "CREATE TABLE categories (id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL, color_key TEXT NOT NULL, is_system INTEGER NOT NULL)"
            )
            sqlite.execSQL("INSERT INTO categories VALUES ('cat_general', 'General', 'slate', 1)")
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
                "INSERT INTO documents VALUES ('d1', 'Old Doc', 'old.pdf', 'docs/d1/old.pdf', 'application/pdf', 100, 'abc', 1, 'cat_general', 'COMPLETED', NULL, 1, 1, NULL)"
            )

            val supportDb = FrameworkSQLiteOpenHelperFactory().create(
                SupportSQLiteOpenHelper.Configuration.builder(context)
                    .name(dbFile.absolutePath)
                    .callback(object : SupportSQLiteOpenHelper.Callback(4) {
                        override fun onCreate(db: SupportSQLiteDatabase) {}
                        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                    })
                    .build()
            ).writableDatabase

            DocVaultDatabase.MIGRATION_3_4.migrate(supportDb)

            supportDb.query("SELECT COUNT(*) FROM documents WHERE id = 'd1'").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(1, c.getInt(0))
            }
            supportDb.query("SELECT COUNT(*) FROM categories WHERE name IN ('Business', 'Personal', 'Finance', 'Education', 'Legal')").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(5, c.getInt(0))
            }
            supportDb.query("SELECT name FROM sqlite_master WHERE type = 'table' AND name IN ('document_intelligence', 'extracted_fields', 'document_keywords')").use { c ->
                assertEquals(3, c.count)
            }
            supportDb.close()
        } finally {
            sqlite.close()
            dbFile.delete()
        }
    }
}
