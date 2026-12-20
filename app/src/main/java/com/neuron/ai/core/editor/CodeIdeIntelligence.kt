package com.neuron.ai.core.editor

import kotlinx.serialization.json.Json

/**
 * Pure-Kotlin IDE static intelligence powering symbol outline extraction,
 * delimiter/JSON diagnostics, smart code formatting, line comment toggling,
 * line duplication/reordering, cursor line/col calculation, and file templates.
 */
object CodeIdeIntelligence {

    private val prettyJson = Json { prettyPrint = true; isLenient = true; ignoreUnknownKeys = true }

    fun cursorLineAndColumn(content: String, offset: Int): Pair<Int, Int> {
        val safe = offset.coerceIn(0, content.length)
        var line = 1
        var lastNl = -1
        for (i in 0 until safe) {
            if (content[i] == '\n') {
                line++
                lastNl = i
            }
        }
        val col = safe - lastNl
        return line to col
    }

    fun offsetForLine(content: String, targetLine: Int): Int {
        if (targetLine <= 1) return 0
        var line = 1
        for (i in content.indices) {
            if (content[i] == '\n') {
                line++
                if (line == targetLine) return (i + 1).coerceAtMost(content.length)
            }
        }
        return content.length
    }

    fun extractSymbols(content: String, language: EditorLanguage): List<CodeSymbol> {
        if (content.isBlank()) return emptyList()
        val out = mutableListOf<CodeSymbol>()
        val lines = content.lines()
        val declRegex = Regex(
            """^\s*(?:@[A-Za-z0-9_]+\s+)*(?:public|private|protected|internal|open|abstract|override|suspend|inline|export|async|static|data|sealed|enum)?\s*(class|interface|object|enum|struct|fun|function|def|fn|func|sub|type|const)\s+([A-Za-z_][A-Za-z0-9_]*)"""
        )
        val mdHeading = Regex("""^\s*(#{1,4})\s+(.+?)\s*$""")
        val htmlId = Regex("""<([a-zA-Z][a-zA-Z0-9]*)\b[^>]*\bid\s*=\s*["']([^"']+)["']""")
        val jsonKey = Regex("""^\s{0,4}"([^"]+)"\s*:""")
        val yamlKey = Regex("""^([A-Za-z_][A-Za-z0-9_-]*)\s*:""")
        val sqlCreate = Regex("""(?i)^\s*CREATE\s+(?:OR\s+REPLACE\s+)?(TABLE|VIEW|INDEX|FUNCTION)\s+(?:IF\s+NOT\s+EXISTS\s+)?([A-Za-z_][A-Za-z0-9_.]*)""")

        lines.forEachIndexed { idx, line ->
            val ln = idx + 1
            when (language) {
                EditorLanguage.MARKDOWN -> {
                    mdHeading.find(line)?.let { m ->
                        out += CodeSymbol(m.groupValues[2], "H${m.groupValues[1].length}", ln)
                    }
                }
                EditorLanguage.JSON -> {
                    jsonKey.find(line)?.let { m ->
                        out += CodeSymbol(m.groupValues[1], "key", ln)
                    }
                }
                EditorLanguage.YAML, EditorLanguage.TOML -> {
                    yamlKey.find(line)?.let { m ->
                        out += CodeSymbol(m.groupValues[1], "section", ln)
                    }
                }
                EditorLanguage.HTML, EditorLanguage.XML -> {
                    htmlId.find(line)?.let { m ->
                        out += CodeSymbol("#${m.groupValues[2]}", m.groupValues[1], ln)
                    }
                }
                EditorLanguage.SQL -> {
                    sqlCreate.find(line)?.let { m ->
                        out += CodeSymbol(m.groupValues[2], m.groupValues[1].uppercase(), ln)
                    }
                }
                else -> {
                    declRegex.find(line)?.let { m ->
                        val kind = m.groupValues[1]
                        val name = m.groupValues[2]
                        if (name.isNotBlank()) out += CodeSymbol(name, kind, ln)
                    }
                }
            }
        }
        return out.take(120)
    }

    fun analyzeDiagnostics(content: String, language: EditorLanguage): List<CodeDiagnostic> =
        UniversalCodeSyntaxChecker.analyze(content, language)

    fun formatCode(content: String, language: EditorLanguage, tabSize: Int): String {
        val indentUnit = " ".repeat(tabSize.coerceIn(2, 8))
        if (language == EditorLanguage.JSON) {
            val formatted = runCatching {
                val el = prettyJson.parseToJsonElement(content)
                prettyJson.encodeToString(kotlinx.serialization.json.JsonElement.serializer(), el)
            }.getOrNull()
            if (formatted != null) return formatted
        }
        val braceLanguages = setOf(
            EditorLanguage.KOTLIN, EditorLanguage.JAVA, EditorLanguage.JAVASCRIPT,
            EditorLanguage.TYPESCRIPT, EditorLanguage.CSS, EditorLanguage.GRADLE,
            EditorLanguage.RUST, EditorLanguage.GO, EditorLanguage.C_CPP,
            EditorLanguage.DART, EditorLanguage.PHP
        )
        if (language in braceLanguages) {
            var depth = 0
            val outLines = mutableListOf<String>()
            for (rawLine in content.lines()) {
                val trimmed = rawLine.trim()
                if (trimmed.isEmpty()) {
                    outLines += ""
                    continue
                }
                if (trimmed.startsWith("}") || trimmed.startsWith(")") || trimmed.startsWith("]")) {
                    depth = (depth - 1).coerceAtLeast(0)
                }
                outLines += indentUnit.repeat(depth) + trimmed
                val opens = trimmed.count { it == '{' }
                val closes = trimmed.count { it == '}' }
                val startsWithClose = if (trimmed.startsWith("}")) 1 else 0
                depth = (depth + opens - (closes - startsWithClose)).coerceAtLeast(0)
            }
            return outLines.joinToString("\n")
        }
        return content.lines().joinToString("\n") { it.trimEnd() }
    }

