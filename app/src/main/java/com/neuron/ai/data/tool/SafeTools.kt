package com.neuron.ai.data.tool

import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.permissions.Capability
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Phase 1 foundational tools. Each is small, safe, and declares its required
 * capabilities; new tools can be registered without touching the agent loop.
 */
object SafeTools {

    private val json = Json { ignoreUnknownKeys = true }

    private fun arg(args: String, key: String): String? = runCatching {
        json.parseToJsonElement(args).jsonObject[key]?.jsonPrimitive?.content
    }.getOrNull()

    // ---- 1. Current time ------------------------------------------------------------

    class CurrentTime : Tool {
        override val id = "time.now"
        override val title = "Getting current time"
        override val description =
            "Returns the current local date and time, timezone and UTC offset."
        override val requiredCapabilities = emptySet<Capability>()
        override val parametersSchemaJson = """{"type":"object","properties":{} }"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val now = LocalDateTime.now()
            val zone = ZoneId.systemDefault()
            val offset = now.atZone(zone).offset
            val formatted = now.format(DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy, HH:mm:ss"))
            return ToolResult.Success(
                "Local time: $formatted ($zone, UTC$offset) " +
                    "Unix seconds: ${System.currentTimeMillis() / 1000}"
            )
        }
    }

    // ---- 2. Calculator ----------------------------------------------------------------

    class Calculator : Tool {
        override val id = "math.evaluate"
        override val title = "Calculating"
        override val description =
            "Evaluates an arithmetic expression accurately. Supports + - * / % ^ ** parentheses, " +
                "constants (pi, e, tau), and functions: sqrt, cbrt, pow(a,b), abs, ceil, floor, round, " +
                "sin, cos, tan, asin, acos, atan, atan2(y,x), log, ln, log10, log2, exp, min, max, hypot " +
                "(and Math.<fn> aliases). Fails strictly on unknown identifiers."
        override val requiredCapabilities = emptySet<Capability>()
        override val parametersSchemaJson =
            """{"type":"object","properties":{"expression":{"type":"string"}},"required":["expression"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val expression = arg(argumentsJson, "expression")
                ?: return ToolResult.Failure("Missing required argument: expression")
            return try {
                val value = ArithmeticEvaluator.evaluate(expression)
                // Integral results read better in chat ("20", not "20.0").
                val text = if (value == Math.floor(value) && !value.isInfinite() &&
                    Math.abs(value) < 1e15
                ) {
                    value.toLong().toString()
                } else {
                    value.toString()
                }
                ToolResult.Success("$expression = $text")
            } catch (t: Throwable) {
                ToolResult.Failure("Could not evaluate expression: ${t.message}")
            }
        }
    }

    // ---- 3. Text processing --------------------------------------------------------------

    class TextStats : Tool {
        override val id = "text.stats"
        override val title = "Analyzing text"
        override val description =
            "Counts characters, words, lines and paragraphs of the given text."
        override val requiredCapabilities = emptySet<Capability>()
        override val parametersSchemaJson =
            """{"type":"object","properties":{"text":{"type":"string"}},"required":["text"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val text = arg(argumentsJson, "text")
                ?: return ToolResult.Failure("Missing required argument: text")
            val words = text.split(Regex("\\s+")).count { it.isNotBlank() }
            val lines = text.lines().size
            val paragraphs = text.split(Regex("\\n\\s*\\n")).count { it.isNotBlank() }
            return ToolResult.Success(
                "Characters: ${text.length}, Words: $words, Lines: $lines, Paragraphs: $paragraphs"
            )
        }
    }

    // ---- 4. File read (workspace-scoped) -----------------------------------------------

    class FileRead(workspaceRoot: File) : Tool {
        private val workspace: File = workspaceRoot.apply { mkdirs() }

        override val id = "fs.read"
        override val title = "Reading file"
        override val description =
            "Reads a text file from the Neuron AI workspace by relative path."
        override val requiredCapabilities = setOf(Capability.FILESYSTEM_READ)
        override val parametersSchemaJson =
            """{"type":"object","properties":{"path":{"type":"string"}},"required":["path"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val path = arg(argumentsJson, "path")
                ?: return ToolResult.Failure("Missing required argument: path")
            val file = resolve(path)
                ?: return ToolResult.Failure("Invalid path: $path")
            if (!file.exists() || !file.isFile) {
                return ToolResult.Failure("File not found: $path")
            }
            return runCatching {
                val maxRead = 100_000
                val buf = ByteArray(maxRead + 1)
                var total = 0
                file.inputStream().use { input ->
                    while (total < buf.size) {
                        val n = input.read(buf, total, buf.size - total)
                        if (n <= 0) break
                        total += n
                    }
                }
                val capped = total > maxRead
                val text = String(buf, 0, minOf(total, maxRead), Charsets.UTF_8)
                ToolResult.Success(if (capped) text + "\n\n… [truncated]" else text)
            }.getOrElse { ToolResult.Failure("Could not read file: ${it.message}") }
        }

        internal fun resolve(path: String): File? {
            val root = workspace.canonicalFile
            val raw = path.trim()
            val cleaned = when {
                raw == "/workspace" || raw == "/workspace/" -> "."
                raw.startsWith("/workspace/") -> raw.removePrefix("/workspace/")
                else -> raw.removePrefix("/")
            }
            val candidate = File(root, cleaned).canonicalFile
            return if (candidate.path == root.path || candidate.path.startsWith(root.path + File.separator)) {
                candidate
            } else null
        }
    }

