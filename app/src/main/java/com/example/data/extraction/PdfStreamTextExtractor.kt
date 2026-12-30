package com.example.data.extraction

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.example.domain.extraction.ExtractedPage
import com.example.domain.extraction.ExtractionResult
import com.example.domain.model.ExtractionStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.Charset
import java.util.zip.Inflater
import kotlin.coroutines.coroutineContext

/**
 * Low-memory, streaming, strictly offline PDF text extractor using RandomAccessFile.
 *
 * Key crash-prevention design for large textbooks (18 MB–200 MB+):
 * - NEVER loads the full PDF into RAM (no file.readBytes(), no full-file String conversion).
 * - Scans the file in bounded 256 KB byte chunks, storing only compact object offsets/flags.
 * - Strictly skips image/media streams (/Subtype /Image, /DCTDecode, /JPXDecode, etc.).
 * - Reads & inflates only ONE page's content stream at a time with hard decompression caps.
 * - Supports PDF 1.5+ /ObjStm compressed object streams (bounded) for modern textbooks.
 * - Emits per-page checkpoints immediately and paces execution gently so GC & thermal stay calm.
 * - Catches OutOfMemoryError per stream/page so one bad page never kills the whole job.
 *
 * Never modifies original files and never logs document content.
 */
class PdfStreamTextExtractor {

    private data class ObjIndex(
        val id: Int,
        val dictOffset: Long,
        val dictLen: Int,
        val streamOffset: Long?,
        val streamLen: Int?,
        val flags: Int
    )

    private data class InlinePageDict(
        val id: Int,
        val dict: String
    )

