package com.neuron.ai.data.device

import android.content.Context
import android.os.Process
import androidx.annotation.Keep
import com.neuron.ai.IShizukuShellService
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Privileged Shizuku UserService running inside Shizuku's UID (2000 shell or 0 root).
 * Executes shell commands cleanly without deprecated `Shizuku.newProcess`.
 */
@Keep
class ShizukuShellService : IShizukuShellService.Stub {

    @Suppress("unused")
    constructor() : super()

    @Suppress("unused")
    constructor(@Suppress("UNUSED_PARAMETER") context: Context) : super()

    override fun destroy() {
        exitProcess(0)
    }

    override fun getUidInfo(): String = runShell("id")

    override fun runShell(command: String?): String = runShellTimeout(command, 25_000L)

    override fun runShellTimeout(command: String?, timeoutMs: Long): String {
        val cmd = command?.trim().orEmpty()
        if (cmd.isEmpty()) return "__EXIT__:1\nEmpty command."
        val effectiveTimeoutMs = timeoutMs.coerceIn(1_000L, 600_000L)
        return try {
            val process = ProcessBuilder("/system/bin/sh", "-c", cmd)
                .redirectErrorStream(true)
                .start()
            runCatching { process.outputStream.close() }
            val buffer = ByteArrayOutputStream()
            val maxBytes = 64 * 1024
            val drainThread = Thread {
                val chunk = ByteArray(4096)
                runCatching {
                    process.inputStream.use { input ->
                        while (true) {
                            val read = input.read(chunk)
                            if (read <= 0) break
                            synchronized(buffer) {
                                val remaining = maxBytes - buffer.size()
                                if (remaining > 0) {
                                    buffer.write(chunk, 0, minOf(read, remaining))
                                }
                            }
                        }
                    }
                }
            }.apply {
                isDaemon = true
                start()
            }
            val finished = process.waitFor(effectiveTimeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroyForcibly()
                drainThread.join(400L)
                val partial = synchronized(buffer) { buffer.toString(Charsets.UTF_8.name()).trim() }
                return "__EXIT__:124\nCommand timed out after ${effectiveTimeoutMs / 1000}s.\n$partial".trim()
            }
            drainThread.join(600L)
            val exit = process.exitValue()
            val text = synchronized(buffer) { buffer.toString(Charsets.UTF_8.name()).trim() }
            "__EXIT__:$exit\n$text"
        } catch (t: Throwable) {
            "__EXIT__:1\n${t.message ?: "Shizuku shell execution failed"}"
        }
    }

    companion object {
        fun parseResult(raw: String?): Pair<Int, String> {
            val text = raw.orEmpty()
            if (!text.startsWith("__EXIT__:")) return 0 to text
            val firstNl = text.indexOf('\n')
            val codeStr = if (firstNl >= 0) text.substring(9, firstNl) else text.substring(9)
            val body = if (firstNl >= 0) text.substring(firstNl + 1).trim() else ""
            return (codeStr.trim().toIntOrNull() ?: 1) to body
        }
    }
}
