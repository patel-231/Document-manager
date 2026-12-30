package com.example.data.backup

import android.content.Context
import android.net.Uri
import com.example.data.local.DocVaultDatabase
import com.example.data.local.dao.CategoryDao
import com.example.data.local.dao.DocumentDao
import com.example.data.local.dao.DocumentMetadataDao
import com.example.data.local.dao.DocumentPageDao
import com.example.data.local.entity.CategoryEntity
import com.example.data.local.entity.DocumentEntity
import com.example.data.local.entity.DocumentMetadataEntity
import com.example.data.local.entity.DocumentPageEntity
import com.example.domain.model.BackupSummary
import com.example.domain.model.RestoreSummary
import com.example.domain.storage.FileStorageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.security.SecureRandom
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.CipherOutputStream
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Creates and restores AES-256-GCM encrypted local backup archives (.dvault).
 * Format: [8B Magic "DVAULT01"] [16B Salt] [12B IV] [AES-256-GCM encrypted ZIP payload]
 * Inside ZIP: manifest.json + files/<documentId>/<filename>
 */
class EncryptedBackupManager(
    private val context: Context,
    private val categoryDao: CategoryDao,
    private val documentDao: DocumentDao,
    private val pageDao: DocumentPageDao,
    private val metadataDao: DocumentMetadataDao,
    private val storageManager: FileStorageManager
) {

    suspend fun exportEncryptedBackup(destinationUri: Uri, passphrase: String): Result<BackupSummary> =
        withContext(Dispatchers.IO) {
            runCatching {
                require(passphrase.length >= 6) { "Passphrase must be at least 6 characters" }

                val categories = categoryDao.getAll()
                val documents = documentDao.getAll()
                val metadata = metadataDao.getAll().associateBy { it.documentId }

                val manifest = JSONObject().apply {
                    put("version", 1)
                    put("exportedAt", System.currentTimeMillis())
                    put("categories", JSONArray().apply {
                        categories.forEach { cat ->
                            put(
                                JSONObject().apply {
                                    put("id", cat.id)
                                    put("name", cat.name)
                                    put("colorKey", cat.colorKey)
                                    put("isSystem", cat.isSystem)
                                }
                            )
                        }
                    })
                    put("documents", JSONArray().apply {
                        documents.forEach { doc ->
                            val pages = pageDao.getByDocumentId(doc.id)
                            val meta = metadata[doc.id]
                            put(
                                JSONObject().apply {
                                    put("id", doc.id)
                                    put("title", doc.title)
                                    put("originalFileName", doc.originalFileName)
                                    put("storedRelativePath", doc.storedRelativePath)
                                    put("mimeType", doc.mimeType)
                                    put("fileSizeBytes", doc.fileSizeBytes)
                                    put("sha256Hash", doc.sha256Hash)
                                    put("pageCount", doc.pageCount)
                                    put("categoryId", doc.categoryId)
                                    put("extractionStatus", doc.extractionStatus)
                                    put("extractionNote", doc.extractionNote ?: JSONObject.NULL)
                                    put("uploadedAt", doc.uploadedAt)
                                    put("updatedAt", doc.updatedAt)
                                    put("pages", JSONArray().apply {
                                        pages.forEach { p ->
                                            put(
                                                JSONObject().apply {
                                                    put("pageNumber", p.pageNumber)
                                                    put("extractedText", p.extractedText)
                                                    put("isManualEntry", p.isManualEntry)
                                                    put("widthPx", p.widthPx ?: JSONObject.NULL)
                                                    put("heightPx", p.heightPx ?: JSONObject.NULL)
                                                }
                                            )
                                        }
                                    })
                                    if (meta != null) {
                                        put("metadata", JSONObject().apply {
                                            put("detectedType", meta.detectedType ?: JSONObject.NULL)
                                            put("suggestedTitle", meta.suggestedTitle ?: JSONObject.NULL)
                                            put("keywords", meta.keywords)
                                            put("detectedDates", meta.detectedDates)
                                            put("referenceNumbers", meta.referenceNumbers)
                                            put("imageWidthPx", meta.imageWidthPx ?: JSONObject.NULL)
                                            put("imageHeightPx", meta.imageHeightPx ?: JSONObject.NULL)
                                            put("capturedDate", meta.capturedDate ?: JSONObject.NULL)
                                            put("notes", meta.notes)
                                        })
                                    }
                                }
                            )
                        }
                    })
                }

                val random = SecureRandom()
                val salt = ByteArray(SALT_LEN).also(random::nextBytes)
                val iv = ByteArray(IV_LEN).also(random::nextBytes)
                val key = deriveKey(passphrase, salt)

                val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                    init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
                }

                var totalFileBytes = 0L
                val outStream = context.contentResolver.openOutputStream(destinationUri)
                    ?: throw IllegalStateException("Cannot write to selected backup destination")

                outStream.use { rawOut ->
                    rawOut.write(MAGIC_BYTES)
                    rawOut.write(salt)
                    rawOut.write(iv)
                    CipherOutputStream(rawOut, cipher).use { cipherOut ->
                        ZipOutputStream(cipherOut).use { zip ->
                            zip.putNextEntry(ZipEntry(MANIFEST_ENTRY))
                            val manifestBytes = manifest.toString().toByteArray(Charsets.UTF_8)
                            zip.write(manifestBytes)
                            zip.closeEntry()

                            for (doc in documents) {
                                val file = storageManager.getFile(doc.storedRelativePath)
                                if (!file.exists()) continue
                                zip.putNextEntry(ZipEntry("files/${doc.storedRelativePath}"))
                                FileInputStream(file).use { fis ->
                                    val buffer = ByteArray(16 * 1024)
                                    while (true) {
                                        val read = fis.read(buffer)
                                        if (read < 0) break
                                        zip.write(buffer, 0, read)
                                        totalFileBytes += read
                                    }
                                }
                                zip.closeEntry()
                            }
                        }
                    }
                }

                BackupSummary(exportedDocuments = documents.size, totalBytes = totalFileBytes)
            }
        }

    suspend fun restoreEncryptedBackup(sourceUri: Uri, passphrase: String): Result<RestoreSummary> =
        withContext(Dispatchers.IO) {
            runCatching {
                require(passphrase.isNotEmpty()) { "Enter the backup passphrase" }
                val inStream = context.contentResolver.openInputStream(sourceUri)
                    ?: throw IllegalStateException("Cannot open selected backup file")

                var manifestJson: JSONObject? = null
                val extractedFiles = HashMap<String, ByteArray>()

                inStream.use { rawIn ->
                    val magic = ByteArray(MAGIC_BYTES.size)
                    if (rawIn.read(magic) != magic.size || !magic.contentEquals(MAGIC_BYTES)) {
                        throw IllegalArgumentException("This file is not a valid DocVault encrypted backup.")
                    }
                    val salt = ByteArray(SALT_LEN)
                    val iv = ByteArray(IV_LEN)
                    if (rawIn.read(salt) != SALT_LEN || rawIn.read(iv) != IV_LEN) {
                        throw IllegalArgumentException("Backup header is incomplete or corrupted.")
                    }

                    val key = deriveKey(passphrase, salt)
                    val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                        init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
                    }

                    CipherInputStream(rawIn, cipher).use { cipherIn ->
                        ZipInputStream(cipherIn).use { zip ->
                            while (true) {
                                val entry = zip.nextEntry ?: break
                                val buffer = ByteArrayOutputStream()
                                zip.copyTo(buffer)
                                if (entry.name == MANIFEST_ENTRY) {
                                    manifestJson = JSONObject(buffer.toString("UTF-8"))
                                } else if (entry.name.startsWith("files/")) {
                                    val relPath = entry.name.removePrefix("files/")
                                    extractedFiles[relPath] = buffer.toByteArray()
                                }
                                zip.closeEntry()
                            }
                        }
                    }
                }

                val manifest = manifestJson
                    ?: throw IllegalArgumentException("Could not decrypt backup. Verify your passphrase and try again.")

                val catArray = manifest.optJSONArray("categories") ?: JSONArray()
                val categoryEntities = mutableListOf<CategoryEntity>()
                for (i in 0 until catArray.length()) {
                    val obj = catArray.getJSONObject(i)
                    categoryEntities.add(
                        CategoryEntity(
                            id = obj.getString("id"),
                            name = obj.getString("name"),
                            colorKey = obj.optString("colorKey", "slate"),
                            isSystem = obj.optBoolean("isSystem", false)
                        )
                    )
                }
                if (categoryEntities.isNotEmpty()) {
                    categoryDao.insertAll(categoryEntities)
                }

                val docArray = manifest.optJSONArray("documents") ?: JSONArray()
                var restored = 0
                var skipped = 0
                var failed = 0

                for (i in 0 until docArray.length()) {
                    val obj = docArray.getJSONObject(i)
                    val hash = obj.getString("sha256Hash")
                    if (documentDao.getByHash(hash) != null) {
                        skipped++
                        continue
                    }

                    val relPath = obj.getString("storedRelativePath")
                    val bytes = extractedFiles[relPath]
                    if (bytes == null) {
                        failed++
                        continue
                    }

                    val docId = obj.getString("id")
                    val stored = storageManager.copyFromBytes(
                        documentId = docId,
                        bytes = bytes,
                        originalFileName = obj.getString("originalFileName"),
                        mimeType = obj.getString("mimeType")
                    )

                    if (!stored.sha256Hash.equals(hash, ignoreCase = true)) {
                        storageManager.deleteDocumentDirectory(docId)
                        failed++
                        continue
                    }

                    val categoryId = obj.optString("categoryId", DocVaultDatabase.DEFAULT_CATEGORY_ID)
                    val safeCategoryId = if (categoryDao.getById(categoryId) != null) {
                        categoryId
                    } else {
                        DocVaultDatabase.DEFAULT_CATEGORY_ID
                    }

                    documentDao.insert(
                        DocumentEntity(
                            id = docId,
                            title = obj.getString("title"),
                            originalFileName = obj.getString("originalFileName"),
                            storedRelativePath = stored.relativePath,
                            mimeType = obj.getString("mimeType"),
                            fileSizeBytes = stored.sizeBytes,
                            sha256Hash = stored.sha256Hash,
                            pageCount = obj.optInt("pageCount", 1),
                            categoryId = safeCategoryId,
                            extractionStatus = obj.optString("extractionStatus", "COMPLETED"),
                            extractionNote = if (obj.isNull("extractionNote")) null else obj.optString("extractionNote"),
                            uploadedAt = obj.optLong("uploadedAt", System.currentTimeMillis()),
                            updatedAt = obj.optLong("updatedAt", System.currentTimeMillis())
                        )
                    )

                    val pagesArray = obj.optJSONArray("pages") ?: JSONArray()
                    val pages = mutableListOf<DocumentPageEntity>()
                    for (pIdx in 0 until pagesArray.length()) {
                        val pObj = pagesArray.getJSONObject(pIdx)
                        pages.add(
                            DocumentPageEntity(
                                documentId = docId,
                                pageNumber = pObj.getInt("pageNumber"),
                                extractedText = pObj.getString("extractedText"),
                                isManualEntry = pObj.optBoolean("isManualEntry", false),
                                widthPx = if (pObj.isNull("widthPx")) null else pObj.optInt("widthPx"),
                                heightPx = if (pObj.isNull("heightPx")) null else pObj.optInt("heightPx")
                            )
                        )
                    }
                    if (pages.isNotEmpty()) {
                        pageDao.insertAll(pages)
                    }

                    val metaObj = obj.optJSONObject("metadata")
                    if (metaObj != null) {
                        metadataDao.upsert(
                            DocumentMetadataEntity(
                                documentId = docId,
                                detectedType = if (metaObj.isNull("detectedType")) null else metaObj.optString("detectedType"),
                                suggestedTitle = if (metaObj.isNull("suggestedTitle")) null else metaObj.optString("suggestedTitle"),
                                keywords = metaObj.optString("keywords", ""),
                                detectedDates = metaObj.optString("detectedDates", ""),
                                referenceNumbers = metaObj.optString("referenceNumbers", ""),
                                imageWidthPx = if (metaObj.isNull("imageWidthPx")) null else metaObj.optInt("imageWidthPx"),
                                imageHeightPx = if (metaObj.isNull("imageHeightPx")) null else metaObj.optInt("imageHeightPx"),
                                capturedDate = if (metaObj.isNull("capturedDate")) null else metaObj.optString("capturedDate"),
                                notes = metaObj.optString("notes", "")
                            )
                        )
                    }
                    restored++
                }

                RestoreSummary(
                    restoredDocuments = restored,
                    skippedDuplicates = skipped,
                    failedDocuments = failed
                )
            }
        }

    private fun deriveKey(passphrase: String, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, PBKDF2_ITERATIONS, AES_KEY_BITS)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val keyBytes = factory.generateSecret(spec).encoded
        return SecretKeySpec(keyBytes, "AES")
    }

    companion object {
        private val MAGIC_BYTES = "DVAULT01".toByteArray(Charsets.US_ASCII)
        private const val MANIFEST_ENTRY = "manifest.json"
        private const val SALT_LEN = 16
        private const val IV_LEN = 12
        private const val GCM_TAG_BITS = 128
        private const val AES_KEY_BITS = 256
        private const val PBKDF2_ITERATIONS = 100_000
    }
}
