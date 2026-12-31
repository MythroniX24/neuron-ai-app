package com.neuron.ai.data.tool

import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.core.rag.RagSourceType
import com.neuron.ai.data.rag.RagRepository
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.io.File

/**
 * Offline RAG tools allowing the agent to index PDFs/files and search across
 * indexed documents and full conversation history.
 */
object RagTools {

    private val json = Json { ignoreUnknownKeys = true }

    fun all(
        rag: RagRepository,
        deviceRootProvider: () -> File?,
        dispatchers: com.neuron.ai.core.coroutines.DispatcherProvider? = null,
        spilloverStore: com.neuron.ai.context.compression.SpilloverResultStore? = null
    ): List<Tool> = listOf(
        SearchKnowledge(rag, spilloverStore),
        IndexFile(rag, deviceRootProvider),
        OcrImage(deviceRootProvider, dispatchers),
        ListDocs(rag),
        RemoveDoc(rag)
    )

    private fun str(obj: JsonObject, key: String): String? =
        (obj[key] as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotBlank() }

    private fun resolveInsideStorageRoot(raw: String, root: File?): File? {
        val base = root ?: return null
        val canonicalRoot = runCatching { base.canonicalFile }.getOrNull() ?: return null
        val rootPath = canonicalRoot.toPath()
        val rawFile = File(raw)
        val candidate = if (rawFile.isAbsolute) rawFile else File(canonicalRoot, raw.trimStart('/'))
        val canonicalCandidate = runCatching { candidate.canonicalFile }.getOrNull() ?: return null
        val candidatePath = canonicalCandidate.toPath()
        if (!candidatePath.startsWith(rootPath) || candidatePath == rootPath) return null
        return canonicalCandidate.takeIf { it.exists() && it.isFile }
    }

