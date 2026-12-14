package com.neuron.ai.data.terminal

import android.content.Context
import android.system.Os
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.log.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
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
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

sealed class LinuxInstallState {
    data object Idle : LinuxInstallState()
    data class Downloading(
        val distro: LinuxDistro,
        val bytesRead: Long,
        val totalBytes: Long,
        val percent: Int,
        val speedBytesPerSec: Long = 0L
    ) : LinuxInstallState()

    data class Extracting(
        val distro: LinuxDistro,
        val message: String,
        val percent: Int
    ) : LinuxInstallState()

    data class Verifying(val distro: LinuxDistro) : LinuxInstallState()

    data class InstallingTools(
        val distro: LinuxDistro,
        val message: String,
        val percent: Int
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
    private val logger: Logger
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)
    private var installJob: Job? = null

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .connectionPool(okhttp3.ConnectionPool(4, 2, TimeUnit.MINUTES))
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val _installState = MutableStateFlow<LinuxInstallState>(LinuxInstallState.Idle)
    val installState: StateFlow<LinuxInstallState> = _installState.asStateFlow()

    private val _runtimeStatus = MutableStateFlow(computeStatus())
    val runtimeStatus: StateFlow<LinuxRuntimeStatus> = _runtimeStatus.asStateFlow()

    private val _installLogs = MutableStateFlow<List<String>>(emptyList())
    val installLogs: StateFlow<List<String>> = _installLogs.asStateFlow()

    private fun appendLog(line: String) {
        val trimmed = line.trimEnd()
        if (trimmed.isBlank()) return
        _installLogs.value = (_installLogs.value + trimmed).takeLast(160)
    }

    fun clearLogs() {
        _installLogs.value = emptyList()
    }