    // ---- 5. File search (workspace-scoped) ------------------------------------------------

    class FileSearch(workspaceRoot: File) : Tool {
        private val workspace: File = workspaceRoot.apply { mkdirs() }

        override val id = "fs.search"
        override val title = "Searching files"
        override val description =
            "Searches file names and text contents inside the Neuron AI workspace."
        override val requiredCapabilities = setOf(Capability.FILESYSTEM_READ)
        override val parametersSchemaJson =
            """{"type":"object","properties":{"query":{"type":"string"}},"required":["query"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val query = arg(argumentsJson, "query")
                ?: return ToolResult.Failure("Missing required argument: query")
            if (query.isBlank()) return ToolResult.Failure("Query must not be empty.")

            val matches = mutableListOf<String>()
            val root = workspace.canonicalFile
            val rootPath = root.toPath()
            if (!root.isDirectory) {
                return ToolResult.Failure("Workspace root is not a directory: ${root.absolutePath}")
            }
            root.walkTopDown()
                .onEnter { dir ->
                    dir.canRead() && runCatching {
                        dir.canonicalFile.toPath().startsWith(rootPath)
                    }.getOrDefault(false)
                }
                .filter { it.isFile }
                .take(2_000)
                .forEach { file ->
                    val canonicalFile = runCatching { file.canonicalFile }.getOrNull() ?: return@forEach
                    if (!canonicalFile.toPath().startsWith(rootPath)) return@forEach
                    val relative = canonicalFile.relativeToOrNull(root)?.path ?: return@forEach
                    if (canonicalFile.name.contains(query, ignoreCase = true)) {
                        matches += relative
                        return@forEach
                    }
                    if (canonicalFile.length() < 512_000) {
                        runCatching {
                            if (canonicalFile.readText(Charsets.UTF_8).contains(query, ignoreCase = true)) {
                                matches += "$relative (content match)"
                            }
                        }
                    }
                }

            return if (matches.isEmpty()) {
                ToolResult.Success("No matches for \"$query\" in the workspace.")
            } else {
                ToolResult.Success(
                    matches.take(30).joinToString("\n") { "• $it" } +
                        if (matches.size > 30) "\n… and ${matches.size - 30} more" else ""
                )
            }
        }
    }

    // ---- Arithmetic evaluator (no javax.script on Android) ---------------------------------

    object ArithmeticEvaluator {

        private val KNOWN_FUNCTIONS = setOf(
            "sin", "cos", "tan", "asin", "acos", "atan", "atan2",
            "sinh", "cosh", "tanh",
            "sqrt", "cbrt", "pow", "hypot",
            "log", "ln", "log10", "log2", "exp",
            "abs", "ceil", "floor", "round", "rint",
            "min", "max"
        )

        fun evaluate(expression: String): Double {
            val trimmed = expression.trim()
            if (trimmed.isEmpty()) throw IllegalArgumentException("empty expression")
            return Parser(trimmed).parse()
        }

        /**
         * Recursive-descent evaluator:
         * expr   -> term ( ('+' | '-') term )*
         * term   -> power ( ('*' | '/' | '%') power )*
         * power  -> unary ( ('^' | '**') power )?   // right-associative
         * unary  -> ('+' | '-') unary | primary
         * primary -> '(' expr ')' | funcCall | constant | number
         */
        private class Parser(private val input: String) {
            private var pos = 0

            fun parse(): Double {
                val value = expression()
                skipWs()
                require(pos == input.length) { "unexpected '${input.substring(pos)}'" }
                if (value.isNaN()) throw IllegalArgumentException("result is undefined (NaN)")
                return value
            }

            private fun skipWs() {
                while (pos < input.length && input[pos].isWhitespace()) pos++
            }

            private fun expression(): Double {
                var value = term()
                while (true) {
                    skipWs()
                    if (pos >= input.length) break
                    val op = input[pos]
                    if (op != '+' && op != '-') break
                    pos++
                    val rhs = term()
                    value = if (op == '+') value + rhs else value - rhs
                }
                return value
            }

            private fun term(): Double {
                var value = power()
                while (true) {
                    skipWs()
                    if (pos >= input.length) break
                    val op = input[pos]
                    if (op == '*') {
                        if (pos + 1 < input.length && input[pos + 1] == '*') break // '**' is power
                        pos++
                        value *= power()
                    } else if (op == '/') {
                        pos++
                        val denom = power()
                        if (denom == 0.0) throw ArithmeticException("division by zero")
                        value /= denom
                    } else if (op == '%') {
                        pos++
                        val mod = power()
                        if (mod == 0.0) throw ArithmeticException("modulo by zero")
                        value %= mod
                    } else {
                        break
                    }
                }
                return value
            }

            private fun power(): Double {
                val base = unary()
                skipWs()
                if (pos < input.length && input[pos] == '^') {
                    pos++
                    return Math.pow(base, power())
                }
                if (pos + 1 < input.length && input[pos] == '*' && input[pos + 1] == '*') {
                    pos += 2
                    return Math.pow(base, power())
                }
                return base
            }

            private fun unary(): Double {
                skipWs()
                return when {
                    pos < input.length && input[pos] == '-' -> { pos++; -unary() }
                    pos < input.length && input[pos] == '+' -> { pos++; unary() }
                    else -> primary()
                }
            }

            private fun primary(): Double {
                skipWs()
                if (pos >= input.length) throw IllegalArgumentException("unexpected end of expression")
                val ch = input[pos]
                if (ch == '(') {
                    pos++
                    val value = expression()
                    skipWs()
                    require(pos < input.length && input[pos] == ')') { "missing ')'" }
                    pos++
                    return value
                }
                if (ch.isLetter() || ch == '_') {
                    return identifierOrCall()
                }
                return numberLiteral()
            }

            private fun identifierOrCall(): Double {
                val start = pos
                while (pos < input.length && (input[pos].isLetterOrDigit() || input[pos] == '_')) pos++
                var ident = input.substring(start, pos)
                skipWs()

                // Normalize `Math.sqrt(...)`, `java.lang.Math.pow(...)` only when followed by `.` + identifier
                if ((ident == "Math" || ident == "java") && pos < input.length && input[pos] == '.') {
                    var rest = input.substring(start)
                    if (rest.startsWith("java.lang.Math.")) {
                        pos = start + "java.lang.Math.".length
                    } else if (ident == "Math") {
                        pos++ // skip '.'
                    } else {
                        throw IllegalArgumentException("Unknown identifier '$ident'")
                    }
                    skipWs()
                    val fnStart = pos
                    while (pos < input.length && (input[pos].isLetterOrDigit() || input[pos] == '_')) pos++
                    ident = input.substring(fnStart, pos)
                    require(ident.lowercase() in KNOWN_FUNCTIONS || ident.uppercase() in setOf("PI", "E")) {
                        "Unknown Math member '$ident'"
                    }
                    skipWs()
                }

                if (pos < input.length && input[pos] == '(') {
                    pos++ // skip '('
                    val args = mutableListOf<Double>()
                    skipWs()
                    if (pos < input.length && input[pos] != ')') {
                        while (true) {
                            args += expression()
                            skipWs()
                            if (pos < input.length && input[pos] == ',') {
                                pos++
                            } else {
                                break
                            }
                        }
                    }
                    skipWs()
                    require(pos < input.length && input[pos] == ')') { "missing ')' after $ident(...)" }
                    pos++
                    return evalFunction(ident.lowercase(), args)
                }

                return when (ident.lowercase()) {
                    "pi" -> Math.PI
                    "e" -> Math.E
                    "tau" -> 2.0 * Math.PI
                    else -> throw IllegalArgumentException("Unknown identifier '$ident'")
                }
            }

            private fun evalFunction(name: String, args: List<Double>): Double {
                fun need(n: Int) {
                    require(args.size == n) { "Function '$name' requires $n argument(s), got ${args.size}" }
                }
                fun needAtLeast(n: Int) {
                    require(args.size >= n) { "Function '$name' requires at least $n argument(s), got ${args.size}" }
                }
                return when (name) {
                    "sin" -> { need(1); Math.sin(args[0]) }
                    "cos" -> { need(1); Math.cos(args[0]) }
                    "tan" -> { need(1); Math.tan(args[0]) }
                    "asin" -> { need(1); Math.asin(args[0]) }
                    "acos" -> { need(1); Math.acos(args[0]) }
                    "atan" -> { need(1); Math.atan(args[0]) }
                    "atan2" -> { need(2); Math.atan2(args[0], args[1]) }
                    "sinh" -> { need(1); Math.sinh(args[0]) }
                    "cosh" -> { need(1); Math.cosh(args[0]) }
                    "tanh" -> { need(1); Math.tanh(args[0]) }
                    "sqrt" -> {
                        need(1)
                        require(args[0] >= 0.0) { "sqrt domain error (${args[0]} < 0)" }
                        Math.sqrt(args[0])
                    }
                    "cbrt" -> { need(1); Math.cbrt(args[0]) }
                    "pow" -> { need(2); Math.pow(args[0], args[1]) }
                    "hypot" -> { need(2); Math.hypot(args[0], args[1]) }
                    "abs" -> { need(1); Math.abs(args[0]) }
                    "ceil" -> { need(1); Math.ceil(args[0]) }
                    "floor" -> { need(1); Math.floor(args[0]) }
                    "round" -> { need(1); Math.round(args[0]).toDouble() }
                    "rint" -> { need(1); Math.rint(args[0]) }
                    "exp" -> { need(1); Math.exp(args[0]) }
                    "ln" -> { need(1); Math.log(args[0]) }
                    "log10" -> { need(1); Math.log10(args[0]) }
                    "log2" -> { need(1); Math.log(args[0]) / Math.log(2.0) }
                    "log" -> when (args.size) {
                        1 -> Math.log(args[0])
                        2 -> Math.log(args[0]) / Math.log(args[1])
                        else -> throw IllegalArgumentException("Function 'log' requires 1 or 2 arguments, got ${args.size}")
                    }
                    "min" -> { needAtLeast(1); args.min() }
                    "max" -> { needAtLeast(1); args.max() }
                    else -> throw IllegalArgumentException("Unknown function '$name'")
                }
            }

            private fun numberLiteral(): Double {
                val start = pos
                var sawDigit = false
                var sawDot = false
                while (pos < input.length) {
                    val c = input[pos]
                    when {
                        c.isDigit() -> { sawDigit = true; pos++ }
                        c == '.' && !sawDot -> { sawDot = true; pos++ }
                        (c == 'e' || c == 'E') && sawDigit -> {
                            pos++
                            if (pos < input.length && (input[pos] == '+' || input[pos] == '-')) pos++
                            require(pos < input.length && input[pos].isDigit()) { "invalid exponent at $start" }
                        }
                        else -> break
                    }
                }
                require(sawDigit) { "number expected at position $start near '${input.substring(start).take(12)}'" }
                return input.substring(start, pos).toDouble()
            }
        }
    }
}
