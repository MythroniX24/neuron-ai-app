package com.neuron.ai.data.doc

import com.neuron.ai.core.doc.DocumentFormat
import com.neuron.ai.core.doc.DocumentSection
import com.neuron.ai.core.doc.DocumentSpec
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Real multi-format document generator producing valid PDF 1.4, Word (.docx),
 * Excel (.xlsx), and RFC-4180 CSV byte streams in pure Kotlin / JVM without
 * heavy external dependencies.
 */
object DocumentStudioGenerator {

    fun generate(spec: DocumentSpec): ByteArray = when (spec.format) {
        DocumentFormat.PDF -> generatePdf(spec)
        DocumentFormat.DOCX -> generateDocx(spec)
        DocumentFormat.XLSX -> generateXlsx(spec)
        DocumentFormat.CSV -> generateCsv(spec)
    }

    fun generateCsv(spec: DocumentSpec): ByteArray {
        val sb = StringBuilder()
        // UTF-8 BOM for clean Excel opening on Windows/Android
        sb.append('\uFEFF')
        val sectionsWithTables = spec.sections.filter { it.tableHeaders.isNotEmpty() || it.tableRows.isNotEmpty() }
        if (sectionsWithTables.isNotEmpty()) {
            sectionsWithTables.forEachIndexed { idx, section ->
                if (sectionsWithTables.size > 1 && section.heading.isNotBlank()) {
                    if (idx > 0) sb.appendLine()
                    sb.appendLine(csvRow(listOf(section.heading)))
                }
                if (section.tableHeaders.isNotEmpty()) {
                    sb.appendLine(csvRow(section.tableHeaders))
                }
                section.tableRows.forEach { row ->
                    sb.appendLine(csvRow(row))
                }
            }
        } else {
            sb.appendLine(csvRow(listOf("Section", "Content")))
            spec.sections.forEach { section ->
                val head = section.heading.ifBlank { spec.title }
                section.paragraphs.forEach { p -> sb.appendLine(csvRow(listOf(head, p))) }
                section.bullets.forEach { b -> sb.appendLine(csvRow(listOf(head, "• $b"))) }
            }
        }
        return sb.toString().toByteArray(StandardCharsets.UTF_8)
    }

