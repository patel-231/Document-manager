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
