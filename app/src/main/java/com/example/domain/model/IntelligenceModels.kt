package com.example.domain.model

/**
 * Separate lifecycle status for Phase 3A Document Intelligence analysis.
 * Independent from ExtractionStatus so extraction succeeds even if AI analysis needs review or retry.
 */
enum class AiAnalysisStatus(val label: String) {
    WAITING("Waiting"),
    ANALYZING("Analyzing"),
    COMPLETED("Completed"),
    NEEDS_REVIEW("Needs Review"),
    FAILED("Failed");

    companion object {
        fun fromStored(raw: String?): AiAnalysisStatus =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: WAITING
    }
}

enum class FieldVerificationStatus(val label: String) {
    AI_SUGGESTED("AI suggested"),
    USER_VERIFIED("User verified"),
    USER_EDITED("User edited");

    val isProtectedFromOverwrite: Boolean
        get() = this == USER_VERIFIED || this == USER_EDITED

    companion object {
        fun fromStored(raw: String?): FieldVerificationStatus =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: AI_SUGGESTED
    }
}

enum class FieldExtractionMethod(val label: String) {
    LOCAL_PATTERN("Local pattern"),
    LOCAL_HEURISTIC("Local heuristic"),
    OCR_DERIVED("OCR derived"),
    USER_MANUAL("Manual"),
    CLOUD_AI("Cloud AI");

    companion object {
        fun fromStored(raw: String?): FieldExtractionMethod =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: LOCAL_PATTERN
    }
}

enum class DetectedLanguage(val label: String) {
    ENGLISH("English"),
    GUJARATI("Gujarati"),
    MIXED("English + Gujarati"),
    UNKNOWN("Unknown");

    companion object {
        fun fromStored(raw: String?): DetectedLanguage =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: UNKNOWN
    }
}

enum class AiProviderMode(val label: String, val description: String) {
    LOCAL_ONLY("Local only", "Always analyze on-device offline. Never sends data off this phone."),
    ASK_BEFORE_CLOUD("Ask before Cloud", "Use local AI by default. Ask explicit permission before any Gemini cloud call.");

    companion object {
        fun fromStored(raw: String?): AiProviderMode =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: LOCAL_ONLY
    }
}

/**
 * Multimodal content type — strictly separated from DocumentKind and Category
 * so sky/clock/building photographs are never forced into document types.
 */
enum class ContentType(
    val label: String,
    val defaultCategoryName: String,
    val isVisualOnly: Boolean
) {
    SKY_PHOTO("Sky Photograph", "Photography", true),
    CLOCK_PHOTO("Clock Photograph", "Photography", true),
    NATURE_PHOTO("Nature Photograph", "Photography", true),
    BUILDING_PHOTO("Building Photograph", "Photography", true),
    PRODUCT_PHOTO("Product Photograph", "Personal", true),
    PERSON_PHOTO("Person Photograph", "Personal", true),
    SCREENSHOT("Screenshot", "Personal", true),
    DIAGRAM("Diagram", "Education", true),
    CHART("Chart / Graph", "Business", true),
    MAP("Map", "Travel", true),
    HANDWRITTEN_NOTE("Handwritten Note", "Personal", false),
    DOCUMENT("Document", "General", false),
    MIXED_PDF("Mixed PDF (Text + Visuals)", "General", false),
    OTHER_IMAGE("Image", "Photography", true);

    companion object {
        fun fromStored(raw: String?): ContentType =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: DOCUMENT
    }
}

enum class KeywordType(val label: String) {
    ENTITY("Entity"),
    SUBJECT("Subject"),
    VISUAL("Visual"),
    TOPIC("Topic"),
    DATE("Date"),
    AMOUNT("Amount"),
    DOCUMENT_TYPE("Type");

    companion object {
        fun fromStored(raw: String?): KeywordType =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: TOPIC
    }
}

enum class DatasetReviewStatus(val label: String) {
    PENDING("Pending review"),
    APPROVED("Approved"),
    REJECTED("Excluded");

