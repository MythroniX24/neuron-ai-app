package com.neuron.ai.data.provider

import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.provider.ProviderConfig
import com.neuron.ai.core.settings.SettingsRepository
import com.neuron.ai.data.terminal.LinuxDistro
import com.neuron.ai.data.terminal.LinuxEnvironment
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

data class OmniRouteStatus(
    val installed: Boolean = false,
    val running: Boolean = false,
    val busy: Boolean = false,
    val port: Int = 20128,
    val dashboardUrl: String = "http://127.0.0.1:20128/dashboard",
    val baseUrl: String = "http://127.0.0.1:20128/v1",
    val importedModels: List<String> = emptyList(),
    val logs: List<String> = emptyList(),
    val lastError: String? = null,
    val statusMessage: String? = null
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
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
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

    fun cancelInstall() {
        activeOp?.cancel()
        activeOp = null
        terminalManager.closeSession(SESSION_KEY)
        _status.value = _status.value.copy(busy = false, statusMessage = "Cancelled")
        appendLog("Installation cancelled by user.")
    }

    fun runDebugDiagnostics() {
        if (_status.value.busy) return
        activeOp = scope.launch {
            _status.value = _status.value.copy(
                busy = true,
                lastError = null,
                statusMessage = "Running diagnostics…",
                logs = emptyList()
            )
            val shellInfo = terminalManager.activeShellInfo()
            appendLog("=== OmniRoute Debug Check ===")
            appendLog("Shell Mode: ${shellInfo.mode.name} (${shellInfo.name})")
            appendLog("Shell Path: ${shellInfo.path}")

            val npmOk = probeHttpOk("https://registry.npmjs.org/omniroute")
            val mirror = probeFastestTermuxMirror()
            appendLog("Android HTTPS registry.npmjs.org: ${if (npmOk) "OK" else "FAIL"}")
            appendLog("Android HTTPS fastest Termux mirror: $mirror")

            runShellCommand(
                cmd = shellPathPrefix() + """
                    echo "uname: ${'$'}(uname -sm)"
                    echo "uid: ${'$'}(id)"
                    echo "prefix: ${'$'}{PREFIX:-unset}"
                    echo "ssl_cert: ${'$'}{SSL_CERT_FILE:-unset} (${'$'}( [ -s "${'$'}{SSL_CERT_FILE:-/none}" ] && wc -c < "${'$'}SSL_CERT_FILE" || echo 0 ) bytes)"
                    for bin in pkg apt-get dpkg apk curl node npm omniroute; do
                      printf "  %-10s -> %s\n" "${'$'}bin" "${'$'}(command -v "${'$'}bin" 2>/dev/null || echo missing)"
                    done
                    if command -v node >/dev/null 2>&1; then
                      echo "node -v: ${'$'}(node -v 2>&1 || true)"
                      echo "npm -v:  ${'$'}(npm -v 2>&1 || true)"
                    fi
                    if command -v curl >/dev/null 2>&1; then
                      echo "PRoot curl test:"
                      curl -sS -I --max-time 6 https://registry.npmjs.org/omniroute | head -n 3 || echo "PRoot curl failed ($?)"
                    fi
                """.trimIndent(),
                timeoutMs = 20_000L
            )
            appendLog("=== End Debug Check ===")
            _status.value = _status.value.copy(busy = false, statusMessage = null)
        }
    }

    fun installOmniRoute() {
        if (_status.value.busy) return
        activeOp = scope.launch {
            _status.value = _status.value.copy(
                busy = true,
                lastError = null,
                statusMessage = "Checking Linux runtime…",
                logs = emptyList()
            )
            try {
                val appCtx = terminalManager.appContext()
                val shellInfo = terminalManager.activeShellInfo()
                appendLog("[omniroute] Active runtime: ${shellInfo.name} (${shellInfo.mode.name})")

                if (!shellInfo.isTermuxOrLinux || shellInfo.mode == LinuxEnvironment.ShellMode.INBUILT_BUSYBOX || shellInfo.mode == LinuxEnvironment.ShellMode.SYSTEM_FALLBACK) {
                    val err = "Full Linux/Termux rootfs required. Open Settings → Environment Setup and install Termux Bootstrap or Alpine Linux first."
                    appendLog("[omniroute] $err")
                    _status.value = _status.value.copy(busy = false, installed = false, lastError = err, statusMessage = null)
                    return@launch
                }

                // 1. Pre-configure rootfs TLS certs, APT sandbox config & OkHttp-verified mirror
                var fastTermuxMirror = "https://packages.termux.dev/apt/termux-main"
                if (appCtx != null && shellInfo.mode == LinuxEnvironment.ShellMode.INBUILT_PROOT_TERMUX) {
                    _status.value = _status.value.copy(statusMessage = "Probing Termux mirrors & updating CA certs…")
                    val termuxRoot = LinuxEnvironment.distroDir(appCtx, LinuxDistro.TERMUX)
                    fastTermuxMirror = probeFastestTermuxMirror()
                    appendLog("[omniroute] Selected mirror via Android HTTPS: $fastTermuxMirror")
                    LinuxEnvironment.ensureAptAndMirrorDefaults(termuxRoot, fastTermuxMirror)
                } else if (appCtx != null && shellInfo.mode == LinuxEnvironment.ShellMode.INBUILT_PROOT_ALPINE) {
                    val alpineRoot = LinuxEnvironment.distroDir(appCtx, LinuxDistro.ALPINE)
                    LinuxEnvironment.ensureSystemCaBundlePem(File(alpineRoot, "etc/ssl/certs/ca-certificates.crt"))
                }

                // 2. Check / install Node.js & npm
                _status.value = _status.value.copy(statusMessage = "Checking / installing Node.js & npm…")
                val (hasNodeCode, _) = runShellCommand(
                    cmd = shellPathPrefix() + "command -v node >/dev/null 2>&1 && command -v npm >/dev/null 2>&1 && node -v && npm -v",
                    timeoutMs = 15_000L
                )

                if (hasNodeCode != 0) {
                    appendLog("[omniroute] Node.js not found — installing via package manager…")
                    val pkgInstallScript = buildString {
                        append(shellPathPrefix())
                        append(
                            """
                            if command -v apt-get >/dev/null 2>&1; then
                              DEBIAN_FRONTEND=noninteractive apt-get update -y
                              DEBIAN_FRONTEND=noninteractive apt-get install -y -o Dpkg::Options::="--force-confnew" nodejs-lts || \
                              DEBIAN_FRONTEND=noninteractive apt-get install -y -o Dpkg::Options::="--force-confnew" nodejs || true
                              if ! command -v npm >/dev/null 2>&1; then
                                DEBIAN_FRONTEND=noninteractive apt-get install -y -o Dpkg::Options::="--force-confnew" npm || true
                              fi
                            elif command -v apk >/dev/null 2>&1; then
                              apk update && apk add --no-cache nodejs npm || true
                            fi
                            command -v node >/dev/null 2>&1 && command -v npm >/dev/null 2>&1 && node -v && npm -v
                            """.trimIndent()
                        )
                    }
                    val (aptCode, _) = runShellCommand(pkgInstallScript, timeoutMs = 180_000L)

                    if (aptCode != 0 && appCtx != null && shellInfo.mode == LinuxEnvironment.ShellMode.INBUILT_PROOT_TERMUX) {
                        appendLog("[omniroute] apt-get could not fetch Node.js — switching to direct Android HTTPS .deb downloader…")
                        _status.value = _status.value.copy(statusMessage = "Downloading Node.js .deb packages via Android HTTPS…")
                        val termuxRoot = LinuxEnvironment.distroDir(appCtx, LinuxDistro.TERMUX)
                        val linuxTmp = File(appCtx.filesDir, "${LinuxEnvironment.LINUX_DIR_NAME}/${LinuxEnvironment.TMP_DIR_NAME}")
                        val okHttpInstalled = installTermuxNodeViaOkHttpDebs(
                            termuxRoot = termuxRoot,
                            tmpDir = linuxTmp,
                            mirrorUrl = fastTermuxMirror
                        )
                        if (!okHttpInstalled) {
                            appendLog("[omniroute] Direct .deb fallback did not succeed.")
                        }
                    }
                }

                // Final verification that Node.js & npm work
                val (nodeCheckCode, _) = runShellCommand(
                    cmd = shellPathPrefix() + "if command -v node >/dev/null 2>&1 && command -v npm >/dev/null 2>&1; then node -v && npm -v; else exit 1; fi",
                    timeoutMs = 15_000L
                )
                if (nodeCheckCode != 0) {
                    val err = "Node.js & npm could not be installed. Tap Debug Check above to inspect network/mirror logs."
                    _status.value = _status.value.copy(busy = false, installed = false, lastError = err, statusMessage = null)
                    return@launch
                }

                // 3. Install omniroute cleanly via npm (with registry mirror + script fallback)
                _status.value = _status.value.copy(statusMessage = "Installing omniroute via npm…")
                val npmRegistry = if (probeHttpOk("https://registry.npmjs.org/omniroute")) {
                    "https://registry.npmjs.org"
                } else {
                    appendLog("[omniroute] Using npmmirror fallback registry.")
                    "https://registry.npmmirror.com"
                }

                val npmScript = buildString {
                    append(shellPathPrefix())
                    append(
                        """
                        mkdir -p "${'$'}HOME/.npm-global/bin"
                        npm config set prefix "${'$'}HOME/.npm-global" >/dev/null 2>&1 || true
                        npm config set fetch-retries 3 >/dev/null 2>&1 || true
                        if [ -s "${'$'}{SSL_CERT_FILE:-/none}" ]; then
                          npm config set cafile "${'$'}SSL_CERT_FILE" >/dev/null 2>&1 || true
                        fi
                        echo "[omniroute] Running npm install -g omniroute..."
                        if ! npm install -g --prefix "${'$'}HOME/.npm-global" --registry="$npmRegistry" omniroute --no-audit --no-fund; then
                          echo "[omniroute] Retrying with --strict-ssl=false and build tools..."
                          if command -v apt-get >/dev/null 2>&1; then
                            DEBIAN_FRONTEND=noninteractive apt-get install -y python make clang >/dev/null 2>&1 || true
                          elif command -v apk >/dev/null 2>&1; then
                            apk add --no-cache python3 make g++ >/dev/null 2>&1 || true
                          fi
                          npm install -g --prefix "${'$'}HOME/.npm-global" --registry="$npmRegistry" --strict-ssl=false omniroute --no-audit --no-fund || \
                          npm install -g --prefix "${'$'}HOME/.npm-global" --registry="$npmRegistry" --strict-ssl=false --ignore-scripts omniroute --no-audit --no-fund
                        fi
                        command -v omniroute || ls -la "${'$'}HOME/.npm-global/bin"
                        """.trimIndent()
                    )
                }
                val (npmCode, _) = runShellCommand(npmScript, timeoutMs = 240_000L)
                val ok = npmCode == 0 && probeInstalled()
                _status.value = _status.value.copy(
                    busy = false,
                    installed = ok,
                    statusMessage = null,
                    lastError = if (ok) null else "OmniRoute install failed (exit $npmCode). Inspect Runtime Log below."
                )
            } catch (t: Throwable) {
                val msg = t.message ?: "OmniRoute installation error"
                appendLog("[omniroute] Error: $msg")
                _status.value = _status.value.copy(
                    busy = false,
                    installed = false,
                    statusMessage = null,
                    lastError = msg
                )
            }
        }
    }

    private fun probeHttpOk(url: String): Boolean = runCatching {
        val req = Request.Builder().url(url).header("User-Agent", "Neuron-AI/Android").head().build()
        http.newCall(req).execute().use { it.code in 200..399 }
    }.getOrDefault(false)

    private fun probeFastestTermuxMirror(): String {
        val candidates = listOf(
            "https://packages.termux.dev/apt/termux-main",
            "https://grimler.se/termux/termux-main",
            "https://mirrors.cfe.re/termux/termux-main",
            "https://mirror.fcix.net/termux/termux-main"
        )
        for (mirror in candidates) {
            if (probeHttpOk("$mirror/dists/stable/Release")) return mirror
        }
        return candidates.first()
    }

    /**
     * Fallback when Termux PRoot `apt-get` cannot access mirrors cleanly: uses Android's native
     * [OkHttpClient] to read the Termux APT `Packages` index, resolve `nodejs-lts` (or `nodejs`)
     * + dependencies not yet installed in dpkg status, download `.deb`s, and run `dpkg -i` inside PRoot.
     */
    private suspend fun installTermuxNodeViaOkHttpDebs(
        termuxRoot: File,
        tmpDir: File,
        mirrorUrl: String
    ): Boolean {
        val arch = when (LinuxEnvironment.cpuArch()) {
            "x86_64" -> "x86_64"
            else -> "aarch64"
        }
        val base = mirrorUrl.trimEnd('/')
        val packagesText = runCatching {
            val gzReq = Request.Builder()
                .url("$base/dists/stable/main/binary-$arch/Packages.gz")
                .header("User-Agent", "Neuron-AI/Android")
                .build()
            http.newCall(gzReq).execute().use { resp ->
                if (!resp.isSuccessful) error("Packages.gz HTTP ${resp.code}")
                GZIPInputStream(resp.body!!.byteStream()).bufferedReader().readText()
            }
        }.getOrElse { err ->
            appendLog("[omniroute] Could not fetch Termux Packages.gz: ${err.message}")
            return false
        }

        // Parse APT stanzas
        data class DebPkg(val name: String, val filename: String, val depends: List<String>)
        val catalog = LinkedHashMap<String, DebPkg>()
        for (stanza in packagesText.split("\n\n")) {
            var pkgName: String? = null
            var filename: String? = null
            var dependsRaw: String? = null
            stanza.lineSequence().forEach { line ->
                when {
                    line.startsWith("Package:") -> pkgName = line.substringAfter("Package:").trim()
                    line.startsWith("Filename:") -> filename = line.substringAfter("Filename:").trim()
                    line.startsWith("Depends:") -> dependsRaw = line.substringAfter("Depends:").trim()
                }
            }
            if (!pkgName.isNullOrBlank() && !filename.isNullOrBlank()) {
                val deps = dependsRaw.orEmpty().split(",").mapNotNull { dep ->
                    dep.trim().substringBefore("|").trim().substringBefore(" ").trim().takeIf { it.isNotBlank() }
                }
                catalog[pkgName!!] = DebPkg(pkgName!!, filename!!, deps)
            }
        }

        val rootPkg = listOf("nodejs-lts", "nodejs").firstOrNull { catalog.containsKey(it) } ?: return false
        val installedSet = runCatching {
            val statusFile = File(termuxRoot, "usr/var/lib/dpkg/status")
            if (!statusFile.isFile) emptySet()
            else statusFile.readText().split("\n\n").mapNotNull { st ->
                if (st.contains("Status: install ok installed")) {
                    st.lineSequence().firstOrNull { it.startsWith("Package:") }?.substringAfter("Package:")?.trim()
                } else null
            }.toSet()
        }.getOrDefault(emptySet())

        val resolved = LinkedHashMap<String, DebPkg>()
        val queue = ArrayDeque<String>()
        queue.add(rootPkg)
        catalog["npm"]?.let { queue.add("npm") }
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (cur in resolved || cur in installedSet) continue
            val info = catalog[cur] ?: continue
            resolved[cur] = info
            info.depends.forEach { d -> if (d !in resolved && d !in installedSet) queue.add(d) }
        }

        val debDir = File(tmpDir, "omni-debs").apply {
            if (exists()) deleteRecursively()
            mkdirs()
        }
        appendLog("[omniroute] Downloading ${resolved.size} Termux package(s) directly via HTTPS…")
        for (pkg in resolved.values) {
            val fileUrl = "$base/${pkg.filename.trimStart('/')}"
            val outFile = File(debDir, File(pkg.filename).name)
            val ok = runCatching {
                val req = Request.Builder().url(fileUrl).header("User-Agent", "Neuron-AI/Android").build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    resp.body!!.byteStream().use { input ->
                        FileOutputStream(outFile).use { output -> input.copyTo(output) }
                    }
                }
                true
            }.getOrElse {
                appendLog("[omniroute] Failed downloading ${pkg.name}: ${it.message}")
                false
            }
            if (!ok) return false
        }

        appendLog("[omniroute] Unpacking ${resolved.size} .deb package(s) with dpkg…")
        val (dpkgCode, _) = runShellCommand(
            cmd = shellPathPrefix() +
                "dpkg --force-depends -i /tmp/omni-debs/*.deb && (dpkg --configure -a || true); rm -rf /tmp/omni-debs",
            timeoutMs = 120_000L
        )
        return dpkgCode == 0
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
        if (terminalManager.hasRunningProcess(SESSION_KEY)) {
            terminalManager.closeSession(SESSION_KEY)
        }
        val activeSession = terminalManager.sessionFor(SESSION_KEY, null, null)
        var lastSeenSeq = activeSession.output.value.lastOrNull()?.seq ?: 0L
        val collected = mutableListOf<String>()

        val tailJob = if (logToUi) {
            scope.launch {
                while (isActive) {
                    val fresh = activeSession.output.value
                        .filter { it.seq > lastSeenSeq && it.stream != TerminalLine.Stream.SYSTEM }
                    if (fresh.isNotEmpty()) {
                        lastSeenSeq = fresh.last().seq
                        fresh.forEach { line ->
                            val clean = if (line.stream == TerminalLine.Stream.STDERR) "[err] ${line.text}" else line.text
                            collected += clean
                            appendLog(clean)
                        }
                    }
                    delay(350)
                }
            }
        } else null

        val exitCode = try {
            activeSession.execute(
                command = cmd,
                timeoutMs = timeoutMs,
                showExitSummary = false,
                promptEcho = ""
            )
        } finally {
            tailJob?.cancel()
        }

        val remaining = activeSession.output.value
            .filter { it.seq > lastSeenSeq && it.stream != TerminalLine.Stream.SYSTEM }
        remaining.forEach { line ->
            val clean = if (line.stream == TerminalLine.Stream.STDERR) "[err] ${line.text}" else line.text
            collected += clean
            if (logToUi) appendLog(clean)
        }
        return exitCode to collected.joinToString("\n")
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
