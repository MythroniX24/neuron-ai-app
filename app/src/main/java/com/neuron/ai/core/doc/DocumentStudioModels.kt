package com.neuron.ai.core.doc

import kotlinx.serialization.Serializable

@Serializable
enum class DocumentFormat(val extension: String, val mimeType: String, val label: String) {
    PDF("pdf", "application/pdf", "PDF"),
    DOCX("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "Word (.docx)"),
    XLSX("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "Excel (.xlsx)"),
    CSV("csv", "text/csv", "CSV")
}

@Serializable
data class DocumentSection(
    val heading: String = "",
    val paragraphs: List<String> = emptyList(),
    val bullets: List<String> = emptyList(),
    val tableHeaders: List<String> = emptyList(),
    val tableRows: List<List<String>> = emptyList()
)

@Serializable
data class DocumentSpec(
    val title: String,
    val subtitle: String = "",
    val author: String = "Neuron AI",
    val format: DocumentFormat,
    val fileName: String = "",
    val sheetName: String = "Sheet1",
    val sections: List<DocumentSection> = emptyList()
)

@Serializable
data class GeneratedDocumentInfo(
    val fileName: String,
    val filePath: String,
    val format: String,
    val mimeType: String,
    val title: String,
    val sizeBytes: Long,
    val summary: String = ""
)
