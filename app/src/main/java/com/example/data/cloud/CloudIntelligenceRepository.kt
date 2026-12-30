package com.example.data.cloud

import android.content.Context
import android.util.Log
import androidx.annotation.Keep
import com.example.R
import com.example.domain.model.AiProcessingLog
import com.example.domain.model.DatasetReviewStatus
import com.example.domain.model.DocumentDetail
import com.example.firebase.OperationType
import com.example.firebase.handleFirestoreError
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import java.util.Date

private const val TAG = "CloudIntelRepo"

data class CloudAccountState(
    val uid: String? = null,
    val displayName: String? = null,
    val email: String? = null,
    val isSignedIn: Boolean = false
)

@Keep
@IgnoreExtraProperties
data class CloudDocumentSummary(
    @DocumentId val id: String = "",
    val userId: String = "",
    val localDocumentId: String = "",
    val contentType: String = "DOCUMENT",
    val documentType: String = "OTHER",
    val title: String = "",
    val mainSubject: String? = null,
    val description: String = "",
    val category: String = "General",
    val keywords: List<String> = emptyList(),
    val processingStatus: String = "COMPLETED",
    val detectedLanguage: String? = null,
    val aiProvider: String = "",
    val modelVersion: String = "",
    val createdAt: Date? = null,
    val updatedAt: Date? = null
)

@Keep
@IgnoreExtraProperties
data class CloudDatasetExampleSummary(
    @DocumentId val id: String = "",
    val userId: String = "",
    val sourceDocumentId: String = "",
    val inputType: String = "",
    val aiGeneratedDescription: String = "",
    val userCorrectedDescription: String? = null,
    val aiGeneratedKeywords: List<String> = emptyList(),
    val userCorrectedKeywords: List<String>? = null,
    val contentCategory: String = "",
    val documentType: String = "",
    val consentForModelDevelopment: Boolean = false,
    val reviewStatus: String = "PENDING",
    val modelVersion: String = "",
    val createdAt: Date? = null,
    val updatedAt: Date? = null
)

/**
 * Per-user Cloud Firestore repository storing:
 * - structured multimodal intelligence metadata (never original PDF/image bytes!)
 * - visual analysis entries
 * - structured metadata fields
 * - minimal operational processing logs (no sensitive document text)
 * - separately isolated, explicitly consented dataset examples
 *
 * Uses the named Enterprise Firestore database from `R.string.firestore_database_id`.
 * All reads/writes are strictly gated behind authenticated Google Sign-In (`currentUser.uid`).
 */
class CloudIntelligenceRepository(private val context: Context) {

    private val auth: FirebaseAuth by lazy { Firebase.auth }
    private val firestore: FirebaseFirestore by lazy {
        val dbId = context.getString(R.string.firestore_database_id)
        FirebaseFirestore.getInstance(dbId)
    }

    private val _accountState = MutableStateFlow(currentAccount())
    val accountState: StateFlow<CloudAccountState> = _accountState.asStateFlow()

    private val authListener = FirebaseAuth.AuthStateListener { firebaseAuth ->
        _accountState.value = mapUser(firebaseAuth.currentUser)
    }

    init {
        runCatching { auth.addAuthStateListener(authListener) }
    }

    fun refreshAccountState() {
        _accountState.value = currentAccount()
    }

    private fun currentAccount(): CloudAccountState =
        runCatching { mapUser(auth.currentUser) }.getOrDefault(CloudAccountState())

    private fun mapUser(user: FirebaseUser?): CloudAccountState = CloudAccountState(
        uid = user?.uid,
        displayName = user?.displayName,
        email = user?.email,
        isSignedIn = user != null
    )

    private fun requireUid(): String =
        auth.currentUser?.uid
            ?: throw SecurityException("Sign in with Google first to use your private Cloud Database.")

    private fun sanitizeId(raw: String): String {
        val cleaned = raw.replace(Regex("[^a-zA-Z0-9_\\-]"), "_").take(120)
        return cleaned.ifBlank { "id_default" }
    }

    private fun documentsCol(uid: String) =
        firestore.collection("users").document(uid).collection("documents")

    private fun logsCol(uid: String) =
        firestore.collection("users").document(uid).collection("ai_processing_logs")

