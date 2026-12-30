package com.example.ui.screens.viewer

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.TableChart
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.example.domain.model.Category
import com.example.domain.model.DocumentDetail
import com.example.domain.model.DocumentType
import com.example.domain.model.PageExtractionMethod
import com.example.domain.model.PageOcrStatus
import com.example.domain.model.WatermarkStatus
import com.example.ui.components.ExtractionStatusBadge
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.util.formatFileSize
import com.example.ui.util.formatFullDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentViewerScreen(
    viewModel: DocumentViewerViewModel,
    initialPage: Int,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var selectedTab by remember { mutableIntStateOf(0) }
    var targetPage by remember(initialPage) { mutableIntStateOf(initialPage.coerceAtLeast(1)) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var manualEditPage by remember { mutableStateOf<Pair<Int, String>?>(null) }
    var editingField by remember { mutableStateOf<com.example.domain.model.ExtractedField?>(null) }

    LaunchedEffect(state.deleted) {
        if (state.deleted) onBack()
    }

    val detail = state.detail

    Column(modifier = modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                Text(
                    text = detail?.document?.title ?: "Document",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleLarge
                )
            },
            navigationIcon = {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("viewer_back_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back"
                    )
                }
            },
            actions = {
                if (detail != null && state.originalFile?.exists() == true) {
                    IconButton(
                        onClick = {
                            runCatching {
                                val uri = FileProvider.getUriForFile(
                                    context,
                                    "${context.packageName}.fileprovider",
                                    state.originalFile!!
                                )
                                val intent = Intent(Intent.ACTION_VIEW).apply {
                                    setDataAndType(uri, detail.document.mimeType)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(Intent.createChooser(intent, "Open original"))
                            }
                        },
                        modifier = Modifier.testTag("viewer_open_external_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                            contentDescription = "Open original in external app"
                        )
                    }
                    IconButton(
                        onClick = { showDeleteConfirm = true },
                        modifier = Modifier.testTag("viewer_delete_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = "Delete document",
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.background
            )
        )

        if (state.feedbackMessage != null) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.primaryContainer
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = state.feedbackMessage.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = viewModel::clearFeedback) { Text("OK") }
                }
            }
        }

        val tabs = listOf("Original", "Text", "Details")
        SecondaryTabRow(
            selectedTabIndex = selectedTab,
            containerColor = MaterialTheme.colorScheme.background
        ) {
            tabs.forEachIndexed { index, title ->
                Tab(
                    selected = selectedTab == index,
                    onClick = { selectedTab = index },
                    text = { Text(title, style = MaterialTheme.typography.labelLarge) },
                    modifier = Modifier.testTag("viewer_tab_${title.lowercase()}")
                )
            }
        }

        when {
            state.isLoading -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }

            detail == null -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "Document not found in local vault.",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            else -> {
                when (selectedTab) {
                    0 -> OriginalDocumentTab(
                        detail = detail,
                        file = state.originalFile,
                        initialPage = targetPage,
                        onOpenExtractedText = { selectedTab = 1 },
                        onOpenExternal = {
                            if (state.originalFile?.exists() == true) {
                                runCatching {
                                    val uri = FileProvider.getUriForFile(
                                        context,
                                        "${context.packageName}.fileprovider",
                                        state.originalFile!!
                                    )
                                    val intent = Intent(Intent.ACTION_VIEW).apply {
                                        setDataAndType(uri, detail.document.mimeType)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(intent, "Open original"))
                                }
                            }
                        }
                    )

                    1 -> ExtractedTextTab(
                        detail = detail,
                        onEditPage = { pageNum, currentText ->
                            manualEditPage = pageNum to currentText
                        },
                        onReExtract = viewModel::reExtract,
                        onReExtractHandwriting = viewModel::reExtractHandwriting
                    )

                    2 -> DetailsTab(
                        detail = detail,
                        categories = state.categories,
                        isCloudBusy = state.isCloudBusy,
                        isSignedIn = state.cloudAccount.isSignedIn,
                        onSaveTitleAndCategory = viewModel::saveTitleAndCategory,
                        onSaveNotes = viewModel::saveNotes,
                        onSaveGeneratedTitle = viewModel::saveGeneratedTitle,
                        onSaveUserDescription = viewModel::saveUserDescription,
                        onChangeDocumentType = viewModel::updateDocumentType,
                        onChangeIntelligenceCategory = viewModel::updateIntelligenceCategory,
                        onEditField = { editingField = it },
                        onVerifyField = viewModel::verifyExtractedField,
                        onJumpToSourcePage = { pageNum ->
                            targetPage = pageNum
                            selectedTab = 0
                        },
                        onRegenerateAi = viewModel::reAnalyzeLocal,
                        onRequestCloudAi = viewModel::openCloudConsentPreview,
                        onSyncToCloud = { viewModel.syncMetadataToCloud(context) },
                        onToggleDatasetConsent = { optIn -> viewModel.toggleDatasetConsent(context, optIn) }
                    )
                }
            }
        }
    }

    if (showDeleteConfirm && detail != null) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("Delete original document?") },
            text = {
                Text("This permanently removes \"${detail.document.title}\", its untouched vault copy, extracted pages, and metadata from this device.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteConfirm = false
                        viewModel.deleteDocument()
                    },
                    modifier = Modifier.testTag("viewer_confirm_delete_button")
                ) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) { Text("Cancel") }
            }
        )
    }

    manualEditPage?.let { (pageNum, initialText) ->
        ManualTextDialog(
            pageNumber = pageNum,
            initialText = initialText,
            onSave = { updated ->
                manualEditPage = null
                viewModel.saveManualPageText(pageNum, updated)
            },
            onDismiss = { manualEditPage = null }
        )
    }

    editingField?.let { field ->
        EditExtractedFieldDialog(
            field = field,
            onSave = { updated ->
                editingField = null
                viewModel.updateExtractedField(field.fieldName, field.fieldLabel, updated)
            },
            onDismiss = { editingField = null }
        )
    }

    state.cloudConsentPayload?.let { payload ->
        CloudConsentDialog(
            payload = payload,
            cloudAvailable = state.cloudAiAvailable,
            unavailableReason = state.cloudAiUnavailableReason,
            onApprove = viewModel::confirmCloudAnalysisOnce,
            onDismiss = viewModel::dismissCloudConsent
        )
    }
}

