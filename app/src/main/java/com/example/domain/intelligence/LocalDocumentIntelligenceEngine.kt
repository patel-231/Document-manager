package com.example.domain.intelligence

import com.example.domain.model.AiAnalysisStatus
import com.example.domain.model.ContentType
import com.example.domain.model.DetectedLanguage
import com.example.domain.model.DocumentKind
import com.example.domain.model.ExtractedField
import com.example.domain.model.KeywordType
import com.example.domain.model.PageOcrStatus
import com.example.domain.model.ValidatedKeyword
import java.util.Locale

/**
 * Offline, privacy-first, deterministic local AI engine for Phase 3A Document Intelligence.
 *
 * Works immediately on every Android 7.0+ (API 24–37) device with zero downloads, zero network
 * calls, and bounded memory usage even on 70+ page scanned PDFs.
 *
 * Supports English and Gujarati script detection + common Gujarati document keywords.
 * Never fabricates missing information and explicitly flags conflicts & low confidence.
 */
class RuleBasedLocalAIProvider : LocalTextAIProvider {
    override val providerId: String = PROVIDER_ID
    override val displayName: String = "DocVault Local AI"
    override val modelVersion: String = MODEL_VERSION
    override val isAvailable: Boolean = true
    override val unavailableReason: String? = null

    private val stopWords = setOf(
        "the", "and", "for", "that", "this", "with", "from", "your", "have", "will", "been",
        "were", "what", "when", "where", "which", "their", "about", "there", "would", "could",
        "should", "into", "more", "other", "such", "only", "also", "than", "then", "them",
        "they", "some", "page", "date", "total", "amount", "number", "please", "thank", "thanks",
        "document", "file", "copy", "original", "scanned", "camscanner", "adobe", "http", "https",
        "www", "com", "hereby", "shall", "under", "upon", "said", "made", "paid", "dear", "sir"
    )

