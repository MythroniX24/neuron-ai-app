package com.neuron.ai.core.web

/**
 * Web research models (Milestone 3): a provider-agnostic search abstraction.
 * The agent's WebSearchTool depends on [SearchProvider]; adapters implement
 * real engines. No paid API is required — the default adapter works over the
 * user's own device/network.
 */

/** A user/agent search request with sensible limits. */
data class SearchQuery(
    val text: String,
    val maxResults: Int = 5,
    /** Preferred result recency window in days, when the engine supports it. */
    val recencyDays: Int? = null,
    /** Restrict results to these domains when non-empty. */
    val domains: List<String> = emptyList(),
    val language: String? = null,
    /** Engine-level safe search, honored where supported. */
    val safeSearch: Boolean = false
)

/** One organic search result. No metadata is invented — fields stay null. */
data class SearchResult(
    val title: String,
    val url: String,
    val snippet: String?,
    /** Result position in the returned ordering (1-based). */
    val position: Int,
    val domain: String? = null
)

/** Outcome of a search: results or a failure value (never throws). */
sealed class SearchResponse {
    data class Success(val query: String, val results: List<SearchResult>) : SearchResponse()
    data class Failure(val message: String) : SearchResponse()
}

/**
 * Pluggable search backend. The agent core never depends on a concrete
 * engine — swap adapters without touching AgentRuntime or the tool.
 */
interface SearchProvider {
    val id: String
    suspend fun search(query: SearchQuery): SearchResponse
}

/** One image extracted from a fetched HTML page (src / lazy-src / og:image). */
data class PageImage(
    val url: String,
    val alt: String? = null,
    val source: String? = null,
    val width: Int? = null,
    val height: Int? = null
)

/** Extracted readable text and media of one fetched page. */
data class PageContent(
    val url: String,
    val title: String?,
    val text: String,
    val truncated: Boolean,
    /** Real image URLs found in the page markup, in document order. */
    val images: List<PageImage> = emptyList()
)

/** Structured outcome for internal consumers needing HTTP error classification (e.g. watchdogs). */
sealed class PageFetchOutcome {
    data class Success(val content: PageContent) : PageFetchOutcome()
    data class HttpError(val code: Int) : PageFetchOutcome() {
        val isPermanent: Boolean get() = code in PERMANENT_CODES
    }
    data object BlockedOrInvalid : PageFetchOutcome()
    data object TransientFailure : PageFetchOutcome()

    companion object {
        private val PERMANENT_CODES = setOf(400, 401, 403, 404, 410, 451)
    }
}

/**
 * Fetches a URL and extracts readable text. Implemented by the data layer
 * (OkHttp + regex-free HTML reduction); unit tests fake it.
 */
interface PageFetcher {
    /** Returns null on blocked/invalid/unavailable pages — never throws. */
    suspend fun fetch(url: String, maxChars: Int = 8_000): PageContent?

    suspend fun fetchDetailed(url: String, maxChars: Int = 8_000): PageFetchOutcome {
        val page = fetch(url, maxChars)
        return if (page != null) PageFetchOutcome.Success(page) else PageFetchOutcome.TransientFailure
    }
}
