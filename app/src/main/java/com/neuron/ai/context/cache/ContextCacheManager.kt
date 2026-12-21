package com.neuron.ai.context.cache

import com.neuron.ai.context.orchestrator.ContextOrchestrator
import java.util.Collections

/**
 * Content-addressed context assembly cache (CONTEXT_ARCHITECTURE.md §13.2).
 *
 * Keys are built purely from exact state revisions (last message id, message count,
 * workspace/memory/RAG revision hashes, model window, reserved system overhead),
 * so any message edit, delete, memory mutation, or model change invalidates cleanly
 * with zero stale reads and zero time-based race bugs.
 */
class ContextCacheManager(maxEntries: Int = 16) {

    data class CacheKey(
        val conversationId: String,
        val workspaceId: String?,
        val queryHash: Int,
        val contextWindowTokens: Int,
        val reservedSystemAndToolTokens: Int,
        val isLocalModel: Boolean,
        val excludeCurrentRequest: Boolean,
        val messageCount: Int,
        val lastMessageId: String?,
        val memoryRevision: Long,
        val workspaceRevision: Long,
        val ragRevision: Long
    )

    private val lock = Any()
    private val map: MutableMap<CacheKey, ContextOrchestrator.BuiltContext> =
        Collections.synchronizedMap(
            object : LinkedHashMap<CacheKey, ContextOrchestrator.BuiltContext>(maxEntries + 1, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CacheKey, ContextOrchestrator.BuiltContext>?): Boolean {
                    return size > maxEntries
                }
            }
        )

    fun get(key: CacheKey): ContextOrchestrator.BuiltContext? = synchronized(lock) {
        map[key]
    }

    fun put(key: CacheKey, value: ContextOrchestrator.BuiltContext) = synchronized(lock) {
        map[key] = value
    }

    fun invalidateConversation(conversationId: String) = synchronized(lock) {
        map.keys.removeAll { it.conversationId == conversationId }
    }

    fun clear() = synchronized(lock) {
        map.clear()
    }
}
