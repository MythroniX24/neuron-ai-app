package com.neuron.ai.data.provider

import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.provider.ProviderConfig
import com.neuron.ai.core.settings.SettingsRepository
import com.neuron.ai.data.terminal.TerminalLine
import com.neuron.ai.data.terminal.TerminalManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

data class OmniRouteStatus(
    val installed: Boolean = false,
    val running: Boolean = false,
    val busy: Boolean = false,
    val port: Int = 20128,
    val dashboardUrl: String = "http://127.0.0.1:20128/dashboard",
    val baseUrl: String = "http://127.0.0.1:20128/v1",
    val importedModels: List<String> = emptyList(),
    val logs: List<String> = emptyList(),
    val lastError: String? = null
)

/**
 * Real controller for the local **OmniRoute** universal AI gateway (`npm install -g omniroute`).
 * Installs & runs via [TerminalManager], auto-starts on app launch when enabled, probes
 * `/v1/models` over HTTP, and imports discovered models directly into [ProviderRepository].
 */
class OmniRouteManager(
    private val terminalManager: TerminalManager,
    private val providerRepository: ProviderRepository,
    private val settingsRepository: SettingsRepository,
    private val dispatchers: DispatcherProvider
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val http = OkHttpClient.Builder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .build()

    private val _status = MutableStateFlow(OmniRouteStatus())
    val status: StateFlow<OmniRouteStatus> = _status.asStateFlow()

    private var activeOp: Job? = null

    private fun shellPathPrefix(): String =
        "export PATH=\"/data/data/com.termux/files/usr/bin:\$HOME/.npm-global/bin:\$HOME/.local/bin:\$PATH\"; "

    suspend fun refreshStatus(): OmniRouteStatus = withContext(dispatchers.io) {
        val port = settingsRepository.omniRoutePort.first()
        val existingConfig = providerRepository.config(OMNIROUTE_PROVIDER_ID)
        val installed = probeInstalled()
        val running = probeRunning(port)
        val next = _status.value.copy(
            installed = installed,
            running = running,
            port = port,
            dashboardUrl = "http://127.0.0.1:$port/dashboard",
            baseUrl = "http://127.0.0.1:$port/v1",
            importedModels = existingConfig?.modelIds ?: _status.value.importedModels
        )
        _status.value = next
        next
    }

    suspend fun startIfAutoEnabled() = withContext(dispatchers.io) {
        val auto = settingsRepository.omniRouteAutoStart.first()
        val port = settingsRepository.omniRoutePort.first()
        refreshStatus()
        if (auto && _status.value.installed && !_status.value.running) {
            appendLog("Auto-starting OmniRoute on port $port…")
            startServer(port)
        }
    }

    suspend fun setAutoStart(enabled: Boolean) {
        settingsRepository.setOmniRouteAutoStart(enabled)
    }

    suspend fun setPort(port: Int) {
        val normalized = port.coerceIn(1024, 65535)
        settingsRepository.setOmniRoutePort(normalized)
        _status.value = _status.value.copy(
            port = normalized,
            dashboardUrl = "http://127.0.0.1:$normalized/dashboard",
            baseUrl = "http://127.0.0.1:$normalized/v1"
        )
    }

    fun installOmniRoute() {
        if (_status.value.busy) return
        activeOp = scope.launch {
            _status.value = _status.value.copy(busy = true, lastError = null)
            appendLog("Checking Node.js & npm in Linux/Termux runtime…")
            val installScript = buildString {
                append(shellPathPrefix())
                append(
                    """
                    mkdir -p "${'$'}HOME/.npm-global/bin"
                    if ! command -v node >/dev/null 2>&1 || ! command -v npm >/dev/null 2>&1; then
                      echo "[omniroute] Installing Node.js & npm..."
                      if command -v pkg >/dev/null 2>&1; then
                        pkg update -y && (pkg install -y nodejs-lts || pkg install -y nodejs)
                      elif command -v apt-get >/dev/null 2>&1; then
                        DEBIAN_FRONTEND=noninteractive apt-get update -y
                        DEBIAN_FRONTEND=noninteractive apt-get install -y nodejs-lts || DEBIAN_FRONTEND=noninteractive apt-get install -y nodejs
                        if ! command -v npm >/dev/null 2>&1; then
                          DEBIAN_FRONTEND=noninteractive apt-get install -y npm || true
                        fi
                      elif command -v apk >/dev/null 2>&1; then
                        apk add --no-cache nodejs npm
                      fi
                    fi
                    if ! command -v node >/dev/null 2>&1 || ! command -v npm >/dev/null 2>&1; then
                      echo "[omniroute] Node.js & npm unavailable. Install Termux or Alpine rootfs in Environment Setup first."
                      exit 1
                    fi
                    npm config set prefix "${'$'}HOME/.npm-global" >/dev/null 2>&1 || true
                    echo "[omniroute] Running npm install -g omniroute..."
                    if ! npm install -g --prefix "${'$'}HOME/.npm-global" omniroute --foreground-scripts; then
                      echo "[omniroute] Installing build tools and retrying omniroute install..."
                      if command -v pkg >/dev/null 2>&1; then
                        pkg install -y python make clang || true
                      elif command -v apt-get >/dev/null 2>&1; then
                        DEBIAN_FRONTEND=noninteractive apt-get install -y python3 make clang || true
                      elif command -v apk >/dev/null 2>&1; then
                        apk add --no-cache python3 make g++ || true
                      fi
                      npm install -g --prefix "${'$'}HOME/.npm-global" omniroute --foreground-scripts
                    fi
                    command -v omniroute || ls -la "${'$'}HOME/.npm-global/bin"
                    """.trimIndent()
                )
            }
            val (code, out) = runShellCommand(installScript, timeoutMs = 300_000L)
            val ok = code == 0 && probeInstalled()
            _status.value = _status.value.copy(
                busy = false,
                installed = ok,
                lastError = if (ok) null else "Install failed (exit $code). Check terminal log above."
            )
            if (!ok && out.isNotBlank()) appendLog(out.takeLast(600))
        }
    }

    suspend fun startServer(portOverride: Int? = null): Boolean = withContext(dispatchers.io) {
        val port = (portOverride ?: settingsRepository.omniRoutePort.first()).coerceIn(1024, 65535)
        if (portOverride != null) setPort(port)
        _status.value = _status.value.copy(busy = true, lastError = null)

        if (!probeInstalled()) {
            val err = "OmniRoute is not installed yet. Tap Install OmniRoute first."
            _status.value = _status.value.copy(busy = false, installed = false, lastError = err)
            appendLog(err)
            return@withContext false
        }

        if (probeRunning(port)) {
            _status.value = _status.value.copy(busy = false, running = true)
            appendLog("OmniRoute is already running on http://127.0.0.1:$port")
            return@withContext true
        }

        appendLog("Starting OmniRoute daemon on port $port…")
        val launchCmd = buildString {
            append(shellPathPrefix())
            append(
                """
                OMNI_BIN="${'$'}(command -v omniroute || echo "${'$'}HOME/.npm-global/bin/omniroute")"
                pkill -f "omniroute" >/dev/null 2>&1 || true
                nohup "${'$'}OMNI_BIN" --port $port > "${'$'}HOME/.omniroute.log" 2>&1 &
                sleep 1
                tail -n 20 "${'$'}HOME/.omniroute.log" || true
                """.trimIndent()
            )
        }
        runShellCommand(launchCmd, timeoutMs = 20_000L)

        var ready = false
        for (attempt in 1..15) {
            if (probeRunning(port)) {
                ready = true
                break
            }
            delay(500)
        }

        if (!ready) {
            val (_, logTail) = runShellCommand("tail -n 30 \"\$HOME/.omniroute.log\" 2>/dev/null || true", 5_000L)
            if (logTail.isNotBlank()) appendLog(logTail)
        } else {
            appendLog("OmniRoute ready at http://127.0.0.1:$port/v1")
        }

        _status.value = _status.value.copy(
            busy = false,
            running = ready,
            lastError = if (ready) null else "OmniRoute did not respond on port $port. Inspect log."
        )
        ready
    }

    suspend fun stopServer() = withContext(dispatchers.io) {
        _status.value = _status.value.copy(busy = true)
        runShellCommand("pkill -f \"omniroute\" >/dev/null 2>&1 || true", 8_000L)
        appendLog("Stopped OmniRoute server.")
        _status.value = _status.value.copy(busy = false, running = false)
    }

    suspend fun importModels(portOverride: Int? = null, apiKey: String? = null): Result<List<String>> =
        withContext(dispatchers.io) {
            val port = (portOverride ?: settingsRepository.omniRoutePort.first()).coerceIn(1024, 65535)
            val baseUrl = "http://127.0.0.1:$port/v1"
            if (!probeRunning(port)) {
                val started = startServer(port)
                if (!started) {
                    val msg = "OmniRoute server is not running on port $port. Start server first."
                    _status.value = _status.value.copy(lastError = msg)
                    return@withContext Result.failure(IllegalStateException(msg))
                }
            }

            val candidatePaths = listOf("/v1/models", "/api/v1/models", "/api/models", "/models")
            var lastErr: Throwable? = null
            var discoveredList: List<String>? = null

            for (path in candidatePaths) {
                val url = "http://127.0.0.1:$port$path"
                val attempt = runCatching {
                    val reqBuilder = Request.Builder().url(url)
                    if (!apiKey.isNullOrBlank()) {
                        reqBuilder.header("Authorization", "Bearer ${apiKey.trim()}")
                    }
                    http.newCall(reqBuilder.build()).execute().use { resp ->
                        if (!resp.isSuccessful) error("HTTP ${resp.code} at $path")
                        val raw = resp.body?.string().orEmpty()
                        extractModelIds(raw)
                    }
                }
                val items = attempt.getOrNull()
                if (!items.isNullOrEmpty()) {
                    discoveredList = items
                    break
                } else {
                    lastErr = attempt.exceptionOrNull()
                }
            }

            if (discoveredList == null && lastErr != null) {
                val msg = "Model import failed: ${lastErr.message}"
                _status.value = _status.value.copy(lastError = msg)
                appendLog(msg)
                return@withContext Result.failure(lastErr)
            }

            val models = discoveredList.orEmpty()
            val merged = (listOf("auto", "auto/coding", "auto/fast") + models).distinct()
            val existing = providerRepository.config(OMNIROUTE_PROVIDER_ID)
            val config = ProviderConfig(
                id = OMNIROUTE_PROVIDER_ID,
                kind = ProviderConfig.Kind.OPENAI_COMPATIBLE,
                displayName = "OmniRoute",
                baseUrl = baseUrl,
                credentialKey = existing?.credentialKey ?: providerRepository.newCredentialKey(),
                defaultModelId = existing?.defaultModelId?.takeIf { it in merged } ?: merged.firstOrNull(),
                modelIds = merged,
                visionEnabled = true,
                toolsEnabled = true,
                enabled = true
            )
            providerRepository.save(config, apiKey?.takeIf { it.isNotBlank() })
            _status.value = _status.value.copy(
                running = true,
                importedModels = merged,
                lastError = null
            )
            appendLog("Imported ${merged.size} model(s) into AI Providers.")
            Result.success(merged)
        }

    private fun extractModelIds(raw: String): List<String> {
        val el = json.parseToJsonElement(raw)
        val arr = when (el) {
            is JsonArray -> el
            is JsonObject -> (el["data"] as? JsonArray)
                ?: (el["models"] as? JsonArray)
                ?: (el["items"] as? JsonArray)
                ?: JsonArray(emptyList())
            else -> JsonArray(emptyList())
        }
        return arr.mapNotNull { item ->
            when (item) {
                is JsonPrimitive -> item.contentOrNull?.trim()
                is JsonObject -> ((item["id"] ?: item["name"] ?: item["model"]) as? JsonPrimitive)?.contentOrNull?.trim()
                else -> null
            }
        }.filter { it.isNotBlank() }.distinct()
    }

    private suspend fun probeInstalled(): Boolean {
        val (code, out) = runShellCommand(
            cmd = shellPathPrefix() +
                "if command -v omniroute >/dev/null 2>&1 || [ -x \"\$HOME/.npm-global/bin/omniroute\" ] || [ -f \"\$HOME/.npm-global/lib/node_modules/omniroute/package.json\" ]; then printf '__OMNI_%s__\\n' 'READY'; fi",
            timeoutMs = 8_000L,
            logToUi = false
        )
        return code == 0 && out.contains("__OMNI_READY__")
    }

    private fun probeRunning(port: Int): Boolean = runCatching {
        val req = Request.Builder().url("http://127.0.0.1:$port/v1/models").build()
        http.newCall(req).execute().use { resp -> resp.code in 200..499 }
    }.getOrDefault(false)

    private suspend fun runShellCommand(
        cmd: String,
        timeoutMs: Long,
        logToUi: Boolean = true
    ): Pair<Int, String> {
        val session = terminalManager.sessionFor(SESSION_KEY, null, null)
        val seqBefore = session.output.value.lastOrNull()?.seq ?: 0L
        val exitCode = session.execute(
            command = cmd,
            timeoutMs = timeoutMs,
            showExitSummary = false,
            promptEcho = ""
        )
        val lines = session.output.value
            .filter { it.seq > seqBefore && it.stream != TerminalLine.Stream.SYSTEM }
            .map { line ->
                val clean = if (line.stream == TerminalLine.Stream.STDERR) "[err] ${line.text}" else line.text
                if (logToUi) appendLog(clean)
                clean
            }
        return exitCode to lines.joinToString("\n")
    }

    private fun appendLog(line: String) {
        if (line.isBlank()) return
        val merged = (_status.value.logs + line.lines()).takeLast(80)
        _status.value = _status.value.copy(logs = merged)
    }

    companion object {
        const val OMNIROUTE_PROVIDER_ID = "omniroute"
        private const val SESSION_KEY = "omniroute-service"
    }
}
