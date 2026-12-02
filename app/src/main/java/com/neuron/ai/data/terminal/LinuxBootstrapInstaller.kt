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
        val percent: Int
    ) : LinuxInstallState()

    data class Extracting(
        val distro: LinuxDistro,
        val message: String,
        val percent: Int
    ) : LinuxInstallState()

    data class Verifying(val distro: LinuxDistro) : LinuxInstallState()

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
    val totalDiskMb: Float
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
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val _installState = MutableStateFlow<LinuxInstallState>(LinuxInstallState.Idle)
    val installState: StateFlow<LinuxInstallState> = _installState.asStateFlow()

    private val _runtimeStatus = MutableStateFlow(computeStatus())
    val runtimeStatus: StateFlow<LinuxRuntimeStatus> = _runtimeStatus.asStateFlow()

    fun refreshStatus() {
        _runtimeStatus.value = computeStatus()
    }

    fun install(distro: LinuxDistro) {
        if (installJob?.isActive == true) return
        installJob = scope.launch {
            runInstall(distro)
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
            // 1. Real OkHttp streaming download
            _installState.value = LinuxInstallState.Downloading(distro, 0L, 0L, 0)
            downloadArchive(distro, url, archiveFile)

            // 2. Clean target root and extract archive with real symlink & mode preservation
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
            configureRootfsDefaults(distro, targetDir)

            // Write marker tentatively so resolveShell sees this rootfs for real verification,
            // removing it if execution fails.
            val marker = File(targetDir, LinuxEnvironment.INSTALLED_MARKER)
            marker.writeText("${distro.id}\n")

            // 4. Real command execution verification (never faked)
            _installState.value = LinuxInstallState.Verifying(distro)
            val verifyResult = verifyInstallation(distro)
            if (verifyResult.isFailure) {
                runCatching { marker.delete() }
                val err = verifyResult.exceptionOrNull()?.message ?: "Shell verification failed"
                _installState.value = LinuxInstallState.Error(distro, err)
                refreshStatus()
                return
            }

            val output = verifyResult.getOrThrow()
            _installState.value = LinuxInstallState.Completed(distro, output)
            refreshStatus()
        } catch (ce: CancellationException) {
            runCatching { targetDir.deleteRecursively() }
            _installState.value = LinuxInstallState.Idle
            refreshStatus()
            throw ce
        } catch (t: Throwable) {
            logger.e("LinuxInstaller", "Failed installing ${distro.displayName}", t)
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
            "https://dl-cdn.alpinelinux.org/alpine/v3.20/releases/$alpineArch/alpine-minirootfs-3.20.3-$alpineArch.tar.gz"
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
            body.byteStream().use { input ->
                FileOutputStream(destFile).use { output ->
                    val buffer = ByteArray(64 * 1024)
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
                        if (pct != lastPercent || readTotal % (512 * 1024) == 0L) {
                            lastPercent = pct
                            _installState.value = LinuxInstallState.Downloading(
                                distro = distro,
                                bytesRead = readTotal,
                                totalBytes = total,
                                percent = pct
                            )
                        }
                    }
                }
            }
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
                File(rootDir, "root").mkdirs()
                File(rootDir, "tmp").mkdirs()
            }
            LinuxDistro.TERMUX -> {
                val etc = File(rootDir, "usr/etc").apply { mkdirs() }
                File(etc, "resolv.conf").writeText("nameserver 8.8.8.8\nnameserver 1.1.1.1\n")
                LinuxEnvironment.ensureTermuxRootfsSkeleton(rootDir)
            }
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
        return LinuxRuntimeStatus(
            activeShellName = shell.name,
            activeMode = shell.mode,
            hasProot = LinuxEnvironment.prootBinary(context) != null &&
                LinuxEnvironment.prootLoaderBinary(context) != null,
            hasBusyBox = LinuxEnvironment.busyboxBinary(context) != null,
            installedDistros = installed,
            totalDiskMb = totalBytes / (1024f * 1024f)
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
