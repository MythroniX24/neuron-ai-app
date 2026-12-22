package com.neuron.ai.data.diagnostics

import com.neuron.ai.context.compression.SpilloverResultStore
import com.neuron.ai.context.compression.StaleReadDeduplicator
import com.neuron.ai.context.model.ViewInvariantValidator
import com.neuron.ai.core.agent.LoopStuckDetector
import com.neuron.ai.core.agent.PlanShellCommandGuard
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.provider.ChatMessage
import com.neuron.ai.core.provider.ProposedToolCall
import com.neuron.ai.data.agent.ParallelTaskScheduler
import com.neuron.ai.data.agent.ToolInputRepair
import com.neuron.ai.data.tool.CodeEditEngine
import com.neuron.ai.data.tool.CodingTools
import com.neuron.ai.data.tool.MultiFilePatchEngine
import com.neuron.ai.data.tool.WorkspaceToolEnv
import com.neuron.ai.data.tool.WorkspaceTools
import com.neuron.ai.data.workspace.WorkspaceCheckpointManager
import com.neuron.ai.data.workspace.WorkspaceContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Deterministic on-device diagnostic suite surfaced in Settings -> Debug console
 * (`Test Coding Engine` button). Executes real production logic across all 12 upgraded
 * coding-agent subsystems using isolated temp workspaces and state so zero real chat
 * conversations or user files are altered.
 */
object CodingEngineSelfTest {

    data class ProbeResult(
        val name: String,
        val passed: Boolean,
        val durationMs: Long,
        val detail: String
    )

