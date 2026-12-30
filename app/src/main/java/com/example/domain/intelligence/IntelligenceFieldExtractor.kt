package com.example.domain.intelligence

import com.example.domain.model.DocumentKind
import com.example.domain.model.DocumentTypeRegistry
import com.example.domain.model.ExtractedField
import com.example.domain.model.FieldExtractionMethod
import com.example.domain.model.FieldSpec
import com.example.domain.model.FieldVerificationStatus
import com.example.domain.model.PageExtractionMethod
import java.util.Locale

/**
 * Type-specific, page-aware local field extractor with explicit provenance & conflict reporting.
 *
 * Guarantees:
 * - Only extracts fields defined in DocumentTypeRegistry for the identified DocumentKind.
 * - Returns null instead of fabricating missing values.
 * - Tracks exact 1-based sourcePage and short supportingText snippet for every extracted value.
 * - Flags conflicts when multiple pages/lines provide different values for singular fields.
 */
internal object IntelligenceFieldExtractor {

    private data class Candidate(
        val value: String,
        val normalizedKey: String,
        val sourcePage: Int,
        val supportingText: String,
        val baseConfidence: Float,
        val method: FieldExtractionMethod
    )

    private val currencySymbolRegex = Regex("""(₹|Rs\.?|INR|\$|USD|€|EUR|£|GBP)""", RegexOption.IGNORE_CASE)
    private val moneyAmountRegex = Regex("""(?:₹|Rs\.?|INR|\$|USD|€|EUR|£|GBP)?\s*(\d{1,3}(?:,\d{2,3})+(?:\.\d{1,2})?|\d+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
    private val dateValueRegex = Regex(
        """(?i)\b(\d{4}[-/]\d{1,2}[-/]\d{1,2}|\d{1,2}[-/]\d{1,2}[-/]\d{2,4}|\d{1,2}\s+(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Sept|Oct|Nov|Dec)[a-z]*\.?,?\s+\d{4}|(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Sept|Oct|Nov|Dec)[a-z]*\.?\s+\d{1,2},?\s+\d{4})\b"""
    )
    private val gstinRegex = Regex("""\b([0-9]{2}[A-Z]{5}[0-9]{4}[A-Z][1-9A-Z]Z[0-9A-Z])\b""")
    private val periodRegex = Regex(
        """(?i)(?:billing\s+period|statement\s+period|period|for\s+the\s+month\s+of|from)\s*[:\-]?\s*([A-Za-z0-9/\-.,\s]{4,40}?(?:\d{4}))"""
    )

    private val singularConflictFields = setOf(
        "invoice_number", "invoice_date", "due_date", "total_amount", "subtotal", "tax_amount",
        "bill_date", "amount_payable", "effective_date", "expiry_date", "issue_date",
        "opening_balance", "closing_balance", "certificate_number", "receipt_number",
        "receipt_date", "consumer_number", "id_number", "date_of_birth"
    )

    fun extractFieldsForKind(
        documentId: String,
        kind: DocumentKind,
        pages: List<AiPageInput>,
        now: Long
    ): Pair<List<ExtractedField>, List<String>> {
        val specs = DocumentTypeRegistry.fieldsFor(kind)
        val candidatesByField = LinkedHashMap<String, MutableList<Candidate>>()
        specs.forEach { candidatesByField[it.key] = mutableListOf() }

        for (page in pages) {
            if (page.text.isBlank()) continue
            val isOcr = page.extractionMethod == PageExtractionMethod.OCR ||
                page.extractionMethod == PageExtractionMethod.HYBRID
            val ocrFactor = if (isOcr) {
                (page.ocrConfidence ?: 0.72f).coerceIn(0.40f, 1.0f)
            } else {
                1.0f
            }
            val method = if (isOcr) FieldExtractionMethod.OCR_DERIVED else FieldExtractionMethod.LOCAL_PATTERN

            val lines = page.text.lines()
                .map { it.trim() }
                .filter { it.isNotBlank() }

            for (spec in specs) {
                val found = extractCandidatesFromPage(spec, kind, page.pageNumber, lines, ocrFactor, method)
                candidatesByField[spec.key]?.addAll(found)
            }
        }

        val conflictNotes = mutableListOf<String>()
        val results = specs.map { spec ->
            val rawCandidates = candidatesByField[spec.key].orEmpty()
            val distinctCandidates = rawCandidates
                .groupBy { it.normalizedKey }
                .map { (_, group) -> group.maxByOrNull { it.baseConfidence }!! }
                .sortedByDescending { it.baseConfidence }

            if (distinctCandidates.isEmpty()) {
                ExtractedField(
                    documentId = documentId,
                    fieldName = spec.key,
                    fieldLabel = spec.label,
                    fieldValue = null,
                    sourcePage = null,
                    supportingText = null,
                    confidence = null,
                    verificationStatus = FieldVerificationStatus.AI_SUGGESTED,
                    extractionMethod = FieldExtractionMethod.LOCAL_PATTERN,
                    hasConflict = false,
                    conflictCandidates = null,
                    updatedAt = now
                )
            } else {
                val best = distinctCandidates.first()
                val hasConflict = spec.key in singularConflictFields && distinctCandidates.size >= 2
                val conflictSummary = if (hasConflict) {
                    val text = distinctCandidates.take(3).joinToString(" vs ") { "${it.value} (p.${it.sourcePage})" }
                    conflictNotes.add("${spec.label}: $text")
                    text
                } else null

                val adjustedConfidence = if (hasConflict) {
                    (best.baseConfidence * 0.62f).coerceIn(0.25f, 0.65f)
                } else {
                    best.baseConfidence.coerceIn(0.25f, 0.96f)
                }

                ExtractedField(
                    documentId = documentId,
                    fieldName = spec.key,
                    fieldLabel = spec.label,
                    fieldValue = best.value,
                    sourcePage = best.sourcePage,
                    supportingText = best.supportingText.take(180),
                    confidence = adjustedConfidence,
                    verificationStatus = FieldVerificationStatus.AI_SUGGESTED,
                    extractionMethod = best.method,
                    hasConflict = hasConflict,
                    conflictCandidates = conflictSummary,
                    updatedAt = now
                )
            }
        }

        return results to conflictNotes
    }

    private fun extractCandidatesFromPage(
        spec: FieldSpec,
        kind: DocumentKind,
        pageNumber: Int,
        lines: List<String>,
        ocrFactor: Float,
        method: FieldExtractionMethod
    ): List<Candidate> {
        val out = mutableListOf<Candidate>()
        when (spec.key) {
            "invoice_number" -> matchLabeledValue(
                lines,
                listOf("invoice no", "invoice #", "invoice number", "inv no", "inv#", "bill no", "ઇનવોઇસ નંબર", "બિલ નંબર"),
                pageNumber, ocrFactor * 0.92f, method,
                valueSanitizer = { sanitizeRefToken(it) }
            ).let(out::addAll)

            "receipt_number" -> matchLabeledValue(
                lines,
                listOf("receipt no", "receipt #", "receipt number", "transaction id", "txn id", "રસીદ નંબર"),
                pageNumber, ocrFactor * 0.90f, method,
                valueSanitizer = { sanitizeRefToken(it) }
            ).let(out::addAll)

            "certificate_number" -> matchLabeledValue(
                lines,
                listOf("certificate no", "certificate #", "cert no", "certificate id", "serial no", "પ્રમાણપત્ર નંબર"),
                pageNumber, ocrFactor * 0.90f, method,
                valueSanitizer = { sanitizeRefToken(it) }
            ).let(out::addAll)

            "reference_number" -> matchLabeledValue(
                lines,
                listOf("ref no", "reference no", "reference #", "agreement no", "contract no", "policy no", "file no", "ref"),
                pageNumber, ocrFactor * 0.85f, method,
                valueSanitizer = { sanitizeRefToken(it) }
            ).let(out::addAll)

            "consumer_number" -> matchLabeledValue(
                lines,
                listOf("consumer no", "consumer number", "consumer id", "service no", "account no", "ca no", "customer id", "ગ્રાહક નંબર"),
                pageNumber, ocrFactor * 0.92f, method,
                valueSanitizer = { sanitizeRefToken(it) }
            ).let(out::addAll)

            "id_number" -> matchLabeledValue(
                lines,
                listOf("passport no", "document no", "license no", "licence no", "id no", "id number", "aadhaar", "pan"),
                pageNumber, ocrFactor * 0.86f, method,
                valueSanitizer = { it.trim().take(28).takeIf { v -> v.count(Char::isLetterOrDigit) >= 5 } }
            ).let(out::addAll)

            "gstin" -> {
                lines.forEach { line ->
                    val upper = line.uppercase(Locale.ROOT)
                    gstinRegex.find(upper)?.let { m ->
                        val v = m.groupValues[1]
                        out.add(Candidate(v, v, pageNumber, line, ocrFactor * 0.94f, method))
                    }
                }
            }

            "invoice_date" -> matchLabeledDate(
                lines,
                listOf("invoice date", "inv date", "date of invoice", "bill date", "dated", "તારીખ"),
                pageNumber, ocrFactor * 0.90f, method
            ).let(out::addAll)

            "bill_date" -> matchLabeledDate(
                lines,
                listOf("bill date", "billing date", "invoice date", "statement date", "બિલ તારીખ"),
                pageNumber, ocrFactor * 0.90f, method
            ).let(out::addAll)

            "due_date" -> matchLabeledDate(
                lines,
                listOf("due date", "payment due", "pay by", "last date", "અંતિમ તારીખ"),
                pageNumber, ocrFactor * 0.90f, method
            ).let(out::addAll)

            "effective_date" -> matchLabeledDate(
                lines,
                listOf("effective date", "commencement date", "start date", "dated", "date of execution", "date"),
                pageNumber, ocrFactor * 0.84f, method
            ).let(out::addAll)

            "expiry_date" -> matchLabeledDate(
                lines,
                listOf("expiry date", "expiration date", "valid until", "valid thru", "valid till", "end date", "termination date"),
                pageNumber, ocrFactor * 0.88f, method
            ).let(out::addAll)

            "issue_date" -> matchLabeledDate(
                lines,
                listOf("issue date", "date of issue", "issued on", "awarded on", "dated", "date"),
                pageNumber, ocrFactor * 0.88f, method
            ).let(out::addAll)

            "receipt_date" -> matchLabeledDate(
                lines,
                listOf("payment date", "receipt date", "paid on", "transaction date", "date"),
                pageNumber, ocrFactor * 0.88f, method
            ).let(out::addAll)

            "date_of_birth" -> matchLabeledDate(
                lines,
                listOf("date of birth", "dob", "birth date"),
                pageNumber, ocrFactor * 0.92f, method
            ).let(out::addAll)

            "primary_date" -> matchLabeledDate(
                lines,
                listOf("date", "dated", "issued on", "તારીખ"),
                pageNumber, ocrFactor * 0.78f, method
            ).let(out::addAll)

            "important_dates" -> {
                lines.forEach { line ->
                    val dateMatch = dateValueRegex.find(line)
                    if (dateMatch != null) {
                        val valStr = dateMatch.groupValues[1].trim()
                        out.add(Candidate(valStr, normalizeDateKey(valStr), pageNumber, line, ocrFactor * 0.72f, method))
                    }
                }
            }

            "subtotal" -> matchLabeledAmount(
                lines,
                listOf("sub total", "subtotal", "taxable value", "taxable amount", "net amount"),
                pageNumber, ocrFactor * 0.88f, method
            ).let(out::addAll)

            "tax_amount" -> matchLabeledAmount(
                lines,
                listOf("total tax", "tax amount", "gst amount", "gst", "cgst", "sgst", "igst", "vat", "જીએસટી"),
                pageNumber, ocrFactor * 0.82f, method
            ).let(out::addAll)

            "total_amount" -> matchLabeledAmount(
                lines,
                listOf("grand total", "total amount", "invoice total", "total due", "amount paid", "net payable", "total", "કુલ રકમ"),
                pageNumber, ocrFactor * 0.90f, method
            ).let(out::addAll)

            "amount_payable" -> matchLabeledAmount(
                lines,
                listOf("amount payable", "total payable", "total due", "net payable", "bill amount", "current bill", "total amount", "ચૂકવવાની રકમ"),
                pageNumber, ocrFactor * 0.92f, method
            ).let(out::addAll)

            "opening_balance" -> matchLabeledAmount(
                lines,
                listOf("opening balance", "beginning balance", "balance brought forward", "b/f balance"),
                pageNumber, ocrFactor * 0.92f, method
            ).let(out::addAll)

            "closing_balance" -> matchLabeledAmount(
                lines,
                listOf("closing balance", "ending balance", "available balance", "current balance", "balance c/f"),
                pageNumber, ocrFactor * 0.92f, method
            ).let(out::addAll)

            "currency" -> {
                val detected = detectCurrency(lines.joinToString(" "))
                if (detected != null) {
                    val sampleLine = lines.firstOrNull { currencySymbolRegex.containsMatchIn(it) }.orEmpty()
                    out.add(Candidate(detected, detected, pageNumber, sampleLine.ifBlank { detected }, ocrFactor * 0.90f, method))
                }
            }

            "seller_name" -> {
                val labeled = matchLabeledValue(
                    lines,
                    listOf("seller", "vendor", "supplier", "issued by", "from", "sold by"),
                    pageNumber, ocrFactor * 0.82f, method,
                    valueSanitizer = { sanitizePartyName(it) }
                )
                if (labeled.isNotEmpty()) {
                    out.addAll(labeled)
                } else if (pageNumber == 1) {
                    inferTopOrganization(lines)?.let { (org, line) ->
                        out.add(Candidate(org, normalizeKey(org), 1, line, ocrFactor * 0.64f, FieldExtractionMethod.LOCAL_HEURISTIC))
                    }
                }
            }

            "buyer_name" -> matchLabeledValue(
                lines,
                listOf("buyer", "bill to", "billed to", "customer name", "customer", "sold to", "recipient"),
                pageNumber, ocrFactor * 0.82f, method,
                valueSanitizer = { sanitizePartyName(it) }
            ).let(out::addAll)

            "service_provider" -> {
                val labeled = matchLabeledValue(
                    lines,
                    listOf("service provider", "utility", "company", "board", "distributor", "provider"),
                    pageNumber, ocrFactor * 0.82f, method,
                    valueSanitizer = { sanitizePartyName(it) }
                )
                if (labeled.isNotEmpty()) {
                    out.addAll(labeled)
                } else if (pageNumber == 1) {
                    inferTopOrganization(lines)?.let { (org, line) ->
                        out.add(Candidate(org, normalizeKey(org), 1, line, ocrFactor * 0.68f, FieldExtractionMethod.LOCAL_HEURISTIC))
                    }
                }
            }

            "customer_name", "account_holder_name", "holder_name", "payer_name" -> {
                if (spec.key == "holder_name") {
                    val explicitLabels = listOf("holder name", "full name", "name", "શ્રી", "નામ")
                    val proseLabels = listOf("awarded to", "presented to", "certify that", "certified that")
                    matchLabeledValue(
                        lines, explicitLabels, pageNumber, ocrFactor * 0.90f, method,
                        valueSanitizer = { sanitizePartyName(it) }
                    ).let(out::addAll)
                    matchLabeledValue(
                        lines, proseLabels, pageNumber, ocrFactor * 0.74f, FieldExtractionMethod.LOCAL_HEURISTIC,
                        valueSanitizer = { sanitizePersonFromProse(it) }
                    ).let(out::addAll)
                } else {
                    val labels = when (spec.key) {
                        "customer_name" -> listOf("customer name", "consumer name", "name of consumer", "name", "ગ્રાહકનું નામ")
                        "account_holder_name" -> listOf("account holder", "account name", "customer name", "name")
                        else -> listOf("received from", "payer", "paid by", "customer")
                    }
                    matchLabeledValue(
                        lines, labels, pageNumber, ocrFactor * 0.80f, method,
                        valueSanitizer = { sanitizePartyName(it) }
                    ).let(out::addAll)
                }
            }

            "bank_name" -> {
                val bankRegex = Regex("""(?i)\b([A-Za-z][A-Za-z\s&]{2,35}\b(?:Bank|Credit Union|Financial))\b""")
                lines.forEachIndexed { idx, line ->
                    bankRegex.find(line)?.let { m ->
                        val bank = m.groupValues[1].trim()
                        val bonus = if (pageNumber == 1 && idx <= 5) 0.90f else 0.78f
                        out.add(Candidate(bank, normalizeKey(bank), pageNumber, line, ocrFactor * bonus, method))
                    }
                }
            }

            "merchant_name" -> {
                val labeled = matchLabeledValue(
                    lines, listOf("received by", "merchant", "store", "seller", "payee", "paid to"),
                    pageNumber, ocrFactor * 0.80f, method, valueSanitizer = { sanitizePartyName(it) }
                )
                if (labeled.isNotEmpty()) out.addAll(labeled)
                else if (pageNumber == 1) {
                    inferTopOrganization(lines)?.let { (org, line) ->
                        out.add(Candidate(org, normalizeKey(org), 1, line, ocrFactor * 0.62f, FieldExtractionMethod.LOCAL_HEURISTIC))
                    }
                }
            }

            "payment_method" -> {
                val payRegex = Regex("""(?i)\b(UPI|Credit Card|Debit Card|Net Banking|NEFT|RTGS|IMPS|Cash|Cheque|Check|Card ending \d{4}|Bank Transfer)\b""")
                lines.forEach { line ->
                    payRegex.find(line)?.let { m ->
                        val v = m.groupValues[1].trim()
                        out.add(Candidate(v, normalizeKey(v), pageNumber, line, ocrFactor * 0.86f, method))
                    }
                }
            }

            "billing_period", "statement_period" -> {
                lines.forEach { line ->
                    periodRegex.find(line)?.let { m ->
                        val p = m.groupValues[1].trim().trimEnd('.', ',', ';')
                        if (p.length in 4..45) {
                            out.add(Candidate(p, normalizeKey(p), pageNumber, line, ocrFactor * 0.84f, method))
                        }
                    }
                }
            }

            "agreement_title" -> {
                if (pageNumber == 1) {
                    val heading = lines.take(6).firstOrNull { l ->
                        val lower = l.lowercase(Locale.ROOT)
                        l.length in 6..75 && (
                            lower.contains("agreement") || lower.contains("contract") ||
                                lower.contains("lease") || lower.contains("mou") ||
                                lower.contains("memorandum") || lower.contains("deed") ||
                                lower.contains("nda")
                            )
                    }
                    if (heading != null) {
                        out.add(Candidate(heading, normalizeKey(heading), 1, heading, ocrFactor * 0.82f, method))
                    }
                }
            }

            "parties_involved" -> {
                val betweenRegex = Regex("""(?i)\bbetween\s+([A-Za-z0-9.,&\s]{3,55}?)\s+(?:and|&)\s+([A-Za-z0-9.,&\s]{3,55}?)(?:[.,;]|hereinafter|\(|\bon\b|$)""")
                lines.forEach { line ->
                    betweenRegex.find(line)?.let { m ->
                        val p1 = sanitizePartyName(m.groupValues[1])
                        val p2 = sanitizePartyName(m.groupValues[2])
                        if (p1 != null && p2 != null) {
                            val combined = "$p1 & $p2"
                            out.add(Candidate(combined, normalizeKey(combined), pageNumber, line, ocrFactor * 0.78f, method))
                        }
                    }
                }
            }

            "certificate_type" -> {
                if (pageNumber == 1) {
                    val line = lines.take(8).firstOrNull { l ->
                        val low = l.lowercase(Locale.ROOT)
                        l.length in 6..65 && (low.contains("certificate") || low.contains("diploma") || low.contains("degree") || l.contains("પ્રમાણપત્ર"))
                    }
                    if (line != null) {
                        out.add(Candidate(line, normalizeKey(line), 1, line, ocrFactor * 0.84f, method))
                    }
                }
            }

            "issuing_authority" -> {
                val labeled = matchLabeledValue(
                    lines, listOf("issued by", "issuing authority", "authority", "university", "institute", "board", "ministry"),
                    pageNumber, ocrFactor * 0.82f, method, valueSanitizer = { sanitizePartyName(it) }
                )
                if (labeled.isNotEmpty()) out.addAll(labeled)
                else if (pageNumber == 1) {
                    inferTopOrganization(lines)?.let { (org, line) ->
                        out.add(Candidate(org, normalizeKey(org), 1, line, ocrFactor * 0.65f, FieldExtractionMethod.LOCAL_HEURISTIC))
                    }
                }
            }

            "organization" -> {
                if (pageNumber == 1) {
                    inferTopOrganization(lines)?.let { (org, line) ->
                        out.add(Candidate(org, normalizeKey(org), 1, line, ocrFactor * 0.62f, FieldExtractionMethod.LOCAL_HEURISTIC))
                    }
                }
            }
        }
        return out
    }

    private fun matchLabeledValue(
        lines: List<String>,
        labels: List<String>,
        pageNumber: Int,
        confidence: Float,
        method: FieldExtractionMethod,
        valueSanitizer: (String) -> String?
    ): List<Candidate> {
        val out = mutableListOf<Candidate>()
        for (i in lines.indices) {
            val line = lines[i]
            val lower = line.lowercase(Locale.ROOT)
            for (label in labels) {
                val pattern = Regex("""(?i)\b${Regex.escape(label)}\b\.?\s*[:#\-]?\s*(.*)""")
                val match = pattern.find(line) ?: continue
                // Require separator or start-of-line match for very short labels like "ref" or "name"
                val hasSeparator = line.substring(match.range.first).contains(':') ||
                    line.substring(match.range.first).contains('#') ||
                    line.substring(match.range.first).contains('-')
                if (label.length <= 4 && !hasSeparator && !lower.startsWith(label)) continue

                var rawVal = match.groupValues[1].trim()
                if (rawVal.isBlank() && i + 1 < lines.size) {
                    rawVal = lines[i + 1].trim()
                }
                val clean = valueSanitizer(rawVal) ?: continue
                val support = if (match.groupValues[1].isBlank() && i + 1 < lines.size) {
                    "$line ${lines[i + 1]}"
                } else line
                out.add(Candidate(clean, normalizeKey(clean), pageNumber, support, confidence, method))
                break
            }
        }
        return out
    }

