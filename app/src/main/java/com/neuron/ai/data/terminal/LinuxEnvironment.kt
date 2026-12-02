package com.neuron.ai.data.terminal

import android.content.Context
import android.os.Build
import java.io.File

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
        subtitle = "pkg / apt · bash · coreutils · curl",
        approxSizeLabel = "~30 MB"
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
    const val INSTALLED_MARKER = ".neuron_installed"

    enum class ShellMode {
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

    private fun nativeBin(context: Context?, name: String): File? {
        val dir = context?.applicationInfo?.nativeLibraryDir ?: return null
        val file = File(dir, name)
        return file.takeIf { it.isFile && it.canExecute() }
    }

    fun isDistroInstalled(context: Context, distro: LinuxDistro): Boolean {
        val linuxDir = File(context.filesDir, LINUX_DIR_NAME)
        return when (distro) {
            LinuxDistro.TERMUX -> {
                val termuxRoot = File(linuxDir, TERMUX_DIR_NAME)
                val marker = File(termuxRoot, INSTALLED_MARKER)
                val bash = File(termuxRoot, "usr/bin/bash")
                val sh = File(termuxRoot, "usr/bin/sh")
                marker.isFile && (bash.isFile || sh.isFile)
            }
            LinuxDistro.ALPINE -> {
                val alpineRoot = File(linuxDir, ALPINE_DIR_NAME)
                val marker = File(alpineRoot, INSTALLED_MARKER)
                val sh = File(alpineRoot, "bin/sh")
                marker.isFile && sh.isFile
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
     * Resolves the best real shell available on this device/runtime.
     */
    fun resolveShell(context: Context?): ShellInfo {
        if (context != null) {
            val proot = prootBinary(context)
            val loader = prootLoaderBinary(context)
            val loader32 = prootLoader32Binary(context)
            val busybox = busyboxBinary(context)

            // 1. Inbuilt PRoot + downloaded Termux Bootstrap
            if (proot != null && loader != null && isDistroInstalled(context, LinuxDistro.TERMUX)) {
                val termuxRoot = distroDir(context, LinuxDistro.TERMUX)
                val usrDir = File(termuxRoot, "usr")
                val shell = if (File(usrDir, "bin/bash").exists()) "/data/data/com.termux/files/usr/bin/bash"
                else "/data/data/com.termux/files/usr/bin/sh"
                return ShellInfo(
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

            // 2. Inbuilt PRoot + downloaded Alpine Linux rootfs
            if (proot != null && loader != null && isDistroInstalled(context, LinuxDistro.ALPINE)) {
                val alpineRoot = distroDir(context, LinuxDistro.ALPINE)
                val shell = if (File(alpineRoot, "bin/bash").exists()) "/bin/bash" else "/bin/sh"
                return ShellInfo(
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
     * Ensures base directories and BusyBox applet symlinks exist (no stub scripts).
     */
    fun initialize(context: Context): ShellInfo {
        val filesDir = context.filesDir
        val linuxDir = File(filesDir, LINUX_DIR_NAME).apply { if (!exists()) mkdirs() }
        File(linuxDir, TMP_DIR_NAME).apply { if (!exists()) mkdirs() }
        val etcDir = File(linuxDir, "etc").apply { if (!exists()) mkdirs() }
        File(filesDir, HOME_DIR_NAME).apply { if (!exists()) mkdirs() }
        File(filesDir, WORKSPACE_DIR_NAME).apply { if (!exists()) mkdirs() }

        // Ensure host resolv.conf exists for PRoot DNS resolution
        val resolv = File(etcDir, "resolv.conf")
        if (!resolv.exists()) {
            runCatching { resolv.writeText("nameserver 8.8.8.8\nnameserver 1.1.1.1\n") }
        }

        // Populate real BusyBox applet symlinks pointing into nativeLibraryDir/libbusybox.so
        val busybox = busyboxBinary(context)
        if (busybox != null) {
            val bbBin = File(linuxDir, "bb-bin").apply { if (!exists()) mkdirs() }
            COMMON_BUSYBOX_APPLETS.forEach { applet ->
                val link = File(bbBin, applet)
                if (!link.exists()) {
                    runCatching {
                        android.system.Os.symlink(busybox.absolutePath, link.absolutePath)
                    }
                }
            }
        }

        return resolveShell(context)
    }

    /**
     * Builds the exact argv command list to execute [command] cleanly through the active shell.
     */
    fun buildProcessCommand(
        context: Context?,
        shellInfo: ShellInfo,
        command: String,
        workingDir: File?
    ): List<String> {
        if (context == null) {
            return listOf(shellInfo.path, "-c", command)
        }
        val filesDir = context.filesDir
        val homeDir = File(filesDir, HOME_DIR_NAME).apply { if (!exists()) mkdirs() }
        val workspaceRoot = getWorkspaceDir(context)
        val effectiveDir = workingDir?.takeIf { it.isDirectory } ?: workspaceRoot
        val resolvFile = File(filesDir, "$LINUX_DIR_NAME/etc/resolv.conf").also {
            if (!it.exists()) {
                it.parentFile?.mkdirs()
                runCatching { it.writeText("nameserver 8.8.8.8\nnameserver 1.1.1.1\n") }
            }
        }

        return when (shellInfo.mode) {
            ShellMode.INBUILT_PROOT_TERMUX -> {
                val proot = shellInfo.prootBinary?.absolutePath
                val rootfs = shellInfo.rootfsDir
                val termuxUsr = rootfs?.let { File(it, "usr") }
                if (proot != null && termuxUsr != null && termuxUsr.isDirectory) {
                    buildList {
                        add(proot)
                        add("--link2symlink")
                        add("-0")
                        add("-b"); add("${termuxUsr.absolutePath}:/data/data/com.termux/files/usr")
                        add("-b"); add("${homeDir.absolutePath}:/data/data/com.termux/files/home")
                        add("-b"); add("${resolvFile.absolutePath}:/etc/resolv.conf")
                        add("-b"); add("/dev")
                        add("-b"); add("/proc")
                        add("-b"); add("/sys")
                        add("-w"); add(effectiveDir.absolutePath)
                        add(shellInfo.path)
                        add("-c")
                        add(command)
                    }
                } else {
                    listOf("/system/bin/sh", "-c", command)
                }
            }

            ShellMode.INBUILT_PROOT_ALPINE -> {
                val proot = shellInfo.prootBinary?.absolutePath
                val rootfs = shellInfo.rootfsDir
                if (proot != null && rootfs != null && rootfs.isDirectory) {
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
                        if (!effectiveDir.absolutePath.startsWith(workspaceRoot.absolutePath)) {
                            add("-b"); add("${effectiveDir.absolutePath}:${effectiveDir.absolutePath}")
                        }
                        if (File("/sdcard").exists()) {
                            add("-b"); add("/sdcard")
                        }
                        add("-w"); add(effectiveDir.absolutePath)
                        add(shellInfo.path)
                        add("-c")
                        add(command)
                    }
                } else {
                    listOf("/system/bin/sh", "-c", command)
                }
            }

            ShellMode.INBUILT_BUSYBOX -> {
                listOf(shellInfo.path, "sh", "-c", command)
            }

            ShellMode.SYSTEM_TERMUX_APP,
            ShellMode.SYSTEM_FALLBACK -> {
                listOf(shellInfo.path, "-c", command)
            }
        }
    }

    /**
     * Builds complete environment variables map for the active Linux/Termux runtime.
     */
    fun buildEnvironment(context: Context?, workingDir: File?): Map<String, String> {
        val shellInfo = resolveShell(context)
        val filesDir = context?.filesDir
        val nativeLibDir = context?.applicationInfo?.nativeLibraryDir.orEmpty()
        val linuxDir = filesDir?.let { File(it, LINUX_DIR_NAME) }
        val homeDir = filesDir?.let { File(it, HOME_DIR_NAME) } ?: workingDir ?: File("/sdcard")
        val tmpDir = linuxDir?.let { File(it, TMP_DIR_NAME).apply { if (!exists()) mkdirs() } }
            ?: File(System.getProperty("java.io.tmpdir") ?: "/tmp")

        val pathElements = mutableListOf<String>()
        when (shellInfo.mode) {
            ShellMode.INBUILT_PROOT_TERMUX -> {
                pathElements += "/data/data/com.termux/files/usr/bin"
                pathElements += "/data/data/com.termux/files/usr/bin/applets"
            }
            ShellMode.INBUILT_PROOT_ALPINE -> {
                pathElements += listOf("/usr/local/sbin", "/usr/local/bin", "/usr/sbin", "/usr/bin", "/sbin", "/bin")
            }
            ShellMode.SYSTEM_TERMUX_APP -> {
                pathElements += "/data/data/com.termux/files/usr/bin"
                pathElements += "/data/data/com.termux/files/usr/bin/applets"
            }
            ShellMode.INBUILT_BUSYBOX -> {
                linuxDir?.let { pathElements += File(it, "bb-bin").absolutePath }
            }
            ShellMode.SYSTEM_FALLBACK -> Unit
        }

        if (nativeLibDir.isNotBlank()) pathElements += nativeLibDir
        System.getenv("PATH")?.split(":")?.filter { it.isNotBlank() }?.let { pathElements.addAll(it) }
        pathElements += listOf("/system/bin", "/system/xbin", "/usr/bin", "/bin")

        val ldElements = mutableListOf<String>()
        if (nativeLibDir.isNotBlank()) ldElements += nativeLibDir
        if (shellInfo.mode == ShellMode.INBUILT_PROOT_TERMUX) {
            ldElements += "/data/data/com.termux/files/usr/lib"
        }
        System.getenv("LD_LIBRARY_PATH")?.split(":")?.filter { it.isNotBlank() }?.let { ldElements.addAll(it) }
        ldElements += listOf("/system/lib64", "/system/lib")

        val env = linkedMapOf(
            "HOME" to when (shellInfo.mode) {
                ShellMode.INBUILT_PROOT_TERMUX -> "/data/data/com.termux/files/home"
                ShellMode.INBUILT_PROOT_ALPINE -> "/root"
                else -> homeDir.absolutePath
            },
            "PATH" to pathElements.filter { it.isNotBlank() }.distinct().joinToString(":"),
            "SHELL" to shellInfo.path,
            "TERM" to "xterm-256color",
            "COLORTERM" to "truecolor",
            "TMPDIR" to when (shellInfo.mode) {
                ShellMode.INBUILT_PROOT_TERMUX -> "/data/data/com.termux/files/usr/tmp"
                ShellMode.INBUILT_PROOT_ALPINE -> "/tmp"
                else -> tmpDir.absolutePath
            },
            "LANG" to "C.UTF-8",
            "USER" to "root"
        )

        if (shellInfo.mode == ShellMode.INBUILT_PROOT_TERMUX || shellInfo.mode == ShellMode.SYSTEM_TERMUX_APP) {
            env["PREFIX"] = "/data/data/com.termux/files/usr"
            env["TERMUX_VERSION"] = "0.118.0"
            env["TERMUX_MAIN_PACKAGE_FORMAT"] = "debian"
        }

        // Only pass host LD_LIBRARY_PATH to the host process; PRoot needs nativeLibDir to load libtalloc.so.
        if (ldElements.isNotEmpty() && shellInfo.mode != ShellMode.INBUILT_PROOT_ALPINE) {
            env["LD_LIBRARY_PATH"] = ldElements.filter { it.isNotBlank() }.distinct().joinToString(":")
        } else if (nativeLibDir.isNotBlank()) {
            env["LD_LIBRARY_PATH"] = nativeLibDir
        }

        shellInfo.prootLoader?.let { env["PROOT_LOADER"] = it.absolutePath }
        shellInfo.prootLoader32?.let { env["PROOT_LOADER_32"] = it.absolutePath }
        env["PROOT_TMP_DIR"] = tmpDir.absolutePath
        env["PROOT_NO_SECCOMP"] = "1"

        return env
    }

    fun getWorkspaceDir(context: Context): File =
        File(context.filesDir, WORKSPACE_DIR_NAME).apply { if (!exists()) mkdirs() }

    private val COMMON_BUSYBOX_APPLETS = listOf(
        "sh", "ash", "ls", "cat", "cp", "mv", "rm", "mkdir", "rmdir", "touch",
        "grep", "egrep", "fgrep", "sed", "awk", "find", "xargs", "head", "tail",
        "wc", "sort", "uniq", "cut", "tr", "diff", "patch", "tar", "gzip", "gunzip",
        "bzip2", "bunzip2", "unzip", "wget", "pwd", "env", "id", "uname", "which",
        "chmod", "ln", "readlink", "basename", "dirname", "mktemp", "sleep", "ps"
    )
}