    private val classificationRules: List<Pair<DocumentKind, List<Pair<String, Int>>>> = listOf(
        DocumentKind.ELECTRICITY_BILL to listOf(
            "electricity bill" to 6, "electric bill" to 6, "power supply" to 4, "kwh" to 5,
            "meter reading" to 5, "energy charges" to 5, "consumer no" to 4, "units consumed" to 5,
            "torrent power" to 5, "dgvcl" to 5, "mgvcl" to 5, "pgvcl" to 5, "ugvcl" to 5,
            "વીજળી બિલ" to 6, "વીજ બિલ" to 6, "ગ્રાહક નંબર" to 4
        ),
        DocumentKind.WATER_BILL to listOf(
            "water bill" to 6, "water charges" to 5, "water supply" to 4, "sewerage" to 4,
            "liters consumed" to 5, "municipal water" to 5, "પાણી બિલ" to 6
        ),
        DocumentKind.GAS_BILL to listOf(
            "gas bill" to 6, "piped gas" to 5, "png" to 3, "scm" to 4, "calorific value" to 5,
            "gujarat gas" to 5, "adani gas" to 5, "ગેસ બિલ" to 6
        ),
        DocumentKind.BANK_STATEMENT to listOf(
            "bank statement" to 7, "account statement" to 6, "statement of account" to 6,
            "opening balance" to 6, "closing balance" to 6, "statement period" to 5,
            "ifsc" to 4, "branch code" to 4, "debit" to 2, "credit" to 2, "બેંક" to 4, "બેલેન્સ" to 5
        ),
        DocumentKind.PURCHASE_INVOICE to listOf(
            "purchase invoice" to 7, "vendor invoice" to 6, "supplier invoice" to 6,
            "bill to" to 3, "gstin" to 4, "tax invoice" to 4, "invoice no" to 4, "cgst" to 3,
            "sgst" to 3, "igst" to 3, "purchase" to 2, "ઇનવોઇસ" to 5, "જીએસટી" to 4
        ),
        DocumentKind.SALES_INVOICE to listOf(
            "sales invoice" to 7, "tax invoice" to 5, "customer invoice" to 6, "sold by" to 4,
            "invoice no" to 4, "gstin" to 4, "subtotal" to 3, "grand total" to 3
        ),
        DocumentKind.QUOTATION to listOf(
            "quotation" to 6, "price quote" to 6, "estimate" to 4, "valid for" to 3, "quote no" to 5
        ),
        DocumentKind.PURCHASE_ORDER to listOf(
            "purchase order" to 7, "p.o. no" to 6, "po number" to 6, "ship to" to 4, "delivery date" to 4
        ),
        DocumentKind.PAYMENT_RECEIPT to listOf(
            "payment receipt" to 7, "received with thanks" to 6, "receipt no" to 5, "amount paid" to 4,
            "payment method" to 4, "upi" to 3, "cashier" to 4, "રસીદ" to 5
        ),
        DocumentKind.AGREEMENT to listOf(
            "agreement" to 5, "memorandum of understanding" to 6, "lease agreement" to 7,
            "rental agreement" to 7, "effective date" to 4, "parties involved" to 5,
            "hereby agree" to 5, "witnesseth" to 5, "કરાર" to 6
        ),
        DocumentKind.CONTRACT to listOf(
            "contract" to 6, "terms and conditions" to 4, "termination" to 4, "governing law" to 5,
            "service level" to 4, "indemnity" to 5
        ),
        DocumentKind.CERTIFICATE to listOf(
            "certificate" to 6, "this is to certify" to 7, "certify that" to 6, "awarded to" to 5,
            "presented to" to 5, "certificate no" to 5, "issuing authority" to 5, "પ્રમાણપત્ર" to 7
        ),
        DocumentKind.EDUCATIONAL_DOCUMENT to listOf(
            "marksheet" to 6, "transcript" to 6, "university" to 4, "semester" to 5, "roll number" to 5,
            "cgpa" to 5, "sgpa" to 5, "examination" to 4, "degree" to 4, "diploma" to 5, "syllabus" to 4,
            "textbook" to 4, "chapter" to 3, "exercise" to 3, "theorem" to 4
        ),
        DocumentKind.IDENTITY_DOCUMENT to listOf(
            "passport" to 6, "driver license" to 6, "driving licence" to 6, "national id" to 6,
            "identity card" to 6, "date of birth" to 5, "aadhaar" to 6, "pan card" to 6, "voter id" to 6
        ),
        DocumentKind.PROPERTY_DOCUMENT to listOf(
            "sale deed" to 7, "title deed" to 7, "property tax" to 6, "land registry" to 6,
            "survey number" to 5, "plot no" to 4, "conveyance" to 5, "mortgage" to 5, "દસ્તાવેજ" to 5
        ),
        DocumentKind.TAX_DOCUMENT to listOf(
            "income tax" to 6, "itr" to 5, "form 16" to 7, "tax return" to 6, "assessment year" to 6,
            "tds" to 4, "pan" to 2, "tax filing" to 5
        ),
        DocumentKind.LEGAL_DOCUMENT to listOf(
            "affidavit" to 6, "court" to 4, "legal notice" to 7, "advocate" to 5, "notary" to 5,
            "petition" to 5, "plaintiff" to 5, "defendant" to 5, "power of attorney" to 7
        ),
        DocumentKind.MEDICAL_DOCUMENT to listOf(
            "prescription" to 6, "patient name" to 6, "diagnosis" to 6, "hospital" to 4,
            "laboratory report" to 6, "blood test" to 5, "doctor" to 4, "dosage" to 5, "dr." to 3
        ),
        DocumentKind.BUSINESS_REPORT to listOf(
            "executive summary" to 6, "quarterly report" to 6, "annual report" to 6, "findings" to 4,
            "financial summary" to 5, "performance review" to 5, "revenue" to 3, "analysis" to 3
        )
    )

