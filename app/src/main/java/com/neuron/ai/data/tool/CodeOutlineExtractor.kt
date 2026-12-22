package com.neuron.ai.data.tool

/**
 * Lightweight polyglot source symbol extractor (< 3 ms per file).
 * Produces compact line-numbered structural outlines (`L42: suspend fun execute(...)`)
 * so the agent can navigate large files without reading thousands of lines blindly.
 */
object CodeOutlineExtractor {

    data class SymbolEntry(
        val line: Int,
        val kind: String,
        val signature: String
    ) {
        fun render(): String = "L$line [$kind]: $signature"
    }

    private val kotlinJavaPattern = Regex(
        """^\s*(?:(?:public|private|protected|internal|open|abstract|sealed|data|final|override|suspend|inline|static|async)\s+)*(class|interface|object|enum\s+class|enum|struct|fun|record)\s+([A-Za-z_][A-Za-z0-9_<>,\s()?:=*.-]{0,110})"""
    )
    private val tsJsPattern = Regex(
        """^\s*(?:export\s+(?:default\s+)?)?(?:async\s+)?(?:(function\*?|class|interface|type|enum)\s+([A-Za-z0-9_$]+[^;{]{0,90})|(?:const|let|var)\s+([A-Za-z0-9_$]+)\s*=\s*(?:async\s+)?\([^)]*\)\s*=>)"""
    )
    private val pyPattern = Regex(
        """^\s*(?:async\s+)?(class|def)\s+([A-Za-z_][A-Za-z0-9_]*\s*(?:\([^)]*\))?(?:\s*->\s*[^:]+)?)"""
    )
    private val goRustPattern = Regex(
        """^\s*(?:pub(?:\([^)]*\))?\s+)?(?:async\s+)?(fn|func|struct|trait|impl|enum|type)\s+([^{;]{1,100})"""
    )

    fun extract(path: String, content: String, maxSymbols: Int = 120): List<SymbolEntry> {
        val ext = path.substringAfterLast('.', "").lowercase()
        val lines = content.lines()
        val symbols = mutableListOf<SymbolEntry>()
        lines.forEachIndexed { idx, raw ->
            if (symbols.size >= maxSymbols) return@forEachIndexed
            val line = raw.trimEnd()
            if (line.isBlank() || line.trimStart().startsWith("//") || line.trimStart().startsWith("#")) return@forEachIndexed

            val entry = when (ext) {
                "kt", "kts", "java", "cs", "swift", "dart" -> kotlinJavaPattern.find(line)?.let {
                    SymbolEntry(idx + 1, it.groupValues[1].trim(), "${it.groupValues[1].trim()} ${it.groupValues[2].trim().take(100)}")
                }
                "ts", "tsx", "js", "jsx", "mjs", "cjs" -> tsJsPattern.find(line)?.let {
                    val kind = it.groupValues[1].ifBlank { "fn" }
                    val sig = it.groupValues[2].ifBlank { it.groupValues[3] }.trim().take(100)
                    SymbolEntry(idx + 1, kind, "$kind $sig")
                }
                "py" -> pyPattern.find(line)?.let {
                    SymbolEntry(idx + 1, it.groupValues[1].trim(), "${it.groupValues[1].trim()} ${it.groupValues[2].trim().take(100)}")
                }
                "go", "rs", "c", "cpp", "cc", "h", "hpp" -> goRustPattern.find(line)?.let {
                    SymbolEntry(idx + 1, it.groupValues[1].trim(), "${it.groupValues[1].trim()} ${it.groupValues[2].trim().take(100)}")
                }
                else -> kotlinJavaPattern.find(line)?.let {
                    SymbolEntry(idx + 1, it.groupValues[1].trim(), it.groupValues[2].trim().take(100))
                } ?: pyPattern.find(line)?.let {
                    SymbolEntry(idx + 1, it.groupValues[1].trim(), it.groupValues[2].trim().take(100))
                }
            }
            if (entry != null) symbols += entry
        }
        return symbols
    }
}
