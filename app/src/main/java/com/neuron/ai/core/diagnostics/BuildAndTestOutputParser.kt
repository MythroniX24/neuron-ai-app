package com.neuron.ai.core.diagnostics

import com.neuron.ai.data.workspace.WorkspaceContext
import java.io.File

/**
 * Pure JVM structured parser for noisy build/test tool logs (Gradle/Kotlin/Java,
 * TypeScript tsc/Vite/Jest, Python pytest/unittest, Cargo, Go) plus affected-test resolver.
 */
object BuildAndTestOutputParser {

    enum class BuildToolFamily {
        GRADLE,
        PYTEST,
        TYPESCRIPT,
        CARGO,
        GO,
        GENERIC
    }

    data class StructuredDiagnostic(
        val file: String,
        val line: Int? = null,
        val column: Int? = null,
        val severity: String = "ERROR",
        val code: String? = null,
        val message: String
    )

    data class FailedTestInfo(
        val testName: String,
        val file: String? = null,
        val line: Int? = null,
        val assertionSummary: String
    )

    data class SummaryCounts(
        val errors: Int = 0,
        val warnings: Int = 0,
        val passedTests: Int? = null,
        val failedTests: Int? = null,
        val skippedTests: Int? = null
    )

    data class StructuredBuildReport(
        val status: String,
        val toolFamily: BuildToolFamily,
        val summary: SummaryCounts,
        val diagnostics: List<StructuredDiagnostic>,
        val failedTests: List<FailedTestInfo>,
        val fullLogUri: String? = null,
        val scopeNote: String? = null
    ) {
        fun renderCompact(): String = buildString {
            append("status=").append(status)
            append(" | tool=").append(toolFamily.name.lowercase())
            append(" | errors=").append(summary.errors)
            if (summary.warnings > 0) append(", warnings=").append(summary.warnings)
            if (summary.passedTests != null || summary.failedTests != null) {
                append(" | tests: passed=").append(summary.passedTests ?: 0)
                append(", failed=").append(summary.failedTests ?: 0)
                if ((summary.skippedTests ?: 0) > 0) append(", skipped=").append(summary.skippedTests)
            }
            scopeNote?.let {
                appendLine()
                append("scope: ").append(it)
            }
            if (diagnostics.isNotEmpty()) {
                appendLine()
                appendLine("Diagnostics (${diagnostics.size}):")
                diagnostics.take(15).forEach { d ->
                    val loc = buildString {
                        append(d.file)
                        if (d.line != null) append(':').append(d.line)
                        if (d.column != null) append(':').append(d.column)
                    }
                    val codeTag = d.code?.let { " [$it]" }.orEmpty()
                    appendLine("- [${d.severity}]$codeTag $loc: ${d.message}")
                }
            }
            if (failedTests.isNotEmpty()) {
                appendLine()
                appendLine("Failed tests (${failedTests.size}):")
                failedTests.take(10).forEach { ft ->
                    val loc = ft.file?.let { f -> if (ft.line != null) " ($f:${ft.line})" else " ($f)" }.orEmpty()
                    appendLine("- ${ft.testName}$loc: ${ft.assertionSummary}")
                }
            }
            if (fullLogUri != null) {
                appendLine()
                append("fullLogUri: $fullLogUri (use fs.readfile to inspect full unclipped output)")
            }
        }.trim()
    }

    // Kotlin / Gradle: e: file:///abs/Foo.kt:42:13 Unresolved reference 'bar'.
    private val KOTLIN_ERR_REGEX = Regex(
        """^([ew]):\s+(?:file://)?([^\s:()]+):(\d+)(?::(\d+))?\s+(.+)$"""
    )
    // Java / generic compiler: /path/Bar.java:18: error: cannot find symbol
    private val JAVAC_ERR_REGEX = Regex(
        """^([^\s:()]+?\.(?:kt|kts|java|scala)):(\d+)(?::(\d+))?:\s*(error|warning):\s*(.+)$""",
        RegexOption.IGNORE_CASE
    )
    // TypeScript: src/foo.ts(12,5): error TS2345: Argument ...  OR  src/foo.ts:12:5 - error TS2345: ...
    private val TSC_PAREN_REGEX = Regex(
        """^([^\s()]+\.(?:ts|tsx|js|jsx|mts|cts))\((\d+),(\d+)\):\s*(error|warning)\s+(TS\d+):\s*(.+)$"""
    )
    private val TSC_COLON_REGEX = Regex(
        """^([^\s:()]+\.(?:ts|tsx|js|jsx|mts|cts)):(\d+):(\d+)\s*-\s*(error|warning)\s+(TS\d+):\s*(.+)$"""
    )
    // Gradle test failure: FooTest > testBar FAILED
    private val GRADLE_TEST_FAIL_REGEX = Regex("""^([A-Za-z0-9_$.]+)\s+>\s+(.+?)\s+FAILED\s*$""")
    private val GRADLE_COUNTS_REGEX = Regex("""(\d+)\s+tests?\s+completed,\s+(\d+)\s+failed(?:,\s+(\d+)\s+skipped)?""")

