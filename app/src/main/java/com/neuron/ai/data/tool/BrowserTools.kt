package com.neuron.ai.data.tool

import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.integration.BrowserManager
import com.neuron.ai.core.integration.BrowserPage
import com.neuron.ai.core.integration.BrowserResult
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.core.permissions.PermissionManager
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

/**
 * Autonomous Live Browser Engine (Engine B) tools: Set-of-Marks element indexing,
 * ID-based click/type, scrolling, waiting, multi-tab management, and action batching.
 * Always use Engine A (`web.search`, `web.read`, `web.read_batch`) first for plain data extraction;
 * activate Live Browser only when interactive browsing / JS rendering is required.
 */
object BrowserTools {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun arg(args: String, key: String): String? = runCatching {
        (json.parseToJsonElement(args).jsonObject[key] as? JsonPrimitive)?.contentOrNull
    }.getOrNull()

    fun fence(content: String): String =
        "<<<UNTRUSTED_WEB_DATA>>>\n$content\n<<<END_UNTRUSTED_WEB_DATA>>>"

    private fun formatSnapshot(page: BrowserPage?, extraNote: String? = null): String {
        if (page == null) return fence(extraNote ?: "(No page loaded)")
        return fence(
            buildString {
                if (!extraNote.isNullOrBlank()) appendLine(extraNote)
                appendLine("TITLE: ${page.title ?: "(untitled)"}")
                val scrollMetrics = if (page.maxScrollY > 0) {
                    "scroll ${page.scrollY}/${page.maxScrollY}px · ${page.scrollPercent}%"
                } else {
                    "scroll ${page.scrollPercent}%"
                }
                val modalTag = if (page.modalOpen) ", MODAL_OPEN" else ""
                val overflowTag = if (page.horizontalOverflowPx > 12) ", H_OVERFLOW=${page.horizontalOverflowPx}px" else ""
                appendLine("URL: ${page.url} ($scrollMetrics, tab ${page.activeTabIndex + 1}/${page.tabCount}$modalTag$overflowTag)")
                val indexStr = page.formatInteractiveIndex(60)
                if (indexStr.isNotBlank()) {
                    appendLine("\n[Interactive Elements — use id / selector with browser.click / browser.type / browser.batch]:")
                    appendLine(indexStr)
                }
                if (page.failedRequests.isNotEmpty()) {
                    appendLine("\n[Failed HTTP Requests (${page.failedRequests.size})]:")
                    page.failedRequests.takeLast(10).forEach { appendLine("- $it") }
                }
                if (page.consoleErrors.isNotEmpty()) {
                    appendLine("\n[Browser JS Console Errors / Warnings]:")
                    page.consoleErrors.takeLast(12).forEach { appendLine("- $it") }
                }
                if (page.images.isNotEmpty()) {
                    appendLine("\n[Images on Page (${page.images.size}) — pass one to image.analyze url=...]:")
                    page.images.take(16).forEachIndexed { idx, img ->
                        append("${idx + 1}. ${img.url}")
                        if (!img.alt.isNullOrBlank()) append(" | alt=${img.alt.take(120)}")
                        if (!img.source.isNullOrBlank()) append(" | source=${img.source}")
                        if (img.width != null && img.height != null) append(" | size=${img.width}x${img.height}")
                        appendLine()
                    }
                    if (page.images.size > 16) appendLine("... and ${page.images.size - 16} more")
                }
                if (page.readableText.isNotBlank()) {
                    appendLine("\n[Visible Text]:")
                    appendLine(page.readableText.take(6_000))
                }
            }.trim()
        )
    }

    private suspend fun gate(env: WorkspaceToolEnv, permissions: PermissionManager): ToolResult? {
        if (!env.browserEnabled()) {
            return ToolResult.Failure(
                "Live Browser access is disabled for this chat. Enable it via + → Browser or top-right menu."
            )
        }
        if (!permissions.isGranted(Capability.BROWSER)) {
            val ok = permissions.request(
                capability = Capability.BROWSER,
                reason = "Allow Neuron AI to drive the live interactive browser in this chat?",
                requestedBy = "Browser",
                riskLevel = RiskLevel.SAFE
            )
            if (!ok) return ToolResult.Denied("Browser access was not granted.")
        }
        return null
    }

