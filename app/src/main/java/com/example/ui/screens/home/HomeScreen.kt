package com.example.ui.screens.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.ui.components.DocumentListRow
import com.example.ui.components.EmptyStateIllustrated
import com.example.ui.components.SectionHeader
import com.example.ui.components.UploadProgressBanner
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.util.formatFileSize

import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.TextButton
import com.example.domain.model.ProcessingQueueSummary

@Composable
fun HomeScreen(
    viewModel: HomeViewModel,
    onUploadPdfs: () -> Unit,
    onUploadImages: () -> Unit,
    onSearchClick: () -> Unit,
    onViewAllClick: () -> Unit,
    onOpenProcessingHistory: () -> Unit,
    onDocumentClick: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "DocVault",
                            style = MaterialTheme.typography.headlineLarge,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = "Document Intelligence",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.25f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Lock,
                                contentDescription = "Offline local vault",
                                tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = "Local Only",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                    }
                }
            }

            item {
                UploadProgressBanner(
                    progress = state.uploadProgress,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            item {
                HeroVaultCard(
                    totalDocuments = state.stats.totalDocuments,
                    addedToday = state.stats.addedToday,
                    totalBytes = state.stats.totalBytes,
                    indexedPages = state.stats.totalPagesIndexed,
                    pdfCount = state.stats.pdfCount,
                    imageCount = state.stats.imageCount,
                    pendingJobsCount = state.stats.pendingJobsCount
                )
            }

            if (state.queueSummary.totalCount > 0) {
                item {
                    HomeProcessingCard(
                        summary = state.queueSummary,
                        onOpenHistory = onOpenProcessingHistory,
                        onCancelAll = viewModel::cancelAllProcessing,
                        onRetryFailed = viewModel::retryFailedProcessing
                    )
                }
            }

            item {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.large)
                        .clickable(onClick = onSearchClick)
                        .testTag("home_search_bar"),
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Search,
                            contentDescription = "Search documents",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = "Search anything inside documents…",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Button(
                        onClick = onUploadPdfs,
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp)
                            .testTag("home_upload_pdf_button"),
                        shape = MaterialTheme.shapes.medium,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.UploadFile,
                            contentDescription = null,
                            modifier = Modifier.size(19.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Files", style = MaterialTheme.typography.labelLarge)
                    }

                    FilledTonalButton(
                        onClick = onUploadImages,
                        modifier = Modifier
                            .weight(1f)
                            .height(50.dp)
                            .testTag("home_upload_images_button"),
                        shape = MaterialTheme.shapes.medium,
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurface
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AddPhotoAlternate,
                            contentDescription = null,
                            modifier = Modifier.size(19.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Images", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }

            item {
                Spacer(modifier = Modifier.height(2.dp))
                SectionHeader(
                    title = "Recent documents",
                    actionLabel = if (state.recentDocuments.isNotEmpty()) "View all" else null,
                    onActionClick = onViewAllClick
                )
            }

            if (state.recentDocuments.isEmpty()) {
                item {
                    EmptyStateIllustrated(
                        drawableRes = R.drawable.img_empty_vault_1798605769248,
                        contentDescription = "Empty local document vault illustration",
                        title = "Your private vault is ready",
                        message = "Upload PDFs or images to store untouched originals locally, extract text with on-device OCR, and search everything offline."
                    )
                }
            } else {
                items(
                    items = state.recentDocuments,
                    key = { it.id }
                ) { doc ->
                    DocumentListRow(
                        document = doc,
                        onClick = { onDocumentClick(doc.id) }
                    )
                }
            }
        }
    }
}

@Composable
private fun HeroVaultCard(
    totalDocuments: Int,
    addedToday: Int,
    totalBytes: Long,
    indexedPages: Int,
    pdfCount: Int,
    imageCount: Int,
    pendingJobsCount: Int
) {
    val gradient = Brush.linearGradient(
        colors = listOf(
            MaterialTheme.colorScheme.primary,
            MaterialTheme.colorScheme.primary.copy(alpha = 0.86f)
        )
    )

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("home_hero_stats_card"),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.primary,
        shadowElevation = 2.dp
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(gradient)
                .padding(22.dp)
        ) {
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "YOUR DOCUMENTS",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.78f)
                    )
                    if (pendingJobsCount > 0) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.16f)
                        ) {
                            Text(
                                text = "Indexing $pendingJobsCount…",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    } else if (totalDocuments > 0) {
                        Text(
                            text = "$pdfCount PDF · $imageCount IMG",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.78f)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = totalDocuments.toString(),
                    style = MaterialTheme.typography.displayLarge.copy(
                        fontFamily = JetBrainsMonoFamily
                    ),
                    color = MaterialTheme.colorScheme.onPrimary
                )
                Text(
                    text = if (totalDocuments == 1) "Document stored locally" else "Documents stored locally",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.82f)
                )

                Spacer(modifier = Modifier.height(18.dp))
                HorizontalDivider(
                    thickness = 1.dp,
                    color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.16f)
                )
                Spacer(modifier = Modifier.height(14.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    HeroMetricItem(
                        value = addedToday.toString(),
                        label = "Added today"
                    )
                    HeroMetricItem(
                        value = formatFileSize(totalBytes),
                        label = "Storage used"
                    )
                    HeroMetricItem(
                        value = indexedPages.toString(),
                        label = "Pages indexed"
                    )
                }
            }
        }
    }
}

@Composable
private fun HeroMetricItem(value: String, label: String) {
    Column {
        Text(
            text = value,
            style = MaterialTheme.typography.titleLarge.copy(fontFamily = JetBrainsMonoFamily),
            color = MaterialTheme.colorScheme.onPrimary
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.72f)
        )
    }
}

@Composable
private fun HomeProcessingCard(
    summary: ProcessingQueueSummary,
    onOpenHistory: () -> Unit,
    onCancelAll: () -> Unit,
    onRetryFailed: () -> Unit
) {
    val pct = (summary.overallProgress * 100).toInt().coerceIn(0, 100)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .clickable(onClick = onOpenHistory)
            .testTag("home_processing_card"),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            if (summary.isBusy) MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
            else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (summary.isBusy) "Processing in background" else "Processing summary",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "$pct%",
                    style = MaterialTheme.typography.titleSmall.copy(fontFamily = JetBrainsMonoFamily),
                    color = MaterialTheme.colorScheme.primary
                )
            }

            summary.activeJob?.let { active ->
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = buildString {
                        append(active.documentTitle)
                        if (active.totalPages > 0) {
                            append(" · Page ${active.processedPages.coerceAtMost(active.totalPages)} of ${active.totalPages}")
                        }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (summary.isBusy) {
                Spacer(modifier = Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { summary.overallProgress.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(CircleShape),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHigh
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${summary.completedCount} done · ${summary.pendingCount} pending · ${summary.failedCount} failed",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row {
                    if (summary.isBusy) {
                        TextButton(onClick = onCancelAll) {
                            Text("Cancel", color = MaterialTheme.colorScheme.error)
                        }
                    } else if (summary.failedCount > 0) {
                        TextButton(onClick = onRetryFailed) {
                            Text("Retry")
                        }
                    }
                    TextButton(onClick = onOpenHistory) {
                        Text("History")
                    }
                }
            }
        }
    }
}
