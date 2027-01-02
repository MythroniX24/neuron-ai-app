package com.neuron.ai.data.terminal

import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pure-JVM JSON-RPC 2.0 `Content-Length` stdio codec used by [LspClientManager].
 */
object LspJsonRpcCodec {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun encodeMessage(payloadJson: String): ByteArray {
        val body = payloadJson.toByteArray(Charsets.UTF_8)
        val header = "Content-Length: ${body.size}\r\n\r\n".toByteArray(Charsets.US_ASCII)
        return header + body
    }

    fun writeMessage(out: OutputStream, payload: JsonObject) {
        val bytes = encodeMessage(payload.toString())
        synchronized(out) {
            out.write(bytes)
            out.flush()
        }
    }

    /**
     * Reads one complete JSON-RPC 2.0 frame (`Content-Length: N\r\n\r\n<N bytes>`).
     * Returns `null` cleanly on EOF or malformed header.
     */
    fun readMessage(input: InputStream): JsonObject? {
        var contentLength = -1
        while (true) {
            val headerLine = readAsciiLine(input) ?: return null
            if (headerLine.isEmpty()) break
            val colon = headerLine.indexOf(':')
            if (colon > 0) {
                val key = headerLine.substring(0, colon).trim()
                val value = headerLine.substring(colon + 1).trim()
                if (key.equals("Content-Length", ignoreCase = true)) {
                    contentLength = value.toIntOrNull() ?: -1
                }
            }
        }
        if (contentLength <= 0 || contentLength > 8 * 1024 * 1024) return null
        val buf = ByteArray(contentLength)
        var offset = 0
        while (offset < contentLength) {
            val read = input.read(buf, offset, contentLength - offset)
            if (read < 0) return null
            offset += read
        }
        val text = String(buf, Charsets.UTF_8)
        return runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
    }

    private fun readAsciiLine(input: InputStream): String? {
        val bytes = ByteArrayOutputStream()
        var sawAny = false
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (!sawAny) null else bytes.toString(Charsets.US_ASCII.name()).trimEnd('\r')
            }
            sawAny = true
            if (b == '\n'.code) {
                return bytes.toString(Charsets.US_ASCII.name()).trimEnd('\r')
            }
            bytes.write(b)
            if (bytes.size() > 8192) return null
        }
    }
}

data class LspDiagnosticItem(
    val line: Int,
    val character: Int,
    val severity: Int,
    val message: String,
    val code: String? = null,
    val source: String? = null
) {
    val severityLabel: String
        get() = when (severity) {
            1 -> "ERROR"
            2 -> "WARNING"
            3 -> "INFO"
            4 -> "HINT"
            else -> "INFO"
        }
}

data class LspLocationItem(
    val path: String,
    val line: Int,
    val character: Int
)

data class LspTextEditItem(
    val path: String,
    val startLine: Int,
    val startChar: Int,
    val endLine: Int,
    val endChar: Int,
    val newText: String
)

data class LspServerSpec(
    val language: String,
    val candidates: List<Pair<String, List<String>>>,
    val installHint: String
)

sealed class LspAcquireOutcome {
    data class Ready(val session: LspClientSession) : LspAcquireOutcome()
    data class Unavailable(
        val language: String,
        val reason: String,
        val installHint: String
    ) : LspAcquireOutcome()
}

/**
 * Stateful JSON-RPC 2.0 stdio client for a single `(workspaceRoot, language)` LSP process.
 */
