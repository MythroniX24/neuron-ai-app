package com.neuron.ai.core.web

/** One resolved image candidate returned by [EntityImageResolver.resolveMany]. */
data class ImageSearchHit(
    val url: String,
    val thumbnailUrl: String? = null,
    val title: String = "",
    val source: String = ""
)

/**
 * Resolves a human search phrase ("Nothing Phone 2a", "cozy stone cottage")
 * into real, public image URLs. Implemented in the data layer with fast parallel
 * keyless image sources and multi-tier caching; returns null / empty when nothing
 * trustworthy is found.
 */
interface EntityImageResolver {
    /** Cached where possible; safe to call on every render request. */
    suspend fun resolve(query: String): String?

    /** Returns up to [count] distinct high-relevance image candidates in parallel. */
    suspend fun resolveMany(query: String, count: Int = 4): List<ImageSearchHit> {
        val single = resolve(query) ?: return emptyList()
        return listOf(ImageSearchHit(url = single, title = query))
    }
}
