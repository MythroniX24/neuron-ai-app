package com.neuron.ai.data.browser

import android.annotation.SuppressLint
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Environment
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
    override val sessionId: String = "browser-" + UUID.randomUUID().toString().take(8)
) : BrowserSession {

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val sessionScope = CoroutineScope(SupervisorJob() + dispatchers.io)
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()
    private val tabs = mutableListOf<WebView>()
    private val tabConsoleErrors = java.util.WeakHashMap<WebView, MutableList<String>>()
    private val tabIntendedUrls = java.util.WeakHashMap<WebView, String>()
    private val tabMutex = Mutex()
    @Volatile
    private var activeIndex = 0
    private var desktopMode = false
    @Volatile
    private var _pendingNav: CompletableDeferred<Boolean>? = null

    private val _page = MutableStateFlow<BrowserPage?>(null)
    override val page: StateFlow<BrowserPage?> = _page.asStateFlow()

    private val _downloads = MutableStateFlow<List<BrowserDownloadItem>>(emptyList())
    override val downloads: StateFlow<List<BrowserDownloadItem>> = _downloads.asStateFlow()
    private val activeDownloadJobs = mutableMapOf<String, Job>()

    private val _humanControlActive = MutableStateFlow(false)
    override val humanControlActive: StateFlow<Boolean> = _humanControlActive.asStateFlow()

    override fun setHumanControl(active: Boolean) {
        _humanControlActive.value = active
    }

    override fun activeNativeView(): Any? = tabs.getOrNull(activeIndex)

    override fun activeUrl(): String? = tabs.getOrNull(activeIndex)?.url ?: _page.value?.url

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
                // Block non-http(s) intent/file pivots cleanly
                return scheme != "http" && scheme != "https" && scheme != "about"
            }

            override fun onPageFinished(view: WebView?, viewUrl: String?) {
                syncLiveMetadata(view, viewUrl)
                (navDeferred ?: _pendingNav)?.complete(true)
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
                if (req?.isForMainFrame == true) (navDeferred ?: _pendingNav)?.complete(false)
            }
        }

    private fun syncLiveMetadata(view: WebView?, urlHint: String?) {
        val active = tabs.getOrNull(activeIndex)
        if (view != null && active != null && view !== active) return
        val targetView = view ?: active
        val intended = targetView?.let { synchronized(tabIntendedUrls) { tabIntendedUrls[it] } }
        val viewUrl = targetView?.url?.takeIf { it.isNotBlank() && it != "about:blank" }
        val effectiveUrl = urlHint?.takeIf { it.isNotBlank() && it != "about:blank" }
            ?: viewUrl
            ?: intended?.takeIf { it.isNotBlank() }
            ?: if (targetView != null) "about:blank" else (_page.value?.url ?: return)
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
            images = if (sameTabAndUrl) prev?.images.orEmpty() else emptyList()
        )
    }

    private fun configureWebView(wv: WebView) {
        wv.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        // Give headless/pre-warmed views realistic mobile layout dimensions immediately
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

    private suspend fun ensureActiveTab(): WebView? = withContext(dispatchers.main) {
        if (tabs.isNotEmpty()) return@withContext tabs[activeIndex.coerceIn(0, tabs.lastIndex)]
        val created = CompletableDeferred<WebView?>()
        handler.post {
            runCatching {
                WebView(context).also { wv ->
                    configureWebView(wv)
                    tabs += wv
                    activeIndex = 0
                }
            }.onSuccess { created.complete(it) }
                .onFailure { created.complete(null) }
        }
        created.await()
    }

    private suspend fun evalJs(script: String, timeoutMs: Long = 6_000L): String? =
        withContext(dispatchers.main) {
            val wv = tabs.getOrNull(activeIndex) ?: return@withContext null
            val latch = CompletableDeferred<String?>()
            handler.post {
                runCatching {
                    wv.evaluateJavascript(script) { raw ->
                        latch.complete(raw)
                    }
                }.onFailure { latch.complete(null) }
            }
            val raw = withTimeoutOrNull(timeoutMs) { latch.await() } ?: return@withContext null
            decodeEvalResult(raw)
        }

    private fun decodeEvalResult(raw: String?): String? {
        if (raw == null || raw == "null") return null
        return runCatching {
            val el = json.parseToJsonElement(raw)
            if (el is JsonPrimitive) el.content else raw
        }.getOrDefault(raw)
    }

    private suspend fun snapshot(maxChars: Int): BrowserPage? {
        val wv = tabs.getOrNull(activeIndex) ?: return null
        val script = """
            (function() {
              try {
                var title = document.title || '';
                var url = window.location.href || '';
                var text = (document.body && document.body.innerText) ? document.body.innerText.trim().slice(0, $maxChars) : '';
                var docH = Math.max(1, (document.documentElement.scrollHeight - window.innerHeight));
                var scrollPct = Math.min(100, Math.max(0, Math.round((window.scrollY / docH) * 100)));
                var selectors = 'a[href],button,input:not([type=hidden]),select,textarea,[role=button],[role=link],[role=tab],[contenteditable=true]';
                var nodes = Array.prototype.slice.call(document.querySelectorAll(selectors));
                window.__neuronElements = {};
                var elements = [];
                var links = [];
                var images = [];
                var seenImages = {};
                function collectImage(rawUrl, alt, source, w, h) {
                  if (!rawUrl || typeof rawUrl !== 'string') return;
                  var u = rawUrl.trim();
                  if (!u || u.indexOf('data:') === 0 || u.indexOf('blob:') === 0 || u.indexOf('javascript:') === 0) return;
                  try { u = new URL(u, window.location.href).href; } catch (e) { return; }
                  if (u.indexOf('http') !== 0 || images.length >= 24) return;
                  var key = u.split('#')[0].toLowerCase();
                  if (seenImages[key]) return;
                  seenImages[key] = true;
                  images.push({
                    url: u,
                    alt: alt ? String(alt).slice(0, 300) : '',
                    source: source || 'img',
                    width: w && w > 0 ? w : 0,
                    height: h && h > 0 ? h : 0
                  });
                }
                var metas = document.querySelectorAll('meta[property="og:image"],meta[property="og:image:url"],meta[property="og:image:secure_url"],meta[name="twitter:image"],meta[name="twitter:image:src"]');
                for (var mi = 0; mi < metas.length; mi++) {
                  var mt = metas[mi];
                  var prop = (mt.getAttribute('property') || mt.getAttribute('name') || '').toLowerCase();
                  collectImage(mt.getAttribute('content'), '', prop, 0, 0);
                }
                var imgNodes = document.querySelectorAll('img');
                for (var ii = 0; ii < imgNodes.length && images.length < 24; ii++) {
                  var im = imgNodes[ii];
                  var src = im.getAttribute('data-src') || im.getAttribute('data-original') ||
                    im.getAttribute('data-lazy-src') || im.currentSrc || im.src || '';
                  collectImage(src, im.getAttribute('alt') || im.getAttribute('title') || '', 'img',
                    im.naturalWidth || 0, im.naturalHeight || 0);
                }
                var idx = 1;
                for (var i = 0; i < nodes.length && elements.length < 55; i++) {
                  var el = nodes[i];
                  var rect = el.getBoundingClientRect();
                  if (rect.width < 2 || rect.height < 2) continue;
                  var style = window.getComputedStyle(el);
                  if (style.display === 'none' || style.visibility === 'hidden' || parseFloat(style.opacity || '1') === 0) continue;
                  var inViewport = rect.bottom >= -120 && rect.top <= (window.innerHeight + 250);
                  if (!inViewport && elements.length > 15) continue;
                  var tag = el.tagName.toLowerCase();
                  var role = el.getAttribute('role') || tag;
                  var label = (el.innerText || el.getAttribute('aria-label') || el.getAttribute('placeholder') || el.getAttribute('name') || el.getAttribute('title') || el.value || '').replace(/\s+/g, ' ').trim();
                  if (!label && tag !== 'input' && tag !== 'select' && tag !== 'textarea') continue;
                  window.__neuronElements[idx] = el;
                  var href = (tag === 'a' && el.href) ? el.href : null;
                  if (href && href.indexOf('http') === 0 && links.length < 60) links.push(href);
                  elements.push({
                    id: idx,
                    tag: tag,
                    role: role,
                    label: label.slice(0, 90),
                    value: (typeof el.value === 'string' ? el.value.slice(0, 50) : ''),
                    href: href
                  });
                  idx++;
                }
                return JSON.stringify({
                  url: url,
                  title: title,
                  text: text,
                  scrollPct: scrollPct,
                  links: links,
                  elements: elements,
                  images: images
                });
              } catch (e) {
                return JSON.stringify({ url: window.location.href || '', title: document.title || '', text: '', scrollPct: 0, links: [], elements: [], images: [] });
              }
            })()
        """.trimIndent()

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
                href = (eObj["href"] as? JsonPrimitive)?.contentOrNull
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
        val activeAtEnd = withContext(dispatchers.main) {
            tabs.getOrNull(activeIndex) === wv
        }
        val tabTitles = withContext(dispatchers.main) {
            tabs.mapIndexed { idx, view ->
                view.title?.takeIf { it.isNotBlank() && !it.equals("about:blank", ignoreCase = true) }
                    ?: synchronized(tabIntendedUrls) { tabIntendedUrls[view] }
                        ?.removePrefix("https://")?.removePrefix("http://")?.substringBefore("/")
                        ?.takeIf { it.isNotBlank() }
                    ?: "Tab ${idx + 1}"
            }
        }
        val text = (obj["text"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val errors = synchronized(tabConsoleErrors) {
            tabConsoleErrors[wv]?.toList().orEmpty()
        }
        val fallbackUrl = withContext(dispatchers.main) {
            wv.url?.takeIf { it.isNotBlank() && it != "about:blank" }
                ?: synchronized(tabIntendedUrls) { tabIntendedUrls[wv] }
                ?: "about:blank"
        }
        val snap = BrowserPage(
            url = (obj["url"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                .takeIf { it.isNotBlank() && it != "about:blank" }
                ?: fallbackUrl,
            title = (obj["title"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() },
            readableText = text,
            truncated = text.length >= maxChars,
            links = links,
            elements = parsedElements,
            scrollPercent = (obj["scrollPct"] as? JsonPrimitive)?.intOrNull ?: 0,
            tabCount = tabs.size,
            activeTabIndex = activeIndex,
            tabTitles = tabTitles,
            consoleErrors = errors,
            images = parsedImages
        )
        if (activeAtEnd) {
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

    private suspend fun navigateInternal(rawUrl: String, byUser: Boolean): BrowserResult {
        val url = normalizeNavUrl(rawUrl)
        if (!Regex("(?i)^https?://").containsMatchIn(url)) {
            return BrowserResult.Failure("Only http(s) URLs can be opened.")
        }
        if (!byUser && _humanControlActive.value) {
            return BrowserResult.Failure("User paused AI control for manual interaction. Resume AI first.")
        }
        val wv = ensureActiveTab() ?: return BrowserResult.Failure("Browser engine unavailable on this device.")
        synchronized(tabConsoleErrors) {
            tabConsoleErrors[wv]?.clear()
        }
        synchronized(tabIntendedUrls) {
            tabIntendedUrls[wv] = url
        }
        val navDeferred = CompletableDeferred<Boolean>()
        _pendingNav = navDeferred
        withContext(dispatchers.main) {
            handler.post {
                syncLiveMetadata(wv, url)
                wv.loadUrl(url)
            }
        }
        val ok = withTimeoutOrNull(18_000L) { navDeferred.await() } ?: false
        if (!ok) return BrowserResult.Failure("Page failed to load or timed out.")
        kotlinx.coroutines.delay(250)
        val snap = snapshot(8_000)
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

    override suspend fun clickById(id: Int): BrowserResult {
        if (_humanControlActive.value) return BrowserResult.Failure("Paused for manual control.")
        val res = evalJs(
            """
            (function(){
              var el = window.__neuronElements && window.__neuronElements[$id];
              if (!el) return 'NOT_FOUND';
              el.scrollIntoView({block:'center', behavior:'instant'});
              el.style.outline = '3px solid #4F46E5';
              el.click();
              return 'CLICKED';
            })()
            """.trimIndent()
        )
        if (res != "CLICKED") return BrowserResult.Failure("Element [$id] not found on current page.")
        kotlinx.coroutines.delay(450)
        val snap = snapshot(5_000)
        return BrowserResult.Success(snap, "Clicked element [$id].")
    }

    override suspend fun clickElement(description: String): BrowserResult {
        description.trim().toIntOrNull()?.let { return clickById(it) }
        val escaped = escapeJs(description)
        val res = evalJs(
            """
            (function(){
              var t='$escaped'.toLowerCase();
              var els=[].slice.call(document.querySelectorAll('a,button,[role=button],input[type=submit]'));
              var el=els.find(function(e){return ((e.innerText||e.value||e.getAttribute('aria-label')||'')+'').toLowerCase().includes(t)});
              if(!el) return 'NOT_FOUND';
              el.scrollIntoView({block:'center', behavior:'instant'});
              el.style.outline = '3px solid #4F46E5';
              el.click();
              return 'CLICKED';
            })()
            """.trimIndent()
        )
        return when (res) {
            "CLICKED" -> {
                kotlinx.coroutines.delay(450)
                BrowserResult.Success(snapshot(5_000), "Clicked element matching \"$description\".")
            }
            "NOT_FOUND" -> BrowserResult.Failure("No clickable element matching \"$description\".")
            else -> BrowserResult.Failure("Click failed or timed out.")
        }
    }

    override suspend fun typeById(id: Int, text: String, pressEnter: Boolean): BrowserResult {
        if (_humanControlActive.value) return BrowserResult.Failure("Paused for manual control.")
        val escapedText = escapeJs(text)
        val submitJs = if (pressEnter) {
            "if(el.form){el.form.submit();}else{el.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',code:'Enter',keyCode:13,which:13,bubbles:true}));}"
        } else ""
        val res = evalJs(
            """
            (function(){
              var el = window.__neuronElements && window.__neuronElements[$id];
              if (!el) return 'NOT_FOUND';
              el.scrollIntoView({block:'center', behavior:'instant'});
              el.focus();
              el.style.outline = '3px solid #10B981';
              var proto = el.tagName === 'TEXTAREA' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
              var setter = Object.getOwnPropertyDescriptor(proto, 'value') && Object.getOwnPropertyDescriptor(proto, 'value').set;
              if (setter) setter.call(el, '$escapedText'); else el.value = '$escapedText';
              el.dispatchEvent(new Event('input',{bubbles:true}));
              el.dispatchEvent(new Event('change',{bubbles:true}));
              $submitJs
              return 'TYPED';
            })()
            """.trimIndent()
        )
        if (res != "TYPED") return BrowserResult.Failure("Input [$id] not found.")
        if (pressEnter) kotlinx.coroutines.delay(650)
        return BrowserResult.Success(snapshot(5_000), "Typed into [$id]" + if (pressEnter) " and submitted." else ".")
    }

    override suspend fun typeText(description: String, text: String): BrowserResult {
        description.trim().toIntOrNull()?.let { return typeById(it, text, false) }
        val escapedDesc = escapeJs(description)
        val escapedText = escapeJs(text)
        val res = evalJs(
            """
            (function(){
              var t='$escapedDesc'.toLowerCase();
              var els=[].slice.call(document.querySelectorAll('input,textarea,[contenteditable]'));
              var el=els.find(function(e){return ((e.name||e.id||e.placeholder||e.getAttribute('aria-label')||'')+'').toLowerCase().includes(t)});
              if(!el) return 'NOT_FOUND';
              el.focus();
              el.style.outline = '3px solid #10B981';
              el.value='$escapedText';
              el.dispatchEvent(new Event('input',{bubbles:true}));
              el.dispatchEvent(new Event('change',{bubbles:true}));
              return 'TYPED';
            })()
            """.trimIndent()
        )
        return when (res) {
            "TYPED" -> BrowserResult.Success(snapshot(4_000), "Typed into \"$description\".")
            "NOT_FOUND" -> BrowserResult.Failure("No input matching \"$description\".")
            else -> BrowserResult.Failure("Type timed out.")
        }
    }

    override suspend fun selectOption(description: String, value: String): BrowserResult {
        val escapedDesc = escapeJs(description)
        val escapedValue = escapeJs(value)
        val res = evalJs(
            """
            (function(){
              var t='$escapedDesc'.toLowerCase();
              var sel=[].slice.call(document.querySelectorAll('select')).find(function(s){return ((s.name||s.id||'')+'').toLowerCase().includes(t)});
              if(!sel) return 'NOT_FOUND';
              var opt=[].slice.call(sel.options).find(function(o){return o.value==='$escapedValue'||o.text==='$escapedValue'});
              if(!opt) return 'NO_OPTION';
              sel.value=opt.value;
              sel.dispatchEvent(new Event('change',{bubbles:true}));
              return 'SELECTED';
            })()
            """.trimIndent()
        )
        return when (res) {
            "SELECTED" -> BrowserResult.Success(snapshot(4_000), "Selected \"$value\".")
            "NO_OPTION" -> BrowserResult.Failure("Option \"$value\" not found.")
            "NOT_FOUND" -> BrowserResult.Failure("No dropdown matching \"$description\".")
            else -> BrowserResult.Failure("Select timed out.")
        }
    }

    override suspend fun scroll(direction: String): BrowserResult {
        val script = when (direction.lowercase().trim()) {
            "up" -> "window.scrollBy(0, -window.innerHeight * 0.8);"
            "top" -> "window.scrollTo(0, 0);"
            "bottom" -> "window.scrollTo(0, document.body.scrollHeight);"
            else -> "window.scrollBy(0, window.innerHeight * 0.8);"
        }
        evalJs(script)
        kotlinx.coroutines.delay(250)
        return BrowserResult.Success(snapshot(6_000), "Scrolled $direction.")
    }

    override suspend fun waitForContent(textOrSelector: String?, waitMs: Long): BrowserResult {
        val clamped = waitMs.coerceIn(200L, 10_000L)
        if (textOrSelector.isNullOrBlank()) {
            kotlinx.coroutines.delay(clamped)
            return BrowserResult.Success(snapshot(6_000), "Waited ${clamped}ms.")
        }
        val escaped = escapeJs(textOrSelector)
        val deadline = System.currentTimeMillis() + clamped
        while (System.currentTimeMillis() < deadline) {
            val hit = evalJs(
                "(function(){var t='$escaped'.toLowerCase();return (document.body&&document.body.innerText.toLowerCase().includes(t))||Boolean(document.querySelector('$escaped'))?'FOUND':'WAIT';})()"
            )
            if (hit == "FOUND") {
                return BrowserResult.Success(snapshot(6_000), "Detected \"$textOrSelector\".")
            }
            kotlinx.coroutines.delay(250)
        }
        return BrowserResult.Failure("Timed out waiting for \"$textOrSelector\".")
    }

    override suspend fun goBack(): BrowserResult = withContext(dispatchers.main) {
        val wv = tabs.getOrNull(activeIndex) ?: return@withContext BrowserResult.Failure("No active tab.")
        val moved = CompletableDeferred<Boolean>()
        handler.post {
            if (wv.canGoBack()) {
                wv.goBack()
                moved.complete(true)
            } else {
                moved.complete(false)
            }
        }
        if (!moved.await()) return@withContext BrowserResult.Failure("Cannot go back.")
        kotlinx.coroutines.delay(450)
        BrowserResult.Success(snapshot(5_000), "Navigated back.")
    }

    override suspend fun goForward(): BrowserResult = withContext(dispatchers.main) {
        val wv = tabs.getOrNull(activeIndex) ?: return@withContext BrowserResult.Failure("No active tab.")
        val moved = CompletableDeferred<Boolean>()
        handler.post {
            if (wv.canGoForward()) {
                wv.goForward()
                moved.complete(true)
            } else {
                moved.complete(false)
            }
        }
        if (!moved.await()) return@withContext BrowserResult.Failure("Cannot go forward.")
        kotlinx.coroutines.delay(450)
        BrowserResult.Success(snapshot(5_000), "Navigated forward.")
    }

    override suspend fun reload(): BrowserResult = withContext(dispatchers.main) {
        val wv = tabs.getOrNull(activeIndex) ?: return@withContext BrowserResult.Failure("No active tab.")
        handler.post { wv.reload() }
        kotlinx.coroutines.delay(650)
        BrowserResult.Success(snapshot(5_000), "Page reloaded.")
    }

    override suspend fun manageTabs(action: String, url: String?, index: Int?): BrowserResult = tabMutex.withLock {
        when (action.lowercase().trim()) {
            "new" -> {
                val newUrl = url?.trim()?.takeIf { it.isNotBlank() }?.let(::normalizeNavUrl)
                withContext(dispatchers.main) {
                    val created = CompletableDeferred<Unit>()
                    handler.post {
                        val wv = WebView(context).also { configureWebView(it) }
                        if (newUrl != null) {
                            synchronized(tabIntendedUrls) { tabIntendedUrls[wv] = newUrl }
                        }
                        tabs += wv
                        activeIndex = tabs.lastIndex
                        syncLiveMetadata(wv, newUrl ?: "about:blank")
                        created.complete(Unit)
                    }
                    created.await()
                }
                if (newUrl != null) return@withLock navigateInternal(newUrl, byUser = false)
                return@withLock BrowserResult.Success(snapshot(3_000), "Opened tab #${activeIndex + 1}.")
            }
            "switch" -> {
                val target = index ?: return@withLock BrowserResult.Failure("Provide tab index.")
                val valid = withContext(dispatchers.main) {
                    val switched = CompletableDeferred<Boolean>()
                    handler.post {
                        if (target !in tabs.indices) {
                            switched.complete(false)
                        } else {
                            activeIndex = target
                            val wv = tabs[target]
                            val intended = synchronized(tabIntendedUrls) { tabIntendedUrls[wv] }
                            syncLiveMetadata(wv, wv.url?.takeIf { it.isNotBlank() && it != "about:blank" } ?: intended)
                            wv.onResume()
                            wv.invalidate()
                            switched.complete(true)
                        }
                    }
                    switched.await()
                }
                if (!valid) return@withLock BrowserResult.Failure("Invalid tab index $target (0..${tabs.lastIndex}).")
                return@withLock BrowserResult.Success(snapshot(6_000), "Switched to tab #${target + 1}.")
            }
            "close" -> {
                if (tabs.isEmpty()) return@withLock BrowserResult.Failure("No tabs open.")
                val target = (index ?: activeIndex).coerceIn(0, tabs.lastIndex)
                val wasLastTab = tabs.size <= 1
                withContext(dispatchers.main) {
                    val done = CompletableDeferred<Unit>()
                    handler.post {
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
                                fresh.loadUrl("https://duckduckgo.com")
                                syncLiveMetadata(fresh, "https://duckduckgo.com")
                            } else {
                                activeIndex = when {
                                    target < activeIndex -> (activeIndex - 1).coerceIn(0, tabs.lastIndex)
                                    else -> activeIndex.coerceIn(0, tabs.lastIndex)
                                }
                                val activeWv = tabs.getOrNull(activeIndex)
                                val intended = activeWv?.let { synchronized(tabIntendedUrls) { tabIntendedUrls[it] } }
                                syncLiveMetadata(activeWv, activeWv?.url?.takeIf { it.isNotBlank() && it != "about:blank" } ?: intended)
                            }
                        }
                        done.complete(Unit)
                    }
                    done.await()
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
                    "Tabs (${tabs.size}): " + snap?.tabTitles.orEmpty().mapIndexed { i, t ->
                        if (i == activeIndex) "*[${i}] $t" else "[$i] $t"
                    }.joinToString(" | ")
                )
            }
        }
    }

    override suspend fun runBatch(actionsJson: String): BrowserResult {
        val arr = runCatching { json.parseToJsonElement(actionsJson) as? JsonArray }.getOrNull()
            ?: return BrowserResult.Failure("Provide JSON array of steps for browser.batch.")
        val logs = mutableListOf<String>()
        for (el in arr.take(8)) {
            val obj = el as? JsonObject ?: continue
            val act = (obj["action"] as? JsonPrimitive)?.contentOrNull?.lowercase()?.trim() ?: continue
            val res = when (act) {
                "open" -> navigate((obj["url"] as? JsonPrimitive)?.contentOrNull.orEmpty())
                "click" -> {
                    val id = (obj["id"] as? JsonPrimitive)?.intOrNull
                    if (id != null) clickById(id)
                    else clickElement((obj["description"] as? JsonPrimitive)?.contentOrNull.orEmpty())
                }
                "type" -> {
                    val id = (obj["id"] as? JsonPrimitive)?.intOrNull
                    val txt = (obj["text"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                    val sub = (obj["submit"] as? JsonPrimitive)?.booleanOrNull ?: false
                    if (id != null) typeById(id, txt, sub) else typeText((obj["description"] as? JsonPrimitive)?.contentOrNull.orEmpty(), txt)
                }
                "scroll" -> scroll((obj["direction"] as? JsonPrimitive)?.contentOrNull ?: "down")
                "wait" -> waitForContent(
                    (obj["text"] as? JsonPrimitive)?.contentOrNull,
                    (obj["ms"] as? JsonPrimitive)?.longOrNull ?: 1_000L
                )
                else -> BrowserResult.Failure("Unknown batch action: $act")
            }
            when (res) {
                is BrowserResult.Success -> logs += "$act: ${res.message ?: "ok"}"
                is BrowserResult.Failure -> return BrowserResult.Failure("Batch stopped on '$act': ${res.message}\nCompleted: $logs")
            }
        }
        val finalSnap = snapshot(6_000)
        return BrowserResult.Success(finalSnap, "Executed ${logs.size} step(s):\n${logs.joinToString("\n")}")
    }

    override suspend fun setDesktopMode(enabled: Boolean): BrowserResult {
        desktopMode = enabled
        withContext(dispatchers.main) {
            handler.post {
                tabs.forEach { wv ->
                    wv.settings.userAgentString = if (enabled) DESKTOP_UA else MOBILE_UA
                }
            }
        }
        return reload()
    }

    private fun escapeJs(s: String): String =
        s.replace("\\", "\\\\")
            .replace("'", "\\'")
            .replace("\n", "\\n")
            .replace("\r", "")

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

    override fun close() {
        _pendingNav?.complete(false)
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
    private val dispatchers: DispatcherProvider
) : BrowserManager {

    private val sessions = object : LinkedHashMap<String, WebViewBrowserSession>(8, 0.75f, true) {}

    override suspend fun sessionFor(contextKey: String): WebViewBrowserSession = synchronized(sessions) {
        val existing = sessions[contextKey]
        if (existing != null) return existing
        while (sessions.size >= 6) {
            val eldestKey = sessions.entries.firstOrNull()?.key ?: break
            sessions.remove(eldestKey)?.close()
        }
        WebViewBrowserSession(context, dispatchers).also { sessions[contextKey] = it }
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
