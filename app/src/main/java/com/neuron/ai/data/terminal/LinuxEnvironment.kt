package com.neuron.ai.data.terminal

import android.content.Context
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.nio.file.Files
import java.nio.file.Paths
import java.security.KeyStore
import java.util.Base64
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/** Supported downloadable rootfs environments for Neuron's inbuilt Linux shell. */
enum class LinuxDistro(
    val id: String,
    val displayName: String,
    val subtitle: String,
    val approxSizeLabel: String
) {
    ALPINE(
        id = "alpine",
        displayName = "Alpine Linux 3.20",
        subtitle = "apk package manager · python3 · git · bash",
        approxSizeLabel = "~3.3 MB"
    ),
    TERMUX(
        id = "termux",
        displayName = "Termux Bootstrap",
        subtitle = "pkg / apt · bash · coreutils · python3 · git · curl",
        approxSizeLabel = "~32 MB archive · ~160 MB unpacked"
    )
}

/**
 * Real inbuilt Linux & Termux runtime for Neuron AI.
 *
 * Execution hierarchy:
 * 1. System-installed Termux app (`/data/data/com.termux/files/usr/bin/bash`) if user installed it.
 * 2. Inbuilt PRoot + downloaded Termux Bootstrap (`filesDir/linux/termux/usr` bound via `libproot.so`).
 * 3. Inbuilt PRoot + downloaded Alpine Linux rootfs (`filesDir/linux/alpine` bound via `libproot.so`).
 * 4. Inbuilt static BusyBox (`nativeLibraryDir/libbusybox.so sh`) — zero-download POSIX shell.
 * 5. Android system shell (`/system/bin/sh` or `/bin/sh`) fallback.
 *
 * Uses zero stub/mock scripts: every binary executed is either an APK-extracted native
 * executable under `nativeLibraryDir` (permitted under targetSdk 34 W^X policy) or run
 * through PRoot's unbundled loader (`PROOT_LOADER`).
 */
object LinuxEnvironment {

    const val LINUX_DIR_NAME = "linux"
    const val ALPINE_DIR_NAME = "alpine"
    const val TERMUX_DIR_NAME = "termux"
    const val HOME_DIR_NAME = "home"
    const val WORKSPACE_DIR_NAME = "workspace"
    const val TMP_DIR_NAME = "tmp"
    const val PROOT_LIBS_DIR_NAME = "proot-libs"
    const val BB_BIN_DIR_NAME = "bb-bin"
    const val INSTALLED_MARKER = ".neuron_installed"
    const val NATIVE_USR_DIR_NAME = "usr"
    const val NATIVE_INSTALLED_MARKER = ".neuron_native_termux"
    const val NATIVE_PACKAGE_NAME = "com.neuron.ai"
    const val NATIVE_PREFIX_PATH = "/data/data/$NATIVE_PACKAGE_NAME/files/usr"
    const val NATIVE_HOME_PATH = "/data/data/$NATIVE_PACKAGE_NAME/files/home"
    const val NATIVE_BOOTSTRAP_BASE_URL =
        "https://github.com/MythroniX24/neuron-termux-repo/releases/latest/download"
    const val NATIVE_APT_REPO_URL = "https://mythronix24.github.io/neuron-termux-repo"

    /** Serializes `dpkg` and `apt-get` package mutations across installers so locks never collide. */
    internal val dpkgMutex = Mutex()

