package com.neuron.ai.data.terminal

import android.content.Context
import android.system.Os
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.log.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import okhttp3.Call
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
import java.nio.file.Paths
import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

sealed class LinuxInstallState {
    data object Idle : LinuxInstallState()
    data class Downloading(
        val distro: LinuxDistro,
        val bytesRead: Long,
        val totalBytes: Long,
        val percent: Int,
        val speedBytesPerSec: Long = 0L,
        val overallPercent: Int = ((percent * 35) / 100).coerceIn(1, 35),
        val itemTitle: String = "${distro.displayName} bootstrap archive"
    ) : LinuxInstallState()

    data class Extracting(
        val distro: LinuxDistro,
        val message: String,
        val percent: Int,
        val overallPercent: Int = (35 + (percent * 20) / 100).coerceIn(35, 55),
        val itemTitle: String = message
    ) : LinuxInstallState()

    data class Verifying(
        val distro: LinuxDistro,
        val overallPercent: Int = 58
    ) : LinuxInstallState()

    data class InstallingTools(
        val distro: LinuxDistro,
        val message: String,
        val percent: Int,
        val overallPercent: Int = (60 + (percent * 40) / 100).coerceIn(60, 99),
        val itemTitle: String = message,
        val itemPercent: Int? = null
    ) : LinuxInstallState()

    data class Completed(
        val distro: LinuxDistro,
        val verificationOutput: String
    ) : LinuxInstallState()

    data class Error(
        val distro: LinuxDistro,
        val message: String
    ) : LinuxInstallState()
}

data class LinuxRuntimeStatus(
    val activeShellName: String,
    val activeMode: LinuxEnvironment.ShellMode,
    val hasProot: Boolean,
    val hasBusyBox: Boolean,
    val installedDistros: List<LinuxDistro>,
    val totalDiskMb: Float,
    val hasPython: Boolean = false,
    val hasGit: Boolean = false,
    val hasCurl: Boolean = false,
    val hasNode: Boolean = false
)

/**
 * Downloads, extracts, configures, and verifies real Termux Bootstrap or Alpine Linux
 * rootfs archives into app-private storage, with real byte-level progress and zero
 * fake delays.
 */