class LspClientSession(
    val workspaceRoot: File,
    val language: String,
    val binaryName: String,
    private val process: Process,
    private val scope: CoroutineScope
) {
    private val output = BufferedOutputStream(process.outputStream)
    private val input = BufferedInputStream(process.inputStream)
    private val nextId = AtomicInteger(1)
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<JsonObject?>>()
    private val diagnosticsByUri = ConcurrentHashMap<String, List<LspDiagnosticItem>>()
    private val docVersions = ConcurrentHashMap<String, Int>()
    private val ioMutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    @Volatile
    var lastUsedAtMs: Long = System.currentTimeMillis()
        private set

    @Volatile
    var initialized: Boolean = false
        private set

    @Volatile
    private var closed: Boolean = false

    init {
        Thread({
            try {
                while (!closed && process.isAlive) {
                    val msg = LspJsonRpcCodec.readMessage(input) ?: break
                    handleIncomingMessage(msg)
                }
            } catch (_: Throwable) {
                // Process closed or stream interrupted
            } finally {
                failAllPending()
            }
        }, "lsp-reader-$language").apply {
            isDaemon = true
            start()
        }
        // Drain stderr so server logs never block pipe buffers
        Thread({
            runCatching {
                process.errorStream.bufferedReader().use { r ->
                    while (r.readLine() != null) { /* discard */ }
                }
            }
        }, "lsp-err-$language").apply {
            isDaemon = true
            start()
        }
    }

    fun isAlive(): Boolean = !closed && process.isAlive

    fun touch() {
        lastUsedAtMs = System.currentTimeMillis()
    }

    suspend fun initialize(timeoutMs: Long = 8_000L): Boolean {
        touch()
        val rootUri = workspaceRoot.canonicalFile.toURI().toString().trimEnd('/')
        val params = buildJsonObject {
            put("processId", android.os.Process.myPid())
            put("rootUri", rootUri)
            put("workspaceFolders", buildJsonArray {
                add(buildJsonObject {
                    put("uri", rootUri)
                    put("name", workspaceRoot.name.ifBlank { "workspace" })
                })
            })
            put("capabilities", buildJsonObject {
                put("textDocument", buildJsonObject {
                    put("synchronization", buildJsonObject {
                        put("dynamicRegistration", false)
                        put("didSave", true)
                    })
                    put("publishDiagnostics", buildJsonObject {
                        put("relatedInformation", true)
                    })
                    put("definition", buildJsonObject { put("linkSupport", true) })
                    put("references", buildJsonObject { })
                    put("rename", buildJsonObject { put("prepareSupport", true) })
                })
                put("workspace", buildJsonObject {
                    put("workspaceFolders", true)
                })
            })
        }
        val resp = sendRequest("initialize", params, timeoutMs) ?: return false
        if (resp.containsKey("error")) return false
        sendNotification("initialized", buildJsonObject { })
        initialized = true
        return true
    }

    suspend fun syncDocument(file: File, text: String) {
        touch()
        val uri = file.canonicalFile.toURI().toString()
        val prevVersion = docVersions[uri]
        if (prevVersion == null) {
            docVersions[uri] = 1
            sendNotification(
                "textDocument/didOpen",
                buildJsonObject {
                    put("textDocument", buildJsonObject {
                        put("uri", uri)
                        put("languageId", language)
                        put("version", 1)
                        put("text", text)
                    })
                }
            )
        } else {
            val nextV = prevVersion + 1
            docVersions[uri] = nextV
            sendNotification(
                "textDocument/didChange",
                buildJsonObject {
                    put("textDocument", buildJsonObject {
                        put("uri", uri)
                        put("version", nextV)
                    })
                    put("contentChanges", buildJsonArray {
                        add(buildJsonObject { put("text", text) })
                    })
                }
            )
        }
    }

    suspend fun requestDiagnostics(file: File, text: String, waitMs: Long = 1_800L): List<LspDiagnosticItem> {
        val uri = file.canonicalFile.toURI().toString()
        syncDocument(file, text)
        val deadline = System.currentTimeMillis() + waitMs
        while (System.currentTimeMillis() < deadline) {
            val existing = diagnosticsByUri[uri]
            if (existing != null) return existing
            delay(120L)
        }
        return diagnosticsByUri[uri].orEmpty()
    }

    fun cachedDiagnostics(file: File): List<LspDiagnosticItem> {
        val uri = file.canonicalFile.toURI().toString()
        return diagnosticsByUri[uri].orEmpty()
    }

    suspend fun definition(file: File, text: String, lineZeroBased: Int, charZeroBased: Int): List<LspLocationItem> {
        syncDocument(file, text)
        val resp = sendRequest(
            "textDocument/definition",
            textDocumentPositionParams(file, lineZeroBased, charZeroBased),
            timeoutMs = 6_000L
        ) ?: return emptyList()
        return parseLocations(resp["result"])
    }

    suspend fun references(file: File, text: String, lineZeroBased: Int, charZeroBased: Int): List<LspLocationItem> {
        syncDocument(file, text)
        val params = buildJsonObject {
            put("textDocument", buildJsonObject { put("uri", file.canonicalFile.toURI().toString()) })
            put("position", buildJsonObject {
                put("line", lineZeroBased.coerceAtLeast(0))
                put("character", charZeroBased.coerceAtLeast(0))
            })
            put("context", buildJsonObject { put("includeDeclaration", true) })
        }
        val resp = sendRequest("textDocument/references", params, timeoutMs = 8_000L) ?: return emptyList()
        return parseLocations(resp["result"])
    }

    suspend fun rename(
        file: File,
        text: String,
        lineZeroBased: Int,
        charZeroBased: Int,
        newName: String
    ): List<LspTextEditItem> {
        syncDocument(file, text)
        val params = buildJsonObject {
            put("textDocument", buildJsonObject { put("uri", file.canonicalFile.toURI().toString()) })
            put("position", buildJsonObject {
                put("line", lineZeroBased.coerceAtLeast(0))
                put("character", charZeroBased.coerceAtLeast(0))
            })
            put("newName", newName)
        }
        val resp = sendRequest("textDocument/rename", params, timeoutMs = 8_000L) ?: return emptyList()
        return parseWorkspaceEdit(resp["result"])
    }

    suspend fun shutdown() {
        if (closed) return
        closed = true
        runCatching {
            withTimeoutOrNull(1_000L) {
                sendRequest("shutdown", buildJsonObject { }, timeoutMs = 800L)
            }
            sendNotification("exit", buildJsonObject { })
        }
        failAllPending()
        runCatching { output.close() }
        runCatching { input.close() }
        runCatching { process.destroy() }
        scope.launch(Dispatchers.IO) {
            delay(300L)
            if (runCatching { process.isAlive }.getOrDefault(false)) {
                runCatching { process.destroyForcibly() }
            }
        }
    }

    private fun textDocumentPositionParams(file: File, lineZeroBased: Int, charZeroBased: Int): JsonObject =
        buildJsonObject {
            put("textDocument", buildJsonObject { put("uri", file.canonicalFile.toURI().toString()) })
            put("position", buildJsonObject {
                put("line", lineZeroBased.coerceAtLeast(0))
                put("character", charZeroBased.coerceAtLeast(0))
            })
        }

    private suspend fun sendRequest(method: String, params: JsonObject, timeoutMs: Long): JsonObject? {
        if (!isAlive()) return null
        touch()
        val id = nextId.getAndIncrement()
        val deferred = CompletableDeferred<JsonObject?>()
        pending[id] = deferred
        val frame = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("method", method)
            put("params", params)
        }
        val sent = ioMutex.withLock {
            runCatching {
                withContext(Dispatchers.IO) {
                    LspJsonRpcCodec.writeMessage(output, frame)
                }
                true
            }.getOrDefault(false)
        }
        if (!sent) {
            pending.remove(id)
            return null
        }
        return try {
            withTimeoutOrNull(timeoutMs) { deferred.await() }
        } finally {
            pending.remove(id)
        }
    }

    private suspend fun sendNotification(method: String, params: JsonObject) {
        if (!isAlive()) return
        touch()
        val frame = buildJsonObject {
            put("jsonrpc", "2.0")
            put("method", method)
            put("params", params)
        }
        ioMutex.withLock {
            runCatching {
                withContext(Dispatchers.IO) {
                    LspJsonRpcCodec.writeMessage(output, frame)
                }
            }
        }
    }

    private fun handleIncomingMessage(msg: JsonObject) {
        val id = (msg["id"] as? JsonPrimitive)?.intOrNull
        val method = (msg["method"] as? JsonPrimitive)?.contentOrNull
        if (id != null && method == null) {
            pending.remove(id)?.complete(msg)
            return
        }
        if (method == "textDocument/publishDiagnostics") {
            val params = msg["params"]?.jsonObject ?: return
            val rawUri = params["uri"]?.jsonPrimitive?.contentOrNull ?: return
            val canonicalUri = uriToFile(rawUri)?.canonicalFile?.toURI()?.toString() ?: rawUri
            val diags = (params["diagnostics"] as? JsonArray)?.mapNotNull { el ->
                val d = el as? JsonObject ?: return@mapNotNull null
                val start = d["range"]?.jsonObject?.get("start")?.jsonObject ?: return@mapNotNull null
                LspDiagnosticItem(
                    line = (start["line"]?.jsonPrimitive?.intOrNull ?: 0) + 1,
                    character = (start["character"]?.jsonPrimitive?.intOrNull ?: 0) + 1,
                    severity = d["severity"]?.jsonPrimitive?.intOrNull ?: 3,
                    message = d["message"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    code = (d["code"] as? JsonPrimitive)?.contentOrNull,
                    source = (d["source"] as? JsonPrimitive)?.contentOrNull
                )
            }.orEmpty()
            diagnosticsByUri[canonicalUri] = diags
        } else if (id != null && method != null) {
            // Respond to server-initiated requests (e.g. workspace/configuration) so server never stalls
            runCatching {
                val reply = buildJsonObject {
                    put("jsonrpc", "2.0")
                    put("id", id)
                    put("result", JsonArray(emptyList()))
                }
                LspJsonRpcCodec.writeMessage(output, reply)
            }
        }
    }

    private fun parseLocations(result: JsonElement?): List<LspLocationItem> {
        if (result == null) return emptyList()
        val arr = when (result) {
            is JsonArray -> result
            is JsonObject -> JsonArray(listOf(result))
            else -> return emptyList()
        }
        return arr.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val uri = (obj["uri"] ?: obj["targetUri"])?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val range = (obj["range"] ?: obj["targetSelectionRange"] ?: obj["targetRange"])?.jsonObject ?: return@mapNotNull null
            val start = range["start"]?.jsonObject ?: return@mapNotNull null
            val file = uriToFile(uri) ?: return@mapNotNull null
            LspLocationItem(
                path = toWorkspaceRelative(file),
                line = (start["line"]?.jsonPrimitive?.intOrNull ?: 0) + 1,
                character = (start["character"]?.jsonPrimitive?.intOrNull ?: 0) + 1
            )
        }
    }

    private fun parseWorkspaceEdit(result: JsonElement?): List<LspTextEditItem> {
        val obj = result as? JsonObject ?: return emptyList()
        val out = mutableListOf<LspTextEditItem>()
        val changes = obj["changes"] as? JsonObject
        if (changes != null) {
            for ((uri, editsEl) in changes) {
                val file = uriToFile(uri) ?: continue
                val rel = toWorkspaceRelative(file)
                val editsArr = editsEl as? JsonArray ?: continue
                parseEditArray(rel, editsArr, out)
            }
        }
        val docChanges = obj["documentChanges"] as? JsonArray
        if (docChanges != null) {
            for (el in docChanges) {
                val dc = el as? JsonObject ?: continue
                val uri = dc["textDocument"]?.jsonObject?.get("uri")?.jsonPrimitive?.contentOrNull ?: continue
                val file = uriToFile(uri) ?: continue
                val rel = toWorkspaceRelative(file)
                val editsArr = dc["edits"] as? JsonArray ?: continue
                parseEditArray(rel, editsArr, out)
            }
        }
        return out
    }

    private fun parseEditArray(relPath: String, arr: JsonArray, out: MutableList<LspTextEditItem>) {
        for (item in arr) {
            val eObj = item as? JsonObject ?: continue
            val range = eObj["range"]?.jsonObject ?: continue
            val start = range["start"]?.jsonObject ?: continue
            val end = range["end"]?.jsonObject ?: continue
            out += LspTextEditItem(
                path = relPath,
                startLine = start["line"]?.jsonPrimitive?.intOrNull ?: continue,
                startChar = start["character"]?.jsonPrimitive?.intOrNull ?: continue,
                endLine = end["line"]?.jsonPrimitive?.intOrNull ?: continue,
                endChar = end["character"]?.jsonPrimitive?.intOrNull ?: continue,
                newText = eObj["newText"]?.jsonPrimitive?.contentOrNull ?: ""
            )
        }
    }

    private fun uriToFile(rawUri: String): File? = runCatching {
        if (rawUri.startsWith("file://")) File(URI(rawUri)) else File(rawUri)
    }.getOrNull()

    private fun toWorkspaceRelative(file: File): String {
        val wsPath = runCatching { workspaceRoot.canonicalPath }.getOrDefault(workspaceRoot.absolutePath)
        val filePath = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
        return if (filePath.startsWith("$wsPath${File.separator}")) {
            filePath.removePrefix("$wsPath${File.separator}").replace('\\', '/')
        } else {
            filePath
        }
    }

    private fun failAllPending() {
        val keys = pending.keys.toList()
        keys.forEach { key -> pending.remove(key)?.complete(null) }
    }
}

