package com.neuron.ai.core.integration

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** One visible interactive element indexed by Set-of-Marks (SoM). */
data class BrowserInteractiveElement(
    val id: Int,
    val tag: String,
    val role: String,
    val label: String,
    val value: String = "",
    val href: String? = null
)

enum class DownloadStatus {
    DOWNLOADING,
    COMPLETED,
    FAILED,
    CANCELLED
}

/** One tracked file download triggered either by user tap or AI `browser.download`. */
data class BrowserDownloadItem(
    val id: String,
    val url: String,
    val filename: String,
    val mimeType: String = "application/octet-stream",
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long = -1L,
    val status: DownloadStatus = DownloadStatus.DOWNLOADING,
    val localPath: String? = null,
    val error: String? = null,
    val createdAtEpochMs: Long = System.currentTimeMillis()
)

/** Immutable snapshot of the browser's current page and interactive DOM index. */
data class BrowserPage(
    val url: String,
    val title: String?,
    val readableText: String,
    val truncated: Boolean,
    val links: List<String> = emptyList(),
    val elements: List<BrowserInteractiveElement> = emptyList(),
    val scrollPercent: Int = 0,
    val tabCount: Int = 1,
    val activeTabIndex: Int = 0,
    val tabTitles: List<String> = emptyList(),
    val consoleErrors: List<String> = emptyList(),
    /** Loaded images found in the live page DOM / meta tags. */
    val images: List<com.neuron.ai.core.web.PageImage> = emptyList()
) {
    fun formatInteractiveIndex(maxItems: Int = 45): String {
        if (elements.isEmpty()) return ""
        return elements.take(maxItems).joinToString("\n") { el ->
            val vPart = if (el.value.isNotBlank()) " value=\"${el.value.take(40)}\"" else ""
            val hPart = if (!el.href.isNullOrBlank()) " -> ${el.href.take(70)}" else ""
            "[${el.id}] <${el.tag}> ${el.label}$vPart$hPart"
        }
    }
}

/** Outcome of one browser action — errors are values, never exceptions. */
sealed class BrowserResult {
    data class Success(val page: BrowserPage?, val message: String? = null) : BrowserResult()
    data class Failure(val message: String) : BrowserResult()
}

/**
 * Dual-mode live Chromium WebView browser engine: supports both AI autonomous
 * driving (Set-of-Marks element indexing, action batching, multi-tab management,
 * file downloads) and live human inspection/control inside LiveBrowserScreen.
 */
interface BrowserSession {
    val sessionId: String

    /** Current page snapshot, updated after every navigation/action. */
    val page: Flow<BrowserPage?>

    /** Live list of downloads started from this browser session. */
    val downloads: Flow<List<BrowserDownloadItem>>
        get() = flowOf(emptyList())

    /** True while the user manually paused AI control to type/tap/login. */
    val humanControlActive: Flow<Boolean>
        get() = flowOf(false)

    suspend fun navigate(url: String): BrowserResult

    /** Direct user address-bar navigation (works even while Take Control is enabled). */
    suspend fun navigateUser(url: String): BrowserResult = navigate(url)

    suspend fun readPage(maxChars: Int = 8_000): BrowserResult
    suspend fun findOnPage(query: String): BrowserResult

    /** External side effects — callers must gate these with permissions. */
    suspend fun clickElement(description: String): BrowserResult
    suspend fun typeText(description: String, text: String): BrowserResult
    suspend fun selectOption(description: String, value: String): BrowserResult
    suspend fun scroll(direction: String): BrowserResult

    /** Enhanced Set-of-Marks & multi-tab autonomous browser capabilities. */
    suspend fun clickById(id: Int): BrowserResult =
        clickElement(id.toString())

    suspend fun typeById(id: Int, text: String, pressEnter: Boolean = false): BrowserResult =
        typeText(id.toString(), text)

    suspend fun waitForContent(textOrSelector: String?, waitMs: Long = 2_000L): BrowserResult =
        readPage()

    suspend fun goBack(): BrowserResult = BrowserResult.Failure("Back navigation unavailable.")
    suspend fun goForward(): BrowserResult = BrowserResult.Failure("Forward navigation unavailable.")
    suspend fun reload(): BrowserResult = BrowserResult.Failure("Reload unavailable.")

    suspend fun manageTabs(action: String, url: String? = null, index: Int? = null): BrowserResult =
        BrowserResult.Failure("Multi-tab management unavailable.")

    suspend fun runBatch(actionsJson: String): BrowserResult =
        BrowserResult.Failure("Action batching unavailable.")

    suspend fun setDesktopMode(enabled: Boolean): BrowserResult =
        BrowserResult.Success(null, "Desktop mode updated.")

    suspend fun downloadFile(url: String, suggestedFilename: String? = null): BrowserDownloadItem =
        BrowserDownloadItem(
            id = "unsupported",
            url = url,
            filename = suggestedFilename ?: "download",
            status = DownloadStatus.FAILED,
            error = "Downloads unavailable"
        )

    fun cancelDownload(downloadId: String) {}
    fun deleteDownload(downloadId: String) {}
    fun clearCompletedDownloads() {}

    fun activeUrl(): String? = null
    fun setHumanControl(active: Boolean) {}

    /** Exposes the underlying platform WebView for live interactive rendering. */
    fun activeNativeView(): Any? = null

    fun close()
}

/**
 * Owns browser sessions keyed by conversation context. The AI browser tool
 * and live user browser screen share this single persistent session.
 */
interface BrowserManager {
    suspend fun sessionFor(contextKey: String): BrowserSession
    fun closeSession(contextKey: String)
    fun closeAll()
}