@Composable
private fun OriginalDocumentTab(
    detail: DocumentDetail,
    file: File?,
    initialPage: Int,
    onOpenExtractedText: () -> Unit,
    onOpenExternal: () -> Unit
) {
    if (file == null || !file.exists()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                text = "Original file is missing from internal storage.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.error
            )
        }
        return
    }

    when (detail.document.documentType) {
        DocumentType.PDF -> PdfOriginalViewer(file = file, initialPage = initialPage)
        DocumentType.IMAGE -> ImageOriginalViewer(file = file, contentDescription = detail.document.title)
        DocumentType.DOCX, DocumentType.XLSX -> OfficeDocumentCard(
            detail = detail,
            onOpenExtractedText = onOpenExtractedText,
            onOpenExternal = onOpenExternal
        )
        DocumentType.OTHER -> {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Use Open original in the top bar to view this file type.")
            }
        }
    }
}

@Composable
private fun OfficeDocumentCard(
    detail: DocumentDetail,
    onOpenExtractedText: () -> Unit,
    onOpenExternal: () -> Unit
) {
    val isSpreadsheet = detail.document.documentType == DocumentType.XLSX
    val icon = if (isSpreadsheet) Icons.Outlined.TableChart else Icons.Outlined.Description
    val typeLabel = if (isSpreadsheet) "Excel Spreadsheet (.xlsx)" else "Word Document (.docx)"
    val sectionLabel = if (isSpreadsheet) {
        "${detail.document.pageCount} sheet(s)"
    } else {
        "${detail.document.pageCount} section(s)"
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier.widthIn(max = 460.dp).fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.size(64.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = icon,
                            contentDescription = typeLabel,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(30.dp)
                        )
                    }
                }
                Text(
                    text = detail.document.originalFileName,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "$typeLabel · ${formatFileSize(detail.document.fileSizeBytes)} · $sectionLabel",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "DocVault keeps this original file untouched in private storage. Preview extracted text offline or open the original in an installed app.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(6.dp))
                Button(
                    onClick = onOpenExtractedText,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("viewer_office_view_text_button")
                ) {
                    Text("View extracted text")
                }
                FilledTonalButton(
                    onClick = onOpenExternal,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("viewer_office_open_external_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Open original")
                }
            }
        }
    }
}

