package com.neuron.ai.core.intelligence

/**
 * NadirClaw SessionCache inspired upgrade-only conversation pinning.
 *
 * Keeps a multi-turn conversation pinned to its chosen tier/model to preserve
 * KV/prompt-prefix caches and avoid jarring mid-conversation quality downgrades,
 * while allowing seamless upward escalation when a harder request arrives.
 */
object SessionPinCache {

    data class PinEntry(
        val providerId: String,
        val modelId: String,
        val tierRank: Int,
        val updatedAtEpochMs: Long
    )

    private const val TTL_MS = 15L * 60_000L
    private const val MAX_ENTRIES = 256

    private val lock = Any()
    private val cache = object : LinkedHashMap<String, PinEntry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PinEntry>): Boolean =
            size > MAX_ENTRIES
    }

    fun getValidPin(
        conversationId: String,
        routingMode: RoutingMode,
        nowEpochMs: Long = System.currentTimeMillis()
    ): PinEntry? = synchronized(lock) {
        val key = "$conversationId::${routingMode.name}"
        val entry = cache[key] ?: return null
        if (nowEpochMs - entry.updatedAtEpochMs > TTL_MS) {
            cache.remove(key)
            return null
        }
        entry
    }

    fun upgradeOrKeep(
        conversationId: String,
        routingMode: RoutingMode,
        providerId: String,
        modelId: String,
        tierRank: Int,
        nowEpochMs: Long = System.currentTimeMillis()
    ): PinEntry = synchronized(lock) {
        val key = "$conversationId::${routingMode.name}"
        val existing = cache[key]?.takeIf { nowEpochMs - it.updatedAtEpochMs <= TTL_MS }
        val next = if (existing == null || tierRank >= existing.tierRank) {
            PinEntry(providerId, modelId, tierRank, nowEpochMs)
        } else {
            existing.copy(updatedAtEpochMs = nowEpochMs)
        }
        cache[key] = next
        next
    }

    fun invalidateConversation(conversationId: String) = synchronized(lock) {
        val prefix = "$conversationId::"
        val iter = cache.keys.iterator()
        while (iter.hasNext()) {
            if (iter.next().startsWith(prefix)) iter.remove()
        }
    }

    fun invalidateEndpoint(providerId: String, modelId: String) = synchronized(lock) {
        val iter = cache.entries.iterator()
        while (iter.hasNext()) {
            val v = iter.next().value
            if (v.providerId == providerId && v.modelId == modelId) iter.remove()
        }
    }

    fun clear() = synchronized(lock) { cache.clear() }
}