    private fun matchLabeledDate(
        lines: List<String>,
        labels: List<String>,
        pageNumber: Int,
        confidence: Float,
        method: FieldExtractionMethod
    ): List<Candidate> {
        val out = mutableListOf<Candidate>()
        for (i in lines.indices) {
            val line = lines[i]
            val lower = line.lowercase(Locale.ROOT)
            for (label in labels) {
                if (!lower.contains(label)) continue
                val afterIdx = lower.indexOf(label) + label.length
                val tail = line.substring(afterIdx)
                val match = dateValueRegex.find(tail)
                    ?: (if (i + 1 < lines.size) dateValueRegex.find(lines[i + 1]) else null)
                    ?: continue
                val v = match.groupValues[1].trim()
                out.add(Candidate(v, normalizeDateKey(v), pageNumber, line, confidence, method))
                break
            }
        }
        return out
    }

    private fun matchLabeledAmount(
        lines: List<String>,
        labels: List<String>,
        pageNumber: Int,
        confidence: Float,
        method: FieldExtractionMethod
    ): List<Candidate> {
        val out = mutableListOf<Candidate>()
        for (line in lines) {
            val lower = line.lowercase(Locale.ROOT)
            for (label in labels) {
                val labelRegex = Regex("""(?i)(?<![A-Za-z0-9])${Regex.escape(label)}(?![A-Za-z0-9])""")
                val labelMatch = labelRegex.find(line) ?: continue
                // Guard against matching "total" inside tax/subtotal lines
                if (label == "total" && (lower.contains("subtotal") || lower.contains("sub total") || lower.contains("tax"))) continue
                val tail = line.substring(labelMatch.range.last + 1).trim()
                val match = moneyAmountRegex.find(tail) ?: continue
                val rawNum = match.groupValues[1]
                // Skip tiny bare integers that are clearly counts/percentages rather than amounts
                val numeric = rawNum.replace(",", "").toDoubleOrNull() ?: continue
                if (numeric <= 0.0) continue
                val hasCurrency = currencySymbolRegex.containsMatchIn(tail) || tail.contains(".") || rawNum.contains(",")
                if (!hasCurrency && numeric < 10.0) continue

                val currency = detectCurrency(tail) ?: detectCurrency(line)
                val formatted = buildString {
                    if (currency != null) append(currencyPrefix(currency))
                    append(rawNum)
                }
                val normKey = String.format(Locale.ROOT, "%.2f", numeric)
                out.add(Candidate(formatted, normKey, pageNumber, line, confidence, method))
                break
            }
        }
        return out
    }

