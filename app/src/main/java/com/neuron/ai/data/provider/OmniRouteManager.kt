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
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPInputStream

data class OmniRouteStatus(
    val installed: Boolean = false,
    val running: Boolean = false,
    val busy: Boolean = false,
    val progressPercent: Int? = null,
    val currentItemLabel: String? = null,
    val currentItemPercent: Int? = null,
    val isInstallOrDownloadFlow: Boolean = false,
    val port: Int = 20128,
    val dashboardUrl: String = "http://127.0.0.1:20128/dashboard",
    val baseUrl: String = "http://127.0.0.1:20128/v1",
    val discoveredModels: List<String> = emptyList(),
    val selectedDraftModels: Set<String> = emptySet(),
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

    private val fastProbeHttp = OkHttpClient.Builder()
        .connectTimeout(450, TimeUnit.MILLISECONDS)
        .readTimeout(1_200, TimeUnit.MILLISECONDS)
        .followRedirects(false)
        .build()

    private val _status = MutableStateFlow(OmniRouteStatus())
    val status: StateFlow<OmniRouteStatus> = _status.asStateFlow()

    private var activeOp: Job? = null

    private fun shellPathPrefix(): String =
        "export PATH=\"\${PREFIX:-/data/data/com.termux/files/usr}/bin:\$HOME/.npm-global/bin:\$HOME/.local/bin:\$PATH\"; "

    suspend fun refreshStatus(): OmniRouteStatus = withContext(dispatchers.io) {
        val port = settingsRepository.omniRoutePort.first()
        val existingConfig = providerRepository.config(OMNIROUTE_PROVIDER_ID)
        val installed = probeInstalled()
        val running = probeRunning(port)
        val savedModels = existingConfig?.modelIds.orEmpty()
        val prev = _status.value
        val discovered = if (prev.discoveredModels.isNotEmpty()) {
            (prev.discoveredModels + savedModels).distinct()
        } else {
            savedModels
        }
        val selected = if (prev.selectedDraftModels.isNotEmpty() || prev.discoveredModels.isNotEmpty()) {
            prev.selectedDraftModels
        } else {
            savedModels.toSet()
        }
        val next = prev.copy(
            installed = installed,
            running = running,
            port = port,
            dashboardUrl = "http://127.0.0.1:$port/dashboard",
            baseUrl = "http://127.0.0.1:$port/v1",
            discoveredModels = discovered,
            selectedDraftModels = selected,
            importedModels = savedModels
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

    fun installOmniRoute(cleanReset: Boolean = false) {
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
                    currentItemLabel = "Configuring TLS certificates & fastest mirror",
                    currentItemPercent = 60,
                    statusMessage = "Step 1/4 · Configuring TLS certs & mirrors…"
                )
                var fastTermuxMirror = LinuxEnvironment.NATIVE_APT_REPO_URL
                if (appCtx != null && shellInfo.mode == LinuxEnvironment.ShellMode.NATIVE_TERMUX) {
                    LinuxEnvironment.ensureNativeAptAndDefaults(appCtx.filesDir)
                    appendLog("[omniroute] Native Termux active (${LinuxEnvironment.NATIVE_PREFIX_PATH}) · APT: $fastTermuxMirror")
                } else if (appCtx != null && shellInfo.mode == LinuxEnvironment.ShellMode.INBUILT_PROOT_TERMUX) {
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
                    currentItemLabel = "Checking Node.js >=22 & npm",
                    currentItemPercent = 20,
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
                    var nodeReadyViaDeb = false
                    if (appCtx != null && (shellInfo.mode == LinuxEnvironment.ShellMode.INBUILT_PROOT_TERMUX ||
                            shellInfo.mode == LinuxEnvironment.ShellMode.NATIVE_TERMUX)
                    ) {
                        _status.value = _status.value.copy(
                            progressPercent = 18,
                            currentItemLabel = "Resolving Node.js dependencies (parallel HTTPS)",
                            currentItemPercent = 10,
                            statusMessage = "Step 2/4 · Downloading Node.js .deb packages…"
                        )
                        val debStatusRoot = if (shellInfo.mode == LinuxEnvironment.ShellMode.NATIVE_TERMUX) {
                            appCtx.filesDir
                        } else {
                            LinuxEnvironment.distroDir(appCtx, LinuxDistro.TERMUX)
                        }
                        val linuxTmp = File(appCtx.filesDir, "${LinuxEnvironment.LINUX_DIR_NAME}/${LinuxEnvironment.TMP_DIR_NAME}")
                        nodeReadyViaDeb = installTermuxNodeViaOkHttpDebs(
                            termuxRoot = debStatusRoot,
                            tmpDir = linuxTmp,
                            mirrorUrl = fastTermuxMirror
                        )
                    }
                    if (!nodeReadyViaDeb) {
                        _status.value = _status.value.copy(
                            progressPercent = 24,
                            currentItemLabel = "Running fallback apt/apk Node.js install",
                            currentItemPercent = null,
                            statusMessage = "Step 2/4 · Installing Node.js & npm…"
                        )
                        val pkgInstallScript = buildString {
                            append(shellPathPrefix())
                            append(
                                """
                                if command -v apt-get >/dev/null 2>&1; then
                                  export DEBIAN_FRONTEND=noninteractive
                                  rm -f "${'$'}{PREFIX:-/data/data/com.termux/files/usr}/var/lib/dpkg/lock"* "${'$'}{PREFIX:-/data/data/com.termux/files/usr}/var/cache/apt/archives/lock" 2>/dev/null || true
                                  (dpkg --force-depends --force-confdef --force-confold --configure -a </dev/null >/dev/null 2>&1 || true)
                                  apt-get update -y </dev/null && \
                                  apt-get install -y -o Dpkg::Options::="--force-confdef" -o Dpkg::Options::="--force-confold" nodejs-lts </dev/null || \
                                  apt-get install -y -o Dpkg::Options::="--force-confdef" -o Dpkg::Options::="--force-confold" nodejs </dev/null || true
                                  if ! command -v npm >/dev/null 2>&1; then
                                    apt-get install -y -o Dpkg::Options::="--force-confdef" -o Dpkg::Options::="--force-confold" npm </dev/null || true
                                  fi
                                elif command -v apk >/dev/null 2>&1; then
                                  apk update && apk add --no-cache nodejs npm || true
                                fi
                                command -v node >/dev/null 2>&1 && command -v npm >/dev/null 2>&1 && node -v && npm -v
                                """.trimIndent()
                            )
                        }
                        runShellCommand(pkgInstallScript, timeoutMs = 180_000L)
                    }
                }

                // Final verification that Node.js & npm work (including auto-repair of npm symlink or missing npm deb)
                var (nodeCheckCode, _) = runShellCommand(
                    cmd = shellPathPrefix() +
                        "USR_DIR=\"${'$'}{PREFIX:-/data/data/com.termux/files/usr}\"; " +
                        "if [ ! -e \"${'$'}USR_DIR/bin/npm\" ] && [ -f \"${'$'}USR_DIR/lib/node_modules/npm/bin/npm-cli.js\" ]; then " +
                        "  ln -sf ../lib/node_modules/npm/bin/npm-cli.js \"${'$'}USR_DIR/bin/npm\" && chmod +x \"${'$'}USR_DIR/lib/node_modules/npm/bin/npm-cli.js\" 2>/dev/null || true; " +
                        "fi; " +
                        "if [ ! -e \"${'$'}USR_DIR/bin/npx\" ] && [ -f \"${'$'}USR_DIR/lib/node_modules/npm/bin/npx-cli.js\" ]; then " +
                        "  ln -sf ../lib/node_modules/npm/bin/npx-cli.js \"${'$'}USR_DIR/bin/npx\" && chmod +x \"${'$'}USR_DIR/lib/node_modules/npm/bin/npx-cli.js\" 2>/dev/null || true; " +
                        "fi; " +
                        "if command -v node >/dev/null 2>&1 && command -v npm >/dev/null 2>&1; then node -v && npm -v; else exit 1; fi",
                    timeoutMs = 15_000L
                )
                if (nodeCheckCode != 0 && appCtx != null && (shellInfo.mode == LinuxEnvironment.ShellMode.INBUILT_PROOT_TERMUX ||
                        shellInfo.mode == LinuxEnvironment.ShellMode.NATIVE_TERMUX)
                ) {
                    appendLog("[omniroute] Repairing npm package via parallel HTTPS .deb installer…")
                    val isNative = shellInfo.mode == LinuxEnvironment.ShellMode.NATIVE_TERMUX
                    val debStatusRoot = if (isNative) {
                        appCtx.filesDir
                    } else {
                        LinuxEnvironment.distroDir(appCtx, LinuxDistro.TERMUX)
                    }
                    val linuxTmp = File(appCtx.filesDir, "${LinuxEnvironment.LINUX_DIR_NAME}/${LinuxEnvironment.TMP_DIR_NAME}")
                    val debOk = installTermuxPackagesExplicitViaOkHttp(
                        termuxRoot = debStatusRoot,
                        tmpDir = linuxTmp,
                        mirrorUrl = fastTermuxMirror,
                        roots = listOf("npm"),
                        isNativeTermux = isNative
                    )
                    if (!debOk || !File(debStatusRoot, "usr/bin/npm").exists()) {
                        val usrDir = if (isNative) {
                            File(appCtx.filesDir, LinuxEnvironment.NATIVE_USR_DIR_NAME)
                        } else {
                            File(LinuxEnvironment.distroDir(appCtx, LinuxDistro.TERMUX), "usr")
                        }
                        installNpmStandaloneViaHttp(usrDir = usrDir, tmpDir = linuxTmp, isNativeTermux = isNative)
                    }
                    val (recheck, _) = runShellCommand(
                        cmd = shellPathPrefix() + "if command -v node >/dev/null 2>&1 && command -v npm >/dev/null 2>&1; then node -v && npm -v; else exit 1; fi",
                        timeoutMs = 15_000L
                    )
                    nodeCheckCode = recheck
                }
                if (nodeCheckCode != 0) {
                    val err = "Node.js & npm could not be installed. Tap Debug Check to inspect network/mirror logs."
                    _status.value = _status.value.copy(
                        busy = false,
                        progressPercent = null,
                        currentItemLabel = null,
                        currentItemPercent = null,
                        isInstallOrDownloadFlow = false,
                        installed = false,
                        lastError = err,
                        statusMessage = null
                    )
                    return@launch
                }

                // 3. Fast Android-native download & unpack + dependency install (48% -> 95%)
                _status.value = _status.value.copy(
                    progressPercent = 48,
                    currentItemLabel = "Fetching omniroute release metadata",
                    currentItemPercent = 10,
                    statusMessage = "Step 3/4 · Preparing OmniRoute download…"
                )
                val npmRegistry = if (probeHttpOk("https://registry.npmjs.org/omniroute", timeoutSec = 4L)) {
                    "https://registry.npmjs.org"
                } else {
                    appendLog("[omniroute] Using npmmirror fallback registry.")
                    "https://registry.npmmirror.com"
                }

                var nativePrepped = false
                if (appCtx != null && (shellInfo.mode == LinuxEnvironment.ShellMode.INBUILT_PROOT_TERMUX ||
                        shellInfo.mode == LinuxEnvironment.ShellMode.NATIVE_TERMUX)
                ) {
                    val termuxRoot = LinuxEnvironment.distroDir(appCtx, LinuxDistro.TERMUX)
                    val staleCopy = File(termuxRoot, "home/.npm-global/lib/node_modules/omniroute")
                    if (staleCopy.exists()) runCatching { staleCopy.deleteRecursively() }
                    val targetDir = resolveInstallTargetDir(appCtx.filesDir)
                    val linuxTmp = File(appCtx.filesDir, "${LinuxEnvironment.LINUX_DIR_NAME}/${LinuxEnvironment.TMP_DIR_NAME}")
                    nativePrepped = downloadAndExtractOmniRouteFast(
                        targetDir = targetDir,
                        tmpDir = linuxTmp,
                        registryUrl = npmRegistry,
                        cleanReset = cleanReset
                    )
                }

                // Keep concurrency gentle inside PRoot so ptrace doesn't stall sockets for 25-45s each;
                // native Termux has zero ptrace overhead and handles higher concurrency smoothly.
                val maxSockets = if (shellInfo.mode == LinuxEnvironment.ShellMode.NATIVE_TERMUX) 8 else 4
                val npmScript = if (nativePrepped) {
                    buildString {
                        append(shellPathPrefix())
                        append(
                            """
                            OMNI_DIR="${'$'}HOME/.npm-global/lib/node_modules/omniroute"
                            mkdir -p "${'$'}HOME/.npm-global/bin" "${'$'}HOME/.cache" "${'$'}HOME/.omniroute"
                            export PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD=1
                            export SHARP_IGNORE_GLOBAL_LIBVIPS=1
                            export OMNIROUTE_SKIP_POSTINSTALL=1
                            export NODE_OPTIONS="--max-old-space-size=768"
                            export npm_config_prefix="${'$'}HOME/.npm-global"
                            export npm_config_fetch_retries=4
                            export npm_config_maxsockets=$maxSockets
                            if [ -s "${'$'}{SSL_CERT_FILE:-/none}" ]; then
                              export npm_config_cafile="${'$'}SSL_CERT_FILE"
                            fi
                            cd "${'$'}OMNI_DIR" || exit 1
                            rm -f package-lock.json npm-shrinkwrap.json yarn.lock pnpm-lock.yaml 2>/dev/null || true
                            echo "[omniroute] Installing OmniRoute runtime dependencies (maxsockets=$maxSockets)..."
                            npm install --prefer-offline --omit=dev --omit=optional --no-optional --no-package-lock --ignore-scripts --legacy-peer-deps --no-audit --no-fund --loglevel=notice
                            NPM_RC=${'$'}?
                            if [ "${'$'}NPM_RC" -ne 0 ]; then
                              echo "[omniroute] Retrying once with --force..."
                              npm install --prefer-offline --omit=dev --omit=optional --no-optional --no-package-lock --ignore-scripts --legacy-peer-deps --force --no-audit --no-fund --loglevel=notice || exit ${'$'}?
                            fi
                            BIN_REL="${'$'}(node -e 'const p=require("./package.json"); const b=typeof p.bin==="string"?p.bin:(p.bin&&p.bin.omniroute)||Object.values(p.bin||{})[0]||"bin/omniroute.mjs"; if(/^[A-Za-z0-9._/@-]+$/.test(b)&&!b.includes(".."))process.stdout.write(b);else process.stdout.write("bin/omniroute.mjs")' 2>/dev/null || echo 'bin/omniroute.mjs')"
                            case "${'$'}BIN_REL" in
                              ""|*..*|*['$"`;|&\'\''\\']*) BIN_REL="bin/omniroute.mjs" ;;
                            esac
                            SH_BIN="${'$'}{PREFIX:-/data/data/com.termux/files/usr}/bin/sh"
                            printf '#!%s\nexec node "%s/%s" "$@"\n' "${'$'}SH_BIN" "${'$'}OMNI_DIR" "${'$'}BIN_REL" > "${'$'}HOME/.npm-global/bin/omniroute"
                            chmod 755 "${'$'}HOME/.npm-global/bin/omniroute" "${'$'}OMNI_DIR/${'$'}BIN_REL" 2>/dev/null || true
                            echo "[omniroute] Verifying omniroute CLI binary..."
                            "${'$'}HOME/.npm-global/bin/omniroute" --version 2>&1 || node "${'$'}OMNI_DIR/${'$'}BIN_REL" --version 2>&1
                            """.trimIndent()
                        )
                    }
                } else {
                    buildString {
                        append(shellPathPrefix())
                        append(
                            """
                            mkdir -p "${'$'}HOME/.npm-global/bin" "${'$'}HOME/.cache" "${'$'}HOME/.omniroute"
                            export PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD=1
                            export SHARP_IGNORE_GLOBAL_LIBVIPS=1
                            export OMNIROUTE_SKIP_POSTINSTALL=1
                            export NODE_OPTIONS="--max-old-space-size=768"
                            export npm_config_prefix="${'$'}HOME/.npm-global"
                            export npm_config_fetch_retries=4
                            export npm_config_maxsockets=$maxSockets
                            export npm_config_legacy_peer_deps=true
                            if [ -s "${'$'}{SSL_CERT_FILE:-/none}" ]; then
                              export npm_config_cafile="${'$'}SSL_CERT_FILE"
                            fi
                            echo "[omniroute] Installing omniroute (maxsockets=$maxSockets)..."
                            npm install -g --prefer-offline --prefix "${'$'}HOME/.npm-global" --registry="$npmRegistry" \
                              --omit=optional --ignore-scripts --legacy-peer-deps --no-audit --no-fund --loglevel=notice omniroute || exit ${'$'}?
                            echo "[omniroute] Verifying omniroute CLI binary..."
                            "${'$'}HOME/.npm-global/bin/omniroute" --version 2>&1 || omniroute --version 2>&1 || ls -la "${'$'}HOME/.npm-global/bin"
                            """.trimIndent()
                        )
                    }
                }
                var npmLineCount = 0
                val basePct = if (nativePrepped) 76 else 50
                val (npmCode, _) = runShellCommand(
                    cmd = npmScript,
                    timeoutMs = 900_000L,
                    onOutputLine = { line ->
                        npmLineCount++
                        val progressGain = ((npmLineCount * (94 - basePct)) / 180).coerceIn(0, 94 - basePct)
                        val pct = when {
                            line.contains("Verifying omniroute", ignoreCase = true) -> 96
                            line.contains("added ", ignoreCase = true) -> 93
                            line.contains("reify", ignoreCase = true) -> (basePct + 12).coerceAtMost(92)
                            else -> (basePct + progressGain).coerceAtMost(92)
                        }
                        val shortMsg = when {
                            line.contains("Verifying", ignoreCase = true) -> "Step 4/4 · Verifying OmniRoute…"
                            line.contains("added ", ignoreCase = true) -> "Step 4/4 · Linking binaries…"
                            line.contains("reify", ignoreCase = true) -> "Step 3/4 · Finalizing modules…"
                            else -> "Step 3/4 · Installing runtime deps ($npmLineCount)…"
                        }
                        val itemPct = when {
                            line.contains("Verifying", ignoreCase = true) -> 98
                            line.contains("added ", ignoreCase = true) -> 94
                            else -> (15 + ((npmLineCount * 75) / 180)).coerceIn(15, 90)
                        }
                        _status.value = _status.value.copy(
                            progressPercent = pct,
                            currentItemLabel = shortMsg.removePrefix("Step 3/4 · ").removePrefix("Step 4/4 · "),
                            currentItemPercent = itemPct,
                            statusMessage = shortMsg
                        )
                    }
                )
                val ok = npmCode == 0 && probeInstalled()
                _status.value = _status.value.copy(
                    busy = false,
                    progressPercent = if (ok) 100 else null,
                    currentItemLabel = null,
                    currentItemPercent = null,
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
                    currentItemLabel = null,
                    currentItemPercent = null,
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
        val isNative = termuxRoot.name != LinuxDistro.TERMUX.id &&
            File(termuxRoot, LinuxEnvironment.NATIVE_USR_DIR_NAME).isDirectory
        return installTermuxPackagesExplicitViaOkHttp(
            termuxRoot = termuxRoot,
            tmpDir = tmpDir,
            mirrorUrl = mirrorUrl,
            roots = listOf("nodejs-lts", "nodejs"),
            extraIncludes = listOf("npm"),
            isNativeTermux = isNative
        )
    }

    private suspend fun installTermuxPackagesExplicitViaOkHttp(
        termuxRoot: File,
        tmpDir: File,
        mirrorUrl: String,
        roots: List<String>,
        extraIncludes: List<String> = emptyList(),
        isNativeTermux: Boolean = false
    ): Boolean {
        val arch = when (LinuxEnvironment.cpuArch()) {
            "x86_64" -> "x86_64"
            else -> "aarch64"
        }
        val base = mirrorUrl.trimEnd('/')
        val packagesText = runCatching {
            fetchTermuxPackagesText(http, base, arch) ?: error("Packages index unavailable at $base")
        }.getOrElse { err ->
            appendLog("[omniroute] Could not fetch Termux Packages index: ${err.message}")
            return false
        }

        val installedVersions = runCatching {
            val statusFile = File(termuxRoot, "usr/var/lib/dpkg/status")
            if (!statusFile.isFile) emptyMap()
            else parseDpkgInstalledVersions(statusFile.readText())
        }.getOrDefault(emptyMap())

        val resolvedList = resolveTermuxDebPlanForPackages(
            packagesText = packagesText,
            requestedRoots = roots,
            alsoInclude = extraIncludes,
            installedVersions = installedVersions
        )
        if (resolvedList.isEmpty()) return roots.any { it in installedVersions }

        val debDir = File(tmpDir, "omni-debs").apply {
            if (exists()) deleteRecursively()
            mkdirs()
        }
        try {
            appendLog("[omniroute] Downloading ${resolvedList.size} Termux package(s) in parallel via HTTPS…")
            val dlSem = Semaphore(8)
            val completedCount = AtomicInteger(0)
            val totalCount = resolvedList.size.coerceAtLeast(1)
            val downloadOk = coroutineScope {
                resolvedList.map { pkg ->
                    async {
                        dlSem.withPermit {
                            val fileUrl = "$base/${pkg.filename.trimStart('/')}"
                            val outFile = File(debDir, File(pkg.filename).name)
                            runCatching {
                                val req = Request.Builder().url(fileUrl).header("User-Agent", "Neuron-AI/Android").build()
                                http.newCall(req).execute().use { resp ->
                                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                                    resp.body!!.byteStream().use { input ->
                                        FileOutputStream(outFile).use { output -> input.copyTo(output) }
                                    }
                                }
                                pkg.sha256?.takeIf { it.isNotBlank() }?.let { expectedSha ->
                                    val actualSha = LinuxEnvironment.sha256Hex(outFile)
                                    if (!actualSha.equals(expectedSha, ignoreCase = true)) {
                                        outFile.delete()
                                        error("SHA-256 mismatch for ${pkg.name}")
                                    }
                                }
                                val done = completedCount.incrementAndGet()
                                val itemPct = ((done * 100) / totalCount).coerceIn(1, 100)
                                val overallPct = (18 + ((done * 24) / totalCount)).coerceIn(18, 42)
                                _status.value = _status.value.copy(
                                    progressPercent = overallPct,
                                    currentItemLabel = "${pkg.name} ($done/$totalCount)",
                                    currentItemPercent = itemPct,
                                    statusMessage = "Step 2/4 · Fetching ${pkg.name} ($done/$totalCount)…"
                                )
                                true
                            }.getOrElse {
                                appendLog("[omniroute] Failed downloading ${pkg.name}: ${it.message}")
                                false
                            }
                        }
                    }
                }.awaitAll().all { it }
            }
            if (!downloadOk) return false

            appendLog("[omniroute] Unpacking ${resolvedList.size} .deb package(s) with dpkg…")
            _status.value = _status.value.copy(
                progressPercent = 44,
                currentItemLabel = "Unpacking ${resolvedList.size} packages with dpkg",
                currentItemPercent = null,
                statusMessage = "Step 2/4 · Unpacking Node.js & npm…"
            )
            val debDirInShell = if (isNativeTermux) debDir.absolutePath else "/tmp/omni-debs"
            val (dpkgCode, _) = LinuxEnvironment.dpkgMutex.withLock {
                runShellCommand(
                    cmd = shellPathPrefix() +
                        "export DEBIAN_FRONTEND=noninteractive; " +
                        "rm -f \"${'$'}{PREFIX:-/data/data/com.termux/files/usr}/var/lib/dpkg/lock\"* 2>/dev/null || true; " +
                        "dpkg --force-depends --force-overwrite --force-confdef --force-confold -i \"$debDirInShell\"/*.deb </dev/null && " +
                        "(dpkg --force-depends --force-confdef --force-confold --configure -a </dev/null || true); " +
                        "rm -rf \"$debDirInShell\"",
                    timeoutMs = 180_000L
                )
            }
            return dpkgCode == 0
        } finally {
            runCatching { debDir.deleteRecursively() }
        }
    }

    /**
     * Installs pure-JS `npm` directly from the npm registry tarball when APT `nodejs-lts` ships
     * `node` + `corepack` without a separate `npm` `.deb`. Zero ELF binaries or prefix dependencies.
     */
    private fun installNpmStandaloneViaHttp(
        usrDir: File,
        tmpDir: File,
        isNativeTermux: Boolean
    ): Boolean {
        val npmDir = File(usrDir, "lib/node_modules/npm")
        val tgzFile = File(tmpDir, "npm-cli.tgz")
        val registries = listOf("https://registry.npmjs.org", "https://registry.npmmirror.com")
        for (reg in registries) {
            try {
                tmpDir.mkdirs()
                val dlHttp = http.newBuilder()
                    .connectTimeout(12, TimeUnit.SECONDS)
                    .readTimeout(60, TimeUnit.SECONDS)
                    .build()
                val metaReq = Request.Builder()
                    .url("$reg/npm/latest")
                    .header("User-Agent", "Neuron-AI/Android")
                    .build()
                val metaBody = dlHttp.newCall(metaReq).execute().use { resp ->
                    if (!resp.isSuccessful) error("Metadata HTTP ${resp.code}")
                    resp.body?.string().orEmpty()
                }
                val metaObj = json.parseToJsonElement(metaBody) as? JsonObject ?: error("Invalid npm metadata")
                val version = (metaObj["version"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                val tarballUrl = ((metaObj["dist"] as? JsonObject)?.get("tarball") as? JsonPrimitive)?.contentOrNull
                    ?.takeIf { it.isNotBlank() } ?: error("npm tarball missing")
                appendLog("[omniroute] Downloading pure-JS npm v$version…")
                val dlReq = Request.Builder().url(tarballUrl).header("User-Agent", "Neuron-AI/Android").build()
                dlHttp.newCall(dlReq).execute().use { resp ->
                    if (!resp.isSuccessful) error("Download HTTP ${resp.code}")
                    resp.body!!.byteStream().use { input ->
                        FileOutputStream(tgzFile).use { output -> input.copyTo(output) }
                    }
                }
                if (npmDir.exists()) npmDir.deleteRecursively()
                npmDir.mkdirs()
                extractNpmTarball(tgzFile, npmDir)
                val binDir = File(usrDir, "bin").apply { mkdirs() }
                val prefixInShell = if (isNativeTermux) LinuxEnvironment.NATIVE_PREFIX_PATH else "/data/data/com.termux/files/usr"
                val shPath = "$prefixInShell/bin/sh"
                val nodePath = "$prefixInShell/bin/node"
                File(npmDir, "bin/npm-cli.js").setExecutable(true, false)
                File(npmDir, "bin/npx-cli.js").setExecutable(true, false)
                val npmWrapper = File(binDir, "npm")
                npmWrapper.writeText("#!$shPath\nexec \"$nodePath\" \"$prefixInShell/lib/node_modules/npm/bin/npm-cli.js\" \"$@\"\n")
                npmWrapper.setExecutable(true, false)
                val npxWrapper = File(binDir, "npx")
                npxWrapper.writeText("#!$shPath\nexec \"$nodePath\" \"$prefixInShell/lib/node_modules/npm/bin/npx-cli.js\" \"$@\"\n")
                npxWrapper.setExecutable(true, false)
                appendLog("[omniroute] Installed npm v$version cleanly.")
                return true
            } catch (t: Throwable) {
                appendLog("[omniroute] Standalone npm install attempt ($reg) failed: ${t.message}")
            } finally {
                runCatching { tgzFile.delete() }
            }
        }
        return false
    }

    suspend fun startServer(portOverride: Int? = null): Boolean = withContext(dispatchers.io) {
        val port = (portOverride ?: settingsRepository.omniRoutePort.first()).coerceIn(1024, 65535)
        if (portOverride != null) setPort(port)
        _status.value = _status.value.copy(
            busy = true,
            lastError = null,
            statusMessage = "Starting OmniRoute on :$port…"
        )

        if (!probeInstalled()) {
            val err = "OmniRoute is not installed yet. Tap Install OmniRoute first."
            _status.value = _status.value.copy(busy = false, installed = false, lastError = err, statusMessage = err)
            appendLog(err)
            return@withContext false
        }

        val existingDashboardOk = probeRunning(port) && probeDashboardAvailable(port)
        if (existingDashboardOk) {
            _status.value = _status.value.copy(busy = false, running = true, statusMessage = "Running on :$port")
            appendLog("OmniRoute is already running on http://127.0.0.1:$port (dashboard enabled)")
            return@withContext true
        }
        if (probeRunning(port)) {
            appendLog("Restarting existing OmniRoute instance so the Web Dashboard is enabled…")
        }

        appendLog("Starting OmniRoute server directly on port $port…")
        // Fast-path: launch standalone dist/server-ws.mjs / dist/server.js directly so Node does not
        // spend 25-45s loading tsx/esm + 70 Commander modules inside PRoot before booting HTTP.
        // Never set OMNIROUTE_HEADLESS=1 / --headless here: upstream OmniRoute returns 404 on
        // /dashboard and /home whenever headless mode is active.
        val launchCmd = buildString {
            append(shellPathPrefix())
            append(
                """
                export XDG_CACHE_HOME="${'$'}HOME/.cache"
                export DATA_DIR="${'$'}HOME/.omniroute"
                export PORT="$port"
                export OMNIROUTE_PORT="$port"
                export DASHBOARD_PORT="$port"
                export API_PORT="$port"
                export OMNIROUTE_SERVER_HOST="127.0.0.1"
                export HOSTNAME="127.0.0.1"
                export NODE_ENV="production"
                unset OMNIROUTE_HEADLESS 2>/dev/null || true
                export OMNIROUTE_NO_UPDATE_NOTIFIER=1
                mkdir -p "${'$'}HOME/.npm-global" "${'$'}HOME/.cache" "${'$'}DATA_DIR"
                rm -f "${'$'}HOME/.npm-global/android-platform-shim.js" 2>/dev/null || true
                if [ ! -f "${'$'}DATA_DIR/.env" ]; then
                  if [ -f "${'$'}DATA_DIR/server.env" ]; then
                    cp "${'$'}DATA_DIR/server.env" "${'$'}DATA_DIR/.env"
                  else
                    node -e "const c=require('crypto'),fs=require('fs');const k=()=>c.randomBytes(32).toString('hex');fs.writeFileSync(process.env.DATA_DIR+'/.env','JWT_SECRET='+k()+'\nAPI_KEY_SECRET='+k()+'\nSTORAGE_ENCRYPTION_KEY='+k()+'\n',{mode:0o600});" 2>/dev/null || true
                  fi
                fi
                if [ -f "${'$'}DATA_DIR/.env" ]; then
                  set -a
                  . "${'$'}DATA_DIR/.env" || true
                  set +a
                fi
                unset OMNIROUTE_HEADLESS 2>/dev/null || true
                export NODE_OPTIONS="--max-old-space-size=768"
                for p in ${'$'}(pgrep -f "omniroute|dist/server" 2>/dev/null || true); do
                  [ "${'$'}p" != "${'$'}${'$'}" ] && kill "${'$'}p" 2>/dev/null || true
                done
                sleep 0.2 2>/dev/null || true
                PKG_ROOT="${'$'}HOME/.npm-global/lib/node_modules/omniroute"
                SERVER_WS="${'$'}PKG_ROOT/dist/server-ws.mjs"
                SERVER_JS="${'$'}PKG_ROOT/dist/server.js"
                OMNI_ENTRY="${'$'}PKG_ROOT/bin/omniroute.mjs"
                if [ -f "${'$'}SERVER_WS" ]; then
                  cd "${'$'}PKG_ROOT/dist"
                  nohup node "${'$'}SERVER_WS" </dev/null > "${'$'}HOME/.omniroute.log" 2>&1 &
                elif [ -f "${'$'}SERVER_JS" ]; then
                  cd "${'$'}PKG_ROOT/dist"
                  nohup node "${'$'}SERVER_JS" </dev/null > "${'$'}HOME/.omniroute.log" 2>&1 &
                elif [ -f "${'$'}OMNI_ENTRY" ]; then
                  nohup node "${'$'}OMNI_ENTRY" serve --no-open --port $port </dev/null > "${'$'}HOME/.omniroute.log" 2>&1 &
                else
                  nohup omniroute serve --no-open --port $port </dev/null > "${'$'}HOME/.omniroute.log" 2>&1 &
                fi
                """.trimIndent()
            )
        }
        runShellCommand(launchCmd, timeoutMs = 8_000L, logToUi = false)

        var ready = false
        val startMs = System.currentTimeMillis()
        for (attempt in 1..120) {
            if (probeRunning(port)) {
                ready = true
                break
            }
            if (attempt % 4 == 0) {
                val sec = ((System.currentTimeMillis() - startMs) / 1000L).coerceAtLeast(1L)
                _status.value = _status.value.copy(statusMessage = "Warming up server on :$port (${sec}s)…")
            }
            delay(250)
        }

        if (!ready) {
            val (_, logTail) = runShellCommand("tail -n 30 \"\$HOME/.omniroute.log\" 2>/dev/null || true", 5_000L)
            if (logTail.isNotBlank()) appendLog(logTail)
        } else {
            val sec = "%.1f".format((System.currentTimeMillis() - startMs) / 1000.0)
            appendLog("OmniRoute ready in ${sec}s at http://127.0.0.1:$port/dashboard")
        }

        _status.value = _status.value.copy(
            busy = false,
            running = ready,
            dashboardUrl = "http://127.0.0.1:$port/dashboard",
            baseUrl = "http://127.0.0.1:$port/v1",
            statusMessage = if (ready) "Running on :$port" else "Timed out on :$port",
            lastError = if (ready) null else "OmniRoute did not respond on port $port. Inspect log."
        )
        ready
    }

    /** Ensures OmniRoute is running with the Web Dashboard enabled before opening the browser. */
    suspend fun ensureDashboardReady(portOverride: Int? = null): String? = withContext(dispatchers.io) {
        val port = (portOverride ?: settingsRepository.omniRoutePort.first()).coerceIn(1024, 65535)
        if (!probeRunning(port) || !probeDashboardAvailable(port)) {
            val ok = startServer(port)
            if (!ok) return@withContext null
        }
        "http://127.0.0.1:$port/dashboard"
    }

    suspend fun stopServer() = withContext(dispatchers.io) {
        _status.value = _status.value.copy(busy = true)
        runShellCommand("pkill -f \"omniroute|dist/server\" >/dev/null 2>&1 || true", 8_000L)
        appendLog("Stopped OmniRoute server.")
        _status.value = _status.value.copy(busy = false, running = false, statusMessage = "Stopped")
    }

    fun toggleModelSelection(modelId: String) {
        _status.value = _status.value.let { st ->
            val next = if (modelId in st.selectedDraftModels) {
                st.selectedDraftModels - modelId
            } else {
                st.selectedDraftModels + modelId
            }
            st.copy(selectedDraftModels = next)
        }
    }

    fun selectModels(modelIds: Collection<String>) {
        if (modelIds.isEmpty()) return
        _status.value = _status.value.copy(
            selectedDraftModels = _status.value.selectedDraftModels + modelIds
        )
    }

    fun clearSelectedModels() {
        _status.value = _status.value.copy(selectedDraftModels = emptySet())
    }

    /**
     * Fetches discovered `/v1/models` from OmniRoute into the selection checklist WITHOUT
     * overwriting the user's active Chat model list until they pick and save.
     */
    suspend fun fetchAvailableModels(
        portOverride: Int? = null,
        apiKey: String? = null
    ): Result<List<String>> = withContext(dispatchers.io) {
        val port = (portOverride ?: settingsRepository.omniRoutePort.first()).coerceIn(1024, 65535)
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
            val msg = "Model fetch failed: ${lastErr.message}"
            _status.value = _status.value.copy(lastError = msg)
            appendLog(msg)
            return@withContext Result.failure(lastErr)
        }

        val models = discoveredList.orEmpty()
        val merged = (listOf("auto", "auto/coding", "auto/fast") + models).distinct()
        val existingSaved = providerRepository.config(OMNIROUTE_PROVIDER_ID)?.modelIds.orEmpty().toSet()
        val preservedDraft = _status.value.selectedDraftModels.intersect(merged.toSet())
            .ifEmpty { existingSaved.intersect(merged.toSet()) }
        _status.value = _status.value.copy(
            running = true,
            discoveredModels = merged,
            selectedDraftModels = preservedDraft,
            lastError = null
        )
        appendLog("Fetched ${merged.size} model(s) from OmniRoute. Check the models you want and tap Save Selected.")
        Result.success(merged)
    }

    /**
     * Persists ONLY the user's selected OmniRoute models into [ProviderRepository] so
     * only chosen models appear in the Chat model selector and Auto Router.
     */
    suspend fun saveSelectedModels(
        portOverride: Int? = null,
        apiKey: String? = null
    ): Result<List<String>> = withContext(dispatchers.io) {
        val st = _status.value
        val orderedSelected = st.discoveredModels.filter { it in st.selectedDraftModels }
            .ifEmpty { st.selectedDraftModels.toList() }
        val port = (portOverride ?: settingsRepository.omniRoutePort.first()).coerceIn(1024, 65535)
        val baseUrl = "http://127.0.0.1:$port/v1"
        val existing = providerRepository.config(OMNIROUTE_PROVIDER_ID)
        val config = ProviderConfig(
            id = OMNIROUTE_PROVIDER_ID,
            kind = ProviderConfig.Kind.OPENAI_COMPATIBLE,
            displayName = "OmniRoute",
            baseUrl = baseUrl,
            credentialKey = existing?.credentialKey ?: providerRepository.newCredentialKey(),
            defaultModelId = existing?.defaultModelId?.takeIf { it in orderedSelected } ?: orderedSelected.firstOrNull(),
            modelIds = orderedSelected,
            visionEnabled = true,
            toolsEnabled = true,
            enabled = orderedSelected.isNotEmpty()
        )
        providerRepository.save(config, apiKey?.takeIf { it.isNotBlank() })
        _status.value = _status.value.copy(
            importedModels = orderedSelected,
            lastError = null
        )
        appendLog("Saved ${orderedSelected.size} selected OmniRoute model(s) to AI Providers.")
        Result.success(orderedSelected)
    }

    suspend fun importModels(
        portOverride: Int? = null,
        apiKey: String? = null,
        selectedModelIds: Set<String>? = null
    ): Result<List<String>> = withContext(dispatchers.io) {
        val fetched = fetchAvailableModels(portOverride, apiKey)
        val all = fetched.getOrElse { return@withContext Result.failure(it) }
        val chosen = selectedModelIds ?: all.toSet()
        _status.value = _status.value.copy(selectedDraftModels = chosen)
        saveSelectedModels(portOverride, apiKey)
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
        val ctx = terminalManager.appContext()
        if (ctx != null) {
            val candidateHomes = listOf(
                File(ctx.filesDir, LinuxEnvironment.HOME_DIR_NAME),
                File(LinuxEnvironment.distroDir(ctx, LinuxDistro.TERMUX), "home"),
                File(LinuxEnvironment.distroDir(ctx, LinuxDistro.ALPINE), "home")
            )
            val foundFast = candidateHomes.any { home ->
                isValidOmniRouteDir(File(home, ".npm-global/lib/node_modules/omniroute"))
            }
            if (foundFast) return true
        }
        val (code, out) = runShellCommand(
            cmd = shellPathPrefix() +
                "OMNI_DIR=\"\$HOME/.npm-global/lib/node_modules/omniroute\"; " +
                "if [ -f \"\$OMNI_DIR/package.json\" ] && " +
                "([ -f \"\$OMNI_DIR/dist/server.js\" ] || [ -f \"\$OMNI_DIR/dist/server-ws.mjs\" ] || [ -f \"\$OMNI_DIR/bin/omniroute.mjs\" ]) && " +
                "[ -f \"\$OMNI_DIR/node_modules/next/package.json\" ] && " +
                "[ -f \"\$OMNI_DIR/node_modules/tsx/package.json\" ]; then printf '__OMNI_%s__\\n' 'READY'; fi",
            timeoutMs = 8_000L,
            logToUi = false
        )
        return code == 0 && out.contains("__OMNI_READY__")
    }

    private fun probeRunning(port: Int): Boolean {
        val tcpOpen = runCatching {
            java.net.Socket().use { sock ->
                sock.connect(java.net.InetSocketAddress("127.0.0.1", port), 150)
                true
            }
        }.getOrDefault(false)
        if (!tcpOpen) return false
        return runCatching {
            val req = Request.Builder().url("http://127.0.0.1:$port/v1/models").build()
            fastProbeHttp.newCall(req).execute().use { resp -> resp.code in 200..499 }
        }.getOrDefault(false)
    }

    private fun probeDashboardAvailable(port: Int): Boolean {
        val code = runCatching {
            val req = Request.Builder().url("http://127.0.0.1:$port/dashboard").build()
            fastProbeHttp.newCall(req).execute().use { resp -> resp.code }
        }.getOrDefault(0)
        // Non-headless returns 307 redirect to /home or 200; headless explicitly returns 404.
        return code in 200..399
    }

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
                            val clean = formatShellLine(line)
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
            val clean = formatShellLine(line)
            collected += clean
            if (logToUi) appendLog(clean)
            onOutputLine?.invoke(clean)
        }
        return exitCode to collected.joinToString("\n")
    }

    private fun formatShellLine(line: TerminalLine): String {
        val text = line.text
        if (line.stream != TerminalLine.Stream.STDERR) return text
        // npm writes normal `npm http fetch` / `npm warn` info lines to stderr; don't label them [err].
        if (text.startsWith("npm http") || text.startsWith("npm warn") || text.startsWith("npm notice")) {
            return text
        }
        return "[err] $text"
    }

    /**
     * Downloads the latest OmniRoute `.tgz` directly on Android via OkHttp (with byte progress)
     * and extracts it in native Java (zero PRoot ptrace overhead), preserving existing `node_modules/`
     * unless [cleanReset] is true, and pruning only genuinely desktop/browser/ML deps.
     */
    private fun downloadAndExtractOmniRouteFast(
        targetDir: File,
        tmpDir: File,
        registryUrl: String,
        cleanReset: Boolean = false
    ): Boolean {
        val tgzFile = File(tmpDir, "omniroute.tgz")
        return try {
            tmpDir.mkdirs()
            val dlHttp = http.newBuilder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(120, TimeUnit.SECONDS)
                .build()
            val metaReq = Request.Builder()
                .url("${registryUrl.trimEnd('/')}/omniroute/latest")
                .header("User-Agent", "Neuron-AI/Android")
                .build()
            val metaBody = dlHttp.newCall(metaReq).execute().use { resp ->
                if (!resp.isSuccessful) error("Metadata HTTP ${resp.code}")
                resp.body?.string().orEmpty()
            }
            val metaObj = json.parseToJsonElement(metaBody) as? JsonObject ?: error("Invalid metadata JSON")
            val version = (metaObj["version"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val tarballUrl = ((metaObj["dist"] as? JsonObject)?.get("tarball") as? JsonPrimitive)?.contentOrNull
                ?.takeIf { it.isNotBlank() } ?: error("Tarball URL missing")

            appendLog("[omniroute] Downloading OmniRoute v$version directly via Android HTTPS…")
            val dlReq = Request.Builder().url(tarballUrl).header("User-Agent", "Neuron-AI/Android").build()
            dlHttp.newCall(dlReq).execute().use { resp ->
                if (!resp.isSuccessful) error("Download HTTP ${resp.code}")
                val totalBytes = resp.body!!.contentLength()
                var bytesRead = 0L
                val startedAt = System.nanoTime()
                var lastUiAt = 0L
                resp.body!!.byteStream().use { input ->
                    FileOutputStream(tgzFile).use { output ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            output.write(buf, 0, read)
                            bytesRead += read
                            val now = System.currentTimeMillis()
                            if (now - lastUiAt >= 250L) {
                                lastUiAt = now
                                val elapsedSec = ((System.nanoTime() - startedAt) / 1_000_000_000.0).coerceAtLeast(0.1)
                                val speedMb = (bytesRead / (1024.0 * 1024.0)) / elapsedSec
                                val mbDone = bytesRead / (1024.0 * 1024.0)
                                val dlPct = if (totalBytes > 0L) ((bytesRead * 100L) / totalBytes).toInt().coerceIn(1, 100) else 50
                                val totalStr = if (totalBytes > 0L) "%.1f".format(totalBytes / (1024.0 * 1024.0)) else "?"
                                val label = "%.1f / %s MB (%.1f MB/s)".format(mbDone, totalStr, speedMb)
                                _status.value = _status.value.copy(
                                    progressPercent = (48 + ((dlPct * 20) / 100)).coerceIn(48, 68),
                                    currentItemLabel = label,
                                    currentItemPercent = dlPct,
                                    statusMessage = "Step 3/4 · Downloading OmniRoute v$version…"
                                )
                            }
                        }
                    }
                }
            }

            appendLog("[omniroute] Unpacking OmniRoute archive natively…")
            _status.value = _status.value.copy(
                progressPercent = 70,
                currentItemLabel = "Extracting standalone server bundle…",
                currentItemPercent = 40,
                statusMessage = "Step 3/4 · Unpacking OmniRoute…"
            )
            if (targetDir.exists()) {
                if (cleanReset) {
                    targetDir.deleteRecursively()
                } else {
                    // Preserve already-downloaded `node_modules` so retries/reinstalls stay fast.
                    targetDir.listFiles()?.forEach { child ->
                        if (child.name != "node_modules") {
                            runCatching { child.deleteRecursively() }
                        }
                    }
                }
            }
            targetDir.mkdirs()

            extractNpmTarball(tgzFile, targetDir)

            // When prebuilt Next.js standalone (`dist/server.js`) is present, prune pure UI/browser-heavy,
            // dev, and native-addon optional dependencies so `npm` never pulls Playwright, React/Next UI,
            // `@types/*`, `better-sqlite3`, or `onnxruntime-node` (~150+ MB) inside Termux PRoot.
            val pkgJsonFile = File(targetDir, "package.json")
            val hasStandalone = File(targetDir, "dist/server.js").isFile || File(targetDir, "app/server.js").isFile
            if (hasStandalone && pkgJsonFile.isFile) {
                listOf("package-lock.json", "npm-shrinkwrap.json", "yarn.lock", "pnpm-lock.yaml").forEach { lockName ->
                    runCatching { File(targetDir, lockName).delete() }
                }
                val pkgRoot = json.parseToJsonElement(pkgJsonFile.readText()) as? JsonObject
                val depsObj = pkgRoot?.get("dependencies") as? JsonObject
                if (pkgRoot != null && depsObj != null) {
                    val filtered = depsObj.filterKeys { dep -> !isDesktopOnlyUiDep(dep) }
                    val updatedMap = pkgRoot.toMutableMap().apply {
                        put("dependencies", JsonObject(filtered))
                        // Explicitly strip devDependencies & optionalDependencies so npm 12 never crawls them
                        put("devDependencies", JsonObject(emptyMap()))
                        put("optionalDependencies", JsonObject(emptyMap()))
                    }
                    pkgJsonFile.writeText(json.encodeToString(JsonObject.serializer(), JsonObject(updatedMap)))
                    appendLog("[omniroute] Pruned ${depsObj.size - filtered.size} desktop/browser/native deps (kept Next.js + CLI runtime).")
                }
            }
            _status.value = _status.value.copy(progressPercent = 76, currentItemPercent = 100)
            true
        } catch (t: Throwable) {
            appendLog("[omniroute] Native fast prep fell back to standard npm: ${t.message}")
            false
        } finally {
            runCatching { tgzFile.delete() }
        }
    }

    private fun extractNpmTarball(tgzFile: File, targetDir: File) {
        val canonicalTarget = targetDir.canonicalFile.toPath()
        TarArchiveInputStream(GzipCompressorInputStream(BufferedInputStream(tgzFile.inputStream()))).use { tar ->
            var entry: TarArchiveEntry? = tar.nextEntry
            val buf = ByteArray(64 * 1024)
            while (entry != null) {
                val rel = entry.name.removePrefix("./").removePrefix("package/")
                if (rel.isNotBlank() && !rel.contains("..")) {
                    val outFile = File(targetDir, rel)
                    val outCanonical = outFile.canonicalFile.toPath()
                    if (outCanonical.startsWith(canonicalTarget)) {
                        if (entry.isDirectory) {
                            outFile.mkdirs()
                        } else if (entry.isSymbolicLink) {
                            val linkParent = (outFile.parentFile ?: targetDir).canonicalFile.toPath()
                            val linkTarget = linkParent.resolve(entry.linkName).normalize().toFile().canonicalFile.toPath()
                            if (linkTarget.startsWith(canonicalTarget)) {
                                outFile.parentFile?.mkdirs()
                                runCatching {
                                    if (outFile.exists()) outFile.delete()
                                    Files.createSymbolicLink(outFile.toPath(), File(entry.linkName).toPath())
                                }
                            }
                        } else {
                            outFile.parentFile?.mkdirs()
                            FileOutputStream(outFile).use { out ->
                                while (true) {
                                    val r = tar.read(buf)
                                    if (r <= 0) break
                                    out.write(buf, 0, r)
                                }
                            }
                            if ((entry.mode and 0b001_000_000) != 0) {
                                outFile.setExecutable(true, false)
                            }
                        }
                    }
                }
                entry = tar.nextEntry
            }
        }
    }

    private fun appendLog(line: String) {
        if (line.isBlank()) return
        val merged = (_status.value.logs + line.lines()).takeLast(220)
        _status.value = _status.value.copy(logs = merged)
    }

    internal data class DepConstraint(
        val name: String,
        val op: String? = null,
        val version: String? = null
    )

    internal data class TermuxDebPkg(
        val name: String,
        val filename: String,
        val version: String = "",
        val depAlts: List<List<DepConstraint>>,
        val provides: List<String>,
        val conflicts: List<DepConstraint>,
        val sha256: String? = null
    )

    companion object {
        const val OMNIROUTE_PROVIDER_ID = "omniroute"
        private const val SESSION_KEY = "omniroute-service"

        /**
         * Fetches APT `Packages` index from [mirrorUrl] supporting both gzipped `Packages.gz`
         * (upstream Termux mirrors) and plain `Packages` (`MythroniX24/neuron-termux-repo`),
         * and merges `binary-all` stanzas when present.
         */
        internal fun fetchTermuxPackagesText(
            client: OkHttpClient,
            mirrorUrl: String,
            arch: String
        ): String? {
            val base = mirrorUrl.trimEnd('/')
            fun fetchOne(subArch: String): String? {
                val gzReq = Request.Builder()
                    .url("$base/dists/stable/main/binary-$subArch/Packages.gz")
                    .header("User-Agent", "Neuron-AI/Android")
                    .build()
                runCatching {
                    client.newCall(gzReq).execute().use { resp ->
                        if (resp.isSuccessful) {
                            return GZIPInputStream(resp.body!!.byteStream()).bufferedReader().readText()
                        }
                    }
                }
                val plainReq = Request.Builder()
                    .url("$base/dists/stable/main/binary-$subArch/Packages")
                    .header("User-Agent", "Neuron-AI/Android")
                    .build()
                runCatching {
                    client.newCall(plainReq).execute().use { resp ->
                        if (resp.isSuccessful) {
                            return resp.body?.string()
                        }
                    }
                }
                return null
            }
            val primary = fetchOne(arch) ?: return null
            val allArch = fetchOne("all")
            return if (allArch.isNullOrBlank()) primary else "$primary\n\n$allArch"
        }

        /**
         * Resolves OmniRoute's install path inside PRoot's bind-mounted `$HOME` (`filesDir/home`),
         * never inside `termuxRoot/home` which is shadowed at runtime by `-b filesDir/home:/data/data/com.termux/files/home`.
         */
        internal fun resolveInstallTargetDir(filesDir: File): File =
            File(File(filesDir, LinuxEnvironment.HOME_DIR_NAME), ".npm-global/lib/node_modules/omniroute")

        /**
         * True only when OmniRoute's package files AND mandatory runtime `node_modules` (`next`, `tsx`)
         * are present on disk so an interrupted/partial extraction is never treated as installed.
         */
        internal fun isValidOmniRouteDir(dir: File): Boolean {
            if (!File(dir, "package.json").isFile) return false
            val hasEntry = File(dir, "dist/server.js").isFile ||
                File(dir, "dist/server-ws.mjs").isFile ||
                File(dir, "bin/omniroute.mjs").isFile
            if (!hasEntry) return false
            val nodeModules = File(dir, "node_modules")
            return File(nodeModules, "next/package.json").isFile &&
                File(nodeModules, "tsx/package.json").isFile
        }

        /**
         * Dependencies safe to omit on Android/Termux headless runs without breaking
         * `dist/server.js` (`require('next')` + SSR `react`/`react-dom`) or `bin/omniroute.mjs`
         * (`import('tsx/esm')`).
         */
        internal fun isDesktopOnlyUiDep(dep: String): Boolean {
            if (dep.startsWith("@radix-ui/") || dep.startsWith("@dnd-kit/") ||
                dep.startsWith("@fontsource/") || dep.startsWith("@xyflow/") ||
                dep.startsWith("@types/") || dep.startsWith("@testing-library/") ||
                dep.startsWith("@stryker-mutator/") || dep.startsWith("@playwright/") ||
                dep.startsWith("@axe-core/") || dep.startsWith("@cyclonedx/") ||
                dep.startsWith("@eslint/") || dep.startsWith("@vitejs/") ||
                dep.startsWith("@tailwindcss/")
            ) return true
            return dep in setOf(
                "next-intl", "next-themes", "react-is",
                "react-reconciler", "react-markdown", "react-day-picker", "recharts",
                "lucide-react", "@lobehub/icons", "fumadocs-ui", "fumadocs-core",
                "monaco-editor", "@monaco-editor/react", "mermaid", "katex",
                "antd-style", "tailwind-merge", "playwright", "playwright-core",
                "@ngrok/ngrok", "sharp", "onnxruntime-web", "onnxruntime-node",
                "better-sqlite3", "sqlite-vec", "keytar", "wreq-js",
                "@huggingface/transformers", "@atjsh/llmlingua-2", "js-tiktoken",
                "jsdom", "parse5", "open", "qrcode", "simple-git", "xxhash-wasm",
                "turndown", "turndown-plugin-gfm", "dompurify", "postcss-selector-parser",
                "omniglyph", "marked-terminal", "remark-gfm", "clsx",
                "ink", "ink-spinner", "ink-text-input", "ora"
            )
        }

        internal fun parseDpkgInstalledVersions(statusText: String): Map<String, String> {
            val out = LinkedHashMap<String, String>()
            for (stanza in statusText.split("\n\n")) {
                if (!stanza.contains("Status: install ok installed")) continue
                var pkg: String? = null
                var ver = ""
                stanza.lineSequence().forEach { line ->
                    when {
                        line.startsWith("Package:") -> pkg = line.substringAfter("Package:").trim()
                        line.startsWith("Version:") -> ver = line.substringAfter("Version:").trim()
                    }
                }
                if (!pkg.isNullOrBlank()) out[pkg!!] = ver
            }
            return out
        }

        /**
         * Debian `dpkg --compare-versions` compatible comparison (epochs, digits vs lexical, `~` earliest).
         */
        internal fun compareDebVersions(a: String, b: String): Int {
            fun splitEpoch(v: String): Pair<Int, String> {
                val idx = v.indexOf(':')
                return if (idx > 0) {
                    (v.substring(0, idx).toIntOrNull() ?: 0) to v.substring(idx + 1)
                } else 0 to v
            }
            val (ea, ra) = splitEpoch(a.trim())
            val (eb, rb) = splitEpoch(b.trim())
            if (ea != eb) return ea.compareTo(eb)

            fun charRank(c: Char): Int = when {
                c == '~' -> -1
                c.isLetter() -> c.code
                else -> c.code + 256
            }
            fun compareChunk(x: String, y: String): Int {
                var i = 0
                var j = 0
                while (i < x.length || j < y.length) {
                    while (i < x.length && j < y.length && !x[i].isDigit() && !y[j].isDigit()) {
                        val c = charRank(x[i]).compareTo(charRank(y[j]))
                        if (c != 0) return c
                        i++; j++
                    }
                    if (i < x.length && !x[i].isDigit()) return if (x[i] == '~') -1 else 1
                    if (j < y.length && !y[j].isDigit()) return if (y[j] == '~') 1 else -1
                    val nsA = i
                    while (i < x.length && x[i].isDigit()) i++
                    val nsB = j
                    while (j < y.length && y[j].isDigit()) j++
                    val numA = x.substring(nsA, i).trimStart('0').ifEmpty { "0" }
                    val numB = y.substring(nsB, j).trimStart('0').ifEmpty { "0" }
                    if (numA.length != numB.length) return numA.length.compareTo(numB.length)
                    val nc = numA.compareTo(numB)
                    if (nc != 0) return nc
                }
                return 0
            }
            val (upA, revA) = if ('-' in ra) ra.substringBeforeLast('-') to ra.substringAfterLast('-') else ra to "0"
            val (upB, revB) = if ('-' in rb) rb.substringBeforeLast('-') to rb.substringAfterLast('-') else rb to "0"
            val upCmp = compareChunk(upA, upB)
            return if (upCmp != 0) upCmp else compareChunk(revA, revB)
        }

        private fun isConstraintSatisfied(installedVer: String?, constraint: DepConstraint): Boolean {
            if (installedVer == null) return false
            val reqVer = constraint.version ?: return true
            if (installedVer.isBlank()) return true
            val cmp = compareDebVersions(installedVer, reqVer)
            return when (constraint.op) {
                ">=" -> cmp >= 0
                ">>" -> cmp > 0
                "=" -> cmp == 0
                "<=" -> cmp <= 0
                "<<" -> cmp < 0
                else -> true
            }
        }

        internal fun conflictsWith(
            conflict: DepConstraint,
            resolved: Map<String, TermuxDebPkg>,
            installedVersions: Map<String, String>
        ): Boolean {
            val planned = resolved[conflict.name]
            if (planned != null) {
                return conflict.version == null || isConstraintSatisfied(planned.version, conflict)
            }
            val instVer = installedVersions[conflict.name] ?: return false
            return conflict.version == null || isConstraintSatisfied(instVer, conflict)
        }

        private val constraintRegex = Regex("""^\s*([^\s(]+)(?:\s*\(\s*(>=|>>|<=|<<|=)\s*([^)\s]+)\s*\))?""")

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
            installedVersions = installedSet.associateWith { "" }
        )

        /**
         * Backwards-compatible wrapper that uses installed package names without version constraints.
         */
        internal fun resolveTermuxDebPlanForPackages(
            packagesText: String,
            requestedRoots: List<String>,
            alsoInclude: List<String> = emptyList(),
            installedSet: Set<String>
        ): List<TermuxDebPkg> = resolveTermuxDebPlanForPackages(
            packagesText = packagesText,
            requestedRoots = requestedRoots,
            alsoInclude = alsoInclude,
            installedVersions = installedSet.associateWith { "" }
        )

        /**
         * Shared Termux APT `Packages` dependency resolver for Android OkHttp `.deb` installers.
         * Handles `Pre-Depends:` + `Depends:`, version constraints like `(>= 1:4.1.1)`,
         * `a | b` alternatives, `Provides:` virtual packages, and `Conflicts:` exclusions.
         */
        internal fun resolveTermuxDebPlanForPackages(
            packagesText: String,
            requestedRoots: List<String>,
            alsoInclude: List<String> = emptyList(),
            installedVersions: Map<String, String>
        ): List<TermuxDebPkg> {
            val catalog = LinkedHashMap<String, TermuxDebPkg>()
            val providersIndex = HashMap<String, MutableList<String>>()
            for (stanza in packagesText.split("\n\n")) {
                var pkgName: String? = null
                var filename: String? = null
                var version = ""
                var sha256: String? = null
                var preDependsRaw: String? = null
                var dependsRaw: String? = null
                var providesRaw: String? = null
                var conflictsRaw: String? = null
                stanza.lineSequence().forEach { line ->
                    when {
                        line.startsWith("Package:") -> pkgName = line.substringAfter("Package:").trim()
                        line.startsWith("Filename:") -> filename = line.substringAfter("Filename:").trim()
                        line.startsWith("Version:") -> version = line.substringAfter("Version:").trim()
                        line.startsWith("SHA256:") -> sha256 = line.substringAfter("SHA256:").trim()
                        line.startsWith("Pre-Depends:") -> preDependsRaw = line.substringAfter("Pre-Depends:").trim()
                        line.startsWith("Depends:") -> dependsRaw = line.substringAfter("Depends:").trim()
                        line.startsWith("Provides:") -> providesRaw = line.substringAfter("Provides:").trim()
                        line.startsWith("Conflicts:") -> conflictsRaw = line.substringAfter("Conflicts:").trim()
                    }
                }
                if (!pkgName.isNullOrBlank() && !filename.isNullOrBlank()) {
                    val combinedDeps = listOfNotNull(preDependsRaw, dependsRaw)
                        .filter { it.isNotBlank() }
                        .joinToString(",")
                    val depAlts = combinedDeps.split(",").mapNotNull { group ->
                        val alts = group.split("|").mapNotNull { alt ->
                            val m = constraintRegex.find(alt) ?: return@mapNotNull null
                            val n = m.groupValues[1].trim()
                            if (n.isBlank()) null
                            else DepConstraint(
                                name = n,
                                op = m.groupValues[2].takeIf { it.isNotBlank() },
                                version = m.groupValues[3].takeIf { it.isNotBlank() }
                            )
                        }
                        alts.takeIf { it.isNotEmpty() }
                    }
                    val provides = providesRaw.orEmpty().split(",").mapNotNull {
                        it.trim().substringBefore(" ").substringBefore("(").trim().takeIf { s -> s.isNotBlank() }
                    }
                    val conflicts = conflictsRaw.orEmpty().split(",").mapNotNull { rawC ->
                        val m = constraintRegex.find(rawC) ?: return@mapNotNull null
                        val n = m.groupValues[1].trim()
                        if (n.isBlank()) null
                        else DepConstraint(
                            name = n,
                            op = m.groupValues[2].takeIf { it.isNotBlank() },
                            version = m.groupValues[3].takeIf { it.isNotBlank() }
                        )
                    }
                    val name = pkgName!!
                    val existing = catalog[name]
                    if (existing == null || (version.isNotBlank() && compareDebVersions(version, existing.version) > 0)) {
                        catalog[name] = TermuxDebPkg(name, filename!!, version, depAlts, provides, conflicts, sha256)
                    }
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
            val forcedUpgrade = HashSet<String>()
            seedList.forEach { queue.add(it) }
            while (queue.isNotEmpty()) {
                val cur = queue.removeFirst()
                val alreadyInstalled = cur in installedVersions && cur !in forcedUpgrade
                if (cur in resolved || alreadyInstalled) continue
                val info = catalog[cur] ?: providersIndex[cur]?.firstOrNull()?.let { catalog[it] } ?: continue
                val hasActiveConflict = info.conflicts.any { c -> conflictsWith(c, resolved, installedVersions) } ||
                    resolved.values.any { r -> r.conflicts.any { c -> c.name == info.name && (c.version == null || isConstraintSatisfied(info.version, c)) } }
                if (hasActiveConflict) continue
                resolved[info.name] = info
                info.depAlts.forEach { alts ->
                    val satisfiedInPlanOrSystem = alts.any { dep ->
                        val planned = resolved[dep.name]
                        if (planned != null) {
                            dep.version == null || isConstraintSatisfied(planned.version, dep)
                        } else {
                            isConstraintSatisfied(installedVersions[dep.name], dep)
                        }
                    }
                    if (!satisfiedInPlanOrSystem) {
                        val chosen = alts.firstOrNull { dep ->
                            val c = catalog[dep.name]
                            c != null && c.conflicts.none { conf -> conflictsWith(conf, resolved, installedVersions) }
                        } ?: alts.firstOrNull { providersIndex.containsKey(it.name) }
                        if (chosen != null) {
                            val resolvedName = if (catalog.containsKey(chosen.name)) chosen.name else providersIndex[chosen.name]?.firstOrNull()
                            if (resolvedName != null) {
                                if (resolvedName in installedVersions) {
                                    forcedUpgrade += resolvedName
                                }
                                queue.add(resolvedName)
                            }
                        }
                    }
                }
            }
            return resolved.values.toList()
        }
    }
}
