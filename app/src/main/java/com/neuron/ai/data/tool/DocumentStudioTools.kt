package com.neuron.ai.data.tool

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.doc.DocumentFormat
import com.neuron.ai.core.doc.DocumentSection
import com.neuron.ai.core.doc.DocumentSpec
import com.neuron.ai.core.doc.GeneratedDocumentInfo
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.data.doc.DocumentStudioGenerator
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale

/**
 * Multi-Format Document Studio tools: generates real PDF, Word (.docx),
 * Excel (.xlsx), and CSV files cleanly on Android & notifies the chat UI
 * with an interactive Open/Share card.
 */
object DocumentStudioTools {

    const val TOOL_CREATE = "doc.create"
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun all(
        context: Context,
        storageRootProvider: () -> File?,
        dispatchers: DispatcherProvider,
        onDocumentGenerated: ((GeneratedDocumentInfo) -> Unit)? = null
    ): List<Tool> = listOf(
        CreateDocument(context, storageRootProvider, dispatchers, onDocumentGenerated)
    )

    fun exportSpecToFile(
        context: Context,
        storageRoot: File?,
        spec: DocumentSpec,
        preferNativeAndroidPdf: Boolean = true
    ): GeneratedDocumentInfo {
        val docsDir = when {
            storageRoot != null && storageRoot.exists() -> File(storageRoot, "Download/NeuronAI").apply { mkdirs() }
            else -> File(context.filesDir, "documents").apply { mkdirs() }
        }
        val safeBase = sanitizeFileStem(spec.fileName.ifBlank { spec.title })
        val outFile = uniqueTargetFile(docsDir, safeBase, spec.format.extension)
        val bytes = if (spec.format == DocumentFormat.PDF && preferNativeAndroidPdf) {
            renderAndroidUnicodePdf(spec) ?: DocumentStudioGenerator.generatePdf(spec)
        } else {
            DocumentStudioGenerator.generate(spec)
        }
        outFile.writeBytes(bytes)
        return GeneratedDocumentInfo(
            fileName = outFile.name,
            filePath = outFile.absolutePath,
            format = spec.format.extension.uppercase(),
            mimeType = spec.format.mimeType,
            title = spec.title,
            sizeBytes = outFile.length(),
            summary = "${spec.format.label} · ${spec.sections.size} section(s)"
        )
    }

    internal fun sanitizeFileStem(raw: String): String =
        raw.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .trimStart('.', '-')
            .trimEnd('_', '.', '-')
            .substringBeforeLast('.')
            .trimStart('.', '-')
            .trimEnd('_', '.', '-')
            .take(48)
            .ifBlank { "neuron_document" }

    private fun uniqueTargetFile(dir: File, base: String, ext: String): File {
        var candidate = File(dir, "$base.$ext")
        var suffix = 2
        while (candidate.exists() && suffix <= 500) {
            candidate = File(dir, "${base}_$suffix.$ext")
            suffix++
        }
        return candidate
    }