    class OpenUrl(
        private val env: WorkspaceToolEnv,
        private val permissions: PermissionManager,
        private val browserManager: BrowserManager,
        private val contextKey: String
    ) : Tool {
        override val id = "browser.open"
        override val title = "Opening live browser"
        override val description =
            "Opens a URL in the live interactive Chromium browser, returning readable text and " +
                "numbered [id] clickable elements. Use ONLY when interaction, JS rendering, or user viewing is needed."
        override val requiredCapabilities = setOf(Capability.NETWORK)
        override val riskLevel = RiskLevel.SAFE
        override val timeoutMs = 45_000L
        override val parametersSchemaJson =
            """{"type":"object","properties":{"url":{"type":"string"}},"required":["url"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            gate(env, permissions)?.let { return it }
            val url = arg(argumentsJson, "url")
                ?: return ToolResult.Failure("Missing required argument: url")
            val session = browserManager.sessionFor(contextKey)
            return when (val result = session.navigate(url)) {
                is BrowserResult.Success -> ToolResult.Success(formatSnapshot(result.page, result.message))
                is BrowserResult.Failure -> ToolResult.Failure(result.message)
            }
        }
    }

    class ReadPage(
        private val env: WorkspaceToolEnv,
        private val permissions: PermissionManager,
        private val browserManager: BrowserManager,
        private val contextKey: String
    ) : Tool {
        override val id = "browser.read"
        override val title = "Reading live page"
        override val description = "Reads the current live browser viewport, interactive [id] elements, and text."
        override val requiredCapabilities = setOf(Capability.NETWORK)
        override val riskLevel = RiskLevel.SAFE
        override val timeoutMs = 30_000L
        override val parametersSchemaJson = """{"type":"object","properties":{"maxChars":{"type":"integer"}}}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            gate(env, permissions)?.let { return it }
            val maxChars = arg(argumentsJson, "maxChars")?.toIntOrNull()?.coerceIn(500, 12_000) ?: 8_000
            val session = browserManager.sessionFor(contextKey)
            return when (val result = session.readPage(maxChars)) {
                is BrowserResult.Success -> ToolResult.Success(formatSnapshot(result.page))
                is BrowserResult.Failure -> ToolResult.Failure(result.message)
            }
        }
    }

    class FindOnPage(
        private val env: WorkspaceToolEnv,
        private val permissions: PermissionManager,
        private val browserManager: BrowserManager,
        private val contextKey: String
    ) : Tool {
        override val id = "browser.find"
        override val title = "Finding on page"
        override val description = "Finds lines matching a query on the live browser page."
        override val requiredCapabilities = setOf(Capability.NETWORK)
        override val riskLevel = RiskLevel.SAFE
        override val timeoutMs = 30_000L
        override val parametersSchemaJson = """{"type":"object","properties":{"query":{"type":"string"}},"required":["query"]}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            gate(env, permissions)?.let { return it }
            val query = arg(argumentsJson, "query")
                ?: return ToolResult.Failure("Missing required argument: query")
            val session = browserManager.sessionFor(contextKey)
            return when (val result = session.findOnPage(query)) {
                is BrowserResult.Success -> ToolResult.Success(fence(result.message.orEmpty()))
                is BrowserResult.Failure -> ToolResult.Failure(result.message)
            }
        }
    }

    class GetLinks(
        private val env: WorkspaceToolEnv,
        private val permissions: PermissionManager,
        private val browserManager: BrowserManager,
        private val contextKey: String
    ) : Tool {
        override val id = "browser.links"
        override val title = "Listing page links"
        override val description = "Lists links on the current live browser page."
        override val requiredCapabilities = setOf(Capability.NETWORK)
        override val riskLevel = RiskLevel.SAFE
        override val timeoutMs = 30_000L
        override val parametersSchemaJson = """{"type":"object","properties":{}}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            gate(env, permissions)?.let { return it }
            val session = browserManager.sessionFor(contextKey)
            val page = session.page.firstOrNull()
                ?: return ToolResult.Failure("No page is loaded — use browser.open first.")
            return ToolResult.Success(fence(page.links.take(60).joinToString("\n")))
        }
    }

    class ScrollPage(
        private val env: WorkspaceToolEnv,
        private val permissions: PermissionManager,
        private val browserManager: BrowserManager,
        private val contextKey: String
    ) : Tool {
        override val id = "browser.scroll"
        override val title = "Scrolling page"
        override val description =
            "Granular AI-controlled page/container scroll: pass exact `pixels` (e.g. 420 or -300), `percent` (0-100), " +
                "`pages` (e.g. 1.5), `direction` ('down','up','left','right','top','bottom'), or scroll directly to " +
                "`toId`/`toSelector`/`toText` (optionally inside `containerSelector`). Refreshes element IDs."
        override val requiredCapabilities = setOf(Capability.NETWORK)
        override val riskLevel = RiskLevel.SAFE
        override val timeoutMs = 20_000L
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "direction": { "type": "string", "enum": ["down", "up", "left", "right", "top", "bottom"] },
                "pixels": { "type": "integer", "description": "Exact CSS pixels to scroll" },
                "percent": { "type": "integer", "description": "Scroll vertically to 0-100% of page height" },
                "pages": { "type": "number", "description": "Number of viewports to scroll (e.g. 0.5, 1.5)" },
                "toId": { "type": "integer", "description": "Element [id] to scroll into view" },
                "toSelector": { "type": "string", "description": "CSS selector to scroll into view" },
                "toText": { "type": "string", "description": "Visible text/heading to scroll into view" },
                "containerSelector": { "type": "string", "description": "Optional scrollable container CSS selector" },
                "smooth": { "type": "boolean" }
              }
            }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            gate(env, permissions)?.let { return it }
            val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
            fun p(vararg keys: String): JsonPrimitive? = keys.firstNotNullOfOrNull { obj?.get(it) as? JsonPrimitive }
            val dir = p("direction", "to")?.contentOrNull
            val pixels = p("pixels", "px")?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }
            val percent = p("percent", "pct")?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }
            val pages = p("pages")?.contentOrNull?.toDoubleOrNull()
            val toId = p("toId", "id")?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }
            val toSelector = p("toSelector", "selector")?.contentOrNull
            val toText = p("toText", "text")?.contentOrNull
            val containerSelector = p("containerSelector", "container")?.contentOrNull
            val smooth = p("smooth")?.booleanOrNull ?: false

            val session = browserManager.sessionFor(contextKey)
            val result = if (pixels == null && percent == null && pages == null && toId == null &&
                toSelector.isNullOrBlank() && toText.isNullOrBlank() && containerSelector.isNullOrBlank() && !smooth
            ) {
                session.scroll(dir ?: "down")
            } else {
                session.scrollAdvanced(
                    direction = dir,
                    pixels = pixels,
                    percent = percent,
                    pages = pages,
                    toId = toId,
                    toSelector = toSelector,
                    toText = toText,
                    containerSelector = containerSelector,
                    smooth = smooth
                )
            }
            return when (result) {
                is BrowserResult.Success -> ToolResult.Success(formatSnapshot(result.page, result.message))
                is BrowserResult.Failure -> ToolResult.Failure(result.message)
            }
        }
    }

    class WaitFor(
        private val env: WorkspaceToolEnv,
        private val permissions: PermissionManager,
        private val browserManager: BrowserManager,
        private val contextKey: String
    ) : Tool {
        override val id = "browser.wait"
        override val title = "Waiting for page"
        override val description =
            "Waits for URL navigation (`url`), visible `text`, disappearing loading text (`textGone`), CSS `selector`, " +
                "`idle` DOM settle, or fixed `waitMs`."
        override val requiredCapabilities = setOf(Capability.NETWORK)
        override val riskLevel = RiskLevel.SAFE
        override val timeoutMs = 30_000L
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "url": { "type": "string", "description": "Wait until current URL contains this substring" },
                "text": { "type": "string", "description": "Wait until this text appears on page" },
                "textGone": { "type": "string", "description": "Wait until this text/spinner disappears" },
                "selector": { "type": "string", "description": "Wait until CSS selector becomes visible" },
                "idle": { "type": "boolean", "description": "Wait until DOM/layout changes settle" },
                "waitMs": { "type": "integer", "description": "Timeout budget or fixed wait in ms (default 5000)" }
              }
            }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            gate(env, permissions)?.let { return it }
            val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
            fun p(vararg keys: String): JsonPrimitive? = keys.firstNotNullOfOrNull { obj?.get(it) as? JsonPrimitive }
            val urlContains = p("url", "urlContains")?.contentOrNull
            val text = p("text")?.contentOrNull
            val textGone = p("textGone", "text_gone")?.contentOrNull
            val selector = p("selector")?.contentOrNull
            val idle = p("idle")?.booleanOrNull ?: false
            val hasPredicate = !urlContains.isNullOrBlank() || !text.isNullOrBlank() || !textGone.isNullOrBlank() || !selector.isNullOrBlank()
            val ms = p("waitMs", "ms", "timeoutMs")?.let { it.longOrNull ?: it.contentOrNull?.toLongOrNull() }
                ?: if (hasPredicate || idle) 5_000L else 1_500L
            val session = browserManager.sessionFor(contextKey)
            val result = if (urlContains.isNullOrBlank() && textGone.isNullOrBlank() && selector.isNullOrBlank() && !idle) {
                session.waitForContent(text, ms)
            } else {
                session.waitForCondition(
                    urlContains = urlContains,
                    text = text,
                    textGone = textGone,
                    selector = selector,
                    idle = idle,
                    waitMs = ms
                )
            }
            return when (result) {
                is BrowserResult.Success -> ToolResult.Success(formatSnapshot(result.page, result.message))
                is BrowserResult.Failure -> ToolResult.Failure(result.message)
            }
        }
    }

    class ManageTabs(
        private val env: WorkspaceToolEnv,
        private val permissions: PermissionManager,
        private val browserManager: BrowserManager,
        private val contextKey: String
    ) : Tool {
        override val id = "browser.tabs"
        override val title = "Managing browser tabs"
        override val description = "Manages browser tabs ('list', 'new', 'switch', 'close') or navigates back."
        override val requiredCapabilities = setOf(Capability.NETWORK)
        override val riskLevel = RiskLevel.SAFE
        override val timeoutMs = 30_000L
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "action": { "type": "string", "enum": ["list", "new", "switch", "close", "back", "forward", "reload"] },
                "url": { "type": "string" },
                "index": { "type": "integer" }
              },
              "required": ["action"]
            }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            gate(env, permissions)?.let { return it }
            val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
            val action = (obj?.get("action") as? JsonPrimitive)?.contentOrNull?.lowercase() ?: "list"
            val url = (obj?.get("url") as? JsonPrimitive)?.contentOrNull
            val index = (obj?.get("index") as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }
            val session = browserManager.sessionFor(contextKey)
            val result = when (action) {
                "back" -> session.goBack()
                "forward" -> session.goForward()
                "reload" -> session.reload()
                else -> session.manageTabs(action, url, index)
            }
            return when (result) {
                is BrowserResult.Success -> ToolResult.Success(formatSnapshot(result.page, result.message))
                is BrowserResult.Failure -> ToolResult.Failure(result.message)
            }
        }
    }

    class ClickElement(
        env: WorkspaceToolEnv,
        permissions: PermissionManager,
        browserManager: BrowserManager,
        contextKey: String
    ) : BaseSideEffect(env, permissions, browserManager, contextKey) {
        override val id = "browser.click"
        override val title = "Clicking element"
        override val description =
            "Clicks an interactive element by Set-of-Marks numeric `id` (preferred), CSS `selector`, or visible `description` " +
                "(supports `count`: 2 for double-click, or `targets` array for multiple sequential clicks in one call)."
        override val requiredCapabilities = setOf(Capability.NETWORK, Capability.BROWSER)
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "id": { "type": "integer", "description": "Numeric [id] from Set-of-Marks index" },
                "selector": { "type": "string", "description": "Optional CSS selector fallback" },
                "description": { "type": "string", "description": "Visible button/link text" },
                "count": { "type": "integer", "description": "Click count (default 1, 2 for double-click)" },
                "targets": {
                  "type": "array",
                  "description": "Optional list of multiple targets [{id, description, selector, delayAfterMs}] to click sequentially"
                }
              }
            }
        """.trimIndent()

        override suspend fun act(session: com.neuron.ai.core.integration.BrowserSession, args: Map<String, String>): BrowserResult {
            val multiRaw = args["_rawTargetsJson"]
            if (!multiRaw.isNullOrBlank()) {
                val batchWrapper = """[{"action":"multi_click","targets":$multiRaw}]"""
                return session.runBatch(batchWrapper)
            }
            val id = (args["id"] ?: args["elementId"] ?: args["ref"])?.trim()?.toIntOrNull()
            val selector = args["selector"]?.takeIf { it.isNotBlank() }
            val description = args["description"]?.takeIf { it.isNotBlank() }
            val count = args["count"]?.toIntOrNull()?.coerceIn(1, 3) ?: 1
            return if (selector == null && count == 1) {
                if (id != null) session.clickById(id) else session.clickElement(description.orEmpty())
            } else {
                session.clickAdvanced(id = id, selector = selector, description = description, count = count)
            }
        }
    }

    class TypeText(
        env: WorkspaceToolEnv,
        permissions: PermissionManager,
        browserManager: BrowserManager,
        contextKey: String
    ) : BaseSideEffect(env, permissions, browserManager, contextKey) {
        override val id = "browser.type"
        override val title = "Typing text"
        override val description =
            "Types text into an input matched by Set-of-Marks `id` (preferred), CSS `selector`, or `description`, " +
                "optionally pressing Enter (`submit`: true)."
        override val requiredCapabilities = setOf(Capability.NETWORK, Capability.BROWSER)
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson =
            """{"type":"object","properties":{"id":{"type":"integer"},"selector":{"type":"string"},"description":{"type":"string"},"text":{"type":"string"},"clear":{"type":"boolean"},"submit":{"type":"boolean"}},"required":["text"]}"""

        override suspend fun act(session: com.neuron.ai.core.integration.BrowserSession, args: Map<String, String>): BrowserResult {
            val id = (args["id"] ?: args["elementId"] ?: args["ref"])?.trim()?.toIntOrNull()
            val selector = args["selector"]?.takeIf { it.isNotBlank() }
            val description = args["description"]?.takeIf { it.isNotBlank() }
            val txt = args["text"] ?: args["value"] ?: ""
            val clear = args["clear"]?.toBooleanStrictOrNull() ?: true
            val submit = args["submit"]?.toBooleanStrictOrNull() ?: false
            return if (selector == null && clear) {
                if (id != null) session.typeById(id, txt, submit) else session.typeText(description.orEmpty(), txt)
            } else {
                session.typeAdvanced(id = id, selector = selector, description = description, text = txt, clear = clear, pressEnter = submit)
            }
        }
    }

    class SelectOption(
        env: WorkspaceToolEnv,
        permissions: PermissionManager,
        browserManager: BrowserManager,
        contextKey: String
    ) : BaseSideEffect(env, permissions, browserManager, contextKey) {
        override val id = "browser.select"
        override val title = "Selecting option"
        override val description = "Selects an option in a <select> dropdown or ARIA combobox."
        override val requiredCapabilities = setOf(Capability.NETWORK, Capability.BROWSER)
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson =
            """{"type":"object","properties":{"id":{"type":"integer"},"selector":{"type":"string"},"description":{"type":"string"},"value":{"type":"string"}},"required":["value"]}"""

        override suspend fun act(session: com.neuron.ai.core.integration.BrowserSession, args: Map<String, String>): BrowserResult {
            val id = (args["id"] ?: args["elementId"])?.trim()?.toIntOrNull()
            val selector = args["selector"]?.takeIf { it.isNotBlank() }
            val description = args["description"]?.takeIf { it.isNotBlank() }
            val value = args["value"].orEmpty()
            return if (id == null && selector == null) {
                session.selectOption(description.orEmpty(), value)
            } else {
                session.selectAdvanced(id = id, selector = selector, description = description, value = value)
            }
        }
    }

    class BatchActions(
        env: WorkspaceToolEnv,
        permissions: PermissionManager,
        browserManager: BrowserManager,
        contextKey: String
    ) : BaseSideEffect(env, permissions, browserManager, contextKey) {
        override val id = "browser.batch"
        override val title = "Running browser workflow"
        override val description =
            "Executes a multi-step interactive browser workflow in ONE fast turn (up to 25 steps) with zero extra round-trips. " +
                "Supports: `open`, `click`, `multi_click` (`targets`), `type`/`fill`, `fill_form` (`fields` + `submitTarget`), " +
                "`select`, `hover`, `press` (`key`), granular `scroll` (`pixels`/`percent`/`pages`/`toText`/`toSelector`/`containerSelector`), " +
                "and `wait` / `wait_and_click` / `wait_and_type`. Any step accepts `delayAfterMs` (wait after action), `delayBeforeMs`, " +
                "or conditional triggers (`whenUrl`, `whenText`, `whenTextGone`, `whenSelector`, `timeoutMs`, `optional`)."
        override val requiredCapabilities = setOf(Capability.NETWORK, Capability.BROWSER)
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "steps": {
                  "type": "array",
                  "items": {
                    "type": "object",
                    "properties": {
                      "action": { "type": "string", "enum": ["open", "click", "multi_click", "type", "fill", "fill_form", "select", "hover", "press", "scroll", "wait", "wait_and_click", "wait_and_type", "wait_for_url", "back", "forward", "reload", "read", "eval"] },
                      "url": { "type": "string" },
                      "id": { "type": "integer" },
                      "selector": { "type": "string" },
                      "description": { "type": "string" },
                      "text": { "type": "string" },
                      "value": { "type": "string" },
                      "key": { "type": "string" },
                      "clear": { "type": "boolean" },
                      "submit": { "type": "boolean" },
                      "count": { "type": "integer" },
                      "targets": {
                        "type": "array",
                        "items": {
                          "type": "object",
                          "properties": {
                            "id": { "type": "integer" },
                            "selector": { "type": "string" },
                            "description": { "type": "string" }
                          }
                        }
                      },
                      "fields": {
                        "type": "array",
                        "items": {
                          "type": "object",
                          "properties": {
                            "id": { "type": "integer" },
                            "selector": { "type": "string" },
                            "description": { "type": "string" },
                            "value": { "type": "string" },
                            "text": { "type": "string" }
                          }
                        }
                      },
                      "submitTarget": {
                        "type": "object",
                        "properties": {
                          "id": { "type": "integer" },
                          "selector": { "type": "string" },
                          "description": { "type": "string" }
                        }
                      },
                      "direction": { "type": "string" },
                      "pixels": { "type": "integer" },
                      "percent": { "type": "integer" },
                      "pages": { "type": "number" },
                      "toText": { "type": "string" },
                      "toSelector": { "type": "string" },
                      "containerSelector": { "type": "string" },
                      "delayBeforeMs": { "type": "integer" },
                      "delayAfterMs": { "type": "integer" },
                      "whenUrl": { "type": "string" },
                      "whenText": { "type": "string" },
                      "whenTextGone": { "type": "string" },
                      "whenSelector": { "type": "string" },
                      "idle": { "type": "boolean" },
                      "ms": { "type": "integer" },
                      "optional": { "type": "boolean" },
                      "script": { "type": "string" }
                    }
                  }
                }
              },
              "required": ["steps"]
            }
        """.trimIndent()

        override suspend fun act(session: com.neuron.ai.core.integration.BrowserSession, args: Map<String, String>): BrowserResult =
            session.runBatch(args["_rawStepsJson"] ?: "[]")
    }

    class DownloadFile(
        private val env: WorkspaceToolEnv,
        private val permissions: PermissionManager,
        private val browserManager: BrowserManager,
        private val contextKey: String
    ) : Tool {
        override val id = "browser.download"
        override val title = "Downloading file"
        override val description =
            "Downloads a file URL using the browser's shared cookies and user-agent into the Neuron Download Manager."
        override val requiredCapabilities = setOf(Capability.NETWORK)
        override val riskLevel = RiskLevel.ELEVATED
        override val timeoutMs = 120_000L
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "url": { "type": "string", "description": "Direct https/http URL of the file to download" },
                "filename": { "type": "string", "description": "Optional filename override (e.g. report.pdf)" }
              },
              "required": ["url"]
            }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            gate(env, permissions)?.let { return it }
            val url = arg(argumentsJson, "url") ?: return ToolResult.Failure("Missing url.")
            val filename = arg(argumentsJson, "filename")
            val granted = permissions.request(
                capability = Capability.BROWSER,
                reason = "Download file from $url into Neuron Downloads?",
                requestedBy = title,
                riskLevel = RiskLevel.ELEVATED
            )
            if (!granted) return ToolResult.Denied("Download permission denied.")
            val session = browserManager.sessionFor(contextKey)
            val item = session.downloadFile(url, filename)
            return if (item.status == com.neuron.ai.core.integration.DownloadStatus.COMPLETED) {
                ToolResult.Success(
                    "Downloaded '${item.filename}' (${item.bytesDownloaded} bytes) -> ${item.localPath}. " +
                        "Visible in Live Browser → Download Manager."
                )
            } else {
                ToolResult.Failure("Download failed for '${item.filename}': ${item.error ?: item.status}")
            }
        }
    }

    class ManageDownloads(
        private val env: WorkspaceToolEnv,
        private val permissions: PermissionManager,
        private val browserManager: BrowserManager,
        private val contextKey: String
    ) : Tool {
        override val id = "browser.downloads"
        override val title = "Checking browser downloads"
        override val description = "Lists or manages files inside the browser's Download Manager ('list', 'clear', 'delete')."
        override val requiredCapabilities = setOf(Capability.NETWORK)
        override val riskLevel = RiskLevel.SAFE
        override val timeoutMs = 15_000L
        override val parametersSchemaJson = """
            {
              "type": "object",
              "properties": {
                "action": { "type": "string", "enum": ["list", "clear", "delete"] },
                "downloadId": { "type": "string" }
              }
            }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            gate(env, permissions)?.let { return it }
            val action = arg(argumentsJson, "action")?.lowercase() ?: "list"
            val id = arg(argumentsJson, "downloadId")
            val session = browserManager.sessionFor(contextKey)
            when (action) {
                "clear" -> session.clearCompletedDownloads()
                "delete" -> if (id != null) session.deleteDownload(id)
            }
            val list = session.downloads.firstOrNull() ?: emptyList()
            if (list.isEmpty()) return ToolResult.Success("No downloads recorded in this browser session.")
            val summary = list.joinToString("\n") { d ->
                "- [${d.id}] ${d.filename} · ${d.status} · ${d.bytesDownloaded} bytes" +
                    (d.localPath?.let { " -> $it" } ?: "")
            }
            return ToolResult.Success("Browser Downloads (${list.size}):\n$summary")
        }
    }

    abstract class BaseSideEffect(
        private val env: WorkspaceToolEnv,
        private val permissions: PermissionManager,
        private val browserManager: BrowserManager,
        private val contextKey: String
    ) : Tool {
        override val timeoutMs = 60_000L

        protected abstract suspend fun act(
            session: com.neuron.ai.core.integration.BrowserSession,
            args: Map<String, String>
        ): BrowserResult

        final override suspend fun execute(argumentsJson: String): ToolResult {
            gate(env, permissions)?.let { return it }
            val parsed = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
                ?: return ToolResult.Failure("Invalid arguments.")
            val args = mutableMapOf<String, String>()
            parsed.entries.forEach { (k, v) ->
                when (v) {
                    is JsonPrimitive -> args[k] = v.contentOrNull.orEmpty()
                    else -> when (k) {
                        "steps" -> args["_rawStepsJson"] = v.toString()
                        "targets", "clicks" -> args["_rawTargetsJson"] = v.toString()
                    }
                }
            }
            val session = browserManager.sessionFor(contextKey)
            val currentUrl = session.activeUrl().orEmpty()
            val localhostRegex = Regex("(?i)^https?://(localhost|127\\.0\\.0\\.1|0\\.0\\.0\\.0|\\[::1\\])(:\\d+)?(/.*)?$")
            val isCurrentLocal = localhostRegex.matches(currentUrl)
            val batchSteps = args["_rawStepsJson"]?.let {
                com.neuron.ai.data.browser.BrowserAutomationCore.parseBatchSteps(it, maxSteps = 25)
            }
            val batchOpensExternal = batchSteps?.any { step ->
                val targetUrl = step.url?.trim().orEmpty()
                targetUrl.isNotEmpty() && !localhostRegex.matches(targetUrl)
            } == true
            if (!isCurrentLocal || batchOpensExternal) {
                val granted = permissions.request(
                    capability = Capability.BROWSER,
                    reason = "$title will act on an external website. Allow?",
                    requestedBy = title,
                    riskLevel = RiskLevel.ELEVATED
                )
                if (!granted) return ToolResult.Denied("The user did not approve this browser action.")
            }
            return when (val result = act(session, args)) {
                is BrowserResult.Success -> ToolResult.Success(formatSnapshot(result.page, result.message))
                is BrowserResult.Failure -> ToolResult.Failure(result.message)
            }
        }
    }
}