    private fun datasetCol(uid: String) =
        firestore.collection("users").document(uid).collection("dataset_examples")

    /**
     * Syncs structured intelligence metadata (no raw PDF/image files!) to Firestore.
     */
    suspend fun syncDocumentIntelligence(
        detail: DocumentDetail,
        categoryName: String
    ): Result<Unit> {
        val uid = runCatching { requireUid() }.getOrElse { return Result.failure(it) }
        val intel = detail.intelligenceBundle.intelligence
            ?: return Result.failure(IllegalStateException("Run AI analysis before syncing metadata to cloud."))
        val docId = sanitizeId(detail.document.id)
        val docRef = documentsCol(uid).document(docId)
        val path = docRef.path

        return try {
            val existingSnap = docRef.get().await()
            val keywords = detail.intelligenceBundle.keywords.take(20)
            val title = (intel.generatedTitle ?: detail.document.title).take(240).ifBlank { "Untitled" }
            val description = intel.effectiveDescription.take(4000)

            val docPayload = buildMap<String, Any?> {
                put("userId", uid)
                put("localDocumentId", docId)
                put("contentType", intel.contentType.name)
                put("documentType", intel.documentType.name)
                put("title", title)
                put("mainSubject", intel.mainSubject?.take(240)?.ifBlank { null })
                put("description", description)
                put("category", categoryName.take(80).ifBlank { "General" })
                put("keywords", keywords)
                put("processingStatus", intel.processingStatus.name)
                put("detectedLanguage", intel.detectedLanguage.name)
                put("aiProvider", intel.aiProvider.take(80).ifBlank { "LOCAL_RULE_ENGINE" })
                put("modelVersion", intel.modelVersion.take(80).ifBlank { "phase3a-local-1.0" })
                put("updatedAt", FieldValue.serverTimestamp())
                if (!existingSnap.exists()) {
                    put("createdAt", FieldValue.serverTimestamp())
                }
            }.filterValues { it != null }

            if (existingSnap.exists()) {
                val updatePayload = docPayload.filterKeys { it != "userId" && it != "localDocumentId" && it != "createdAt" }
                docRef.set(updatePayload, SetOptions.merge()).await()
            } else {
                docRef.set(docPayload).await()
            }

            // Sync page-level visual analyses (bounded up to 10 pages per sync)
            for (v in detail.intelligenceBundle.visualAnalyses.take(10)) {
                val pageKey = "page_${v.pageNumber}"
                val vRef = docRef.collection("visual_analysis").document(pageKey)
                val vSnap = vRef.get().await()
                val vData = buildMap<String, Any?> {
                    put("userId", uid)
                    put("localDocumentId", docId)
                    put("pageNumber", v.pageNumber.coerceIn(1, 5000))
                    put("mainSubject", v.mainSubject.take(240))
                    put("visualDescription", v.visualDescription.take(4000))
                    put("detectedObjects", v.detectedObjects.take(25))
                    put("sceneType", v.sceneType?.take(120)?.ifBlank { null })
                    put("confidence", v.confidence?.toDouble()?.coerceIn(0.0, 1.0))
                    put("modelVersion", v.modelVersion.take(80).ifBlank { "local-meta-1.0" })
                    if (!vSnap.exists()) put("createdAt", FieldValue.serverTimestamp())
                }.filterValues { it != null }
                if (vSnap.exists()) {
                    val vUpdate = vData.filterKeys { it != "userId" && it != "localDocumentId" && it != "createdAt" }
                    vRef.set(vUpdate, SetOptions.merge()).await()
                } else {
                    vRef.set(vData).await()
                }
            }

            // Sync structured metadata fields (bounded up to 25 fields)
            for (f in detail.intelligenceBundle.fields.take(25)) {
                val fieldKey = sanitizeId(f.fieldName)
                val fRef = docRef.collection("metadata_fields").document(fieldKey)
                val fSnap = fRef.get().await()
                val fData = buildMap<String, Any?> {
                    put("userId", uid)
                    put("localDocumentId", docId)
                    put("fieldName", f.fieldName.take(80))
                    put("fieldLabel", f.fieldLabel.take(120))
                    put("fieldValue", f.fieldValue?.take(1000)?.ifBlank { null })
                    put("sourcePage", f.sourcePage?.coerceIn(1, 5000))
                    put("confidence", f.confidence?.toDouble()?.coerceIn(0.0, 1.0))
                    put("verificationStatus", f.verificationStatus.name)
                    put("updatedAt", FieldValue.serverTimestamp())
                }.filterValues { it != null }
                if (fSnap.exists()) {
                    val fUpdate = fData.filterKeys { it != "userId" && it != "localDocumentId" && it != "fieldName" }
                    fRef.set(fUpdate, SetOptions.merge()).await()
                } else {
                    fRef.set(fData).await()
                }
            }

            // Write latest minimal operational processing log (append-only, never stores document text)
            detail.intelligenceBundle.processingLogs.firstOrNull()?.let { latestLog ->
                writeProcessingLog(uid, latestLog)
            }

            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    private suspend fun writeProcessingLog(uid: String, log: AiProcessingLog) {
        val logId = sanitizeId("log_${log.documentId.take(40)}_${log.createdAt}")
        val logRef = logsCol(uid).document(logId)
        val payload = buildMap<String, Any?> {
            put("userId", uid)
            put("localDocumentId", sanitizeId(log.documentId))
            put("provider", log.provider.take(80).ifBlank { "UNKNOWN" })
            put("model", log.model.take(80).ifBlank { "unknown" })
            put("processingStatus", log.processingStatus.name)
            put("processingDurationMs", log.processingDurationMs.coerceIn(0L, 3_600_000L))
            put("errorCode", log.errorCode?.take(120)?.ifBlank { null })
            put("createdAt", FieldValue.serverTimestamp())
        }.filterValues { it != null }
        runCatching {
            if (!logRef.get().await().exists()) {
                logRef.set(payload).await()
            }
        }.onFailure { err ->
            Log.w(TAG, "Non-fatal processing log write skipped: ${err.message}")
        }
    }

    /**
     * Saves an EXPLICITLY consented dataset example isolated under `/users/{uid}/dataset_examples`.
     * Firestore rules enforce `consentForModelDevelopment == true` on create.
     */
    suspend fun saveDatasetExample(
        detail: DocumentDetail,
        categoryName: String,
        consentGranted: Boolean,
        reviewStatus: DatasetReviewStatus = DatasetReviewStatus.PENDING
    ): Result<Unit> {
        if (!consentGranted) {
            return Result.failure(SecurityException("Explicit user consent is required to add a dataset example."))
        }
        val uid = runCatching { requireUid() }.getOrElse { return Result.failure(it) }
        val intel = detail.intelligenceBundle.intelligence
            ?: return Result.failure(IllegalStateException("Analyze the document before contributing an example."))
        val sourceId = sanitizeId(detail.document.id)
        val exampleId = "ex_$sourceId"
        val ref = datasetCol(uid).document(exampleId)
        return try {
            val existingSnap = ref.get().await()
            val payload = buildMap<String, Any?> {
                put("userId", uid)
                put("sourceDocumentId", sourceId)
                put("inputType", intel.contentType.name)
                put("aiGeneratedDescription", intel.detailedDescription.ifBlank { intel.summary }.take(4000))
                put("userCorrectedDescription", intel.userCorrectedDescription?.take(4000)?.ifBlank { null })
                put("aiGeneratedKeywords", detail.intelligenceBundle.keywords.take(20))
                put("contentCategory", categoryName.take(80).ifBlank { "General" })
                put("documentType", intel.documentType.name)
                put("consentForModelDevelopment", true)
                put("reviewStatus", reviewStatus.name)
                put("modelVersion", intel.modelVersion.take(80).ifBlank { "phase3a-local-1.0" })
                put("updatedAt", FieldValue.serverTimestamp())
                if (!existingSnap.exists()) {
                    put("createdAt", FieldValue.serverTimestamp())
                }
            }.filterValues { it != null }
            if (existingSnap.exists()) {
                val updatePayload = payload.filterKeys {
                    it != "userId" && it != "sourceDocumentId" && it != "inputType" &&
                        it != "aiGeneratedDescription" && it != "aiGeneratedKeywords" && it != "createdAt"
                }
                ref.set(updatePayload, SetOptions.merge()).await()
            } else {
                ref.set(payload).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, ref.path)
            Result.failure(e)
        }
    }

    /**
     * Immediately deletes a user's dataset example upon consent withdrawal.
     */
    suspend fun deleteDatasetExample(localDocumentId: String): Result<Unit> {
        val uid = runCatching { requireUid() }.getOrElse { return Result.failure(it) }
        val ref = datasetCol(uid).document("ex_${sanitizeId(localDocumentId)}")
        return try {
            ref.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, ref.path)
            Result.failure(e)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeCloudDocuments(): Flow<List<CloudDocumentSummary>> =
        accountState
            .map { it.uid }
            .distinctUntilChanged()
            .flatMapLatest { uid ->
                callbackFlow {
                    if (uid.isNullOrBlank()) {
                        trySend(emptyList())
                        awaitClose {}
                        return@callbackFlow
                    }
                    val reg = documentsCol(uid).addSnapshotListener { snap, error ->
                        if (error != null) {
                            Log.w(TAG, "Cloud documents listener error: ${error.message}")
                            trySend(emptyList())
                            return@addSnapshotListener
                        }
                        val list = snap?.documents
                            ?.mapNotNull { it.toCloudDocumentSummary() }
                            ?.sortedByDescending { it.updatedAt?.time ?: 0L }
                            .orEmpty()
                        trySend(list)
                    }
                    awaitClose { reg.remove() }
                }
            }

    fun observeCloudDocumentCount(): Flow<Int> =
        observeCloudDocuments().map { it.size }

    suspend fun fetchCloudDocuments(): Result<List<CloudDocumentSummary>> {
        val uid = runCatching { requireUid() }.getOrElse { return Result.failure(it) }
        val col = documentsCol(uid)
        return try {
            val snap = col.get().await()
            val list = snap.documents
                .mapNotNull { it.toCloudDocumentSummary() }
                .sortedByDescending { it.updatedAt?.time ?: 0L }
            Result.success(list)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, col.path)
            Result.failure(e)
        }
    }

    suspend fun deleteCloudDocument(localDocumentId: String): Result<Unit> {
        val uid = runCatching { requireUid() }.getOrElse { return Result.failure(it) }
        val docRef = documentsCol(uid).document(sanitizeId(localDocumentId))
        return try {
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docRef.path)
            Result.failure(e)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeDatasetExamples(): Flow<List<CloudDatasetExampleSummary>> =
        accountState
            .map { it.uid }
            .distinctUntilChanged()
            .flatMapLatest { uid ->
                callbackFlow {
                    if (uid.isNullOrBlank()) {
                        trySend(emptyList())
                        awaitClose {}
                        return@callbackFlow
                    }
                    val reg = datasetCol(uid).addSnapshotListener { snap, error ->
                        if (error != null) {
                            Log.w(TAG, "Dataset examples listener error: ${error.message}")
                            trySend(emptyList())
                            return@addSnapshotListener
                        }
                        val list = snap?.documents?.mapNotNull { it.toDatasetSummary() }.orEmpty()
                        trySend(list)
                    }
                    awaitClose { reg.remove() }
                }
            }

    suspend fun deleteAllUserDatasetExamples(): Result<Int> {
        val uid = runCatching { requireUid() }.getOrElse { return Result.failure(it) }
        return try {
            val snap = datasetCol(uid).get().await()
            for (doc in snap.documents) {
                doc.reference.delete().await()
            }
            Result.success(snap.size())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, datasetCol(uid).path)
            Result.failure(e)
        }
    }

    private fun DocumentSnapshot.toCloudDocumentSummary(): CloudDocumentSummary? {
        return runCatching {
            val raw = toObject(CloudDocumentSummary::class.java) ?: return null
            val created = getDate("createdAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            val updated = getDate("updatedAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            raw.copy(id = id, createdAt = created, updatedAt = updated)
        }.getOrNull()
    }

    private fun DocumentSnapshot.toDatasetSummary(): CloudDatasetExampleSummary? {
        return runCatching {
            val raw = toObject(CloudDatasetExampleSummary::class.java) ?: return null
            val created = getDate("createdAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            val updated = getDate("updatedAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            raw.copy(id = id, createdAt = created, updatedAt = updated)
        }.getOrNull()
    }
}