    class SearchKnowledge(
        private val rag: RagRepository,
        private val spilloverStore: com.neuron.ai.context.compression.SpilloverResultStore? = null
    ) : Tool {
        override val id = "rag.search"
        override val title = "Searching knowledge"
        override val description =
            "Searches indexed PDFs/documents and past chat conversation history offline using BM25 + phrase matching."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson =
            """{"type":"object","properties":{"query":{"type":"string","description":"Search query or keywords"},"scope":{"type":"string","enum":["all","docs","chats"],"description":"Search indexed docs, past chats, or both"},"limit":{"type":"integer","description":"Max snippets to return (default 6)"},"maxSnippetChars":{"type":"integer","description":"Max characters per snippet before spilling to neuron://cache (default 500, max 3000)"}},"required":["query"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                ?: return ToolResult.Failure("Invalid arguments.")
            val query = str(obj, "query") ?: return ToolResult.Failure("Missing query.")
            val scope = str(obj, "scope") ?: "all"
            val limit = (obj["limit"] as? JsonPrimitive)?.content?.toIntOrNull()?.coerceIn(1, 12) ?: 6
            val maxSnippetChars = (obj["maxSnippetChars"] as? JsonPrimitive)?.content?.toIntOrNull()
                ?.coerceIn(120, 3_000) ?: 500

            val hits = rag.search(query = query, scope = scope, limit = limit)
            if (hits.isEmpty()) {
                return ToolResult.Success("No matching knowledge or past chat results found for \"$query\".")
            }
            val fullFormatted = hits.mapIndexed { idx, hit ->
                val kindLabel = if (hit.sourceType == RagSourceType.DOCUMENT) "Document" else "Past Chat"
                "${idx + 1}. [$kindLabel] ${hit.title} (${hit.location})\n${hit.snippet}"
            }.joinToString("\n\n---\n\n")

            val anySnippetClipped = hits.any { it.snippet.length > maxSnippetChars }
            val maxTotalChars = 2_400
            if (!anySnippetClipped && fullFormatted.length <= maxTotalChars) {
                return ToolResult.Success(fullFormatted)
            }
            val clippedFormatted = hits.mapIndexed { idx, hit ->
                val kindLabel = if (hit.sourceType == RagSourceType.DOCUMENT) "Document" else "Past Chat"
                val snip = if (hit.snippet.length > maxSnippetChars) hit.snippet.take(maxSnippetChars) + "…" else hit.snippet
                "${idx + 1}. [$kindLabel] ${hit.title} (${hit.location})\n$snip"
            }.joinToString("\n\n---\n\n").take(maxTotalChars)
            val cacheUri = spilloverStore?.put(
                conversationId = "rag",
                callId = "rag-${query.hashCode().toUInt()}-${hits.size}",
                toolName = id,
                rawOutput = fullFormatted
            )
            val suffix = if (cacheUri != null) {
                "\n\n(truncated at ${clippedFormatted.length}/${fullFormatted.length} chars — full output cached at: $cacheUri; read with fs.readfile)"
            } else {
                "\n\n(truncated at ${clippedFormatted.length}/${fullFormatted.length} chars — increase maxSnippetChars up to 3000 to view more)"
            }
            return ToolResult.Success(clippedFormatted + suffix)
        }
    }

    class IndexFile(
        private val rag: RagRepository,
        private val deviceRootProvider: () -> File?
    ) : Tool {
        override val id = "rag.index_file"
        override val title = "Indexing document"
        override val description =
            "Extracts text from a PDF, Markdown, or text file on device storage and indexes it for offline RAG search."
        override val requiredCapabilities = setOf(Capability.FILESYSTEM_READ)
        override val riskLevel = RiskLevel.SAFE
        override val timeoutMs = 45_000L
        override val parametersSchemaJson =
            """{"type":"object","properties":{"path":{"type":"string","description":"Absolute path or path relative to storage root"},"title":{"type":"string","description":"Optional friendly title"}},"required":["path"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                ?: return ToolResult.Failure("Invalid arguments.")
            val rawPath = str(obj, "path") ?: return ToolResult.Failure("Missing file path.")
            val title = str(obj, "title")

            val file = resolvePath(rawPath)
                ?: return ToolResult.Failure("File not found: $rawPath")
            return runCatching {
                val indexed = rag.indexFile(file, titleOverride = title)
                ToolResult.Success(
                    "Indexed '${indexed.title}' (${indexed.chunkCount} searchable sections, ${indexed.charCount} characters)."
                )
            }.getOrElse { err ->
                ToolResult.Failure(err.message ?: "Failed to index file.")
            }
        }

        private fun resolvePath(raw: String): File? =
            resolveInsideStorageRoot(raw, deviceRootProvider())
    }

    class ListDocs(private val rag: RagRepository) : Tool {
        override val id = "rag.list_docs"
        override val title = "Listing knowledge base"
        override val description = "Lists all documents and PDFs currently indexed in the offline knowledge base."
        override val requiredCapabilities = emptySet<Capability>()
        override val parametersSchemaJson = """{"type":"object","properties":{}}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val docs = rag.listDocuments()
            if (docs.isEmpty()) {
                return ToolResult.Success("Knowledge Base is empty. Index a PDF/file via rag.index_file or Personal Intelligence → Knowledge Base.")
            }
            return ToolResult.Success(
                docs.joinToString("\n") { d ->
                    "- ${d.title} (${d.sourceType.uppercase()}, ${d.chunkCount} sections, id=${d.id})"
                }
            )
        }
    }

    class RemoveDoc(private val rag: RagRepository) : Tool {
        override val id = "rag.remove_doc"
        override val title = "Removing document"
        override val description = "Removes a document from the offline RAG knowledge base by id or title."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson =
            """{"type":"object","properties":{"document":{"type":"string","description":"Document id or title"}},"required":["document"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                ?: return ToolResult.Failure("Invalid arguments.")
            val target = str(obj, "document") ?: str(obj, "id") ?: str(obj, "title")
                ?: return ToolResult.Failure("Missing document identifier.")
            val removed = rag.removeDocument(target)
            return if (removed) {
                ToolResult.Success("Removed '$target' from Knowledge Base.")
            } else {
                ToolResult.Failure("Document '$target' not found.")
            }
        }
    }

    class OcrImage(
        private val deviceRootProvider: () -> File?,
        private val dispatchers: com.neuron.ai.core.coroutines.DispatcherProvider?
    ) : Tool {
        override val id = "rag.ocr_image"
        override val title = "Scanning text from image"
        override val description =
            "Runs 100% offline ML Kit OCR on an image file (photo, screenshot, receipt) to extract readable text."
        override val requiredCapabilities = setOf(Capability.FILESYSTEM_READ)
        override val riskLevel = RiskLevel.SAFE
        override val timeoutMs = 30_000L
        override val parametersSchemaJson =
            """{"type":"object","properties":{"path":{"type":"string","description":"Absolute path or path relative to storage root"}},"required":["path"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                ?: return ToolResult.Failure("Invalid arguments.")
            val rawPath = str(obj, "path") ?: return ToolResult.Failure("Missing image path.")
            val root = deviceRootProvider() ?: return ToolResult.Failure("Storage access not granted.")
            val file = resolveInsideStorageRoot(rawPath, root)
                ?: return ToolResult.Failure("Image not found inside granted storage: $rawPath")
            val disp = dispatchers ?: com.neuron.ai.core.coroutines.DefaultDispatcherProvider()
            val text = com.neuron.ai.data.rag.OcrTextExtractor.recognizeImageFile(file, disp)
            return if (text.isBlank()) {
                ToolResult.Success("No readable text detected in '${file.name}'.")
            } else {
                ToolResult.Success("Extracted text from '${file.name}':\n\n$text")
            }
        }
    }
}
