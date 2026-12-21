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
import com.neuron.ai.data.workspace.WorkspaceCheckpointManager
import kotlinx.coroutines.delay
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Deterministic on-device diagnostic suite surfaced in Settings -> Debug console
 * (`Test Coding Engine` button). Executes real production logic across all 8 upgraded
 * coding-agent subsystems using isolated in-memory / temp state so zero real chat data
 * or live telemetry counters are altered.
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
