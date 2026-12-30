package com.example.data.storage

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.webkit.MimeTypeMap
import com.example.domain.model.Document
import com.example.domain.model.IntegrityReport
import com.example.domain.storage.FileStorageManager
import com.example.domain.storage.StoredFileInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Locale

/**
 * Manages private, app-scoped internal storage for original documents.
 * Files live strictly in context.filesDir/vault/<documentId>/original.<ext>
 * and are never modified after ingestion.
 */
class InternalFileStorageManager(
    private val context: Context
) : FileStorageManager {

    private val vaultRoot: File
        get() = File(context.filesDir, VAULT_DIR_NAME).apply {
            if (!exists()) mkdirs()
        }

    override suspend fun copyFromUri(
        documentId: String,
        uri: Uri,
        originalFileName: String,
        mimeType: String
    ): StoredFileInfo = withContext(Dispatchers.IO) {
        val inputStream = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Unable to open selected document stream")
        inputStream.use { stream ->
            writeStreamAtomically(documentId, stream, originalFileName, mimeType)
        }
    }

    override suspend fun copyFromBytes(
        documentId: String,
        bytes: ByteArray,
        originalFileName: String,
        mimeType: String
    ): StoredFileInfo = withContext(Dispatchers.IO) {
        bytes.inputStream().use { stream ->
            writeStreamAtomically(documentId, stream, originalFileName, mimeType)
        }
    }

    private fun writeStreamAtomically(
        documentId: String,
        input: InputStream,
        originalFileName: String,
        mimeType: String
    ): StoredFileInfo {
        val ext = resolveExtension(originalFileName, mimeType)
        val docDir = File(vaultRoot, sanitizeSegment(documentId))
        if (!docDir.exists() && !docDir.mkdirs()) {
            throw IllegalStateException("Unable to create vault directory")
        }

        val targetName = if (ext.isNotBlank()) "original.$ext" else "original"
        val finalFile = File(docDir, targetName)
        val tempFile = File(docDir, "$targetName.part")

        val digest = MessageDigest.getInstance("SHA-256")
        var bytesWritten = 0L

        try {
            DigestInputStream(input, digest).use { digestIn ->
                FileOutputStream(tempFile).use { out ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val read = digestIn.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        bytesWritten += read
                    }
                    out.fd.sync()
                }
            }
            if (finalFile.exists()) finalFile.delete()
            if (!tempFile.renameTo(finalFile)) {
                tempFile.copyTo(finalFile, overwrite = true)
                tempFile.delete()
            }
        } catch (t: Throwable) {
            tempFile.delete()
            if (!finalFile.exists()) {
                docDir.deleteRecursively()
            }
            throw t
        }

        val hashHex = digest.digest().toHexString()
        val relativePath = "$VAULT_DIR_NAME/${sanitizeSegment(documentId)}/$targetName"
        return StoredFileInfo(
            relativePath = relativePath,
            sizeBytes = bytesWritten,
            sha256Hash = hashHex
        )
    }

    override fun getFile(relativePath: String): File {
        val normalized = relativePath.trimStart('/')
        val candidate = File(context.filesDir, normalized).canonicalFile
        val rootCanonical = vaultRoot.canonicalFile
        if (!candidate.path.startsWith(rootCanonical.path)) {
            throw SecurityException("Invalid vault path reference")
        }
        return candidate
    }

    override fun openReadOnlyDescriptor(relativePath: String): ParcelFileDescriptor? {
        val file = getFile(relativePath)
        if (!file.exists()) return null
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override suspend fun deleteFile(relativePath: String): Boolean = withContext(Dispatchers.IO) {
        val file = getFile(relativePath)
        val deleted = file.exists() && file.delete()
        val parent = file.parentFile
        if (parent != null && parent != vaultRoot && parent.list().isNullOrEmpty()) {
            parent.delete()
        }
        deleted
    }

    override suspend fun deleteDocumentDirectory(documentId: String): Unit = withContext(Dispatchers.IO) {
        val docDir = File(vaultRoot, sanitizeSegment(documentId))
        if (docDir.exists()) {
            docDir.deleteRecursively()
        }
    }

    override suspend fun clearAllVaultFiles(): Unit = withContext(Dispatchers.IO) {
        if (vaultRoot.exists()) {
            vaultRoot.deleteRecursively()
        }
        vaultRoot.mkdirs()
    }

    override suspend fun computeSha256(file: File): String = withContext(Dispatchers.IO) {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { fis ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = fis.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().toHexString()
    }

    override suspend fun calculateTotalStorageBytes(): Long = withContext(Dispatchers.IO) {
        if (!vaultRoot.exists()) return@withContext 0L
        vaultRoot.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    override suspend fun verifyIntegrity(documents: List<Document>): IntegrityReport =
        withContext(Dispatchers.IO) {
            var validCount = 0
            var missingCount = 0
            val corrupted = mutableListOf<String>()

            for (doc in documents) {
                val file = runCatching { getFile(doc.storedRelativePath) }.getOrNull()
                if (file == null || !file.exists()) {
                    missingCount++
                    corrupted.add(doc.title)
                } else {
                    val actualHash = runCatching { computeSha256(file) }.getOrNull()
                    if (actualHash != null && actualHash.equals(doc.sha256Hash, ignoreCase = true)) {
                        validCount++
                    } else {
                        corrupted.add(doc.title)
                    }
                }
            }

            IntegrityReport(
                checkedCount = documents.size,
                validCount = validCount,
                missingCount = missingCount,
                corruptedFiles = corrupted,
                checkedAt = System.currentTimeMillis()
            )
        }

    private fun resolveExtension(fileName: String, mimeType: String): String {
        val fromName = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (fromName.matches(Regex("[a-z0-9]{1,8}"))) return fromName
        val fromMime = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType)
        return fromMime?.lowercase(Locale.ROOT).orEmpty()
    }

    private fun sanitizeSegment(raw: String): String =
        raw.replace(Regex("[^A-Za-z0-9_\\-]"), "_")

    private fun ByteArray.toHexString(): String =
        joinToString("") { "%02x".format(it) }

    companion object {
        const val VAULT_DIR_NAME = "vault"
        private const val DEFAULT_BUFFER_SIZE = 16 * 1024
    }
}
