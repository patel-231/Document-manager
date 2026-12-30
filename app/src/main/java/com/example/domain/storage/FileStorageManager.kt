package com.example.domain.storage

import android.net.Uri
import android.os.ParcelFileDescriptor
import com.example.domain.model.IntegrityReport
import com.example.domain.model.Document
import java.io.File

data class StoredFileInfo(
    val relativePath: String,
    val sizeBytes: Long,
    val sha256Hash: String
)

interface FileStorageManager {
    suspend fun copyFromUri(
        documentId: String,
        uri: Uri,
        originalFileName: String,
        mimeType: String
    ): StoredFileInfo

    suspend fun copyFromBytes(
        documentId: String,
        bytes: ByteArray,
        originalFileName: String,
        mimeType: String
    ): StoredFileInfo

    fun getFile(relativePath: String): File

    fun openReadOnlyDescriptor(relativePath: String): ParcelFileDescriptor?

    suspend fun deleteFile(relativePath: String): Boolean

    suspend fun deleteDocumentDirectory(documentId: String)

    suspend fun clearAllVaultFiles()

    suspend fun computeSha256(file: File): String

    suspend fun calculateTotalStorageBytes(): Long

    suspend fun verifyIntegrity(documents: List<Document>): IntegrityReport
}