/**
 * WS5 Mobile-First Managed LSP Client Pool:
 * - Lazy-starts language servers keyed by `(workspaceRoot, language)`.
 * - Enforces max 2 warm processes concurrently (LRU eviction) and 4-minute idle auto-shutdown.
 * - Responds to Android [trimMemory] pressure via [shutdownAll].
 * - Degrades cleanly when Termux LSP binaries are not installed.
 */
object LspClientManager {

    private const val MAX_WARM_SESSIONS = 2
    private const val IDLE_TIMEOUT_MS = 240_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val poolMutex = Mutex()
    private val pool = object : LinkedHashMap<String, LspClientSession>(4, 0.75f, true) {}

    private val SERVER_SPECS: Map<String, LspServerSpec> = mapOf(
        "python" to LspServerSpec(
            language = "python",
            candidates = listOf(
                "pyright-langserver" to listOf("--stdio"),
                "ruff" to listOf("server"),
                "pylsp" to emptyList()
            ),
            installHint = "pkg install python && pip install pyright  (or: pkg install ruff)"
        ),
        "typescript" to LspServerSpec(
            language = "typescript",
            candidates = listOf(
                "typescript-language-server" to listOf("--stdio"),
                "vtsls" to listOf("--stdio")
            ),
            installHint = "pkg install nodejs-lts && npm install -g typescript-language-server typescript"
        ),
        "kotlin" to LspServerSpec(
            language = "kotlin",
            candidates = listOf("kotlin-language-server" to emptyList()),
            installHint = "Install kotlin-language-server inside Termux PATH"
        ),
        "rust" to LspServerSpec(
            language = "rust",
            candidates = listOf("rust-analyzer" to emptyList()),
            installHint = "pkg install rust-analyzer"
        ),
        "go" to LspServerSpec(
            language = "go",
            candidates = listOf("gopls" to emptyList()),
            installHint = "pkg install golang && go install golang.org/x/tools/gopls@latest"
        )
    )