    // Pytest: FAILED tests/test_math.py::test_div - ZeroDivisionError: division by zero
    private val PYTEST_FAILED_REGEX = Regex("""^FAILED\s+([^\s:]+)::([^\s]+)(?:\s+-\s+(.+))?$""")
    private val PYTEST_SUMMARY_LINE_REGEX = Regex("""^=+\s+(.+?)\s+in\s+[\d.]+s\s*=+$""")
    private val PYTEST_COUNT_TOKEN_REGEX = Regex("""(\d+)\s+(failed|passed|skipped|errors?)""")
    private val PY_TRACE_LOC_REGEX = Regex("""^\s*File\s+"([^"]+)",\s+line\s+(\d+)""")

    // Cargo: error[E0308]: message  followed by  --> src/main.rs:10:5
    private val CARGO_ERR_HEADER_REGEX = Regex("""^(error|warning)(?:\[(E\d+)\])?:\s+(.+)$""")
    private val CARGO_SPAN_REGEX = Regex("""^\s*-->\s+([^:]+):(\d+):(\d+)\s*$""")
    private val CARGO_TEST_FAIL_REGEX = Regex("""^test\s+([^\s]+)\s+\.\.\.\s+FAILED\s*$""")
    private val CARGO_TEST_SUMMARY_REGEX = Regex("""test result:\s+\w+\.\s+(\d+)\s+passed;\s+(\d+)\s+failed;\s+(\d+)\s+ignored""")

    // Go test / compiler: foo.go:12:5: msg  and  --- FAIL: TestFoo (0.01s)
    private val GO_ERR_REGEX = Regex("""^\s*([^\s:]+\.go):(\d+)(?::(\d+))?:\s*(.+)$""")
    private val GO_TEST_FAIL_REGEX = Regex("""^---\s+FAIL:\s+([^\s]+)\s+\([^)]+\)\s*$""")

    // Jest / Vitest
    private val JEST_FAIL_FILE_REGEX = Regex("""^\s*FAIL\s+([^\s]+\.(?:test|spec)\.[tj]sx?)""")
    private val JEST_TEST_BULLET_REGEX = Regex("""^\s*[●×]\s+(.+)$""")
    private val JEST_SUMMARY_REGEX = Regex("""Tests:\s+(?:(\d+)\s+failed,\s*)?(?:(\d+)\s+skipped,\s*)?(\d+)\s+passed""")

    fun detectFamily(rawOutput: String, command: String = ""): BuildToolFamily {
        val cmdLower = command.lowercase()
        val sample = rawOutput.take(8_000)
        return when {
            cmdLower.contains("pytest") || PYTEST_FAILED_REGEX.containsMatchIn(sample) || "pytest" in sample.lowercase() ->
                BuildToolFamily.PYTEST
            cmdLower.contains("cargo") || CARGO_SPAN_REGEX.containsMatchIn(sample) || CARGO_TEST_SUMMARY_REGEX.containsMatchIn(sample) ->
                BuildToolFamily.CARGO
            cmdLower.contains("go test") || cmdLower.contains("go build") || GO_TEST_FAIL_REGEX.containsMatchIn(sample) || GO_ERR_REGEX.containsMatchIn(sample) ->
                BuildToolFamily.GO
            cmdLower.contains("tsc") || cmdLower.contains("jest") || cmdLower.contains("vitest") ||
                TSC_PAREN_REGEX.containsMatchIn(sample) || TSC_COLON_REGEX.containsMatchIn(sample) || JEST_FAIL_FILE_REGEX.containsMatchIn(sample) ->
                BuildToolFamily.TYPESCRIPT
            cmdLower.contains("gradle") || KOTLIN_ERR_REGEX.containsMatchIn(sample) || GRADLE_TEST_FAIL_REGEX.containsMatchIn(sample) ->
                BuildToolFamily.GRADLE
            else -> BuildToolFamily.GENERIC
        }
    }

