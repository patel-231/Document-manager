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
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ImageSearch
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.material3.Switch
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
import com.example.domain.model.CloudSyncStatus
import com.example.domain.model.DetectedLanguage
import com.example.domain.model.DocumentDetail
import com.example.domain.model.DocumentKind
import com.example.domain.model.ExtractedField
import com.example.domain.model.FieldVerificationStatus
import com.example.domain.model.VisualAnalysisEntry
import com.example.ui.util.formatFileSize

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiInsightsCard(
    detail: DocumentDetail,
    categories: List<Category>,
    isCloudBusy: Boolean = false,
    isSignedIn: Boolean = false,
    onSaveGeneratedTitle: (String, Boolean) -> Unit,
    onSaveUserDescription: (String) -> Unit,
    onChangeDocumentType: (DocumentKind) -> Unit,
    onChangeCategory: (String) -> Unit,
    onEditField: (ExtractedField) -> Unit,
    onVerifyField: (String) -> Unit,
    onJumpToSourcePage: (Int) -> Unit,
    onRegenerateLocal: () -> Unit,
    onRequestCloudAi: () -> Unit,
    onSyncToCloud: () -> Unit,
    onToggleDatasetConsent: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val bundle = detail.intelligenceBundle
    val intel = bundle.intelligence
    var showTitleDialog by remember { mutableStateOf(false) }
    var showDescriptionDialog by remember { mutableStateOf(false) }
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
                        text = "Multimodal AI Insights",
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
                    text = "Analyzing content and structure…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (intel == null) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "No AI understanding stored yet. Analyze locally offline, or use optional Gemini Multimodal AI with your explicit consent to understand images, diagrams, and documents together.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onRegenerateLocal,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("ai_run_analysis_button")
                    ) {
                        Icon(Icons.Outlined.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Local AI")
                    }
                    OutlinedButton(
                        onClick = onRequestCloudAi,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("ai_cloud_initial_button")
                    ) {
                        Icon(Icons.Outlined.ImageSearch, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Cloud AI")
                    }
                }
                return@Column
            }

            Spacer(modifier = Modifier.height(6.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                SmallMetaChip(
                    label = if (intel.isCloudGenerated) "Cloud AI (Gemini)" else "Local AI"
                )
                SmallMetaChip(label = intel.contentType.label)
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
                if (intel.cloudSyncStatus == CloudSyncStatus.SYNCED) {
                    SmallMetaChip(label = "Cloud synced")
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
                    if (!intel.mainSubject.isNullOrBlank()) {
                        Text(
                            text = "Subject: ${intel.mainSubject}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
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
            val isPurePhoto = intel.contentType.isVisualOnly && intel.documentType == DocumentKind.OTHER
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!isPurePhoto) {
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
                } else {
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
                                text = "Content type",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = intel.contentType.label,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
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

            // Grounded Description (editable by user!)
            val shownDescription = intel.effectiveDescription
            if (shownDescription.isNotBlank()) {
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (!intel.userCorrectedDescription.isNullOrBlank()) "Description (user edited)" else "Description",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    IconButton(
                        onClick = { showDescriptionDialog = true },
                        modifier = Modifier.testTag("ai_edit_description_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Edit,
                            contentDescription = "Edit description",
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainerLow
                ) {
                    Text(
                        text = shownDescription,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp)
                    )
                }
            }

            // Page-level Visual Understanding
            if (bundle.visualAnalyses.isNotEmpty()) {
                Spacer(modifier = Modifier.height(14.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ImageSearch,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "Visual understanding",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    bundle.visualAnalyses.forEach { entry ->
                        VisualAnalysisRow(
                            entry = entry,
                            onJumpToPage = onJumpToSourcePage
                        )
                    }
                }
            }

            // Extracted Fields with source page reference, supporting snippet, verify & edit
            if (bundle.fields.isNotEmpty()) {
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = if (isPurePhoto) "Visual attributes" else "Extracted fields",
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

            // Validated Keywords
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
                    if (bundle.validatedKeywords.isNotEmpty()) {
                        bundle.validatedKeywords.forEach { kw ->
                            SmallMetaChip(label = kw.keyword)
                        }
                    } else {
                        bundle.keywords.forEach { kw ->
                            SmallMetaChip(label = kw)
                        }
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
                    Text(if (status == AiAnalysisStatus.FAILED) "Retry Local" else "Local AI")
                }
                OutlinedButton(
                    onClick = onRequestCloudAi,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("ai_cloud_optional_button")
                ) {
                    Icon(Icons.Outlined.ImageSearch, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Cloud Gemini")
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(modifier = Modifier.height(10.dp))

            // Cloud Metadata Sync (strictly optional, never uploads original files!)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (intel.cloudSyncStatus == CloudSyncStatus.SYNCED) {
                            "Synced to your private Cloud DB"
                        } else {
                            "Sync metadata to Cloud DB"
                        },
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = if (isSignedIn) {
                            "Saves tags, description & fields to your Google account only (no real PDF/image stored). Restores only with the same email."
                        } else {
                            "Sign in with Google to save extracted data under your email. Actual PDF/image files are never uploaded."
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                FilledTonalButton(
                    onClick = onSyncToCloud,
                    enabled = !isCloudBusy,
                    modifier = Modifier.testTag("ai_sync_cloud_button")
                ) {
                    if (isCloudBusy) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(
                            imageVector = if (intel.cloudSyncStatus == CloudSyncStatus.SYNCED) {
                                Icons.Outlined.CloudDone
                            } else {
                                Icons.Outlined.CloudUpload
                            },
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(if (intel.cloudSyncStatus == CloudSyncStatus.SYNCED) "Re-sync" else "Sync")
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            // Explicit Opt-in Consented Dataset Contribution
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Contribute to Dataset",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = if (intel.datasetConsent) {
                                "Consented · isolated example saved. Turn off anytime to withdraw & delete."
                            } else {
                                "Optional opt-in only. Private documents are never enrolled automatically."
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Switch(
                        checked = intel.datasetConsent,
                        onCheckedChange = onToggleDatasetConsent,
                        enabled = !isCloudBusy,
                        modifier = Modifier.testTag("ai_dataset_consent_switch")
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Regenerating keeps all user-verified fields, title, category, description, and consent intact.",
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

    if (showDescriptionDialog && intel != null) {
        EditDescriptionDialog(
            initialDescription = intel.effectiveDescription,
            onSave = { updated ->
                showDescriptionDialog = false
                onSaveUserDescription(updated)
            },
            onDismiss = { showDescriptionDialog = false }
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
private fun VisualAnalysisRow(
    entry: VisualAnalysisEntry,
    onJumpToPage: (Int) -> Unit
) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = entry.mainSubject,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                Surface(
                    onClick = { onJumpToPage(entry.pageNumber) },
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Text(
                        text = "View p.${entry.pageNumber}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
            }
            if (entry.visualDescription.isNotBlank()) {
                Text(
                    text = entry.visualDescription,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (entry.detectedObjects.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    entry.detectedObjects.forEach { obj ->
                        SmallMetaChip(label = obj)
                    }
                }
            }
            if (!entry.visibleText.isNullOrBlank()) {
                Text(
                    text = "Visible text: \"${entry.visibleText}\"",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                entry.sceneType?.let { SmallMetaChip(label = "Scene: $it") }
                entry.confidence?.let { conf ->
                    val pct = (conf * 100).toInt().coerceIn(0, 100)
                    SmallMetaChip(label = "$pct%", isWarning = pct < 50)
                }
            }
        }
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
                        text = field.fieldValue ?: "Not found in content",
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
private fun EditDescriptionDialog(
    initialDescription: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var text by remember(initialDescription) { mutableStateOf(initialDescription) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit description") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Your correction is protected from future AI regenerations and is used if you choose to contribute this example to your dataset.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    minLines = 3,
                    maxLines = 8,
                    label = { Text("Description") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("ai_edit_description_input")
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(text) },
                enabled = text.trim().isNotEmpty(),
                modifier = Modifier.testTag("ai_edit_description_save_button")
            ) { Text("Save") }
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
                    label = { Text("Title") },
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
        title = { Text("Cloud Multimodal AI Permission") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = payload.contentSummaryNote.ifBlank {
                        "DocVault never uploads files automatically. Your original file stays private on this device."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "Provider: ${payload.providerName}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Text(
                            text = "Images: ${payload.imageCount} downscaled preview(s) · Page(s): ${payload.includedPages.joinToString(", ").ifBlank { "1" }}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Text(
                            text = "Text excerpt: ${payload.totalCharacters} chars · Est. payload: ${formatFileSize(payload.estimatedBytes)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
                if (!cloudAvailable && !unavailableReason.isNullOrBlank()) {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.secondaryContainer
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Outlined.CloudOff, contentDescription = null, modifier = Modifier.size(16.dp))
                            Text(
                                text = unavailableReason,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                    }
                }
                if (payload.excerptPreview.isNotBlank()) {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Text(
                            text = payload.excerptPreview,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                } else {
                    Text(
                        text = "(No extracted text yet — only the downscaled image preview will be analyzed by Gemini vision.)",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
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
                Text("Approve & Analyze")
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("ai_cloud_consent_cancel_button")
            ) {
                Text("Keep Local")
            }
        }
    )
}