    override suspend fun analyze(request: AiAnalysisRequest): Result<AiAnalysisOutput> = runCatching {
        val now = System.currentTimeMillis()
        val nonEmptyPages = request.pages.filter { it.text.isNotBlank() }
        val isImage = request.mimeType.startsWith("image/", ignoreCase = true)

        if (nonEmptyPages.isEmpty()) {
            val cleanFallback = cleanFilenameTitle(request.originalFileName)
            val fallbackContentType = if (isImage) ContentType.OTHER_IMAGE else ContentType.DOCUMENT
            val fallbackCategory = (request.forcedKind ?: DocumentKind.OTHER).let {
                if (isImage && it == DocumentKind.OTHER) fallbackContentType.defaultCategoryName else it.defaultCategoryName
            }
            val fallbackSummary = if (isImage) {
                "No readable text found in this image offline. Use Cloud Multimodal AI to identify scenes, objects, or readable details like a clock time."
            } else {
                "No readable text is available yet for automatic analysis. Run OCR or add manual text to enable document understanding."
            }
            return@runCatching AiAnalysisOutput(
                documentType = request.forcedKind ?: DocumentKind.OTHER,
                contentType = fallbackContentType,
                mainSubject = null,
                suggestedCategoryName = fallbackCategory,
                generatedTitle = cleanFallback,
                summary = fallbackSummary,
                detailedDescription = fallbackSummary,
                fields = emptyList(),
                keywords = emptyList(),
                validatedKeywords = emptyList(),
                overallConfidence = 0f,
                detectedLanguage = DetectedLanguage.UNKNOWN,
                status = AiAnalysisStatus.NEEDS_REVIEW,
                conflictNotes = null,
                providerId = providerId,
                modelVersion = modelVersion,
                processingDurationMs = (System.currentTimeMillis() - now).coerceAtLeast(0L)
            )
        }

        // Process bounded sample for classification/language (chunked safely across huge docs)
        val sampledForClassification = buildBoundedSample(nonEmptyPages, MAX_CLASSIFICATION_CHARS)
        val language = detectLanguage(sampledForClassification)
        val (detectedKind, classificationConfidence) = if (request.forcedKind != null) {
            request.forcedKind to 0.95f
        } else {
            classify(request.originalFileName, sampledForClassification)
        }

        // Stream page-by-page for field extraction & conflict detection (keeps exact sourcePage)
        val (fields, conflictNotes) = IntelligenceFieldExtractor.extractFieldsForKind(
            documentId = request.documentId,
            kind = detectedKind,
            pages = nonEmptyPages,
            now = now
        )

        val generatedTitle = buildMeaningfulTitle(
            originalFileName = request.originalFileName,
            kind = detectedKind,
            fields = fields
        )

        val validatedKeywords = extractValidatedKeywords(
            originalFileName = request.originalFileName,
            kind = detectedKind,
            fields = fields,
            pages = nonEmptyPages
        )
        val keywords = validatedKeywords.map { it.keyword }

        val summary = buildGroundedSummary(
            kind = detectedKind,
            totalPages = request.totalPages.coerceAtLeast(nonEmptyPages.maxOf { it.pageNumber }),
            fields = fields,
            conflictNotes = conflictNotes,
            language = language
        )

        val populatedFields = fields.filter { !it.fieldValue.isNullOrBlank() }
        val avgFieldConfidence = if (populatedFields.isNotEmpty()) {
            populatedFields.mapNotNull { it.confidence }.average().toFloat()
        } else {
            classificationConfidence * 0.6f
        }
        val overallConfidence = ((classificationConfidence * 0.55f) + (avgFieldConfidence * 0.45f)).coerceIn(0f, 0.96f)

        val hasLowOcrPages = nonEmptyPages.any { it.ocrStatus == PageOcrStatus.LOW_CONFIDENCE || it.ocrStatus == PageOcrStatus.FAILED }
        val status = when {
            conflictNotes.isNotEmpty() -> AiAnalysisStatus.NEEDS_REVIEW
            detectedKind == DocumentKind.OTHER -> AiAnalysisStatus.NEEDS_REVIEW
            overallConfidence < 0.55f -> AiAnalysisStatus.NEEDS_REVIEW
            hasLowOcrPages && populatedFields.isEmpty() -> AiAnalysisStatus.NEEDS_REVIEW
            else -> AiAnalysisStatus.COMPLETED
        }

        val resolvedContentType = when {
            isImage && detectedKind == DocumentKind.OTHER -> ContentType.OTHER_IMAGE
            request.mimeType.equals("application/pdf", ignoreCase = true) &&
                request.totalPages > 1 &&
                request.pages.any { it.text.isBlank() } -> ContentType.MIXED_PDF
            else -> ContentType.DOCUMENT
        }
        val inferredSubject = fields.firstOrNull {
            it.fieldName in setOf(
                "seller_name", "service_provider", "bank_name", "agreement_title",
                "certificate_type", "merchant_name", "organization"
            ) && !it.fieldValue.isNullOrBlank()
        }?.fieldValue ?: detectedKind.takeIf { it != DocumentKind.OTHER }?.label

        AiAnalysisOutput(
            documentType = detectedKind,
            contentType = resolvedContentType,
            mainSubject = inferredSubject,
            suggestedCategoryName = if (resolvedContentType == ContentType.OTHER_IMAGE && detectedKind == DocumentKind.OTHER) {
                resolvedContentType.defaultCategoryName
            } else {
                detectedKind.defaultCategoryName
            },
            generatedTitle = generatedTitle,
            summary = summary,
            detailedDescription = summary,
            fields = fields,
            keywords = keywords,
            validatedKeywords = validatedKeywords,
            overallConfidence = overallConfidence,
            detectedLanguage = language,
            status = status,
            conflictNotes = conflictNotes.takeIf { it.isNotEmpty() }?.joinToString(" · "),
            providerId = providerId,
            modelVersion = modelVersion,
            processingDurationMs = (System.currentTimeMillis() - now).coerceAtLeast(0L)
        )
    }