    fun parse(
        rawOutput: String,
        exitCode: Int,
        command: String = "",
        timedOut: Boolean = false,
        fullLogUri: String? = null,
        scopeNote: String? = null
    ): StructuredBuildReport {
        val family = detectFamily(rawOutput, command)
        val lines = rawOutput.lines()
        val diagSeen = LinkedHashSet<String>()
        val diagnostics = mutableListOf<StructuredDiagnostic>()
        val failedTests = mutableListOf<FailedTestInfo>()
        var warningCount = 0
        var passedTests: Int? = null
        var failedCount: Int? = null
        var skippedTests: Int? = null

        fun addDiag(d: StructuredDiagnostic) {
            if (d.severity == "WARNING") warningCount++
            val key = "${d.file}|${d.line}|${d.severity}|${d.message}"
            if (diagSeen.add(key)) diagnostics += d
        }

        var pendingCargo: Triple<String, String?, String>? = null
        var currentJestFile: String? = null

        for (idx in lines.indices) {
            val line = lines[idx].removePrefix("[err] ").trimEnd()
            if (line.isBlank()) continue

            val ktMatch = KOTLIN_ERR_REGEX.matchEntire(line)
            if (ktMatch != null) {
                val sev = if (ktMatch.groupValues[1] == "w") "WARNING" else "ERROR"
                addDiag(StructuredDiagnostic(ktMatch.groupValues[2], ktMatch.groupValues[3].toIntOrNull(), ktMatch.groupValues[4].toIntOrNull(), sev, null, ktMatch.groupValues[5].trim()))
                continue
            }
            val javaMatch = JAVAC_ERR_REGEX.matchEntire(line)
            if (javaMatch != null) {
                val sev = if (javaMatch.groupValues[4].equals("warning", true)) "WARNING" else "ERROR"
                addDiag(StructuredDiagnostic(javaMatch.groupValues[1], javaMatch.groupValues[2].toIntOrNull(), javaMatch.groupValues[3].toIntOrNull(), sev, null, javaMatch.groupValues[5].trim()))
                continue
            }
            val tscMatch = TSC_PAREN_REGEX.matchEntire(line) ?: TSC_COLON_REGEX.matchEntire(line)
            if (tscMatch != null) {
                val sev = if (tscMatch.groupValues[4].equals("warning", true)) "WARNING" else "ERROR"
                addDiag(StructuredDiagnostic(tscMatch.groupValues[1], tscMatch.groupValues[2].toIntOrNull(), tscMatch.groupValues[3].toIntOrNull(), sev, tscMatch.groupValues[5], tscMatch.groupValues[6].trim()))
                continue
            }
            val cargoHdrMatch = CARGO_ERR_HEADER_REGEX.matchEntire(line)
            if (cargoHdrMatch != null) {
                val sev = if (cargoHdrMatch.groupValues[1] == "warning") "WARNING" else "ERROR"
                val code = cargoHdrMatch.groupValues[2].takeIf { it.isNotBlank() }
                pendingCargo = Triple(sev, code, cargoHdrMatch.groupValues[3].trim())
                continue
            }
            if (pendingCargo != null) {
                val cargoSpanMatch = CARGO_SPAN_REGEX.matchEntire(line)
                if (cargoSpanMatch != null) {
                    val (sev, code, msg) = pendingCargo!!
                    addDiag(StructuredDiagnostic(cargoSpanMatch.groupValues[1], cargoSpanMatch.groupValues[2].toIntOrNull(), cargoSpanMatch.groupValues[3].toIntOrNull(), sev, code, msg))
                    pendingCargo = null
                    continue
                }
            }
            val gradleFailMatch = GRADLE_TEST_FAIL_REGEX.matchEntire(line)
            if (gradleFailMatch != null) {
                val suite = gradleFailMatch.groupValues[1]
                val method = gradleFailMatch.groupValues[2]
                val reason = lines.getOrNull(idx + 1)?.removePrefix("[err] ")?.trim()?.take(200) ?: "Assertion or runtime failure"
                failedTests += FailedTestInfo("$suite.$method", null, null, reason)
                continue
            }
            GRADLE_COUNTS_REGEX.find(line)?.let { m ->
                val total = m.groupValues[1].toIntOrNull()
                val failed = m.groupValues[2].toIntOrNull() ?: 0
                val skipped = m.groupValues[3].toIntOrNull() ?: 0
                failedCount = failed
                skippedTests = skipped
                if (total != null) passedTests = (total - failed - skipped).coerceAtLeast(0)
            }
            val pytestFailMatch = PYTEST_FAILED_REGEX.matchEntire(line)
            if (pytestFailMatch != null) {
                val file = pytestFailMatch.groupValues[1]
                val name = pytestFailMatch.groupValues[2]
                val msg = pytestFailMatch.groupValues[3].takeIf { it.isNotBlank() }
                    ?: lines.getOrNull(idx + 1)?.trim()?.take(200)
                    ?: "Test failed"
                failedTests += FailedTestInfo(name, file, null, msg)
                continue
            }
            if (family == BuildToolFamily.PYTEST) {
                val summaryMatch = PYTEST_SUMMARY_LINE_REGEX.matchEntire(line)
                if (summaryMatch != null) {
                    val tokens = PYTEST_COUNT_TOKEN_REGEX.findAll(summaryMatch.groupValues[1]).toList()
                    if (tokens.isNotEmpty()) {
                        for (tok in tokens) {
                            val num = tok.groupValues[1].toIntOrNull() ?: continue
                            when {
                                tok.groupValues[2].startsWith("fail") -> failedCount = num
                                tok.groupValues[2].startsWith("pass") -> passedTests = num
                                tok.groupValues[2].startsWith("skip") -> skippedTests = num
                            }
                        }
                    }
                }
                PY_TRACE_LOC_REGEX.find(line)?.let { m ->
                    val nextLine = lines.getOrNull(idx + 1)?.trim().orEmpty()
                    val errLine = lines.getOrNull(idx + 2)?.trim().orEmpty()
                    if (errLine.startsWith("E ") || nextLine.contains("SyntaxError") || errLine.contains("Error")) {
                        val msg = errLine.removePrefix("E ").trim().ifBlank { nextLine }
                        addDiag(StructuredDiagnostic(m.groupValues[1], m.groupValues[2].toIntOrNull(), null, "ERROR", null, msg.take(220)))
                    }
                }
            }
            val cargoFailMatch = CARGO_TEST_FAIL_REGEX.matchEntire(line)
            if (cargoFailMatch != null) {
                failedTests += FailedTestInfo(cargoFailMatch.groupValues[1], null, null, "Test panicked or failed assertion")
                continue
            }
            CARGO_TEST_SUMMARY_REGEX.find(line)?.let { m ->
                passedTests = m.groupValues[1].toIntOrNull()
                failedCount = m.groupValues[2].toIntOrNull()
                skippedTests = m.groupValues[3].toIntOrNull()
            }
            val goFailMatch = GO_TEST_FAIL_REGEX.matchEntire(line)
            if (goFailMatch != null) {
                val prev = lines.getOrNull(idx - 1)?.trim().orEmpty()
                val errMatch = GO_ERR_REGEX.matchEntire(prev)
                failedTests += FailedTestInfo(
                    testName = goFailMatch.groupValues[1],
                    file = errMatch?.groupValues?.get(1),
                    line = errMatch?.groupValues?.get(2)?.toIntOrNull(),
                    assertionSummary = errMatch?.groupValues?.get(4) ?: "Go test failed"
                )
                continue
            }
            GO_ERR_REGEX.matchEntire(line)?.let { m ->
                if (!line.startsWith("---")) {
                    addDiag(StructuredDiagnostic(m.groupValues[1], m.groupValues[2].toIntOrNull(), m.groupValues[3].toIntOrNull(), "ERROR", null, m.groupValues[4].trim()))
                }
            }
            JEST_FAIL_FILE_REGEX.find(line)?.let { m -> currentJestFile = m.groupValues[1] }
            JEST_TEST_BULLET_REGEX.matchEntire(line)?.let { m ->
                failedTests += FailedTestInfo(m.groupValues[1].trim(), currentJestFile, null, lines.getOrNull(idx + 1)?.trim()?.take(200) ?: "Failed")
            }
            JEST_SUMMARY_REGEX.find(line)?.let { m ->
                failedCount = m.groupValues[1].toIntOrNull() ?: 0
                skippedTests = m.groupValues[2].toIntOrNull() ?: 0
                passedTests = m.groupValues[3].toIntOrNull() ?: 0
            }
        }

        val errDiags = diagnostics.count { it.severity == "ERROR" }
        val status = when {
            timedOut -> "timeout"
            exitCode == 0 && errDiags == 0 && failedTests.isEmpty() -> "passed"
            else -> "failed"
        }
        val effectiveErrors = errDiags.coerceAtLeast(if (status == "failed" && failedTests.isEmpty()) 1 else 0)
        return StructuredBuildReport(
            status = status,
            toolFamily = family,
            summary = SummaryCounts(
                errors = effectiveErrors,
                warnings = warningCount,
                passedTests = passedTests,
                failedTests = failedCount ?: failedTests.size.takeIf { status != "passed" },
                skippedTests = skippedTests
            ),
            diagnostics = diagnostics,
            failedTests = failedTests,
            fullLogUri = fullLogUri,
            scopeNote = scopeNote
        )
    }
}