    init {
        scope.launch {
            while (isActive) {
                delay(60_000L)
                evictIdleSessions()
            }
        }
    }

    fun detectLanguage(path: String): String? = when (File(path).extension.lowercase()) {
        "py", "pyw" -> "python"
        "ts", "tsx", "js", "jsx", "mjs", "cjs" -> "typescript"
        "kt", "kts" -> "kotlin"
        "rs" -> "rust"
        "go" -> "go"
        else -> null
    }

    fun specFor(language: String): LspServerSpec? = SERVER_SPECS[language.lowercase()]

    /**
     * Checks Termux / PRoot / Host PATH directories directly (without spawning a shell)
     * to discover whether any candidate binary for [language] exists on disk.
     */
    fun findLspBinary(context: Context?, language: String): Pair<String, List<String>>? {
        val spec = specFor(language) ?: return null
        val shellInfo = LinuxEnvironment.resolveShell(context)
        val candidateBinDirs = buildList {
            val homeDir = context?.filesDir?.let { File(it, "neuron_linux/home") }
            val usrDir = shellInfo.prefixDir
            when (shellInfo.mode) {
                LinuxEnvironment.ShellMode.NATIVE_TERMUX -> {
                    homeDir?.let {
                        add(File(it, ".npm-global/bin"))
                        add(File(it, ".local/bin"))
                    }
                    usrDir?.let { add(File(it, "bin")) }
                }
                LinuxEnvironment.ShellMode.INBUILT_PROOT_TERMUX -> {
                    homeDir?.let {
                        add(File(it, ".npm-global/bin"))
                        add(File(it, ".local/bin"))
                    }
                    usrDir?.let { add(File(it, "bin")) }
                }
                LinuxEnvironment.ShellMode.INBUILT_PROOT_ALPINE -> {
                    homeDir?.let {
                        add(File(it, ".npm-global/bin"))
                        add(File(it, ".local/bin"))
                    }
                    shellInfo.rootfsDir?.let { root ->
                        add(File(root, "usr/local/bin"))
                        add(File(root, "usr/bin"))
                    }
                }
                LinuxEnvironment.ShellMode.SYSTEM_TERMUX_APP -> {
                    usrDir?.let { add(File(it, "bin")) }
                }
                else -> Unit
            }
            System.getenv("PATH")?.split(':')?.filter { it.isNotBlank() }?.forEach { add(File(it)) }
        }
        for ((binary, args) in spec.candidates) {
            for (dir in candidateBinDirs) {
                val f = File(dir, binary)
                if (LinuxEnvironment.isFileOrSymlink(f)) {
                    return binary to args
                }
            }
        }
        return null
    }