    private fun buildBoundedSample(pages: List<AiPageInput>, maxChars: Int): String {
        val sb = StringBuilder()
        // Prioritize first 4 pages and last page (totals/signatures often appear at the end!)
        val priority = if (pages.size <= 5) {
            pages
        } else {
            (pages.take(4) + pages.last()).distinctBy { it.pageNumber }
        }
        for (p in priority) {
            val remaining = maxChars - sb.length
            if (remaining <= 0) break
            sb.append(p.text.take(remaining)).append('\n')
        }
        return sb.toString()
    }

    private fun detectLanguage(text: String): DetectedLanguage {
        var latin = 0
        var gujarati = 0
        for (ch in text) {
            when {
                ch in '\u0A80'..'\u0AFF' -> gujarati++
                ch in 'A'..'Z' || ch in 'a'..'z' -> latin++
            }
        }
        val total = latin + gujarati
        if (total == 0) return DetectedLanguage.UNKNOWN
        val guRatio = gujarati.toFloat() / total.toFloat()
        val laRatio = latin.toFloat() / total.toFloat()
        return when {
            guRatio >= 0.65f -> DetectedLanguage.GUJARATI
            guRatio >= 0.15f && laRatio >= 0.15f -> DetectedLanguage.MIXED
            laRatio >= 0.50f -> DetectedLanguage.ENGLISH
            else -> DetectedLanguage.UNKNOWN
        }
    }

