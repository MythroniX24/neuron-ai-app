package com.neuron.ai.data.agent

import com.neuron.ai.core.provider.ProposedToolCall
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import java.util.concurrent.atomic.AtomicLong

/**
 * Recovers tool calls the model emitted as PLAIN TEXT instead of using the
 * native function-calling channel. Smaller / quantized / vision models and
 * some OpenAI-compatible gateways do this: they print markup like
 *
 *   <tool_call><function-web.search><parameter-query>Elon Musk net worth 2025</parameter></function></tool_call>
 *   <tool_call>{"name":"web.search","arguments":{"query":"..."}}</tool_call>
 *   <tool_call>{"name":"web.search","parameters":{"query":"..."}}</tool_call>
 *
 * The model has the RIGHT intent — the transport is just wrong. Parsing here
 * keeps tool use working instead of dumping raw markup into the chat bubble.
 *
 * Deliberately REGEX-FREE: scanning is plain indexOf/substring — deterministic
 * across JVM/ART versions and trivially unit-testable. SECURITY: parsed ids
 * flow through the normal executor (unregistered ids yield "Unknown tool");
 * parsed arguments are untrusted model output exactly like native calls.
 */
object TextToolCallParser {

    private const val OPEN = "<tool_call>"
    private const val CLOSE = "</tool_call>"
    private const val FN = "<function"
    private const val PARAM = "<parameter"
    private const val PARAM_CLOSE = "</parameter>"

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val callSeq = AtomicLong(0L)

    private fun nextCallId(): String = "text-call-${callSeq.incrementAndGet()}-${System.nanoTime()}"

    /** One recovered tool call plus the raw text it was extracted from. */
    data class Recovered(
        val call: ProposedToolCall,
        /** The full raw block(s) this call was parsed from — caller strips it. */
        val rawBlocks: List<String>
    )

    /** True when the text contains tool-call markup worth stripping from UI. */
    fun looksLikeToolMarkup(text: String): Boolean = text.contains(OPEN)

    /**
     * Scans [text] for every tool-call block it can recover, in order.
     * Unclosed trailing blocks are honored (models truncate sometimes).
     * Returns an empty list when nothing parses — the text is then just
     * ordinary assistant output.
     */
    fun parse(text: String): List<Recovered> {
        if (!looksLikeToolMarkup(text)) return emptyList()
        val out = mutableListOf<Recovered>()
        var idx = text.indexOf(OPEN)
        while (idx >= 0) {
            val end = text.indexOf(CLOSE, idx + OPEN.length)
            val blockEnd = if (end >= 0) end else text.length
            parseBlock(text.substring(idx + OPEN.length, blockEnd).trim())?.let { out += it }
            if (end < 0) break
            idx = text.indexOf(OPEN, end + CLOSE.length)
        }
        return out
    }

    /**
     * Removes every tool-call block from [text] so raw markup never reaches
     * the chat bubble. Handles unclosed trailing blocks too.
     */
    fun stripToolMarkup(text: String): String {
        if (!looksLikeToolMarkup(text)) return text
        val sb = StringBuilder()
        var cursor = 0
        var idx = text.indexOf(OPEN)
        while (idx >= 0) {
            sb.append(text, cursor, idx)
            val end = text.indexOf(CLOSE, idx + OPEN.length)
            if (end < 0) {
                cursor = text.length
                break
            }
            cursor = end + CLOSE.length
            idx = text.indexOf(OPEN, cursor)
        }
        sb.append(text.substring(cursor))
        var out = sb.toString()
        while (out.contains("\n\n\n")) out = out.replace("\n\n\n", "\n\n")
        return out.trim()
    }

    // ---- block parsing ---------------------------------------------------------------------

    private fun parseBlock(block: String): Recovered? {
        if (nextFnTag(block, 0) >= 0) {
            parseXmlDashBlock(block)?.let { return it }
        }
        val trimmed = block.trimStart()
        if (trimmed.startsWith("{")) {
            parseJsonBlock(block)?.let { return it }
        }
        return parseFunctionAssignmentBlock(block)
            ?: parseJsonBlock(block)
            ?: parseXmlDashBlock(block)
    }