    fun commentPrefixFor(language: EditorLanguage): String = when (language) {
        EditorLanguage.PYTHON, EditorLanguage.YAML, EditorLanguage.SHELL, EditorLanguage.TOML -> "#"
        EditorLanguage.SQL -> "--"
        EditorLanguage.HTML, EditorLanguage.XML -> "<!--"
        else -> "//"
    }

    fun toggleLineComment(
        content: String,
        selStart: Int,
        selEnd: Int,
        language: EditorLanguage
    ): Pair<String, IntRange> {
        val prefix = commentPrefixFor(language)
        val lines = content.split('\n').toMutableList()
        val startLineIdx = (cursorLineAndColumn(content, selStart).first - 1).coerceIn(0, lines.lastIndex)
        val endLineIdx = (cursorLineAndColumn(content, selEnd).first - 1).coerceIn(startLineIdx, lines.lastIndex)

        val targetLines = lines.subList(startLineIdx, endLineIdx + 1)
        val allCommented = targetLines.all { line ->
            line.isBlank() || line.trimStart().startsWith(prefix)
        }

        for (idx in startLineIdx..endLineIdx) {
            val line = lines[idx]
            if (line.isBlank()) continue
            val leading = line.takeWhile { it == ' ' || it == '\t' }
            val rest = line.substring(leading.length)
            lines[idx] = if (prefix == "<!--") {
                if (allCommented) {
                    leading + rest.removePrefix("<!--").removeSuffix("-->").trim()
                } else {
                    "$leading<!-- $rest -->"
                }
            } else {
                if (allCommented) {
                    leading + rest.removePrefix(prefix).removePrefix(" ")
                } else {
                    "$leading$prefix $rest"
                }
            }
        }
        val newText = lines.joinToString("\n")
        val newCursor = offsetForLine(newText, startLineIdx + 1)
        return newText to (newCursor..newCursor)
    }

    fun duplicateLine(content: String, cursorOffset: Int): Pair<String, Int> {
        val lineNum = cursorLineAndColumn(content, cursorOffset).first
        val lines = content.split('\n').toMutableList()
        val idx = (lineNum - 1).coerceIn(0, lines.lastIndex)
        lines.add(idx + 1, lines[idx])
        val nextText = lines.joinToString("\n")
        val nextOffset = offsetForLine(nextText, idx + 2)
        return nextText to nextOffset
    }

    fun moveLineUpDown(content: String, cursorOffset: Int, moveUp: Boolean): Pair<String, Int> {
        val lineNum = cursorLineAndColumn(content, cursorOffset).first
        val lines = content.split('\n').toMutableList()
        val idx = (lineNum - 1).coerceIn(0, lines.lastIndex)
        val targetIdx = if (moveUp) idx - 1 else idx + 1
        if (targetIdx !in lines.indices) return content to cursorOffset
        val tmp = lines[idx]
        lines[idx] = lines[targetIdx]
        lines[targetIdx] = tmp
        val nextText = lines.joinToString("\n")
        val nextOffset = offsetForLine(nextText, targetIdx + 1)
        return nextText to nextOffset
    }

    fun templateContentFor(fileName: String): String {
        return when (EditorLanguage.fromFileName(fileName)) {
            EditorLanguage.KOTLIN -> "package com.example\n\nfun main() {\n    println(\"Hello, Neuron IDE!\")\n}\n"
            EditorLanguage.PYTHON -> "def main():\n    print(\"Hello, Neuron IDE!\")\n\n\nif __name__ == \"__main__\":\n    main()\n"
            EditorLanguage.HTML -> "<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n    <meta charset=\"UTF-8\">\n    <meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">\n    <title>${fileName}</title>\n</head>\n<body>\n    <h1>Hello, Neuron IDE!</h1>\n</body>\n</html>\n"
            EditorLanguage.JAVASCRIPT -> "function main() {\n    console.log('Hello, Neuron IDE!');\n}\n\nmain();\n"
            EditorLanguage.TYPESCRIPT -> "export function greet(name: string): string {\n    return `Hello, ${'$'}{name}!`;\n}\n"
            EditorLanguage.JSON -> "{\n  \"name\": \"neuron-project\",\n  \"version\": \"1.0.0\"\n}\n"
            EditorLanguage.CSS -> ":root {\n    --primary: #1d72e8;\n}\n\nbody {\n    margin: 0;\n    font-family: system-ui, sans-serif;\n}\n"
            EditorLanguage.SHELL -> "#!/usr/bin/env bash\nset -euo pipefail\n\necho \"Hello, Neuron IDE!\"\n"
            EditorLanguage.MARKDOWN -> "# ${fileName.substringBeforeLast('.')}\n\nWrite your notes here.\n"
            else -> ""
        }
    }
}