/**
 * Maps recently mutated workspace files to targeted test commands for Gradle, Pytest, Jest/Vitest, and Go
 * so `code.test(scope="affected")` avoids re-running entire heavy suites during rapid edit loops.
 */
object AffectedTestTargetResolver {

    data class TestResolution(
        val command: String,
        val isTargeted: Boolean,
        val note: String
    )

    fun resolveModifiedFiles(workspace: WorkspaceContext, checkpointChangedPaths: List<String> = emptyList()): List<String> {
        val out = LinkedHashSet<String>()
        checkpointChangedPaths.map { it.trim().removePrefix("./") }.filter { it.isNotBlank() }.forEach { out += it }
        // Probe git status quickly without failing unversioned workspaces
        if (workspace.resolve(".git") != null) {
            runCatching {
                val proc = ProcessBuilder("git", "status", "--porcelain")
                    .directory(workspace.root)
                    .redirectErrorStream(true)
                    .start()
                val raw = proc.inputStream.bufferedReader().readText()
                proc.waitFor()
                raw.lines().forEach { line ->
                    if (line.length > 3) {
                        val rel = line.substring(3).trim().substringAfter(" -> ").trim('"', ' ')
                        if (rel.isNotBlank() && !rel.startsWith(".neuron/")) out += rel
                    }
                }
            }
        }
        return out.toList()
    }