    /**
     * Native Android Canvas [PdfDocument] renderer supporting full Unicode/Hindi/Emoji scripts,
     * wrapped typography, section headers, bullets, and crisp multi-page pagination.
     */
    internal fun renderAndroidUnicodePdf(spec: DocumentSpec): ByteArray? = runCatching {
        val pdf = PdfDocument()
        var currentPage: PdfDocument.Page? = null
        try {
            val pageWidth = 595
            val pageHeight = 842
            val margin = 44f
            val contentWidth = (pageWidth - margin * 2).toInt()

            val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#0F172A")
                textSize = 20f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val subtitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#64748B")
                textSize = 11f
            }
            val headingPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#2563EB")
                textSize = 14f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#1E293B")
                textSize = 11f
            }
            val tableHeaderPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#1E3A8A")
                textSize = 10f
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            }
            val tableRowPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#334155")
                textSize = 10f
                typeface = Typeface.MONOSPACE
            }

            var pageNum = 1
            var page = pdf.startPage(PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNum).create())
            currentPage = page
            var canvas = page.canvas
            var y = margin

            fun ensureSpace(needed: Float) {
                if (y + needed > pageHeight - margin) {
                    pdf.finishPage(page)
                    currentPage = null
                    pageNum++
                    page = pdf.startPage(PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNum).create())
                    currentPage = page
                    canvas = page.canvas
                    y = margin
                }
            }

            fun drawWrapped(text: String, paint: TextPaint, indent: Float = 0f, spaceAfter: Float = 8f) {
                if (text.isBlank()) return
                val layout = StaticLayout.Builder.obtain(
                    text,
                    0,
                    text.length,
                    paint,
                    (contentWidth - indent).toInt().coerceAtLeast(100)
                ).setAlignment(Layout.Alignment.ALIGN_NORMAL)
                    .setLineSpacing(2f, 1.15f)
                    .build()
                ensureSpace(layout.height + spaceAfter)
                canvas.save()
                canvas.translate(margin + indent, y)
                layout.draw(canvas)
                canvas.restore()
                y += layout.height + spaceAfter
            }

            drawWrapped(spec.title, titlePaint, spaceAfter = 6f)
            if (spec.subtitle.isNotBlank()) {
                drawWrapped(spec.subtitle, subtitlePaint, spaceAfter = 14f)
            }
            spec.sections.forEach { section ->
                if (section.heading.isNotBlank()) {
                    y += 6f
                    drawWrapped(section.heading, headingPaint, spaceAfter = 6f)
                }
                section.paragraphs.forEach { p ->
                    drawWrapped(p, bodyPaint, spaceAfter = 8f)
                }
                section.bullets.forEach { b ->
                    drawWrapped("• $b", bodyPaint, indent = 14f, spaceAfter = 5f)
                }
                if (section.tableHeaders.isNotEmpty() || section.tableRows.isNotEmpty()) {
                    val all = if (section.tableHeaders.isNotEmpty()) listOf(section.tableHeaders) + section.tableRows else section.tableRows
                    all.forEachIndexed { rIdx, row ->
                        val line = row.joinToString("  |  ")
                        val p = if (rIdx == 0 && section.tableHeaders.isNotEmpty()) tableHeaderPaint else tableRowPaint
                        drawWrapped(line, p, indent = 6f, spaceAfter = 4f)
                    }
                    y += 6f
                }
            }

            pdf.finishPage(page)
            currentPage = null
            val out = ByteArrayOutputStream()
            pdf.writeTo(out)
            out.toByteArray()
        } finally {
            currentPage?.let { runCatching { pdf.finishPage(it) } }
            runCatching { pdf.close() }
        }
    }.getOrNull()

    fun parseSpec(argumentsJson: String): DocumentSpec? {
        val root = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull() ?: return null
        val formatRaw = (root["format"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase(Locale.US) ?: "pdf"
        val format = when (formatRaw) {
            "docx", "doc", "word" -> DocumentFormat.DOCX
            "xlsx", "xls", "excel" -> DocumentFormat.XLSX
            "csv" -> DocumentFormat.CSV
            else -> DocumentFormat.PDF
        }
        val title = (root["title"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val subtitle = (root["subtitle"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val fileName = (root["fileName"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val sheetName = (root["sheetName"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty().ifBlank { "Sheet1" }

        val sections = (root["sections"] as? JsonArray)?.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val heading = (obj["heading"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val paragraphs = (obj["paragraphs"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
                .orEmpty()
            val bullets = (obj["bullets"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
                .orEmpty()
            val headers = ((obj["tableHeaders"] ?: obj["headers"]) as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                .orEmpty()
            val rows = ((obj["tableRows"] ?: obj["rows"]) as? JsonArray)
                ?.mapNotNull { r ->
                    (r as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                }
                .orEmpty()
            DocumentSection(
                heading = heading,
                paragraphs = paragraphs,
                bullets = bullets,
                tableHeaders = headers,
                tableRows = rows
            )
        }.orEmpty().ifEmpty {
            val contentFallback = (root["content"] as? JsonPrimitive)?.contentOrNull?.trim()
            if (!contentFallback.isNullOrBlank()) {
                listOf(DocumentSection(paragraphs = contentFallback.split("\n\n")))
            } else {
                emptyList()
            }
        }

        return DocumentSpec(
            title = title,
            subtitle = subtitle,
            format = format,
            fileName = fileName,
            sheetName = sheetName,
            sections = sections
        )
    }

    class CreateDocument(
        private val context: Context,
        private val storageRootProvider: () -> File?,
        private val dispatchers: DispatcherProvider,
        private val onDocumentGenerated: ((GeneratedDocumentInfo) -> Unit)?
    ) : Tool {
        override val id = TOOL_CREATE
        override val title = "Creating document"
        override val description =
            "Generates real formatted PDF, Word (.docx), Excel (.xlsx), or CSV files (reports, resumes, " +
                "study guides, invoices, spreadsheets with headings, bullets, and tables) and saves them directly to storage."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "format": { "type": "string", "enum": ["pdf", "docx", "xlsx", "csv"], "description": "Output format: pdf, docx, xlsx, or csv" },
                "title": { "type": "string", "description": "Document title" },
                "subtitle": { "type": "string", "description": "Optional subtitle or metadata line" },
                "fileName": { "type": "string", "description": "Optional filename without extension" },
                "sheetName": { "type": "string", "description": "Optional Excel worksheet name" },
                "sections": {
                  "type": "array",
                  "items": {
                    "type": "object",
                    "properties": {
                      "heading": { "type": "string" },
                      "paragraphs": { "type": "array", "items": { "type": "string" } },
                      "bullets": { "type": "array", "items": { "type": "string" } },
                      "tableHeaders": { "type": "array", "items": { "type": "string" } },
                      "tableRows": { "type": "array", "items": { "type": "array", "items": { "type": "string" } } }
                    }
                  }
                },
                "present": { "type": "boolean", "description": "Optional (default false). Leave false to create quietly and call ui.present later when and where you want to show its card." }
              },
              "required": ["format", "title", "sections"]
            }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult = withContext(dispatchers.io) {
            val spec = parseSpec(argumentsJson)
                ?: return@withContext ToolResult.Failure("Invalid document specification. Provide 'format' (pdf|docx|xlsx|csv), 'title', and 'sections'.")
            if (spec.format == DocumentFormat.CSV && spec.sections.none { it.tableHeaders.isNotEmpty() || it.tableRows.isNotEmpty() }) {
                return@withContext ToolResult.Failure(
                    "CSV document requires non-empty `tableHeaders`/`tableRows` (or `headers`/`rows`) inside at least one section."
                )
            }
            val autoPresent = runCatching {
                json.parseToJsonElement(argumentsJson).jsonObject["present"]?.jsonPrimitive?.booleanOrNull
            }.getOrNull() == true
            return@withContext runCatching {
                val info = exportSpecToFile(context, storageRootProvider(), spec)
                if (autoPresent) {
                    onDocumentGenerated?.invoke(info)
                    ToolResult.Success(
                        "Created and presented ${info.format} file '${info.fileName}' (${info.sizeBytes} bytes) at ${info.filePath}\n" +
                            "DOCUMENT_JSON:${json.encodeToString(GeneratedDocumentInfo.serializer(), info)}"
                    )
                } else {
                    ToolResult.Success(
                        "Created ${info.format} file '${info.fileName}' (${info.sizeBytes} bytes) at ${info.filePath}. " +
                            "Saved quietly without auto-card. Call `ui.present` (kind='file', path='${info.filePath}') when & where in chat you want to show it."
                    )
                }
            }.getOrElse { err ->
                ToolResult.Failure("Document generation failed: ${err.message}")
            }
        }
    }
}