    private fun readPageCountWithRenderer(file: File): Int {
        return runCatching {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    renderer.pageCount
                }
            }
        }.getOrDefault(0)
    }

    /**
     * Backward-compatible synchronous extraction (delegates to streaming parser with no delay).
     */
    fun extract(file: File, onProgress: (Float, String) -> Unit): ExtractionResult {
        val pages = mutableListOf<ExtractedPage>()
        return extractCore(
            file = file,
            resumeFromPage = 0,
            onProgress = onProgress,
            onPageEmit = { page, _ -> pages.add(page) },
            checkCancel = {},
            keepAllInMemory = true,
            memoryPagesOut = pages
        )
    }

    /**
     * Memory-safe async streaming extraction: checkpoints every page straight to Room,
     * checks coroutine cancellation between pages, and yields gently between pages.
     */
    suspend fun extractStreaming(
        file: File,
        resumeFromPage: Int,
        onPageCheckpoint: suspend (page: ExtractedPage, totalPages: Int) -> Unit,
        onProgress: (Float, String) -> Unit,
        paceDelayMs: Long = DEFAULT_PAGE_PACE_MS
    ): ExtractionResult {
        if (!file.exists()) {
            return ExtractionResult(
                status = ExtractionStatus.FAILED,
                pageCount = 0,
                pages = emptyList(),
                note = "Original PDF file could not be located in vault storage."
            )
        }

        val rendererPageCount = readPageCountWithRenderer(file)
        val firstPages = mutableListOf<ExtractedPage>()
        var emittedPages = 0
        var totalPagesEstimate = rendererPageCount.coerceAtLeast(1)

        try {
            RandomAccessFile(file, "r").use { raf ->
                val fileLength = raf.length()
                if (fileLength < 8L) {
                    return ExtractionResult(
                        status = ExtractionStatus.FAILED,
                        pageCount = 0,
                        pages = emptyList(),
                        note = "Corrupt or empty PDF file. Original file remains safely stored."
                    )
                }

                // Step 1: Verify %PDF- header using only the first 4 KB
                val headerSize = minOf(4096L, fileLength).toInt()
                val headerBytes = ByteArray(headerSize)
                raf.seek(0L)
                raf.readFully(headerBytes)
                val headerStr = String(headerBytes, Charsets.ISO_8859_1)
                if (!headerStr.contains("%PDF-")) {
                    return ExtractionResult(
                        status = ExtractionStatus.FAILED,
                        pageCount = 0,
                        pages = emptyList(),
                        note = "Corrupt or invalid PDF file header. Original file remains safely stored."
                    )
                }

                // Step 2: Check tail trailer (last 64 KB) for /Encrypt
                val tailSize = minOf(65_536L, fileLength).toInt()
                val tailBytes = ByteArray(tailSize)
                raf.seek(fileLength - tailSize)
                raf.readFully(tailBytes)
                val tailStr = String(tailBytes, Charsets.ISO_8859_1)
                if (ENCRYPT_REGEX.containsMatchIn(tailStr)) {
                    return ExtractionResult(
                        status = ExtractionStatus.FAILED,
                        pageCount = rendererPageCount.coerceAtLeast(1),
                        pages = emptyList(),
                        note = "This PDF is password-protected or encrypted and cannot be extracted locally."
                    )
                }

                onProgress(0.08f, "Indexing PDF structure (low-memory mode)")
                val objects = indexObjectsStreaming(raf, fileLength) { frac ->
                    onProgress(0.08f + frac * 0.14f, "Indexing PDF structure")
                }

                // Check object dicts for /Encrypt (safe: only checks small text dicts, never binary image payloads)
                if (hasEncryptInDicts(raf, objects)) {
                    return ExtractionResult(
                        status = ExtractionStatus.FAILED,
                        pageCount = rendererPageCount.coerceAtLeast(1),
                        pages = emptyList(),
                        note = "This PDF is password-protected or encrypted and cannot be extracted locally."
                    )
                }

                coroutineContext.ensureActive()

                // Collect /Type /Page dicts from top-level objects AND bounded /ObjStm streams
                val pageDicts = mutableListOf<InlinePageDict>()
                val toUnicodeRefs = HashSet<Int>()

                for (obj in objects.values) {
                    if ((obj.flags and FLAG_PAGE) != 0) {
                        val dict = readSliceAsLatin1(raf, obj.dictOffset, obj.dictLen.coerceAtMost(MAX_DICT_BYTES))
                        if (dict != null && !PAGES_TYPE_REGEX.containsMatchIn(dict)) {
                            pageDicts.add(InlinePageDict(obj.id, dict))
                        }
                    } else if ((obj.flags and FLAG_TOUNICODE_OWNER) != 0) {
                        val dict = readSliceAsLatin1(raf, obj.dictOffset, obj.dictLen.coerceAtMost(MAX_DICT_BYTES))
                        if (dict != null) {
                            for (m in TOUNICODE_REF_REGEX.findAll(dict)) {
                                m.groupValues[1].toIntOrNull()?.let(toUnicodeRefs::add)
                            }
                        }
                    }
                }

                // Inspect PDF 1.5+ /ObjStm compressed object streams one at a time (strictly bounded)
                if (pageDicts.isEmpty() || toUnicodeRefs.isEmpty()) {
                    val objStms = objects.values.filter {
                        (it.flags and FLAG_OBJSTM) != 0 &&
                            (it.flags and FLAG_IMAGE) == 0 &&
                            it.streamLen != null &&
                            it.streamLen in 1..MAX_OBJSTM_COMPRESSED_BYTES
                    }.take(MAX_OBJSTM_COUNT)
                    for (stm in objStms) {
                        coroutineContext.ensureActive()
                        val parsed = parseObjStmObjects(raf, stm)
                        for (entry in parsed) {
                            if (PAGE_TYPE_REGEX.containsMatchIn(entry.dict) &&
                                !PAGES_TYPE_REGEX.containsMatchIn(entry.dict)
                            ) {
                                pageDicts.add(entry)
                            }
                            if (entry.dict.contains("/ToUnicode")) {
                                for (m in TOUNICODE_REF_REGEX.findAll(entry.dict)) {
                                    m.groupValues[1].toIntOrNull()?.let(toUnicodeRefs::add)
                                }
                            }
                        }
                    }
                }

                pageDicts.sortBy { it.id }
                totalPagesEstimate = maxOf(rendererPageCount, pageDicts.size, 1)

                // Step 3: Build compact /ToUnicode CMap only from tiny referenced/candidate non-image streams
                onProgress(0.24f, "Loading font character maps")
                val cMap = buildCMapStreaming(raf, objects, toUnicodeRefs)

                coroutineContext.ensureActive()

                // Step 4: Extract page-by-page via /Contents references, immediately emitting checkpoints
                if (pageDicts.isNotEmpty()) {
                    pageDicts.forEachIndexed { index, pageEntry ->
                        coroutineContext.ensureActive()
                        val pageNum = index + 1
                        if (pageNum <= resumeFromPage) {
                            return@forEachIndexed
                        }

                        val pageText = try {
                            val contentRefs = extractContentRefs(pageEntry.dict)
                            val sb = StringBuilder()
                            for (refId in contentRefs.take(MAX_CONTENTS_REFS_PER_PAGE)) {
                                val streamObj = objects[refId] ?: continue
                                if ((streamObj.flags and FLAG_IMAGE) != 0) continue
                                val decoded = decodeStreamSafe(raf, streamObj, MAX_DECOMPRESSED_CONTENT_BYTES) ?: continue
                                val extracted = extractTextFromContentStream(decoded, cMap)
                                if (extracted.isNotBlank()) {
                                    if (sb.isNotEmpty()) sb.append('\n')
                                    sb.append(extracted)
                                }
                            }
                            normalizeText(sb.toString())
                        } catch (_: OutOfMemoryError) {
                            System.gc()
                            ""
                        } catch (_: Throwable) {
                            ""
                        }

                        if (pageText.isNotBlank()) {
                            val ep = ExtractedPage(pageNumber = pageNum, text = pageText)
                            onPageCheckpoint(ep, totalPagesEstimate)
                            emittedPages++
                            if (firstPages.size < MAX_SAMPLE_PAGES_IN_MEMORY) {
                                firstPages.add(ep)
                            }
                        }

                        val progress = 0.25f + (0.70f * pageNum.toFloat() / totalPagesEstimate.coerceAtLeast(1))
                        onProgress(progress, "Scanning page $pageNum of $totalPagesEstimate")

                        // Gentle breather between pages to keep memory pressure & CPU low
                        if (paceDelayMs > 0L) {
                            delay(paceDelayMs)
                        }
                    }
                }

                // Fallback if /Type /Page /Contents references couldn't be resolved directly
                if (emittedPages == 0 && resumeFromPage == 0) {
                    val candidates = objects.values
                        .filter {
                            it.streamOffset != null &&
                                it.streamLen != null &&
                                it.streamLen in 8..MAX_FALLBACK_STREAM_COMPRESSED_BYTES &&
                                (it.flags and FLAG_IMAGE) == 0 &&
                                (it.flags and FLAG_OBJSTM) == 0 &&
                                (it.flags and FLAG_FONT_STREAM) == 0
                        }
                        .sortedBy { it.id }
                        .take(MAX_FALLBACK_STREAMS)

                    var pageIdx = 0
                    for (obj in candidates) {
                        coroutineContext.ensureActive()
                        val text = try {
                            val decoded = decodeStreamSafe(raf, obj, MAX_DECOMPRESSED_CONTENT_BYTES) ?: continue
                            if (!decoded.contains("BT")) continue
                            normalizeText(extractTextFromContentStream(decoded, cMap))
                        } catch (_: OutOfMemoryError) {
                            System.gc()
                            continue
                        } catch (_: Throwable) {
                            continue
                        }

                        if (text.isNotBlank()) {
                            pageIdx++
                            val ep = ExtractedPage(pageNumber = pageIdx, text = text)
                            onPageCheckpoint(ep, maxOf(totalPagesEstimate, pageIdx))
                            emittedPages++
                            if (firstPages.size < MAX_SAMPLE_PAGES_IN_MEMORY) {
                                firstPages.add(ep)
                            }
                            if (paceDelayMs > 0L) delay(paceDelayMs)
                        }
                    }
                    totalPagesEstimate = maxOf(totalPagesEstimate, pageIdx)
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: OutOfMemoryError) {
            System.gc()
            return if (emittedPages > 0) {
                ExtractionResult(
                    status = ExtractionStatus.COMPLETED,
                    pageCount = totalPagesEstimate,
                    pages = firstPages,
                    note = "Saved $emittedPages page(s) before reaching low memory. Retry to continue remaining pages."
                )
            } else {
                ExtractionResult(
                    status = ExtractionStatus.FAILED,
                    pageCount = totalPagesEstimate,
                    pages = emptyList(),
                    note = "Device memory was too low to parse this PDF. Close other apps and tap Retry."
                )
            }
        } catch (_: Throwable) {
            return if (emittedPages > 0) {
                ExtractionResult(
                    status = ExtractionStatus.COMPLETED,
                    pageCount = totalPagesEstimate,
                    pages = firstPages,
                    note = "Extracted $emittedPages page(s) (some sections could not be decoded locally)."
                )
            } else {
                ExtractionResult(
                    status = ExtractionStatus.FAILED,
                    pageCount = totalPagesEstimate,
                    pages = emptyList(),
                    note = "PDF structure could not be parsed locally. Original file remains safely stored."
                )
            }
        }

        return if (emittedPages > 0) {
            ExtractionResult(
                status = ExtractionStatus.COMPLETED,
                pageCount = totalPagesEstimate,
                pages = firstPages,
                note = "Extracted embedded text from $emittedPages page(s) of $totalPagesEstimate (low-memory streaming)."
            )
        } else {
            ExtractionResult(
                status = ExtractionStatus.NO_TEXT_FOUND,
                pageCount = totalPagesEstimate,
                pages = emptyList(),
                note = "No selectable text found. This appears to be a scanned or image-based PDF."
            )
        }
    }

    private fun extractCore(
        file: File,
        resumeFromPage: Int,
        onProgress: (Float, String) -> Unit,
        onPageEmit: (ExtractedPage, Int) -> Unit,
        checkCancel: () -> Unit,
        keepAllInMemory: Boolean,
        memoryPagesOut: MutableList<ExtractedPage>
    ): ExtractionResult {
        if (!file.exists()) {
            return ExtractionResult(
                status = ExtractionStatus.FAILED,
                pageCount = 0,
                pages = emptyList(),
                note = "Original PDF file could not be located in vault storage."
            )
        }
        val rendererPageCount = readPageCountWithRenderer(file)
        var emitted = 0
        var totalPagesEstimate = rendererPageCount.coerceAtLeast(1)

        return try {
            RandomAccessFile(file, "r").use { raf ->
                val fileLength = raf.length()
                if (fileLength < 8L) {
                    return ExtractionResult(
                        status = ExtractionStatus.FAILED,
                        pageCount = 0,
                        pages = emptyList(),
                        note = "Corrupt or empty PDF file. Original file remains safely stored."
                    )
                }

                val headerSize = minOf(4096L, fileLength).toInt()
                val headerBytes = ByteArray(headerSize)
                raf.seek(0L)
                raf.readFully(headerBytes)
                if (!String(headerBytes, Charsets.ISO_8859_1).contains("%PDF-")) {
                    return ExtractionResult(
                        status = ExtractionStatus.FAILED,
                        pageCount = 0,
                        pages = emptyList(),
                        note = "Corrupt or invalid PDF file header. Original file remains safely stored."
                    )
                }

                val tailSize = minOf(65_536L, fileLength).toInt()
                val tailBytes = ByteArray(tailSize)
                raf.seek(fileLength - tailSize)
                raf.readFully(tailBytes)
                if (ENCRYPT_REGEX.containsMatchIn(String(tailBytes, Charsets.ISO_8859_1))) {
                    return ExtractionResult(
                        status = ExtractionStatus.FAILED,
                        pageCount = rendererPageCount.coerceAtLeast(1),
                        pages = emptyList(),
                        note = "This PDF is password-protected or encrypted and cannot be extracted locally."
                    )
                }

                onProgress(0.15f, "Indexing PDF structure")
                val objects = indexObjectsStreaming(raf, fileLength) {}
                if (hasEncryptInDicts(raf, objects)) {
                    return ExtractionResult(
                        status = ExtractionStatus.FAILED,
                        pageCount = rendererPageCount.coerceAtLeast(1),
                        pages = emptyList(),
                        note = "This PDF is password-protected or encrypted and cannot be extracted locally."
                    )
                }

                val pageDicts = mutableListOf<InlinePageDict>()
                val toUnicodeRefs = HashSet<Int>()
                for (obj in objects.values) {
                    if ((obj.flags and FLAG_PAGE) != 0) {
                        val dict = readSliceAsLatin1(raf, obj.dictOffset, obj.dictLen.coerceAtMost(MAX_DICT_BYTES))
                        if (dict != null && !PAGES_TYPE_REGEX.containsMatchIn(dict)) {
                            pageDicts.add(InlinePageDict(obj.id, dict))
                        }
                    } else if ((obj.flags and FLAG_TOUNICODE_OWNER) != 0) {
                        val dict = readSliceAsLatin1(raf, obj.dictOffset, obj.dictLen.coerceAtMost(MAX_DICT_BYTES))
                        if (dict != null) {
                            for (m in TOUNICODE_REF_REGEX.findAll(dict)) {
                                m.groupValues[1].toIntOrNull()?.let(toUnicodeRefs::add)
                            }
                        }
                    }
                }
                pageDicts.sortBy { it.id }
                totalPagesEstimate = maxOf(rendererPageCount, pageDicts.size, 1)
                val cMap = buildCMapStreaming(raf, objects, toUnicodeRefs)

                if (pageDicts.isNotEmpty()) {
                    pageDicts.forEachIndexed { index, entry ->
                        checkCancel()
                        val pageNum = index + 1
                        if (pageNum <= resumeFromPage) return@forEachIndexed
                        val sb = StringBuilder()
                        for (refId in extractContentRefs(entry.dict).take(MAX_CONTENTS_REFS_PER_PAGE)) {
                            val streamObj = objects[refId] ?: continue
                            if ((streamObj.flags and FLAG_IMAGE) != 0) continue
                            val decoded = decodeStreamSafe(raf, streamObj, MAX_DECOMPRESSED_CONTENT_BYTES) ?: continue
                            val extracted = extractTextFromContentStream(decoded, cMap)
                            if (extracted.isNotBlank()) {
                                if (sb.isNotEmpty()) sb.append('\n')
                                sb.append(extracted)
                            }
                        }
                        val cleaned = normalizeText(sb.toString())
                        if (cleaned.isNotBlank()) {
                            val ep = ExtractedPage(pageNumber = pageNum, text = cleaned)
                            onPageEmit(ep, totalPagesEstimate)
                            if (!keepAllInMemory && memoryPagesOut.size < MAX_SAMPLE_PAGES_IN_MEMORY) {
                                memoryPagesOut.add(ep)
                            }
                            emitted++
                        }
                        onProgress(0.3f + 0.6f * pageNum / totalPagesEstimate, "Scanning page $pageNum of $totalPagesEstimate")
                    }
                }

                if (emitted == 0) {
                    val candidates = objects.values
                        .filter {
                            it.streamOffset != null &&
                                it.streamLen != null &&
                                it.streamLen in 8..MAX_FALLBACK_STREAM_COMPRESSED_BYTES &&
                                (it.flags and FLAG_IMAGE) == 0 &&
                                (it.flags and FLAG_OBJSTM) == 0
                        }
                        .sortedBy { it.id }
                        .take(MAX_FALLBACK_STREAMS)
                    var pageIdx = 0
                    for (obj in candidates) {
                        val decoded = decodeStreamSafe(raf, obj, MAX_DECOMPRESSED_CONTENT_BYTES) ?: continue
                        if (!decoded.contains("BT")) continue
                        val text = normalizeText(extractTextFromContentStream(decoded, cMap))
                        if (text.isNotBlank()) {
                            pageIdx++
                            val ep = ExtractedPage(pageNumber = pageIdx, text = text)
                            onPageEmit(ep, maxOf(totalPagesEstimate, pageIdx))
                            emitted++
                        }
                    }
                    totalPagesEstimate = maxOf(totalPagesEstimate, pageIdx)
                }
            }

            if (emitted > 0) {
                ExtractionResult(
                    status = ExtractionStatus.COMPLETED,
                    pageCount = totalPagesEstimate,
                    pages = memoryPagesOut,
                    note = "Extracted embedded text from $emitted of $totalPagesEstimate page(s)."
                )
            } else {
                ExtractionResult(
                    status = ExtractionStatus.NO_TEXT_FOUND,
                    pageCount = totalPagesEstimate,
                    pages = emptyList(),
                    note = "No selectable text found. This appears to be a scanned or image-based PDF."
                )
            }
        } catch (_: OutOfMemoryError) {
            System.gc()
            ExtractionResult(
                status = ExtractionStatus.FAILED,
                pageCount = totalPagesEstimate,
                pages = emptyList(),
                note = "Insufficient memory while reading this PDF."
            )
        } catch (_: Throwable) {
            ExtractionResult(
                status = ExtractionStatus.FAILED,
                pageCount = totalPagesEstimate,
                pages = emptyList(),
                note = "Unable to read PDF structure locally."
            )
        }
    }

    /**
     * Scans the PDF sequentially in 256 KB chunks without loading the whole file in memory.
     * Records compact offsets and classification flags per object.
     */
    private fun indexObjectsStreaming(
        raf: RandomAccessFile,
        fileLength: Long,
        onProgress: (Float) -> Unit
    ): LinkedHashMap<Int, ObjIndex> {
        val result = LinkedHashMap<Int, ObjIndex>()
        val chunkBuf = ByteArray(SCAN_CHUNK_BYTES)
        var filePos = 0L

        while (filePos < fileLength) {
            val remaining = fileLength - filePos
            val toRead = minOf(SCAN_CHUNK_BYTES.toLong(), remaining).toInt()
            raf.seek(filePos)
            raf.readFully(chunkBuf, 0, toRead)

            var scanIdx = 0
            while (scanIdx < toRead) {
                val objRel = findBytes(chunkBuf, OBJ_TOKEN, scanIdx, toRead)
                if (objRel < 0) break

                val headerEnd = objRel + OBJ_TOKEN.size
                // Ensure we have full boundary context unless we are at EOF
                if (headerEnd >= toRead && filePos + toRead < fileLength) break

                val parsedHeader = parseObjHeaderBefore(chunkBuf, objRel)
                if (parsedHeader != null) {
                    val objId = parsedHeader
                    val dictStartAbs = filePos + headerEnd
                    // Read a compact window (up to 32 KB) right after "obj" to classify dict & locate "stream" / "endobj"
                    val dictInfo = inspectObjectHeader(raf, fileLength, dictStartAbs)
                    if (dictInfo != null) {
                        val existing = result[objId]
                        if (existing == null || dictInfo.flags != 0 || dictInfo.streamOffset != null) {
                            result[objId] = ObjIndex(
                                id = objId,
                                dictOffset = dictStartAbs,
                                dictLen = dictInfo.dictLen,
                                streamOffset = dictInfo.streamOffset,
                                streamLen = dictInfo.streamLen,
                                flags = dictInfo.flags
                            )
                        }
                        // Fast-forward past binary stream payloads inside current chunk when possible
                        val jumpTargetAbs = when {
                            dictInfo.streamOffset != null && dictInfo.streamLen != null ->
                                dictInfo.streamOffset + dictInfo.streamLen + 9L
                            else -> dictStartAbs + dictInfo.dictLen
                        }
                        if (jumpTargetAbs > filePos + headerEnd && jumpTargetAbs < filePos + toRead) {
                            scanIdx = (jumpTargetAbs - filePos).toInt()
                            continue
                        }
                    }
                }
                scanIdx = headerEnd
            }

            onProgress((filePos.toFloat() / fileLength.coerceAtLeast(1L)).coerceIn(0f, 1f))
            if (filePos + toRead >= fileLength) break
            // Step forward with small overlap so headers spanning a chunk boundary aren't missed
            filePos += (toRead - SCAN_OVERLAP_BYTES).coerceAtLeast(1)
        }

        return result
    }

    private data class InspectedHeader(
        val dictLen: Int,
        val streamOffset: Long?,
        val streamLen: Int?,
        val flags: Int
    )

    private fun inspectObjectHeader(
        raf: RandomAccessFile,
        fileLength: Long,
        dictStartAbs: Long
    ): InspectedHeader? {
        if (dictStartAbs >= fileLength) return null
        val peekLen = minOf(MAX_DICT_BYTES.toLong(), fileLength - dictStartAbs).toInt()
        val peek = ByteArray(peekLen)
        val savedPos = raf.filePointer
        raf.seek(dictStartAbs)
        raf.readFully(peek)

        val endObjIdx = findBytes(peek, ENDOBJ_TOKEN, 0, peekLen)
        val streamIdx = findStreamKeyword(peek, 0, if (endObjIdx >= 0) endObjIdx else peekLen)

        val result = if (streamIdx >= 0) {
            val dictStr = String(peek, 0, streamIdx, Charsets.ISO_8859_1)
            val flags = classifyDictFlags(dictStr)
            var dataStart = streamIdx + STREAM_TOKEN.size
            if (dataStart < peekLen && peek[dataStart] == '\r'.code.toByte()) dataStart++
            if (dataStart < peekLen && peek[dataStart] == '\n'.code.toByte()) dataStart++
            val streamOffsetAbs = dictStartAbs + dataStart

            val declaredLen = parseDeclaredStreamLength(dictStr)
            val streamLen = if (declaredLen != null && declaredLen in 0..MAX_SINGLE_STREAM_READ_BYTES &&
                streamOffsetAbs + declaredLen <= fileLength
            ) {
                declaredLen
            } else {
                // Only scan forward for endstream on small non-image streams
                if ((flags and FLAG_IMAGE) != 0) {
                    null
                } else {
                    findEndStreamBounded(raf, fileLength, streamOffsetAbs, MAX_STREAM_SCAN_BYTES)
                }
            }

            InspectedHeader(
                dictLen = streamIdx,
                streamOffset = streamOffsetAbs,
                streamLen = streamLen,
                flags = flags
            )
        } else if (endObjIdx >= 0) {
            val dictStr = String(peek, 0, endObjIdx, Charsets.ISO_8859_1)
            InspectedHeader(
                dictLen = endObjIdx,
                streamOffset = null,
                streamLen = null,
                flags = classifyDictFlags(dictStr)
            )
        } else {
            val dictStr = String(peek, 0, peekLen, Charsets.ISO_8859_1)
            InspectedHeader(
                dictLen = peekLen,
                streamOffset = null,
                streamLen = null,
                flags = classifyDictFlags(dictStr)
            )
        }

        raf.seek(savedPos)
        return result
    }

    private fun classifyDictFlags(dict: String): Int {
        var flags = 0
        if (dict.contains("/Subtype /Image") ||
            dict.contains("/Subtype/Image") ||
            dict.contains("/DCTDecode") ||
            dict.contains("/JPXDecode") ||
            dict.contains("/JBIG2Decode") ||
            dict.contains("/CCITTFaxDecode")
        ) {
            flags = flags or FLAG_IMAGE
        }
        if (dict.contains("FlateDecode")) {
            flags = flags or FLAG_FLATE
        }
        if (PAGE_TYPE_REGEX.containsMatchIn(dict) && !PAGES_TYPE_REGEX.containsMatchIn(dict)) {
            flags = flags or FLAG_PAGE
        }
        if (dict.contains("/ObjStm")) {
            flags = flags or FLAG_OBJSTM
        }
        if (dict.contains("/ToUnicode")) {
            flags = flags or FLAG_TOUNICODE_OWNER
        }
        if (dict.contains("/FontFile")) {
            flags = flags or FLAG_FONT_STREAM
        }
        if (dict.contains("/Encrypt")) {
            flags = flags or FLAG_ENCRYPT
        }
        return flags
    }

    private fun parseDeclaredStreamLength(dict: String): Int? {
        val m = LENGTH_DIRECT_REGEX.find(dict) ?: return null
        return m.groupValues[1].toIntOrNull()
    }

    private fun findEndStreamBounded(
        raf: RandomAccessFile,
        fileLength: Long,
        streamStartAbs: Long,
        maxScanBytes: Int
    ): Int? {
        val scanLimit = minOf(maxScanBytes.toLong(), fileLength - streamStartAbs).toInt()
        if (scanLimit <= 0) return null
        val buf = ByteArray(scanLimit)
        raf.seek(streamStartAbs)
        raf.readFully(buf)
        val idx = findBytes(buf, ENDSTREAM_TOKEN, 0, scanLimit)
        if (idx < 0) return null
        var trimmed = idx
        if (trimmed > 0 && buf[trimmed - 1] == '\n'.code.toByte()) trimmed--
        if (trimmed > 0 && buf[trimmed - 1] == '\r'.code.toByte()) trimmed--
        return trimmed.coerceAtLeast(0)
    }

    private fun parseObjHeaderBefore(buf: ByteArray, objTokenStart: Int): Int? {
        // Expect "<id> <gen> obj" with whitespace around id/gen/obj
        if (objTokenStart < 4) return null
        var i = objTokenStart - 1
        // Skip whitespace before "obj"
        if (buf[i] != ' '.code.toByte() && buf[i] != '\n'.code.toByte() &&
            buf[i] != '\r'.code.toByte() && buf[i] != '\t'.code.toByte()
        ) return null
        while (i >= 0 && isAsciiWs(buf[i])) i--
        // Skip generation digits
        val genEnd = i
        while (i >= 0 && buf[i] in '0'.code.toByte()..'9'.code.toByte()) i--
        if (i == genEnd) return null
        // Skip whitespace between id and gen
        if (i < 0 || !isAsciiWs(buf[i])) return null
        while (i >= 0 && isAsciiWs(buf[i])) i--
        // Read object id digits
        val idEnd = i
        while (i >= 0 && buf[i] in '0'.code.toByte()..'9'.code.toByte()) i--
        if (i == idEnd) return null
        // Ensure boundary before id (start of buffer or delimiter/whitespace)
        if (i >= 0 && buf[i] in '0'.code.toByte()..'9'.code.toByte()) return null
        val idStr = String(buf, i + 1, idEnd - i, Charsets.ISO_8859_1)
        return idStr.toIntOrNull()?.takeIf { it > 0 }
    }

    private fun hasEncryptInDicts(raf: RandomAccessFile, objects: Map<Int, ObjIndex>): Boolean {
        for (obj in objects.values) {
            if ((obj.flags and FLAG_ENCRYPT) != 0) {
                val dict = readSliceAsLatin1(raf, obj.dictOffset, obj.dictLen.coerceAtMost(2048)) ?: continue
                if (ENCRYPT_REGEX.containsMatchIn(dict)) return true
            }
        }
        return false
    }

    private fun parseObjStmObjects(raf: RandomAccessFile, stm: ObjIndex): List<InlinePageDict> {
        val dict = readSliceAsLatin1(raf, stm.dictOffset, stm.dictLen.coerceAtMost(2048)) ?: return emptyList()
        val firstOffset = OBJSTM_FIRST_REGEX.find(dict)?.groupValues?.get(1)?.toIntOrNull() ?: return emptyList()
        val decoded = decodeStreamSafe(raf, stm, MAX_OBJSTM_DECOMPRESSED_BYTES) ?: return emptyList()
        if (firstOffset !in 1 until decoded.length) return emptyList()

        val headerTokens = decoded.substring(0, firstOffset).trim().split(Regex("\\s+"))
        val pairs = mutableListOf<Pair<Int, Int>>()
        var k = 0
        while (k + 1 < headerTokens.size) {
            val objId = headerTokens[k].toIntOrNull()
            val relOff = headerTokens[k + 1].toIntOrNull()
            if (objId != null && relOff != null && relOff >= 0) {
                pairs.add(objId to (firstOffset + relOff))
            }
            k += 2
        }
        if (pairs.isEmpty()) return emptyList()

        val out = mutableListOf<InlinePageDict>()
        pairs.forEachIndexed { idx, (id, start) ->
            val end = if (idx + 1 < pairs.size) {
                pairs[idx + 1].second.coerceIn(start, decoded.length)
            } else {
                decoded.length
            }
            if (start in 0 until end && end - start <= MAX_DICT_BYTES) {
                val body = decoded.substring(start, end)
                if (body.contains("/Page") || body.contains("/ToUnicode")) {
                    out.add(InlinePageDict(id, body))
                }
            }
        }
        return out
    }

    private fun buildCMapStreaming(
        raf: RandomAccessFile,
        objects: Map<Int, ObjIndex>,
        explicitRefs: Set<Int>
    ): Map<String, String> {
        val map = HashMap<String, String>()
        val candidates = if (explicitRefs.isNotEmpty()) {
            explicitRefs.mapNotNull { objects[it] }
        } else {
            objects.values.filter {
                it.streamOffset != null &&
                    it.streamLen != null &&
                    it.streamLen in 8..MAX_CMAP_COMPRESSED_BYTES &&
                    (it.flags and FLAG_IMAGE) == 0 &&
                    (it.flags and FLAG_OBJSTM) == 0 &&
                    (it.flags and FLAG_FONT_STREAM) == 0
            }.take(MAX_CMAP_SCAN_CANDIDATES)
        }

        for (obj in candidates) {
            if (map.size >= MAX_CMAP_ENTRIES) break
            if ((obj.flags and FLAG_IMAGE) != 0) continue
            if ((obj.streamLen ?: 0) > MAX_CMAP_COMPRESSED_BYTES) continue
            val decoded = try {
                decodeStreamSafe(raf, obj, MAX_CMAP_DECOMPRESSED_BYTES) ?: continue
            } catch (_: OutOfMemoryError) {
                System.gc()
                continue
            }
            if (!decoded.contains("beginbfchar") && !decoded.contains("beginbfrange")) continue

            for (match in BFCHAR_REGEX.findAll(decoded)) {
                if (map.size >= MAX_CMAP_ENTRIES) break
                val srcHex = match.groupValues[1].uppercase()
                val dst = decodeHexToUnicode(match.groupValues[2])
                if (dst.isNotEmpty()) map[srcHex] = dst
            }
            for (match in BFRANGE_REGEX.findAll(decoded)) {
                if (map.size >= MAX_CMAP_ENTRIES) break
                val startHex = match.groupValues[1].uppercase()
                val endHex = match.groupValues[2].uppercase()
                val targetHex = match.groupValues[3].uppercase()
                val startVal = startHex.toIntOrNull(16) ?: continue
                val endVal = endHex.toIntOrNull(16) ?: continue
                val targetStart = targetHex.toIntOrNull(16) ?: continue
                if (endVal < startVal || endVal - startVal > 512) continue
                val hexLen = startHex.length
                for (code in startVal..endVal) {
                    if (map.size >= MAX_CMAP_ENTRIES) break
                    val key = code.toString(16).uppercase().padStart(hexLen, '0')
                    val unicodeVal = targetStart + (code - startVal)
                    map[key] = String(Character.toChars(unicodeVal))
                }
            }
        }
        return map
    }

    private fun readSliceAsLatin1(raf: RandomAccessFile, offset: Long, len: Int): String? {
        if (len <= 0 || offset < 0) return null
        return runCatching {
            val fileLen = raf.length()
            if (offset >= fileLen) return null
            val safeLen = minOf(len.toLong(), fileLen - offset).toInt()
            val buf = ByteArray(safeLen)
            raf.seek(offset)
            raf.readFully(buf)
            String(buf, Charsets.ISO_8859_1)
        }.getOrNull()
    }

    private fun decodeStreamSafe(
        raf: RandomAccessFile,
        obj: ObjIndex,
        maxDecompressedBytes: Int
    ): String? {
        val offset = obj.streamOffset ?: return null
        val len = obj.streamLen ?: return null
        if (len <= 0 || len > MAX_SINGLE_STREAM_READ_BYTES) return null

        val rawSlice = ByteArray(len)
        val ok = runCatching {
            if (offset + len > raf.length()) return null
            raf.seek(offset)
            raf.readFully(rawSlice)
            true
        }.getOrDefault(false)
        if (!ok) return null

        val decodedBytes = if ((obj.flags and FLAG_FLATE) != 0) {
            inflateZlib(rawSlice, maxDecompressedBytes) ?: return null
        } else {
            if (rawSlice.size > maxDecompressedBytes) rawSlice.copyOf(maxDecompressedBytes) else rawSlice
        }
        return String(decodedBytes, Charsets.ISO_8859_1)
    }

    private fun inflateZlib(input: ByteArray, maxDecompressedBytes: Int): ByteArray? {
        val inflater = Inflater()
        return try {
            inflater.setInput(input)
            val initialCap = (input.size * 2).coerceIn(1024, 64 * 1024)
            val out = ByteArrayOutputStream(initialCap)
            val buf = ByteArray(8192)
            var total = 0
            while (!inflater.finished() && total < maxDecompressedBytes) {
                val count = inflater.inflate(buf)
                if (count == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                }
                val allowed = minOf(count, maxDecompressedBytes - total)
                out.write(buf, 0, allowed)
                total += allowed
            }
            out.toByteArray()
        } catch (_: OutOfMemoryError) {
            System.gc()
            null
        } catch (_: Throwable) {
            null
        } finally {
            inflater.end()
        }
    }

    private fun findStreamKeyword(buf: ByteArray, start: Int, endExclusive: Int): Int {
        var idx = start
        while (idx < endExclusive) {
            val found = findBytes(buf, STREAM_TOKEN, idx, endExclusive)
            if (found < 0) return -1
            val beforeOk = found == 0 || !buf[found - 1].toInt().toChar().isLetterOrDigit()
            val afterIdx = found + STREAM_TOKEN.size
            val afterOk = afterIdx < buf.size && (buf[afterIdx] == '\n'.code.toByte() || buf[afterIdx] == '\r'.code.toByte())
            if (beforeOk && afterOk) return found
            idx = found + 1
        }
        return -1
    }

    private fun findBytes(haystack: ByteArray, needle: ByteArray, start: Int, endExclusive: Int): Int {
        val limit = endExclusive - needle.size
        var i = start
        while (i <= limit) {
            if (haystack[i] == needle[0]) {
                var match = true
                for (j in 1 until needle.size) {
                    if (haystack[i + j] != needle[j]) {
                        match = false
                        break
                    }
                }
                if (match) return i
            }
            i++
        }
        return -1
    }

    private fun isAsciiWs(b: Byte): Boolean =
        b == ' '.code.toByte() || b == '\n'.code.toByte() || b == '\r'.code.toByte() || b == '\t'.code.toByte()

    private fun extractContentRefs(pageDict: String): List<Int> {
        val refs = mutableListOf<Int>()
        val arrayMatch = CONTENTS_ARRAY_REGEX.find(pageDict)
        if (arrayMatch != null) {
            for (refMatch in REF_REGEX.findAll(arrayMatch.groupValues[1])) {
                refMatch.groupValues[1].toIntOrNull()?.let(refs::add)
            }
            return refs
        }
        val singleMatch = CONTENTS_SINGLE_REGEX.find(pageDict)
        if (singleMatch != null) {
            singleMatch.groupValues[1].toIntOrNull()?.let(refs::add)
        }
        return refs
    }

    private fun extractTextFromContentStream(stream: String, cMap: Map<String, String>): String {
        val sb = StringBuilder()
        var cursor = 0
        while (cursor < stream.length) {
            val bt = stream.indexOf("BT", cursor)
            if (bt < 0) break
            val et = stream.indexOf("ET", bt + 2)
            if (et < 0) break
            val block = stream.substring(bt + 2, et)
            parseTextBlock(block, cMap, sb)
            sb.append('\n')
            cursor = et + 2
        }
        return sb.toString()
    }

    private fun parseTextBlock(block: String, cMap: Map<String, String>, out: StringBuilder) {
        var i = 0
        while (i < block.length) {
            val ch = block[i]
            when {
                ch == '(' -> {
                    val (literal, nextIdx) = readLiteralString(block, i)
                    val opLookahead = skipWhitespace(block, nextIdx)
                    if (block.startsWith("Tj", opLookahead) ||
                        block.startsWith("'", opLookahead) ||
                        block.startsWith("\"", opLookahead)
                    ) {
                        out.append(literal)
                        if (block.startsWith("'", opLookahead)) out.append('\n')
                    }
                    i = nextIdx
                }

                ch == '<' && i + 1 < block.length && block[i + 1] != '<' -> {
                    val end = block.indexOf('>', i + 1)
                    if (end < 0) break
                    val hex = block.substring(i + 1, end)
                    val opLookahead = skipWhitespace(block, end + 1)
                    if (block.startsWith("Tj", opLookahead) || block.startsWith("'", opLookahead)) {
                        out.append(decodeHexString(hex, cMap))
                        if (block.startsWith("'", opLookahead)) out.append('\n')
                    }
                    i = end + 1
                }

                ch == '[' -> {
                    val (arrayText, nextIdx) = readTextArray(block, i, cMap)
                    val opLookahead = skipWhitespace(block, nextIdx)
                    if (block.startsWith("TJ", opLookahead)) {
                        out.append(arrayText)
                    }
                    i = nextIdx
                }

                ch == 'T' && i + 1 < block.length && (block[i + 1] == 'd' || block[i + 1] == 'D' || block[i + 1] == '*') -> {
                    if (out.isNotEmpty() && out.last() != '\n' && out.last() != ' ') {
                        out.append('\n')
                    }
                    i += 2
                }

                else -> i++
            }
        }
    }

    private fun readTextArray(block: String, startIdx: Int, cMap: Map<String, String>): Pair<String, Int> {
        val sb = StringBuilder()
        var i = startIdx + 1
        while (i < block.length && block[i] != ']') {
            when {
                block[i] == '(' -> {
                    val (s, next) = readLiteralString(block, i)
                    sb.append(s)
                    i = next
                }

                block[i] == '<' -> {
                    val end = block.indexOf('>', i + 1)
                    if (end < 0) return sb.toString() to block.length
                    sb.append(decodeHexString(block.substring(i + 1, end), cMap))
                    i = end + 1
                }

                block[i] == '-' || block[i].isDigit() -> {
                    val numStart = i
                    if (block[i] == '-') i++
                    while (i < block.length && (block[i].isDigit() || block[i] == '.')) i++
                    val num = block.substring(numStart, i).toFloatOrNull() ?: 0f
                    if (num <= -180f && sb.isNotEmpty() && sb.last() != ' ') {
                        sb.append(' ')
                    }
                }

                else -> i++
            }
        }
        return sb.toString() to (i + 1).coerceAtMost(block.length)
    }

    private fun readLiteralString(block: String, startIdx: Int): Pair<String, Int> {
        val sb = StringBuilder()
        var i = startIdx + 1
        var depth = 1
        while (i < block.length && depth > 0) {
            val c = block[i]
            if (c == '\\' && i + 1 < block.length) {
                val next = block[i + 1]
                when (next) {
                    'n' -> { sb.append('\n'); i += 2 }
                    'r' -> { sb.append('\r'); i += 2 }
                    't' -> { sb.append('\t'); i += 2 }
                    'b' -> { sb.append('\b'); i += 2 }
                    'f' -> { sb.append(' '); i += 2 }
                    '\\', '(', ')' -> { sb.append(next); i += 2 }
                    '\r' -> {
                        i += if (i + 2 < block.length && block[i + 2] == '\n') 3 else 2
                    }
                    '\n' -> i += 2
                    in '0'..'7' -> {
                        var octEnd = i + 2
                        while (octEnd < block.length && octEnd < i + 4 && block[octEnd] in '0'..'7') {
                            octEnd++
                        }
                        val code = block.substring(i + 1, octEnd).toIntOrNull(8) ?: 32
                        sb.append(code.toChar())
                        i = octEnd
                    }
                    else -> { sb.append(next); i += 2 }
                }
            } else if (c == '(') {
                depth++
                sb.append(c)
                i++
            } else if (c == ')') {
                depth--
                if (depth > 0) sb.append(c)
                i++
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString() to i
    }

    private fun decodeHexString(rawHex: String, cMap: Map<String, String>): String {
        val clean = rawHex.replace(Regex("\\s+"), "").uppercase()
        if (clean.isEmpty()) return ""
        val padded = if (clean.length % 2 == 1) "${clean}0" else clean

        if (cMap.isNotEmpty() && padded.length % 4 == 0) {
            val mapped = StringBuilder()
            var allOrMostlyMapped = 0
            val count = padded.length / 4
            for (j in 0 until padded.length step 4) {
                val chunk = padded.substring(j, j + 4)
                val replacement = cMap[chunk]
                if (replacement != null) {
                    mapped.append(replacement)
                    allOrMostlyMapped++
                }
            }
            if (allOrMostlyMapped > 0 && allOrMostlyMapped >= count / 2) {
                return mapped.toString()
            }
        }

        return decodeHexToUnicode(padded)
    }

    private fun decodeHexToUnicode(rawHex: String): String {
        val clean = rawHex.replace(Regex("\\s+"), "")
        if (clean.isEmpty()) return ""
        val padded = if (clean.length % 2 == 1) "${clean}0" else clean
        val bytes = ByteArray(padded.length / 2) { idx ->
            padded.substring(idx * 2, idx * 2 + 2).toIntOrNull(16)?.toByte() ?: 0
        }
        return if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            String(bytes, 2, bytes.size - 2, Charset.forName("UTF-16BE"))
        } else if (bytes.size >= 2 && bytes.size % 2 == 0 && bytes[0] == 0.toByte()) {
            String(bytes, Charset.forName("UTF-16BE"))
        } else {
            String(bytes, Charsets.ISO_8859_1)
        }
    }

    private fun skipWhitespace(s: String, start: Int): Int {
        var i = start
        while (i < s.length && s[i].isWhitespace()) i++
        return i
    }

    private fun normalizeText(raw: String): String {
        return raw
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace(Regex("""[ \t]+"""), " ")
            .replace(Regex("""\n{3,}"""), "\n\n")
            .lines()
            .joinToString("\n") { it.trim() }
            .trim()
    }

    companion object {
        private const val DEFAULT_PAGE_PACE_MS = 25L
        private const val SCAN_CHUNK_BYTES = 256 * 1024
        private const val SCAN_OVERLAP_BYTES = 256
        private const val MAX_DICT_BYTES = 16 * 1024
        private const val MAX_SINGLE_STREAM_READ_BYTES = 2 * 1024 * 1024
        private const val MAX_STREAM_SCAN_BYTES = 1024 * 1024
        private const val MAX_DECOMPRESSED_CONTENT_BYTES = 2 * 1024 * 1024
        private const val MAX_CMAP_COMPRESSED_BYTES = 96 * 1024
        private const val MAX_CMAP_DECOMPRESSED_BYTES = 512 * 1024
        private const val MAX_CMAP_SCAN_CANDIDATES = 80
        private const val MAX_CMAP_ENTRIES = 8_000
        private const val MAX_OBJSTM_COMPRESSED_BYTES = 512 * 1024
        private const val MAX_OBJSTM_DECOMPRESSED_BYTES = 1024 * 1024
        private const val MAX_OBJSTM_COUNT = 60
        private const val MAX_FALLBACK_STREAM_COMPRESSED_BYTES = 512 * 1024
        private const val MAX_FALLBACK_STREAMS = 300
        private const val MAX_CONTENTS_REFS_PER_PAGE = 24
        private const val MAX_SAMPLE_PAGES_IN_MEMORY = 5

        private const val FLAG_IMAGE = 1 shl 0
        private const val FLAG_FLATE = 1 shl 1
        private const val FLAG_PAGE = 1 shl 2
        private const val FLAG_OBJSTM = 1 shl 3
        private const val FLAG_TOUNICODE_OWNER = 1 shl 4
        private const val FLAG_FONT_STREAM = 1 shl 5
        private const val FLAG_ENCRYPT = 1 shl 6

        private val OBJ_TOKEN = "obj".toByteArray(Charsets.ISO_8859_1)
        private val ENDOBJ_TOKEN = "endobj".toByteArray(Charsets.ISO_8859_1)
        private val STREAM_TOKEN = "stream".toByteArray(Charsets.ISO_8859_1)
        private val ENDSTREAM_TOKEN = "endstream".toByteArray(Charsets.ISO_8859_1)

        private val PAGE_TYPE_REGEX = Regex("""/Type\s*/Page\b""")
        private val PAGES_TYPE_REGEX = Regex("""/Type\s*/Pages\b""")
        private val CONTENTS_ARRAY_REGEX = Regex("""/Contents\s*\[([^\]]+)]""")
        private val CONTENTS_SINGLE_REGEX = Regex("""/Contents\s+(\d+)\s+\d+\s+R""")
        private val REF_REGEX = Regex("""(\d+)\s+\d+\s+R""")
        private val TOUNICODE_REF_REGEX = Regex("""/ToUnicode\s+(\d+)\s+\d+\s+R""")
        private val LENGTH_DIRECT_REGEX = Regex("""/Length\s+(\d+)(?!\s+\d+\s+R)""")
        private val OBJSTM_FIRST_REGEX = Regex("""/First\s+(\d+)""")
        private val BFCHAR_REGEX = Regex("""<([0-9A-Fa-f]+)>\s*<([0-9A-Fa-f]+)>""")
        private val BFRANGE_REGEX = Regex("""<([0-9A-Fa-f]+)>\s*<([0-9A-Fa-f]+)>\s*<([0-9A-Fa-f]+)>""")
        private val ENCRYPT_REGEX = Regex("""/Encrypt\s+\d+\s+\d+\s+R|/Encrypt\s*<<""")
    }
}