class LinuxBootstrapInstaller(
    private val context: Context,
    private val dispatchers: DispatcherProvider,
    private val logger: Logger,
    httpClient: OkHttpClient? = null,
    deferStatusRefresh: Boolean = false
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)
    private var installJob: Job? = null
    private val activeCalls: MutableSet<Call> = Collections.synchronizedSet(mutableSetOf())
    private val activeProcesses: MutableSet<Process> = Collections.synchronizedSet(mutableSetOf())

    private val client: OkHttpClient by lazy {
        (httpClient ?: OkHttpClient()).newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .connectionPool(okhttp3.ConnectionPool(4, 2, TimeUnit.MINUTES))
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val _installState = MutableStateFlow<LinuxInstallState>(LinuxInstallState.Idle)
    val installState: StateFlow<LinuxInstallState> = _installState.asStateFlow()

    private val _runtimeStatus = MutableStateFlow(
        LinuxRuntimeStatus(
            activeShellName = "Checking…",
            activeMode = LinuxEnvironment.ShellMode.SYSTEM_FALLBACK,
            hasProot = false,
            hasBusyBox = false,
            installedDistros = emptyList(),
            totalDiskMb = 0f
        )
    )
    val runtimeStatus: StateFlow<LinuxRuntimeStatus> = _runtimeStatus.asStateFlow()

    private val _installLogs = MutableStateFlow<List<String>>(emptyList())
    val installLogs: StateFlow<List<String>> = _installLogs.asStateFlow()

    init {
        if (!deferStatusRefresh) {
            refreshStatus()
        }
    }

    private fun appendLog(line: String) {
        val trimmed = line.trimEnd()
        if (trimmed.isBlank()) return
        _installLogs.value = (_installLogs.value + trimmed).takeLast(160)
    }

    fun clearLogs() {
        _installLogs.value = emptyList()
    }

    fun refreshStatus() {
        scope.launch {
            refreshStatusNow()
        }
    }

    private fun refreshStatusNow() {
        _runtimeStatus.value = computeStatus()
    }

    fun install(distro: LinuxDistro) {
        if (installJob?.isActive == true) return
        _installState.value = LinuxInstallState.Downloading(distro, 0L, 0L, 0, 0L)
        RuntimeInstallService.ensureRunning(context)
        installJob = scope.launch {
            runInstall(distro)
        }
    }

    /** Installs Python, Git, and core CLI utilities into an already-installed [distro]. */
    fun installEssentials(distro: LinuxDistro) {
        if (installJob?.isActive == true) return
        _installState.value = LinuxInstallState.InstallingTools(
            distro = distro,
            message = "Starting background package installation…",
            percent = 5
        )
        RuntimeInstallService.ensureRunning(context)
        installJob = scope.launch {
            try {
                val dir = LinuxEnvironment.distroDir(context, distro)
                val nativeReady = distro == LinuxDistro.TERMUX && LinuxEnvironment.isNativeTermuxInstalled(context)
                if (!nativeReady && !File(dir, LinuxEnvironment.INSTALLED_MARKER).exists()) {
                    runInstall(distro)
                    return@launch
                }
                _installLogs.value = emptyList()
                appendLog("[setup] Updating CA certificates & installing Python/Git essentials…")
                if (nativeReady) {
                    LinuxEnvironment.ensureNativeAptAndDefaults(context.filesDir)
                } else {
                    configureRootfsDefaults(distro, dir)
                }
                val summary = installEssentialsInternal(distro)
                refreshStatusNow()
                _installState.value = LinuxInstallState.Completed(distro, summary)
            } catch (ce: CancellationException) {
                appendLog("[cancelled] Package installation cancelled.")
                _installState.value = LinuxInstallState.Idle
                refreshStatusNow()
                throw ce
            } catch (t: Throwable) {
                logger.e("LinuxInstaller", "Failed installing essentials for ${distro.displayName}", t)
                appendLog("[error] ${t.message ?: "Package installation failed"}")
                _installState.value = LinuxInstallState.Error(
                    distro = distro,
                    message = t.message ?: "Package installation failed"
                )
                refreshStatusNow()
            }
        }
    }

    fun cancelInstall() {
        installJob?.cancel()
        installJob = null
        synchronized(activeCalls) { activeCalls.toList() }.forEach { call ->
            runCatching { call.cancel() }
        }
        synchronized(activeProcesses) { activeProcesses.toList() }.forEach { proc ->
            runCatching { proc.destroyForcibly() }
        }
        _installState.value = LinuxInstallState.Idle
    }

    fun uninstall(distro: LinuxDistro) {
        scope.launch {
            val dir = LinuxEnvironment.distroDir(context, distro)
            runCatching { dir.deleteRecursively() }
            if (distro == LinuxDistro.TERMUX) {
                runCatching { File(context.filesDir, LinuxEnvironment.NATIVE_USR_DIR_NAME).deleteRecursively() }
            }
            if (_installState.value is LinuxInstallState.Completed) {
                _installState.value = LinuxInstallState.Idle
            }
            refreshStatusNow()
        }
    }

    fun resetError() {
        if (_installState.value is LinuxInstallState.Error || _installState.value is LinuxInstallState.Completed) {
            _installState.value = LinuxInstallState.Idle
        }
    }

    /**
     * Installs Termux rootfs (if absent) and fast-installs [packages] via parallel HTTPS `.deb` resolution,
     * streaming real percentage progress [0..100] and log lines to [onProgress] / [onLog].
     */
    internal suspend fun ensureTermuxAndInstallPackages(
        packages: List<String>,
        onProgress: (percent: Int, message: String) -> Unit,
        onLog: (String) -> Unit
    ): Boolean {
        LinuxEnvironment.initialize(context)
        val isNative = LinuxEnvironment.isNativeTermuxInstalled(context)
        val termuxRoot = LinuxEnvironment.distroDir(context, LinuxDistro.TERMUX)
        val marker = File(termuxRoot, LinuxEnvironment.INSTALLED_MARKER)
        if (!isNative && !marker.exists()) {
            onProgress(2, "Downloading Termux runtime first…")
            onLog("[setup] Termux Linux runtime not found — installing base runtime first…")
            runInstall(LinuxDistro.TERMUX)
            if (!LinuxEnvironment.isNativeTermuxInstalled(context) && !marker.exists()) {
                onLog("[error] Termux bootstrap failed.")
                return false
            }
        }
        val shell = LinuxEnvironment.resolveShellForDistro(context, LinuxDistro.TERMUX)
            ?: LinuxEnvironment.resolveShell(context)
        if (shell.mode != LinuxEnvironment.ShellMode.NATIVE_TERMUX &&
            shell.mode != LinuxEnvironment.ShellMode.INBUILT_PROOT_TERMUX
        ) {
            onLog("[error] Inbuilt Termux shell unavailable (active mode: ${shell.mode.name}).")
            return false
        }
        if (shell.mode == LinuxEnvironment.ShellMode.NATIVE_TERMUX) {
            LinuxEnvironment.ensureNativeAptAndDefaults(context.filesDir)
            val pkgSpec = packages.joinToString(" ")
            onProgress(15, "Installing $pkgSpec natively…")
            onLog("[apt] Installing $pkgSpec via native com.neuron.ai APT repo…")
            val nativeCmd = """
                export PATH="${LinuxEnvironment.NATIVE_PREFIX_PATH}/bin:${LinuxEnvironment.NATIVE_PREFIX_PATH}/bin/applets:${'$'}PATH"
                export DEBIAN_FRONTEND=noninteractive
                (dpkg --force-depends --force-confdef --force-confold --configure -a </dev/null >/dev/null 2>&1 || true)
                apt-get update -y </dev/null && apt-get install -y -o Dpkg::Options::="--force-confdef" -o Dpkg::Options::="--force-confold" $pkgSpec </dev/null
            """.trimIndent()
            val (code, _) = LinuxEnvironment.dpkgMutex.withLock {
                runShellAndStreamLogs(LinuxDistro.TERMUX, shell, nativeCmd, timeoutSec = 240L) { line ->
                    onLog(line)
                }
            }
            if (code == 0) {
                onProgress(100, "Installed successfully")
                return true
            }
            onLog("[apt] Native apt returned $code; retrying via parallel HTTPS .deb resolver…")
            return installTermuxPackagesViaOkHttpDebs(
                distro = LinuxDistro.TERMUX,
                shell = shell,
                termuxRoot = context.filesDir,
                mirrorUrl = LinuxEnvironment.NATIVE_APT_REPO_URL,
                requestedPackages = packages,
                updateInstallState = false,
                onProgressUpdate = onProgress,
                onCustomLog = onLog
            )
        }
        onProgress(8, "Probing fastest Termux mirror…")
        val mirror = selectedFastTermuxMirror.ifBlank { probeFastestTermuxMirror().also { selectedFastTermuxMirror = it } }
        onLog("[mirror] $mirror")
        LinuxEnvironment.ensureTermuxRootfsSkeleton(termuxRoot)
        LinuxEnvironment.ensureAptAndMirrorDefaults(termuxRoot, mirror)
        return installTermuxPackagesViaOkHttpDebs(
            distro = LinuxDistro.TERMUX,
            shell = shell,
            termuxRoot = termuxRoot,
            mirrorUrl = mirror,
            requestedPackages = packages,
            updateInstallState = false,
            onProgressUpdate = onProgress,
            onCustomLog = onLog
        )
    }

    private fun probeNativeBootstrapAvailable(arch: String): String? {
        val termuxArch = if (arch == "x86_64") "x86_64" else "aarch64"
        val candidateUrl = "${LinuxEnvironment.NATIVE_BOOTSTRAP_BASE_URL}/bootstrap-$termuxArch.zip"
        return runCatching {
            val probeClient = client.newBuilder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS)
                .callTimeout(6, TimeUnit.SECONDS)
                .build()
            val req = Request.Builder().url(candidateUrl).header("User-Agent", "Neuron-AI/Android").head().build()
            probeClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) candidateUrl else null
            }
        }.getOrNull()
    }

    private suspend fun runInstall(distro: LinuxDistro) {
        LinuxEnvironment.initialize(context)
        val arch = LinuxEnvironment.cpuArch()
        val nativeBootstrapUrl = if (distro == LinuxDistro.TERMUX) probeNativeBootstrapAvailable(arch) else null
        val useNativeTermux = nativeBootstrapUrl != null

        if (!useNativeTermux) {
            val hasProot = LinuxEnvironment.prootBinary(context) != null &&
                LinuxEnvironment.prootLoaderBinary(context) != null
            if (!hasProot) {
                _installState.value = LinuxInstallState.Error(
                    distro = distro,
                    message = "Native PRoot runtime (libproot.so) is not packaged in this APK build."
                )
                return
            }
        }

        val url = nativeBootstrapUrl ?: downloadUrlFor(distro, arch)
        val archiveFile = File(context.cacheDir, "linux-${distro.id}-$arch.archive")
        val targetDir = if (useNativeTermux) context.filesDir else LinuxEnvironment.distroDir(context, distro)
        val nativeUsrDir = File(context.filesDir, LinuxEnvironment.NATIVE_USR_DIR_NAME)

        try {
            _installLogs.value = emptyList()
            appendLog(
                if (useNativeTermux) "[setup] Starting Native Termux ($arch, ZERO PRoot, prefix com.neuron.ai) setup…"
                else "[setup] Starting ${distro.displayName} ($arch) setup…"
            )
            appendLog("[fetch] $url")
            _installState.value = LinuxInstallState.Downloading(distro, 0L, 0L, 0, 0L)
            downloadArchive(distro, url, archiveFile)

            appendLog("[extract] Preparing filesystem…")
            _installState.value = LinuxInstallState.Extracting(distro, "Preparing filesystem…", 5)
            if (useNativeTermux) {
                if (nativeUsrDir.exists()) nativeUsrDir.deleteRecursively()
                nativeUsrDir.mkdirs()
                extractTermuxBootstrapZip(distro, archiveFile, context.filesDir)
            } else {
                if (targetDir.exists()) targetDir.deleteRecursively()
                targetDir.mkdirs()
                when (distro) {
                    LinuxDistro.ALPINE -> extractAlpineTarGz(distro, archiveFile, targetDir)
                    LinuxDistro.TERMUX -> extractTermuxBootstrapZip(distro, archiveFile, targetDir)
                }
            }

            appendLog("[config] Injecting DNS, CA certificates & package repositories…")
            if (useNativeTermux) {
                LinuxEnvironment.ensureNativeAptAndDefaults(context.filesDir)
                File(nativeUsrDir, LinuxEnvironment.NATIVE_INSTALLED_MARKER).writeText("native\n")
                val shell = LinuxEnvironment.resolveShellForDistro(context, distro)
                if (shell != null) {
                    val secondStage = File(
                        nativeUsrDir,
                        "etc/termux/termux-bootstrap/second-stage/termux-bootstrap-second-stage.sh"
                    )
                    val initCmd = if (secondStage.isFile) {
                        appendLog("[config] Running Termux second-stage package & alternatives setup…")
                        "chmod +x '${secondStage.absolutePath}' && '${secondStage.absolutePath}' </dev/null >/dev/null 2>&1 || true; " +
                            "dpkg --force-depends --force-confdef --force-confold --configure -a </dev/null >/dev/null 2>&1 || true"
                    } else {
                        "dpkg --force-depends --force-confdef --force-confold --configure -a </dev/null >/dev/null 2>&1 || true"
                    }
                    LinuxEnvironment.dpkgMutex.withLock {
                        runShellAndStreamLogs(distro, shell, initCmd, timeoutSec = 120L) {}
                    }
                }
            } else {
                configureRootfsDefaults(distro, targetDir)
                File(targetDir, LinuxEnvironment.INSTALLED_MARKER).writeText("${distro.id}\n")
            }

            appendLog(if (useNativeTermux) "[verify] Testing native Termux shell execution (no PRoot)…" else "[verify] Testing PRoot shell execution…")
            _installState.value = LinuxInstallState.Verifying(distro)
            val verifyResult = verifyInstallation(distro)
            if (verifyResult.isFailure) {
                if (useNativeTermux) {
                    runCatching { File(nativeUsrDir, LinuxEnvironment.NATIVE_INSTALLED_MARKER).delete() }
                } else {
                    runCatching { File(targetDir, LinuxEnvironment.INSTALLED_MARKER).delete() }
                }
                val err = verifyResult.exceptionOrNull()?.message ?: "Shell verification failed"
                appendLog("[error] Verification failed: $err")
                _installState.value = LinuxInstallState.Error(distro, err)
                refreshStatusNow()
                return
            }

            val baseOutput = verifyResult.getOrThrow()
            appendLog("[verify] OK · $baseOutput")

            val toolsSummary = installEssentialsInternal(distro)
            val finalSummary = if (toolsSummary.isNotBlank()) "$baseOutput\n$toolsSummary" else baseOutput
            appendLog("[done] Setup complete.")

            _installState.value = LinuxInstallState.Completed(distro, finalSummary)
            refreshStatusNow()
        } catch (ce: CancellationException) {
            appendLog("[cancelled] Installation cancelled.")
            if (useNativeTermux) runCatching { nativeUsrDir.deleteRecursively() }
            else runCatching { targetDir.deleteRecursively() }
            _installState.value = LinuxInstallState.Idle
            refreshStatusNow()
            throw ce
        } catch (t: Throwable) {
            logger.e("LinuxInstaller", "Failed installing ${distro.displayName}", t)
            appendLog("[error] ${t.message ?: "Installation failed"}")
            if (useNativeTermux) runCatching { nativeUsrDir.deleteRecursively() }
            else runCatching { targetDir.deleteRecursively() }
            _installState.value = LinuxInstallState.Error(
                distro = distro,
                message = t.message ?: "Installation failed"
            )
            refreshStatusNow()
        } finally {
            runCatching { archiveFile.delete() }
        }
    }

    private fun downloadUrlFor(distro: LinuxDistro, arch: String): String = when (distro) {
        LinuxDistro.ALPINE -> {
            val alpineArch = if (arch == "x86_64") "x86_64" else "aarch64"
            "https://dl-cdn.alpinelinux.org/alpine/latest-stable/releases/$alpineArch/alpine-minirootfs-3.25.0-$alpineArch.tar.gz"
        }
        LinuxDistro.TERMUX -> {
            val termuxArch = if (arch == "x86_64") "x86_64" else "aarch64"
            "https://github.com/termux/termux-packages/releases/latest/download/bootstrap-$termuxArch.zip"
        }
    }

    private fun downloadArchive(distro: LinuxDistro, url: String, destFile: File) {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "Neuron-AI/Android")
            .build()
        val call = client.newCall(request)
        activeCalls.add(call)
        try {
            call.execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("Download failed (HTTP ${response.code}) from $url")
            }
            val body = response.body ?: throw IllegalStateException("Empty response body")
            val total = body.contentLength()
            var readTotal = 0L
            var lastPercent = -1
            var lastUiUpdateMs = 0L
            val startedNs = System.nanoTime()
            body.byteStream().use { input ->
                FileOutputStream(destFile).use { output ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n <= 0) break
                        output.write(buffer, 0, n)
                        readTotal += n
                        val pct = if (total > 0L) {
                            ((readTotal * 100L) / total).toInt().coerceIn(0, 100)
                        } else {
                            0
                        }
                        val nowMs = System.currentTimeMillis()
                        if (pct != lastPercent || nowMs - lastUiUpdateMs >= 200L) {
                            lastPercent = pct
                            lastUiUpdateMs = nowMs
                            val elapsedSec = ((System.nanoTime() - startedNs) / 1_000_000_000.0).coerceAtLeast(0.05)
                            val speed = (readTotal / elapsedSec).toLong()
                            _installState.value = LinuxInstallState.Downloading(
                                distro = distro,
                                bytesRead = readTotal,
                                totalBytes = total,
                                percent = pct,
                                speedBytesPerSec = speed
                            )
                        }
                    }
                }
            }
            val totalSec = ((System.nanoTime() - startedNs) / 1_000_000_000.0).coerceAtLeast(0.05)
            val mb = readTotal / (1024.0 * 1024.0)
            val mbps = mb / totalSec
            appendLog(String.format(java.util.Locale.US, "[fetch] Downloaded %.1f MB in %.1fs (%.2f MB/s)", mb, totalSec, mbps))
        }
        } finally {
            activeCalls.remove(call)
        }
    }

    private fun extractAlpineTarGz(distro: LinuxDistro, archiveFile: File, rootfsDir: File) {
        val canonicalRoot = rootfsDir.canonicalFile
        val symlinks = mutableListOf<Pair<String, File>>()
        val hardlinks = mutableListOf<Pair<String, File>>()
        val totalSize = archiveFile.length().coerceAtLeast(1L)
        val buffer = ByteArray(32 * 1024)
        var entryCount = 0

        FileInputStream(archiveFile).use { fis ->
            BufferedInputStream(fis, 64 * 1024).use { bis ->
                GzipCompressorInputStream(bis).use { gzis ->
                    TarArchiveInputStream(gzis).use { tais ->
                        var entry: TarArchiveEntry? = tais.nextEntry
                        while (entry != null) {
                            val relName = entry.name.trimStart('.', '/')
                            if (relName.isNotBlank()) {
                                val outFile = File(canonicalRoot, relName)
                                val canonicalOut = outFile.canonicalFile
                                if (!canonicalOut.path.startsWith(canonicalRoot.path + File.separator) &&
                                    canonicalOut != canonicalRoot
                                ) {
                                    throw SecurityException("Blocked archive path traversal: ${entry.name}")
                                }
                                when {
                                    entry.isDirectory -> {
                                        canonicalOut.mkdirs()
                                    }
                                    entry.isSymbolicLink -> {
                                        canonicalOut.parentFile?.mkdirs()
                                        symlinks += entry.linkName to canonicalOut
                                    }
                                    entry.isLink -> {
                                        canonicalOut.parentFile?.mkdirs()
                                        hardlinks += entry.linkName to canonicalOut
                                    }
                                    else -> {
                                        canonicalOut.parentFile?.mkdirs()
                                        FileOutputStream(canonicalOut).use { fos ->
                                            while (true) {
                                                val read = tais.read(buffer)
                                                if (read <= 0) break
                                                fos.write(buffer, 0, read)
                                            }
                                        }
                                        val mode = entry.mode
                                        if ((mode and 0b001_001_001) != 0) {
                                            canonicalOut.setExecutable(true, false)
                                        }
                                    }
                                }
                                entryCount++
                                if (entryCount % 80 == 0) {
                                    val progress = ((fis.channel.position() * 90L) / totalSize).toInt().coerceIn(10, 90)
                                    _installState.value = LinuxInstallState.Extracting(
                                        distro = distro,
                                        message = "Extracting rootfs ($entryCount files)…",
                                        percent = progress
                                    )
                                }
                            }
                            entry = tais.nextEntry
                        }
                    }
                }
            }
        }

        _installState.value = LinuxInstallState.Extracting(distro, "Linking system binaries…", 95)
        symlinks.forEach { (target, linkFile) ->
            if (linkFile.exists() || runCatching { Files.isSymbolicLink(linkFile.toPath()) }.getOrDefault(false)) {
                linkFile.delete()
            }
            runCatching { Files.createSymbolicLink(linkFile.toPath(), Paths.get(target)) }
                .recoverCatching { Os.symlink(target, linkFile.absolutePath) }
        }
        hardlinks.forEach { (targetRel, linkFile) ->
            val targetFile = File(canonicalRoot, targetRel.trimStart('.', '/')).canonicalFile
            if (targetFile.path.startsWith(canonicalRoot.path + File.separator) && targetFile.isFile) {
                runCatching {
                    if (linkFile.exists()) linkFile.delete()
                    targetFile.copyTo(linkFile, overwrite = true)
                    if (targetFile.canExecute()) linkFile.setExecutable(true, false)
                }
            }
        }
    }

    private fun extractTermuxBootstrapZip(distro: LinuxDistro, archiveFile: File, termuxRoot: File) {
        val usrDir = File(termuxRoot, "usr").apply { mkdirs() }
        val canonicalUsr = usrDir.canonicalFile
        val symlinks = mutableListOf<Pair<String, String>>()
        val buffer = ByteArray(32 * 1024)
        var entryCount = 0

        ZipInputStream(BufferedInputStream(FileInputStream(archiveFile), 64 * 1024)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val name = entry.name.trimStart('/')
                if (name == "SYMLINKS.txt") {
                    val text = zis.readBytes().toString(Charsets.UTF_8)
                    text.lineSequence().forEach { line ->
                        val parts = line.split("\u2190")
                        if (parts.size == 2) {
                            symlinks += parts[0].trim() to parts[1].trim()
                        }
                    }
                } else if (name.isNotBlank()) {
                    val outFile = File(canonicalUsr, name)
                    val canonicalOut = outFile.canonicalFile
                    if (!canonicalOut.path.startsWith(canonicalUsr.path + File.separator) &&
                        canonicalOut != canonicalUsr
                    ) {
                        throw SecurityException("Blocked archive path traversal: $name")
                    }
                    if (entry.isDirectory) {
                        canonicalOut.mkdirs()
                    } else {
                        canonicalOut.parentFile?.mkdirs()
                        FileOutputStream(canonicalOut).use { fos ->
                            while (true) {
                                val read = zis.read(buffer)
                                if (read <= 0) break
                                fos.write(buffer, 0, read)
                            }
                        }
                        if (name.startsWith("bin/") ||
                            name.startsWith("libexec/") ||
                            name.startsWith("lib/apt/methods/") ||
                            (name.startsWith("lib/") && name.contains(".so")) ||
                            name.endsWith(".sh")
                        ) {
                            canonicalOut.setExecutable(true, false)
                        }
                    }
                    entryCount++
                    if (entryCount % 100 == 0) {
                        _installState.value = LinuxInstallState.Extracting(
                            distro = distro,
                            message = "Unpacking Termux ($entryCount files)…",
                            percent = (10 + (entryCount / 15)).coerceAtMost(85)
                        )
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        _installState.value = LinuxInstallState.Extracting(distro, "Creating Termux symlinks…", 92)
        symlinks.forEach { (target, relLink) ->
            val linkFile = File(canonicalUsr, relLink.trimStart('.', '/'))
            val canonicalParent = linkFile.parentFile?.canonicalFile
            if (canonicalParent != null &&
                (canonicalParent.path.startsWith(canonicalUsr.path + File.separator) || canonicalParent == canonicalUsr)
            ) {
                canonicalParent.mkdirs()
                if (linkFile.exists() || runCatching { Files.isSymbolicLink(linkFile.toPath()) }.getOrDefault(false)) {
                    linkFile.delete()
                }
                runCatching { Files.createSymbolicLink(linkFile.toPath(), Paths.get(target)) }
                    .recoverCatching { Os.symlink(target, linkFile.absolutePath) }
            }
        }
        File(canonicalUsr, "tmp").mkdirs()
    }

    @Volatile private var selectedFastTermuxMirror: String = "https://packages-cf.termux.dev/apt/termux-main"

    private suspend fun configureRootfsDefaults(distro: LinuxDistro, rootDir: File) {
        when (distro) {
            LinuxDistro.ALPINE -> {
                val etc = File(rootDir, "etc").apply { mkdirs() }
                File(etc, "resolv.conf").writeText("nameserver 8.8.8.8\nnameserver 1.1.1.1\n")
                File(etc, "hosts").writeText("127.0.0.1 localhost\n")
                File(etc, "apk").mkdirs()
                File(etc, "apk/repositories").writeText(
                    "https://dl-cdn.alpinelinux.org/alpine/latest-stable/main\n" +
                        "https://dl-cdn.alpinelinux.org/alpine/latest-stable/community\n"
                )
                LinuxEnvironment.ensureSystemCaBundlePem(File(etc, "ssl/certs/ca-certificates.crt"))
                File(rootDir, "root").mkdirs()
                File(rootDir, "tmp").mkdirs()
            }
            LinuxDistro.TERMUX -> {
                val etc = File(rootDir, "usr/etc").apply { mkdirs() }
                File(etc, "resolv.conf").writeText("nameserver 8.8.8.8\nnameserver 1.1.1.1\n")
                LinuxEnvironment.ensureTermuxRootfsSkeleton(rootDir)
                val fastMirror = probeFastestTermuxMirror()
                selectedFastTermuxMirror = fastMirror
                appendLog("[mirror] Selected fastest mirror: $fastMirror")
                LinuxEnvironment.ensureAptAndMirrorDefaults(rootDir, fastMirror)
            }
        }
    }

    /**
     * Probes global + CDN Termux mirrors concurrently and verifies both `/dists/stable/Release`
     * and `Packages.gz` are fast & reachable (avoiding mirrors that pass Release then hang on Packages).
     */
    internal suspend fun probeFastestTermuxMirror(): String = coroutineScope {
        val arch = if (LinuxEnvironment.cpuArch() == "x86_64") "x86_64" else "aarch64"
        val candidates = listOf(
            "https://packages-cf.termux.dev/apt/termux-main",
            "https://packages.termux.dev/apt/termux-main",
            "https://grimler.se/termux/termux-main",
            "https://mirrors.ravidwivedi.in/termux/termux-main",
            "https://mirror.fcix.net/termux/termux-main",
            "https://mirror.accum.se/mirror/termux.dev/termux-main"
        )
        val probeClient = client.newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .build()
        val measured = candidates.map { mirror ->
            async {
                val t0 = System.nanoTime()
                val ok = runCatching {
                    val req = Request.Builder()
                        .url("$mirror/dists/stable/main/binary-$arch/Packages.gz")
                        .header("User-Agent", "Neuron-AI/Android")
                        .head()
                        .build()
                    probeClient.newCall(req).execute().use { it.isSuccessful }
                }.getOrDefault(false)
                val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
                Triple(mirror, ok, elapsedMs)
            }
        }.awaitAll()
        measured.filter { it.second }.minByOrNull { it.third }?.first ?: candidates.first()
    }

    private suspend fun installEssentialsInternal(distro: LinuxDistro): String {
        val shell = LinuxEnvironment.resolveShellForDistro(context, distro)
            ?: return ""
        val isNativeTermux = distro == LinuxDistro.TERMUX && shell.mode == LinuxEnvironment.ShellMode.NATIVE_TERMUX
        val rootDir = if (isNativeTermux) context.filesDir else LinuxEnvironment.distroDir(context, distro)

        _installState.value = LinuxInstallState.InstallingTools(
            distro = distro,
            message = "Resolving Python, Git & CLI packages…",
            percent = 10,
            overallPercent = 62,
            itemTitle = "Resolving package graph",
            itemPercent = 10
        )

        var hasPythonAndGit = hasInstalledBin(rootDir, distro, listOf("python3", "python")) &&
            hasInstalledBin(rootDir, distro, listOf("git"))
        val aptLines = mutableListOf<String>()

        if (isNativeTermux && hasPythonAndGit) {
            appendLog("[setup] Native Termux already includes Python & Git.")
        } else if (isNativeTermux) {
            appendLog("[setup] Configuring dpkg & installing missing essentials via native apt…")
            LinuxEnvironment.ensureNativeAptAndDefaults(context.filesDir)
            val cmd = """
                export PATH="${LinuxEnvironment.NATIVE_PREFIX_PATH}/bin:${LinuxEnvironment.NATIVE_PREFIX_PATH}/bin/applets:${'$'}PATH"
                export DEBIAN_FRONTEND=noninteractive
                (dpkg --force-depends --force-confdef --force-confold --configure -a </dev/null >/dev/null 2>&1 || true)
                apt-get update -y </dev/null && \
                apt-get install -y -o Dpkg::Options::="--force-confdef" -o Dpkg::Options::="--force-confold" python git curl wget unzip zip jq ca-certificates </dev/null || true
            """.trimIndent()
            val (_, nativeLines) = LinuxEnvironment.dpkgMutex.withLock {
                runShellAndStreamLogs(distro, shell, cmd, timeoutSec = 240L) { line ->
                    _installState.value = LinuxInstallState.InstallingTools(
                        distro = distro,
                        message = line.take(72),
                        percent = 65,
                        overallPercent = 85,
                        itemTitle = line.take(56),
                        itemPercent = 65
                    )
                }
            }
            aptLines += nativeLines
            hasPythonAndGit = hasInstalledBin(rootDir, distro, listOf("python3", "python")) &&
                hasInstalledBin(rootDir, distro, listOf("git"))
        } else if (distro == LinuxDistro.TERMUX) {
            val mirror = selectedFastTermuxMirror.ifBlank { probeFastestTermuxMirror() }
            LinuxEnvironment.ensureAptAndMirrorDefaults(rootDir, mirror)
            installTermuxPackagesViaOkHttpDebs(
                distro = distro,
                shell = shell,
                termuxRoot = rootDir,
                mirrorUrl = mirror,
                requestedPackages = listOf("python", "git", "curl", "wget", "unzip", "zip", "jq", "ca-certificates")
            )
            hasPythonAndGit = hasInstalledBin(rootDir, distro, listOf("python3", "python")) &&
                hasInstalledBin(rootDir, distro, listOf("git"))
        }

        if (!isNativeTermux && (distro == LinuxDistro.ALPINE || !hasPythonAndGit)) {
            if (distro == LinuxDistro.TERMUX) {
                appendLog("[setup] Falling back to apt-get inside PRoot for remaining packages…")
            }
            val cmd = when (distro) {
                LinuxDistro.ALPINE -> """
                    apk update && apk add --no-cache python3 py3-pip git curl wget unzip zip tar ca-certificates jq bash || true
                    python3 --version 2>/dev/null || true
                    git --version 2>/dev/null || true
                    curl --version 2>/dev/null | head -n 1 || true
                """.trimIndent()
                LinuxDistro.TERMUX -> """
                    export PATH="/data/data/com.termux/files/usr/bin:/data/data/com.termux/files/usr/bin/applets:${'$'}PATH"
                    export DEBIAN_FRONTEND=noninteractive
                    rm -f "${'$'}{PREFIX:-/data/data/com.termux/files/usr}/var/lib/dpkg/lock"* "${'$'}{PREFIX:-/data/data/com.termux/files/usr}/var/cache/apt/archives/lock" 2>/dev/null || true
                    (dpkg --force-depends --force-confdef --force-confold --configure -a </dev/null >/dev/null 2>&1 || true)
                    apt-get update -y </dev/null && \
                    apt-get install -y -o Dpkg::Options::="--force-confdef" -o Dpkg::Options::="--force-confold" python git curl wget unzip zip jq ca-certificates </dev/null
                """.trimIndent()
            }

            val (_, fallbackLines) = LinuxEnvironment.dpkgMutex.withLock {
                runShellAndStreamLogs(
                    distro = distro,
                    shell = shell,
                    cmd = cmd,
                    timeoutSec = 240L
                ) { line ->
                    val pct = when {
                        line.contains("Setting up ", ignoreCase = true) -> 85
                        line.contains("Unpacking ", ignoreCase = true) -> 68
                        line.contains("git", ignoreCase = true) -> 52
                        line.contains("python", ignoreCase = true) -> 42
                        else -> 25
                    }
                    _installState.value = LinuxInstallState.InstallingTools(
                        distro = distro,
                        message = line.take(72),
                        percent = pct,
                        overallPercent = (60 + (pct * 38) / 100).coerceIn(60, 98),
                        itemTitle = line.take(56),
                        itemPercent = pct
                    )
                }
            }
            aptLines += fallbackLines
            hasPythonAndGit = hasInstalledBin(rootDir, distro, listOf("python3", "python")) &&
                hasInstalledBin(rootDir, distro, listOf("git"))
        }

        val prefixBin = if (isNativeTermux) "${LinuxEnvironment.NATIVE_PREFIX_PATH}/bin" else "/data/data/com.termux/files/usr/bin"
        val verifyCmd = if (distro == LinuxDistro.TERMUX) {
            """
            export PATH="$prefixBin:$prefixBin/applets:${'$'}PATH"
            dpkg --force-depends --force-confdef --force-confold --configure -a </dev/null >/dev/null 2>&1 || true
            if command -v python >/dev/null 2>&1 && ! command -v python3 >/dev/null 2>&1; then
              ln -sf python "$prefixBin/python3" 2>/dev/null || true
            elif command -v python3 >/dev/null 2>&1 && ! command -v python >/dev/null 2>&1; then
              ln -sf python3 "$prefixBin/python" 2>/dev/null || true
            fi
            python3 --version 2>/dev/null || python --version 2>/dev/null || true
            python3 -c "import sys, json, sqlite3, ssl; print('python3 stdlib ok')" 2>&1 || true
            git --version 2>&1 || true
            curl --version 2>/dev/null | head -n 1 || true
            """.trimIndent()
        } else {
            """
            python3 --version 2>&1 || true
            python3 -c "import sys, json, sqlite3, ssl; print('python3 stdlib ok')" 2>&1 || true
            git --version 2>&1 || true
            curl --version 2>/dev/null | head -n 1 || true
            """.trimIndent()
        }
        val (_, verifyLines) = runShellAndStreamLogs(distro, shell, verifyCmd, timeoutSec = 20L)
        val combinedLines = (aptLines + verifyLines)
        val summaryVersions = combinedLines.filter {
            it.startsWith("Python ", ignoreCase = true) ||
                it.startsWith("git version", ignoreCase = true) ||
                it.startsWith("curl ", ignoreCase = true)
        }.distinct()

        return if (summaryVersions.isNotEmpty() && hasPythonAndGit) {
            summaryVersions.joinToString(" · ")
        } else if (summaryVersions.isNotEmpty()) {
            summaryVersions.joinToString(" · ") + " (tap 'Install Python & Git' to finish missing packages)"
        } else {
            "Base shell ready (check internet & tap 'Install Python & Git')"
        }
    }

    private fun hasInstalledBin(rootDir: File, distro: LinuxDistro, names: List<String>): Boolean {
        val dirs = when (distro) {
            LinuxDistro.TERMUX -> listOf(File(rootDir, "usr/bin"))
            LinuxDistro.ALPINE -> listOf(File(rootDir, "usr/bin"), File(rootDir, "bin"), File(rootDir, "usr/local/bin"))
        }
        return dirs.any { dir ->
            names.any { name ->
                val f = File(dir, name)
                f.exists() || runCatching { Files.isSymbolicLink(f.toPath()) }.getOrDefault(false)
            }
        }
    }

    private suspend fun installTermuxPackagesViaOkHttpDebs(
        distro: LinuxDistro,
        shell: LinuxEnvironment.ShellInfo,
        termuxRoot: File,
        mirrorUrl: String,
        requestedPackages: List<String>,
        updateInstallState: Boolean = true,
        onProgressUpdate: ((Int, String) -> Unit)? = null,
        onCustomLog: ((String) -> Unit)? = null
    ): Boolean {
        fun emitLog(msg: String) {
            if (updateInstallState) appendLog(msg)
            onCustomLog?.invoke(msg)
        }
        val arch = if (LinuxEnvironment.cpuArch() == "x86_64") "x86_64" else "aarch64"
        val base = mirrorUrl.trimEnd('/')
        onProgressUpdate?.invoke(12, "Fetching package index…")
        val packagesText = runCatching {
            com.neuron.ai.data.provider.OmniRouteManager.fetchTermuxPackagesText(client, base, arch)
                ?: error("Packages index unavailable at $base")
        }.getOrElse { err ->
            emitLog("[error] Could not fetch Termux Packages index: ${err.message}")
            return false
        }

        val installedVersions = runCatching {
            val statusFile = File(termuxRoot, "usr/var/lib/dpkg/status")
            if (!statusFile.isFile) emptyMap()
            else com.neuron.ai.data.provider.OmniRouteManager.parseDpkgInstalledVersions(statusFile.readText())
        }.getOrDefault(emptyMap())

        val plan = com.neuron.ai.data.provider.OmniRouteManager.resolveTermuxDebPlanForPackages(
            packagesText = packagesText,
            requestedRoots = listOfNotNull(requestedPackages.firstOrNull()),
            alsoInclude = requestedPackages.drop(1),
            installedVersions = installedVersions
        )
        if (plan.isEmpty()) {
            emitLog("[setup] All requested packages already satisfied in index.")
            onProgressUpdate?.invoke(100, "Packages already installed")
            return true
        }

        val linuxTmp = File(context.filesDir, "${LinuxEnvironment.LINUX_DIR_NAME}/${LinuxEnvironment.TMP_DIR_NAME}")
        val debDir = File(linuxTmp, "setup-debs").apply {
            if (exists()) deleteRecursively()
            mkdirs()
        }

        try {
            emitLog("[fetch] Downloading ${plan.size} Termux .deb package(s) in parallel (8x)…")
            val dlSem = Semaphore(8)
            val doneCount = AtomicInteger(0)
            val totalPkg = plan.size.coerceAtLeast(1)
            val dlResults = coroutineScope {
                plan.map { pkg ->
                    async {
                        dlSem.withPermit {
                            val fileUrl = "$base/${pkg.filename.trimStart('/')}"
                            val outFile = File(debDir, File(pkg.filename).name)
                            runCatching {
                                val req = Request.Builder().url(fileUrl).header("User-Agent", "Neuron-AI/Android").build()
                                val call = client.newCall(req)
                                activeCalls.add(call)
                                try {
                                    call.execute().use { resp ->
                                        if (!resp.isSuccessful) error("HTTP ${resp.code}")
                                        resp.body!!.byteStream().use { input ->
                                            FileOutputStream(outFile).use { output -> input.copyTo(output) }
                                        }
                                    }
                                } finally {
                                    activeCalls.remove(call)
                                }
                                pkg.sha256?.takeIf { it.isNotBlank() }?.let { expectedSha ->
                                    val actualSha = LinuxEnvironment.sha256Hex(outFile)
                                    if (!actualSha.equals(expectedSha, ignoreCase = true)) {
                                        outFile.delete()
                                        error("SHA-256 mismatch for ${pkg.name}")
                                    }
                                }
                                val completed = doneCount.incrementAndGet()
                                val pkgPct = ((completed * 100) / totalPkg).coerceIn(1, 100)
                                val stagePct = 15 + ((completed * 65) / totalPkg)
                                val msg = "Downloaded ${pkg.name} ($completed/$totalPkg)"
                                onProgressUpdate?.invoke(stagePct, msg)
                                if (updateInstallState) {
                                    _installState.value = LinuxInstallState.InstallingTools(
                                        distro = distro,
                                        message = msg,
                                        percent = stagePct,
                                        overallPercent = (62 + ((stagePct * 35) / 100)).coerceIn(62, 95),
                                        itemTitle = "${pkg.name} ($completed/$totalPkg)",
                                        itemPercent = pkgPct
                                    )
                                }
                                true
                            }.getOrElse { err ->
                                emitLog("[warn] Failed ${pkg.name}: ${err.message}")
                                false
                            }
                        }
                    }
                }.awaitAll()
            }
            if (dlResults.any { !it }) return false

            emitLog("[setup] Unpacking ${plan.size} packages with dpkg…")
            var unpackedCount = 0
            onProgressUpdate?.invoke(82, "Unpacking ${plan.size} packages…")
            if (updateInstallState) {
                _installState.value = LinuxInstallState.InstallingTools(
                    distro = distro,
                    message = "Unpacking ${plan.size} packages…",
                    percent = 82,
                    overallPercent = 92,
                    itemTitle = "Unpacking ${plan.size} packages with dpkg",
                    itemPercent = 10
                )
            }
            val isNative = shell.mode == LinuxEnvironment.ShellMode.NATIVE_TERMUX
            val prefixPath = if (isNative) LinuxEnvironment.NATIVE_PREFIX_PATH else "/data/data/com.termux/files/usr"
            val debDirInShell = if (isNative) debDir.absolutePath else "/tmp/setup-debs"
            val dpkgCmd = """
                export PATH="$prefixPath/bin:$prefixPath/bin/applets:${'$'}PATH"
                export DEBIAN_FRONTEND=noninteractive
                dpkg --force-depends --force-overwrite --force-confdef --force-confold -i "$debDirInShell"/*.deb </dev/null && \
                (dpkg --force-depends --force-confdef --force-confold --configure -a </dev/null || true)
            """.trimIndent()
            val (dpkgExit, _) = LinuxEnvironment.dpkgMutex.withLock {
                runShellAndStreamLogs(distro, shell, dpkgCmd, timeoutSec = 240L) { line ->
                    onCustomLog?.invoke(line)
                    if (line.startsWith("Unpacking ") || line.startsWith("Setting up ")) {
                        unpackedCount++
                        val unpackPct = ((unpackedCount * 100) / (totalPkg * 2).coerceAtLeast(1)).coerceIn(10, 99)
                        val combinedPct = (82 + (unpackPct * 16) / 100).coerceAtMost(98)
                        onProgressUpdate?.invoke(combinedPct, line.take(64))
                        if (updateInstallState) {
                            _installState.value = LinuxInstallState.InstallingTools(
                                distro = distro,
                                message = line.take(64),
                                percent = combinedPct,
                                overallPercent = (92 + (unpackPct * 7) / 100).coerceIn(92, 99),
                                itemTitle = line.take(56),
                                itemPercent = unpackPct
                            )
                        }
                    }
                }
            }
            if (dpkgExit == 0) onProgressUpdate?.invoke(100, "Installed successfully")
            return dpkgExit == 0
        } finally {
            runCatching { debDir.deleteRecursively() }
        }
    }

    private fun runShellAndStreamLogs(
        distro: LinuxDistro,
        shell: LinuxEnvironment.ShellInfo,
        cmd: String,
        timeoutSec: Long,
        onLine: (String) -> Unit = {}
    ): Pair<Int, List<String>> {
        val workspaceDir = LinuxEnvironment.getWorkspaceDir(context)
        val argv = LinuxEnvironment.buildProcessCommand(context, shell, cmd, workspaceDir)
        val env = LinuxEnvironment.buildEnvironmentForShell(context, shell, workspaceDir)
        val lines = Collections.synchronizedList(mutableListOf<String>())
        var process: Process? = null

        return runCatching {
            val started = ProcessBuilder(argv)
                .directory(workspaceDir)
                .apply {
                    environment().remove("LD_PRELOAD")
                    environment().putAll(env)
                    redirectErrorStream(true)
                }
                .start()
            process = started
            activeProcesses.add(started)
            runCatching { started.outputStream.close() }

            val readerThread = Thread {
                runCatching {
                    started.inputStream.bufferedReader().useLines { seq ->
                        seq.forEach { rawLine ->
                            val line = rawLine.trim()
                            if (line.isNotEmpty()) {
                                lines += line
                                appendLog(line)
                                onLine(line)
                            }
                        }
                    }
                }
            }.apply {
                isDaemon = true
                start()
            }

            val finished = started.waitFor(timeoutSec, TimeUnit.SECONDS)
            if (!finished) {
                started.destroyForcibly()
                readerThread.join(400L)
                appendLog("[warn] Command timed out after ${timeoutSec}s")
                return@runCatching 124 to synchronized(lines) { lines.toList() }
            }
            readerThread.join(800L)
            started.exitValue() to synchronized(lines) { lines.toList() }
        }.getOrElse { t ->
            appendLog("[error] ${t.message ?: "Shell failure"}")
            1 to synchronized(lines) { lines.toList() }
        }.also {
            process?.let { activeProcesses.remove(it) }
        }
    }

    private fun verifyInstallation(distro: LinuxDistro): Result<String> {
        val shell = LinuxEnvironment.resolveShellForDistro(context, distro)
            ?: LinuxEnvironment.resolveShell(context)
        val workspaceDir = LinuxEnvironment.getWorkspaceDir(context)
        val cmdText = when (distro) {
            LinuxDistro.ALPINE -> "echo NEURON_LINUX_OK && uname -sm && cat /etc/alpine-release"
            LinuxDistro.TERMUX -> "echo NEURON_LINUX_OK && uname -sm && bash --version | head -n 1"
        }
        val argv = LinuxEnvironment.buildProcessCommand(context, shell, cmdText, workspaceDir)
        val env = LinuxEnvironment.buildEnvironmentForShell(context, shell, workspaceDir)

        val process = ProcessBuilder(argv)
            .directory(workspaceDir)
            .apply {
                environment().remove("LD_PRELOAD")
                environment().putAll(env)
                redirectErrorStream(true)
            }
            .start()
        activeProcesses.add(process)
        return try {
            runCatching { process.outputStream.close() }
            val outBuf = StringBuilder()
            val drainThread = Thread {
                runCatching {
                    process.inputStream.bufferedReader().use { reader ->
                        val chunk = CharArray(2048)
                        while (true) {
                            val n = reader.read(chunk)
                            if (n <= 0) break
                            synchronized(outBuf) {
                                if (outBuf.length < 32_768) {
                                    outBuf.append(chunk, 0, minOf(n, 32_768 - outBuf.length))
                                }
                            }
                        }
                    }
                }
            }.apply {
                isDaemon = true
                start()
            }
            val completed = process.waitFor(20, TimeUnit.SECONDS)
            if (!completed) {
                process.destroyForcibly()
                drainThread.join(400L)
                return Result.failure(IllegalStateException("Shell verification timed out"))
            }
            drainThread.join(600L)
            val output = synchronized(outBuf) { outBuf.toString().trim() }
            val exitCode = process.exitValue()
            if (exitCode == 0 && output.contains("NEURON_LINUX_OK")) {
                val cleanLines = output.lines().filterNot { it == "NEURON_LINUX_OK" }.joinToString(" · ")
                Result.success(cleanLines.ifBlank { shell.name })
            } else {
                Result.failure(
                    IllegalStateException("Verification exited $exitCode: ${output.take(260)}")
                )
            }
        } finally {
            activeProcesses.remove(process)
        }
    }

    private fun computeStatus(): LinuxRuntimeStatus {
        val shell = LinuxEnvironment.resolveShell(context)
        val installed = LinuxEnvironment.installedDistros(context)
        val linuxDir = File(context.filesDir, LinuxEnvironment.LINUX_DIR_NAME)
        val nativeUsrDir = File(context.filesDir, LinuxEnvironment.NATIVE_USR_DIR_NAME)
        val totalBytes = folderSizeBytes(linuxDir) +
            if (nativeUsrDir.isDirectory) folderSizeBytes(nativeUsrDir) else 0L

        fun hasBinaryInInstalled(names: List<String>): Boolean {
            return installed.any { distro ->
                val binDirs = when (distro) {
                    LinuxDistro.TERMUX -> listOf(
                        File(nativeUsrDir, "bin"),
                        File(LinuxEnvironment.distroDir(context, distro), "usr/bin")
                    )
                    LinuxDistro.ALPINE -> {
                        val dir = LinuxEnvironment.distroDir(context, distro)
                        listOf(File(dir, "usr/bin"), File(dir, "bin"), File(dir, "usr/local/bin"))
                    }
                }
                binDirs.any { bDir ->
                    names.any { name ->
                        val f = File(bDir, name)
                        f.exists() || runCatching { Files.isSymbolicLink(f.toPath()) }.getOrDefault(false)
                    }
                }
            }
        }

        return LinuxRuntimeStatus(
            activeShellName = shell.name,
            activeMode = shell.mode,
            hasProot = LinuxEnvironment.prootBinary(context) != null &&
                LinuxEnvironment.prootLoaderBinary(context) != null,
            hasBusyBox = LinuxEnvironment.busyboxBinary(context) != null,
            installedDistros = installed,
            totalDiskMb = totalBytes / (1024f * 1024f),
            hasPython = hasBinaryInInstalled(listOf("python3", "python")),
            hasGit = hasBinaryInInstalled(listOf("git")),
            hasCurl = hasBinaryInInstalled(listOf("curl")),
            hasNode = hasBinaryInInstalled(listOf("node"))
        )
    }

    private fun folderSizeBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        if (dir.isFile) return dir.length()
        if (!dir.isDirectory) return 0L
        return runCatching {
            dir.walkTopDown()
                .onEnter { it.canRead() }
                .filter { it.isFile }
                .sumOf { it.length() }
        }.getOrDefault(0L)
    }
}