    companion object {
        fun fromStored(raw: String?): DatasetReviewStatus =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: PENDING
    }
}

enum class CloudSyncStatus(val label: String) {
    LOCAL_ONLY("Local only"),
    SYNCED("Synced"),
    PENDING_SYNC("Sync pending"),
    SYNC_ERROR("Sync error");

    companion object {
        fun fromStored(raw: String?): CloudSyncStatus =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: LOCAL_ONLY
    }
}

/**
 * Defines a single schema field relevant to a specific DocumentKind or ContentType.
 */
data class FieldSpec(
    val key: String,
    val label: String,
    val isCurrency: Boolean = false,
    val isDate: Boolean = false
)

/**
 * Extensible document classification types — strictly separated from Category!
 */
enum class DocumentKind(
    val label: String,
    val defaultCategoryName: String,
    val shortTitleLabel: String = label
) {
    PURCHASE_INVOICE("Purchase Invoice", "Business"),
    SALES_INVOICE("Sales Invoice", "Business"),
    PAYMENT_RECEIPT("Payment Receipt", "Finance"),
    ELECTRICITY_BILL("Electricity Bill", "Personal"),
    WATER_BILL("Water Bill", "Personal"),
    GAS_BILL("Gas Bill", "Personal"),
    BANK_STATEMENT("Bank Statement", "Finance"),
    AGREEMENT("Agreement", "Legal"),
    CONTRACT("Contract", "Legal"),
    CERTIFICATE("Certificate", "Education"),
    IDENTITY_DOCUMENT("Identity Document", "Government"),
    EDUCATIONAL_DOCUMENT("Educational Document", "Education"),
    PROPERTY_DOCUMENT("Property Document", "Property"),
    TAX_DOCUMENT("Tax Document", "Finance"),
    LEGAL_DOCUMENT("Legal Document", "Legal"),
    MEDICAL_DOCUMENT("Medical Document", "Health"),
    BUSINESS_REPORT("Business Report", "Business"),
    QUOTATION("Quotation", "Business"),
    PURCHASE_ORDER("Purchase Order", "Business"),
    OTHER("Other / Unknown", "Other", "Document");

    companion object {
        fun fromStored(raw: String?): DocumentKind =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: OTHER
    }
}

/**
 * Extensible registry mapping each DocumentKind or visual ContentType to its relevant extraction schema.
 * Never forces invoice fields onto photographs.
 */
object DocumentTypeRegistry {
    private val invoiceFields = listOf(
        FieldSpec("invoice_number", "Invoice number"),
        FieldSpec("invoice_date", "Invoice date", isDate = true),
        FieldSpec("due_date", "Due date", isDate = true),
        FieldSpec("seller_name", "Seller / vendor"),
        FieldSpec("buyer_name", "Buyer / customer"),
        FieldSpec("gstin", "GSTIN"),
        FieldSpec("subtotal", "Subtotal", isCurrency = true),
        FieldSpec("tax_amount", "Tax amount", isCurrency = true),
        FieldSpec("total_amount", "Total amount", isCurrency = true),
        FieldSpec("currency", "Currency")
    )

    private val billFields = listOf(
        FieldSpec("service_provider", "Service provider"),
        FieldSpec("customer_name", "Customer name"),
        FieldSpec("consumer_number", "Consumer number"),
        FieldSpec("billing_period", "Billing period"),
        FieldSpec("bill_date", "Bill date", isDate = true),
        FieldSpec("due_date", "Due date", isDate = true),
        FieldSpec("amount_payable", "Amount payable", isCurrency = true),
        FieldSpec("currency", "Currency")
    )

    private val agreementFields = listOf(
        FieldSpec("agreement_title", "Agreement title"),
        FieldSpec("parties_involved", "Parties involved"),
        FieldSpec("effective_date", "Effective date", isDate = true),
        FieldSpec("expiry_date", "Expiry date", isDate = true),
        FieldSpec("important_dates", "Important dates", isDate = true),
        FieldSpec("reference_number", "Reference number")
    )

