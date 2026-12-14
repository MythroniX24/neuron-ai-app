package com.neuron.ai.data.provider

import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.provider.ProviderConfig
import com.neuron.ai.core.settings.SettingsRepository
import com.neuron.ai.data.terminal.LinuxDistro
import com.neuron.ai.data.terminal.LinuxEnvironment
import com.neuron.ai.data.terminal.RuntimeInstallService
import com.neuron.ai.data.terminal.TerminalLine
import com.neuron.ai.data.terminal.TerminalManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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
    val progressPercent: Int? = null,
    val isInstallOrDownloadFlow: Boolean = false,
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

    fun clearLogs() {
        _status.value = _status.value.copy(logs = emptyList())
    }

    fun cancelInstall() {
        activeOp?.cancel()
        activeOp = null
        terminalManager.closeSession(SESSION_KEY)
        _status.value = _status.value.copy(
            busy = false,
            progressPercent = null,
            isInstallOrDownloadFlow = false,
            statusMessage = "Cancelled"
        )
        appendLog("Installation cancelled by user.")
    }

    fun runDebugDiagnostics() {
        if (_status.value.busy) return
        activeOp = scope.launch {
            _status.value = _status.value.copy(
                busy = true,
                progressPercent = null,
                isInstallOrDownloadFlow = false,
                lastError = null,
                statusMessage = "Running diagnostics…",
                logs = emptyList()
            )
            try {
                val appCtx = terminalManager.appContext()
                if (appCtx != null) LinuxEnvironment.initialize(appCtx)
                val shellInfo = terminalManager.activeShellInfo()
                appendLog("=== OmniRoute Debug Check ===")
                appendLog("Shell Mode: ${shellInfo.mode.name} (${shellInfo.name})")
                appendLog("Shell Path: ${shellInfo.path}")

                val hasProot = appCtx?.let { LinuxEnvironment.prootBinary(it)?.isFile } ?: false
                val hasLoader = appCtx?.let { LinuxEnvironment.prootLoaderBinary(it)?.isFile } ?: false
                val hasBusybox = appCtx?.let { LinuxEnvironment.busyboxBinary(it)?.isFile } ?: false
                val termuxInstalled = appCtx?.let { LinuxEnvironment.isDistroInstalled(it, LinuxDistro.TERMUX) } ?: false
                val alpineInstalled = appCtx?.let { LinuxEnvironment.isDistroInstalled(it, LinuxDistro.ALPINE) } ?: false
                appendLog("Native PRoot: proot=${if (hasProot) "OK" else "MISSING"} loader=${if (hasLoader) "OK" else "MISSING"} busybox=${if (hasBusybox) "OK" else "MISSING"}")
                appendLog("Rootfs installed: termux=$termuxInstalled alpine=$alpineInstalled")

                val (npmOk, npmMirrorOk, fastMirror) = coroutineScope {
                    val npmDef = async { probeHttpOk("https://registry.npmjs.org/omniroute", timeoutSec = 4L) }
                    val mirrorDef = async { probeHttpOk("https://registry.npmmirror.com/omniroute", timeoutSec = 4L) }
                    val termuxDef = async { probeFastestTermuxMirror() }
                    Triple(npmDef.await(), mirrorDef.await(), termuxDef.await())
                }
                appendLog("Android HTTPS npmjs=${if (npmOk) "OK" else "FAIL"} npmmirror=${if (npmMirrorOk) "OK" else "FAIL"}")
                appendLog("Android HTTPS fastest Termux mirror: $fastMirror")

                val (shellCode, shellOut) = runShellCommand(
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
                        if command -v omniroute >/dev/null 2>&1; then
                          echo "omniroute: ${'$'}(omniroute --version 2>&1 || echo exec-error)"
                        fi
                        if command -v curl >/dev/null 2>&1; then
                          echo "PRoot curl test:"
                          curl -sS -I --max-time 6 https://registry.npmjs.org/omniroute | head -n 3 || echo "PRoot curl failed ($?)"
                        fi
                    """.trimIndent(),
                    timeoutMs = 20_000L
                )
                val diagNote = when {
                    !shellInfo.isTermuxOrLinux || shellInfo.mode == LinuxEnvironment.ShellMode.INBUILT_BUSYBOX || shellInfo.mode == LinuxEnvironment.ShellMode.SYSTEM_FALLBACK ->
                        "Install Termux Bootstrap in Setup Screen (Screen 2) first."
                    shellCode != 0 ->
                        "PRoot shell returned exit $shellCode (${shellOut.lines().lastOrNull().orEmpty().take(80)})."
                    !npmOk && !npmMirrorOk ->
                        "Device has no HTTPS reachability to npm registries."
                    else ->
                        "Diagnostics finished (exit $shellCode). Ready to install or run."
                }
                appendLog("[diagnosis] $diagNote")
                appendLog("=== End Debug Check ===")
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                appendLog("[diagnosis error] ${t.message ?: "unknown"}")
            } finally {
                _status.value = _status.value.copy(
                    busy = false,
                    progressPercent = null,
                    isInstallOrDownloadFlow = false,
                    statusMessage = null
                )
            }
        }
    }

    fun installOmniRoute() {
        if (_status.value.busy) return
        val appCtxImmediate = terminalManager.appContext()
        _status.value = _status.value.copy(
            busy = true,
            progressPercent = 2,
            isInstallOrDownloadFlow = true,
            lastError = null,
            statusMessage = "Initializing background installer…",
            logs = emptyList()
        )
        RuntimeInstallService.ensureRunning(appCtxImmediate)

        activeOp = scope.launch {
            try {
                val appCtx = terminalManager.appContext()
                if (appCtx != null) LinuxEnvironment.initialize(appCtx)
                val shellInfo = terminalManager.activeShellInfo()
                appendLog("[omniroute] Active runtime: ${shellInfo.name} (${shellInfo.mode.name})")

                if (!shellInfo.isTermuxOrLinux || shellInfo.mode == LinuxEnvironment.ShellMode.INBUILT_BUSYBOX || shellInfo.mode == LinuxEnvironment.ShellMode.SYSTEM_FALLBACK) {
                    val err = "Full Linux/Termux rootfs required. Open Setup Screen (Package & Linux Setup) and install Termux Bootstrap first."
                    appendLog("[omniroute] $err")
                    _status.value = _status.value.copy(
                        busy = false,
                        progressPercent = null,
                        isInstallOrDownloadFlow = false,
                        installed = false,
                        lastError = err,
                        statusMessage = null
                    )
                    return@launch
                }

                // 1. Pre-configure rootfs TLS certs, APT sandbox config & parallel-verified mirror (5% -> 15%)
                _status.value = _status.value.copy(
                    progressPercent = 8,
                    statusMessage = "Step 1/4 · Configuring TLS certs & mirrors…"
                )
                var fastTermuxMirror = "https://packages.termux.dev/apt/termux-main"
                if (appCtx != null && shellInfo.mode == LinuxEnvironment.ShellMode.INBUILT_PROOT_TERMUX) {
                    val termuxRoot = LinuxEnvironment.distroDir(appCtx, LinuxDistro.TERMUX)
                    fastTermuxMirror = probeFastestTermuxMirror()
                    appendLog("[omniroute] Selected mirror via Android HTTPS: $fastTermuxMirror")
                    LinuxEnvironment.ensureAptAndMirrorDefaults(termuxRoot, fastTermuxMirror)
                } else if (appCtx != null && shellInfo.mode == LinuxEnvironment.ShellMode.INBUILT_PROOT_ALPINE) {
                    val alpineRoot = LinuxEnvironment.distroDir(appCtx, LinuxDistro.ALPINE)
                    LinuxEnvironment.ensureSystemCaBundlePem(File(alpineRoot, "etc/ssl/certs/ca-certificates.crt"))
                }

                // 2. Check Node >= 22 + npm (OmniRoute requires Node >=22.22.2 or >=24) (15% -> 45%)
                _status.value = _status.value.copy(
                    progressPercent = 15,
                    statusMessage = "Step 2/4 · Checking Node.js >=22 & npm…"
                )
                val (hasNodeCode, _) = runShellCommand(
                    cmd = shellPathPrefix() +
                        "if command -v node >/dev/null 2>&1 && command -v npm >/dev/null 2>&1; then " +
                        "MAJ=${'$'}(node -p \"parseInt(process.versions.node.split('.')[0],10)\" 2>/dev/null || echo 0); " +
                        "node -v && npm -v && [ \"${'$'}MAJ\" -ge 22 ]; " +
                        "else exit 1; fi",
                    timeoutMs = 15_000L
                )

                if (hasNodeCode != 0) {
                    appendLog("[omniroute] Installing Node.js 24 LTS & npm (requires Node >=22)…")
                    _status.value = _status.value.copy(
                        progressPercent = 20,
                        statusMessage = "Step 2/4 · Installing Node.js & npm…"
                    )
                    val pkgInstallScript = buildString {
                        append(shellPathPrefix())
                        append(
                            """
                            if command -v apt-get >/dev/null 2>&1; then
                              rm -f "${'$'}{PREFIX:-/data/data/com.termux/files/usr}/var/lib/dpkg/lock"* "${'$'}{PREFIX:-/data/data/com.termux/files/usr}/var/cache/apt/archives/lock" 2>/dev/null || true
                              DEBIAN_FRONTEND=noninteractive apt-get update -y && \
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
                        appendLog("[omniroute] Switching to direct Android HTTPS Termux .deb downloader…")
                        _status.value = _status.value.copy(
                            progressPercent = 24,
                            statusMessage = "Step 2/4 · Downloading Node.js .deb packages…"
                        )
                        val termuxRoot = LinuxEnvironment.distroDir(appCtx, LinuxDistro.TERMUX)
                        val linuxTmp = File(appCtx.filesDir, "${LinuxEnvironment.LINUX_DIR_NAME}/${LinuxEnvironment.TMP_DIR_NAME}")
                        val okHttpInstalled = installTermuxNodeViaOkHttpDebs(
                            termuxRoot = termuxRoot,
                            tmpDir = linuxTmp,
                            mirrorUrl = fastTermuxMirror
                        )
                        if (!okHttpInstalled) {
                            appendLog("[omniroute] Direct .deb fallback did not complete.")
                        }
                    }
                }

                // Final verification that Node.js & npm work
                val (nodeCheckCode, _) = runShellCommand(
                    cmd = shellPathPrefix() + "if command -v node >/dev/null 2>&1 && command -v npm >/dev/null 2>&1; then node -v && npm -v; else exit 1; fi",
                    timeoutMs = 15_000L
                )
                if (nodeCheckCode != 0) {
                    val err = "Node.js & npm could not be installed. Tap Debug Check to inspect network/mirror logs."
                    _status.value = _status.value.copy(
                        busy = false,
                        progressPercent = null,
                        isInstallOrDownloadFlow = false,
                        installed = false,
                        lastError = err,
                        statusMessage = null
                    )
                    return@launch
                }

                // 3. Install omniroute cleanly via npm (48% -> 94%)
                _status.value = _status.value.copy(
                    progressPercent = 48,
                    statusMessage = "Step 3/4 · Downloading OmniRoute from npm…"
                )
                val npmRegistry = if (probeHttpOk("https://registry.npmjs.org/omniroute", timeoutSec = 4L)) {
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
                        export PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD=1
                        export SHARP_IGNORE_GLOBAL_LIBVIPS=1
                        export OMNIROUTE_SKIP_POSTINSTALL=1
                        npm config set prefix "${'$'}HOME/.npm-global" >/dev/null 2>&1 || true
                        npm config set fetch-retries 3 >/dev/null 2>&1 || true
                        if [ -s "${'$'}{SSL_CERT_FILE:-/none}" ]; then
                          npm config set cafile "${'$'}SSL_CERT_FILE" >/dev/null 2>&1 || true
                        fi
                        echo "[omniroute] Installing omniroute (--omit=optional --ignore-scripts)..."
                        if ! npm install -g --prefix "${'$'}HOME/.npm-global" --registry="$npmRegistry" \
                          --omit=optional --ignore-scripts --no-audit --no-fund --loglevel=http omniroute; then
                          echo "[omniroute] Retrying with --strict-ssl=false --force..."
                          npm install -g --prefix "${'$'}HOME/.npm-global" --registry="$npmRegistry" \
                            --omit=optional --ignore-scripts --strict-ssl=false --force --no-audit --no-fund --loglevel=http omniroute
                        fi
                        echo "[omniroute] Verifying omniroute CLI binary..."
                        "${'$'}HOME/.npm-global/bin/omniroute" --version 2>&1 || omniroute --version 2>&1 || ls -la "${'$'}HOME/.npm-global/bin"
                        """.trimIndent()
                    )
                }
                var npmLineCount = 0
                val (npmCode, _) = runShellCommand(
                    cmd = npmScript,
                    timeoutMs = 900_000L,
                    onOutputLine = { line ->
                        npmLineCount++
                        val pct = when {
                            line.contains("Verifying omniroute", ignoreCase = true) -> 95
                            line.contains("reify", ignoreCase = true) || line.contains("added ", ignoreCase = true) -> 85
                            line.contains("http fetch", ignoreCase = true) -> (50 + (npmLineCount / 3)).coerceAtMost(84)
                            else -> (48 + (npmLineCount / 5)).coerceAtMost(90)
                        }
                        val shortMsg = when {
                            line.contains("added ", ignoreCase = true) -> "Step 4/4 · Finalizing packages…"
                            line.contains("reify", ignoreCase = true) -> "Step 3/4 · Unpacking OmniRoute modules…"
                            line.contains("http fetch", ignoreCase = true) -> "Step 3/4 · Downloading npm packages…"
                            else -> _status.value.statusMessage ?: "Step 3/4 · Installing OmniRoute…"
                        }
                        _status.value = _status.value.copy(
                            progressPercent = pct,
                            statusMessage = shortMsg
                        )
                    }
                )
                val ok = npmCode == 0 && probeInstalled()
                _status.value = _status.value.copy(
                    busy = false,
                    progressPercent = if (ok) 100 else null,
                    isInstallOrDownloadFlow = false,
                    installed = ok,
                    statusMessage = null,
                    lastError = if (ok) null else "OmniRoute install failed (exit $npmCode). Copy Runtime Log or tap Debug Check."
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val msg = t.message ?: "OmniRoute installation error"
                appendLog("[omniroute] Error: $msg")
                _status.value = _status.value.copy(
                    busy = false,
                    progressPercent = null,
                    isInstallOrDownloadFlow = false,
                    installed = false,
                    statusMessage = null,
                    lastError = msg
                )
            }
        }
    }

    private fun probeHttpOk(url: String, timeoutSec: Long = 4L): Boolean = runCatching {
        val probeHttp = http.newBuilder()
            .connectTimeout(timeoutSec, TimeUnit.SECONDS)
            .readTimeout(timeoutSec, TimeUnit.SECONDS)
            .callTimeout(timeoutSec + 2L, TimeUnit.SECONDS)
            .build()
        val req = Request.Builder().url(url).header("User-Agent", "Neuron-AI/Android").head().build()
        probeHttp.newCall(req).execute().use { it.code in 200..399 }
    }.getOrDefault(false)

    private suspend fun probeFastestTermuxMirror(): String = coroutineScope {
        val candidates = listOf(
            "https://packages.termux.dev/apt/termux-main",
            "https://grimler.se/termux/termux-main",
            "https://mirrors.cfe.re/termux/termux-main",
            "https://mirror.fcix.net/termux/termux-main"
        )
        val checks = candidates.map { mirror ->
            async { mirror to probeHttpOk("$mirror/dists/stable/Release", timeoutSec = 4L) }
        }.awaitAll()
        checks.firstOrNull { it.second }?.first ?: candidates.first()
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

        val installedSet = runCatching {
            val statusFile = File(termuxRoot, "usr/var/lib/dpkg/status")
            if (!statusFile.isFile) emptySet()
            else statusFile.readText().split("\n\n").mapNotNull { st ->
                if (st.contains("Status: install ok installed")) {
                    st.lineSequence().firstOrNull { it.startsWith("Package:") }?.substringAfter("Package:")?.trim()
                } else null
            }.toSet()
        }.getOrDefault(emptySet())

        val resolvedList = resolveTermuxDebPlan(packagesText, installedSet)
        if (resolvedList.isEmpty()) return false

        val debDir = File(tmpDir, "omni-debs").apply {
            if (exists()) deleteRecursively()
            mkdirs()
        }
        appendLog("[omniroute] Downloading ${resolvedList.size} Termux package(s) directly via HTTPS…")
        var idx = 0
        for (pkg in resolvedList) {
            idx++
            val pct = 24 + ((idx * 16) / resolvedList.size.coerceAtLeast(1))
            _status.value = _status.value.copy(
                progressPercent = pct,
                statusMessage = "Step 2/4 · Fetching ${pkg.name} ($idx/${resolvedList.size})…"
            )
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

        appendLog("[omniroute] Unpacking ${resolvedList.size} .deb package(s) with dpkg…")
        _status.value = _status.value.copy(
            progressPercent = 43,
            statusMessage = "Step 2/4 · Unpacking Node.js & npm…"
        )
        val (dpkgCode, _) = runShellCommand(
            cmd = shellPathPrefix() +
                "rm -f \"${'$'}{PREFIX:-/data/data/com.termux/files/usr}/var/lib/dpkg/lock\"* 2>/dev/null || true; " +
                "dpkg --force-depends --force-overwrite -i /tmp/omni-debs/*.deb && (dpkg --configure -a || true); " +
                "rm -rf /tmp/omni-debs",
            timeoutMs = 150_000L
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
                export OMNIROUTE_HEADLESS=1
                export NODE_OPTIONS="--max-old-space-size=1024"
                OMNI_BIN="${'$'}(command -v omniroute || echo "${'$'}HOME/.npm-global/bin/omniroute")"
                pkill -f "omniroute" >/dev/null 2>&1 || true
                nohup "${'$'}OMNI_BIN" --port $port --no-open > "${'$'}HOME/.omniroute.log" 2>&1 &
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
        logToUi: Boolean = true,
        onOutputLine: ((String) -> Unit)? = null
    ): Pair<Int, String> {
        terminalManager.sessionFor(SESSION_KEY, null, null)
        if (terminalManager.hasRunningProcess(SESSION_KEY)) {
            terminalManager.closeSession(SESSION_KEY)
        }
        val activeSession = terminalManager.sessionFor(SESSION_KEY, null, null)
        var lastSeenSeq = activeSession.output.value.lastOrNull()?.seq ?: 0L
        val collected = mutableListOf<String>()

        val tailJob = if (logToUi || onOutputLine != null) {
            scope.launch {
                while (isActive) {
                    val fresh = activeSession.output.value
                        .filter { it.seq > lastSeenSeq && it.stream != TerminalLine.Stream.SYSTEM }
                    if (fresh.isNotEmpty()) {
                        lastSeenSeq = fresh.last().seq
                        fresh.forEach { line ->
                            val clean = if (line.stream == TerminalLine.Stream.STDERR) "[err] ${line.text}" else line.text
                            collected += clean
                            if (logToUi) appendLog(clean)
                            onOutputLine?.invoke(clean)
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
            onOutputLine?.invoke(clean)
        }
        return exitCode to collected.joinToString("\n")
    }

    private fun appendLog(line: String) {
        if (line.isBlank()) return
        val merged = (_status.value.logs + line.lines()).takeLast(220)
        _status.value = _status.value.copy(logs = merged)
    }

    internal data class TermuxDebPkg(
        val name: String,
        val filename: String,
        val depAlts: List<List<String>>,
        val provides: List<String>,
        val conflicts: List<String>
    )

    companion object {
        const val OMNIROUTE_PROVIDER_ID = "omniroute"
        private const val SESSION_KEY = "omniroute-service"

        /**
         * Resolves `nodejs-lts` (or `nodejs`) + `npm` + dependencies from Termux `Packages` text
         * without pulling conflicting `nodejs` / `nodejs-lts` pairs via `|` alternatives.
         */
        internal fun resolveTermuxDebPlan(
            packagesText: String,
            installedSet: Set<String>
        ): List<TermuxDebPkg> = resolveTermuxDebPlanForPackages(
            packagesText = packagesText,
            requestedRoots = listOf("nodejs-lts", "nodejs"),
            alsoInclude = listOf("npm"),
            installedSet = installedSet
        )

        /**
         * Shared Termux APT `Packages` dependency resolver for Android OkHttp `.deb` installers.
         * Handles `a | b` alternatives, `Provides:` virtual packages, and `Conflicts:` exclusions.
         */
        internal fun resolveTermuxDebPlanForPackages(
            packagesText: String,
            requestedRoots: List<String>,
            alsoInclude: List<String> = emptyList(),
            installedSet: Set<String>
        ): List<TermuxDebPkg> {
            val catalog = LinkedHashMap<String, TermuxDebPkg>()
            val providersIndex = HashMap<String, MutableList<String>>()
            for (stanza in packagesText.split("\n\n")) {
                var pkgName: String? = null
                var filename: String? = null
                var dependsRaw: String? = null
                var providesRaw: String? = null
                var conflictsRaw: String? = null
                stanza.lineSequence().forEach { line ->
                    when {
                        line.startsWith("Package:") -> pkgName = line.substringAfter("Package:").trim()
                        line.startsWith("Filename:") -> filename = line.substringAfter("Filename:").trim()
                        line.startsWith("Depends:") -> dependsRaw = line.substringAfter("Depends:").trim()
                        line.startsWith("Provides:") -> providesRaw = line.substringAfter("Provides:").trim()
                        line.startsWith("Conflicts:") -> conflictsRaw = line.substringAfter("Conflicts:").trim()
                    }
                }
                if (!pkgName.isNullOrBlank() && !filename.isNullOrBlank()) {
                    val depAlts = dependsRaw.orEmpty().split(",").mapNotNull { group ->
                        val alts = group.split("|").mapNotNull { alt ->
                            alt.trim().substringBefore(" ").substringBefore("(").trim().takeIf { it.isNotBlank() }
                        }
                        alts.takeIf { it.isNotEmpty() }
                    }
                    val provides = providesRaw.orEmpty().split(",").mapNotNull {
                        it.trim().substringBefore(" ").substringBefore("(").trim().takeIf { s -> s.isNotBlank() }
                    }
                    val conflicts = conflictsRaw.orEmpty().split(",").mapNotNull {
                        it.trim().substringBefore(" ").substringBefore("(").trim().takeIf { s -> s.isNotBlank() }
                    }
                    val name = pkgName!!
                    catalog[name] = TermuxDebPkg(name, filename!!, depAlts, provides, conflicts)
                    provides.forEach { p -> providersIndex.getOrPut(p) { mutableListOf() }.add(name) }
                }
            }

            val firstRoot = requestedRoots.firstOrNull { catalog.containsKey(it) }
            val seedList = buildList {
                if (firstRoot != null) add(firstRoot)
                alsoInclude.forEach { extra -> if (catalog.containsKey(extra)) add(extra) }
            }
            if (seedList.isEmpty()) return emptyList()

            val resolved = LinkedHashMap<String, TermuxDebPkg>()
            val queue = ArrayDeque<String>()
            seedList.forEach { queue.add(it) }
            while (queue.isNotEmpty()) {
                val cur = queue.removeFirst()
                if (cur in resolved || cur in installedSet) continue
                val info = catalog[cur] ?: providersIndex[cur]?.firstOrNull()?.let { catalog[it] } ?: continue
                if (info.conflicts.any { it in resolved }) continue
                resolved[info.name] = info
                info.depAlts.forEach { alts ->
                    val alreadySatisfied = alts.any { it in resolved || it in installedSet || it in queue }
                    if (!alreadySatisfied) {
                        val chosen = alts.firstOrNull {
                            catalog.containsKey(it) && catalog[it]!!.conflicts.none { c -> c in resolved }
                        } ?: alts.firstOrNull { providersIndex.containsKey(it) }
                        if (chosen != null) queue.add(chosen)
                    }
                }
            }
            return resolved.values.toList()
        }
    }
}
