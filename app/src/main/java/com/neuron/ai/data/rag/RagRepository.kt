package com.neuron.ai.data.rag

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.log.Logger
import com.neuron.ai.core.rag.RagDocument
import com.neuron.ai.core.rag.RagScorer
import com.neuron.ai.core.rag.RagSearchHit
import com.neuron.ai.core.rag.RagSourceType
import com.neuron.ai.data.db.ConversationDao
import com.neuron.ai.data.db.RagChunkEntity
import com.neuron.ai.data.db.RagDao
import com.neuron.ai.data.db.RagDocumentEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * Offline Knowledge Base & Chat History RAG engine. Indexes PDFs, Markdown, text,
 * and source files into Room chunks and runs BM25 + phrase-boost search across
 * both indexed documents and past conversations.
 */
class RagRepository(
    private val ragDao: RagDao,
    private val conversationDao: ConversationDao,
    private val dispatchers: DispatcherProvider,
    private val logger: Logger? = null,
    private val textExtractor: (File) -> String = { PdfTextExtractor.extractText(it) }
) {

    val documents: Flow<List<RagDocument>> = ragDao.observeDocuments().map { list ->
        list.map { it.toDomain() }
    }

    suspend fun listDocuments(): List<RagDocument> = withContext(dispatchers.io) {
        ragDao.getAllDocuments().map { it.toDomain() }
    }

    suspend fun indexText(
        title: String,
        text: String,
        sourcePath: String = title,
        sourceType: String = "document",
        mimeType: String = "text/plain"
    ): RagDocument = withContext(dispatchers.io) {
        val cleanText = text.trim()
        require(cleanText.isNotBlank()) { "Document '$title' contains no extractable text." }

        val existing = ragDao.getAllDocuments().firstOrNull { it.sourcePath == sourcePath }
        val docId = existing?.id ?: ("doc-" + UUID.randomUUID().toString().take(8))
        val chunks = RagScorer.chunkText(cleanText)
        val docEntity = RagDocumentEntity(
            id = docId,
            title = title.trim().ifBlank { "Untitled document" },
            sourcePath = sourcePath,
            sourceType = sourceType,
            mimeType = mimeType,
            chunkCount = chunks.size,
            charCount = cleanText.length,
            createdAtEpochMs = System.currentTimeMillis()
        )
        val chunkEntities = chunks.mapIndexed { idx, slice ->
            RagChunkEntity(
                id = "${docId}_c$idx",
                documentId = docId,
                chunkIndex = idx,
                title = docEntity.title,
                content = slice
            )
        }
        ragDao.replaceDocumentAndChunks(docEntity, chunkEntities)
        logger?.d("RAG", "Indexed '${docEntity.title}': ${chunks.size} chunks (${cleanText.length} chars)")
        docEntity.toDomain()
    }

    suspend fun indexFile(
        file: File,
        titleOverride: String? = null,
        sourcePathOverride: String? = null
    ): RagDocument = withContext(dispatchers.io) {
        require(file.exists() && file.isFile) { "File not found: ${file.absolutePath}" }
        val ext = file.extension.lowercase()
        var extracted = when (ext) {
            in setOf("png", "jpg", "jpeg", "webp", "bmp") -> {
                OcrTextExtractor.recognizeImageFile(file, dispatchers, logger)
            }
            else -> textExtractor(file).trim()
        }
        // Fallback: if a PDF is image-scanned with little/no embedded text, run offline ML Kit OCR!
        if (ext == "pdf" && extracted.length < 40) {
            val ocrText = OcrTextExtractor.recognizePdfBitmaps(file, dispatchers, logger)
            if (ocrText.length > extracted.length) {
                extracted = ocrText
            }
        }
        require(extracted.isNotBlank()) {
            "Could not extract readable text from '${file.name}' (even after offline OCR)."
        }
        val title = titleOverride?.trim()?.takeIf { it.isNotBlank() } ?: file.name
        val mime = when (ext) {
            "pdf" -> "application/pdf"
            in setOf("png", "jpg", "jpeg", "webp", "bmp") -> "image/$ext"
            else -> "text/plain"
        }
        indexText(
            title = title,
            text = extracted,
            sourcePath = sourcePathOverride ?: file.absolutePath,
            sourceType = when (ext) {
                "pdf" -> "pdf"
                in setOf("png", "jpg", "jpeg", "webp", "bmp") -> "image_ocr"
                else -> "document"
            },
            mimeType = mime
        )
    }

    suspend fun indexUri(context: Context, uri: Uri): Result<RagDocument> = withContext(dispatchers.io) {
        runCatching {
            val name = context.contentResolver.query(
                uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "imported_document"

            val ext = name.substringAfterLast('.', "").lowercase()
            val tmpFile = File.createTempFile("rag_import_", if (ext.isNotBlank()) ".$ext" else ".txt", context.cacheDir)
            try {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    tmpFile.outputStream().use { out -> input.copyTo(out) }
                } ?: error("Unable to open selected document.")
                indexFile(tmpFile, titleOverride = name, sourcePathOverride = uri.toString())
            } finally {
                runCatching { tmpFile.delete() }
            }
        }
    }

    suspend fun removeDocument(idOrTitle: String): Boolean = withContext(dispatchers.io) {
        val docs = ragDao.getAllDocuments()
        val match = docs.firstOrNull { it.id == idOrTitle }
            ?: docs.firstOrNull { it.title.equals(idOrTitle.trim(), ignoreCase = true) }
            ?: return@withContext false
        ragDao.removeDocumentAndChunks(match.id)
        true
    }

    suspend fun search(
        query: String,
        scope: String = "all",
        limit: Int = 6
    ): List<RagSearchHit> = withContext(dispatchers.io) {
        val cleanQuery = query.trim()
        if (cleanQuery.isBlank()) return@withContext emptyList()

        val candidates = mutableListOf<RagScorer.Candidate>()
        val scopeLower = scope.lowercase()

        if (scopeLower == "all" || scopeLower == "docs" || scopeLower == "documents") {
            val chunks = ragDao.getAllChunks()
            chunks.forEach { chunk ->
                candidates += RagScorer.Candidate(
                    sourceType = RagSourceType.DOCUMENT,
                    title = chunk.title,
                    text = chunk.content,
                    location = "Section ${chunk.chunkIndex + 1}"
                )
            }
        }

        if (scopeLower == "all" || scopeLower == "chats" || scopeLower == "history") {
            val msgs = conversationDao.recentSearchableMessages(limit = 400)
            val convTitles = mutableMapOf<String, String>()
            msgs.forEach { msg ->
                val text = msg.content.trim()
                if (text.length < 15) return@forEach
                val convTitle = convTitles.getOrPut(msg.conversationId) {
                    conversationDao.getConversation(msg.conversationId)?.title ?: "Past chat"
                }
                val speaker = if (msg.role == "USER") "User" else "Assistant"
                candidates += RagScorer.Candidate(
                    sourceType = RagSourceType.CHAT,
                    title = convTitle,
                    text = text.take(1_600),
                    location = "$speaker message",
                    conversationId = msg.conversationId
                )
            }
        }

        RagScorer.scoreDocuments(cleanQuery, candidates, limit = limit)
    }

    private fun RagDocumentEntity.toDomain(): RagDocument = RagDocument(
        id = id,
        title = title,
        sourcePath = sourcePath,
        sourceType = sourceType,
        mimeType = mimeType,
        chunkCount = chunkCount,
        charCount = charCount,
        createdAtEpochMs = createdAtEpochMs
    )
}