@Composable
private fun PdfOriginalViewer(
    file: File,
    initialPage: Int
) {
    var rendererHolder by remember(file.absolutePath) {
        mutableStateOf<Pair<ParcelFileDescriptor, PdfRenderer>?>(null)
    }
    var pageCount by remember(file.absolutePath) { mutableIntStateOf(0) }
    var currentPageIndex by remember(file.absolutePath, initialPage) {
        mutableIntStateOf((initialPage - 1).coerceAtLeast(0))
    }
    var renderedBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var renderError by remember { mutableStateOf<String?>(null) }
    var scale by remember { mutableFloatStateOf(1f) }
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }

    DisposableEffect(file.absolutePath) {
        val opened = runCatching {
            val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            val renderer = PdfRenderer(pfd)
            pfd to renderer
        }
        opened.onSuccess { pair ->
            rendererHolder = pair
            pageCount = pair.second.pageCount
            currentPageIndex = currentPageIndex.coerceIn(0, (pair.second.pageCount - 1).coerceAtLeast(0))
        }.onFailure {
            renderError = "Unable to render this PDF preview. You can still open the original externally."
        }

        onDispose {
            renderedBitmap?.recycle()
            renderedBitmap = null
            rendererHolder?.let { (pfd, renderer) ->
                runCatching { renderer.close() }
                runCatching { pfd.close() }
            }
            rendererHolder = null
        }
    }

    LaunchedEffect(rendererHolder, currentPageIndex) {
        val renderer = rendererHolder?.second ?: return@LaunchedEffect
        if (currentPageIndex !in 0 until renderer.pageCount) return@LaunchedEffect
        scale = 1f
        offsetX = 0f
        offsetY = 0f
        val bmp = withContext(Dispatchers.IO) {
            runCatching {
                renderer.openPage(currentPageIndex).use { page ->
                    val targetWidth = 1440
                    val targetHeight = (targetWidth * page.height.toFloat() / page.width.coerceAtLeast(1)).toInt()
                        .coerceIn(200, 2600)
                    val bitmap = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(AndroidColor.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bitmap
                }
            }.getOrNull()
        }
        renderedBitmap?.recycle()
        renderedBitmap = bmp
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val newScale = (scale * zoom).coerceIn(1f, 4f)
                        scale = newScale
                        if (newScale > 1f) {
                            offsetX += pan.x
                            offsetY += pan.y
                        } else {
                            offsetX = 0f
                            offsetY = 0f
                        }
                    }
                }
                .padding(16.dp),
            contentAlignment = Alignment.Center
        ) {
            when {
                renderError != null -> {
                    Text(
                        text = renderError.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                renderedBitmap == null -> {
                    CircularProgressIndicator()
                }

                else -> {
                    Surface(
                        shadowElevation = 4.dp,
                        color = Color.White,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offsetX
                            translationY = offsetY
                        }
                    ) {
                        Image(
                            bitmap = renderedBitmap!!.asImageBitmap(),
                            contentDescription = "PDF page ${currentPageIndex + 1}",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }

        if (pageCount > 0) {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = { if (currentPageIndex > 0) currentPageIndex-- },
                        enabled = currentPageIndex > 0,
                        modifier = Modifier.testTag("viewer_prev_page_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                            contentDescription = "Previous page"
                        )
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = "Page ${currentPageIndex + 1} of $pageCount",
                            style = MaterialTheme.typography.titleSmall.copy(fontFamily = JetBrainsMonoFamily)
                        )
                        Text(
                            text = "Original read-only copy · Pinch to zoom",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(
                        onClick = { if (currentPageIndex < pageCount - 1) currentPageIndex++ },
                        enabled = currentPageIndex < pageCount - 1,
                        modifier = Modifier.testTag("viewer_next_page_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = "Next page"
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ImageOriginalViewer(
    file: File,
    contentDescription: String
) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val newScale = (scale * zoom).coerceIn(1f, 5f)
                    scale = newScale
                    if (newScale > 1f) {
                        offsetX += pan.x
                        offsetY += pan.y
                    } else {
                        offsetX = 0f
                        offsetY = 0f
                    }
                }
            }
            .padding(16.dp),
        contentAlignment = Alignment.Center
    ) {
        AsyncImage(
            model = file,
            contentDescription = contentDescription,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offsetX
                    translationY = offsetY
                }
        )
    }
}

@Composable
private fun ExtractedTextTab(
    detail: DocumentDetail,
    onEditPage: (pageNumber: Int, existingText: String) -> Unit,
    onReExtract: () -> Unit,
    onReExtractHandwriting: () -> Unit
) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ExtractionStatusBadge(status = detail.document.extractionStatus)
                            TextButton(
                                onClick = onReExtract,
                                modifier = Modifier.testTag("viewer_reextract_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Re-extract")
                            }
                        }
                        if (!detail.document.extractionNote.isNullOrBlank()) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = detail.document.extractionNote,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (detail.pages.isNotEmpty()) {
                            val nativeCount = detail.pages.count { it.extractionMethod == PageExtractionMethod.NATIVE_PDF }
                            val ocrCount = detail.pages.count { it.extractionMethod == PageExtractionMethod.OCR || it.extractionMethod == PageExtractionMethod.HYBRID }
                            val watermarkCount = detail.pages.count { it.watermarkStatus == WatermarkStatus.CONFIRMED_REMOVED }
                            val lowConfCount = detail.pages.count { it.ocrStatus == PageOcrStatus.LOW_CONFIDENCE }
                            val failedPages = detail.pages.filter { it.ocrStatus == PageOcrStatus.FAILED }.map { it.pageNumber }

                            if (nativeCount > 0 || ocrCount > 0 || watermarkCount > 0 || lowConfCount > 0 || failedPages.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(10.dp))
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (nativeCount > 0) {
                                        item { PageStatChip("Native: $nativeCount") }
                                    }
                                    if (ocrCount > 0) {
                                        item { PageStatChip("OCR: $ocrCount") }
                                    }
                                    if (watermarkCount > 0) {
                                        item { PageStatChip("Watermarks cleaned: $watermarkCount") }
                                    }
                                    if (lowConfCount > 0) {
                                        item { PageStatChip("Low conf: $lowConfCount", isWarning = true) }
                                    }
                                    if (failedPages.isNotEmpty()) {
                                        item { PageStatChip("Failed: ${failedPages.size}", isError = true) }
                                    }
                                }
                            }
                            if (failedPages.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(8.dp))
                                Text(
                                    text = "Pages needing review/manual text: ${failedPages.take(12).joinToString(", ")}" +
                                        if (failedPages.size > 12) "…" else "",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                        if (detail.document.documentType == DocumentType.IMAGE) {
                            Spacer(modifier = Modifier.height(10.dp))
                            FilledTonalButton(
                                onClick = onReExtractHandwriting,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("viewer_handwriting_scan_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Edit,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Handwriting scan (enhance & suppress lines)")
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Removes shadows, flattens notebook paper, and suppresses ruled lines locally. Offline OCR still struggles with very messy cursive—tap Edit on any block to correct words.",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            if (detail.pages.isEmpty()) {
                item {
                    Surface(
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = "No extracted text stored yet",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Add a manual transcript or summary for page 1 so this document becomes immediately searchable inside DocVault.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(14.dp))
                            Button(
                                onClick = { onEditPage(1, "") },
                                modifier = Modifier.testTag("viewer_add_manual_text_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Edit,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Add text for Page 1")
                            }
                        }
                    }
                }
            } else {
                items(detail.pages, key = { it.id }) { page ->
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(
                            1.dp,
                            when {
                                page.ocrStatus == PageOcrStatus.FAILED -> MaterialTheme.colorScheme.error.copy(alpha = 0.45f)
                                page.ocrStatus == PageOcrStatus.LOW_CONFIDENCE -> MaterialTheme.colorScheme.secondary.copy(alpha = 0.45f)
                                else -> MaterialTheme.colorScheme.outlineVariant
                            }
                        )
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Surface(
                                        shape = CircleShape,
                                        color = MaterialTheme.colorScheme.primaryContainer
                                    ) {
                                        Text(
                                            text = "PAGE ${page.pageNumber}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                        )
                                    }
                                    PageStatChip(
                                        label = if (page.isManualEntry) "Manual" else page.extractionMethod.label
                                    )
                                    page.ocrConfidence?.let { conf ->
                                        val pct = (conf * 100).toInt().coerceIn(0, 100)
                                        if (page.extractionMethod == PageExtractionMethod.OCR || page.extractionMethod == PageExtractionMethod.HYBRID) {
                                            PageStatChip(
                                                label = if (page.ocrStatus == PageOcrStatus.LOW_CONFIDENCE) "Low · $pct%" else "$pct%",
                                                isWarning = page.ocrStatus == PageOcrStatus.LOW_CONFIDENCE
                                            )
                                        }
                                    }
                                    if (page.ocrStatus == PageOcrStatus.FAILED) {
                                        PageStatChip(label = "OCR failed", isError = true)
                                    }
                                }
                                IconButton(
                                    onClick = { onEditPage(page.pageNumber, page.extractedText) }
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Edit,
                                        contentDescription = "Edit text for page ${page.pageNumber}",
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            if (page.watermarkStatus != WatermarkStatus.NONE) {
                                Spacer(modifier = Modifier.height(6.dp))
                                val wmLabel = if (page.watermarkStatus == WatermarkStatus.CONFIRMED_REMOVED) {
                                    "Watermark excluded from search"
                                } else {
                                    "Possible repeated watermark (kept for review)"
                                }
                                val wmDetail = page.detectedWatermarkText?.let { ": \"$it\"" }.orEmpty()
                                Text(
                                    text = "$wmLabel$wmDetail",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (page.watermarkStatus == WatermarkStatus.CONFIRMED_REMOVED) {
                                        MaterialTheme.colorScheme.tertiary
                                    } else {
                                        MaterialTheme.colorScheme.secondary
                                    },
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (!page.processingError.isNullOrBlank()) {
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = page.processingError,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            if (page.extractedText.isNotBlank()) {
                                SelectionContainer {
                                    Text(
                                        text = page.extractedText,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            } else {
                                TextButton(onClick = { onEditPage(page.pageNumber, "") }) {
                                    Text("Add manual text for page ${page.pageNumber}")
                                }
                            }
                        }
                    }
                }

                item {
                    FilledTonalButton(
                        onClick = {
                            val nextPage = (detail.pages.maxOfOrNull { it.pageNumber } ?: 0) + 1
                            onEditPage(nextPage, "")
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Add text for Page ${(detail.pages.maxOfOrNull { it.pageNumber } ?: 0) + 1}")
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailsTab(
    detail: DocumentDetail,
    categories: List<Category>,
    isCloudBusy: Boolean,
    isSignedIn: Boolean,
    onSaveTitleAndCategory: (String, String) -> Unit,
    onSaveNotes: (String) -> Unit,
    onSaveGeneratedTitle: (String, Boolean) -> Unit,
    onSaveUserDescription: (String) -> Unit,
    onChangeDocumentType: (com.example.domain.model.DocumentKind) -> Unit,
    onChangeIntelligenceCategory: (String) -> Unit,
    onEditField: (com.example.domain.model.ExtractedField) -> Unit,
    onVerifyField: (String) -> Unit,
    onJumpToSourcePage: (Int) -> Unit,
    onRegenerateAi: () -> Unit,
    onRequestCloudAi: () -> Unit,
    onSyncToCloud: () -> Unit,
    onToggleDatasetConsent: (Boolean) -> Unit
) {
    val doc = detail.document
    val meta = detail.metadata

    var title by remember(doc.id, doc.title) { mutableStateOf(doc.title) }
    var selectedCategoryId by remember(doc.id, doc.categoryId) { mutableStateOf(doc.categoryId) }
    var notes by remember(doc.id, meta?.notes) { mutableStateOf(meta?.notes.orEmpty()) }

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Multimodal AI Document & Visual Intelligence
            item {
                AiInsightsCard(
                    detail = detail,
                    categories = categories,
                    isCloudBusy = isCloudBusy,
                    isSignedIn = isSignedIn,
                    onSaveGeneratedTitle = onSaveGeneratedTitle,
                    onSaveUserDescription = onSaveUserDescription,
                    onChangeDocumentType = onChangeDocumentType,
                    onChangeCategory = onChangeIntelligenceCategory,
                    onEditField = onEditField,
                    onVerifyField = onVerifyField,
                    onJumpToSourcePage = onJumpToSourcePage,
                    onRegenerateLocal = onRegenerateAi,
                    onRequestCloudAi = onRequestCloudAi,
                    onSyncToCloud = onSyncToCloud,
                    onToggleDatasetConsent = onToggleDatasetConsent
                )
            }

            // Edit Title & Category
            item {
                DetailCard(title = "Record Info") {
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it },
                        label = { Text("Document title") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("viewer_title_input")
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "Category",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(categories, key = { it.id }) { cat ->
                            FilterChip(
                                selected = selectedCategoryId == cat.id,
                                onClick = { selectedCategoryId = cat.id },
                                label = { Text(cat.name) }
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Button(
                        onClick = { onSaveTitleAndCategory(title, selectedCategoryId) },
                        enabled = title.trim().isNotEmpty() &&
                            (title.trim() != doc.title || selectedCategoryId != doc.categoryId),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("viewer_save_details_button")
                    ) {
                        Text("Save changes")
                    }
                }
            }

            // Personal Notes
            item {
                DetailCard(title = "Notes (searchable)") {
                    OutlinedTextField(
                        value = notes,
                        onValueChange = { notes = it },
                        placeholder = { Text("Add private context, reminders, or summary notes…") },
                        minLines = 3,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    FilledTonalButton(
                        onClick = { onSaveNotes(notes) },
                        enabled = notes.trim() != meta?.notes.orEmpty().trim(),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Save notes")
                    }
                }
            }

            // Detected Metadata
            if (meta != null && (
                    !meta.detectedType.isNullOrBlank() ||
                        meta.keywords.isNotBlank() ||
                        meta.detectedDates.isNotBlank() ||
                        meta.referenceNumbers.isNotBlank() ||
                        meta.imageWidthPx != null
                    )
            ) {
                item {
                    DetailCard(title = "Extracted Metadata") {
                        meta.detectedType?.let { MetadataRow("Detected type", it) }
                        if (meta.referenceNumbers.isNotBlank()) {
                            MetadataRow("Reference numbers", meta.referenceNumbers)
                        }
                        if (meta.detectedDates.isNotBlank()) {
                            MetadataRow("Detected dates", meta.detectedDates)
                        }
                        if (meta.keywords.isNotBlank()) {
                            MetadataRow("Keywords", meta.keywords)
                        }
                        if (meta.imageWidthPx != null && meta.imageHeightPx != null) {
                            MetadataRow("Dimensions", "${meta.imageWidthPx} × ${meta.imageHeightPx} px")
                        }
                        meta.capturedDate?.let { MetadataRow("Captured date", it) }
                    }
                }
            }

            // Vault Cryptographic & File Identity
            item {
                DetailCard(title = "Original File Integrity") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.Lock,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Stored untouched inside private internal storage",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.tertiary
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    MetadataRow("Original filename", doc.originalFileName)
                    MetadataRow("MIME type", doc.mimeType)
                    MetadataRow("File size", formatFileSize(doc.fileSizeBytes))
                    MetadataRow("Pages", doc.pageCount.toString())
                    MetadataRow("Uploaded", formatFullDateTime(doc.uploadedAt))
                    MetadataRow("Document UUID", doc.id, mono = true)
                    MetadataRow("SHA-256 hash", doc.sha256Hash, mono = true)
                }
            }
        }
    }
}

@Composable
private fun DetailCard(
    title: String,
    content: @Composable () -> Unit
) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun MetadataRow(
    label: String,
    value: String,
    mono: Boolean = false
) {
    Column(modifier = Modifier.padding(vertical = 5.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(2.dp))
        SelectionContainer {
            Text(
                text = value,
                style = if (mono) {
                    MaterialTheme.typography.labelSmall
                } else {
                    MaterialTheme.typography.bodyMedium
                },
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))
    }
}

@Composable
private fun ManualTextDialog(
    pageNumber: Int,
    initialText: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var text by remember { mutableStateOf(initialText) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Page $pageNumber text") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Text saved here is indexed immediately into your local FTS4 search table without modifying the original file.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    minLines = 6,
                    maxLines = 12,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(text) }) {
                Text("Save & Index")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

@Composable
private fun PageStatChip(
    label: String,
    isWarning: Boolean = false,
    isError: Boolean = false
) {
    val bg = when {
        isError -> MaterialTheme.colorScheme.errorContainer
        isWarning -> MaterialTheme.colorScheme.secondaryContainer
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val fg = when {
        isError -> MaterialTheme.colorScheme.onErrorContainer
        isWarning -> MaterialTheme.colorScheme.onSecondaryContainer
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        shape = CircleShape,
        color = bg
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = fg,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
        )
    }
}