    private fun detectCurrency(text: String): String? {
        val m = currencySymbolRegex.find(text) ?: return null
        return when (m.value.uppercase(Locale.ROOT).replace(".", "")) {
            "₹", "RS", "INR" -> "INR"
            "$", "USD" -> "USD"
            "€", "EUR" -> "EUR"
            "£", "GBP" -> "GBP"
            else -> null
        }
    }

    private fun currencyPrefix(code: String): String = when (code) {
        "INR" -> "₹"
        "USD" -> "$"
        "EUR" -> "€"
        "GBP" -> "£"
        else -> "$code "
    }

    private fun sanitizeRefToken(raw: String): String? {
        val token = raw.trim().trimStart(':', '#', '-').split(Regex("""\s+""")).firstOrNull()?.trimEnd(',', '.', ';') ?: return null
        if (token.length !in 3..32) return null
        if (!token.any { it.isDigit() }) return null
        return token
    }

    private fun sanitizePartyName(raw: String): String? {
        val cleaned = raw
            .trim()
            .trimStart(':', '-', ',')
            .substringBefore("  ")
            .replace(Regex("""\s+"""), " ")
            .trimEnd(',', '.', ';', ':')
        val lower = cleaned.lowercase(Locale.ROOT)
        if (cleaned.length !in 2..64) return null
        if (lower in setOf("na", "n/a", "none", "null", "signature", "authorized", "date")) return null
        return cleaned
    }

