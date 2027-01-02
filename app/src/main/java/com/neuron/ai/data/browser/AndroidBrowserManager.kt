package com.neuron.ai.data.browser

import android.annotation.SuppressLint
import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaScannerConnection
import android.os.Environment
import android.os.Looper
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.net.toUri
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.integration.BrowserDownloadItem
import com.neuron.ai.core.integration.BrowserInteractiveElement
import com.neuron.ai.core.integration.BrowserManager
import com.neuron.ai.core.integration.BrowserPage
import com.neuron.ai.core.integration.BrowserResult
import com.neuron.ai.core.integration.BrowserSession
import com.neuron.ai.core.integration.DownloadStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.io.File
import java.util.LinkedHashMap
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Dual-mode Chromium WebView autonomous browser engine:
 * - Preserves full CDN JS/image loading while dropping known ad/tracker telemetry.
 * - Uses direct async evaluateJavascript callbacks + Set-of-Marks DOM indexing.
 * - Supports multiple shared tabs, action batching, and live user control handoff.
 */
@SuppressLint("SetJavaScriptEnabled")
class WebViewBrowserSession(
    private val context: Context,
    private val dispatchers: DispatcherProvider,
    override val sessionId: String = "browser-" + UUID.randomUUID().toString().take(8),
    baseOkHttpClient: OkHttpClient? = null
) : BrowserSession {

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val sessionScope = CoroutineScope(SupervisorJob() + dispatchers.io)
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val httpClient = (baseOkHttpClient?.newBuilder() ?: OkHttpClient.Builder())
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()
    private val tabs = mutableListOf<WebView>()
    private val tabConsoleErrors = java.util.WeakHashMap<WebView, MutableList<String>>()
    private val tabFailedRequests = java.util.WeakHashMap<WebView, MutableList<String>>()
    private val tabIntendedUrls = java.util.WeakHashMap<WebView, String>()
    private val tabMutex = Mutex()
    @Volatile
    private var activeIndex = 0
    @Volatile
    private var cachedActiveWebView: WebView? = null
    @Volatile
    private var cachedActiveUrl: String? = null
    @Volatile
    private var isPageLoading = false
    @Volatile
    private var pageLoadSeq = 0L
    @Volatile
    private var desktopMode = false
    @Volatile
    private var closed = false
    @Volatile
    private var pendingNavView: WebView? = null
    @Volatile
    private var _pendingNav: CompletableDeferred<Boolean>? = null

    private val _page = MutableStateFlow<BrowserPage?>(null)
    override val page: StateFlow<BrowserPage?> = _page.asStateFlow()

    private val _downloads = MutableStateFlow<List<BrowserDownloadItem>>(emptyList())
    override val downloads: StateFlow<List<BrowserDownloadItem>> = _downloads.asStateFlow()
    private val activeDownloadJobs = ConcurrentHashMap<String, Job>()

    private val _humanControlActive = MutableStateFlow(false)
    override val humanControlActive: StateFlow<Boolean> = _humanControlActive.asStateFlow()

    override fun setHumanControl(active: Boolean) {
        _humanControlActive.value = active
    }

    override fun activeNativeView(): Any? = if (closed) null else cachedActiveWebView

    /**
     * Thread-safe URL read: never calls WebView.getUrl() off the Android Main Looper,
     * fixing DefaultDispatcher-worker thread-affinity crashes in browser tool calls.
     */
    override fun activeUrl(): String? = cachedActiveUrl ?: _page.value?.url

    private suspend fun <T> onMainThread(block: () -> T): T =
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            withContext(dispatchers.main) { block() }
        }

    private class Bridge {
        @JavascriptInterface
        fun ping(): String = "ok"
    }

    private fun createClient(navDeferred: CompletableDeferred<Boolean>? = null): WebViewClient =
        object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val host = request?.url?.host?.lowercase() ?: return null
                return if (AD_TRACKER_HOSTS.any { blocked -> host == blocked || host.endsWith(".$blocked") }) {
                    WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                } else {
                    null
                }
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val scheme = request?.url?.scheme?.lowercase() ?: return false
                return scheme != "http" && scheme != "https" && scheme != "about"
            }

            override fun onPageStarted(view: WebView?, viewUrl: String?, favicon: Bitmap?) {
                super.onPageStarted(view, viewUrl, favicon)
                isPageLoading = true
                pageLoadSeq++
                if (view != null) {
                    tabConsoleErrors[view]?.let { list ->
                        synchronized(list) {
                            list.removeAll { it.startsWith("[LOAD ") || it.startsWith("[HTTP ") }
                        }
                    }
                    tabFailedRequests[view]?.let { list ->
                        synchronized(list) { list.clear() }
                    }
                }
                syncLiveMetadata(view, viewUrl)
            }

            override fun onPageFinished(view: WebView?, viewUrl: String?) {
                isPageLoading = false
                pageLoadSeq++
                syncLiveMetadata(view, viewUrl)
                if (pendingNavView == null || view === pendingNavView) {
                    (navDeferred ?: _pendingNav)?.complete(true)
                }
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                syncLiveMetadata(view, url)
            }

            override fun onReceivedError(
                view: WebView?,
                req: WebResourceRequest?,
                err: android.webkit.WebResourceError?
            ) {
                if (req?.isForMainFrame == true) {
                    isPageLoading = false
                    if (view != null) {
                        val list = tabConsoleErrors.getOrPut(view) { mutableListOf() }
                        synchronized(list) {
                            list.add("[LOAD ${err?.errorCode ?: -1}] ${err?.description ?: "Failed to load page"}")
                            if (list.size > 30) list.removeAt(0)
                        }
                        syncLiveMetadata(view, req.url?.toString())
                    }
                    if (pendingNavView == null || view === pendingNavView) {
                        (navDeferred ?: _pendingNav)?.complete(false)
                    }
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?
            ) {
                val status = errorResponse?.statusCode ?: 0
                if (view != null && status >= 400) {
                    val reqUrl = request?.url?.toString()?.take(180).orEmpty()
                    val reqTag = if (request?.isForMainFrame == true) "main" else "sub"
                    val summary = "[HTTP $status $reqTag] $reqUrl"
                    val failedList = tabFailedRequests.getOrPut(view) { mutableListOf() }
                    synchronized(failedList) {
                        if (!failedList.contains(summary)) failedList.add(summary)
                        if (failedList.size > 30) failedList.removeAt(0)
                    }
                    if (request?.isForMainFrame == true) {
                        val list = tabConsoleErrors.getOrPut(view) { mutableListOf() }
                        synchronized(list) {
                            list.add("[HTTP $status] ${errorResponse?.reasonPhrase ?: "Request failed"} at $reqUrl")
                            if (list.size > 30) list.removeAt(0)
                        }
                        syncLiveMetadata(view, request.url?.toString())
                    }
                }
            }
        }

    private fun syncLiveMetadata(view: WebView?, urlHint: String?) {
        val active = tabs.getOrNull(activeIndex)
        if (view != null && active != null && view !== active) return
        val targetView = view ?: active
        if (targetView != null) cachedActiveWebView = targetView
        val intended = targetView?.let { synchronized(tabIntendedUrls) { tabIntendedUrls[it] } }
        val viewUrl = targetView?.url?.takeIf { it.isNotBlank() && it != "about:blank" }
        val effectiveUrl = urlHint?.takeIf { it.isNotBlank() && it != "about:blank" }
            ?: viewUrl
            ?: intended?.takeIf { it.isNotBlank() }
            ?: if (targetView != null) "about:blank" else (_page.value?.url ?: return)
        cachedActiveUrl = effectiveUrl
        if (targetView != null && effectiveUrl != "about:blank") {
            synchronized(tabIntendedUrls) { tabIntendedUrls[targetView] = effectiveUrl }
        }
        val titles = tabs.mapIndexed { idx, wv ->
            wv.title?.takeIf { it.isNotBlank() && !it.equals("about:blank", ignoreCase = true) }
                ?: synchronized(tabIntendedUrls) { tabIntendedUrls[wv] }
                    ?.removePrefix("https://")?.removePrefix("http://")?.substringBefore("/")
                    ?.takeIf { it.isNotBlank() }
                ?: "Tab ${idx + 1}"
        }
        val prev = _page.value
        val sameTabAndUrl = prev != null &&
            prev.activeTabIndex == activeIndex &&
            prev.url == effectiveUrl
        val currentErrors = active?.let {
            synchronized(tabConsoleErrors) { tabConsoleErrors[it]?.toList() }
        }.orEmpty()
        val currentFailedReqs = active?.let {
            synchronized(tabFailedRequests) { tabFailedRequests[it]?.toList() }
        }.orEmpty()
        _page.value = BrowserPage(
            url = effectiveUrl,
            title = targetView?.title?.takeIf { it.isNotBlank() && !it.equals("about:blank", ignoreCase = true) }
                ?: if (sameTabAndUrl) prev?.title else effectiveUrl.removePrefix("https://").removePrefix("http://").substringBefore("/").ifBlank { "New Tab" },
            readableText = if (sameTabAndUrl) prev.readableText else "",
            truncated = if (sameTabAndUrl) prev.truncated else false,
            links = if (sameTabAndUrl) prev.links else emptyList(),
            elements = if (sameTabAndUrl) prev.elements else emptyList(),
            scrollPercent = if (sameTabAndUrl) prev.scrollPercent else 0,
            tabCount = tabs.size.coerceAtLeast(1),
            activeTabIndex = activeIndex.coerceIn(0, (tabs.size - 1).coerceAtLeast(0)),
            tabTitles = titles,
            consoleErrors = currentErrors,
            images = if (sameTabAndUrl) prev?.images.orEmpty() else emptyList(),
            scrollY = if (sameTabAndUrl) prev.scrollY else 0,
            maxScrollY = if (sameTabAndUrl) prev.maxScrollY else 0,
            viewportHeight = if (sameTabAndUrl) prev.viewportHeight else 0,
            contentHeight = if (sameTabAndUrl) prev.contentHeight else 0,
            modalOpen = if (sameTabAndUrl) prev.modalOpen else false,
            horizontalOverflowPx = if (sameTabAndUrl) prev.horizontalOverflowPx else 0,
            failedRequests = currentFailedReqs
        )
    }

    private fun configureWebView(wv: WebView) {
        wv.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        if (wv.width == 0 || wv.height == 0) {
            wv.layout(0, 0, 1080, 1920)
        }
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            loadsImagesAutomatically = true
            blockNetworkImage = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            useWideViewPort = true
            loadWithOverviewMode = true
            mediaPlaybackRequiresUserGesture = true
            userAgentString = if (desktopMode) DESKTOP_UA else MOBILE_UA
        }
        runCatching {
            android.webkit.CookieManager.getInstance().apply {
                setAcceptCookie(true)
                setAcceptThirdPartyCookies(wv, false)
            }
        }
        wv.addJavascriptInterface(Bridge(), "_neuronBridge")
        wv.setDownloadListener { url, _, contentDisposition, mimetype, _ ->
            if (!url.isNullOrBlank()) {
                val guessed = URLUtil.guessFileName(url, contentDisposition, mimetype)
                sessionScope.launch { downloadFile(url, guessed) }
            }
        }
        wv.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(cm: ConsoleMessage?): Boolean {
                if (cm != null && (cm.messageLevel() == ConsoleMessage.MessageLevel.ERROR || cm.messageLevel() == ConsoleMessage.MessageLevel.WARNING)) {
                    val list = tabConsoleErrors.getOrPut(wv) { mutableListOf() }
                    synchronized(list) {
                        val entry = "[${cm.messageLevel().name}] ${cm.message()} (line ${cm.lineNumber()})"
                        list.add(entry)
                        if (list.size > 30) list.removeAt(0)
                    }
                }
                return true
            }
        }
        wv.webViewClient = createClient()
    }

    private suspend fun ensureActiveTab(): WebView? = onMainThread {
        if (closed) return@onMainThread null
        if (tabs.isNotEmpty()) {
            val current = tabs[activeIndex.coerceIn(0, tabs.lastIndex)]
            cachedActiveWebView = current
            return@onMainThread current
        }
        runCatching {
            WebView(context).also { wv ->
                configureWebView(wv)
                tabs += wv
                activeIndex = 0
                cachedActiveWebView = wv
            }
        }.getOrNull()
    }

    private suspend fun evalJs(script: String, timeoutMs: Long = 6_000L): String? {
        val latch = CompletableDeferred<String?>()
        onMainThread {
            val wv = tabs.getOrNull(activeIndex)
            if (wv == null) {
                latch.complete(null)
            } else {
                runCatching {
                    wv.evaluateJavascript(script) { raw -> latch.complete(raw) }
                }.onFailure { latch.complete(null) }
            }
        }
        val raw = withTimeoutOrNull(timeoutMs) { latch.await() } ?: return null
        return decodeEvalResult(raw)
    }

    private fun decodeEvalResult(raw: String?): String? {
        if (raw == null || raw == "null") return null
        return runCatching {
            val el = json.parseToJsonElement(raw)
            if (el is JsonPrimitive) el.content else raw
        }.getOrDefault(raw)
    }

    private suspend fun snapshot(maxChars: Int, indexOnly: Boolean = false): BrowserPage? {
        val wv = onMainThread { tabs.getOrNull(activeIndex) } ?: return null
        val script = BrowserDomScripts.snapshotScript(maxChars, indexOnly = indexOnly)
        val rawJson = evalJs(script, timeoutMs = 6_000L) ?: return null
        val obj = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return null
        val parsedElements = (obj["elements"] as? JsonArray)?.mapNotNull { item ->
            val eObj = item as? JsonObject ?: return@mapNotNull null
            BrowserInteractiveElement(
                id = (eObj["id"] as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null,
                tag = (eObj["tag"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                role = (eObj["role"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                label = (eObj["label"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                value = (eObj["value"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                href = (eObj["href"] as? JsonPrimitive)?.contentOrNull,
                selector = (eObj["selector"] as? JsonPrimitive)?.contentOrNull,
                disabled = (eObj["disabled"] as? JsonPrimitive)?.booleanOrNull ?: false,
                checked = (eObj["checked"] as? JsonPrimitive)?.booleanOrNull
            )
        }.orEmpty()
        val links = (obj["links"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            ?.distinct()
            .orEmpty()
        val parsedImages = (obj["images"] as? JsonArray)?.mapNotNull { item ->
            val imgObj = item as? JsonObject ?: return@mapNotNull null
            val url = (imgObj["url"] as? JsonPrimitive)?.contentOrNull?.trim()
                ?.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
                ?: return@mapNotNull null
            com.neuron.ai.core.web.PageImage(
                url = url,
                alt = (imgObj["alt"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() },
                source = (imgObj["source"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() },
                width = (imgObj["width"] as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 },
                height = (imgObj["height"] as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 }
            )
        }.orEmpty()

        val (activeAtEnd, tabTitles, fallbackUrl) = onMainThread {
            val isSame = tabs.getOrNull(activeIndex) === wv
            val titles = tabs.mapIndexed { idx, view ->
                view.title?.takeIf { it.isNotBlank() && !it.equals("about:blank", ignoreCase = true) }
                    ?: synchronized(tabIntendedUrls) { tabIntendedUrls[view] }
                        ?.removePrefix("https://")?.removePrefix("http://")?.substringBefore("/")
                        ?.takeIf { it.isNotBlank() }
                    ?: "Tab ${idx + 1}"
            }
            val fbUrl = wv.url?.takeIf { it.isNotBlank() && it != "about:blank" }
                ?: synchronized(tabIntendedUrls) { tabIntendedUrls[wv] }
                ?: "about:blank"
            Triple(isSame, titles, fbUrl)
        }
        val prev = _page.value
        val text = if (indexOnly) prev?.readableText.orEmpty() else (obj["text"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val jsErrors = (obj["jsErrors"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            .orEmpty()
        val errors = synchronized(tabConsoleErrors) {
            (tabConsoleErrors[wv]?.toList().orEmpty() + jsErrors).distinct().takeLast(30)
        }
        val failedReqs = synchronized(tabFailedRequests) {
            tabFailedRequests[wv]?.toList().orEmpty()
        }
        val resolvedUrl = (obj["url"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            .takeIf { it.isNotBlank() && it != "about:blank" }
            ?: fallbackUrl
        val snap = BrowserPage(
            url = resolvedUrl,
            title = (obj["title"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: prev?.title,
            readableText = text,
            truncated = if (indexOnly) (prev?.truncated ?: false) else text.length >= maxChars,
            links = if (indexOnly) prev?.links.orEmpty() else links,
            elements = parsedElements,
            scrollPercent = (obj["scrollPct"] as? JsonPrimitive)?.intOrNull ?: 0,
            tabCount = tabTitles.size.coerceAtLeast(1),
            activeTabIndex = activeIndex,
            tabTitles = tabTitles,
            consoleErrors = errors,
            images = if (indexOnly) prev?.images.orEmpty() else parsedImages,
            scrollY = (obj["scrollY"] as? JsonPrimitive)?.intOrNull ?: 0,
            maxScrollY = (obj["maxScrollY"] as? JsonPrimitive)?.intOrNull ?: 0,
            viewportHeight = (obj["viewportHeight"] as? JsonPrimitive)?.intOrNull ?: 0,
            contentHeight = (obj["contentHeight"] as? JsonPrimitive)?.intOrNull ?: 0,
            modalOpen = (obj["modalOpen"] as? JsonPrimitive)?.booleanOrNull ?: false,
            horizontalOverflowPx = (obj["horizontalOverflowPx"] as? JsonPrimitive)?.intOrNull ?: 0,
            failedRequests = failedReqs
        )
        if (activeAtEnd) {
            cachedActiveUrl = resolvedUrl
            _page.value = snap
        }
        return snap
    }

    override suspend fun navigate(url: String): BrowserResult = navigateInternal(url, byUser = false)

    override suspend fun navigateUser(url: String): BrowserResult = navigateInternal(url, byUser = true)

    private fun normalizeNavUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        return when {
            Regex("(?i)^https?://").containsMatchIn(trimmed) -> trimmed
            Regex("(?i)^(localhost|127\\.0\\.0\\.1|0\\.0\\.0\\.0)(:\\d+)?(/.*)?$").matches(trimmed) -> "http://$trimmed"
            else -> trimmed
        }
    }

    private suspend fun navigateInternal(rawUrl: String, byUser: Boolean, skipSnapshot: Boolean = false): BrowserResult {
        val url = normalizeNavUrl(rawUrl)
        if (!Regex("(?i)^https?://").containsMatchIn(url)) {
            return BrowserResult.Failure("Only http(s) URLs can be opened.")
        }
        if (!byUser && _humanControlActive.value) {
            return BrowserResult.Failure("User paused AI control for manual interaction. Resume AI first.")
        }
        val wv = ensureActiveTab() ?: return BrowserResult.Failure("Browser engine unavailable on this device.")
        synchronized(tabConsoleErrors) { tabConsoleErrors[wv]?.clear() }
        synchronized(tabIntendedUrls) { tabIntendedUrls[wv] = url }
        cachedActiveUrl = url
        val navDeferred = CompletableDeferred<Boolean>()
        onMainThread {
            pendingNavView = wv
            _pendingNav = navDeferred
            syncLiveMetadata(wv, url)
            wv.loadUrl(url)
        }
        val ok = try {
            withTimeoutOrNull(18_000L) { navDeferred.await() } ?: false
        } finally {
            if (_pendingNav === navDeferred) {
                _pendingNav = null
                pendingNavView = null
            }
        }
        if (!ok) return BrowserResult.Failure("Page failed to load or timed out.")
        kotlinx.coroutines.delay(120)
        val snap = snapshot(if (skipSnapshot) 0 else 8_000, indexOnly = skipSnapshot)
        return BrowserResult.Success(snap)
    }

    override suspend fun readPage(maxChars: Int): BrowserResult {
        val snap = snapshot(maxChars) ?: return BrowserResult.Failure("No page is loaded.")
        return BrowserResult.Success(snap)
    }

    override suspend fun findOnPage(query: String): BrowserResult {
        val snap = snapshot(14_000) ?: return BrowserResult.Failure("No page is loaded.")
        val q = query.lowercase()
        val hits = snap.readableText.lines().filter { q in it.lowercase() }.take(12)
        return if (hits.isEmpty()) {
            BrowserResult.Failure("\"$query\" not found on the current page.")
        } else {
            BrowserResult.Success(snap, "Found ${hits.size} matching line(s):\n" + hits.joinToString("\n") { it.take(200) })
        }
    }

    /** Event-driven settle after an interactive action (waits full navigation if one started, else brief SPA tick). */
    private suspend fun awaitAfterAction(seqBefore: Long, quickMs: Long = 100L) {
        kotlinx.coroutines.delay(quickMs.coerceAtLeast(40L))
        if (isPageLoading || pageLoadSeq != seqBefore) {
            val deadline = System.currentTimeMillis() + 8_000L
            while (isPageLoading && System.currentTimeMillis() < deadline) {
                kotlinx.coroutines.delay(60L)
            }
            kotlinx.coroutines.delay(80L)
        }
    }

    private suspend fun clickInternal(
        id: Int? = null,
        selector: String? = null,
        description: String? = null,
        count: Int = 1,
        captureSnapshot: Boolean = true
    ): BrowserResult {
        if (_humanControlActive.value) return BrowserResult.Failure("Paused for manual control.")
        val seqBefore = pageLoadSeq
        val res = evalJs(BrowserDomScripts.clickScript(id, selector, description, count))
            ?: return BrowserResult.Failure("Click timed out (no active page).")
        if (res.startsWith("DISABLED:")) {
            return BrowserResult.Failure("Target element is disabled (${res.removePrefix("DISABLED:")}).")
        }
        if (res == "NOT_FOUND" || res.startsWith("ERR:")) {
            val targetLabel = id?.let { "[$it]" } ?: selector ?: description ?: "target"
            return BrowserResult.Failure("Element $targetLabel not found on current page ($res).")
        }
        awaitAfterAction(seqBefore, quickMs = 110L)
        val snap = snapshot(if (captureSnapshot) 6_000 else 0, indexOnly = !captureSnapshot)
        return BrowserResult.Success(snap, "Clicked ${res.removePrefix("CLICKED:")}.")
    }

    override suspend fun clickById(id: Int): BrowserResult = clickInternal(id = id)

    override suspend fun clickElement(description: String): BrowserResult {
        description.trim().toIntOrNull()?.let { return clickInternal(id = it) }
        return clickInternal(description = description)
    }

    override suspend fun clickAdvanced(
        id: Int?,
        selector: String?,
        description: String?,
        count: Int
    ): BrowserResult = clickInternal(id = id, selector = selector, description = description, count = count)

    private suspend fun typeInternal(
        id: Int? = null,
        selector: String? = null,
        description: String? = null,
        text: String,
        clear: Boolean = true,
        pressEnter: Boolean = false,
        captureSnapshot: Boolean = true
    ): BrowserResult {
        if (_humanControlActive.value) return BrowserResult.Failure("Paused for manual control.")
        val seqBefore = pageLoadSeq
        val res = evalJs(BrowserDomScripts.typeScript(id, selector, description, text, clear, pressEnter))
            ?: return BrowserResult.Failure("Type timed out (no active page).")
        if (res.startsWith("DISABLED:")) {
            return BrowserResult.Failure("Input element is disabled or readonly (${res.removePrefix("DISABLED:")}).")
        }
        if (res != "TYPED") {
            val targetLabel = id?.let { "[$it]" } ?: selector ?: description ?: "input"
            return BrowserResult.Failure("Input $targetLabel not found ($res).")
        }
        awaitAfterAction(seqBefore, quickMs = if (pressEnter) 250L else 60L)
        val snap = snapshot(if (captureSnapshot) 5_000 else 0, indexOnly = !captureSnapshot)
        return BrowserResult.Success(snap, "Typed into ${id?.let { "[$it]" } ?: selector ?: description}" + if (pressEnter) " and submitted." else ".")
    }

    override suspend fun typeById(id: Int, text: String, pressEnter: Boolean): BrowserResult =
        typeInternal(id = id, text = text, pressEnter = pressEnter)

    override suspend fun typeText(description: String, text: String): BrowserResult {
        description.trim().toIntOrNull()?.let { return typeInternal(id = it, text = text) }
        return typeInternal(description = description, text = text)
    }

    override suspend fun typeAdvanced(
        id: Int?,
        selector: String?,
        description: String?,
        text: String,
        clear: Boolean,
        pressEnter: Boolean
    ): BrowserResult = typeInternal(id = id, selector = selector, description = description, text = text, clear = clear, pressEnter = pressEnter)

    private suspend fun selectInternal(
        id: Int? = null,
        selector: String? = null,
        description: String? = null,
        value: String,
        captureSnapshot: Boolean = true
    ): BrowserResult {
        val res = evalJs(BrowserDomScripts.selectScript(id, selector, description, value))
        return when (res) {
            "SELECTED" -> BrowserResult.Success(snapshot(if (captureSnapshot) 5_000 else 0, indexOnly = !captureSnapshot), "Selected \"$value\".")
            "NO_OPTION" -> BrowserResult.Failure("Option \"$value\" not found.")
            else -> BrowserResult.Failure("Dropdown not found (${description ?: selector ?: id}).")
        }
    }

    override suspend fun selectOption(description: String, value: String): BrowserResult =
        selectInternal(id = description.trim().toIntOrNull(), description = description, value = value)

    override suspend fun selectAdvanced(
        id: Int?,
        selector: String?,
        description: String?,
        value: String
    ): BrowserResult = selectInternal(id = id, selector = selector, description = description, value = value)

    override suspend fun hoverElement(id: Int?, selector: String?, description: String?): BrowserResult {
        if (_humanControlActive.value) return BrowserResult.Failure("Paused for manual control.")
        val res = evalJs(BrowserDomScripts.hoverScript(id, selector, description))
        if (res != "HOVERED") return BrowserResult.Failure("Hover target not found.")
        kotlinx.coroutines.delay(90)
        return BrowserResult.Success(snapshot(5_000), "Hovered element.")
    }

    override suspend fun pressKey(key: String, id: Int?, selector: String?, description: String?): BrowserResult {
        if (_humanControlActive.value) return BrowserResult.Failure("Paused for manual control.")
        val seqBefore = pageLoadSeq
        val res = evalJs(BrowserDomScripts.pressKeyScript(key, id, selector, description))
        if (res != "PRESSED") return BrowserResult.Failure("Key press failed: $res")
        awaitAfterAction(seqBefore, quickMs = 100L)
        return BrowserResult.Success(snapshot(5_000), "Pressed key '$key'.")
    }

    private suspend fun awaitScrollSettle(capMs: Long = 550L) {
        val probeJs = BrowserDomScripts.scrollSettleProbeJs()
        val deadline = System.currentTimeMillis() + capMs
        var prev = evalJs(probeJs, timeoutMs = 1_500L)
        var still = 0
        while (System.currentTimeMillis() < deadline) {
            kotlinx.coroutines.delay(45L)
            val now = evalJs(probeJs, timeoutMs = 1_500L)
            if (now == prev) {
                still++
                if (still >= 2) break
            } else {
                still = 0
                prev = now
            }
        }
    }

    private suspend fun scrollInternal(spec: BrowserAutomationCore.ScrollSpec, captureSnapshot: Boolean = true): BrowserResult {
        val raw = evalJs(BrowserDomScripts.scrollScript(spec), timeoutMs = 4_000L)
            ?: return BrowserResult.Failure("Scroll timed out.")
        val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
        val err = (obj?.get("error") as? JsonPrimitive)?.contentOrNull
        if (!err.isNullOrBlank()) return BrowserResult.Failure(err)
        awaitScrollSettle(capMs = if (spec.smooth) 700L else 220L)
        val scrollY = (obj?.get("scrollY") as? JsonPrimitive)?.intOrNull ?: 0
        val maxScrollY = (obj?.get("maxScrollY") as? JsonPrimitive)?.intOrNull ?: 0
        val pct = (obj?.get("scrollPct") as? JsonPrimitive)?.intOrNull ?: 0
        val atBottom = (obj?.get("atBottom") as? JsonPrimitive)?.booleanOrNull ?: false
        val msg = "Scrolled (${spec.direction ?: spec.toText ?: spec.pixels?.let { "${it}px" } ?: spec.percent?.let { "$it%" } ?: spec.pages?.let { "${it}p" } ?: "down"}): y=${scrollY}/${maxScrollY}px ($pct%, atBottom=$atBottom)."
        return BrowserResult.Success(snapshot(if (captureSnapshot) 6_000 else 0, indexOnly = !captureSnapshot), msg)
    }

    override suspend fun scroll(direction: String): BrowserResult =
        scrollInternal(BrowserAutomationCore.ScrollSpec(direction = direction))

    override suspend fun scrollAdvanced(
        direction: String?,
        pixels: Int?,
        percent: Int?,
        pages: Double?,
        toId: Int?,
        toSelector: String?,
        toText: String?,
        containerSelector: String?,
        smooth: Boolean
    ): BrowserResult = scrollInternal(
        BrowserAutomationCore.ScrollSpec(
            direction = direction,
            pixels = pixels,
            percent = percent,
            pages = pages,
            toId = toId,
            toSelector = toSelector,
            toText = toText,
            containerSelector = containerSelector,
            smooth = smooth
        )
    )

    private suspend fun awaitDomIdle(capMs: Long = 3_000L, quietMs: Long = 320L) {
        val deadline = System.currentTimeMillis() + capMs.coerceIn(200L, 10_000L)
        var lastSig = evalJs(BrowserDomScripts.scrollSettleProbeJs(), timeoutMs = 1_500L)
        var lastChangeAt = System.currentTimeMillis()
        while (System.currentTimeMillis() < deadline) {
            kotlinx.coroutines.delay(90L)
            if (isPageLoading) {
                lastChangeAt = System.currentTimeMillis()
                continue
            }
            val nowSig = evalJs(BrowserDomScripts.scrollSettleProbeJs(), timeoutMs = 1_500L)
            if (nowSig != lastSig) {
                lastSig = nowSig
                lastChangeAt = System.currentTimeMillis()
            } else if (System.currentTimeMillis() - lastChangeAt >= quietMs) {
                break
            }
        }
    }

    private suspend fun awaitConditionInternal(
        urlContains: String? = null,
        text: String? = null,
        textGone: String? = null,
        selector: String? = null,
        idle: Boolean = false,
        waitMs: Long = 5_000L,
        captureSnapshot: Boolean = true
    ): BrowserResult {
        val hasPredicate = !urlContains.isNullOrBlank() || !text.isNullOrBlank() ||
            !textGone.isNullOrBlank() || !selector.isNullOrBlank()
        val budget = waitMs.coerceIn(80L, 25_000L)

        if (!hasPredicate && !idle) {
            kotlinx.coroutines.delay(budget)
            return BrowserResult.Success(
                if (captureSnapshot) snapshot(6_000) else _page.value,
                "Waited ${budget}ms."
            )
        }

        if (hasPredicate) {
            val checkJs = BrowserDomScripts.checkConditionScript(urlContains, text, textGone, selector)
            val deadline = System.currentTimeMillis() + budget
            var lastReason = "timeout"
            while (true) {
                val res = evalJs(checkJs, timeoutMs = 2_000L)
                if (res == "READY") break
                if (!res.isNullOrBlank()) lastReason = res.removePrefix("WAIT:")
                if (System.currentTimeMillis() >= deadline) {
                    val targetDesc = listOfNotNull(
                        urlContains?.let { "url~='$it'" },
                        text?.let { "text='$it'" },
                        textGone?.let { "textGone='$it'" },
                        selector?.let { "selector='$it'" }
                    ).joinToString(", ")
                    return BrowserResult.Failure("Timed out after ${budget}ms waiting for [$targetDesc] (last: $lastReason).")
                }
                kotlinx.coroutines.delay(90L)
            }
        }

        if (idle) {
            awaitDomIdle(capMs = budget.coerceAtMost(4_000L))
        }

        val snap = snapshot(if (captureSnapshot) 6_000 else 0, indexOnly = !captureSnapshot)
        return BrowserResult.Success(snap, "Condition met.")
    }

    override suspend fun waitForContent(textOrSelector: String?, waitMs: Long): BrowserResult {
        val looksLikeSelector = textOrSelector != null &&
            (textOrSelector.startsWith("#") || textOrSelector.startsWith(".") || textOrSelector.contains("["))
        return awaitConditionInternal(
            text = if (!looksLikeSelector) textOrSelector else null,
            selector = if (looksLikeSelector) textOrSelector else null,
            waitMs = waitMs
        )
    }

    override suspend fun waitForCondition(
        urlContains: String?,
        text: String?,
        textGone: String?,
        selector: String?,
        idle: Boolean,
        waitMs: Long
    ): BrowserResult = awaitConditionInternal(
        urlContains = urlContains,
        text = text,
        textGone = textGone,
        selector = selector,
        idle = idle,
        waitMs = waitMs
    )

    override suspend fun goBack(): BrowserResult {
        val moved = onMainThread {
            val wv = tabs.getOrNull(activeIndex) ?: return@onMainThread null
            if (wv.canGoBack()) {
                pageLoadSeq++
                wv.goBack()
                true
            } else {
                false
            }
        } ?: return BrowserResult.Failure("No active tab.")
        if (!moved) return BrowserResult.Failure("Cannot go back.")
        kotlinx.coroutines.delay(300)
        return BrowserResult.Success(snapshot(5_000), "Navigated back.")
    }

    override suspend fun goForward(): BrowserResult {
        val moved = onMainThread {
            val wv = tabs.getOrNull(activeIndex) ?: return@onMainThread null
            if (wv.canGoForward()) {
                pageLoadSeq++
                wv.goForward()
                true
            } else {
                false
            }
        } ?: return BrowserResult.Failure("No active tab.")
        if (!moved) return BrowserResult.Failure("Cannot go forward.")
        kotlinx.coroutines.delay(300)
        return BrowserResult.Success(snapshot(5_000), "Navigated forward.")
    }

    override suspend fun reload(): BrowserResult {
        val navDeferred = CompletableDeferred<Boolean>()
        val hasTab = onMainThread {
            val wv = tabs.getOrNull(activeIndex) ?: return@onMainThread false
            pendingNavView = wv
            _pendingNav = navDeferred
            wv.reload()
            true
        }
        if (!hasTab) return BrowserResult.Failure("No active tab.")
        try {
            withTimeoutOrNull(10_000L) { navDeferred.await() }
        } finally {
            if (_pendingNav === navDeferred) {
                _pendingNav = null
                pendingNavView = null
            }
        }
        kotlinx.coroutines.delay(150)
        return BrowserResult.Success(snapshot(5_000), "Page reloaded.")
    }

    override suspend fun manageTabs(action: String, url: String?, index: Int?): BrowserResult = tabMutex.withLock {
        when (action.lowercase().trim()) {
            "new" -> {
                val newUrl = url?.trim()?.takeIf { it.isNotBlank() }?.let(::normalizeNavUrl)
                onMainThread {
                    val wv = WebView(context).also { configureWebView(it) }
                    if (newUrl != null) {
                        synchronized(tabIntendedUrls) { tabIntendedUrls[wv] = newUrl }
                    }
                    tabs += wv
                    activeIndex = tabs.lastIndex
                    cachedActiveWebView = wv
                    syncLiveMetadata(wv, newUrl ?: "about:blank")
                }
                if (newUrl != null) return@withLock navigateInternal(newUrl, byUser = false)
                return@withLock BrowserResult.Success(snapshot(3_000), "Opened tab #${activeIndex + 1}.")
            }
            "switch" -> {
                val target = index ?: return@withLock BrowserResult.Failure("Provide tab index.")
                val valid = onMainThread {
                    if (target !in tabs.indices) {
                        false
                    } else {
                        activeIndex = target
                        val wv = tabs[target]
                        cachedActiveWebView = wv
                        val intended = synchronized(tabIntendedUrls) { tabIntendedUrls[wv] }
                        syncLiveMetadata(wv, wv.url?.takeIf { it.isNotBlank() && it != "about:blank" } ?: intended)
                        wv.onResume()
                        wv.invalidate()
                        true
                    }
                }
                if (!valid) return@withLock BrowserResult.Failure("Invalid tab index $target (0..${tabs.lastIndex}).")
                return@withLock BrowserResult.Success(snapshot(6_000), "Switched to tab #${target + 1}.")
            }
            "close" -> {
                val target = onMainThread {
                    if (tabs.isEmpty()) return@onMainThread -1
                    (index ?: activeIndex).coerceIn(0, tabs.lastIndex)
                }
                if (target < 0) return@withLock BrowserResult.Failure("No tabs open.")
                val wasLastTab = onMainThread {
                    val wasLast = tabs.size <= 1
                    runCatching {
                        val removed = tabs.removeAt(target)
                        synchronized(tabConsoleErrors) { tabConsoleErrors.remove(removed) }
                        synchronized(tabIntendedUrls) { tabIntendedUrls.remove(removed) }
                        (removed.parent as? ViewGroup)?.removeView(removed)
                        removed.stopLoading()
                        removed.destroy()
                        if (tabs.isEmpty()) {
                            val fresh = WebView(context).also { configureWebView(it) }
                            synchronized(tabIntendedUrls) { tabIntendedUrls[fresh] = "https://duckduckgo.com" }
                            tabs += fresh
                            activeIndex = 0
                            cachedActiveWebView = fresh
                            fresh.loadUrl("https://duckduckgo.com")
                            syncLiveMetadata(fresh, "https://duckduckgo.com")
                        } else {
                            activeIndex = when {
                                target < activeIndex -> (activeIndex - 1).coerceIn(0, tabs.lastIndex)
                                else -> activeIndex.coerceIn(0, tabs.lastIndex)
                            }
                            val activeWv = tabs.getOrNull(activeIndex)
                            cachedActiveWebView = activeWv
                            val intended = activeWv?.let { synchronized(tabIntendedUrls) { tabIntendedUrls[it] } }
                            syncLiveMetadata(activeWv, activeWv?.url?.takeIf { it.isNotBlank() && it != "about:blank" } ?: intended)
                        }
                    }
                    wasLast
                }
                return@withLock if (wasLastTab) {
                    BrowserResult.Success(snapshot(3_000), "Closed tab and opened a clean tab.")
                } else {
                    BrowserResult.Success(snapshot(5_000), "Closed tab #${target + 1}.")
                }
            }
            else -> {
                val snap = snapshot(4_000)
                return@withLock BrowserResult.Success(
                    snap,
                    "Tabs (${snap?.tabCount ?: 0}): " + snap?.tabTitles.orEmpty().mapIndexed { i, t ->
                        if (i == activeIndex) "*[${i}] $t" else "[$i] $t"
                    }.joinToString(" | ")
                )
            }
        }
    }

    override suspend fun runBatch(actionsJson: String): BrowserResult {
        val steps = BrowserAutomationCore.parseBatchSteps(actionsJson, maxSteps = 25)
            ?: return BrowserResult.Failure("Provide JSON array of steps for browser.batch.")
        if (steps.isEmpty()) return BrowserResult.Failure("No valid steps provided in browser.batch.")
        val logs = mutableListOf<String>()

        for ((idx, step) in steps.withIndex()) {
            val res = executeSingleBatchStep(step)
            when (res) {
                is BrowserResult.Success -> {
                    logs += "#${idx + 1} ${step.action}: ${res.message ?: "ok"}"
                    if (step.delayAfterMs > 0L) kotlinx.coroutines.delay(step.delayAfterMs)
                }
                is BrowserResult.Failure -> {
                    if (step.optional) {
                        logs += "#${idx + 1} ${step.action} (optional skipped): ${res.message}"
                    } else {
                        val partialSnap = snapshot(4_000)
                        return BrowserResult.Failure(
                            "Batch stopped at step #${idx + 1} ('${step.action}'): ${res.message}\nCompleted:\n${logs.joinToString("\n")}" +
                                (partialSnap?.url?.let { "\nCurrent URL: $it" } ?: "")
                        )
                    }
                }
            }
        }
        val finalSnap = snapshot(7_000)
        return BrowserResult.Success(finalSnap, "Executed ${logs.size} step(s):\n${logs.joinToString("\n")}")
    }

    private suspend fun executeSingleBatchStep(step: BrowserAutomationCore.BatchStepSpec): BrowserResult {
        if (step.delayBeforeMs > 0L) kotlinx.coroutines.delay(step.delayBeforeMs)

        // Pre-step trigger condition (for click/type/select/scroll/wait_and_click/wait_and_type)
        val hasPreWait = !step.whenUrl.isNullOrBlank() || !step.whenText.isNullOrBlank() ||
            !step.whenTextGone.isNullOrBlank() || !step.whenSelector.isNullOrBlank() || step.waitIdle
        if (hasPreWait && step.action != "wait" && step.action != "wait_for_url") {
            val condRes = awaitConditionInternal(
                urlContains = step.whenUrl,
                text = step.whenText,
                textGone = step.whenTextGone,
                selector = step.whenSelector,
                idle = step.waitIdle,
                waitMs = step.timeoutMs,
                captureSnapshot = false
            )
            if (condRes is BrowserResult.Failure) return condRes
            snapshot(0, indexOnly = true)
        }

        return when (step.action) {
            "open", "navigate" -> navigateInternal(step.url.orEmpty(), byUser = false, skipSnapshot = true)
            "click", "wait_and_click" -> clickInternal(
                id = step.id ?: step.description?.trim()?.toIntOrNull(),
                selector = step.selector,
                description = step.description,
                count = step.count,
                captureSnapshot = false
            )
            "multi_click" -> {
                if (step.clickTargets.isEmpty()) return BrowserResult.Failure("multi_click requires non-empty 'targets' array.")
                var count = 0
                for (t in step.clickTargets) {
                    val r = clickInternal(
                        id = t.id ?: t.description?.trim()?.toIntOrNull(),
                        selector = t.selector,
                        description = t.description,
                        count = t.count,
                        captureSnapshot = false
                    )
                    if (r is BrowserResult.Failure) return r
                    count++
                    if (t.delayAfterMs > 0L) kotlinx.coroutines.delay(t.delayAfterMs)
                }
                BrowserResult.Success(null, "Clicked $count target(s)")
            }
            "type", "fill", "wait_and_type" -> typeInternal(
                id = step.id ?: step.description?.trim()?.toIntOrNull(),
                selector = step.selector,
                description = step.description,
                text = step.text.orEmpty(),
                clear = step.clear,
                pressEnter = step.submit,
                captureSnapshot = false
            )
            "fill_form" -> {
                if (step.formFields.isEmpty()) return BrowserResult.Failure("fill_form requires non-empty 'fields' array.")
                var filled = 0
                for (f in step.formFields) {
                    val r = typeInternal(
                        id = f.id ?: f.description?.trim()?.toIntOrNull(),
                        selector = f.selector,
                        description = f.description,
                        text = f.value,
                        clear = f.clear,
                        pressEnter = false,
                        captureSnapshot = false
                    )
                    if (r is BrowserResult.Failure) return r
                    filled++
                }
                step.submitTarget?.let { st ->
                    val clickRes = clickInternal(
                        id = st.id ?: st.description?.trim()?.toIntOrNull(),
                        selector = st.selector,
                        description = st.description,
                        captureSnapshot = false
                    )
                    if (clickRes is BrowserResult.Failure) return clickRes
                }
                BrowserResult.Success(null, "Filled $filled field(s)" + if (step.submitTarget != null) " and submitted" else "")
            }
            "select" -> selectInternal(
                id = step.id ?: step.description?.trim()?.toIntOrNull(),
                selector = step.selector,
                description = step.description,
                value = step.value.orEmpty(),
                captureSnapshot = false
            )
            "hover" -> hoverElement(step.id, step.selector, step.description)
            "press", "key" -> pressKey(step.key ?: "Enter", step.id, step.selector, step.description)
            "scroll" -> scrollInternal(step.scroll ?: BrowserAutomationCore.ScrollSpec(direction = "down"), captureSnapshot = false)
            "wait", "wait_for_url" -> awaitConditionInternal(
                urlContains = step.whenUrl ?: step.url,
                text = step.whenText ?: step.text,
                textGone = step.whenTextGone,
                selector = step.whenSelector ?: step.selector,
                idle = step.waitIdle,
                waitMs = step.timeoutMs,
                captureSnapshot = false
            )
            "back" -> goBack()
            "forward" -> goForward()
            "reload" -> reload()
            "read", "snapshot" -> {
                snapshot(6_000, indexOnly = false)
                BrowserResult.Success(null, "Refreshed snapshot")
            }
            "eval", "js" -> {
                val rawScript = step.script ?: return BrowserResult.Failure("Missing script for 'eval'.")
                val evalOut = evalJs("(function(){ try { var r = (function(){ return ($rawScript); })(); return r == null ? 'null' : String(r); } catch (e) { return 'ERR:' + e.message; } })()")
                    ?: return BrowserResult.Failure("Script timed out.")
                if (evalOut.startsWith("ERR:")) BrowserResult.Failure(evalOut) else BrowserResult.Success(null, "eval=$evalOut")
            }
            else -> BrowserResult.Failure("Unknown batch action: ${step.action}")
        }
    }

    override suspend fun setDesktopMode(enabled: Boolean): BrowserResult {
        desktopMode = enabled
        onMainThread {
            tabs.forEach { wv ->
                wv.settings.userAgentString = if (enabled) DESKTOP_UA else MOBILE_UA
            }
        }
        return reload()
    }

    override suspend fun downloadFile(url: String, suggestedFilename: String?): BrowserDownloadItem {
        if (!Regex("(?i)^https?://").containsMatchIn(url)) {
            return BrowserDownloadItem(
                id = UUID.randomUUID().toString().take(8),
                url = url,
                filename = suggestedFilename ?: "download",
                status = DownloadStatus.FAILED,
                error = "Only http(s) URLs can be downloaded."
            )
        }
        val safeName = sanitizeFilename(
            suggestedFilename?.takeIf { it.isNotBlank() }
                ?: URLUtil.guessFileName(url, null, null).ifBlank { "download-${System.currentTimeMillis()}" }
        )
        val id = UUID.randomUUID().toString().take(8)
        val initial = BrowserDownloadItem(
            id = id,
            url = url,
            filename = safeName,
            status = DownloadStatus.DOWNLOADING
        )
        upsertDownload(initial)

        val finished = CompletableDeferred<BrowserDownloadItem>()
        val job = sessionScope.launch {
            val outDir = resolveDownloadDirectory()
            val targetFile = deduplicateTarget(outDir, safeName)
            val result = runCatching {
                val reqBuilder = Request.Builder()
                    .url(url)
                    .header("User-Agent", if (desktopMode) DESKTOP_UA else MOBILE_UA)
                runCatching { CookieManager.getInstance().getCookie(url) }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?.let { reqBuilder.header("Cookie", it) }

                httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    val body = resp.body ?: error("Empty response body")
                    val total = body.contentLength()
                    val mime = resp.header("Content-Type")?.substringBefore(';')?.trim() ?: "application/octet-stream"
                    val headerFilename = resp.header("Content-Disposition")
                        ?.let { cd -> URLUtil.guessFileName(url, cd, mime) }
                        ?.takeIf { it.isNotBlank() && suggestedFilename.isNullOrBlank() }
                    val finalFile = if (headerFilename != null && headerFilename != safeName) {
                        deduplicateTarget(outDir, sanitizeFilename(headerFilename))
                    } else targetFile

                    var written = 0L
                    var lastEmit = 0L
                    body.byteStream().use { input ->
                        finalFile.outputStream().use { out ->
                            val buf = ByteArray(16 * 1024)
                            while (true) {
                                val read = input.read(buf)
                                if (read < 0) break
                                out.write(buf, 0, read)
                                written += read
                                val now = System.currentTimeMillis()
                                if (now - lastEmit > 250L) {
                                    lastEmit = now
                                    upsertDownload(
                                        initial.copy(
                                            filename = finalFile.name,
                                            mimeType = mime,
                                            bytesDownloaded = written,
                                            totalBytes = total,
                                            localPath = finalFile.absolutePath
                                        )
                                    )
                                }
                            }
                        }
                    }
                    runCatching {
                        MediaScannerConnection.scanFile(context, arrayOf(finalFile.absolutePath), arrayOf(mime), null)
                    }
                    initial.copy(
                        filename = finalFile.name,
                        mimeType = mime,
                        bytesDownloaded = written,
                        totalBytes = if (total > 0) total else written,
                        status = DownloadStatus.COMPLETED,
                        localPath = finalFile.absolutePath
                    )
                }
            }.getOrElse { err ->
                initial.copy(
                    status = DownloadStatus.FAILED,
                    error = err.message ?: "Download failed"
                )
            }
            upsertDownload(result)
            activeDownloadJobs.remove(id)
            finished.complete(result)
        }
        activeDownloadJobs[id] = job
        return finished.await()
    }

    override fun cancelDownload(downloadId: String) {
        activeDownloadJobs.remove(downloadId)?.cancel()
        _downloads.value = _downloads.value.map {
            if (it.id == downloadId && it.status == DownloadStatus.DOWNLOADING) {
                it.copy(status = DownloadStatus.CANCELLED)
            } else it
        }
    }

    override fun deleteDownload(downloadId: String) {
        cancelDownload(downloadId)
        val target = _downloads.value.firstOrNull { it.id == downloadId }
        target?.localPath?.let { path -> runCatching { File(path).delete() } }
        _downloads.value = _downloads.value.filterNot { it.id == downloadId }
    }

    override fun clearCompletedDownloads() {
        _downloads.value = _downloads.value.filter { it.status == DownloadStatus.DOWNLOADING }
    }

    private fun upsertDownload(item: BrowserDownloadItem) {
        val current = _downloads.value.filterNot { it.id == item.id }
        _downloads.value = listOf(item) + current
    }

    private fun resolveDownloadDirectory(): File {
        @Suppress("DEPRECATION")
        val publicDir = runCatching {
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Neuron")
        }.getOrNull()
        if (publicDir != null && (publicDir.exists() || publicDir.mkdirs()) && publicDir.canWrite()) {
            return publicDir
        }
        val appExt = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.let { File(it, "Neuron") }
        if (appExt != null && (appExt.exists() || appExt.mkdirs())) {
            return appExt
        }
        return File(context.filesDir, "downloads").also { it.mkdirs() }
    }

    private fun sanitizeFilename(raw: String): String =
        raw.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().take(120).ifBlank { "download" }

    private fun deduplicateTarget(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var counter = 1
        while (candidate.exists() && counter < 500) {
            candidate = File(dir, "$stem ($counter)$ext")
            counter++
        }
        return candidate
    }

    fun pauseBackgroundWebViews() {
        if (closed) return
        handler.post {
            tabs.forEach { wv ->
                runCatching {
                    wv.clearCache(false)
                    if (wv !== cachedActiveWebView) {
                        wv.onPause()
                    }
                }
            }
        }
    }

    override fun close() {
        closed = true
        _pendingNav?.complete(false)
        _pendingNav = null
        pendingNavView = null
        cachedActiveWebView = null
        activeDownloadJobs.values.forEach { it.cancel() }
        activeDownloadJobs.clear()
        sessionScope.cancel()
        handler.post {
            tabs.forEach { wv ->
                (wv.parent as? ViewGroup)?.removeView(wv)
                wv.stopLoading()
                wv.destroy()
            }
            tabs.clear()
        }
    }

    companion object {
        private const val MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0.0.0 Mobile Safari/537.36"
        private const val DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0.0.0 Safari/537.36"
        private val AD_TRACKER_HOSTS = setOf(
            "doubleclick.net",
            "googlesyndication.com",
            "google-analytics.com",
            "googletagmanager.com",
            "facebook.net",
            "connect.facebook.net",
            "adsrvr.org",
            "criteo.com",
            "outbrain.com",
            "taboola.com"
        )
    }
}

/**
 * Owns one [WebViewBrowserSession] per conversation context key. Both the AI browser
 * tools and the live watchable [LiveBrowserSheet] share this exact session.
 */
class AndroidBrowserManager(
    private val context: Context,
    private val dispatchers: DispatcherProvider,
    private val sharedOkHttpClient: OkHttpClient? = null
) : BrowserManager {

    private val sessions = object : LinkedHashMap<String, WebViewBrowserSession>(4, 0.75f, true) {}

    override suspend fun sessionFor(contextKey: String): WebViewBrowserSession = synchronized(sessions) {
        val existing = sessions[contextKey]
        if (existing != null) return existing
        while (sessions.size >= 3) {
            val eldestKey = sessions.entries.firstOrNull()?.key ?: break
            sessions.remove(eldestKey)?.close()
        }
        WebViewBrowserSession(context, dispatchers, baseOkHttpClient = sharedOkHttpClient).also {
            sessions[contextKey] = it
        }
    }

    override fun trimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE
        ) {
            closeAll()
            return
        }
        val toEvict = mutableListOf<WebViewBrowserSession>()
        val toTrim = mutableListOf<WebViewBrowserSession>()
        synchronized(sessions) {
            if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
                level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
            ) {
                while (sessions.size > 1) {
                    val eldestKey = sessions.entries.firstOrNull()?.key ?: break
                    sessions.remove(eldestKey)?.let { toEvict += it }
                }
            }
            toTrim += sessions.values
        }
        toEvict.forEach { it.close() }
        toTrim.forEach { it.pauseBackgroundWebViews() }
    }

    override fun closeSession(contextKey: String) {
        synchronized(sessions) { sessions.remove(contextKey) }?.close()
    }

    override fun closeAll() {
        val all = synchronized(sessions) {
            val copy = sessions.values.toList()
            sessions.clear()
            copy
        }
        all.forEach { it.close() }
    }
}