    /**
     * Some local models emit Qwen-style markup without the angle bracket
     * around the function tag:
     *
     *   <tool_call>
     *   function=terminal.run
     *   <parameter=command>date</parameter>
     *   </function>
     *   </tool_call>
     *
     * Treat that as the same call instead of leaking the raw block into chat.
     * Only consulted when no real `<function...>` opening tag exists.
     */
    private fun parseFunctionAssignmentBlock(block: String): Recovered? {
        if (nextFnTag(block, 0) >= 0) return null
        val fn = block.indexOf("function")
        if (fn < 0) return null
        var cursor = fn + "function".length
        while (cursor < block.length && block[cursor].isWhitespace()) cursor++
        if (cursor >= block.length || (block[cursor] != '=' && block[cursor] != ':' && block[cursor] != '-')) {
            return null
        }
        cursor++
        while (cursor < block.length && block[cursor].isWhitespace()) cursor++
        var end = cursor
        while (end < block.length && block[end] !in charArrayOf('\n', '\r', '<', '>')) end++
        val toolId = block.substring(cursor, end).trim().trim('"', '\'')
        if (toolId.isEmpty()) return null

        val parsedParams = parseParams(block)?.mapValues { (_, v) -> stripProtocolValueTags(v) }
        val argumentsJson = parsedParams?.let { buildParamsJson(it) }
            ?: block.indexOf('{').takeIf { it >= 0 }?.let { sanitizeArgumentsJson(block.substring(it)) }
            ?: "{}"
        return Recovered(
            call = ProposedToolCall(
                callId = nextCallId(),
                toolId = toolId,
                argumentsJson = argumentsJson
            ),
            rawBlocks = listOf(block)
        )
    }

    /** Parses every `<parameter-…>` / `<parameter=…>` tag in [block]. */
    private fun parseParams(block: String): LinkedHashMap<String, String>? {
        val params = LinkedHashMap<String, String>()
        var i = nextParamTag(block, 0)
        while (i >= 0) {
            val keyStart = i + PARAM.length + 1 // skip separator
            val keyEnd = block.indexOf('>', keyStart)
            if (keyEnd < 0) break
            val key = block.substring(keyStart, keyEnd).trim()
            if (key.isEmpty()) {
                i = nextParamTag(block, keyEnd + 1)
                continue
            }
            // Models close parameters three ways: "</parameter>", and the
            // named forms "</parameter-key>" / "</parameter=key>". Accept
            // whichever appears first after the value starts.
            val plainEnd = block.indexOf(PARAM_CLOSE, keyEnd + 1)
            val namedDash = block.indexOf("</parameter-$key>", keyEnd + 1)
            val namedEq = block.indexOf("</parameter=$key>", keyEnd + 1)
            val namedEnd = listOf(namedDash, namedEq).filter { it >= 0 }.minOrNull()
            val (valEnd, closerLen) = when {
                plainEnd >= 0 && (namedEnd == null || plainEnd < namedEnd) ->
                    plainEnd to PARAM_CLOSE.length
                namedEnd != null ->
                    namedEnd to (if (namedEnd == namedDash) "</parameter-$key>".length else "</parameter=$key>".length)
                else -> break
            }
            params[key] = block.substring(keyEnd + 1, valEnd).trim()
            i = nextParamTag(block, valEnd + closerLen)
        }
        return params.ifEmpty { null }
    }

    /** Index of the next REAL opening <function-…/>=… tag (skips closers). */
    private fun nextFnTag(text: String, from: Int): Int {
        var i = text.indexOf(FN, from)
        while (i >= 0) {
            val sepIdx = i + FN.length
            if (sepIdx < text.length && (text[sepIdx] == '-' || text[sepIdx] == '=')) return i
            i = text.indexOf(FN, i + 1)
        }
        return -1
    }

    /** Index of the next REAL opening <parameter-…/>=… tag (skips closers). */
    private fun nextParamTag(text: String, from: Int): Int {
        var i = text.indexOf(PARAM, from)
        while (i >= 0) {
            val sepIdx = i + PARAM.length
            if (sepIdx < text.length && (text[sepIdx] == '-' || text[sepIdx] == '=')) return i
            i = text.indexOf(PARAM, i + 1)
        }
        return -1
    }

    /** JSON style: {"name":"web.search","arguments":{...}} (supports nested function wrapper and stringified args). */
    private fun parseJsonBlock(block: String): Recovered? {
        val start = block.indexOf('{')
        if (start < 0) return null
        val obj: JsonObject = runCatching {
            json.parseToJsonElement(block.substring(start)).jsonObject
        }.getOrNull() ?: return null

        val nestedFn = obj["function"] as? JsonObject
        val name = ((nestedFn?.get("name") ?: obj["name"] ?: obj["tool"] ?: obj["function"]) as? JsonPrimitive)
            ?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val rawArgsEl = nestedFn?.get("arguments")
            ?: nestedFn?.get("parameters")
            ?: obj["arguments"]
            ?: obj["parameters"]
            ?: obj["args"]
        val argsJson = when (rawArgsEl) {
            is JsonObject -> rawArgsEl.toString()
            is JsonPrimitive -> if (rawArgsEl.isString) {
                val inner = rawArgsEl.content.trim()
                val parsedObj = runCatching { json.parseToJsonElement(inner).jsonObject }.getOrNull()
                parsedObj?.toString() ?: inner.ifBlank { "{}" }
            } else "{}"
            else -> "{}"
        }
        return Recovered(
            call = ProposedToolCall(
                callId = nextCallId(),
                toolId = name,
                argumentsJson = sanitizeArgumentsJson(argsJson)
            ),
            rawBlocks = listOf(block)
        )
    }