    private fun sanitizePersonFromProse(raw: String): String? {
        val cut = raw.replace(
            Regex("""(?i)\s+\b(has|have|had|is|was|for|on|in|from|completed|successfully|participated|bearing|born|son|daughter|wife)\b.*$"""),
            ""
        )
        return sanitizePartyName(cut)
    }

    private fun inferTopOrganization(lines: List<String>): Pair<String, String>? {
        val orgHints = listOf(
            "industries", "pvt", "ltd", "limited", "inc", "corp", "llc", "llp", "co.",
            "company", "enterprise", "power", "electric", "gas", "water", "bank",
            "university", "college", "institute", "hospital", "clinic", "solutions",
            "services", "technologies", "traders", "associates", "group", "foundation"
        )
        for (line in lines.take(7)) {
            val trimmed = line.trim()
            if (trimmed.length !in 4..60) continue
            val lower = trimmed.lowercase(Locale.ROOT)
            if (lower.contains("invoice") || lower.contains("receipt") || lower.contains("statement") ||
                lower.contains("certificate") || lower.contains("bill") || lower.contains("tax") ||
                lower.contains("camscanner")
            ) {
                continue
            }
            if (orgHints.any { lower.contains(it) }) {
                return trimmed to trimmed
            }
        }
        return null
    }

    private fun normalizeKey(raw: String): String =
        raw.lowercase(Locale.ROOT).replace(Regex("""[^a-z0-9\u0A80-\u0AFF]+"""), " ").trim()

    private fun normalizeDateKey(raw: String): String =
        raw.lowercase(Locale.ROOT).replace(Regex("""[^a-z0-9]+"""), "").trim()
}