    private val certificateFields = listOf(
        FieldSpec("certificate_type", "Certificate type"),
        FieldSpec("issuing_authority", "Issuing authority"),
        FieldSpec("holder_name", "Holder name"),
        FieldSpec("issue_date", "Issue date", isDate = true),
        FieldSpec("expiry_date", "Expiry date", isDate = true),
        FieldSpec("certificate_number", "Certificate number")
    )

    private val bankStatementFields = listOf(
        FieldSpec("bank_name", "Bank name"),
        FieldSpec("account_holder_name", "Account holder"),
        FieldSpec("statement_period", "Statement period"),
        FieldSpec("opening_balance", "Opening balance", isCurrency = true),
        FieldSpec("closing_balance", "Closing balance", isCurrency = true),
        FieldSpec("currency", "Currency")
    )

    private val receiptFields = listOf(
        FieldSpec("receipt_number", "Receipt number"),
        FieldSpec("receipt_date", "Payment date", isDate = true),
        FieldSpec("merchant_name", "Received by"),
        FieldSpec("payer_name", "Received from"),
        FieldSpec("payment_method", "Payment method"),
        FieldSpec("total_amount", "Amount paid", isCurrency = true),
        FieldSpec("currency", "Currency")
    )

    private val identityFields = listOf(
        FieldSpec("holder_name", "Full name"),
        FieldSpec("id_number", "ID / document number"),
        FieldSpec("date_of_birth", "Date of birth", isDate = true),
        FieldSpec("issuing_authority", "Issuing authority"),
        FieldSpec("issue_date", "Issue date", isDate = true),
        FieldSpec("expiry_date", "Expiry date", isDate = true)
    )

    val photographFields = listOf(
        FieldSpec("main_subject", "Main subject"),
        FieldSpec("visible_objects", "Visible objects"),
        FieldSpec("scene_setting", "Scene / setting"),
        FieldSpec("readable_detail", "Readable detail / time"),
        FieldSpec("visual_attributes", "Visual attributes")
    )

    private val genericFields = listOf(
        FieldSpec("organization", "Organization / issuer"),
        FieldSpec("reference_number", "Reference number"),
        FieldSpec("primary_date", "Document date", isDate = true),
        FieldSpec("total_amount", "Amount mentioned", isCurrency = true)
    )

    private val customSchemas = LinkedHashMap<DocumentKind, List<FieldSpec>>()

    fun registerSchema(kind: DocumentKind, fields: List<FieldSpec>) {
        customSchemas[kind] = fields
    }

    fun fieldsFor(kind: DocumentKind): List<FieldSpec> {
        customSchemas[kind]?.let { return it }
        return when (kind) {
            DocumentKind.PURCHASE_INVOICE,
            DocumentKind.SALES_INVOICE,
            DocumentKind.QUOTATION,
            DocumentKind.PURCHASE_ORDER -> invoiceFields
            DocumentKind.ELECTRICITY_BILL,
            DocumentKind.WATER_BILL,
            DocumentKind.GAS_BILL -> billFields
            DocumentKind.AGREEMENT,
            DocumentKind.CONTRACT,
            DocumentKind.PROPERTY_DOCUMENT,
            DocumentKind.LEGAL_DOCUMENT -> agreementFields
            DocumentKind.CERTIFICATE,
            DocumentKind.EDUCATIONAL_DOCUMENT -> certificateFields
            DocumentKind.BANK_STATEMENT -> bankStatementFields
            DocumentKind.PAYMENT_RECEIPT -> receiptFields
            DocumentKind.IDENTITY_DOCUMENT -> identityFields
            DocumentKind.TAX_DOCUMENT,
            DocumentKind.MEDICAL_DOCUMENT,
            DocumentKind.BUSINESS_REPORT,
            DocumentKind.OTHER -> genericFields
        }
    }

    fun fieldsForContent(contentType: ContentType, kind: DocumentKind): List<FieldSpec> {
        return if (contentType.isVisualOnly && kind == DocumentKind.OTHER) {
            photographFields
        } else {
            fieldsFor(kind)
        }
    }
}

