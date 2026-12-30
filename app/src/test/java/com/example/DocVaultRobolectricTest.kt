package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.extraction.PdfStreamTextExtractor
import com.example.data.local.DocVaultDatabase
import com.example.data.local.entity.DocumentEntity
import com.example.data.local.entity.DocumentMetadataEntity
import com.example.data.local.entity.DocumentPageEntity
import com.example.data.search.RoomDocumentSearchEngine
import com.example.data.storage.InternalFileStorageManager
import com.example.domain.extraction.ExtractedPage
import com.example.domain.extraction.RuleBasedMetadataAnalyzer
import com.example.domain.model.Document
import com.example.domain.model.ExtractionStatus
import com.example.domain.model.SearchFilter
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.Deflater

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DocVaultRobolectricTest {

    @Test
    fun appName_isDocVault() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("DocVault", context.getString(R.string.app_name))
    }

    @Test
    fun storageManager_hashesDeterministicallyAndVerifiesIntegrity() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storage = InternalFileStorageManager(context)
        val payload = "DocVault local integrity test content".toByteArray(Charsets.UTF_8)

        val stored1 = storage.copyFromBytes("doc-a", payload, "invoice.pdf", "application/pdf")
        val stored2 = storage.copyFromBytes("doc-b", payload, "invoice_copy.pdf", "application/pdf")

        // Same content must produce identical SHA-256 hash for duplicate detection
        assertEquals(stored1.sha256Hash, stored2.sha256Hash)
        assertEquals(payload.size.toLong(), stored1.sizeBytes)

        val docA = Document(
            id = "doc-a",
            title = "Invoice",
            originalFileName = "invoice.pdf",
            storedRelativePath = stored1.relativePath,
            mimeType = "application/pdf",
            fileSizeBytes = stored1.sizeBytes,
            sha256Hash = stored1.sha256Hash,
            pageCount = 1,
            categoryId = DocVaultDatabase.DEFAULT_CATEGORY_ID,
            categoryName = "General",
            extractionStatus = ExtractionStatus.COMPLETED,
            uploadedAt = System.currentTimeMillis(),
            updatedAt = System.currentTimeMillis()
        )

        val okReport = storage.verifyIntegrity(listOf(docA))
        assertEquals(1, okReport.validCount)
        assertTrue(okReport.corruptedFiles.isEmpty())

        // Tamper the file to verify integrity check catches corruption
        storage.getFile(stored1.relativePath).writeBytes("tampered".toByteArray())
        val badReport = storage.verifyIntegrity(listOf(docA))
        assertEquals(0, badReport.validCount)
        assertEquals(1, badReport.corruptedFiles.size)

        storage.deleteDocumentDirectory("doc-a")
        storage.deleteDocumentDirectory("doc-b")
    }

    @Test
    fun pdfTextExtractor_parsesFlateCompressedPdfText() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pdfFile = File(context.cacheDir, "sample_flate.pdf")
        val contentStream = "BT /F1 12 Tf 72 720 Td (Purchase Invoice INV-2026-009) Tj 0 -18 Td (Total Due: 1250 USD) Tj ET"
        val compressed = deflate(contentStream.toByteArray(Charsets.ISO_8859_1))

        val out = ByteArrayOutputStream()
        fun writeStr(s: String) = out.write(s.toByteArray(Charsets.ISO_8859_1))
        writeStr("%PDF-1.4\n")
        writeStr("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
        writeStr("2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n")
        writeStr("3 0 obj\n<< /Type /Page /Parent 2 0 R /Contents 4 0 R >>\nendobj\n")
        writeStr("4 0 obj\n<< /Filter /FlateDecode /Length ${compressed.size} >>\nstream\n")
        out.write(compressed)
        writeStr("\nendstream\nendobj\n%%EOF\n")
        pdfFile.writeBytes(out.toByteArray())

        val extractor = PdfStreamTextExtractor()
        val result = extractor.extract(pdfFile) { _, _ -> }

        assertEquals(ExtractionStatus.COMPLETED, result.status)
        assertEquals(1, result.pages.size)
        assertTrue(result.pages.first().text.contains("INV-2026-009"))
        assertTrue(result.pages.first().text.contains("1250 USD"))
        pdfFile.delete()
    }

    @Test
    fun metadataAnalyzer_detectsInvoiceTypeAndReferenceNumber() {
        val analyzer = RuleBasedMetadataAnalyzer()
        val meta = analyzer.analyze(
            documentId = "d1",
            originalFileName = "acme_invoice_2026.pdf",
            pages = listOf(
                ExtractedPage(
                    pageNumber = 1,
                    text = "TAX INVOICE\nInvoice #INV-2026-441\nDate: 2026-12-27\nAmount Due: 420.00"
                )
            )
        )
        assertEquals("Invoice", meta.detectedType)
        assertTrue(meta.referenceNumbers.contains("INV-2026-441"))
        assertTrue(meta.detectedDates.contains("2026-12-27"))
    }

    @Test
    fun roomFts4Search_findsDocumentContentAndExactPhrase() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = DocVaultDatabase.buildInMemory(context)
        try {
            db.categoryDao().insertAll(DocVaultDatabase.SYSTEM_CATEGORIES)
            val now = System.currentTimeMillis()
            db.documentDao().insert(
                DocumentEntity(
                    id = "doc-1",
                    title = "Site Agreement",
                    originalFileName = "site_agreement.pdf",
                    storedRelativePath = "vault/doc-1/original.pdf",
                    mimeType = "application/pdf",
                    fileSizeBytes = 2048L,
                    sha256Hash = "abc123",
                    pageCount = 2,
                    categoryId = "cat_agreement",
                    extractionStatus = ExtractionStatus.COMPLETED.name,
                    uploadedAt = now,
                    updatedAt = now
                )
            )
            db.documentPageDao().insertAll(
                listOf(
                    DocumentPageEntity(
                        documentId = "doc-1",
                        pageNumber = 1,
                        extractedText = "Construction Site Lease Agreement effective January 2027."
                    ),
                    DocumentPageEntity(
                        documentId = "doc-1",
                        pageNumber = 2,
                        extractedText = "Security deposit refund schedule upon project handover."
                    )
                )
            )
            db.documentMetadataDao().upsert(
                DocumentMetadataEntity(documentId = "doc-1", detectedType = "Agreement", keywords = "lease, deposit")
            )

            val searchEngine = RoomDocumentSearchEngine(
                documentDao = db.documentDao(),
                pageDao = db.documentPageDao(),
                metadataDao = db.documentMetadataDao()
            )

            val page2Hits = searchEngine.search(SearchFilter(query = "handover"))
            assertEquals(1, page2Hits.size)
            assertEquals(2, page2Hits.first().matchedPageNumber)

            val exactHit = searchEngine.search(SearchFilter(query = "deposit refund", exactPhraseOnly = true))
            assertEquals(1, exactHit.size)

            val wrongOrderExact = searchEngine.search(SearchFilter(query = "refund deposit", exactPhraseOnly = true))
            assertTrue(wrongOrderExact.isEmpty())

            val wrongCategory = searchEngine.search(SearchFilter(query = "handover", categoryId = "cat_invoice"))
            assertFalse(wrongCategory.isNotEmpty())
        } finally {
            db.close()
        }
    }

    @Test
    fun localDocumentTextExtractor_runsOcrOnImages() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val imgFile = File(context.cacheDir, "receipt.png")
        val bmp = android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888)
        imgFile.outputStream().use { out ->
            bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
        }
        bmp.recycle()
        val fakeOcr = object : com.example.domain.extraction.OcrEngine {
            override val isAvailable: Boolean = true
            override val engineName: String = "Test OCR"
            override suspend fun recognizeText(
                file: File,
                mimeType: String,
                onProgress: (Float, String) -> Unit
            ): List<ExtractedPage> {
                return listOf(ExtractedPage(pageNumber = 1, text = "Coffee Shop Receipt Total 14.50"))
            }
        }
        val extractor = com.example.data.extraction.LocalDocumentTextExtractor(ocrEngine = fakeOcr)
        val result = extractor.extract(imgFile, "image/png") { _, _ -> }

        assertEquals(ExtractionStatus.COMPLETED, result.status)
        assertEquals(1, result.pages.size)
        assertEquals(8, result.imageWidthPx)
        assertTrue(result.pages.first().text.contains("Coffee Shop Receipt"))
        assertTrue(result.note.orEmpty().contains("Test OCR"))
        imgFile.delete()
    }

    @Test
    fun localDocumentTextExtractor_fallsBackToOcrForScannedPdf() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scannedPdf = File(context.cacheDir, "scanned_blank.pdf").apply {
            writeBytes("%PDF-1.4\n1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n3 0 obj\n<< /Type /Page /Parent 2 0 R >>\nendobj\n%%EOF\n".toByteArray())
        }
        val fakeOcr = object : com.example.domain.extraction.OcrEngine {
            override val isAvailable: Boolean = true
            override val engineName: String = "Test OCR"
            override suspend fun recognizeText(
                file: File,
                mimeType: String,
                onProgress: (Float, String) -> Unit
            ): List<ExtractedPage> {
                return listOf(ExtractedPage(pageNumber = 1, text = "Scanned Electricity Bill 88.20"))
            }
        }
        val extractor = com.example.data.extraction.LocalDocumentTextExtractor(ocrEngine = fakeOcr)
        val result = extractor.extract(scannedPdf, "application/pdf") { _, _ -> }

        assertEquals(ExtractionStatus.COMPLETED, result.status)
        assertEquals(1, result.pages.size)
        assertTrue(result.pages.first().text.contains("Electricity Bill"))
        scannedPdf.delete()
    }

    @Test
    fun roomMigration1To2_preservesDataAndMapsLegacyStatuses() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbFile = File(context.cacheDir, "migration_v1_test.db").apply { delete() }
        val sqlite = android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            sqlite.execSQL(
                """
                CREATE TABLE processing_jobs (
                    id TEXT NOT NULL PRIMARY KEY,
                    document_id TEXT NOT NULL,
                    document_title TEXT NOT NULL,
                    status TEXT NOT NULL,
                    progress REAL NOT NULL,
                    message TEXT NOT NULL,
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL
                )
                """.trimIndent()
            )
            sqlite.execSQL(
                "INSERT INTO processing_jobs VALUES ('j1', 'd1', 'Doc One', 'QUEUED', 0.0, 'Queued', 1000, 1000)"
            )
            sqlite.execSQL(
                "INSERT INTO processing_jobs VALUES ('j2', 'd2', 'Doc Two', 'RUNNING', 0.5, 'Running', 2000, 2000)"
            )
            val supportDb = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory()
                .create(
                    androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
                        .name(dbFile.absolutePath)
                        .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(2) {
                            override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {}
                            override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                        })
                        .build()
                ).writableDatabase
            DocVaultDatabase.MIGRATION_1_2.migrate(supportDb)

            supportDb.query("SELECT id, status, total_pages, retry_count FROM processing_jobs ORDER BY created_at ASC").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("j1", cursor.getString(0))
                assertEquals("WAITING", cursor.getString(1))
                assertEquals(0, cursor.getInt(2))
                assertEquals(0, cursor.getInt(3))
                assertTrue(cursor.moveToNext())
                assertEquals("j2", cursor.getString(0))
                assertEquals("EXTRACTING", cursor.getString(1))
            }
            supportDb.close()
        } finally {
            sqlite.close()
            dbFile.delete()
        }
    }

    @Test
    fun docxTextExtractor_parsesZippedWordDocumentXmlAndRejectsCorrupt() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val docxFile = File(context.cacheDir, "sample.docx")
        java.util.zip.ZipOutputStream(docxFile.outputStream()).use { zos ->
            zos.putNextEntry(java.util.zip.ZipEntry("word/document.xml"))
            val xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                  <w:body>
                    <w:p><w:r><w:t>Vendor Contract Renewal</w:t></w:r></w:p>
                    <w:p><w:r><w:t>Effective Date: 2027-01-15</w:t></w:r></w:p>
                  </w:body>
                </w:document>
            """.trimIndent()
            zos.write(xml.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }

        val extractor = com.example.data.extraction.DocxTextExtractor()
        val ok = extractor.extract(
            file = docxFile,
            onPageCheckpoint = { _, _ -> },
            onProgress = { _, _ -> }
        )
        assertEquals(ExtractionStatus.COMPLETED, ok.status)
        assertTrue(ok.pages.first().text.contains("Vendor Contract Renewal"))
        assertTrue(ok.pages.first().text.contains("2027-01-15"))

        val corrupt = File(context.cacheDir, "corrupt.docx").apply { writeBytes("not-a-zip".toByteArray()) }
        val bad = extractor.extract(
            file = corrupt,
            onPageCheckpoint = { _, _ -> },
            onProgress = { _, _ -> }
        )
        assertEquals(ExtractionStatus.FAILED, bad.status)

        docxFile.delete()
        corrupt.delete()
    }

    @Test
    fun xlsxTextExtractor_parsesNamedSheetsAndSharedStrings() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val xlsxFile = File(context.cacheDir, "budget.xlsx")
        java.util.zip.ZipOutputStream(xlsxFile.outputStream()).use { zos ->
            zos.putNextEntry(java.util.zip.ZipEntry("xl/workbook.xml"))
            zos.write(
                """
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <sheets><sheet name="Q1 Expenses" sheetId="1"/></sheets>
                </workbook>
                """.trimIndent().toByteArray(Charsets.UTF_8)
            )
            zos.closeEntry()

            zos.putNextEntry(java.util.zip.ZipEntry("xl/sharedStrings.xml"))
            zos.write(
                """
                <sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <si><t>Supplier</t></si>
                  <si><t>Acme Steel</t></si>
                </sst>
                """.trimIndent().toByteArray(Charsets.UTF_8)
            )
            zos.closeEntry()

            zos.putNextEntry(java.util.zip.ZipEntry("xl/worksheets/sheet1.xml"))
            zos.write(
                """
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <sheetData>
                    <row r="1">
                      <c r="A1" t="s"><v>0</v></c>
                      <c r="B1" t="s"><v>1</v></c>
                      <c r="C1"><v>4200</v></c>
                    </row>
                  </sheetData>
                </worksheet>
                """.trimIndent().toByteArray(Charsets.UTF_8)
            )
            zos.closeEntry()
        }

        val extractor = com.example.data.extraction.XlsxTextExtractor()
        val result = extractor.extract(xlsxFile) { _, _ -> }
        assertEquals(ExtractionStatus.COMPLETED, result.status)
        assertEquals(1, result.pages.size)
        assertTrue(result.pages.first().text.contains("Q1 Expenses"))
        assertTrue(result.pages.first().text.contains("Acme Steel"))
        assertTrue(result.pages.first().text.contains("4200"))
        xlsxFile.delete()
    }

    @Test
    fun pdfTextExtractor_detectsEncryptedAndInvalidHeaders() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val extractor = PdfStreamTextExtractor()

        val encrypted = File(context.cacheDir, "locked.pdf").apply {
            writeBytes("%PDF-1.7\n1 0 obj\n<< /Encrypt 2 0 R >>\nendobj\n%%EOF\n".toByteArray())
        }
        val encResult = extractor.extract(encrypted) { _, _ -> }
        assertEquals(ExtractionStatus.FAILED, encResult.status)
        assertTrue(encResult.note.orEmpty().contains("password", ignoreCase = true))

        val invalid = File(context.cacheDir, "bad.pdf").apply {
            writeBytes("NOT_A_PDF_FILE".toByteArray())
        }
        val badResult = extractor.extract(invalid) { _, _ -> }
        assertEquals(ExtractionStatus.FAILED, badResult.status)

        encrypted.delete()
        invalid.delete()
    }

    @Test
    fun processingJobDao_handlesFifoCheckpointsCancellationRecoveryAndRetry() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = DocVaultDatabase.buildInMemory(context)
        try {
            db.categoryDao().insertAll(DocVaultDatabase.SYSTEM_CATEGORIES)
            val now = 10_000L
            for (i in 1..2) {
                db.documentDao().insert(
                    DocumentEntity(
                        id = "doc-$i",
                        title = "Doc $i",
                        originalFileName = "doc_$i.pdf",
                        storedRelativePath = "vault/doc-$i/original.pdf",
                        mimeType = "application/pdf",
                        fileSizeBytes = 1024L,
                        sha256Hash = "hash-$i",
                        pageCount = 10,
                        categoryId = DocVaultDatabase.DEFAULT_CATEGORY_ID,
                        extractionStatus = ExtractionStatus.PENDING.name,
                        uploadedAt = now + i,
                        updatedAt = now + i
                    )
                )
            }
            val dao = db.processingJobDao()
            dao.upsert(
                com.example.data.local.entity.ProcessingJobEntity(
                    id = "job-1",
                    documentId = "doc-1",
                    documentTitle = "Doc 1",
                    status = com.example.domain.model.JobStatus.WAITING.name,
                    progress = 0f,
                    message = "Waiting",
                    createdAt = 100L,
                    updatedAt = 100L
                )
            )
            dao.upsert(
                com.example.data.local.entity.ProcessingJobEntity(
                    id = "job-2",
                    documentId = "doc-2",
                    documentTitle = "Doc 2",
                    status = com.example.domain.model.JobStatus.WAITING.name,
                    progress = 0f,
                    message = "Waiting",
                    createdAt = 200L,
                    updatedAt = 200L
                )
            )

            // Duplicate check + FIFO ordering
            assertEquals("job-1", dao.getActiveJobForDocument("doc-1")?.id)
            assertEquals("job-1", dao.getNextWaitingJob()?.id)

            // Checkpoint update + stale running recovery
            dao.upsert(dao.getById("job-1")!!.copy(status = com.example.domain.model.JobStatus.EXTRACTING.name))
            dao.updateCheckpoint("job-1", totalPages = 10, processedPages = 4, progress = 0.4f, message = "Page 4 of 10", updatedAt = 300L)
            dao.reconcileStaleRunningJobs(400L)
            val recovered = dao.getById("job-1")!!
            assertEquals("WAITING", recovered.status)
            assertEquals(4, recovered.processedPages)

            // Cancel single job & cancel remaining
            dao.markCancelled("job-1", 500L, 500L)
            assertEquals("CANCELLED", dao.getById("job-1")!!.status)
            dao.cancelAllPending(600L, 600L)
            assertEquals("CANCELLED", dao.getById("job-2")!!.status)

            // Retry resets status cleanly while preserving checkpoint page count
            dao.resetForRetry("job-1", 700L)
            val retried = dao.getById("job-1")!!
            assertEquals("WAITING", retried.status)
            assertEquals(4, retried.processedPages)
        } finally {
            db.close()
        }
    }

    @Test
    fun queueSummary_computesOverallProgressAcrossActiveBatch() {
        val jobs = listOf(
            com.example.domain.model.ProcessingJob(
                id = "1", documentId = "d1", documentTitle = "A",
                status = com.example.domain.model.JobStatus.COMPLETED, progress = 1f,
                message = "Done", createdAt = 1L, updatedAt = 2L, batchId = "b1"
            ),
            com.example.domain.model.ProcessingJob(
                id = "2", documentId = "d2", documentTitle = "B",
                status = com.example.domain.model.JobStatus.EXTRACTING, progress = 0.5f,
                message = "Page 5 of 10", totalPages = 10, processedPages = 5,
                createdAt = 2L, updatedAt = 3L, batchId = "b1"
            ),
            com.example.domain.model.ProcessingJob(
                id = "3", documentId = "d3", documentTitle = "C",
                status = com.example.domain.model.JobStatus.WAITING, progress = 0f,
                message = "Waiting", createdAt = 3L, updatedAt = 3L, batchId = "b1"
            ),
            com.example.domain.model.ProcessingJob(
                id = "0", documentId = "d0", documentTitle = "Old",
                status = com.example.domain.model.JobStatus.FAILED, progress = 0f,
                message = "Old error", createdAt = 0L, updatedAt = 0L, batchId = "b0"
            )
        )
        val summary = com.example.data.processing.LocalProcessingManager.buildQueueSummary(jobs)
        assertEquals("2", summary.activeJob?.id)
        assertEquals(1, summary.waitingCount)
        assertEquals(1, summary.runningCount)
        assertEquals(1, summary.completedCount)
        assertEquals(1, summary.failedCount)
        assertEquals(0.5f, summary.overallProgress, 0.01f)
    }

    @Test
    fun pdfStreamingExtractor_skipsImagesAndSupportsResumeCheckpoint() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pdfFile = File(context.cacheDir, "textbook_stream.pdf")
        val p1 = deflate("BT /F1 12 Tf 72 720 Td (Chapter One Introduction) Tj ET".toByteArray(Charsets.ISO_8859_1))
        val p2 = deflate("BT /F1 12 Tf 72 720 Td (Chapter Two Thermodynamics) Tj ET".toByteArray(Charsets.ISO_8859_1))
        val fakeImagePayload = ByteArray(128 * 1024) { (it % 251).toByte() }

        val out = ByteArrayOutputStream()
        fun w(s: String) = out.write(s.toByteArray(Charsets.ISO_8859_1))
        w("%PDF-1.5\n")
        w("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
        w("2 0 obj\n<< /Type /Pages /Kids [3 0 R 5 0 R] /Count 2 >>\nendobj\n")
        w("3 0 obj\n<< /Type /Page /Parent 2 0 R /Contents 4 0 R >>\nendobj\n")
        w("4 0 obj\n<< /Filter /FlateDecode /Length ${p1.size} >>\nstream\n")
        out.write(p1)
        w("\nendstream\nendobj\n")
        w("5 0 obj\n<< /Type /Page /Parent 2 0 R /Contents 6 0 R >>\nendobj\n")
        w("6 0 obj\n<< /Filter /FlateDecode /Length ${p2.size} >>\nstream\n")
        out.write(p2)
        w("\nendstream\nendobj\n")
        // Embed a large JPEG image stream that must be skipped without inflating/reading
        w("7 0 obj\n<< /Type /XObject /Subtype /Image /Filter /DCTDecode /Length ${fakeImagePayload.size} >>\nstream\n")
        out.write(fakeImagePayload)
        w("\nendstream\nendobj\n%%EOF\n")
        pdfFile.writeBytes(out.toByteArray())

        val extractor = PdfStreamTextExtractor()
        val checkpoints = mutableListOf<ExtractedPage>()
        val res = extractor.extractStreaming(
            file = pdfFile,
            resumeFromPage = 0,
            onPageCheckpoint = { page, _ -> checkpoints.add(page) },
            onProgress = { _, _ -> },
            paceDelayMs = 0L
        )
        assertEquals(ExtractionStatus.COMPLETED, res.status)
        assertEquals(2, checkpoints.size)
        assertTrue(checkpoints[0].text.contains("Chapter One"))
        assertTrue(checkpoints[1].text.contains("Thermodynamics"))

        // Verify resumeFromPage skips page 1
        val resumedCheckpoints = mutableListOf<ExtractedPage>()
        extractor.extractStreaming(
            file = pdfFile,
            resumeFromPage = 1,
            onPageCheckpoint = { page, _ -> resumedCheckpoints.add(page) },
            onProgress = { _, _ -> },
            paceDelayMs = 0L
        )
        assertEquals(1, resumedCheckpoints.size)
        assertEquals(2, resumedCheckpoints.first().pageNumber)
        pdfFile.delete()
    }

    @Test
    fun handwritingPreprocessor_flattensShadowsAndSuppressesRuledLines() {
        val w = 80
        val h = 60
        val pixels = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                // Dark shadow on left half (110) vs bright paper on right half (240)
                val paper = if (x < w / 2) 110 else 240
                val isRuledLine = (y == 30)
                val isVerticalStroke = (x == 45 && y in 15..45)
                val v = when {
                    isVerticalStroke -> 25
                    isRuledLine -> (paper * 0.65).toInt()
                    else -> paper
                }
                pixels[y * w + x] = android.graphics.Color.rgb(v, v, v)
            }
        }

        val normalized = com.example.data.extraction.HandwritingImagePreprocessor
            .normalizeIlluminationGrayscale(pixels, w, h)
        // After illumination normalization, left shadowed paper and right bright paper should be close
        val leftPaper = normalized[10 * w + 10]
        val rightPaper = normalized[10 * w + 65]
        assertTrue("Expected shadow flattened, got left=$leftPaper right=$rightPaper", kotlin.math.abs(leftPaper - rightPaper) < 25)

        // Suppress horizontal ruled line while keeping the crossing vertical ink stroke dark
        com.example.data.extraction.HandwritingImagePreprocessor
            .suppressHorizontalNotebookLines(normalized, w, h)
        val clearedLinePixel = normalized[30 * w + 20]
        val keptStrokePixel = normalized[30 * w + 45]
        assertTrue("Ruled line should brighten (got $clearedLinePixel)", clearedLinePixel > 200)
        assertTrue("Crossing stroke must stay dark (got $keptStrokePixel)", keptStrokePixel < 120)
    }

    @Test
    fun mlKitOcrEngine_clustersSlantedHandwritingLinesInReadingOrder() {
        val lines = listOf(
            com.example.data.extraction.MlKitOcrEngine.LineEntry(text = "world", centerY = 108, left = 220, height = 30),
            com.example.data.extraction.MlKitOcrEngine.LineEntry(text = "Hello", centerY = 100, left = 20, height = 30),
            com.example.data.extraction.MlKitOcrEngine.LineEntry(text = "notes", centerY = 162, left = 180, height = 30),
            com.example.data.extraction.MlKitOcrEngine.LineEntry(text = "My", centerY = 158, left = 20, height = 30)
        )
        val ordered = com.example.data.extraction.MlKitOcrEngine.clusterLinesByBaseline(lines)
        assertEquals("Hello world\nMy notes", ordered)
    }

    @Test
    fun mlKitOcrEngine_qualityScorePrefersCleanWordsOverNoise() {
        val clean = com.example.data.extraction.MlKitOcrEngine.computeTextQualityScore(
            text = "Newton second law force equals mass times acceleration",
            avgConfidence = 0.86f
        )
        val noisy = com.example.data.extraction.MlKitOcrEngine.computeTextQualityScore(
            text = "| _ ~ N3w | t0^ ~ = ! @ #",
            avgConfidence = 0.34f
        )
        assertTrue("Expected clean=$clean > noisy=$noisy", clean > noisy + 30f)
    }

    @Test
    fun localDocumentTextExtractor_usesSingleSessionStreamingForScannedPdf() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scannedPdf = File(context.cacheDir, "scanned_stream.pdf").apply {
            writeBytes("%PDF-1.4\n1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n3 0 obj\n<< /Type /Page /Parent 2 0 R >>\nendobj\n%%EOF\n".toByteArray())
        }
        var streamingCalls = 0
        var perPageCalls = 0
        val fakeOcr = object : com.example.domain.extraction.OcrEngine {
            override val isAvailable: Boolean = true
            override val engineName: String = "Test OCR"
            override suspend fun recognizeText(file: File, mimeType: String, onProgress: (Float, String) -> Unit): List<ExtractedPage> = emptyList()
            override suspend fun recognizePdfPage(file: File, pageNumberOneBased: Int): ExtractedPage? {
                perPageCalls++
                return null
            }
            override suspend fun recognizePdfPagesStreaming(
                file: File,
                resumeFromPage: Int,
                maxPages: Int,
                paceDelayMs: Long,
                targetPageNumbers: Set<Int>?,
                onPageRecognized: suspend (page: ExtractedPage, totalPages: Int) -> Unit,
                onProgress: (Float, String) -> Unit
            ): Pair<Int, Int> {
                streamingCalls++
                onPageRecognized(ExtractedPage(pageNumber = 1, text = "Textbook Chapter 1"), 1)
                return 1 to 1
            }
        }
        val extractor = com.example.data.extraction.LocalDocumentTextExtractor(ocrEngine = fakeOcr)
        val checkpoints = mutableListOf<ExtractedPage>()
        val result = extractor.extract(
            file = scannedPdf,
            mimeType = "application/pdf",
            onPageCheckpoint = { p, _ -> checkpoints.add(p) },
            onProgress = { _, _ -> }
        )
        assertEquals(1, streamingCalls)
        assertEquals(0, perPageCalls)
        assertEquals(ExtractionStatus.COMPLETED, result.status)
        assertEquals(1, checkpoints.size)
        scannedPdf.delete()
    }

    @Test
    fun roomMigration2To3_addsOcrAndWatermarkColumnsPreservingData() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbFile = File(context.cacheDir, "migration_v2_v3_test.db").apply { delete() }
        val sqlite = android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        try {
            sqlite.execSQL(
                """
                CREATE TABLE document_pages (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    document_id TEXT NOT NULL,
                    page_number INTEGER NOT NULL,
                    extracted_text TEXT NOT NULL,
                    is_manual_entry INTEGER NOT NULL,
                    width_px INTEGER,
                    height_px INTEGER
                )
                """.trimIndent()
            )
            sqlite.execSQL(
                "INSERT INTO document_pages VALUES (1, 'd1', 1, 'Existing native text', 0, NULL, NULL)"
            )
            sqlite.execSQL(
                "INSERT INTO document_pages VALUES (2, 'd1', 2, 'Manual transcript', 1, NULL, NULL)"
            )
            val supportDb = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory()
                .create(
                    androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
                        .name(dbFile.absolutePath)
                        .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(3) {
                            override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {}
                            override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                        })
                        .build()
                ).writableDatabase
            DocVaultDatabase.MIGRATION_2_3.migrate(supportDb)

            supportDb.query(
                "SELECT page_number, extraction_method, ocr_status, watermark_status FROM document_pages ORDER BY page_number ASC"
            ).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("NATIVE_PDF", c.getString(1))
                assertEquals("COMPLETED", c.getString(2))
                assertEquals("NONE", c.getString(3))
                assertTrue(c.moveToNext())
                assertEquals("MANUAL", c.getString(1))
            }
            supportDb.close()
        } finally {
            sqlite.close()
            dbFile.delete()
        }
    }

    @Test
    fun watermarkDetector_identifiesCamScannerOnlyAndProtectsHeadings() {
        val wmOnly = com.example.domain.extraction.WatermarkAndQualityDetector
            .evaluateNativePageText("Scanned by CamScanner\nPage 1 of 72")
        assertEquals(
            com.example.domain.extraction.WatermarkAndQualityDetector.NativeTextVerdict.WATERMARK_ONLY,
            wmOnly.verdict
        )
        assertTrue(wmOnly.strippedWatermarkLines.any { it.contains("CamScanner", ignoreCase = true) })

        val realNative = com.example.domain.extraction.WatermarkAndQualityDetector
            .evaluateNativePageText(
                "Thermodynamics studies heat, work, and internal energy transformations across physical systems in equilibrium and non-equilibrium states under classical and statistical frameworks.\nScanned by CamScanner"
            )
        assertEquals(
            com.example.domain.extraction.WatermarkAndQualityDetector.NativeTextVerdict.SUFFICIENT_NATIVE,
            realNative.verdict
        )
        assertFalse(realNative.cleanedRemainingText.contains("CamScanner", ignoreCase = true))

        // Cross-page detection: remove repeated CamScanner + custom footer (>=60%) but KEEP Chapter headings!
        val edges = (1..10).map { p ->
            com.example.domain.extraction.WatermarkAndQualityDetector.extractEdgeLines(
                pageNumber = p,
                pageText = "Chapter 3 Laws of Motion\nBody paragraph content on page $p explaining inertia.\nScanned by CamScaner\nMyScan Free App"
            )
        }
        val verdict = com.example.domain.extraction.WatermarkAndQualityDetector.detectRepeatedWatermarks(edges)
        val cleaned = com.example.domain.extraction.WatermarkAndQualityDetector.cleanPageWatermarks(
            "Chapter 3 Laws of Motion\nBody paragraph content.\nScanned by CamScaner\nMyScan Free App",
            verdict
        )
        assertEquals(com.example.domain.model.WatermarkStatus.CONFIRMED_REMOVED, cleaned.status)
        assertTrue("Chapter heading must be preserved", cleaned.cleanedText.contains("Chapter 3 Laws of Motion"))
        assertFalse("Known watermark must be removed", cleaned.cleanedText.contains("CamScaner"))
        assertFalse("Repeated short footer must be removed", cleaned.cleanedText.contains("MyScan Free App"))
    }

    @Test
    fun watermarkDetector_marksUncertainRepeatedFooterAsPossibleWithoutDeleting() {
        // Appears on 4 of 10 pages (40%) -> POSSIBLE, kept searchable for user review!
        val edges = (1..10).map { p ->
            val footer = if (p <= 4) "Department Draft Copy" else "Unique note $p"
            com.example.domain.extraction.WatermarkAndQualityDetector.extractEdgeLines(
                pageNumber = p,
                pageText = "Content on page $p\nMore text here.\n$footer"
            )
        }
        val verdict = com.example.domain.extraction.WatermarkAndQualityDetector.detectRepeatedWatermarks(edges)
        val cleaned = com.example.domain.extraction.WatermarkAndQualityDetector.cleanPageWatermarks(
            "Content on page 1\nMore text here.\nDepartment Draft Copy",
            verdict
        )
        assertEquals(com.example.domain.model.WatermarkStatus.POSSIBLE, cleaned.status)
        assertTrue("Uncertain footer must remain searchable", cleaned.cleanedText.contains("Department Draft Copy"))
    }

    @Test
    fun watermarkDetector_mergesAndDeduplicatesNativeAndOcrText() {
        val merged = com.example.domain.extraction.WatermarkAndQualityDetector.mergeAndDeduplicate(
            nativeCleanText = "Figure 2.1 Force Diagram\nScanned by CamScanner",
            ocrCleanText = "Figure 2.1 Force Diagram\nEvery object remains at rest unless acted upon."
        )
        assertFalse(merged.contains("CamScanner"))
        val count = Regex("Force Diagram").findAll(merged).count()
        assertEquals(1, count)
        assertTrue(merged.contains("Every object remains at rest"))
    }

    @Test
    fun hybridExtractor_runsOcrOnAll70CamScannerPagesAndExcludesWatermark() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pdfFile = File(context.cacheDir, "camscanner_70.pdf")
        val out = ByteArrayOutputStream()
        fun w(s: String) = out.write(s.toByteArray(Charsets.ISO_8859_1))
        w("%PDF-1.4\n")
        w("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
        val kidRefs = (1..70).joinToString(" ") { "${it * 2 + 1} 0 R" }
        w("2 0 obj\n<< /Type /Pages /Kids [$kidRefs] /Count 70 >>\nendobj\n")
        val wmStream = deflate("BT /F1 10 Tf 72 20 Td (Scanned by CamScanner) Tj ET".toByteArray(Charsets.ISO_8859_1))
        for (p in 1..70) {
            val pageId = p * 2 + 1
            val contentId = p * 2 + 2
            w("$pageId 0 obj\n<< /Type /Page /Parent 2 0 R /Contents $contentId 0 R >>\nendobj\n")
            w("$contentId 0 obj\n<< /Filter /FlateDecode /Length ${wmStream.size} >>\nstream\n")
            out.write(wmStream)
            w("\nendstream\nendobj\n")
        }
        w("%%EOF\n")
        pdfFile.writeBytes(out.toByteArray())

        var ocrTargetCount = 0
        val fakeOcr = object : com.example.domain.extraction.OcrEngine {
            override val isAvailable: Boolean = true
            override val engineName: String = "Test OCR"
            override suspend fun recognizeText(file: File, mimeType: String, onProgress: (Float, String) -> Unit): List<ExtractedPage> = emptyList()
            override suspend fun recognizePdfPagesStreaming(
                file: File,
                resumeFromPage: Int,
                maxPages: Int,
                paceDelayMs: Long,
                targetPageNumbers: Set<Int>?,
                onPageRecognized: suspend (page: ExtractedPage, totalPages: Int) -> Unit,
                onProgress: (Float, String) -> Unit
            ): Pair<Int, Int> {
                val targets = targetPageNumbers ?: (1..70).toSet()
                ocrTargetCount = targets.size
                for (p in targets.sorted()) {
                    if (p == 42) {
                        // Simulate one corrupt/failed page — remaining 69 pages must still succeed!
                        onPageRecognized(
                            ExtractedPage(
                                pageNumber = p,
                                text = "",
                                extractionMethod = com.example.domain.model.PageExtractionMethod.OCR,
                                ocrStatus = com.example.domain.model.PageOcrStatus.FAILED,
                                processingError = "Corrupt scan on page 42"
                            ),
                            70
                        )
                    } else {
                        onPageRecognized(
                            ExtractedPage(
                                pageNumber = p,
                                text = "Actual textbook text from scanned page $p about biology.",
                                extractionMethod = com.example.domain.model.PageExtractionMethod.OCR,
                                ocrStatus = com.example.domain.model.PageOcrStatus.COMPLETED,
                                ocrConfidence = 0.89f
                            ),
                            70
                        )
                    }
                }
                return 70 to 69
            }
        }

        val extractor = com.example.data.extraction.LocalDocumentTextExtractor(ocrEngine = fakeOcr)
        val saved = mutableListOf<ExtractedPage>()
        val res = extractor.extract(
            file = pdfFile,
            mimeType = "application/pdf",
            onPageCheckpoint = { page, _ -> saved.add(page) },
            onProgress = { _, _ -> }
        )
        assertEquals(70, ocrTargetCount)
        assertEquals(ExtractionStatus.COMPLETED, res.status)
        assertEquals(69, res.ocrPagesCount)
        assertEquals(1, res.failedPagesCount)
        assertEquals(70, saved.size)
        val page1 = saved.first { it.pageNumber == 1 }
        assertTrue(page1.text.contains("Actual textbook text from scanned page 1"))
        assertFalse(page1.text.contains("CamScanner"))
        assertEquals(com.example.domain.model.WatermarkStatus.CONFIRMED_REMOVED, page1.watermarkStatus)
        val page42 = saved.first { it.pageNumber == 42 }
        assertEquals(com.example.domain.model.PageOcrStatus.FAILED, page42.ocrStatus)
        pdfFile.delete()
    }

    @Test
    fun hybridExtractor_mixedPdfSkipsOcrOnNativePageAndRunsOcrOnScannedPage() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pdfFile = File(context.cacheDir, "mixed_2page.pdf")
        val nativeLong = "BT /F1 12 Tf 72 720 Td (This digital page contains plenty of selectable native text discussing mathematics, algebra, geometry, calculus, and linear equations across multiple clean paragraphs for indexing.) Tj ET"
        val p1 = deflate(nativeLong.toByteArray(Charsets.ISO_8859_1))
        val p2 = deflate("BT /F1 10 Tf 72 20 Td (Scanned by CamScanner) Tj ET".toByteArray(Charsets.ISO_8859_1))
        val out = ByteArrayOutputStream()
        fun w(s: String) = out.write(s.toByteArray(Charsets.ISO_8859_1))
        w("%PDF-1.4\n1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
        w("2 0 obj\n<< /Type /Pages /Kids [3 0 R 5 0 R] /Count 2 >>\nendobj\n")
        w("3 0 obj\n<< /Type /Page /Parent 2 0 R /Contents 4 0 R >>\nendobj\n")
        w("4 0 obj\n<< /Filter /FlateDecode /Length ${p1.size} >>\nstream\n"); out.write(p1); w("\nendstream\nendobj\n")
        w("5 0 obj\n<< /Type /Page /Parent 2 0 R /Contents 6 0 R >>\nendobj\n")
        w("6 0 obj\n<< /Filter /FlateDecode /Length ${p2.size} >>\nstream\n"); out.write(p2); w("\nendstream\nendobj\n%%EOF\n")
        pdfFile.writeBytes(out.toByteArray())

        var requestedOcrPages: Set<Int>? = null
        val fakeOcr = object : com.example.domain.extraction.OcrEngine {
            override val isAvailable: Boolean = true
            override val engineName: String = "Test OCR"
            override suspend fun recognizeText(file: File, mimeType: String, onProgress: (Float, String) -> Unit): List<ExtractedPage> = emptyList()
            override suspend fun recognizePdfPagesStreaming(
                file: File,
                resumeFromPage: Int,
                maxPages: Int,
                paceDelayMs: Long,
                targetPageNumbers: Set<Int>?,
                onPageRecognized: suspend (page: ExtractedPage, totalPages: Int) -> Unit,
                onProgress: (Float, String) -> Unit
            ): Pair<Int, Int> {
                requestedOcrPages = targetPageNumbers
                onPageRecognized(
                    ExtractedPage(
                        pageNumber = 2,
                        text = "OCR recovered scanned worksheet on page two.",
                        extractionMethod = com.example.domain.model.PageExtractionMethod.OCR,
                        ocrStatus = com.example.domain.model.PageOcrStatus.COMPLETED,
                        ocrConfidence = 0.91f
                    ),
                    2
                )
                return 2 to 1
            }
        }

        val extractor = com.example.data.extraction.LocalDocumentTextExtractor(ocrEngine = fakeOcr)
        val saved = mutableListOf<ExtractedPage>()
        val res = extractor.extract(
            file = pdfFile,
            mimeType = "application/pdf",
            onPageCheckpoint = { p, _ -> saved.add(p) },
            onProgress = { _, _ -> }
        )
        assertEquals(setOf(2), requestedOcrPages)
        assertEquals(1, res.nativePagesCount)
        assertEquals(1, res.ocrPagesCount)
        assertEquals(com.example.domain.model.PageExtractionMethod.NATIVE_PDF, saved.first { it.pageNumber == 1 }.extractionMethod)
        assertEquals(com.example.domain.model.PageExtractionMethod.OCR, saved.first { it.pageNumber == 2 }.extractionMethod)
        pdfFile.delete()
    }

    private fun deflate(input: ByteArray): ByteArray {
        val deflater = Deflater()
        deflater.setInput(input)
        deflater.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        while (!deflater.finished()) {
            val count = deflater.deflate(buf)
            out.write(buf, 0, count)
        }
        deflater.end()
        return out.toByteArray()
    }
}