    private fun classify(fileName: String, text: String): Pair<DocumentKind, Float> {
        val haystack = "${fileName.replace('_', ' ').replace('-', ' ')}\n$text".lowercase(Locale.ROOT)
        var bestKind = DocumentKind.OTHER
        var bestScore = 0
        var secondScore = 0

        for ((kind, rules) in classificationRules) {
            var score = 0
            for ((phrase, weight) in rules) {
                if (haystack.contains(phrase)) score += weight
            }
            if (score > bestScore) {
                secondScore = bestScore
                bestScore = score
                bestKind = kind
            } else if (score > secondScore) {
                secondScore = score
            }
        }

        if (bestScore < 5) {
            return DocumentKind.OTHER to (bestScore / 10f).coerceIn(0.10f, 0.40f)
        }

        val marginBonus = ((bestScore - secondScore).coerceAtMost(8) / 8f) * 0.22f
        val baseScoreConf = (bestScore / 16f).coerceIn(0.45f, 0.72f)
        return bestKind to (baseScoreConf + marginBonus).coerceIn(0.45f, 0.94f)
    }

    private fun buildMeaningfulTitle(
        originalFileName: String,
        kind: DocumentKind,
        fields: List<ExtractedField>
    ): String {
        val fieldMap = fields.associateBy { it.fieldName }
        val entity = when (kind) {
            DocumentKind.PURCHASE_INVOICE, DocumentKind.SALES_INVOICE, DocumentKind.QUOTATION, DocumentKind.PURCHASE_ORDER ->
                fieldMap["seller_name"]?.fieldValue ?: fieldMap["buyer_name"]?.fieldValue
            DocumentKind.ELECTRICITY_BILL, DocumentKind.WATER_BILL, DocumentKind.GAS_BILL ->
                fieldMap["service_provider"]?.fieldValue
            DocumentKind.BANK_STATEMENT ->
                fieldMap["bank_name"]?.fieldValue ?: fieldMap["account_holder_name"]?.fieldValue
            DocumentKind.CERTIFICATE, DocumentKind.EDUCATIONAL_DOCUMENT ->
                fieldMap["certificate_type"]?.fieldValue ?: fieldMap["issuing_authority"]?.fieldValue ?: fieldMap["holder_name"]?.fieldValue
            DocumentKind.AGREEMENT, DocumentKind.CONTRACT, DocumentKind.PROPERTY_DOCUMENT, DocumentKind.LEGAL_DOCUMENT ->
                fieldMap["agreement_title"]?.fieldValue ?: fieldMap["parties_involved"]?.fieldValue
            DocumentKind.PAYMENT_RECEIPT ->
                fieldMap["merchant_name"]?.fieldValue
            else ->
                fieldMap["organization"]?.fieldValue ?: fieldMap["holder_name"]?.fieldValue
        }?.trim()?.take(40)

        val dateRaw = listOf("invoice_date", "bill_date", "issue_date", "effective_date", "receipt_date", "statement_period", "billing_period", "primary_date")
            .firstNotNullOfOrNull { fieldMap[it]?.fieldValue }
        val shortDate = formatShortMonthYear(dateRaw)

        if (kind == DocumentKind.OTHER && entity.isNullOrBlank()) {
            return cleanFilenameTitle(originalFileName)
        }

        val parts = buildList {
            if (!entity.isNullOrBlank()) add(entity)
            add(kind.shortTitleLabel)
            if (!shortDate.isNullOrBlank()) add(shortDate)
        }
        return parts.joinToString(" — ").ifBlank { cleanFilenameTitle(originalFileName) }
    }

