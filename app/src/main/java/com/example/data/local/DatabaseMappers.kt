package com.example.data.local

import com.example.data.local.dao.CategoryWithCountRow
import com.example.data.local.dao.DocumentWithCategoryRow
import com.example.data.local.entity.CategoryEntity
import com.example.data.local.entity.DocumentMetadataEntity
import com.example.data.local.entity.DocumentPageEntity
import com.example.data.local.entity.ProcessingJobEntity
import com.example.domain.model.Category
import com.example.domain.model.Document
import com.example.domain.model.DocumentMetadata
import com.example.domain.model.DocumentPage
import com.example.domain.model.ExtractionStatus
import com.example.domain.model.JobStatus
import com.example.domain.model.ProcessingJob

fun CategoryWithCountRow.toDomain(): Category = Category(
    id = id,
    name = name,
    colorKey = colorKey,
    isSystem = isSystem,
    documentCount = documentCount
)

fun CategoryEntity.toDomain(count: Int = 0): Category = Category(
    id = id,
    name = name,
    colorKey = colorKey,
    isSystem = isSystem,
    documentCount = count
)

fun DocumentWithCategoryRow.toDomain(): Document = Document(
    id = id,
    title = title,
    originalFileName = originalFileName,
    storedRelativePath = storedRelativePath,
    mimeType = mimeType,
    fileSizeBytes = fileSizeBytes,
    sha256Hash = sha256Hash,
    pageCount = pageCount,
    categoryId = categoryId,
    categoryName = categoryName,
    extractionStatus = runCatching { ExtractionStatus.valueOf(extractionStatus) }
        .getOrDefault(ExtractionStatus.PENDING),
    extractionNote = extractionNote,
    uploadedAt = uploadedAt,
    updatedAt = updatedAt,
    sourceUriString = sourceUriString
)

fun DocumentPageEntity.toDomain(): DocumentPage = DocumentPage(
    id = id,
    documentId = documentId,
    pageNumber = pageNumber,
    extractedText = extractedText,
    isManualEntry = isManualEntry,
    widthPx = widthPx,
    heightPx = heightPx,
    extractionMethod = runCatching { com.example.domain.model.PageExtractionMethod.valueOf(extractionMethod) }
        .getOrDefault(if (isManualEntry) com.example.domain.model.PageExtractionMethod.MANUAL else com.example.domain.model.PageExtractionMethod.NATIVE_PDF),
    ocrStatus = runCatching { com.example.domain.model.PageOcrStatus.valueOf(ocrStatus) }
        .getOrDefault(com.example.domain.model.PageOcrStatus.COMPLETED),
    ocrConfidence = ocrConfidence,
    watermarkStatus = runCatching { com.example.domain.model.WatermarkStatus.valueOf(watermarkStatus) }
        .getOrDefault(com.example.domain.model.WatermarkStatus.NONE),
    detectedWatermarkText = detectedWatermarkText,
    processingError = processingError
)

fun DocumentMetadataEntity.toDomain(): DocumentMetadata = DocumentMetadata(
    documentId = documentId,
    detectedType = detectedType,
    suggestedTitle = suggestedTitle,
    keywords = keywords,
    detectedDates = detectedDates,
    referenceNumbers = referenceNumbers,
    imageWidthPx = imageWidthPx,
    imageHeightPx = imageHeightPx,
    capturedDate = capturedDate,
    notes = notes
)

fun DocumentMetadata.toEntity(): DocumentMetadataEntity = DocumentMetadataEntity(
    documentId = documentId,
    detectedType = detectedType,
    suggestedTitle = suggestedTitle,
    keywords = keywords,
    detectedDates = detectedDates,
    referenceNumbers = referenceNumbers,
    imageWidthPx = imageWidthPx,
    imageHeightPx = imageHeightPx,
    capturedDate = capturedDate,
    notes = notes
)

fun ProcessingJobEntity.toDomain(): ProcessingJob = ProcessingJob(
    id = id,
    documentId = documentId,
    documentTitle = documentTitle,
    status = JobStatus.fromStored(status),
    progress = progress,
    message = message,
    totalPages = totalPages,
    processedPages = processedPages,
    startTime = startTime,
    completionTime = completionTime,
    errorDetails = errorDetails,
    retryCount = retryCount,
    batchId = batchId,
    fileSizeBytes = fileSizeBytes,
    createdAt = createdAt,
    updatedAt = updatedAt
)