    suspend fun runAll(tempDir: File): List<ProbeResult> {
        val results = mutableListOf<ProbeResult>()

        results += probe("1. StaleReadDeduplicator (32KB KV-cache batching)") {
            val dedup = StaleReadDeduplicator(minRewriteBytes = 32_768)
            val smallRead = "a".repeat(2_000)
            val msgListSmall = mutableListOf(
                ChatMessage(ChatMessage.Role.ASSISTANT, "", toolCalls = listOf(ProposedToolCall("c1", "fs.readfile", """{"path":"foo.kt"}"""))),
                ChatMessage(ChatMessage.Role.TOOL, smallRead, toolCallId = "c1"),
                ChatMessage(ChatMessage.Role.ASSISTANT, "", toolCalls = listOf(ProposedToolCall("c2", "fs.readfile", """{"path":"foo.kt"}"""))),
                ChatMessage(ChatMessage.Role.TOOL, smallRead, toolCallId = "c2")
            )
            val outSmall = dedup.applyBatched(msgListSmall)
            val bigRead = "b".repeat(40_000)
            val msgListBig = mutableListOf(
                ChatMessage(ChatMessage.Role.ASSISTANT, "", toolCalls = listOf(ProposedToolCall("c1", "fs.readfile", """{"path":"big.kt"}"""))),
                ChatMessage(ChatMessage.Role.TOOL, bigRead, toolCallId = "c1"),
                ChatMessage(ChatMessage.Role.ASSISTANT, "", toolCalls = listOf(ProposedToolCall("c2", "fs.readfile", """{"path":"big.kt"}"""))),
                ChatMessage(ChatMessage.Role.TOOL, bigRead, toolCallId = "c2")
            )
            val outBig = dedup.applyBatched(msgListBig)
            val ok = outSmall.committedCount == 0 &&
                outBig.committedCount == 1 &&
                outBig.bytesSaved > 39_000L &&
                msgListBig[1].content.startsWith("[outdated read of big.kt")
            ok to "below32KB_committed=${outSmall.committedCount}, above32KB_committed=${outBig.committedCount}, saved=${outBig.bytesSaved}B"
        }

        results += probe("2. SpilloverResultStore (neuron://cache line paging)") {
            val store = SpilloverResultStore()
            val payload = (1..400).joinToString("\n") { "line_$it value=${it * 10}" }
            val uri = store.put("selftest", "call-99", "terminal.run", payload)
            val page = store.readPage(uri, startLine = 201, endLine = 210)
            val ok = page != null &&
                page.startLine == 201 &&
                page.endLine == 210 &&
                page.totalLines == 400 &&
                page.content.contains("line_201") &&
                page.content.contains("line_210")
            ok to "uri=$uri lines=${page?.startLine}..${page?.endLine}/${page?.totalLines}"
        }

        results += probe("3. ViewInvariantValidator (orphan/duplicate/dangling tool repair)") {
            val msgs = mutableListOf(
                ChatMessage(ChatMessage.Role.SYSTEM, "sys"),
                ChatMessage(ChatMessage.Role.TOOL, "orphan", toolCallId = "missing_parent"),
                ChatMessage(ChatMessage.Role.ASSISTANT, "", toolCalls = listOf(ProposedToolCall("c1", "fs.list", "{}"), ProposedToolCall("c2", "fs.readfile", """{"path":"x"}"""))),
                ChatMessage(ChatMessage.Role.TOOL, "first_res", toolCallId = "c1"),
                ChatMessage(ChatMessage.Role.TOOL, "dup_res", toolCallId = "c1"),
                ChatMessage(ChatMessage.Role.USER, "next prompt")
            )
            val rep = ViewInvariantValidator.enforceInPlace(msgs)
            val ok = rep.orphanToolsRemoved == 1 &&
                rep.duplicateToolsRemoved == 1 &&
                rep.missingToolResultsSynthesized == 1 &&
                msgs.count { it.role == ChatMessage.Role.TOOL } == 2
            ok to "orphans=${rep.orphanToolsRemoved}, dups=${rep.duplicateToolsRemoved}, synthesized=${rep.missingToolResultsSynthesized}"
        }

        results += probe("4. LoopStuckDetector (error nudge@3, abort@4, A<->B cycle)") {
            val d1 = LoopStuckDetector()
            repeat(3) { idx -> d1.recordToolStep(idx + 1, "terminal.run", """{"cmd":"x"}""", "exit=1", failed = true) }
            val vNudge = d1.evaluate()
            d1.recordToolStep(4, "terminal.run", """{"cmd":"x"}""", "exit=1", failed = true)
            val vAbort = d1.evaluate()

            val d2 = LoopStuckDetector()
            repeat(3) { idx ->
                d2.recordToolStep(idx * 2 + 1, "fs.readfile", """{"path":"a"}""", "sameA", failed = false)
                d2.recordToolStep(idx * 2 + 2, "code.edit", """{"path":"a"}""", "sameB", failed = true)
            }
            val vCycle = d2.evaluate()
            val ok = vNudge is LoopStuckDetector.Verdict.Nudge &&
                vAbort is LoopStuckDetector.Verdict.Abort &&
                vCycle is LoopStuckDetector.Verdict.Nudge &&
                vCycle.pattern == LoopStuckDetector.Pattern.ALTERNATING_CYCLE
            ok to "err3=${vNudge::class.simpleName}, err4=${vAbort::class.simpleName}, cycle=${(vCycle as? LoopStuckDetector.Verdict.Nudge)?.pattern}"
        }

        results += probe("5. ToolInputRepair (aliases + JSON/bool/int/array coercion)") {
            val schema = """{"type":"object","properties":{"path":{"type":"string"},"extensions":{"type":"array","items":{"type":"string"}},"count":{"type":"integer"},"flag":{"type":"boolean"}},"required":["path"]}"""
            val raw = "```json\n{\"filePath\":\"Main.kt\",\"extensions\":\"[\\\"kt\\\",\\\"java\\\"]\",\"count\":\"12\",\"flag\":\"true\",\"extra\":null}\n```"
            val res = ToolInputRepair.repair(raw, schema)
            val ok = res.wasRepaired &&
                res.missingRequired.isEmpty() &&
                res.json.contains("\"path\":\"Main.kt\"") &&
                res.json.contains("\"count\":12") &&
                res.json.contains("\"flag\":true") &&
                !res.json.contains("extra")
            ok to "repaired=${res.wasRepaired}, changes=${res.changes.joinToString("+")}"
        }

        results += probe("6. ParallelTaskScheduler + resourceLockKeys (same-file serial vs disjoint parallel)") {
            val scheduler = ParallelTaskScheduler()
            val concurrentWritesSameFile = AtomicInteger(0)
            val maxConcurrentSameFile = AtomicInteger(0)
            val nodes = listOf(
                ParallelTaskScheduler.ScheduledNode(
                    id = "w1",
                    toolId = "fs.writefile",
                    argumentsJson = """{"path":"same.kt"}""",
                    allowParallel = true,
                    resourceLockKeys = setOf("file:same.kt")
                ),
                ParallelTaskScheduler.ScheduledNode(
                    id = "w2",
                    toolId = "fs.writefile",
                    argumentsJson = """{"path":"same.kt"}""",
                    allowParallel = true,
                    resourceLockKeys = setOf("file:same.kt")
                ),
                ParallelTaskScheduler.ScheduledNode(
                    id = "r1",
                    toolId = "fs.readfile",
                    argumentsJson = """{"path":"other.kt"}""",
                    allowParallel = true,
                    resourceLockKeys = emptySet()
                )
            )
            val outcomes = scheduler.executeDag(
                nodes = nodes,
                runner = { node, _ ->
                    if (node.toolId == "fs.writefile") {
                        val active = concurrentWritesSameFile.incrementAndGet()
                        maxConcurrentSameFile.updateAndGet { maxOf(it, active) }
                        delay(35)
                        concurrentWritesSameFile.decrementAndGet()
                    }
                    ToolResult.Success("ok:${node.id}")
                }
            )
            val ok = outcomes.size == 3 &&
                outcomes.all { it.result is ToolResult.Success } &&
                maxConcurrentSameFile.get() == 1
            ok to "maxConcurrentSameFileWrites=${maxConcurrentSameFile.get()}, completed=${outcomes.size}/3"
        }

        results += probe("7. PlanShellCommandGuard (PLAN read-only allow vs mutate/python-c block)") {
            val allow1 = PlanShellCommandGuard.evaluate("git status && git diff --stat")
            val allow2 = PlanShellCommandGuard.evaluate("./gradlew tasks")
            val block1 = PlanShellCommandGuard.evaluate("rm -rf app/")
            val block2 = PlanShellCommandGuard.evaluate("python3 -c \"open('x','w').write('y')\"")
            val block3 = PlanShellCommandGuard.evaluate("echo hi > out.txt")
            val block4 = PlanShellCommandGuard.evaluate("sed -i 's/a/b/g' foo.kt")
            val ok = allow1.allowed && allow2.allowed &&
                !block1.allowed && !block2.allowed && !block3.allowed && !block4.allowed
            ok to "allowed=[git:ok,gradlew_tasks:ok] blocked=[rm:${!block1.allowed},py_c:${!block2.allowed},redir:${!block3.allowed},sed_i:${!block4.allowed}]"
        }

        results += probe("8. WorkspaceCheckpointManager (atomic capture & byte-exact rollback)") {
            val root = File(tempDir, "cp-selftest-${System.currentTimeMillis()}")
            root.mkdirs()
            val mgr = WorkspaceCheckpointManager(File(root, "snaps"))
            val workFile = File(root, "Demo.kt")
            val newFile = File(root, "CreatedDuringTurn.kt")
            workFile.writeText("val version = 1\n")
            mgr.captureBeforeMutation("conv-test", "t1", "Demo.kt", workFile)
            mgr.captureBeforeMutation("conv-test", "t1", "CreatedDuringTurn.kt", newFile)
            workFile.writeText("val version = 999 // broken edit\n")
            newFile.writeText("garbage")
            val restored = mgr.restoreLatest("conv-test")
            val ok = restored != null &&
                workFile.readText() == "val version = 1\n" &&
                !newFile.exists()
            runCatching { root.deleteRecursively() }
            ok to "restored=${restored?.restoredFiles?.size ?: 0}, deletedNew=${restored?.deletedNewFiles?.size ?: 0}"
        }

        results += probe("9. CodeEditEngine (4-tier fuzzy indent + line-prefix strip + missHint)") {
            val source = "class Demo {\n    fun greet() {\n        println(\"old\")\n    }\n}\n"
            val flexRes = CodeEditEngine.applySingle(
                source,
                CodeEditEngine.TextEditSpec(
                    oldText = "10:   fun greet() {\n11:     println(\"old\")\n12:   }",
                    newText = "  fun greet() {\n    println(\"new\")\n  }"
                )
            )
            val flexOk = flexRes is CodeEditEngine.EditOutcome.Success &&
                flexRes.tier == CodeEditEngine.MatchTier.FLEXIBLE_INDENT &&
                flexRes.updatedContent.contains("    fun greet() {\n        println(\"new\")\n    }")
            val missRes = CodeEditEngine.applySingle(
                source,
                CodeEditEngine.TextEditSpec(oldText = "fun missingFn() {}", newText = "fun x() {}")
            )
            val ok = flexOk && missRes is CodeEditEngine.EditOutcome.Failure
            ok to "flex=${(flexRes as? CodeEditEngine.EditOutcome.Success)?.tier}, missFail=${missRes is CodeEditEngine.EditOutcome.Failure}"
        }

        results += probe("10. MultiFilePatchEngine (*** Begin Patch add/update/delete/move)") {
            val patch = """
                *** Begin Patch
                *** Add File: Added.kt
                +val added = 1
                *** Update File: Old.kt
                *** Move to: Moved.kt
                @@
                -val v = 1
                +val v = 2
                *** Delete File: Obsolete.kt
                *** End Patch
            """.trimIndent()
            val parsed = MultiFilePatchEngine.parse(patch)
            val updated = MultiFilePatchEngine.applyUpdateChunks(
                "Old.kt",
                "package p\nval v = 1\n",
                ((parsed as? MultiFilePatchEngine.ParseResult.Success)?.ops?.get(1) as? MultiFilePatchEngine.FileOperation.UpdateFile)?.chunks.orEmpty()
            )
            val ok = parsed is MultiFilePatchEngine.ParseResult.Success &&
                parsed.ops.size == 3 &&
                updated.getOrNull()?.contains("val v = 2") == true
            ok to "ops=${(parsed as? MultiFilePatchEngine.ParseResult.Success)?.ops?.size ?: 0}, updated=${updated.isSuccess}"
        }

        results += probe("11. WorkspaceContext glob/grep (skips .git & build/, exact L-lines)") {
            val root = File(tempDir, "ws-selftest-${System.currentTimeMillis()}").apply { mkdirs() }
            File(root, ".git").apply { mkdirs(); File(this, "config").writeText("secretToken") }
            File(root, "build").apply { mkdirs(); File(this, "Gen.kt").writeText("val targetToken = 0") }
            File(root, "src").apply { mkdirs(); File(this, "Main.kt").writeText("fun a() = 1\nval targetToken = 42\n") }
            val dispatch = object : com.neuron.ai.core.coroutines.DispatcherProvider {
                override val main: CoroutineDispatcher = Dispatchers.Default
                override val io: CoroutineDispatcher = Dispatchers.IO
                override val default: CoroutineDispatcher = Dispatchers.Default
            }
            val ws = WorkspaceContext(
                com.neuron.ai.core.workspace.Workspace("selftest", "selftest", root.canonicalPath, 0L, 0L),
                dispatch
            )
            val globOut = ws.glob("**/*.kt")
            val grepOut = ws.grep("targetToken")
            runCatching { root.deleteRecursively() }
            val ok = globOut.matches.map { it.relativePath } == listOf("src/Main.kt") &&
                grepOut.matches.size == 1 &&
                grepOut.matches.first().relativePath == "src/Main.kt" &&
                grepOut.matches.first().lineNumber == 2
            ok to "glob=${globOut.matches.map { it.relativePath }}, grep=${grepOut.matches.map { "${it.relativePath}:L${it.lineNumber}" }}"
        }

        results += probe("12. WriteFile blind-overwrite guard + ReadCode tracking") {
            val root = File(tempDir, "guard-selftest-${System.currentTimeMillis()}").apply { mkdirs() }
            val bigText = (1..75).joinToString("\n") { "val line$it = $it" }
            val dispatch = object : com.neuron.ai.core.coroutines.DispatcherProvider {
                override val main: CoroutineDispatcher = Dispatchers.Default
                override val io: CoroutineDispatcher = Dispatchers.IO
                override val default: CoroutineDispatcher = Dispatchers.Default
            }
            val ws = WorkspaceContext(
                com.neuron.ai.core.workspace.Workspace("selftest2", "selftest2", root.canonicalPath, 0L, 0L),
                dispatch
            )
            ws.writeText("Large.kt", bigText)
            val seen = mutableSetOf<String>()
            val env = object : WorkspaceToolEnv {
                override suspend fun activeWorkspace(): WorkspaceContext = ws
                override suspend fun terminalEnabled(): Boolean = false
                override suspend fun terminalSessionKey(): String = "selftest"
                override fun recordFileRead(path: String) { seen += path }
                override fun wasFileRead(path: String): Boolean = path in seen
            }
            val blocked = WorkspaceTools.WriteFile(env).execute("""{"path":"Large.kt","content":"wiped"}""")
            val read = CodingTools.ReadCode(env).execute("""{"path":"Large.kt","limit":5}""")
            val afterRead = WorkspaceTools.WriteFile(env).execute("""{"path":"Large.kt","content":"updated ok"}""")
            runCatching { root.deleteRecursively() }
            val ok = blocked is ToolResult.Failure &&
                blocked.message.contains("blind overwrite", ignoreCase = true) &&
                read is ToolResult.Success &&
                read.output.contains("1: val line1 = 1") &&
                afterRead is ToolResult.Success
            ok to "blocked=${blocked is ToolResult.Failure}, readNumbered=${(read as? ToolResult.Success)?.output?.contains("1: ") == true}, afterRead=${afterRead is ToolResult.Success}"
        }

        return results
    }

    private inline fun probe(name: String, block: () -> Pair<Boolean, String>): ProbeResult {
        val t0 = System.currentTimeMillis()
        val (ok, detail) = runCatching(block).getOrElse { err ->
            false to "EXCEPTION: ${err::class.simpleName}: ${err.message}"
        }
        val elapsed = (System.currentTimeMillis() - t0).coerceAtLeast(0L)
        return ProbeResult(name = name, passed = ok, durationMs = elapsed, detail = detail)
    }

    fun formatReport(results: List<ProbeResult>): String = buildString {
        val passed = results.count { it.passed }
        appendLine("=== Coding Engine Self-Test ($passed/${results.size} PASSED) ===")
        results.forEach { r ->
            val icon = if (r.passed) "PASS" else "FAIL"
            appendLine("[$icon] ${r.name} (${r.durationMs}ms)")
            appendLine("       ${r.detail}")
        }
    }.trimEnd()
}