    private fun formatShortMonthYear(rawDate: String?): String? {
        if (rawDate.isNullOrBlank()) return null
        val monthNames = mapOf(
            "01" to "Jan", "1" to "Jan", "jan" to "Jan", "january" to "Jan",
            "02" to "Feb", "2" to "Feb", "feb" to "Feb", "february" to "Feb",
            "03" to "Mar", "3" to "Mar", "mar" to "Mar", "march" to "Mar",
            "04" to "Apr", "4" to "Apr", "apr" to "Apr", "april" to "Apr",
            "05" to "May", "5" to "May", "may" to "May",
            "06" to "Jun", "6" to "Jun", "jun" to "Jun", "june" to "Jun",
            "07" to "Jul", "7" to "Jul", "jul" to "Jul", "july" to "Jul",
            "08" to "Aug", "8" to "Aug", "aug" to "Aug", "august" to "Aug",
            "09" to "Sep", "9" to "Sep", "sep" to "Sep", "sept" to "Sep", "september" to "Sep",
            "10" to "Oct", "oct" to "Oct", "october" to "Oct",
            "11" to "Nov", "nov" to "Nov", "november" to "Nov",
            "12" to "Dec", "dec" to "Dec", "december" to "Dec"
        )
        val alphaMonth = Regex("""(?i)\b(jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*\.?\b""").find(rawDate)
        val yearMatch = Regex("""\b(20\d{2}|19\d{2})\b""").find(rawDate)
        if (alphaMonth != null && yearMatch != null) {
            val mon = monthNames[alphaMonth.groupValues[1].lowercase(Locale.ROOT)] ?: alphaMonth.groupValues[1]
            return "$mon ${yearMatch.groupValues[1]}"
        }
        val iso = Regex("""\b(20\d{2})[-/](\d{1,2})[-/]\d{1,2}\b""").find(rawDate)
        if (iso != null) {
            val mon = monthNames[iso.groupValues[2]] ?: return iso.groupValues[1]
            return "$mon ${iso.groupValues[1]}"
        }
        val dmy = Regex("""\b\d{1,2}[-/](\d{1,2})[-/](20\d{2})\b""").find(rawDate)
        if (dmy != null) {
            val mon = monthNames[dmy.groupValues[1]] ?: return dmy.groupValues[2]
            return "$mon ${dmy.groupValues[2]}"
        }
        return yearMatch?.groupValues?.get(1)
    }

    private fun extractValidatedKeywords(
        originalFileName: String,
        kind: DocumentKind,
        fields: List<ExtractedField>,
        pages: List<AiPageInput>
    ): List<ValidatedKeyword> {
        val candidates = mutableListOf<ValidatedKeyword>()
        val sample = buildBoundedSample(pages, MAX_KEYWORD_CHARS)
        if (kind != DocumentKind.OTHER) {
            candidates.add(
                ValidatedKeyword(
                    keyword = kind.label,
                    keywordType = KeywordType.DOCUMENT_TYPE,
                    relevanceScore = 0.94f
                )
            )
        }
        // High-signal values from structured fields (entities & reference numbers)
        val keyFieldPriority = setOf(
            "seller_name", "buyer_name", "service_provider", "bank_name", "issuing_authority",
            "invoice_number", "consumer_number", "certificate_number", "reference_number", "gstin",
            "total_amount", "amount_payable"
        )
        for (f in fields) {
            val v = f.fieldValue?.trim()?.take(36)
            if (f.fieldName in keyFieldPriority && !v.isNullOrBlank()) {
                val type = when {
                    f.fieldName.contains("amount") -> KeywordType.AMOUNT
                    f.fieldName.contains("name") || f.fieldName == "service_provider" || f.fieldName == "issuing_authority" -> KeywordType.ENTITY
                    else -> KeywordType.TOPIC
                }
                candidates.add(
                    ValidatedKeyword(
                        keyword = v,
                        keywordType = type,
                        relevanceScore = if (type == KeywordType.ENTITY) 0.95f else 0.88f
                    )
                )
            }
        }
        // Frequency scan over bounded page text only (avoid echoing noisy camera filenames)
        val freq = HashMap<String, Int>()
        Regex("""[A-Za-z][A-Za-z0-9]{2,22}""").findAll(sample).forEach { m ->
            val lower = m.value.lowercase(Locale.ROOT)
            if (lower in stopWords || lower.all(Char::isDigit)) return@forEach
            if (lower.startsWith("img") || lower.startsWith("dsc") || lower == "pdf") return@forEach
            freq[lower] = (freq[lower] ?: 0) + 1
        }
        // Add Gujarati tokens if present
        Regex("""[\u0A80-\u0AFF]{2,18}""").findAll(sample).forEach { m ->
            val tok = m.value.trim()
            freq[tok] = (freq[tok] ?: 0) + 1
        }
        val ranked = freq.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(20)
        for ((rank, entry) in ranked.withIndex()) {
            val token = entry.key
            val display = if (token.firstOrNull()?.isLowerCase() == true) {
                token.replaceFirstChar { it.titlecase(Locale.ROOT) }
            } else token
            val score = (0.78f - (rank * 0.02f)).coerceIn(0.42f, 0.78f)
            candidates.add(
                ValidatedKeyword(
                    keyword = display,
                    keywordType = KeywordType.TOPIC,
                    relevanceScore = score
                )
            )
        }
        val grounding = buildString {
            append(kind.label).append(' ')
            fields.forEach { if (!it.fieldValue.isNullOrBlank()) append(it.fieldValue).append(' ') }
            append(sample)
        }
        return KeywordRelevanceValidator.validate(
            candidates = candidates,
            originalFileName = originalFileName,
            groundingCorpus = grounding,
            maxKeywords = 15
        )
    }