    /**
     * Tagged-parameter style — models emit BOTH separators:
     *   <function-web.search><parameter-query>…</parameter-query></function>   (dash)
     *   <function=web.read><parameter=url>…</parameter></function>             (equals)
     * Parameter values are raw text — NOT JSON; they are assembled into a
     * JSON object. When no parameter tags exist, an embedded JSON blob after
     * the first '{' is handed through as-is.
     */
    private fun parseXmlDashBlock(block: String): Recovered? {
        val fnStart = nextFnTag(block, 0)
        if (fnStart < 0) return null
        val nameStart = fnStart + FN.length + 1 // skip separator ('-' or '=')
        val nameEnd = block.indexOf('>', nameStart)
        if (nameEnd < 0) return null
        val toolId = block.substring(nameStart, nameEnd).trim()
        if (toolId.isEmpty()) return null

        val params = parseParams(block)?.mapValues { (_, v) -> stripProtocolValueTags(v) }
        val argumentsJson: String = if (params == null) {
            val brace = block.indexOf('{')
            if (brace >= 0) sanitizeArgumentsJson(block.substring(brace)) else "{}"
        } else {
            buildParamsJson(params)
        }

        return Recovered(
            call = ProposedToolCall(
                callId = nextCallId(),
                toolId = toolId,
                argumentsJson = argumentsJson
            ),
            rawBlocks = listOf(block)
        )
    }

    /** Builds {"k":"v",...}; integers/booleans stay quoted — tools coerce. */
    private fun buildParamsJson(params: Map<String, String>): String {
        val escape: (String) -> String = { value ->
            value.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "").replace("\t", "\\t")
        }
        return params.entries.joinToString(",", prefix = "{", postfix = "}") { (k, v) ->
            "\"${escape(k)}\":\"${escape(v)}\""
        }
    }

    private val protocolValueTagRegex = Regex("""</?value#[a-zA-Z0-9_-]+>|<(?:/)?(?:arg_value|\|?value\|?)>""")

    /**
     * Strips Qwen/OpenCode XML-hash value delimiter wrappers (e.g. `<value#62ac10dc>\n...`
     * or `</value#62ac10dc>`) leaked inside tool parameter strings while preserving valid code.
     */
    fun stripProtocolValueTags(value: String): String {
        if (!value.contains("<")) return value
        val cleaned = value
            .replace(Regex("""^(?:\s*</?value#[a-zA-Z0-9_-]+>\s*\r?\n?)+"""), "")
            .replace(Regex("""(?:\r?\n?\s*</?value#[a-zA-Z0-9_-]+>\s*)+$"""), "")
            .replace(protocolValueTagRegex, "")
        return cleaned.trimStart('\r', '\n').trimEnd()
    }

    /**
     * Recursively cleans leaked protocol wrapper tags from every string value inside
     * a JSON tool-call argument payload while preserving valid JSON structure.
     */
    fun sanitizeArgumentsJson(argumentsJson: String): String {
        if (!argumentsJson.contains("<value#") && !argumentsJson.contains("<arg_value>")) {
            return argumentsJson
        }
        val parsed = runCatching { json.parseToJsonElement(argumentsJson) }.getOrNull()
        return if (parsed != null) {
            cleanJsonElement(parsed).toString()
        } else {
            stripProtocolValueTags(argumentsJson)
        }
    }

    private fun cleanJsonElement(el: kotlinx.serialization.json.JsonElement): kotlinx.serialization.json.JsonElement =
        when (el) {
            is kotlinx.serialization.json.JsonPrimitive -> if (el.isString) {
                kotlinx.serialization.json.JsonPrimitive(stripProtocolValueTags(el.content))
            } else {
                el
            }
            is JsonObject -> kotlinx.serialization.json.JsonObject(
                el.mapValues { (_, v) -> cleanJsonElement(v) }
            )
            is kotlinx.serialization.json.JsonArray -> kotlinx.serialization.json.JsonArray(
                el.map { cleanJsonElement(it) }
            )
            else -> el
        }
}