    private fun csvRow(cells: List<String>): String =
        cells.joinToString(",") { raw ->
            val escaped = raw.replace("\"", "\"\"")
            if (escaped.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"$escaped\"" else escaped
        }

    fun generateDocx(spec: DocumentSpec): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun addEntry(name: String, xml: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(xml.toByteArray(StandardCharsets.UTF_8))
                zip.closeEntry()
            }

            addEntry(
                "[Content_Types].xml",
                """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                  <Default Extension="xml" ContentType="application/xml"/>
                  <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
                  <Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/>
                </Types>
                """.trimIndent()
            )

            addEntry(
                "_rels/.rels",
                """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
                </Relationships>
                """.trimIndent()
            )

            addEntry(
                "word/_rels/document.xml.rels",
                """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
                </Relationships>
                """.trimIndent()
            )

            addEntry(
                "word/styles.xml",
                """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                  <w:style w:type="paragraph" w:default="1" w:styleId="Normal">
                    <w:name w:val="Normal"/>
                    <w:rPr><w:sz w:val="22"/><w:szCs w:val="22"/></w:rPr>
                  </w:style>
                  <w:style w:type="paragraph" w:styleId="Title">
                    <w:name w:val="Title"/>
                    <w:rPr><w:b/><w:color w:val="1E293B"/><w:sz w:val="44"/></w:rPr>
                  </w:style>
                  <w:style w:type="paragraph" w:styleId="Heading1">
                    <w:name w:val="heading 1"/>
                    <w:rPr><w:b/><w:color w:val="2563EB"/><w:sz w:val="30"/></w:rPr>
                  </w:style>
                </w:styles>
                """.trimIndent()
            )

            val docBody = buildString {
                append(docxParagraph(spec.title, style = "Title", spacingAfter = 120))
                if (spec.subtitle.isNotBlank()) {
                    append(docxParagraph(spec.subtitle, colorHex = "64748B", italic = true, spacingAfter = 200))
                }
                spec.sections.forEach { section ->
                    if (section.heading.isNotBlank()) {
                        append(docxParagraph(section.heading, style = "Heading1", spacingBefore = 180, spacingAfter = 80))
                    }
                    section.paragraphs.forEach { p ->
                        append(docxParagraph(p, spacingAfter = 120))
                    }
                    section.bullets.forEach { b ->
                        append(docxParagraph("• $b", indentLeft = 360, spacingAfter = 60))
                    }
                    if (section.tableHeaders.isNotEmpty() || section.tableRows.isNotEmpty()) {
                        append(docxTable(section.tableHeaders, section.tableRows))
                    }
                }
            }

            addEntry(
                "word/document.xml",
                """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                  <w:body>
                    $docBody
                    <w:sectPr><w:pgSz w:w="11906" w:h="16838"/><w:pgMar w:top="1134" w:right="1134" w:bottom="1134" w:left="1134"/></w:sectPr>
                  </w:body>
                </w:document>
                """.trimIndent()
            )
        }
        return out.toByteArray()
    }

    private fun docxParagraph(
        text: String,
        style: String? = null,
        bold: Boolean = false,
        italic: Boolean = false,
        colorHex: String? = null,
        indentLeft: Int = 0,
        spacingBefore: Int = 0,
        spacingAfter: Int = 80
    ): String {
        val pPr = buildString {
            append("<w:pPr>")
            if (style != null) append("<w:pStyle w:val=\"$style\"/>")
            append("<w:spacing w:before=\"$spacingBefore\" w:after=\"$spacingAfter\"/>")
            if (indentLeft > 0) append("<w:ind w:left=\"$indentLeft\"/>")
            append("</w:pPr>")
        }
        val rPr = buildString {
            append("<w:rPr>")
            if (bold) append("<w:b/>")
            if (italic) append("<w:i/>")
            if (colorHex != null) append("<w:color w:val=\"$colorHex\"/>")
            append("</w:rPr>")
        }
        return "<w:p>$pPr<w:r>$rPr<w:t xml:space=\"preserve\">${xmlEscape(text)}</w:t></w:r></w:p>\n"
    }

    private fun docxTable(headers: List<String>, rows: List<List<String>>): String = buildString {
        append(
            "<w:tbl><w:tblPr><w:tblBorders>" +
                "<w:top w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"CBD5E1\"/>" +
                "<w:bottom w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"CBD5E1\"/>" +
                "<w:left w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"CBD5E1\"/>" +
                "<w:right w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"CBD5E1\"/>" +
                "<w:insideH w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"E2E8F0\"/>" +
                "<w:insideV w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"E2E8F0\"/>" +
                "</w:tblBorders></w:tblPr>"
        )
        if (headers.isNotEmpty()) {
            append("<w:tr>")
            headers.forEach { h ->
                append("<w:tc><w:tcPr><w:shd w:val=\"clear\" w:color=\"auto\" w:fill=\"EFF6FF\"/></w:tcPr>")
                append(docxParagraph(h, bold = true, spacingAfter = 40))
                append("</w:tc>")
            }
            append("</w:tr>")
        }
        rows.forEach { row ->
            append("<w:tr>")
            row.forEach { cell ->
                append("<w:tc>${docxParagraph(cell, spacingAfter = 40)}</w:tc>")
            }
            append("</w:tr>")
        }
        append("</w:tbl>\n")
    }

    fun generateXlsx(spec: DocumentSpec): ByteArray {
        val out = ByteArrayOutputStream()
        val sheetTitle = spec.sheetName.ifBlank { "Sheet1" }
            .replace(Regex("""[:\\/?*\[\]]"""), "_")
            .take(31)

        val rowsToWrite = mutableListOf<Pair<Boolean, List<String>>>()
        if (spec.title.isNotBlank()) {
            rowsToWrite += true to listOf(spec.title)
            if (spec.subtitle.isNotBlank()) {
                rowsToWrite += false to listOf(spec.subtitle)
            }
            rowsToWrite += false to emptyList()
        }
        spec.sections.forEach { section ->
            if (section.heading.isNotBlank()) {
                rowsToWrite += true to listOf(section.heading)
            }
            if (section.tableHeaders.isNotEmpty()) {
                rowsToWrite += true to section.tableHeaders
            }
            section.tableRows.forEach { r -> rowsToWrite += false to r }
            section.paragraphs.forEach { p -> rowsToWrite += false to listOf(p) }
            section.bullets.forEach { b -> rowsToWrite += false to listOf("• $b") }
            if (section.tableRows.isNotEmpty() || section.paragraphs.isNotEmpty()) {
                rowsToWrite += false to emptyList()
            }
        }

        val sheetRowsXml = buildString {
            rowsToWrite.forEachIndexed { rIdx, (isHeader, cells) ->
                if (cells.isEmpty()) return@forEachIndexed
                val rowNum = rIdx + 1
                append("<row r=\"$rowNum\">")
                cells.forEachIndexed { cIdx, rawVal ->
                    val colRef = columnLetter(cIdx) + rowNum
                    val trimmed = rawVal.trim()
                    val numVal = if (!isHeader) trimmed.replace(",", "").toDoubleOrNull() else null
                    val styleAttr = if (isHeader) " s=\"1\"" else ""
                    if (numVal != null && trimmed.matches(Regex("""^-?[0-9,]+(\.[0-9]+)?$"""))) {
                        append("<c r=\"$colRef\"$styleAttr><v>$numVal</v></c>")
                    } else {
                        append("<c r=\"$colRef\" t=\"inlineStr\"$styleAttr><is><t xml:space=\"preserve\">${xmlEscape(trimmed)}</t></is></c>")
                    }
                }
                append("</row>\n")
            }
        }

        ZipOutputStream(out).use { zip ->
            fun addEntry(name: String, xml: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(xml.toByteArray(StandardCharsets.UTF_8))
                zip.closeEntry()
            }

            addEntry(
                "[Content_Types].xml",
                """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                  <Default Extension="xml" ContentType="application/xml"/>
                  <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
                  <Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
                  <Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>
                </Types>
                """.trimIndent()
            )
            addEntry(
                "_rels/.rels",
                """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
                </Relationships>
                """.trimIndent()
            )
            addEntry(
                "xl/_rels/workbook.xml.rels",
                """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
                  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
                </Relationships>
                """.trimIndent()
            )
            addEntry(
                "xl/styles.xml",
                """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <fonts count="2">
                    <font><sz val="11"/><name val="Calibri"/></font>
                    <font><b/><sz val="11"/><color rgb="FF1E3A8A"/><name val="Calibri"/></font>
                  </fonts>
                  <fills count="3">
                    <fill><patternFill patternType="none"/></fill>
                    <fill><patternFill patternType="gray125"/></fill>
                    <fill><patternFill patternType="solid"><fgColor rgb="FFEFF6FF"/></patternFill></fill>
                  </fills>
                  <borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders>
                  <cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>
                  <cellXfs count="2">
                    <xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>
                    <xf numFmtId="0" fontId="1" fillId="2" borderId="0" xfId="0" applyFont="1" applyFill="1"/>
                  </cellXfs>
                </styleSheet>
                """.trimIndent()
            )
            addEntry(
                "xl/workbook.xml",
                """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                  <sheets><sheet name="${xmlEscape(sheetTitle)}" sheetId="1" r:id="rId1"/></sheets>
                </workbook>
                """.trimIndent()
            )
            addEntry(
                "xl/worksheets/sheet1.xml",
                """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                  <sheetData>
                    $sheetRowsXml
                  </sheetData>
                </worksheet>
                """.trimIndent()
            )
        }
        return out.toByteArray()
    }

    /**
     * Generates a standards-compliant multi-page PDF 1.4 document with Helvetica typography,
     * headings, paragraphs, bullets, and aligned text tables. Works identically on JVM & Android.
     */
    fun generatePdf(spec: DocumentSpec): ByteArray {
        data class LineItem(val text: String, val font: String, val size: Int, val leading: Int, val color: String = "0.1 0.12 0.16 rg")

        val lines = mutableListOf<LineItem>()
        lines += LineItem(spec.title, "F2", 18, 26, "0.08 0.14 0.30 rg")
        if (spec.subtitle.isNotBlank()) {
            lines += LineItem(spec.subtitle, "F1", 11, 16, "0.35 0.40 0.48 rg")
        }
        lines += LineItem("", "F1", 10, 10)

        spec.sections.forEach { section ->
            if (section.heading.isNotBlank()) {
                lines += LineItem(section.heading, "F2", 13, 20, "0.14 0.35 0.78 rg")
            }
            section.paragraphs.forEach { p ->
                wrapText(p, 84).forEach { w ->
                    lines += LineItem(w, "F1", 10, 15)
                }
                lines += LineItem("", "F1", 6, 6)
            }
            section.bullets.forEach { b ->
                val wrapped = wrapText(b, 80)
                wrapped.forEachIndexed { idx, w ->
                    val prefix = if (idx == 0) "- " else "  "
                    lines += LineItem("$prefix$w", "F1", 10, 14)
                }
            }
            if (section.tableHeaders.isNotEmpty() || section.tableRows.isNotEmpty()) {
                val allRows = if (section.tableHeaders.isNotEmpty()) {
                    listOf(section.tableHeaders) + section.tableRows
                } else {
                    section.tableRows
                }
                val colCount = allRows.maxOfOrNull { it.size } ?: 0
                val colWidths = IntArray(colCount) { col ->
                    allRows.maxOfOrNull { r -> r.getOrNull(col)?.length ?: 0 }?.coerceIn(6, 26) ?: 8
                }
                allRows.forEachIndexed { rIdx, row ->
                    val formatted = (0 until colCount).joinToString(" | ") { col ->
                        val cell = row.getOrNull(col).orEmpty().take(colWidths[col])
                        cell.padEnd(colWidths[col])
                    }
                    val isHeader = rIdx == 0 && section.tableHeaders.isNotEmpty()
                    lines += LineItem(
                        formatted,
                        if (isHeader) "F2" else "F1",
                        9,
                        14,
                        if (isHeader) "0.12 0.24 0.50 rg" else "0.1 0.12 0.16 rg"
                    )
                }
                lines += LineItem("", "F1", 8, 8)
            }
        }

        // Paginate into A4 (595 x 842 pt) pages cleanly
        val pageStreams = mutableListOf<String>()
        var current = StringBuilder()
        var y = 786
        for (item in lines) {
            if (y - item.leading < 54) {
                pageStreams += current.toString()
                current = StringBuilder()
                y = 786
            }
            if (item.text.isNotEmpty()) {
                current.append("BT /${item.font} ${item.size} Tf ${item.color} 48 $y Td (${pdfEscape(item.text)}) Tj ET\n")
            }
            y -= item.leading
        }
        if (current.isNotEmpty() || pageStreams.isEmpty()) {
            pageStreams += current.toString()
        }

        val objects = mutableListOf<String>()
        val catalogId = 1
        val pagesId = 2
        val fontRegularId = 3
        val fontBoldId = 4
        val firstPageId = 5
        val pageIds = pageStreams.indices.map { firstPageId + it * 2 }

        objects += "$catalogId 0 obj\n<< /Type /Catalog /Pages $pagesId 0 R >>\nendobj\n"
        val kids = pageIds.joinToString(" ") { "$it 0 R" }
        objects += "$pagesId 0 obj\n<< /Type /Pages /Kids [$kids] /Count ${pageIds.size} >>\nendobj\n"
        objects += "$fontRegularId 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>\nendobj\n"
        objects += "$fontBoldId 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold /Encoding /WinAnsiEncoding >>\nendobj\n"

        pageStreams.forEachIndexed { idx, streamContent ->
            val pId = firstPageId + idx * 2
            val cId = pId + 1
            val streamBytes = streamContent.toByteArray(StandardCharsets.ISO_8859_1)
            objects += "$pId 0 obj\n<< /Type /Page /Parent $pagesId 0 R /MediaBox [0 0 595 842] /Resources << /Font << /F1 $fontRegularId 0 R /F2 $fontBoldId 0 R >> >> /Contents $cId 0 R >>\nendobj\n"
            objects += "$cId 0 obj\n<< /Length ${streamBytes.size} >>\nstream\n${streamContent}endstream\nendobj\n"
        }

        val out = ByteArrayOutputStream()
        out.write("%PDF-1.4\n".toByteArray(StandardCharsets.US_ASCII))
        val offsets = mutableListOf<Int>()
        objects.forEach { objStr ->
            offsets += out.size()
            out.write(objStr.toByteArray(StandardCharsets.ISO_8859_1))
        }
        val xrefOffset = out.size()
        out.write("xref\n0 ${objects.size + 1}\n".toByteArray(StandardCharsets.US_ASCII))
        out.write("0000000000 65535 f \n".toByteArray(StandardCharsets.US_ASCII))
        offsets.forEach { off ->
            out.write(String.format(java.util.Locale.US, "%010d 00000 n \n", off).toByteArray(StandardCharsets.US_ASCII))
        }
        out.write(
            ("trailer\n<< /Size ${objects.size + 1} /Root $catalogId 0 R >>\nstartxref\n$xrefOffset\n%%EOF\n")
                .toByteArray(StandardCharsets.US_ASCII)
        )
        return out.toByteArray()
    }

    private fun wrapText(text: String, maxCols: Int): List<String> {
        val result = mutableListOf<String>()
        text.lines().forEach { paragraph ->
            val words = paragraph.split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (words.isEmpty()) {
                result += ""
                return@forEach
            }
            val line = StringBuilder()
            for (word in words) {
                if (line.isEmpty()) {
                    line.append(word)
                } else if (line.length + 1 + word.length <= maxCols) {
                    line.append(' ').append(word)
                } else {
                    result += line.toString()
                    line.clear()
                    line.append(word)
                }
            }
            if (line.isNotEmpty()) result += line.toString()
        }
        return result
    }

    private fun pdfEscape(text: String): String {
        val sb = StringBuilder(text.length)
        for (ch in text) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '(' -> sb.append("\\(")
                ')' -> sb.append("\\)")
                '\r', '\n' -> sb.append(' ')
                in '\u0020'..'\u007E', in '\u00A0'..'\u00FF' -> sb.append(ch)
                '•' -> sb.append('*')
                '—', '–' -> sb.append('-')
                '₹' -> sb.append("Rs.")
                else -> sb.append(' ')
            }
        }
        return sb.toString()
    }

    private fun columnLetter(index: Int): String {
        var n = index
        val sb = StringBuilder()
        while (n >= 0) {
            sb.insert(0, ('A' + (n % 26)))
            n = (n / 26) - 1
        }
        return sb.toString()
    }

    private fun xmlEscape(text: String): String {
        val sb = StringBuilder(text.length)
        for (ch in text) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&apos;")
                '\t', '\n', '\r' -> sb.append(ch)
                else -> {
                    val code = ch.code
                    // Filter XML 1.0 illegal control characters & non-characters so Office/LibreOffice open cleanly.
                    val legal = (code in 0x20..0xD7FF) || (code in 0xE000..0xFFFD)
                    if (legal) sb.append(ch)
                }
            }
        }
        return sb.toString()
    }
}