    fun refreshStatus() {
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
            val dir = LinuxEnvironment.distroDir(context, distro)
            if (!File(dir, LinuxEnvironment.INSTALLED_MARKER).exists()) {
                runInstall(distro)
                return@launch
            }
            _installLogs.value = emptyList()
            appendLog("[setup] Updating CA certificates & installing Python/Git essentials…")
            configureRootfsDefaults(distro, dir)
            val summary = installEssentialsInternal(distro)
            refreshStatus()
            _installState.value = LinuxInstallState.Completed(distro, summary)
        }
    }

    fun cancelInstall() {
        installJob?.cancel()
        installJob = null
        _installState.value = LinuxInstallState.Idle
    }

    fun uninstall(distro: LinuxDistro) {
        scope.launch {
            val dir = LinuxEnvironment.distroDir(context, distro)
            runCatching { dir.deleteRecursively() }
            if (_installState.value is LinuxInstallState.Completed) {
                _installState.value = LinuxInstallState.Idle
            }
            refreshStatus()
        }
    }

    fun resetError() {
        if (_installState.value is LinuxInstallState.Error || _installState.value is LinuxInstallState.Completed) {
            _installState.value = LinuxInstallState.Idle
        }
    }

    private suspend fun runInstall(distro: LinuxDistro) {
        LinuxEnvironment.initialize(context)
        val arch = LinuxEnvironment.cpuArch()
        val hasProot = LinuxEnvironment.prootBinary(context) != null &&
            LinuxEnvironment.prootLoaderBinary(context) != null
        if (!hasProot) {
            _installState.value = LinuxInstallState.Error(
                distro = distro,
                message = "Native PRoot runtime (libproot.so) is not packaged in this APK build."
            )
            return
        }

        val url = downloadUrlFor(distro, arch)
        val archiveFile = File(context.cacheDir, "linux-${distro.id}-$arch.archive")
        val targetDir = LinuxEnvironment.distroDir(context, distro)

        try {
            _installLogs.value = emptyList()
            appendLog("[setup] Starting ${distro.displayName} ($arch) setup…")
            appendLog("[fetch] $url")
            // 1. Real OkHttp streaming download
            _installState.value = LinuxInstallState.Downloading(distro, 0L, 0L, 0, 0L)
            downloadArchive(distro, url, archiveFile)

            // 2. Clean target root and extract archive with real symlink & mode preservation
            appendLog("[extract] Preparing filesystem in ${targetDir.name}…")
            _installState.value = LinuxInstallState.Extracting(distro, "Preparing filesystem…", 5)
            if (targetDir.exists()) {
                targetDir.deleteRecursively()
            }
            targetDir.mkdirs()

            when (distro) {
                LinuxDistro.ALPINE -> extractAlpineTarGz(distro, archiveFile, targetDir)
                LinuxDistro.TERMUX -> extractTermuxBootstrapZip(distro, archiveFile, targetDir)
            }

            // 3. Configure DNS & baseline rootfs files
            appendLog("[config] Injecting DNS, CA certificates & package repositories…")
            configureRootfsDefaults(distro, targetDir)

            // Write marker tentatively so resolveShell sees this rootfs for real verification,
            // removing it if execution fails.
            val marker = File(targetDir, LinuxEnvironment.INSTALLED_MARKER)
            marker.writeText("${distro.id}\n")

            // 4. Real command execution verification (never faked)
            appendLog("[verify] Testing PRoot shell execution…")
            _installState.value = LinuxInstallState.Verifying(distro)
            val verifyResult = verifyInstallation(distro)
            if (verifyResult.isFailure) {
                runCatching { marker.delete() }
                val err = verifyResult.exceptionOrNull()?.message ?: "Shell verification failed"
                appendLog("[error] Verification failed: $err")
                _installState.value = LinuxInstallState.Error(distro, err)
                refreshStatus()
                return
            }

            val baseOutput = verifyResult.getOrThrow()
            appendLog("[verify] OK · $baseOutput")

            // 5. Auto-install Python, Git & essential CLI tools cleanly (real execution)
            val toolsSummary = installEssentialsInternal(distro)
            val finalSummary = if (toolsSummary.isNotBlank()) "$baseOutput\n$toolsSummary" else baseOutput
            appendLog("[done] Setup complete.")

            _installState.value = LinuxInstallState.Completed(distro, finalSummary)
            refreshStatus()
        } catch (ce: CancellationException) {
            appendLog("[cancelled] Installation cancelled.")
            runCatching { targetDir.deleteRecursively() }
            _installState.value = LinuxInstallState.Idle
            refreshStatus()
            throw ce
        } catch (t: Throwable) {
            logger.e("LinuxInstaller", "Failed installing ${distro.displayName}", t)
            appendLog("[error] ${t.message ?: "Installation failed"}")
            runCatching { targetDir.deleteRecursively() }
            _installState.value = LinuxInstallState.Error(
                distro = distro,
                message = t.message ?: "Installation failed"
            )
            refreshStatus()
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
        client.newCall(request).execute().use { response ->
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

    private fun configureRootfsDefaults(distro: LinuxDistro, rootDir: File) {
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
                LinuxEnvironment.ensureAptAndMirrorDefaults(rootDir, fastMirror)
            }
        }
    }

    internal fun probeFastestTermuxMirror(): String {
        val candidates = listOf(
            "https://packages.termux.dev/apt/termux-main",
            "https://grimler.se/termux/termux-main",
            "https://mirrors.cfe.re/termux/termux-main",
            "https://mirror.fcix.net/termux/termux-main"
        )
        val probeClient = client.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
        for (mirror in candidates) {
            val ok = runCatching {
                val req = Request.Builder()
                    .url("$mirror/dists/stable/Release")
                    .header("User-Agent", "Neuron-AI/Android")
                    .head()
                    .build()
                probeClient.newCall(req).execute().use { it.isSuccessful }
            }.getOrDefault(false)
            if (ok) return mirror
        }
        return candidates.first()
    }

    private fun installEssentialsInternal(distro: LinuxDistro): String {
        val shell = LinuxEnvironment.resolveShellForDistro(context, distro)
            ?: return ""
        val workspaceDir = LinuxEnvironment.getWorkspaceDir(context)

        _installState.value = LinuxInstallState.InstallingTools(
            distro = distro,
            message = "Updating package index & installing Python, Git, curl…",
            percent = 20
        )

        val cmd = when (distro) {
            LinuxDistro.ALPINE -> """
                apk update && apk add --no-cache python3 py3-pip git curl wget unzip zip tar ca-certificates jq bash || true
                python3 --version 2>/dev/null || true
                git --version 2>/dev/null || true
                curl --version 2>/dev/null | head -n 1 || true
            """.trimIndent()
            LinuxDistro.TERMUX -> """
                (DEBIAN_FRONTEND=noninteractive apt-get update -y && DEBIAN_FRONTEND=noninteractive apt-get install -y -o Dpkg::Options::="--force-confnew" python git curl wget unzip zip jq ca-certificates) || \
                (pkg update -y && pkg install -y python git curl wget unzip zip jq) || true
                python3 --version 2>/dev/null || python --version 2>/dev/null || true
                git --version 2>/dev/null || true
                curl --version 2>/dev/null | head -n 1 || true
            """.trimIndent()
        }

        val argv = LinuxEnvironment.buildProcessCommand(context, shell, cmd, workspaceDir)
        val env = LinuxEnvironment.buildEnvironmentForShell(context, shell, workspaceDir)
        val lines = mutableListOf<String>()

        return runCatching {
            val process = ProcessBuilder(argv)
                .directory(workspaceDir)
                .apply {
                    environment().remove("LD_PRELOAD")
                    environment().putAll(env)
                    redirectErrorStream(true)
                }
                .start()

            process.inputStream.bufferedReader().useLines { seq ->
                seq.forEach { rawLine ->
                    val line = rawLine.trim()
                    if (line.isNotEmpty()) {
                        lines += line
                        appendLog(line)
                        val pct = when {
                            line.contains("git", ignoreCase = true) -> 65
                            line.contains("python", ignoreCase = true) -> 50
                            line.contains("curl", ignoreCase = true) || line.contains("Unpacking", ignoreCase = true) -> 80
                            line.contains("Python 3.", ignoreCase = true) || line.contains("git version", ignoreCase = true) -> 95
                            else -> 35
                        }
                        _installState.value = LinuxInstallState.InstallingTools(
                            distro = distro,
                            message = line.take(72),
                            percent = pct
                        )
                    }
                }
            }
            val finished = process.waitFor(240, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                return@runCatching "Essentials setup timed out (base Linux shell ready)."
            }
            val summaryVersions = lines.filter {
                it.startsWith("Python ", ignoreCase = true) ||
                    it.startsWith("git version", ignoreCase = true) ||
                    it.startsWith("curl ", ignoreCase = true)
            }.distinct()
            if (summaryVersions.isNotEmpty()) {
                summaryVersions.joinToString(" · ")
            } else {
                "Base shell ready (run apt/apk later if offline)"
            }
        }.getOrElse { t ->
            logger.w("LinuxInstaller", "Essentials install note: ${t.message}")
            "Base shell ready (essentials skipped: ${t.message?.take(60)})"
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

        val output = process.inputStream.bufferedReader().use { it.readText().trim() }
        val completed = process.waitFor(20, TimeUnit.SECONDS)
        if (!completed) {
            process.destroyForcibly()
            return Result.failure(IllegalStateException("Shell verification timed out"))
        }
        val exitCode = process.exitValue()
        return if (exitCode == 0 && output.contains("NEURON_LINUX_OK")) {
            val cleanLines = output.lines().filterNot { it == "NEURON_LINUX_OK" }.joinToString(" · ")
            Result.success(cleanLines.ifBlank { shell.name })
        } else {
            Result.failure(
                IllegalStateException("Verification exited $exitCode: ${output.take(260)}")
            )
        }
    }

    private fun computeStatus(): LinuxRuntimeStatus {
        val shell = LinuxEnvironment.resolveShell(context)
        val installed = LinuxEnvironment.installedDistros(context)
        val linuxDir = File(context.filesDir, LinuxEnvironment.LINUX_DIR_NAME)
        val totalBytes = folderSizeBytes(linuxDir)

        fun hasBinaryInInstalled(names: List<String>): Boolean {
            return installed.any { distro ->
                val dir = LinuxEnvironment.distroDir(context, distro)
                val binDirs = when (distro) {
                    LinuxDistro.TERMUX -> listOf(File(dir, "usr/bin"))
                    LinuxDistro.ALPINE -> listOf(File(dir, "usr/bin"), File(dir, "bin"), File(dir, "usr/local/bin"))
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