    /** Computes lowercase hex SHA-256 digest of [file] in 64 KB buffered chunks. */
    internal fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        FileInputStream(file).use { fis ->
            while (true) {
                val n = fis.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private val VERSIONED_LIB_REGEX = Regex("""\blib(?:talloc|busybox)\.so(?:\.\d+)+\b""")

    enum class ShellMode {
        NATIVE_TERMUX,
        SYSTEM_TERMUX_APP,
        INBUILT_PROOT_TERMUX,
        INBUILT_PROOT_ALPINE,
        INBUILT_BUSYBOX,
        SYSTEM_FALLBACK
    }

    data class ShellInfo(
        val path: String,
        val name: String,
        val mode: ShellMode,
        val isTermuxOrLinux: Boolean,
        val prefixDir: File? = null,
        val rootfsDir: File? = null,
        val prootBinary: File? = null,
        val prootLoader: File? = null,
        val prootLoader32: File? = null,
        val busyboxBinary: File? = null
    )

    fun cpuArch(): String {
        val abis = Build.SUPPORTED_ABIS ?: emptyArray()
        return when {
            abis.any { it.contains("arm64") || it.contains("aarch64") } -> "aarch64"
            abis.any { it.contains("x86_64") } -> "x86_64"
            else -> System.getProperty("os.arch")?.lowercase()?.let {
                if (it.contains("x86_64") || it.contains("amd64")) "x86_64" else "aarch64"
            } ?: "aarch64"
        }
    }

    fun prootBinary(context: Context?): File? =
        nativeBin(context, "libproot.so")

    fun prootLoaderBinary(context: Context?): File? =
        nativeBin(context, "libproot-loader.so")

    fun prootLoader32Binary(context: Context?): File? =
        nativeBin(context, "libproot-loader32.so")

    fun busyboxBinary(context: Context?): File? =
        nativeBin(context, "libbusybox.so")

    fun busyboxCoreBinary(context: Context?): File? =
        nativeBin(context, "libbbcore.so")

    private fun nativeBin(context: Context?, name: String): File? {
        val dir = context?.applicationInfo?.nativeLibraryDir ?: return null
        val file = File(dir, name)
        return file.takeIf { it.isFile && it.canExecute() }
    }

    /**
     * Checks regular files AND symlinks whose targets are in-rootfs paths (for example
     * Alpine's `bin/sh -> /bin/busybox`, which appears broken to host `File.isFile()`).
     */
    internal fun isFileOrSymlink(file: File): Boolean =
        file.isFile || runCatching { Files.isSymbolicLink(file.toPath()) }.getOrDefault(false)

    fun isNativeTermuxInstalled(context: Context): Boolean {
        val usrDir = File(context.filesDir, NATIVE_USR_DIR_NAME)
        val marker = File(usrDir, NATIVE_INSTALLED_MARKER)
        val bash = File(usrDir, "bin/bash")
        val sh = File(usrDir, "bin/sh")
        return marker.isFile && (bash.canExecute() || sh.canExecute())
    }

    fun isDistroInstalled(context: Context, distro: LinuxDistro): Boolean {
        if (distro == LinuxDistro.TERMUX && isNativeTermuxInstalled(context)) return true
        return isDistroInstalledInRoot(File(context.filesDir, LINUX_DIR_NAME), distro)
    }

    internal fun isDistroInstalledInRoot(linuxDir: File, distro: LinuxDistro): Boolean {
        return when (distro) {
            LinuxDistro.TERMUX -> {
                val termuxRoot = File(linuxDir, TERMUX_DIR_NAME)
                val marker = File(termuxRoot, INSTALLED_MARKER)
                val bash = File(termuxRoot, "usr/bin/bash")
                val sh = File(termuxRoot, "usr/bin/sh")
                marker.isFile && (isFileOrSymlink(bash) || isFileOrSymlink(sh))
            }
            LinuxDistro.ALPINE -> {
                val alpineRoot = File(linuxDir, ALPINE_DIR_NAME)
                val marker = File(alpineRoot, INSTALLED_MARKER)
                val sh = File(alpineRoot, "bin/sh")
                val busybox = File(alpineRoot, "bin/busybox")
                val release = File(alpineRoot, "etc/alpine-release")
                marker.isFile && isFileOrSymlink(sh) && (isFileOrSymlink(busybox) || release.isFile)
            }
        }
    }

    fun installedDistros(context: Context): List<LinuxDistro> =
        LinuxDistro.entries.filter { isDistroInstalled(context, it) }

    fun distroDir(context: Context, distro: LinuxDistro): File {
        val linuxDir = File(context.filesDir, LINUX_DIR_NAME)
        return when (distro) {
            LinuxDistro.TERMUX -> File(linuxDir, TERMUX_DIR_NAME)
            LinuxDistro.ALPINE -> File(linuxDir, ALPINE_DIR_NAME)
        }
    }

    fun preferredDistro(context: Context): LinuxDistro? {
        if (isDistroInstalled(context, LinuxDistro.TERMUX)) return LinuxDistro.TERMUX
        if (isDistroInstalled(context, LinuxDistro.ALPINE)) return LinuxDistro.ALPINE
        return null
    }

    /**
     * Resolves the [ShellInfo] specifically for [distro] when installed alongside PRoot,
     * independent of whichever other distro is active by priority.
     */
    fun resolveShellForDistro(context: Context?, distro: LinuxDistro): ShellInfo? {
        if (context == null) return null
        if (distro == LinuxDistro.TERMUX && isNativeTermuxInstalled(context)) {
            val usrDir = File(context.filesDir, NATIVE_USR_DIR_NAME)
            sanitizeNativeTermuxBootScripts(usrDir)
            val bash = File(usrDir, "bin/bash")
            val sh = File(usrDir, "bin/sh")
            val shellFile = if (bash.canExecute()) bash else sh
            if (shellFile.canExecute()) {
                return ShellInfo(
                    path = shellFile.absolutePath,
                    name = "Termux (Native)",
                    mode = ShellMode.NATIVE_TERMUX,
                    isTermuxOrLinux = true,
                    prefixDir = usrDir,
                    rootfsDir = context.filesDir,
                    busyboxBinary = busyboxBinary(context)
                )
            }
        }
        val proot = prootBinary(context) ?: return null
        val loader = prootLoaderBinary(context) ?: return null
        val loader32 = prootLoader32Binary(context)
        val busybox = busyboxBinary(context)
        if (!isDistroInstalled(context, distro)) return null

        return when (distro) {
            LinuxDistro.TERMUX -> {
                val termuxRoot = distroDir(context, LinuxDistro.TERMUX)
                val usrDir = File(termuxRoot, "usr")
                val shell = if (isFileOrSymlink(File(usrDir, "bin/bash"))) {
                    "/data/data/com.termux/files/usr/bin/bash"
                } else {
                    "/data/data/com.termux/files/usr/bin/sh"
                }
                ShellInfo(
                    path = shell,
                    name = "Termux (PRoot)",
                    mode = ShellMode.INBUILT_PROOT_TERMUX,
                    isTermuxOrLinux = true,
                    prefixDir = usrDir,
                    rootfsDir = termuxRoot,
                    prootBinary = proot,
                    prootLoader = loader,
                    prootLoader32 = loader32,
                    busyboxBinary = busybox
                )
            }
            LinuxDistro.ALPINE -> {
                val alpineRoot = distroDir(context, LinuxDistro.ALPINE)
                val shell = if (isFileOrSymlink(File(alpineRoot, "bin/bash"))) "/bin/bash" else "/bin/sh"
                ShellInfo(
                    path = shell,
                    name = "Alpine Linux (PRoot)",
                    mode = ShellMode.INBUILT_PROOT_ALPINE,
                    isTermuxOrLinux = true,
                    prefixDir = File(alpineRoot, "usr"),
                    rootfsDir = alpineRoot,
                    prootBinary = proot,
                    prootLoader = loader,
                    prootLoader32 = loader32,
                    busyboxBinary = busybox
                )
            }
        }
    }

    /**
     * Resolves the best real shell available on this device/runtime.
     */
    fun resolveShell(context: Context?): ShellInfo {
        if (context != null) {
            val busybox = busyboxBinary(context)

            // 1. Native AntiGem-style Termux (ZERO PRoot) or Inbuilt PRoot Termux
            resolveShellForDistro(context, LinuxDistro.TERMUX)?.let { return it }

            // 2. Inbuilt PRoot + downloaded Alpine Linux rootfs
            resolveShellForDistro(context, LinuxDistro.ALPINE)?.let { return it }

            // 3. External Termux app if installed on device
            val extPrefix = File("/data/data/com.termux/files/usr")
            val extBash = File(extPrefix, "bin/bash")
            if (extBash.canExecute()) {
                return ShellInfo(
                    path = extBash.absolutePath,
                    name = "Termux App",
                    mode = ShellMode.SYSTEM_TERMUX_APP,
                    isTermuxOrLinux = true,
                    prefixDir = extPrefix,
                    busyboxBinary = busybox
                )
            }

            // 4. Built-in static BusyBox inside nativeLibraryDir (zero downloads needed)
            if (busybox != null) {
                return ShellInfo(
                    path = busybox.absolutePath,
                    name = "BusyBox Shell",
                    mode = ShellMode.INBUILT_BUSYBOX,
                    isTermuxOrLinux = true,
                    prefixDir = File(context.filesDir, LINUX_DIR_NAME),
                    busyboxBinary = busybox
                )
            }
        }

        // 5. Fallback: Android / Host POSIX shell
        val sysSh = File("/system/bin/sh")
        val fallbackPath = if (sysSh.exists()) sysSh.absolutePath else "/bin/sh"
        val isHostShell = !sysSh.exists() && File("/bin/sh").exists()
        return ShellInfo(
            path = fallbackPath,
            name = if (isHostShell) "POSIX sh" else "Android sh",
            mode = ShellMode.SYSTEM_FALLBACK,
            isTermuxOrLinux = isHostShell
        )
    }

    /**
     * Ensures base directories, isolated PRoot runtime lib symlinks, and BusyBox applet symlinks exist.
     */
    fun initialize(context: Context): ShellInfo {
        val filesDir = context.filesDir
        val linuxDir = File(filesDir, LINUX_DIR_NAME).apply { if (!exists()) mkdirs() }
        File(linuxDir, TMP_DIR_NAME).apply { if (!exists()) mkdirs() }
        val etcDir = File(linuxDir, "etc").apply { if (!exists()) mkdirs() }
        File(filesDir, HOME_DIR_NAME).apply { if (!exists()) mkdirs() }
        File(filesDir, WORKSPACE_DIR_NAME).apply { if (!exists()) mkdirs() }

        ensureDefaultResolvAndHosts(etcDir)

        val nativeLibDir = context.applicationInfo?.nativeLibraryDir.orEmpty()
        if (nativeLibDir.isNotBlank()) {
            ensureRuntimeLinks(linuxDir, nativeLibDir)
        }

        val busybox = busyboxBinary(context)
        if (busybox != null) {
            ensureBusyboxApplets(linuxDir, busybox)
        }

        return resolveShell(context)
    }

    private fun ensureDefaultResolvAndHosts(etcDir: File): Pair<File, File> {
        etcDir.mkdirs()
        val resolv = File(etcDir, "resolv.conf")
        if (!resolv.exists()) {
            runCatching { resolv.writeText("nameserver 8.8.8.8\nnameserver 1.1.1.1\n") }
        }
        val hosts = File(etcDir, "hosts")
        if (!hosts.exists()) {
            runCatching { hosts.writeText("127.0.0.1 localhost\n") }
        }
        return resolv to hosts
    }

    internal fun ensureSymlink(target: File, linkFile: File): Boolean {
        linkFile.parentFile?.mkdirs()
        val desired = target.absolutePath
        val existingTarget = runCatching {
            if (Files.isSymbolicLink(linkFile.toPath())) {
                Files.readSymbolicLink(linkFile.toPath()).toString()
            } else null
        }.getOrNull()
        if (existingTarget == desired) return true

        if (linkFile.exists() || runCatching { Files.isSymbolicLink(linkFile.toPath()) }.getOrDefault(false)) {
            runCatching { linkFile.delete() }
        }
        return runCatching {
            Files.createSymbolicLink(linkFile.toPath(), Paths.get(desired))
            true
        }.getOrElse {
            runCatching {
                android.system.Os.symlink(desired, linkFile.absolutePath)
                true
            }.getOrDefault(false)
        }
    }

    /**
     * Scans the leading ELF dynamic string table bytes for versioned SONAME references
     * such as `libtalloc.so.2` or `libbusybox.so.1.38.0` so runtime symlinks stay resilient
     * across upstream Termux package version bumps without needing patchelf mutations.
     */
    internal fun scanNeededVersionedLibs(elfFile: File): Set<String> {
        if (!elfFile.isFile) return emptySet()
        return runCatching {
            val maxRead = minOf(elfFile.length(), 256L * 1024L).toInt()
            val buf = ByteArray(maxRead)
            elfFile.inputStream().use { input ->
                var offset = 0
                while (offset < maxRead) {
                    val n = input.read(buf, offset, maxRead - offset)
                    if (n <= 0) break
                    offset += n
                }
                val text = String(buf, 0, offset, Charsets.ISO_8859_1)
                VERSIONED_LIB_REGEX.findAll(text).mapTo(linkedSetOf()) { it.value }
            }
        }.getOrDefault(emptySet())
    }

    /**
     * Builds an isolated library directory (`filesDir/linux/proot-libs`) containing ONLY
     * PRoot and BusyBox dependencies (`libtalloc.so.2`, `libandroid-shmem.so`,
     * `libbusybox.so.<ver>`, `libandroid-selinux.so`, `libpcre2-8.so`), never exposing
     * app NDK `libc++_shared.so` / `libggml*.so` into child processes.
     */
    internal fun ensureRuntimeLinks(linuxDir: File, nativeLibDir: String): File {
        val libsDir = File(linuxDir, PROOT_LIBS_DIR_NAME).apply { mkdirs() }
        val nativeDir = File(nativeLibDir)

        val talloc = File(nativeDir, "libtalloc.so")
        if (talloc.isFile) {
            ensureSymlink(talloc, File(libsDir, "libtalloc.so"))
            val tallocVersioned = scanNeededVersionedLibs(File(nativeDir, "libproot.so"))
                .filter { it.startsWith("libtalloc.so.") }
                .ifEmpty { listOf("libtalloc.so.2") }
            tallocVersioned.forEach { soname -> ensureSymlink(talloc, File(libsDir, soname)) }
        }

        val shmem = File(nativeDir, "libandroid-shmem.so")
        if (shmem.isFile) ensureSymlink(shmem, File(libsDir, "libandroid-shmem.so"))

        val proot = File(nativeDir, "libproot.so")
        if (proot.isFile) ensureSymlink(proot, File(libsDir, "libproot.so"))

        val bbCore = File(nativeDir, "libbbcore.so")
        val bbBin = File(nativeDir, "libbusybox.so")
        if (bbCore.isFile) {
            ensureSymlink(bbCore, File(libsDir, "libbbcore.so"))
            val bbVersioned = scanNeededVersionedLibs(bbBin)
                .filter { it.startsWith("libbusybox.so.") }
            bbVersioned.forEach { soname -> ensureSymlink(bbCore, File(libsDir, soname)) }
        }

        val selinux = File(nativeDir, "libandroid-selinux.so")
        if (selinux.isFile) ensureSymlink(selinux, File(libsDir, "libandroid-selinux.so"))

        val pcre2 = File(nativeDir, "libpcre2-8.so")
        if (pcre2.isFile) ensureSymlink(pcre2, File(libsDir, "libpcre2-8.so"))

        return libsDir
    }

    internal fun ensureBusyboxApplets(linuxDir: File, busyboxTarget: File): File {
        val bbBin = File(linuxDir, BB_BIN_DIR_NAME).apply { mkdirs() }
        COMMON_BUSYBOX_APPLETS.forEach { applet ->
            ensureSymlink(busyboxTarget, File(bbBin, applet))
        }
        return File(bbBin, "sh")
    }

    internal fun ensureTermuxRootfsSkeleton(
        termuxRoot: File,
        mountDirs: List<File> = emptyList()
    ): File {
        val rootfs = File(termuxRoot, "rootfs").apply { mkdirs() }
        listOf(
            "data/data/com.termux/files/usr",
            "data/data/com.termux/files/home",
            "etc",
            "tmp",
            "workspace",
            "dev",
            "proc",
            "sys",
            "system",
            "vendor",
            "apex",
            "apex/com.android.runtime",
            "apex/com.android.art",
            "apex/com.android.i18n",
            "apex/com.android.tzdata",
            "apex/com.android.conscrypt",
            "apex/com.android.resolv",
            "linkerconfig",
            "sdcard"
        ).forEach { rel ->
            File(rootfs, rel).mkdirs()
        }
        val etc = File(rootfs, "etc")
        if (!File(etc, "resolv.conf").exists()) {
            runCatching { File(etc, "resolv.conf").createNewFile() }
        }
        if (!File(etc, "hosts").exists()) {
            runCatching { File(etc, "hosts").createNewFile() }
        }
        val ldCfg = File(rootfs, "linkerconfig/ld.config.txt")
        if (!ldCfg.exists()) {
            runCatching { ldCfg.createNewFile() }
        }
        mountDirs.forEach { dir ->
            val rel = dir.absolutePath.trimStart('/')
            if (rel.isNotBlank()) {
                runCatching { File(rootfs, rel).mkdirs() }
            }
        }
        val hostLdConfig = File("/linkerconfig/ld.config.txt")
        if (!hostLdConfig.exists()) {
            // handled cleanly below
        }
        val usrTmp = File(termuxRoot, "usr/tmp")
        if (!usrTmp.exists()) runCatching { usrTmp.mkdirs() }
        val guestTermuxCache = File(rootfs, "data/data/com.termux/cache/apt/archives/partial")
        if (!guestTermuxCache.exists()) runCatching { guestTermuxCache.mkdirs() }
        val usrAptArchives = File(termuxRoot, "usr/var/cache/apt/archives/partial")
        if (!usrAptArchives.exists()) runCatching { usrAptArchives.mkdirs() }
        val usrAptLists = File(termuxRoot, "usr/var/lib/apt/lists/partial")
        if (!usrAptLists.exists()) runCatching { usrAptLists.mkdirs() }
        val dpkgUpdates = File(termuxRoot, "usr/var/lib/dpkg/updates")
        if (!dpkgUpdates.exists()) runCatching { dpkgUpdates.mkdirs() }
        return rootfs
    }

    /**
     * Generates/refreshes a PEM CA bundle from Android's trusted root CAs if [targetPem] is missing or tiny,
     * so `curl`, `apt`, `python3`/`pip`, `git`, and `node`/`npm` inside PRoot trust HTTPS certificates reliably.
     */
    fun ensureSystemCaBundlePem(targetPem: File): Boolean = runCatching {
        if (targetPem.isFile && targetPem.length() > 4096L) return@runCatching true
        targetPem.parentFile?.mkdirs()
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(null as KeyStore?)
        val x509 = tmf.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
            ?: return@runCatching false
        val certs = x509.acceptedIssuers
        if (certs.isNullOrEmpty()) return@runCatching false
        val pem = buildString {
            val encoder = java.util.Base64.getMimeEncoder(64, byteArrayOf('\n'.code.toByte()))
            certs.forEach { cert ->
                val b64 = encoder.encodeToString(cert.encoded)
                append("-----BEGIN CERTIFICATE-----\n")
                append(b64.trim()).append('\n')
                append("-----END CERTIFICATE-----\n")
            }
        }
        targetPem.writeText(pem)
        true
    }.getOrDefault(false)

    @Volatile
    private var nativeBootScriptsSanitized = false

    /** Rewrites legacy `/data/data/com.termux/files` paths inside native `com.neuron.ai` shell boot scripts. */
    internal fun sanitizeNativeTermuxBootScripts(usrDir: File) {
        if (nativeBootScriptsSanitized || !usrDir.isDirectory) return
        nativeBootScriptsSanitized = true
        val targets = listOf(
            File(usrDir, "etc/profile.d/init-termux-properties.sh"),
            File(usrDir, "etc/motd.sh"),
            File(usrDir, "etc/termux-login.sh")
        )
        targets.forEach { script ->
            if (!script.isFile) return@forEach
            runCatching {
                val orig = script.readText()
                if (orig.contains("/data/data/com.termux/files")) {
                    val patched = orig
                        .replace("/data/data/com.termux/files/usr", NATIVE_PREFIX_PATH)
                        .replace("/data/data/com.termux/files/home", NATIVE_HOME_PATH)
                    script.writeText(patched)
                }
            }
        }
    }

    /**
     * Configures DNS, TLS CA bundle, APT config & sources for native `com.neuron.ai` Termux
     * without PRoot (`PREFIX=/data/data/com.neuron.ai/files/usr`).
     */
    fun ensureNativeAptAndDefaults(
        filesDir: File,
        repoUrl: String = NATIVE_APT_REPO_URL
    ) {
        val usr = File(filesDir, NATIVE_USR_DIR_NAME).apply { mkdirs() }
        val home = File(filesDir, HOME_DIR_NAME).apply { mkdirs() }
        File(usr, "tmp").mkdirs()
        val etc = File(usr, "etc").apply { mkdirs() }
        val resolv = File(etc, "resolv.conf")
        runCatching { resolv.writeText("nameserver 8.8.8.8\nnameserver 1.1.1.1\n") }
        val hosts = File(etc, "hosts")
        if (!hosts.exists()) {
            runCatching { hosts.writeText("127.0.0.1 localhost\n") }
        }
        val tlsDir = File(etc, "tls").apply { mkdirs() }
        ensureSystemCaBundlePem(File(tlsDir, "cert.pem"))
        sanitizeNativeTermuxBootScripts(usr)

        listOf(
            File(usr, "var/cache/apt/archives/partial"),
            File(usr, "var/lib/apt/lists/partial"),
            File(usr, "var/lib/dpkg/updates"),
            File(usr, "var/lib/dpkg/info"),
            File(usr, "var/log/apt"),
            File(home, ".npm-global/bin"),
            File(home, ".cache")
        ).forEach { runCatching { it.mkdirs() } }

        val aptConfDir = File(etc, "apt/apt.conf.d").apply { mkdirs() }
        runCatching {
            File(aptConfDir, "99neuron").writeText(
                """
                APT::Sandbox::User "";
                Dir::Cache::archives "$NATIVE_PREFIX_PATH/var/cache/apt/archives";
                Acquire::AllowInsecureRepositories "true";
                Acquire::AllowDowngradeToInsecureRepositories "true";
                Acquire::Retries "3";
                Acquire::http::Timeout "25";
                Acquire::https::Timeout "25";
                Acquire::https::CaInfo "$NATIVE_PREFIX_PATH/etc/tls/cert.pem";
                """.trimIndent() + "\n"
            )
        }

        val normalizedRepo = repoUrl.trimEnd('/')
        val aptDir = File(etc, "apt").apply { mkdirs() }
        val sourcesD = File(aptDir, "sources.list.d")
        if (sourcesD.isDirectory) {
            sourcesD.listFiles()?.forEach { runCatching { it.delete() } }
        }
        runCatching {
            File(aptDir, "sources.list").writeText(
                "deb [trusted=yes] $normalizedRepo/ stable main\n"
            )
        }
        // Pin `pkg` mirror selection to our custom com.neuron.ai repository so `pkg` uses our prefix too.
        val mirrorsRoot = File(etc, "termux/mirrors").apply { mkdirs() }
        val defaultMirrorFile = File(mirrorsRoot, "default")
        runCatching {
            defaultMirrorFile.writeText(
                "# Neuron AI native Termux APT repository (com.neuron.ai)\nMAIN=\"$normalizedRepo\"\n"
            )
        }
        val chosenLink = File(etc, "termux/chosen_mirrors")
        runCatching {
            if (chosenLink.exists() || Files.isSymbolicLink(chosenLink.toPath())) {
                chosenLink.delete()
            }
            Files.createSymbolicLink(chosenLink.toPath(), defaultMirrorFile.toPath())
        }
    }

    /**
     * Configures Termux APT sandbox flags, timeouts, `sources.list`, and `chosen_mirrors` symlink
     * using [mirrorUrl] so `apt-get` and `pkg` work inside PRoot without mirror-selector rejections.
     */
    fun ensureAptAndMirrorDefaults(termuxRoot: File, mirrorUrl: String) {
        val usr = File(termuxRoot, "usr").takeIf { it.isDirectory } ?: return
        val tlsDir = File(usr, "etc/tls").apply { mkdirs() }
        ensureSystemCaBundlePem(File(tlsDir, "cert.pem"))

        // Ensure APT & dpkg runtime directories exist so apt-get never aborts with missing partial dirs
        listOf(
            File(usr, "var/cache/apt/archives/partial"),
            File(usr, "var/lib/apt/lists/partial"),
            File(usr, "var/lib/dpkg/updates"),
            File(usr, "var/log/apt"),
            File(termuxRoot, "rootfs/data/data/com.termux/cache/apt/archives/partial")
        ).forEach { dir -> runCatching { dir.mkdirs() } }

        val aptConfDir = File(usr, "etc/apt/apt.conf.d").apply { mkdirs() }
        runCatching {
            File(aptConfDir, "99neuron").writeText(
                """
                APT::Sandbox::User "";
                Dir::Cache::archives "/data/data/com.termux/files/usr/var/cache/apt/archives";
                Acquire::AllowInsecureRepositories "true";
                Acquire::AllowDowngradeToInsecureRepositories "true";
                Acquire::Retries "3";
                Acquire::http::Timeout "25";
                Acquire::https::Timeout "25";
                Acquire::https::CaInfo "/data/data/com.termux/files/usr/etc/tls/cert.pem";
                """.trimIndent() + "\n"
            )
        }

        val normalizedMirror = mirrorUrl.trimEnd('/')
        val aptDir = File(usr, "etc/apt").apply { mkdirs() }
        val sourcesD = File(aptDir, "sources.list.d")
        if (sourcesD.isDirectory) {
            // Clear stale default Termux repo lists that point to broken/slow mirrors
            sourcesD.listFiles()?.forEach { runCatching { it.delete() } }
        }
        runCatching {
            File(aptDir, "sources.list").writeText(
                "deb [trusted=yes] $normalizedMirror stable main\n"
            )
        }

        val chosenLink = File(usr, "etc/termux/chosen_mirrors")
        val mirrorsDir = File(usr, "etc/termux/mirrors/all")
        if (mirrorsDir.isDirectory) {
            val host = normalizedMirror.removePrefix("https://").removePrefix("http://").substringBefore('/')
            val candidate = mirrorsDir.listFiles()?.firstOrNull { it.name.contains(host, ignoreCase = true) }
            if (candidate != null) {
                ensureSymlink(candidate, chosenLink)
            }
        }
    }

    /**
     * Builds the exact argv command list to execute [command] cleanly through the active shell.
     */
    fun buildProcessCommand(
        context: Context?,
        shellInfo: ShellInfo,
        command: String,
        workingDir: File?,
        allowExternalStorageMount: Boolean = true
    ): List<String> {
        if (context == null) {
            return listOf(shellInfo.path, "-c", command)
        }
        val filesDir = context.filesDir
        val linuxDir = File(filesDir, LINUX_DIR_NAME).apply { if (!exists()) mkdirs() }
        val homeDir = File(filesDir, HOME_DIR_NAME).apply { if (!exists()) mkdirs() }
        val tmpDir = File(linuxDir, TMP_DIR_NAME).apply { if (!exists()) mkdirs() }
        val workspaceRoot = getWorkspaceDir(context)
        val effectiveDir = workingDir?.takeIf { it.isDirectory } ?: workspaceRoot
        val (resolvFile, hostsFile) = ensureDefaultResolvAndHosts(File(linuxDir, "etc"))

        return buildProcessCommandInternal(
            linuxDir = linuxDir,
            homeDir = homeDir,
            tmpDir = tmpDir,
            workspaceRoot = workspaceRoot,
            effectiveDir = effectiveDir,
            resolvFile = resolvFile,
            hostsFile = hostsFile,
            shellInfo = shellInfo,
            command = command,
            allowExternalStorageMount = allowExternalStorageMount
        )
    }

    data class InteractiveShellSpec(
        val executablePath: String,
        val argv: Array<String>,
        val cwd: String,
        val env: Array<String>
    )

    /**
     * Resolves an interactive login shell invocation (`login` -> `bash -l`) suitable for
     * [com.termux.terminal.TerminalSession] (`libtermux.so` PTY), matching real Termux startup.
     */
    fun buildInteractiveShellSpec(
        context: Context,
        workingDir: File? = null,
        allowExternalStorageMount: Boolean = true,
        initialCommand: String? = null
    ): InteractiveShellSpec {
        initialize(context)
        val shellInfo = resolveShell(context)
        val filesDir = context.filesDir
        val linuxDir = File(filesDir, LINUX_DIR_NAME).apply { if (!exists()) mkdirs() }
        val homeDir = File(filesDir, HOME_DIR_NAME).apply { if (!exists()) mkdirs() }
        val tmpDir = File(linuxDir, TMP_DIR_NAME).apply { if (!exists()) mkdirs() }
        val (resolv, hosts) = ensureDefaultResolvAndHosts(File(linuxDir, "etc"))
        val workspaceRoot = getWorkspaceDir(context)
        val effectiveDir = workingDir?.takeIf { it.isDirectory }
            ?: if (shellInfo.mode == ShellMode.NATIVE_TERMUX) homeDir else workspaceRoot

        if (shellInfo.mode == ShellMode.NATIVE_TERMUX) {
            ensureNativeAptAndDefaults(filesDir)
        }

        val envMap = buildEnvironmentForShell(context, shellInfo, effectiveDir)
        val envArr = envMap.entries.map { (k, v) -> "$k=$v" }.toTypedArray()
        val trimmedCmd = initialCommand?.trim()?.takeIf { it.isNotEmpty() }

        return when (shellInfo.mode) {
            ShellMode.NATIVE_TERMUX -> {
                val usrDir = File(filesDir, NATIVE_USR_DIR_NAME)
                val loginFile = File(usrDir, "bin/login")
                val shFile = File(usrDir, "bin/sh")
                val bashFile = File(usrDir, "bin/bash")
                val (exe, argv) = when {
                    trimmedCmd != null && bashFile.canExecute() ->
                        bashFile.absolutePath to arrayOf("bash", "-lc", trimmedCmd)
                    trimmedCmd != null && shFile.canExecute() ->
                        shFile.absolutePath to arrayOf("sh", "-c", trimmedCmd)
                    trimmedCmd != null ->
                        shellInfo.path to arrayOf(File(shellInfo.path).name, "-lc", trimmedCmd)
                    loginFile.isFile && shFile.isFile ->
                        shFile.absolutePath to arrayOf("sh", loginFile.absolutePath)
                    bashFile.canExecute() ->
                        bashFile.absolutePath to arrayOf("-bash")
                    else ->
                        shellInfo.path to arrayOf("-${File(shellInfo.path).name}")
                }
                InteractiveShellSpec(exe, argv, effectiveDir.absolutePath, envArr)
            }

            ShellMode.INBUILT_PROOT_TERMUX -> {
                val loginPath = "/data/data/com.termux/files/usr/bin/login"
                val hasLogin = shellInfo.prefixDir?.let { File(it, "bin/login").exists() } == true
                val execTail = when {
                    trimmedCmd != null -> listOf("/data/data/com.termux/files/usr/bin/bash", "-lc", trimmedCmd)
                    hasLogin -> listOf("/data/data/com.termux/files/usr/bin/sh", loginPath)
                    else -> listOf(shellInfo.path, "-l")
                }
                val cmd = buildProcessCommandInternal(
                    linuxDir = linuxDir,
                    homeDir = homeDir,
                    tmpDir = tmpDir,
                    workspaceRoot = workspaceRoot,
                    effectiveDir = effectiveDir,
                    resolvFile = resolv,
                    hostsFile = hosts,
                    shellInfo = shellInfo,
                    command = "",
                    allowExternalStorageMount = allowExternalStorageMount,
                    execArgs = execTail
                )
                InteractiveShellSpec(cmd.first(), cmd.toTypedArray(), effectiveDir.absolutePath, envArr)
            }

            ShellMode.INBUILT_PROOT_ALPINE -> {
                val execTail = if (trimmedCmd != null) {
                    listOf(shellInfo.path, "-lc", trimmedCmd)
                } else {
                    listOf(shellInfo.path, "-l")
                }
                val cmd = buildProcessCommandInternal(
                    linuxDir = linuxDir,
                    homeDir = homeDir,
                    tmpDir = tmpDir,
                    workspaceRoot = workspaceRoot,
                    effectiveDir = effectiveDir,
                    resolvFile = resolv,
                    hostsFile = hosts,
                    shellInfo = shellInfo,
                    command = "",
                    allowExternalStorageMount = allowExternalStorageMount,
                    execArgs = execTail
                )
                InteractiveShellSpec(cmd.first(), cmd.toTypedArray(), effectiveDir.absolutePath, envArr)
            }

            ShellMode.INBUILT_BUSYBOX -> {
                val shSymlink = ensureBusyboxApplets(linuxDir, File(shellInfo.path))
                val exe = if (isFileOrSymlink(shSymlink)) shSymlink.absolutePath else "/system/bin/sh"
                val argv = if (trimmedCmd != null) arrayOf("sh", "-c", trimmedCmd) else arrayOf("sh", "-i")
                InteractiveShellSpec(exe, argv, effectiveDir.absolutePath, envArr)
            }

            ShellMode.SYSTEM_TERMUX_APP,
            ShellMode.SYSTEM_FALLBACK -> {
                val argv = if (trimmedCmd != null) {
                    arrayOf(File(shellInfo.path).name, "-lc", trimmedCmd)
                } else {
                    arrayOf(File(shellInfo.path).name, "-i")
                }
                InteractiveShellSpec(shellInfo.path, argv, effectiveDir.absolutePath, envArr)
            }
        }
    }

    internal fun buildProcessCommandInternal(
        linuxDir: File,
        homeDir: File,
        tmpDir: File,
        workspaceRoot: File,
        effectiveDir: File,
        resolvFile: File,
        hostsFile: File,
        shellInfo: ShellInfo,
        command: String,
        allowExternalStorageMount: Boolean = true,
        execArgs: List<String>? = null
    ): List<String> {
        return when (shellInfo.mode) {
            ShellMode.INBUILT_PROOT_TERMUX -> {
                val proot = shellInfo.prootBinary?.absolutePath
                val rootfsBase = shellInfo.rootfsDir
                val termuxUsr = rootfsBase?.let { File(it, "usr") }
                if (proot != null && rootfsBase != null && termuxUsr != null && termuxUsr.isDirectory) {
                    val guestRoot = ensureTermuxRootfsSkeleton(
                        termuxRoot = rootfsBase,
                        mountDirs = listOf(workspaceRoot, effectiveDir)
                    )
                    buildList {
                        add(proot)
                        add("--link2symlink")
                        // Never pass -0 for Termux PRoot: Termux pkg/apt/dpkg explicitly refuse
                        // to run under UID 0 ("disabled permanently for safety purposes").
                        add("-r"); add(guestRoot.absolutePath)
                        add("-b"); add("${termuxUsr.absolutePath}:/data/data/com.termux/files/usr")
                        add("-b"); add("${homeDir.absolutePath}:/data/data/com.termux/files/home")
                        add("-b"); add("${tmpDir.absolutePath}:/tmp")
                        add("-b"); add("${resolvFile.absolutePath}:/etc/resolv.conf")
                        add("-b"); add("${hostsFile.absolutePath}:/etc/hosts")
                        add("-b"); add("/dev")
                        add("-b"); add("/proc")
                        add("-b"); add("/sys")
                        if (File("/system").exists()) {
                            add("-b"); add("/system")
                        }
                        if (File("/vendor").exists()) {
                            add("-b"); add("/vendor")
                        }
                        // On Android 10-15 (API 29-35), /system/bin/linker64 is a symlink into
                        // /apex/com.android.runtime/bin/linker64. SELinux denies File("/apex").canRead()
                        // on untrusted_app while runtime APEX subdirs are traversable and readable,
                        // so check .exists() on the individual APEX runtime modules directly.
                        val apexModules = listOf(
                            "/apex/com.android.runtime",
                            "/apex/com.android.art",
                            "/apex/com.android.i18n",
                            "/apex/com.android.tzdata",
                            "/apex/com.android.conscrypt",
                            "/apex/com.android.resolv"
                        ).filter { File(it).exists() }
                        if (apexModules.isNotEmpty()) {
                            apexModules.forEach { mod ->
                                add("-b"); add("$mod:$mod")
                            }
                        } else if (File("/apex").exists()) {
                            add("-b"); add("/apex")
                        }
                        val hostLdConfig = File("/linkerconfig/ld.config.txt")
                        if (hostLdConfig.isFile && hostLdConfig.canRead()) {
                            add("-b"); add("${hostLdConfig.absolutePath}:/linkerconfig/ld.config.txt")
                        }
                        add("-b"); add("${workspaceRoot.absolutePath}:${workspaceRoot.absolutePath}")
                        add("-b"); add("${effectiveDir.absolutePath}:/workspace")
                        if (effectiveDir.absolutePath != workspaceRoot.absolutePath &&
                            !effectiveDir.absolutePath.startsWith(workspaceRoot.absolutePath + File.separator)
                        ) {
                            add("-b"); add("${effectiveDir.absolutePath}:${effectiveDir.absolutePath}")
                        }
                        if (allowExternalStorageMount && File("/sdcard").let { it.exists() && it.canRead() }) {
                            add("-b"); add("/sdcard")
                        }
                        add("-w"); add(effectiveDir.absolutePath)
                        if (execArgs != null) {
                            addAll(execArgs)
                        } else {
                            add(shellInfo.path)
                            add("-c")
                            add(command)
                        }
                    }
                } else {
                    listOf("/system/bin/sh", "-c", command)
                }
            }

            ShellMode.INBUILT_PROOT_ALPINE -> {
                val proot = shellInfo.prootBinary?.absolutePath
                val rootfs = shellInfo.rootfsDir
                if (proot != null && rootfs != null && rootfs.isDirectory) {
                    runCatching {
                        File(rootfs, "workspace").mkdirs()
                        File(rootfs, workspaceRoot.absolutePath.trimStart('/')).mkdirs()
                        File(rootfs, effectiveDir.absolutePath.trimStart('/')).mkdirs()
                    }
                    val hasEnvBin = isFileOrSymlink(File(rootfs, "usr/bin/env"))
                    buildList {
                        add(proot)
                        add("--link2symlink")
                        add("-0")
                        add("-r"); add(rootfs.absolutePath)
                        add("-b"); add("/dev")
                        add("-b"); add("/proc")
                        add("-b"); add("/sys")
                        add("-b"); add("${homeDir.absolutePath}:/root")
                        add("-b"); add("${workspaceRoot.absolutePath}:${workspaceRoot.absolutePath}")
                        add("-b"); add("${effectiveDir.absolutePath}:/workspace")
                        if (effectiveDir.absolutePath != workspaceRoot.absolutePath &&
                            !effectiveDir.absolutePath.startsWith(workspaceRoot.absolutePath + File.separator)
                        ) {
                            add("-b"); add("${effectiveDir.absolutePath}:${effectiveDir.absolutePath}")
                        }
                        if (allowExternalStorageMount && File("/sdcard").let { it.exists() && it.canRead() }) {
                            add("-b"); add("/sdcard")
                        }
                        add("-w"); add(effectiveDir.absolutePath)
                        if (hasEnvBin) {
                            add("/usr/bin/env")
                            add("-u"); add("LD_LIBRARY_PATH")
                            add("-u"); add("LD_PRELOAD")
                        }
                        if (execArgs != null) {
                            addAll(execArgs)
                        } else {
                            add(shellInfo.path)
                            add("-c")
                            add(command)
                        }
                    }
                } else {
                    listOf("/system/bin/sh", "-c", command)
                }
            }

            ShellMode.INBUILT_BUSYBOX -> {
                if (execArgs != null) {
                    execArgs
                } else {
                    val shSymlink = ensureBusyboxApplets(linuxDir, File(shellInfo.path))
                    if (isFileOrSymlink(shSymlink)) {
                        listOf(shSymlink.absolutePath, "-c", command)
                    } else {
                        listOf("/system/bin/sh", "-c", command)
                    }
                }
            }

            ShellMode.NATIVE_TERMUX,
            ShellMode.SYSTEM_TERMUX_APP,
            ShellMode.SYSTEM_FALLBACK -> {
                execArgs ?: listOf(shellInfo.path, "-c", command)
            }
        }
    }

    /**
     * Builds complete environment variables map for the active Linux/Termux runtime.
     */
    fun buildEnvironment(context: Context?, workingDir: File?): Map<String, String> {
        val shellInfo = resolveShell(context)
        return buildEnvironmentForShell(context, shellInfo, workingDir)
    }

    fun buildEnvironmentForShell(
        context: Context?,
        shellInfo: ShellInfo,
        workingDir: File?
    ): Map<String, String> {
        val filesDir = context?.filesDir
        val nativeLibDir = context?.applicationInfo?.nativeLibraryDir.orEmpty()
        val linuxDir = filesDir?.let { File(it, LINUX_DIR_NAME).apply { if (!exists()) mkdirs() } }
        val homeDir = filesDir?.let { File(it, HOME_DIR_NAME) } ?: workingDir ?: File("/sdcard")
        val tmpDir = linuxDir?.let { File(it, TMP_DIR_NAME).apply { if (!exists()) mkdirs() } }
            ?: File(System.getProperty("java.io.tmpdir") ?: "/tmp")
        val prootLibsDir = if (linuxDir != null && nativeLibDir.isNotBlank()) {
            ensureRuntimeLinks(linuxDir, nativeLibDir)
        } else null

        val pathElements = mutableListOf<String>()
        when (shellInfo.mode) {
            ShellMode.NATIVE_TERMUX -> {
                pathElements += "$NATIVE_HOME_PATH/.npm-global/bin"
                pathElements += "$NATIVE_HOME_PATH/.local/bin"
                pathElements += "$NATIVE_PREFIX_PATH/bin"
                pathElements += "$NATIVE_PREFIX_PATH/bin/applets"
            }
            ShellMode.INBUILT_PROOT_TERMUX -> {
                pathElements += "/data/data/com.termux/files/home/.npm-global/bin"
                pathElements += "/data/data/com.termux/files/home/.local/bin"
                pathElements += "/data/data/com.termux/files/usr/bin"
                pathElements += "/data/data/com.termux/files/usr/bin/applets"
            }
            ShellMode.INBUILT_PROOT_ALPINE -> {
                pathElements += "/root/.npm-global/bin"
                pathElements += "/root/.local/bin"
                pathElements += listOf("/usr/local/sbin", "/usr/local/bin", "/usr/sbin", "/usr/bin", "/sbin", "/bin")
            }
            ShellMode.SYSTEM_TERMUX_APP -> {
                pathElements += "/data/data/com.termux/files/usr/bin"
                pathElements += "/data/data/com.termux/files/usr/bin/applets"
            }
            ShellMode.INBUILT_BUSYBOX -> {
                linuxDir?.let { pathElements += File(it, BB_BIN_DIR_NAME).absolutePath }
            }
            ShellMode.SYSTEM_FALLBACK -> Unit
        }

        if (shellInfo.mode != ShellMode.INBUILT_PROOT_ALPINE) {
            if (nativeLibDir.isNotBlank() && shellInfo.mode == ShellMode.INBUILT_BUSYBOX) {
                pathElements += nativeLibDir
            }
            if (shellInfo.mode != ShellMode.INBUILT_PROOT_TERMUX && shellInfo.mode != ShellMode.NATIVE_TERMUX) {
                System.getenv("PATH")?.split(":")?.filter { it.isNotBlank() }?.let { pathElements.addAll(it) }
            }
            pathElements += listOf("/system/bin", "/system/xbin", "/usr/bin", "/bin")
        }

        val ldElements = mutableListOf<String>()
        when (shellInfo.mode) {
            ShellMode.NATIVE_TERMUX -> {
                ldElements += "$NATIVE_PREFIX_PATH/lib"
            }
            ShellMode.INBUILT_PROOT_TERMUX -> {
                ldElements += "/data/data/com.termux/files/usr/lib"
                prootLibsDir?.let { ldElements += it.absolutePath }
            }
            ShellMode.INBUILT_PROOT_ALPINE,
            ShellMode.INBUILT_BUSYBOX -> {
                // Isolated PRoot/BusyBox libs only — never expose host NDK libc++_shared.so.
                prootLibsDir?.let { ldElements += it.absolutePath }
            }
            ShellMode.SYSTEM_TERMUX_APP,
            ShellMode.SYSTEM_FALLBACK -> {
                System.getenv("LD_LIBRARY_PATH")?.split(":")?.filter { it.isNotBlank() }?.let { ldElements.addAll(it) }
                ldElements += listOf("/system/lib64", "/system/lib")
            }
        }

        val env = linkedMapOf(
            "HOME" to when (shellInfo.mode) {
                ShellMode.NATIVE_TERMUX -> NATIVE_HOME_PATH
                ShellMode.INBUILT_PROOT_TERMUX -> "/data/data/com.termux/files/home"
                ShellMode.INBUILT_PROOT_ALPINE -> "/root"
                else -> homeDir.absolutePath
            },
            "PATH" to pathElements.filter { it.isNotBlank() }.distinct().joinToString(":"),
            "SHELL" to shellInfo.path,
            "TERM" to "xterm-256color",
            "COLORTERM" to "truecolor",
            "NCURSES_NO_UTF8_ACS" to "1",
            "TMPDIR" to when (shellInfo.mode) {
                ShellMode.NATIVE_TERMUX -> "$NATIVE_PREFIX_PATH/tmp"
                ShellMode.INBUILT_PROOT_TERMUX,
                ShellMode.INBUILT_PROOT_ALPINE -> "/tmp"
                else -> tmpDir.absolutePath
            },
            "LANG" to "en_US.UTF-8",
            "LC_ALL" to "en_US.UTF-8",
            "HOSTNAME" to "localhost",
            "NEURON_WORKSPACE" to (workingDir?.absolutePath ?: "/workspace"),
            "NEURON_WORKSPACE_HOST" to (workingDir?.absolutePath ?: workspaceDirPathSafe(context, homeDir)),
            "PYTHONIOENCODING" to "utf-8",
            "PYTHONDONTWRITEBYTECODE" to "1"
        )

        if (shellInfo.mode == ShellMode.INBUILT_PROOT_TERMUX || shellInfo.mode == ShellMode.INBUILT_PROOT_ALPINE) {
            env["USER"] = "root"
        }

        if (shellInfo.mode == ShellMode.NATIVE_TERMUX) {
            env["PREFIX"] = NATIVE_PREFIX_PATH
            env["TERMUX_PREFIX"] = NATIVE_PREFIX_PATH
            env["TERMUX__HOME"] = NATIVE_HOME_PATH
            env["TERMUX_VERSION"] = "0.118.0"
            env["TERMUX_APP__PACKAGE_NAME"] = NATIVE_PACKAGE_NAME
            env["TERMUX_APK_RELEASE"] = "GITHUB"
            env["TERMUX_MAIN_PACKAGE_FORMAT"] = "debian"
            env["TERMUX_PKG_NO_MIRROR_SELECT"] = "1"
            val hasBash = filesDir?.let { File(it, "$NATIVE_USR_DIR_NAME/bin/bash").isFile } == true
            env["SHELL"] = if (hasBash) "$NATIVE_PREFIX_PATH/bin/bash" else "$NATIVE_PREFIX_PATH/bin/sh"
            env["DEBIAN_FRONTEND"] = "noninteractive"
            env["GIT_EXEC_PATH"] = "$NATIVE_PREFIX_PATH/libexec/git-core"
            env["GIT_TEMPLATE_DIR"] = "$NATIVE_PREFIX_PATH/share/git-core/templates"
            val caBundle = "$NATIVE_PREFIX_PATH/etc/tls/cert.pem"
            env["SSL_CERT_FILE"] = caBundle
            env["CURL_CA_BUNDLE"] = caBundle
            env["GIT_SSL_CAINFO"] = caBundle
            env["REQUESTS_CA_BUNDLE"] = caBundle
            env["PIP_CERT"] = caBundle
            env["NODE_EXTRA_CA_CERTS"] = caBundle
            val termuxExecPreload = filesDir?.let { File(it, "$NATIVE_USR_DIR_NAME/lib/libtermux-exec-ld-preload.so") }
            val termuxExecLegacy = filesDir?.let { File(it, "$NATIVE_USR_DIR_NAME/lib/libtermux-exec.so") }
            when {
                termuxExecPreload?.isFile == true ->
                    env["LD_PRELOAD"] = "$NATIVE_PREFIX_PATH/lib/libtermux-exec-ld-preload.so"
                termuxExecLegacy?.isFile == true ->
                    env["LD_PRELOAD"] = "$NATIVE_PREFIX_PATH/lib/libtermux-exec.so"
            }
            if (File("/system/etc/security/cacerts").isDirectory) {
                env["SSL_CERT_DIR"] = "/system/etc/security/cacerts"
            }
        } else if (shellInfo.mode == ShellMode.INBUILT_PROOT_TERMUX || shellInfo.mode == ShellMode.SYSTEM_TERMUX_APP) {
            env["PREFIX"] = "/data/data/com.termux/files/usr"
            env["TERMUX_PREFIX"] = "/data/data/com.termux/files/usr"
            env["TERMUX__HOME"] = "/data/data/com.termux/files/home"
            env["TERMUX_VERSION"] = "0.118.0"
            env["TERMUX_MAIN_PACKAGE_FORMAT"] = "debian"
            env["DEBIAN_FRONTEND"] = "noninteractive"
            env["GIT_EXEC_PATH"] = "/data/data/com.termux/files/usr/libexec/git-core"
            env["GIT_TEMPLATE_DIR"] = "/data/data/com.termux/files/usr/share/git-core/templates"
            val caBundle = "/data/data/com.termux/files/usr/etc/tls/cert.pem"
            env["SSL_CERT_FILE"] = caBundle
            env["CURL_CA_BUNDLE"] = caBundle
            env["GIT_SSL_CAINFO"] = caBundle
            env["REQUESTS_CA_BUNDLE"] = caBundle
            env["PIP_CERT"] = caBundle
            env["NODE_EXTRA_CA_CERTS"] = caBundle
            if (File("/system/etc/security/cacerts").isDirectory) {
                env["SSL_CERT_DIR"] = "/system/etc/security/cacerts"
            }
        } else if (shellInfo.mode == ShellMode.INBUILT_PROOT_ALPINE) {
            val alpineBundle = "/etc/ssl/certs/ca-certificates.crt"
            env["SSL_CERT_FILE"] = alpineBundle
            env["CURL_CA_BUNDLE"] = alpineBundle
            env["GIT_SSL_CAINFO"] = alpineBundle
            env["REQUESTS_CA_BUNDLE"] = alpineBundle
            env["NODE_EXTRA_CA_CERTS"] = alpineBundle
            if (File("/system/etc/security/cacerts").isDirectory) {
                env["SSL_CERT_DIR"] = "/system/etc/security/cacerts"
            }
        }

        if (ldElements.isNotEmpty()) {
            env["LD_LIBRARY_PATH"] = ldElements.filter { it.isNotBlank() }.distinct().joinToString(":")
        }

        if (shellInfo.mode == ShellMode.INBUILT_PROOT_TERMUX || shellInfo.mode == ShellMode.INBUILT_PROOT_ALPINE) {
            shellInfo.prootLoader?.let { env["PROOT_LOADER"] = it.absolutePath }
            shellInfo.prootLoader32?.let { env["PROOT_LOADER_32"] = it.absolutePath }
            env["PROOT_TMP_DIR"] = tmpDir.absolutePath
            env["PROOT_NO_SECCOMP"] = "1"
        }

        return env
    }

    fun getWorkspaceDir(context: Context): File =
        File(context.filesDir, WORKSPACE_DIR_NAME).apply { if (!exists()) mkdirs() }

    private fun workspaceDirPathSafe(context: Context?, fallback: File): String =
        context?.let { getWorkspaceDir(it).absolutePath } ?: fallback.absolutePath

    /**
     * Tier-2 lightweight compiler syntax verification for workspace files when a compatible
     * runtime (`python3`, `node`, `bash`, `php`, `ruby`) is already installed in PRoot.
     * Returns `null` when valid or runtime unavailable; returns compiler error text on failure.
     */
    suspend fun runQuickRuntimeSyntaxCheck(
        context: Context,
        hostFile: File,
        workingDir: File?
    ): String? = withContext(Dispatchers.IO) {
        if (!hostFile.isFile) return@withContext null
        val ext = hostFile.extension.lowercase()
        val (binName, buildCheckCmd) = when (ext) {
            "py", "pyw" -> "python3" to { p: String ->
                "python3 -B -c \"import py_compile,sys; py_compile.compile(sys.argv[1], doraise=True)\" $p"
            }
            "js", "mjs", "cjs" -> "node" to { p: String -> "node --check $p" }
            "sh", "bash" -> "bash" to { p: String -> "bash -n $p" }
            "php" -> "php" to { p: String -> "php -l $p" }
            "rb" -> "ruby" to { p: String -> "ruby -c $p" }
            else -> return@withContext null
        }

        val shellInfo = resolveShell(context)
        if (shellInfo.mode != ShellMode.NATIVE_TERMUX &&
            shellInfo.mode != ShellMode.INBUILT_PROOT_TERMUX &&
            shellInfo.mode != ShellMode.INBUILT_PROOT_ALPINE
        ) {
            return@withContext null
        }
        val binExists = if (shellInfo.mode == ShellMode.NATIVE_TERMUX) {
            File(context.filesDir, "$NATIVE_USR_DIR_NAME/bin/$binName").exists()
        } else {
            val distro = if (shellInfo.mode == ShellMode.INBUILT_PROOT_TERMUX) LinuxDistro.TERMUX else LinuxDistro.ALPINE
            val rootDir = distroDir(context, distro)
            File(rootDir, "usr/bin/$binName").exists() || File(rootDir, "bin/$binName").exists()
        }
        if (!binExists) {
            return@withContext null
        }

        val baseDir = workingDir?.takeIf { it.isDirectory } ?: hostFile.parentFile
        val guestPath = if (shellInfo.mode == ShellMode.NATIVE_TERMUX) {
            hostFile.absolutePath
        } else if (baseDir != null) {
            val baseCanon = runCatching { baseDir.canonicalPath }.getOrDefault(baseDir.absolutePath)
            val fileCanon = runCatching { hostFile.canonicalPath }.getOrDefault(hostFile.absolutePath)
            if (fileCanon.startsWith(baseCanon + File.separator)) {
                "/workspace/" + fileCanon.removePrefix(baseCanon + File.separator).replace('\\', '/')
            } else {
                fileCanon
            }
        } else {
            hostFile.absolutePath
        }
        val quotedPath = "'" + guestPath.replace("'", "'\"'\"'") + "'"
        val cmd = buildCheckCmd(quotedPath)

        withTimeoutOrNull(2_500L) {
            var process: Process? = null
            try {
                val argv = buildProcessCommand(
                    context = context,
                    shellInfo = shellInfo,
                    command = cmd,
                    workingDir = baseDir,
                    allowExternalStorageMount = true
                )
                val pb = ProcessBuilder(argv).redirectErrorStream(true)
                val procEnv = buildEnvironment(context, baseDir)
                if (shellInfo.mode != ShellMode.NATIVE_TERMUX &&
                    shellInfo.mode != ShellMode.SYSTEM_TERMUX_APP
                ) {
                    pb.environment().remove("LD_PRELOAD")
                }
                pb.environment().putAll(procEnv)
                if (shellInfo.mode != ShellMode.NATIVE_TERMUX &&
                    shellInfo.mode != ShellMode.SYSTEM_TERMUX_APP
                ) {
                    pb.environment().remove("LD_PRELOAD")
                }
                baseDir?.takeIf { it.isDirectory }?.let { pb.directory(it) }
                process = pb.start()
                val outBuf = StringBuilder()
                val drainThread = Thread {
                    runCatching {
                        process.inputStream.bufferedReader().use { reader ->
                            val buf = CharArray(1024)
                            while (true) {
                                val n = reader.read(buf)
                                if (n < 0) break
                                if (outBuf.length < 4096) {
                                    outBuf.append(buf, 0, minOf(n, 4096 - outBuf.length))
                                }
                            }
                        }
                    }
                }.apply { isDaemon = true; start() }
                val finished = process.waitFor(2_200L, TimeUnit.MILLISECONDS)
                if (!finished) {
                    process.destroyForcibly()
                    drainThread.join(200L)
                    return@withTimeoutOrNull null
                }
                drainThread.join(400L)
                val code = process.exitValue()
                if (code == 0) null
                else outBuf.toString().trim().take(800).ifBlank { "Syntax check failed (exit $code)" }
            } catch (_: Throwable) {
                null
            } finally {
                runCatching { process?.destroyForcibly() }
            }
        }
    }

    private val COMMON_BUSYBOX_APPLETS = listOf(
        "sh", "ash", "busybox", "ls", "cat", "cp", "mv", "rm", "mkdir", "rmdir", "touch",
        "grep", "egrep", "fgrep", "sed", "awk", "find", "xargs", "head", "tail",
        "wc", "sort", "uniq", "cut", "tr", "diff", "patch", "tar", "gzip", "gunzip",
        "bzip2", "bunzip2", "unzip", "wget", "pwd", "env", "id", "uname", "which",
        "chmod", "ln", "readlink", "basename", "dirname", "mktemp", "sleep", "ps",
        "echo", "printf", "test"
    )
}
