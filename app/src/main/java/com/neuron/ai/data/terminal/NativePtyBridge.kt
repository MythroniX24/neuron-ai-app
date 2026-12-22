package com.neuron.ai.data.terminal

import android.os.ParcelFileDescriptor
import java.io.Closeable
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * JNI wrapper over native POSIX PTY allocation (`libneuron_pty.so`), giving Termux and
 * shell commands a real controlling terminal (`isatty(0) == 1`, `TIOCSWINSZ`, signals).
 * Degrades cleanly to `isAvailable == false` on JVM unit tests where native libs aren't loaded.
 */
object NativePtyBridge {

    val isAvailable: Boolean by lazy(LazyThreadSafetyMode.PUBLICATION) {
        runCatching {
            System.loadLibrary("neuron_pty")
            true
        }.getOrDefault(false)
    }

    /** Spawns [argv] inside a fresh PTY session with [envMap] and [cwd], or null on failure/unavailable. */
    fun spawn(
        argv: Array<String>,
        envMap: Map<String, String>,
        cwd: String?,
        rows: Int = 36,
        cols: Int = 100
    ): PtyProcess? {
        if (!isAvailable || argv.isEmpty()) return null
        val envArray = envMap.entries
            .map { (k, v) -> "$k=$v" }
            .toTypedArray()
        val pair = runCatching { nativeSpawnPty(argv, envArray, cwd, rows, cols) }.getOrNull()
            ?: return null
        if (pair.size < 2 || pair[0] < 0 || pair[1] <= 0) return null
        val masterFd = ParcelFileDescriptor.adoptFd(pair[0])
        return PtyProcess(masterFd = masterFd, pid = pair[1])
    }

    fun killGroup(pid: Int, signal: Int = 9) {
        if (!isAvailable || pid <= 0) return
        runCatching { nativeKillProcessGroup(pid, signal) }
    }

    class PtyProcess internal constructor(
        private val masterFd: ParcelFileDescriptor,
        val pid: Int
    ) : Closeable {
        private val closed = AtomicBoolean(false)
        val inputStream: FileInputStream = FileInputStream(masterFd.fileDescriptor)
        val outputStream: FileOutputStream = FileOutputStream(masterFd.fileDescriptor)

        fun waitFor(): Int = nativeWaitForPid(pid)

        fun resize(rows: Int, cols: Int) {
            if (!closed.get()) {
                runCatching { nativeSetWindowSize(masterFd.fd, rows, cols) }
            }
        }

        fun destroyForcibly() {
            killGroup(pid, 9)
            close()
        }

        fun sendInterrupt() {
            if (!closed.get()) {
                runCatching {
                    outputStream.write(3) // Ctrl+C (ETX)
                    outputStream.flush()
                }
            }
            killGroup(pid, 2) // SIGINT
        }

        override fun close() {
            if (closed.compareAndSet(false, true)) {
                runCatching { masterFd.close() }
            }
        }
    }

    private external fun nativeSpawnPty(
        argv: Array<String>,
        envp: Array<String>,
        cwd: String?,
        rows: Int,
        cols: Int
    ): IntArray?

    private external fun nativeWaitForPid(pid: Int): Int

    private external fun nativeKillProcessGroup(pid: Int, sig: Int): Int

    private external fun nativeSetWindowSize(masterFd: Int, rows: Int, cols: Int): Int
}
