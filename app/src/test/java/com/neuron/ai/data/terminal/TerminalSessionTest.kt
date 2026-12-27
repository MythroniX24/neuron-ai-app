package com.neuron.ai.data.terminal

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.Paths

/**
 * Real-process terminal tests. These run actual shell commands, so they use
 * runBlocking (real time) — virtual-time test schedulers would race the
 * real processes. CI-friendly: bounded waits everywhere.
 */
class TerminalSessionTest {

    private fun realDispatchers() = object : com.neuron.ai.core.coroutines.DispatcherProvider {
        override val main: kotlinx.coroutines.CoroutineDispatcher =
            kotlinx.coroutines.Dispatchers.Default
        override val io: kotlinx.coroutines.CoroutineDispatcher =
            kotlinx.coroutines.Dispatchers.IO
        override val default: kotlinx.coroutines.CoroutineDispatcher =
            kotlinx.coroutines.Dispatchers.Default
    }

    private fun newSession(dir: File? = null): TerminalSession =
        TerminalManager(realDispatchers()).sessionFor("test-${System.nanoTime()}", null, dir)

    private suspend fun awaitExit(session: TerminalSession, previous: Int?): Int {
        withTimeout(30_000) {
            while (session.lastExitCode.first() == previous) {
                delay(50)
            }
        }
        return session.lastExitCode.first()!!
    }

    @Test
    fun `echo produces stdout and exit 0`() {
        runBlocking {
            val session = newSession()
            val code = session.execute("echo neuron-test-42", timeoutMs = 15_000)
            assertEquals(0, code)
            val lines = session.output.first()
            assertTrue(lines.any { it.text == "neuron-test-42" && it.stream == TerminalLine.Stream.STDOUT })
            assertTrue(lines.any { it.text.contains("exit 0") })
            session.close()
        }
    }

    @Test
    fun `stderr is captured with its stream kind`() {
        runBlocking {
            val session = newSession()
            val code = session.execute("echo boom 1>&2", timeoutMs = 15_000)
            assertEquals(0, code)
            assertTrue(
                session.output.first().any {
                    it.text == "boom" && it.stream == TerminalLine.Stream.STDERR
                }
            )
            session.close()
        }
    }

    @Test
    fun `failing command reports nonzero exit code`() {
        runBlocking {
            val session = newSession()
            val code = session.execute("exit 7", timeoutMs = 15_000)
            assertEquals(7, code)
            session.close()
        }
    }

    @Test
    fun `working directory is honored`() {
        runBlocking {
            val dir = File(System.getProperty("java.io.tmpdir"))
            val session = newSession(dir)
            session.execute("pwd", timeoutMs = 15_000)
            val lines = session.output.first().filter { it.stream == TerminalLine.Stream.STDOUT }
            assertTrue(lines.any { it.text == dir.canonicalPath })
            session.close()
        }
    }

    @Test
    fun `timeout kills the process and returns quickly with exit 124`() {
        runBlocking {
            val session = newSession()
            val started = System.currentTimeMillis()
            val code = session.execute("sleep 30", timeoutMs = 1_500)
            val elapsed = System.currentTimeMillis() - started
            assertEquals(124, code)
            // Must settle promptly — an orphaned `sleep` holding the output
            // pipes open must never keep execute() hanging ~30s.
            assertTrue("execute took ${elapsed}ms to settle", elapsed < 10_000)
            assertEquals(TerminalState.IDLE, session.state.first())
            session.close()
        }
    }

    @Test
    fun `stop cancels a running command`() {
        runBlocking {
            val session = newSession()
            var exitCode: Int? = null
            withTimeout(30_000) {
                val runner = launch {
                    // stop() cancels execute() — a cancelled run maps to 130,
                    // the same code the session uses for user stops.
                    exitCode = try {
                        session.execute("sleep 30", timeoutMs = 60_000)
                    } catch (_: kotlinx.coroutines.CancellationException) {
                        130
                    }
                }
                delay(1_000) // let the process actually start (real time)
                session.stop()
                runner.join() // execute fully settles (sets IDLE) before returning
            }
            // Killed by stop: 130 from the cancellation path, or the process's
            // own signal exit (137/143). Either way the session is idle again.
            assertTrue("exit was $exitCode", exitCode == 130 || exitCode == 137 || exitCode == 143)
            assertEquals(TerminalState.IDLE, session.state.first())
            session.close()
        }
    }