data class DocumentIntelligence(
    val id: String,
    val documentId: String,
    val documentType: DocumentKind,
    val documentTypeUserEdited: Boolean = false,
    val contentType: ContentType = ContentType.DOCUMENT,
    val mainSubject: String? = null,
    val generatedTitle: String? = null,
    val generatedTitleUserEdited: Boolean = false,
    val categoryId: String? = null,
    val categoryUserEdited: Boolean = false,
    val summary: String = "",
    val detailedDescription: String = "",
    val userCorrectedDescription: String? = null,
    val processingStatus: AiAnalysisStatus = AiAnalysisStatus.WAITING,
    val overallConfidence: Float? = null,
    val detectedLanguage: DetectedLanguage = DetectedLanguage.UNKNOWN,
    val conflictNotes: String? = null,
    val aiProvider: String = "LOCAL_RULE_ENGINE",
    val modelVersion: String = "phase3a-local-1.0",
    val datasetConsent: Boolean = false,
    val datasetReviewStatus: DatasetReviewStatus = DatasetReviewStatus.PENDING,
    val cloudSyncStatus: CloudSyncStatus = CloudSyncStatus.LOCAL_ONLY,
    val errorMessage: String? = null,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L
) {
    val effectiveDescription: String
        get() = userCorrectedDescription?.takeIf { it.isNotBlank() }
            ?: detailedDescription.ifBlank { summary }

    val isCloudGenerated: Boolean
        get() = aiProvider.contains("CLOUD", ignoreCase = true) ||
            aiProvider.contains("GEMINI", ignoreCase = true)
}

data class ExtractedField(
    val id: Long = 0L,
    val documentId: String,
    val fieldName: String,
    val fieldLabel: String,
    val fieldValue: String? = null,
    val sourcePage: Int? = null,
    val supportingText: String? = null,
    val confidence: Float? = null,
    val verificationStatus: FieldVerificationStatus = FieldVerificationStatus.AI_SUGGESTED,
    val extractionMethod: FieldExtractionMethod = FieldExtractionMethod.LOCAL_PATTERN,
    val hasConflict: Boolean = false,
    val conflictCandidates: String? = null,
    val updatedAt: Long = 0L
)

data class VisualAnalysisEntry(
    val id: Long = 0L,
    val documentId: String,
    val pageNumber: Int,
    val mainSubject: String,
    val visualDescription: String,
    val detectedObjects: List<String> = emptyList(),
    val sceneType: String? = null,
    val visibleText: String? = null,
    val confidence: Float? = null,
    val providerId: String = "LOCAL_VISION_METADATA",
    val modelVersion: String = "local-meta-1.0",
    val createdAt: Long = 0L
)

data class ValidatedKeyword(
    val keyword: String,
    val keywordType: KeywordType = KeywordType.TOPIC,
    val relevanceScore: Float = 0.7f
)

data class AiProcessingLog(
    val id: Long = 0L,
    val documentId: String,
    val provider: String,
    val model: String,
    val processingStatus: AiAnalysisStatus,
    val processingDurationMs: Long,
    val errorCode: String? = null,
    val createdAt: Long = 0L
)

data class DocumentIntelligenceBundle(
    val intelligence: DocumentIntelligence? = null,
    val fields: List<ExtractedField> = emptyList(),
    val keywords: List<String> = emptyList(),
    val validatedKeywords: List<ValidatedKeyword> = emptyList(),
    val visualAnalyses: List<VisualAnalysisEntry> = emptyList(),
    val processingLogs: List<AiProcessingLog> = emptyList()
)

data class ModelCompatibilityOption(
    val id: String,
    val name: String,
    val downloadSizeLabel: String,
    val minRamGb: Int,
    val minAndroidApi: Int,
    val languageSupport: String,
    val statusLabel: String,
    val isCompatible: Boolean,
    val isActiveDefault: Boolean = false,
    val note: String
)

data class DeviceAiCapabilityReport(
    val totalRamGb: Float,
    val availableStorageMb: Long,
    val androidApiLevel: Int,
    val options: List<ModelCompatibilityOption>
)