    private fun buildGroundedSummary(
        kind: DocumentKind,
        totalPages: Int,
        fields: List<ExtractedField>,
        conflictNotes: List<String>,
        language: DetectedLanguage
    ): String {
        val map = fields.associateBy { it.fieldName }
        val sentences = mutableListOf<String>()

        when (kind) {
            DocumentKind.PURCHASE_INVOICE, DocumentKind.SALES_INVOICE -> {
                val issuer = map["seller_name"]?.fieldValue
                val invNo = map["invoice_number"]?.fieldValue
                val total = map["total_amount"]?.fieldValue
                val date = map["invoice_date"]?.fieldValue
                val due = map["due_date"]?.fieldValue
                val s1 = buildString {
                    append(kind.label)
                    if (issuer != null) append(" issued by $issuer")
                    if (invNo != null) append(" (Ref: $invNo)")
                    if (total != null) append(" for a total of $total")
                    append('.')
                }
                sentences.add(s1)
                if (date != null || due != null) {
                    val dParts = buildList {
                        if (date != null) add("dated $date")
                        if (due != null) add("due on $due")
                    }
                    sentences.add("The invoice is ${dParts.joinToString(" and ")}.")
                }
            }

            DocumentKind.ELECTRICITY_BILL, DocumentKind.WATER_BILL, DocumentKind.GAS_BILL -> {
                val provider = map["service_provider"]?.fieldValue
                val consumer = map["consumer_number"]?.fieldValue
                val amount = map["amount_payable"]?.fieldValue
                val period = map["billing_period"]?.fieldValue
                val due = map["due_date"]?.fieldValue
                sentences.add(
                    buildString {
                        append(kind.label)
                        if (provider != null) append(" from $provider")
                        if (consumer != null) append(" for consumer $consumer")
                        if (amount != null) append(" with $amount payable")
                        append('.')
                    }
                )
                if (period != null || due != null) {
                    val parts = buildList {
                        if (period != null) add("covers $period")
                        if (due != null) add("is due by $due")
                    }
                    sentences.add("This bill ${parts.joinToString(" and ")}.")
                }
            }

            DocumentKind.BANK_STATEMENT -> {
                val bank = map["bank_name"]?.fieldValue
                val holder = map["account_holder_name"]?.fieldValue
                val period = map["statement_period"]?.fieldValue
                val open = map["opening_balance"]?.fieldValue
                val close = map["closing_balance"]?.fieldValue
                sentences.add(
                    buildString {
                        append("Bank statement")
                        if (bank != null) append(" from $bank")
                        if (holder != null) append(" for $holder")
                        if (period != null) append(" covering $period")
                        append('.')
                    }
                )
                if (open != null || close != null) {
                    val parts = buildList {
                        if (open != null) add("opening balance $open")
                        if (close != null) add("closing balance $close")
                    }
                    sentences.add("Recorded balances: ${parts.joinToString(", ")}.")
                }
            }

            DocumentKind.AGREEMENT, DocumentKind.CONTRACT, DocumentKind.PROPERTY_DOCUMENT, DocumentKind.LEGAL_DOCUMENT -> {
                val title = map["agreement_title"]?.fieldValue
                val parties = map["parties_involved"]?.fieldValue
                val eff = map["effective_date"]?.fieldValue
                val exp = map["expiry_date"]?.fieldValue
                sentences.add(
                    buildString {
                        append(title ?: kind.label)
                        if (parties != null) append(" between $parties")
                        append('.')
                    }
                )
                if (eff != null || exp != null) {
                    val parts = buildList {
                        if (eff != null) add("effective $eff")
                        if (exp != null) add("expiring $exp")
                    }
                    sentences.add("Key term dates: ${parts.joinToString(", ")}.")
                }
            }

            DocumentKind.CERTIFICATE, DocumentKind.EDUCATIONAL_DOCUMENT -> {
                val certType = map["certificate_type"]?.fieldValue
                val authority = map["issuing_authority"]?.fieldValue
                val holder = map["holder_name"]?.fieldValue
                val issue = map["issue_date"]?.fieldValue
                sentences.add(
                    buildString {
                        append(certType ?: kind.label)
                        if (authority != null) append(" issued by $authority")
                        if (holder != null) append(" for $holder")
                        if (issue != null) append(" on $issue")
                        append('.')
                    }
                )
            }

            DocumentKind.PAYMENT_RECEIPT -> {
                val merchant = map["merchant_name"]?.fieldValue
                val total = map["total_amount"]?.fieldValue
                val date = map["receipt_date"]?.fieldValue
                sentences.add(
                    buildString {
                        append("Payment receipt")
                        if (merchant != null) append(" from $merchant")
                        if (total != null) append(" confirming $total")
                        if (date != null) append(" on $date")
                        append('.')
                    }
                )
            }

            else -> {
                val org = map["organization"]?.fieldValue
                val ref = map["reference_number"]?.fieldValue
                val dt = map["primary_date"]?.fieldValue
                if (kind == DocumentKind.OTHER) {
                    sentences.add("Unclassified local document containing $totalPages page(s) of indexed text.")
                } else {
                    sentences.add(
                        buildString {
                            append(kind.label)
                            if (org != null) append(" from $org")
                            if (ref != null) append(" (Ref: $ref)")
                            if (dt != null) append(" dated $dt")
                            append('.')
                        }
                    )
                }
            }
        }

        if (totalPages > 1) {
            sentences.add("Analyzed across $totalPages page(s) locally on your device.")
        }
        if (language == DetectedLanguage.GUJARATI || language == DetectedLanguage.MIXED) {
            sentences.add("Contains ${language.label} text; review extracted fields for accuracy.")
        }
        if (conflictNotes.isNotEmpty()) {
            sentences.add("Conflicting values were detected across pages and flagged for manual review.")
        }
        return sentences.take(5).joinToString(" ")
    }

    private fun cleanFilenameTitle(originalFileName: String): String {
        val base = originalFileName.substringBeforeLast('.')
            .replace(Regex("[_\\-]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return base.ifBlank { originalFileName }
    }

    companion object {
        const val PROVIDER_ID = "LOCAL_RULE_ENGINE"
        const val MODEL_VERSION = "phase3a-local-1.0"
        private const val MAX_CLASSIFICATION_CHARS = 18_000
        private const val MAX_KEYWORD_CHARS = 24_000
    }
}
