package com.neuron.ai.data.rag

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File

/**
 * Extracts readable plain text from PDF documents (via pdfbox-android) as well as
 * plain text / Markdown / code files with an explicit character cap to protect device RAM.
 */
object PdfTextExtractor {

    fun extractText(file: File, maxChars: Int = 450_000): String {
        if (!file.exists() || !file.isFile) return ""
        val isPdf = file.extension.equals("pdf", ignoreCase = true)
        return if (isPdf) {
            extractPdf(file, maxChars)
        } else {
            runCatching {
                file.bufferedReader(Charsets.UTF_8).use { reader ->
                    val buf = CharArray(8192)
                    val sb = StringBuilder()
                    while (sb.length < maxChars) {
                        val read = reader.read(buf)
                        if (read <= 0) break
                        val take = minOf(read, maxChars - sb.length)
                        sb.append(buf, 0, take)
                    }
                    sb.toString()
                }
            }.getOrDefault("")
        }
    }

    private fun extractPdf(file: File, maxChars: Int): String = runCatching {
        PDDocument.load(file).use { doc ->
            val stripper = PDFTextStripper().apply {
                sortByPosition = true
                startPage = 1
                endPage = minOf(doc.numberOfPages, 250)
            }
            val raw = stripper.getText(doc).orEmpty()
            if (raw.length > maxChars) raw.take(maxChars) else raw
        }
    }.getOrDefault("")
}