    fun resolveTestCommand(
        workspace: WorkspaceContext,
        scope: String = "affected",
        explicitTarget: String? = null,
        modifiedFiles: List<String> = emptyList()
    ): TestResolution? {
        if (!explicitTarget.isNullOrBlank()) {
            val safe = explicitTarget.trim()
            return when {
                safe.endsWith(".py", ignoreCase = true) ->
                    TestResolution(
                        command = "if command -v pytest >/dev/null 2>&1; then pytest -q \"$safe\"; else python3 -m unittest \"$safe\"; fi",
                        isTargeted = true,
                        note = "Targeted Python test file: $safe"
                    )
                workspace.resolve("gradlew")?.isFile == true ->
                    TestResolution("./gradlew testDebugUnitTest --tests \"$safe\" -q", true, "Targeted Gradle filter: $safe")
                workspace.resolve("pytest.ini")?.isFile == true || workspace.resolve("pyproject.toml")?.isFile == true ->
                    TestResolution("pytest -q \"$safe\"", true, "Targeted pytest path: $safe")
                workspace.resolve("go.mod")?.isFile == true ->
                    TestResolution("go test $safe", true, "Targeted Go package: $safe")
                else ->
                    TestResolution(safe, true, "Custom test target: $safe")
            }
        }

        val normalizedScope = scope.lowercase().ifBlank { "affected" }
        val hasPyTests = workspace.root.walkTopDown().maxDepth(4).any {
            it.isFile && it.extension.equals("py", ignoreCase = true) &&
                (it.name.startsWith("test_") || it.name.endsWith("_test.py"))
        }
        val baseFull = when {
            workspace.resolve("gradlew")?.isFile == true -> "./gradlew testDebugUnitTest -q"
            workspace.resolve("pom.xml")?.isFile == true -> "mvn -q test"
            workspace.resolve("pnpm-lock.yaml")?.isFile == true -> "pnpm test"
            workspace.resolve("bun.lockb")?.isFile == true || workspace.resolve("bun.lock")?.isFile == true -> "bun test"
            workspace.resolve("package.json")?.isFile == true -> "npm test"
            workspace.resolve("Cargo.toml")?.isFile == true -> "cargo test"
            workspace.resolve("go.mod")?.isFile == true -> "go test ./..."
            workspace.resolve("pytest.ini")?.isFile == true || workspace.resolve("pyproject.toml")?.isFile == true -> "pytest -q"
            workspace.resolve("Makefile")?.isFile == true -> "make test"
            hasPyTests -> "if command -v pytest >/dev/null 2>&1; then pytest -q; else python3 -m unittest discover -q; fi"
            else -> null
        } ?: return null

        if (normalizedScope == "full" || modifiedFiles.isEmpty()) {
            return TestResolution(
                command = baseFull,
                isTargeted = false,
                note = if (normalizedScope == "full") "Full test suite requested." else "Full test suite (no localized changed files detected)."
            )
        }

        // Shared build/manifest edits require full suite safety
        val touchesBuildConfig = modifiedFiles.any {
            val f = File(it).name.lowercase()
            f in setOf("build.gradle.kts", "build.gradle", "settings.gradle.kts", "package.json", "pyproject.toml", "cargo.toml", "go.mod")
        }
        if (touchesBuildConfig) {
            return TestResolution(baseFull, false, "Escalated to full suite because build/manifest file changed.")
        }

        // Language-specific mapping
        if (workspace.resolve("gradlew")?.isFile == true) {
            val filters = modifiedFiles.mapNotNull { rel ->
                val base = File(rel).nameWithoutExtension
                when {
                    !rel.endsWith(".kt") && !rel.endsWith(".java") -> null
                    base.endsWith("Test") || base.endsWith("Tests") -> "--tests \"*$base*\""
                    else -> "--tests \"*${base}Test*\""
                }
            }.distinct().take(6)
            if (filters.isNotEmpty()) {
                return TestResolution(
                    command = "./gradlew testDebugUnitTest ${filters.joinToString(" ")} -q --continue",
                    isTargeted = true,
                    note = "Affected Gradle test filter(s) for ${modifiedFiles.size} changed file(s); pass scope=\"full\" to run full suite."
                )
            }
        }

        if (workspace.resolve("pytest.ini")?.isFile == true || workspace.resolve("pyproject.toml")?.isFile == true) {
            val targets = modifiedFiles.mapNotNull { rel ->
                if (!rel.endsWith(".py")) null
                else if (File(rel).name.startsWith("test_") || rel.endsWith("_test.py")) rel
                else {
                    val stem = File(rel).nameWithoutExtension
                    listOf("tests/test_${stem}.py", "test_${stem}.py").firstOrNull { workspace.resolve(it)?.isFile == true }
                }
            }.distinct().take(8)
            if (targets.isNotEmpty()) {
                return TestResolution(
                    command = "pytest -q ${targets.joinToString(" ") { "\"$it\"" }}",
                    isTargeted = true,
                    note = "Affected pytest file(s): ${targets.joinToString()}; pass scope=\"full\" for entire suite."
                )
            }
        }

        if (workspace.resolve("package.json")?.isFile == true) {
            val srcFiles = modifiedFiles.filter { it.endsWith(".ts") || it.endsWith(".tsx") || it.endsWith(".js") || it.endsWith(".jsx") }.take(6)
            if (srcFiles.isNotEmpty()) {
                val pkgText = workspace.resolve("package.json")?.let { runCatching { it.readText() }.getOrDefault("") }.orEmpty()
                if ("jest" in pkgText) {
                    val runner = if (workspace.resolve("pnpm-lock.yaml")?.isFile == true) "pnpm test --" else "npm test --"
                    return TestResolution(
                        command = "$runner --findRelatedTests ${srcFiles.joinToString(" ") { "\"$it\"" }}",
                        isTargeted = true,
                        note = "Affected Jest --findRelatedTests for ${srcFiles.size} file(s); pass scope=\"full\" for entire suite."
                    )
                }
            }
        }

        if (workspace.resolve("go.mod")?.isFile == true) {
            val pkgs = modifiedFiles.filter { it.endsWith(".go") }
                .map { p -> File(p).parent?.let { "./$it" } ?: "." }
                .distinct()
                .take(6)
            if (pkgs.isNotEmpty()) {
                return TestResolution(
                    command = "go test ${pkgs.joinToString(" ")}",
                    isTargeted = true,
                    note = "Affected Go packages: ${pkgs.joinToString()}; pass scope=\"full\" for ./...."
                )
            }
        }

        return TestResolution(baseFull, false, "Full test suite (no direct test mapping found for ${modifiedFiles.joinToString(", ")}).")
    }
}
