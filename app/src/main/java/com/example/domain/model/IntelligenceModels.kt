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
    ASK_BEFORE_CLOUD("Ask before Cloud", "Use local AI by default. Ask explicit permission before any cloud call.");

    companion object {
        fun fromStored(raw: String?): AiProviderMode =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: LOCAL_ONLY
    }
}

/**
 * Defines a single schema field relevant to a specific DocumentKind.
 */
data class FieldSpec(
    val key: String,
    val label: String,
    val isCurrency: Boolean = false,
    val isDate: Boolean = false
)

/**
 * Extensible document classification types — strictly separated from Category!
 * E.g. DocumentKind.PURCHASE_INVOICE typically belongs to Category "Business".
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
 * Extensible registry mapping each DocumentKind to its relevant extraction schema.
 * Ensures invoices get invoice fields, bills get bill fields, agreements get agreement fields, etc.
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
}

data class DocumentIntelligence(
    val id: String,
    val documentId: String,
    val documentType: DocumentKind,
    val documentTypeUserEdited: Boolean = false,
    val generatedTitle: String? = null,
    val generatedTitleUserEdited: Boolean = false,
    val categoryId: String? = null,
    val categoryUserEdited: Boolean = false,
    val summary: String = "",
    val processingStatus: AiAnalysisStatus = AiAnalysisStatus.WAITING,
    val overallConfidence: Float? = null,
    val detectedLanguage: DetectedLanguage = DetectedLanguage.UNKNOWN,
    val conflictNotes: String? = null,
    val aiProvider: String = "LOCAL_RULE_ENGINE",
    val modelVersion: String = "phase3a-local-1.0",
    val errorMessage: String? = null,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L
)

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

data class DocumentIntelligenceBundle(
    val intelligence: DocumentIntelligence? = null,
    val fields: List<ExtractedField> = emptyList(),
    val keywords: List<String> = emptyList()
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
