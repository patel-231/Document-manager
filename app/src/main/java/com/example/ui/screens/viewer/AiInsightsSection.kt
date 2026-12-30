package com.example.ui.screens.viewer

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.domain.intelligence.CloudConsentPayload
import com.example.domain.model.AiAnalysisStatus
import com.example.domain.model.Category
import com.example.domain.model.DetectedLanguage
import com.example.domain.model.DocumentDetail
import com.example.domain.model.DocumentKind
import com.example.domain.model.ExtractedField
import com.example.domain.model.FieldVerificationStatus

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiInsightsCard(
    detail: DocumentDetail,
    categories: List<Category>,
    onSaveGeneratedTitle: (String, Boolean) -> Unit,
    onChangeDocumentType: (DocumentKind) -> Unit,
    onChangeCategory: (String) -> Unit,
    onEditField: (ExtractedField) -> Unit,
    onVerifyField: (String) -> Unit,
    onJumpToSourcePage: (Int) -> Unit,
    onRegenerateLocal: () -> Unit,
    onRequestCloudAi: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bundle = detail.intelligenceBundle
    val intel = bundle.intelligence
    var showTitleDialog by remember { mutableStateOf(false) }
    var showTypeDialog by remember { mutableStateOf(false) }
    var showCategoryDialog by remember { mutableStateOf(false) }

    val status = intel?.processingStatus ?: AiAnalysisStatus.WAITING
    val activeCategoryName = categories.firstOrNull { it.id == (intel?.categoryId ?: detail.document.categoryId) }?.name
        ?: detail.document.categoryName

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            when (status) {
                AiAnalysisStatus.NEEDS_REVIEW -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.55f)
                AiAnalysisStatus.FAILED -> MaterialTheme.colorScheme.error.copy(alpha = 0.55f)
                else -> MaterialTheme.colorScheme.outlineVariant
            }
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            // Header + Status Badge
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AutoAwesome,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = "AI Insights",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                AiStatusPill(status = status)
            }

            if (status == AiAnalysisStatus.ANALYZING) {
                Spacer(modifier = Modifier.height(10.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Analyzing extracted pages locally on this device…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (intel == null) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "No automatic understanding stored yet. Run local AI analysis to classify this document, generate a title, extract key fields, and create a grounded summary.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(12.dp))
                Button(
                    onClick = onRegenerateLocal,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("ai_run_analysis_button")
                ) {
                    Icon(Icons.Outlined.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Analyze document locally")
                }
                return@Column
            }

            Spacer(modifier = Modifier.height(6.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                SmallMetaChip(
                    label = if (intel.aiProvider == "LOCAL_RULE_ENGINE") "On-device AI" else intel.aiProvider
                )
                intel.overallConfidence?.let { conf ->
                    val pct = (conf * 100).toInt().coerceIn(0, 100)
                    SmallMetaChip(
                        label = "Confidence $pct%",
                        isWarning = pct < 55
                    )
                }
                if (intel.detectedLanguage != DetectedLanguage.UNKNOWN) {
                    SmallMetaChip(label = intel.detectedLanguage.label)
                }
            }

            if (!intel.errorMessage.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.errorContainer
                ) {
                    Text(
                        text = intel.errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            if (!intel.conflictNotes.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.WarningAmber,
                            contentDescription = "Conflict detected",
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(18.dp)
                        )
                        Column {
                            Text(
                                text = "Conflicting values found — review needed",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Text(
                                text = intel.conflictNotes,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(modifier = Modifier.height(10.dp))

            // Generated Title (strictly separate from original filename)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (intel.generatedTitleUserEdited) "Title (edited)" else "Generated title",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = intel.generatedTitle ?: detail.document.title,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Original file: ${detail.document.originalFileName}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = { showTitleDialog = true },
                    modifier = Modifier.testTag("ai_edit_title_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Edit,
                        contentDescription = "Edit generated title",
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            // Document Type & Category (kept strictly distinct!)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    onClick = { showTypeDialog = true },
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("ai_change_type_button")
                ) {
                    Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                        Text(
                            text = if (intel.documentTypeUserEdited) "Document type · edited" else "Document type",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = intel.documentType.label,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Surface(
                    onClick = { showCategoryDialog = true },
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("ai_change_category_button")
                ) {
                    Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                        Text(
                            text = if (intel.categoryUserEdited) "Category · edited" else "Category",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = activeCategoryName,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            if (intel.summary.isNotBlank()) {
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "Summary",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(4.dp))
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainerLow
                ) {
                    Text(
                        text = intel.summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            // Extracted Fields with source page reference, supporting snippet, verify & edit
            if (bundle.fields.isNotEmpty()) {
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "Extracted fields",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(6.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    bundle.fields.forEach { field ->
                        ExtractedFieldRow(
                            field = field,
                            onEdit = { onEditField(field) },
                            onVerify = { onVerifyField(field.fieldName) },
                            onJumpToPage = onJumpToSourcePage
                        )
                    }
                }
            }

            // Keywords
            if (bundle.keywords.isNotEmpty()) {
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "Keywords",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    bundle.keywords.forEach { kw ->
                        SmallMetaChip(label = kw)
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = onRegenerateLocal,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("ai_regenerate_button")
                ) {
                    Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (status == AiAnalysisStatus.FAILED) "Retry AI" else "Regenerate")
                }
                OutlinedButton(
                    onClick = onRequestCloudAi,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("ai_cloud_optional_button")
                ) {
                    Icon(Icons.Outlined.CloudOff, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Cloud AI")
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Regenerating keeps all user-verified and user-edited values intact.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    if (showTitleDialog && intel != null) {
        EditGeneratedTitleDialog(
            initialTitle = intel.generatedTitle ?: detail.document.title,
            onSave = { updated, applyToDoc ->
                showTitleDialog = false
                onSaveGeneratedTitle(updated, applyToDoc)
            },
            onDismiss = { showTitleDialog = false }
        )
    }

    if (showTypeDialog && intel != null) {
        SelectDocumentTypeDialog(
            currentKind = intel.documentType,
            onSelect = { selected ->
                showTypeDialog = false
                onChangeDocumentType(selected)
            },
            onDismiss = { showTypeDialog = false }
        )
    }

    if (showCategoryDialog) {
        SelectCategoryDialog(
            categories = categories,
            selectedCategoryId = intel?.categoryId ?: detail.document.categoryId,
            onSelect = { catId ->
                showCategoryDialog = false
                onChangeCategory(catId)
            },
            onDismiss = { showCategoryDialog = false }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExtractedFieldRow(
    field: ExtractedField,
    onEdit: () -> Unit,
    onVerify: () -> Unit,
    onJumpToPage: (Int) -> Unit
) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = when {
            field.hasConflict -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
            field.verificationStatus.isProtectedFromOverwrite -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.35f)
            else -> MaterialTheme.colorScheme.surfaceContainerLow
        },
        border = BorderStroke(
            1.dp,
            when {
                field.hasConflict -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.55f)
                field.verificationStatus.isProtectedFromOverwrite -> MaterialTheme.colorScheme.tertiary.copy(alpha = 0.35f)
                else -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
            }
        )
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = field.fieldLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = field.fieldValue ?: "Not found in document",
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = if (field.fieldValue != null) FontWeight.Medium else FontWeight.Normal
                        ),
                        color = if (field.fieldValue != null) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (field.fieldValue != null && !field.verificationStatus.isProtectedFromOverwrite) {
                        IconButton(
                            onClick = onVerify,
                            modifier = Modifier.testTag("ai_verify_${field.fieldName}")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Verified,
                                contentDescription = "Verify ${field.fieldLabel}",
                                tint = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    IconButton(
                        onClick = onEdit,
                        modifier = Modifier.testTag("ai_edit_${field.fieldName}")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Edit,
                            contentDescription = "Edit ${field.fieldLabel}",
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            if (field.hasConflict && !field.conflictCandidates.isNullOrBlank()) {
                Text(
                    text = "Conflict: ${field.conflictCandidates}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary
                )
            }

            if (!field.supportingText.isNullOrBlank()) {
                Text(
                    text = "\"${field.supportingText}\"",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.height(6.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                VerificationBadge(status = field.verificationStatus)
                SmallMetaChip(label = field.extractionMethod.label)
                field.confidence?.let { conf ->
                    val pct = (conf * 100).toInt().coerceIn(0, 100)
                    SmallMetaChip(label = "$pct%", isWarning = pct < 60 && !field.verificationStatus.isProtectedFromOverwrite)
                }
                field.sourcePage?.let { page ->
                    Surface(
                        onClick = { onJumpToPage(page) },
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.testTag("ai_source_page_${field.fieldName}")
                    ) {
                        Text(
                            text = "View p.$page",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AiStatusPill(status: AiAnalysisStatus) {
    val bg = when (status) {
        AiAnalysisStatus.COMPLETED -> MaterialTheme.colorScheme.tertiaryContainer
        AiAnalysisStatus.NEEDS_REVIEW -> MaterialTheme.colorScheme.secondaryContainer
        AiAnalysisStatus.FAILED -> MaterialTheme.colorScheme.errorContainer
        AiAnalysisStatus.ANALYZING -> MaterialTheme.colorScheme.primaryContainer
        AiAnalysisStatus.WAITING -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val fg = when (status) {
        AiAnalysisStatus.COMPLETED -> MaterialTheme.colorScheme.onTertiaryContainer
        AiAnalysisStatus.NEEDS_REVIEW -> MaterialTheme.colorScheme.onSecondaryContainer
        AiAnalysisStatus.FAILED -> MaterialTheme.colorScheme.onErrorContainer
        AiAnalysisStatus.ANALYZING -> MaterialTheme.colorScheme.onPrimaryContainer
        AiAnalysisStatus.WAITING -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(shape = CircleShape, color = bg) {
        Text(
            text = status.label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
            color = fg,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp)
        )
    }
}

@Composable
private fun VerificationBadge(status: FieldVerificationStatus) {
    val (bg, fg) = when (status) {
        FieldVerificationStatus.USER_VERIFIED ->
            MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
        FieldVerificationStatus.USER_EDITED ->
            MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
        FieldVerificationStatus.AI_SUGGESTED ->
            MaterialTheme.colorScheme.surfaceContainerHigh to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(shape = CircleShape, color = bg) {
        Row(
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            if (status == FieldVerificationStatus.USER_VERIFIED) {
                Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = fg, modifier = Modifier.size(11.dp))
            }
            Text(text = status.label, style = MaterialTheme.typography.labelSmall, color = fg)
        }
    }
}

@Composable
private fun SmallMetaChip(label: String, isWarning: Boolean = false) {
    Surface(
        shape = CircleShape,
        color = if (isWarning) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (isWarning) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
        )
    }
}

@Composable
fun EditExtractedFieldDialog(
    field: ExtractedField,
    onSave: (String?) -> Unit,
    onDismiss: () -> Unit
) {
    var value by remember(field.fieldName, field.fieldValue) { mutableStateOf(field.fieldValue.orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit ${field.fieldLabel}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Saved as User edited. Future AI regenerations will never overwrite your correction.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    label = { Text(field.fieldLabel) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("ai_edit_field_input")
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(value.trim().ifBlank { null }) },
                modifier = Modifier.testTag("ai_edit_field_save_button")
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun EditGeneratedTitleDialog(
    initialTitle: String,
    onSave: (String, Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var title by remember { mutableStateOf(initialTitle) }
    var applyAsDisplay by remember { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit generated title") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "The original filename and file bytes are never changed.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Document title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                FilterChip(
                    selected = applyAsDisplay,
                    onClick = { applyAsDisplay = !applyAsDisplay },
                    label = { Text("Also update display title in vault") }
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(title, applyAsDisplay) },
                enabled = title.trim().isNotEmpty()
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun SelectDocumentTypeDialog(
    currentKind: DocumentKind,
    onSelect: (DocumentKind) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Select document type") },
        text = {
            LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                items(DocumentKind.entries) { kind ->
                    TextButton(
                        onClick = { onSelect(kind) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = kind.label,
                                fontWeight = if (kind == currentKind) FontWeight.Bold else FontWeight.Normal
                            )
                            Text(
                                text = kind.defaultCategoryName,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
private fun SelectCategoryDialog(
    categories: List<Category>,
    selectedCategoryId: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Select category") },
        text = {
            LazyColumn(modifier = Modifier.heightIn(max = 340.dp)) {
                items(categories, key = { it.id }) { cat ->
                    TextButton(
                        onClick = { onSelect(cat.id) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = cat.name,
                                fontWeight = if (cat.id == selectedCategoryId) FontWeight.Bold else FontWeight.Normal
                            )
                            if (cat.id == selectedCategoryId) {
                                Text("Selected", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
fun CloudConsentDialog(
    payload: CloudConsentPayload,
    cloudAvailable: Boolean,
    unavailableReason: String?,
    onApprove: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Optional Cloud AI Permission") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "DocVault never uploads documents automatically and never uploads your original PDF file. Below is the exact extracted text excerpt (${payload.totalCharacters} chars from page(s) ${payload.includedPages.joinToString(", ")}) that would be shared:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!cloudAvailable && !unavailableReason.isNullOrBlank()) {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.secondaryContainer
                    ) {
                        Text(
                            text = unavailableReason,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Text(
                        text = payload.excerptPreview.ifBlank { "(No extracted text available)" },
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onApprove,
                enabled = cloudAvailable,
                modifier = Modifier.testTag("ai_cloud_consent_approve_button")
            ) {
                Text("Allow once")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("ai_cloud_consent_cancel_button")
            ) {
                Text(if (cloudAvailable) "Cancel" else "Keep Local")
            }
        }
    )
}