    @Test
    fun `history records executed commands`() {
        runBlocking {
            val session = newSession()
            session.execute("echo one", timeoutMs = 15_000)
            session.execute("echo two", timeoutMs = 15_000)
            assertTrue(session.historySnapshot().containsAll(listOf("echo one", "echo two")))
            session.close()
        }
    }

    @Test
    fun `isDistroInstalledInRoot accepts in-rootfs symlinks`() {
        val tempRoot = Files.createTempDirectory("neuron-linux-test").toFile()
        try {
            val alpine = File(tempRoot, LinuxEnvironment.ALPINE_DIR_NAME).apply { mkdirs() }
            File(alpine, "bin").mkdirs()
            File(alpine, "etc").mkdirs()
            File(alpine, "bin/busybox").writeText("elf")
            File(alpine, "etc/alpine-release").writeText("3.20.3\n")
            // Absolute symlink inside guest rootfs: appears broken from host Java File.isFile().
            Files.createSymbolicLink(File(alpine, "bin/sh").toPath(), Paths.get("/bin/busybox"))
            File(alpine, LinuxEnvironment.INSTALLED_MARKER).writeText("alpine\n")

            assertTrue(LinuxEnvironment.isDistroInstalledInRoot(tempRoot, LinuxDistro.ALPINE))

            val termux = File(tempRoot, LinuxEnvironment.TERMUX_DIR_NAME).apply { mkdirs() }
            File(termux, "usr/bin").mkdirs()
            Files.createSymbolicLink(
                File(termux, "usr/bin/sh").toPath(),
                Paths.get("/data/data/com.termux/files/usr/bin/dash")
            )
            File(termux, LinuxEnvironment.INSTALLED_MARKER).writeText("termux\n")

            assertTrue(LinuxEnvironment.isDistroInstalledInRoot(tempRoot, LinuxDistro.TERMUX))
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun `ensureRuntimeLinks maps versioned sonames and excludes ndk libs`() {
        val tempRoot = Files.createTempDirectory("neuron-rt-links").toFile()
        try {
            val nativeDir = File(tempRoot, "native").apply { mkdirs() }
            val linuxDir = File(tempRoot, "linux").apply { mkdirs() }
            File(nativeDir, "libproot.so").writeBytes("\u0000libtalloc.so.2\u0000libandroid-shmem.so\u0000".toByteArray())
            File(nativeDir, "libbusybox.so").writeBytes("\u0000libbusybox.so.1.38.0\u0000libc.so\u0000".toByteArray())
            File(nativeDir, "libtalloc.so").writeText("talloc")
            File(nativeDir, "libandroid-shmem.so").writeText("shmem")
            File(nativeDir, "libbbcore.so").writeText("bbcore")
            File(nativeDir, "libandroid-selinux.so").writeText("selinux")
            File(nativeDir, "libpcre2-8.so").writeText("pcre2")
            File(nativeDir, "libc++_shared.so").writeText("ndk-cpp")

            val libsDir = LinuxEnvironment.ensureRuntimeLinks(linuxDir, nativeDir.absolutePath)
            assertTrue(Files.isSymbolicLink(File(libsDir, "libtalloc.so.2").toPath()))
            assertTrue(Files.isSymbolicLink(File(libsDir, "libbusybox.so.1.38.0").toPath()))
            assertTrue(Files.isSymbolicLink(File(libsDir, "libandroid-selinux.so").toPath()))
            assertTrue(Files.isSymbolicLink(File(libsDir, "libpcre2-8.so").toPath()))
            assertFalse(File(libsDir, "libc++_shared.so").exists())
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun `buildProcessCommandInternal invokes busybox via sh symlink and termux via -r rootfs`() {
        val tempRoot = Files.createTempDirectory("neuron-cmd-test").toFile()
        try {
            val linuxDir = File(tempRoot, "linux").apply { mkdirs() }
            val homeDir = File(tempRoot, "home").apply { mkdirs() }
            val tmpDir = File(linuxDir, "tmp").apply { mkdirs() }
            val workspace = File(tempRoot, "workspace").apply { mkdirs() }
            val etcDir = File(linuxDir, "etc").apply { mkdirs() }
            val resolv = File(etcDir, "resolv.conf").apply { writeText("nameserver 8.8.8.8\n") }
            val hosts = File(etcDir, "hosts").apply { writeText("127.0.0.1 localhost\n") }

            val bbTarget = File(tempRoot, "native/libbusybox.so").apply {
                parentFile?.mkdirs()
                writeText("bb")
            }
            val bbShell = LinuxEnvironment.ShellInfo(
                path = bbTarget.absolutePath,
                name = "BusyBox Shell",
                mode = LinuxEnvironment.ShellMode.INBUILT_BUSYBOX,
                isTermuxOrLinux = true
            )
            val bbCmd = LinuxEnvironment.buildProcessCommandInternal(
                linuxDir = linuxDir,
                homeDir = homeDir,
                tmpDir = tmpDir,
                workspaceRoot = workspace,
                effectiveDir = workspace,
                resolvFile = resolv,
                hostsFile = hosts,
                shellInfo = bbShell,
                command = "echo ok"
            )
            assertEquals(listOf(File(linuxDir, "bb-bin/sh").absolutePath, "-c", "echo ok"), bbCmd)
            assertTrue(Files.isSymbolicLink(File(bbCmd[0]).toPath()))

            val termuxRoot = File(linuxDir, "termux").apply { File(this, "usr/bin").mkdirs() }
            val prootFile = File(tempRoot, "native/libproot.so").apply { writeText("proot") }
            val termuxShell = LinuxEnvironment.ShellInfo(
                path = "/data/data/com.termux/files/usr/bin/bash",
                name = "Termux (PRoot)",
                mode = LinuxEnvironment.ShellMode.INBUILT_PROOT_TERMUX,
                isTermuxOrLinux = true,
                rootfsDir = termuxRoot,
                prootBinary = prootFile
            )
            val termuxCmd = LinuxEnvironment.buildProcessCommandInternal(
                linuxDir = linuxDir,
                homeDir = homeDir,
                tmpDir = tmpDir,
                workspaceRoot = workspace,
                effectiveDir = workspace,
                resolvFile = resolv,
                hostsFile = hosts,
                shellInfo = termuxShell,
                command = "bash --version"
            )
            val expectedSkeleton = File(termuxRoot, "rootfs").absolutePath
            val rIndex = termuxCmd.indexOf("-r")
            assertTrue(rIndex >= 0)
            assertEquals(expectedSkeleton, termuxCmd[rIndex + 1])
            assertTrue(File(expectedSkeleton, "data/data/com.termux/files/usr").isDirectory)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun `persistWorkingDir updates working dir on cd without leaking sentinel`() = runBlocking {
        val root = Files.createTempDirectory("neuron-cd-test").toFile()
        val child = File(root, "sub").apply { mkdirs() }
        try {
            val session = newSession(root)
            val exitCode = session.execute(
                command = "cd sub && echo inside_sub",
                persistWorkingDir = true,
                showExitSummary = false
            )
            assertEquals(0, exitCode)
            assertEquals(child.canonicalPath, session.workingDirFlow.value.canonicalPath)
            val lines = session.output.value.map { it.text }
            assertTrue(lines.any { it.contains("inside_sub") })
            assertFalse(lines.any { it.contains("__NEURON_PWD_") })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `pty line decoder preserves crlf lines and overwrites standalone cr spinner`() {
        val events = mutableListOf<Pair<String, Boolean>>()
        val decoder = PtyLineDecoder { text, finalize -> events += text to finalize }
        val sample = "step 1\rstep 2\r\nfinal".toCharArray()
        decoder.feed(sample, sample.size)
        decoder.finish()
        assertEquals(
            listOf(
                "step 1" to false,
                "step 2" to true,
                "final" to true
            ),
            events
        )
    }
}