    suspend fun acquireSession(
        context: Context?,
        workspaceRoot: File,
        language: String
    ): LspAcquireOutcome = poolMutex.withLock {
        val spec = specFor(language) ?: return@withLock LspAcquireOutcome.Unavailable(
            language = language,
            reason = "No LSP configuration registered for '$language'.",
            installHint = ""
        )
        val canonRoot = runCatching { workspaceRoot.canonicalFile }.getOrDefault(workspaceRoot)
        val key = "${canonRoot.absolutePath}::$language"
        pool[key]?.let { existing ->
            if (existing.isAlive() && existing.initialized) {
                existing.touch()
                return@withLock LspAcquireOutcome.Ready(existing)
            } else {
                pool.remove(key)
                runCatching { existing.shutdown() }
            }
        }

        val resolved = findLspBinary(context, language) ?: return@withLock LspAcquireOutcome.Unavailable(
            language = language,
            reason = "LSP binary (${spec.candidates.joinToString(" / ") { it.first }}) is not installed in Termux/PATH.",
            installHint = spec.installHint
        )

        // Evict LRU if pool is at capacity before starting a new language server
        while (pool.size >= MAX_WARM_SESSIONS) {
            val eldestKey = pool.entries.firstOrNull()?.key ?: break
            val victim = pool.remove(eldestKey)
            if (victim != null) {
                runCatching { victim.shutdown() }
            }
        }

        val shellInfo = LinuxEnvironment.resolveShell(context)
        val execCmd = buildString {
            append(resolved.first)
            if (resolved.second.isNotEmpty()) {
                append(' ')
                append(resolved.second.joinToString(" "))
            }
        }
        val argv = if (context != null) {
            LinuxEnvironment.buildProcessCommand(
                context = context,
                shellInfo = shellInfo,
                command = execCmd,
                workingDir = canonRoot,
                allowExternalStorageMount = true
            )
        } else {
            listOf(resolved.first) + resolved.second
        }

        val started = runCatching {
            val pb = ProcessBuilder(argv)
            if (context != null) {
                val procEnv = LinuxEnvironment.buildEnvironmentForShell(context, shellInfo, canonRoot)
                if (shellInfo.mode != LinuxEnvironment.ShellMode.NATIVE_TERMUX &&
                    shellInfo.mode != LinuxEnvironment.ShellMode.SYSTEM_TERMUX_APP
                ) {
                    pb.environment().remove("LD_PRELOAD")
                }
                pb.environment().putAll(procEnv)
                if (shellInfo.mode != LinuxEnvironment.ShellMode.NATIVE_TERMUX &&
                    shellInfo.mode != LinuxEnvironment.ShellMode.SYSTEM_TERMUX_APP
                ) {
                    pb.environment().remove("LD_PRELOAD")
                }
            }
            if (canonRoot.isDirectory) pb.directory(canonRoot)
            val proc = pb.start()
            LspClientSession(canonRoot, language, resolved.first, proc, scope)
        }.getOrElse { err ->
            return@withLock LspAcquireOutcome.Unavailable(
                language = language,
                reason = "Failed to start ${resolved.first}: ${err.message ?: err.javaClass.simpleName}",
                installHint = spec.installHint
            )
        }

        val ok = started.initialize(timeoutMs = 8_000L)
        if (!ok) {
            runCatching { started.shutdown() }
            return@withLock LspAcquireOutcome.Unavailable(
                language = language,
                reason = "${resolved.first} did not respond to LSP initialize handshake within 8s.",
                installHint = spec.installHint
            )
        }
        pool[key] = started
        LspAcquireOutcome.Ready(started)
    }

    suspend fun evictIdleSessions() {
        val toClose = mutableListOf<LspClientSession>()
        poolMutex.withLock {
            val now = System.currentTimeMillis()
            val expired = pool.entries.filter { (_, session) ->
                !session.isAlive() || (now - session.lastUsedAtMs) > IDLE_TIMEOUT_MS
            }.map { it.key }
            expired.forEach { k -> pool.remove(k)?.let { toClose += it } }
        }
        toClose.forEach { runCatching { it.shutdown() } }
    }

    fun shutdownAll() {
        scope.launch {
            val all = poolMutex.withLock {
                val copy = pool.values.toList()
                pool.clear()
                copy
            }
            all.forEach { runCatching { it.shutdown() } }
        }
    }
}
