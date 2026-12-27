package com.neuron.ai.data.agent

import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.diagnostics.CodingEngineTelemetry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Dependency-aware concurrent task scheduler (`DAG` executor).
 *
 * Guarantees:
 * - Independent tasks execute genuinely in parallel across coroutines.
 * - Dependent tasks wait strictly on their declared `dependsOn` prerequisites and
 *   never run if a prerequisite failed or was cancelled.
 * - Conflicting mutations (e.g., two writes to the same file path or stateful shell
 *   commands) serialize via per-resource [Mutex] locks without blocking unrelated reads.
 * - Duplicate idempotent read/search calls within the same batch share a single flight.
 * - Supports per-task timeouts, structured cancellation, `{{depId.output}}` substitution,
 *   and real-time per-task status snapshots for simultaneous live UI cards.
 */
class ParallelTaskScheduler(
    private val defaultTimeoutMs: Long = 60_000L
) {

    enum class NodeStatus { PENDING, RUNNING, DONE, FAILED, CANCELLED }

    data class ScheduledNode(
        val id: String,
        val toolId: String,
        val argumentsJson: String,
        val dependsOn: List<String> = emptyList(),
        val timeoutMs: Long = 60_000L,
        val isCacheableReadOnly: Boolean = false,
        val allowParallel: Boolean = true,
        val riskLevel: RiskLevel = RiskLevel.SAFE,
        val label: String = toolId,
        val resourceLockKeys: Set<String> = emptySet()
    )

    data class NodeSnapshot(
        val nodeId: String,
        val toolId: String,
        val label: String,
        val status: NodeStatus,
        val dependsOn: List<String>,
        val detail: String? = null,
        val startedAtMs: Long = 0L,
        val finishedAtMs: Long? = null
    )

    data class NodeOutcome(
        val node: ScheduledNode,
        val result: ToolResult,
        val startedAtMs: Long,
        val finishedAtMs: Long,
        val deduplicated: Boolean = false
    )

    /**
     * Validates DAG topology cleanly: detects unknown dependency IDs and cycles
     * using 3-state DFS before starting any execution.
     */
    fun validateDag(nodes: List<ScheduledNode>): String? {
        val ids = nodes.map { it.id }.toSet()
        if (ids.size != nodes.size) return "Duplicate task id in execution batch."
        val adj = HashMap<String, List<String>>()
        for (n in nodes) {
            for (dep in n.dependsOn) {
                if (dep !in ids) return "Task '${n.id}' depends on missing task '$dep'."
                if (dep == n.id) return "Task '${n.id}' cannot depend on itself."
            }
            adj[n.id] = n.dependsOn
        }
        val state = HashMap<String, Int>() // 0 = unvisited, 1 = visiting, 2 = visited
        fun hasCycle(id: String): Boolean {
            when (state[id] ?: 0) {
                1 -> return true
                2 -> return false
            }
            state[id] = 1
            for (dep in adj[id].orEmpty()) {
                if (hasCycle(dep)) return true
            }
            state[id] = 2
            return false
        }
        for (n in nodes) {
            if (hasCycle(n.id)) return "Cyclic dependency detected involving task '${n.id}'."
        }
        return null
    }

    suspend fun executeDag(
        nodes: List<ScheduledNode>,
        priorCache: MutableMap<String, ToolResult> = ConcurrentHashMap(),
        runner: suspend (node: ScheduledNode, resolvedArgsJson: String) -> ToolResult,
        onStatusChanged: (suspend (NodeSnapshot) -> Unit)? = null
    ): List<NodeOutcome> {
        if (nodes.isEmpty()) return emptyList()

        val dagError = validateDag(nodes)
        if (dagError != null) {
            val now = System.currentTimeMillis()
            return nodes.map { node ->
                NodeOutcome(
                    node = node,
                    result = ToolResult.Failure(dagError),
                    startedAtMs = now,
                    finishedAtMs = now
                )
            }
        }

        val deferredById = nodes.associate { it.id to CompletableDeferred<NodeOutcome>() }
        val resourceLocks = ConcurrentHashMap<String, Mutex>()
        val inFlightDedup = ConcurrentHashMap<String, Deferred<ToolResult>>()
        val lockContentionCount = nodes.count {
            it.resourceLockKeys.isNotEmpty() || resourceLockFor(it.toolId, it.argumentsJson, it.allowParallel) != null
        }
        CodingEngineTelemetry.recordParallelBatch(nodes.size, lockContentionCount)

        // Broadcast initial PENDING snapshots
        for (node in nodes) {
            onStatusChanged?.invoke(
                NodeSnapshot(
                    nodeId = node.id,
                    toolId = node.toolId,
                    label = node.label,
                    status = NodeStatus.PENDING,
                    dependsOn = node.dependsOn
                )
            )
        }

        return coroutineScope {
            val jobs = nodes.map { node ->
                async {
                    val myDeferred = deferredById.getValue(node.id)
                    try {
                        // 1. Wait strictly for declared upstream dependencies first
                        val upstreamOutputs = LinkedHashMap<String, String>()
                        for (depId in node.dependsOn) {
                            val depOutcome = deferredById.getValue(depId).await()
                            when (val depRes = depOutcome.result) {
                                is ToolResult.Success -> upstreamOutputs[depId] = depRes.output
                                is ToolResult.Failure -> {
                                    val now = System.currentTimeMillis()
                                    val skipped = ToolResult.Failure(
                                        "Skipped '${node.id}': prerequisite '$depId' failed (${depRes.message.take(120)})"
                                    )
                                    val outcome = NodeOutcome(node, skipped, now, now)
                                    onStatusChanged?.invoke(
                                        NodeSnapshot(node.id, node.toolId, node.label, NodeStatus.FAILED, node.dependsOn, skipped.message, now, now)
                                    )
                                    myDeferred.complete(outcome)
                                    return@async outcome
                                }
                                is ToolResult.Denied -> {
                                    val now = System.currentTimeMillis()
                                    val skipped = ToolResult.Denied("Skipped '${node.id}': prerequisite '$depId' denied")
                                    val outcome = NodeOutcome(node, skipped, now, now)
                                    onStatusChanged?.invoke(
                                        NodeSnapshot(node.id, node.toolId, node.label, NodeStatus.FAILED, node.dependsOn, skipped.message, now, now)
                                    )
                                    myDeferred.complete(outcome)
                                    return@async outcome
                                }
                                is ToolResult.TimedOut -> {
                                    val now = System.currentTimeMillis()
                                    val skipped = ToolResult.TimedOut(node.timeoutMs)
                                    val outcome = NodeOutcome(node, skipped, now, now)
                                    onStatusChanged?.invoke(
                                        NodeSnapshot(node.id, node.toolId, node.label, NodeStatus.FAILED, node.dependsOn, skipped.message, now, now)
                                    )
                                    myDeferred.complete(outcome)
                                    return@async outcome
                                }
                            }
                        }

                        // 2. Substitute {{depId.output}} placeholders cleanly
                        val resolvedArgs = substituteOutputs(node.argumentsJson, upstreamOutputs)
                        val sig = "${node.toolId}|${normalizeJsonForDedup(resolvedArgs)}"
                        val startedAt = System.currentTimeMillis()
                        onStatusChanged?.invoke(
                            NodeSnapshot(node.id, node.toolId, node.label, NodeStatus.RUNNING, node.dependsOn, null, startedAt, null)
                        )

                        // 3. Deduplicate / cache hit for idempotent read-only operations
                        val cached = if (node.isCacheableReadOnly) synchronized(priorCache) { priorCache[sig] } else null
                        val outcome = if (cached != null) {
                            val fin = System.currentTimeMillis()
                            NodeOutcome(node, cached, startedAt, fin, deduplicated = true)
                        } else if (node.isCacheableReadOnly && node.allowParallel) {
                            val flight = inFlightDedup.computeIfAbsent(sig) {
                                async {
                                    executeWithLockAndTimeout(node, resolvedArgs, resourceLocks, runner)
                                }
                            }
                            val res = flight.await()
                            if (res is ToolResult.Success) {
                                synchronized(priorCache) { priorCache[sig] = res }
                            }
                            val fin = System.currentTimeMillis()
                            NodeOutcome(node, res, startedAt, fin, deduplicated = false)
                        } else {
                            val res = executeWithLockAndTimeout(node, resolvedArgs, resourceLocks, runner)
                            invalidateMutationCache(node.toolId, res, priorCache)
                            val fin = System.currentTimeMillis()
                            NodeOutcome(node, res, startedAt, fin, deduplicated = false)
                        }

                        val finalStatus = when (outcome.result) {
                            is ToolResult.Success -> NodeStatus.DONE
                            else -> NodeStatus.FAILED
                        }
                        val detailMsg = when (val r = outcome.result) {
                            is ToolResult.Success -> r.output
                            is ToolResult.Failure -> r.message
                            is ToolResult.Denied -> r.message
                            is ToolResult.TimedOut -> r.message
                        }
                        onStatusChanged?.invoke(
                            NodeSnapshot(
                                nodeId = node.id,
                                toolId = node.toolId,
                                label = node.label,
                                status = finalStatus,
                                dependsOn = node.dependsOn,
                                detail = detailMsg,
                                startedAtMs = outcome.startedAtMs,
                                finishedAtMs = outcome.finishedAtMs
                            )
                        )
                        myDeferred.complete(outcome)
                        outcome
                    } catch (ce: CancellationException) {
                        val now = System.currentTimeMillis()
                        onStatusChanged?.invoke(
                            NodeSnapshot(node.id, node.toolId, node.label, NodeStatus.CANCELLED, node.dependsOn, "Cancelled", now, now)
                        )
                        myDeferred.cancel(ce)
                        throw ce
                    } catch (t: Throwable) {
                        val now = System.currentTimeMillis()
                        val fail = ToolResult.Failure("Scheduler error: ${t.message ?: "unknown"}")
                        val outcome = NodeOutcome(node, fail, now, now)
                        onStatusChanged?.invoke(
                            NodeSnapshot(node.id, node.toolId, node.label, NodeStatus.FAILED, node.dependsOn, fail.message, now, now)
                        )
                        myDeferred.complete(outcome)
                        outcome
                    }
                }
            }
            jobs.awaitAll()
        }
    }

    private suspend fun executeWithLockAndTimeout(
        node: ScheduledNode,
        resolvedArgs: String,
        locks: ConcurrentHashMap<String, Mutex>,
        runner: suspend (ScheduledNode, String) -> ToolResult
    ): ToolResult {
        val lockKeys = buildSet {
            addAll(node.resourceLockKeys)
            addAll(resourceLocksFor(node.toolId, resolvedArgs, node.allowParallel))
        }.sorted() // canonical sorted order prevents deadlocks across multi-resource acquires
        val budgetMs = node.timeoutMs.coerceAtLeast(500L).coerceAtMost(defaultTimeoutMs.coerceAtLeast(node.timeoutMs))
        val execBlock: suspend () -> ToolResult = {
            try {
                withTimeout(budgetMs) { runner(node, resolvedArgs) }
            } catch (timeout: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                ToolResult.TimedOut(budgetMs)
            }
        }
        if (lockKeys.isEmpty()) return execBlock()
        suspend fun acquireNext(idx: Int): ToolResult {
            if (idx >= lockKeys.size) return execBlock()
            val mutex = locks.computeIfAbsent(lockKeys[idx]) { Mutex() }
            return mutex.withLock { acquireNext(idx + 1) }
        }
        return acquireNext(0)
    }

    companion object {
        private val lenientJson = Json { ignoreUnknownKeys = true }

        internal fun normalizeJsonForDedup(raw: String): String =
            raw.replace(Regex("\\s+"), "").trim()

        internal fun resourceLockFor(toolId: String, argumentsJson: String, allowParallel: Boolean): String? =
            resourceLocksFor(toolId, argumentsJson, allowParallel).firstOrNull()

        internal fun resourceLocksFor(toolId: String, argumentsJson: String, allowParallel: Boolean): List<String> {
            if (!allowParallel && !isReadOnlyTool(toolId)) return listOf("serial:exclusive")
            return when {
                toolId.startsWith("terminal.") || toolId.startsWith("python.") || toolId in setOf("code.build", "code.test") ->
                    listOf("shell:runtime")
                toolId.startsWith("browser.") ->
                    listOf("browser:session")
                toolId.startsWith("memory.remember") || toolId.startsWith("memory.forget") ->
                    listOf("memory:write")
                toolId in setOf("fs.writefile", "fs.mkdir", "fs.rename", "fs.move", "fs.copy", "fs.delete", "code.edit", "code.patch") -> {
                    val paths = runCatching {
                        val obj = lenientJson.parseToJsonElement(argumentsJson).jsonObject
                        listOf("path", "source", "from", "oldPath", "targetPath", "destination", "to", "newPath", "file")
                            .mapNotNull { key ->
                                (obj[key] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
                            }
                            .distinct()
                    }.getOrDefault(emptyList())
                    if (paths.isNotEmpty()) paths.map { "fs:$it" } else listOf("fs:mutation")
                }
                else -> emptyList()
            }
        }

        private fun isReadOnlyTool(toolId: String): Boolean = toolId in setOf(
            "web.search", "web.read", "web.read_batch", "image.search", "image.analyze", "video.analyze",
            "fs.list", "fs.readfile", "fs.searchfiles", "fs.metadata",
            "code.read", "code.grep", "code.glob", "code.outline", "code.diff",
            "search_conversations", "search_messages", "get_conversation", "get_message_context", "search_memory",
            "chat.search", "memory.recall", "rag.search", "rag.list_docs",
            "time.now", "math.evaluate", "text.stats", "device.status"
        )

        private fun invalidateMutationCache(
            toolId: String,
            result: ToolResult,
            cache: MutableMap<String, ToolResult>
        ) {
            if (result !is ToolResult.Success) return
            if (toolId.startsWith("fs.write") || toolId.startsWith("fs.delete") ||
                toolId.startsWith("fs.move") || toolId.startsWith("fs.copy") ||
                toolId.startsWith("fs.mkdir") || toolId.startsWith("fs.rename") ||
                toolId.startsWith("code.") || toolId == "terminal.run" || toolId == "python.run"
            ) {
                synchronized(cache) {
                    cache.keys.removeAll { it.startsWith("fs.") || it.startsWith("code.") }
                }
            } else if (toolId.startsWith("memory.")) {
                synchronized(cache) {
                    cache.keys.removeAll { it.startsWith("memory.") || it.startsWith("search_memory") }
                }
            }
        }

        internal fun substituteOutputs(argsJson: String, outputs: Map<String, String>): String {
            if (outputs.isEmpty() || !argsJson.contains("{{")) return argsJson
            var updated = argsJson
            for ((id, rawOut) in outputs) {
                val escaped = buildString {
                    for (ch in rawOut.take(6_000)) {
                        when (ch) {
                            '\\' -> append("\\\\")
                            '"' -> append("\\\"")
                            '\n' -> append("\\n")
                            '\r' -> Unit
                            '\t' -> append("\\t")
                            '\b' -> append("\\b")
                            '\u000C' -> append("\\f")
                            else -> if (ch.code < 0x20) {
                                append("\\u%04x".format(ch.code))
                            } else {
                                append(ch)
                            }
                        }
                    }
                }
                updated = updated
                    .replace("{{$id.output}}", escaped)
                    .replace("{{$id}}", escaped)
            }
            return updated
        }
    }
}
