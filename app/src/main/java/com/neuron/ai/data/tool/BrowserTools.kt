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
                appendLine("URL: ${page.url} (scroll ${page.scrollPercent}%, tab ${page.activeTabIndex + 1}/${page.tabCount})")
                val indexStr = page.formatInteractiveIndex(45)
                if (indexStr.isNotBlank()) {
                    appendLine("\n[Interactive Elements — use id with browser.click / browser.type / browser.batch]:")
                    appendLine(indexStr)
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
        override val description = "Scrolls the live page ('down', 'up', 'top', or 'bottom') and refreshes element IDs."
        override val requiredCapabilities = setOf(Capability.NETWORK)
        override val riskLevel = RiskLevel.SAFE
        override val timeoutMs = 20_000L
        override val parametersSchemaJson =
            """{"type":"object","properties":{"direction":{"type":"string","enum":["down","up","top","bottom"]}}}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            gate(env, permissions)?.let { return it }
            val dir = arg(argumentsJson, "direction") ?: "down"
            val session = browserManager.sessionFor(contextKey)
            return when (val result = session.scroll(dir)) {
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
        override val description = "Waits briefly for dynamic content/selector to appear on a JS app."
        override val requiredCapabilities = setOf(Capability.NETWORK)
        override val riskLevel = RiskLevel.SAFE
        override val timeoutMs = 20_000L
        override val parametersSchemaJson =
            """{"type":"object","properties":{"text":{"type":"string"},"waitMs":{"type":"integer"}}}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            gate(env, permissions)?.let { return it }
            val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
            val text = (obj?.get("text") as? JsonPrimitive)?.contentOrNull
            val ms = (obj?.get("waitMs") as? JsonPrimitive)?.let { it.longOrNull ?: it.contentOrNull?.toLongOrNull() } ?: 1_500L
            val session = browserManager.sessionFor(contextKey)
            return when (val result = session.waitForContent(text, ms)) {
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
            "Clicks an interactive element by its Set-of-Marks numeric 'id' (preferred) or visible label 'description'."
        override val requiredCapabilities = setOf(Capability.NETWORK, Capability.BROWSER)
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson =
            """{"type":"object","properties":{"id":{"type":"integer"},"description":{"type":"string"}}}"""

        override suspend fun act(session: com.neuron.ai.core.integration.BrowserSession, args: Map<String, String>): BrowserResult {
            val id = args["id"]?.toIntOrNull()
            return if (id != null) session.clickById(id)
            else session.clickElement(args["description"].orEmpty())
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
            "Types text into an input matched by Set-of-Marks 'id' (preferred) or 'description', optionally pressing Enter ('submit': true)."
        override val requiredCapabilities = setOf(Capability.NETWORK, Capability.BROWSER)
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson =
            """{"type":"object","properties":{"id":{"type":"integer"},"description":{"type":"string"},"text":{"type":"string"},"submit":{"type":"boolean"}},"required":["text"]}"""

        override suspend fun act(session: com.neuron.ai.core.integration.BrowserSession, args: Map<String, String>): BrowserResult {
            val id = args["id"]?.toIntOrNull()
            val txt = args["text"].orEmpty()
            val submit = args["submit"]?.toBooleanStrictOrNull() ?: false
            return if (id != null) session.typeById(id, txt, submit)
            else session.typeText(args["description"].orEmpty(), txt)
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
        override val description = "Selects an option in a page dropdown."
        override val requiredCapabilities = setOf(Capability.NETWORK, Capability.BROWSER)
        override val riskLevel = RiskLevel.ELEVATED
        override val parametersSchemaJson =
            """{"type":"object","properties":{"description":{"type":"string"},"value":{"type":"string"}},"required":["description","value"]}"""

        override suspend fun act(session: com.neuron.ai.core.integration.BrowserSession, args: Map<String, String>): BrowserResult =
            session.selectOption(args["description"].orEmpty(), args["value"].orEmpty())
    }

    class BatchActions(
        env: WorkspaceToolEnv,
        permissions: PermissionManager,
        browserManager: BrowserManager,
        contextKey: String
    ) : BaseSideEffect(env, permissions, browserManager, contextKey) {
        override val id = "browser.batch"
        override val title = "Running browser steps"
        override val description =
            "Executes multiple sequential browser steps (open, type, click, scroll, wait) in ONE fast turn without extra round-trips."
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
                      "action": { "type": "string", "enum": ["open", "click", "type", "scroll", "wait"] },
                      "url": { "type": "string" },
                      "id": { "type": "integer" },
                      "description": { "type": "string" },
                      "text": { "type": "string" },
                      "submit": { "type": "boolean" },
                      "direction": { "type": "string" },
                      "ms": { "type": "integer" }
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
                    else -> if (k == "steps") args["_rawStepsJson"] = v.toString()
                }
            }
            val session = browserManager.sessionFor(contextKey)
            val currentUrl = session.activeUrl().orEmpty()
            val isLocalhost = Regex("(?i)^https?://(localhost|127\\.0\\.0\\.1|\\[::1\\])(:\\d+)?(/.*)?$").matches(currentUrl)
            if (!isLocalhost) {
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
