package com.neuron.ai.data.terminal

import com.neuron.ai.core.coroutines.DispatcherProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** One line of terminal output with its stream origin. */
data class TerminalLine(
    val sessionId: String,
    val text: String,
    val stream: Stream,
    val atEpochMs: Long,
    val seq: Long = 0L
) {
    enum class Stream { STDOUT, STDERR, SYSTEM }

    companion object {
        fun system(sessionId: String, text: String, seq: Long = 0L) =
            TerminalLine(sessionId, text, Stream.SYSTEM, System.currentTimeMillis(), seq)
    }
}

/** Lifecycle state of a terminal session's current/last process. */
enum class TerminalState { IDLE, RUNNING, STOPPING, CLOSED }

/**
 * One real shell session. Commands run through `/system/bin/sh -c` on a
 * dedicated process; output streams line-by-line to a shared buffer.
 * User terminal UI and AI terminal tools share this class — no second stack.
 */
class TerminalSession internal constructor(
    val id: String,
    val contextKey: String,
    val workspaceId: String?,
    workingDir: File?,
    private val scope: CoroutineScope,
    private val io: kotlinx.coroutines.CoroutineDispatcher,
    outputBufferLimit: Int = 2_000,
    private val context: android.content.Context? = null
) {
    val shellInfo: LinuxEnvironment.ShellInfo
        get() = LinuxEnvironment.resolveShell(context)

    val installedDistros: List<LinuxDistro>
        get() = context?.let { LinuxEnvironment.installedDistros(it) } ?: emptyList()

    val isRealTermux: Boolean
        get() = shellInfo.isTermuxOrLinux

    private val _workingDir = MutableStateFlow(
        workingDir ?: context?.let { LinuxEnvironment.getWorkspaceDir(it) } ?: File("/")
    )
    val workingDirFlow: StateFlow<File> = _workingDir.asStateFlow()

    private val _state = MutableStateFlow(TerminalState.IDLE)
    val state: StateFlow<TerminalState> = _state.asStateFlow()

    private val _output = MutableStateFlow<List<TerminalLine>>(emptyList())
    val output: StateFlow<List<TerminalLine>> = _output.asStateFlow()

    /** Exit code of the last completed command, if any. */
    private val _lastExitCode = MutableStateFlow<Int?>(null)
    val lastExitCode: StateFlow<Int?> = _lastExitCode.asStateFlow()

    private var outputLimit = outputBufferLimit
    private val history = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val executeMutex = Mutex()
    private val lineSeq = AtomicLong(0L)

    @Volatile
    private var activeProcess: Process? = null

    @Volatile
    private var activePtyProcess: NativePtyBridge.PtyProcess? = null

    @Volatile
    private var activeJob: Job? = null

    /** Appends a command to history (user UI and AI share it). */
    fun recordCommand(command: String) {
        if (command.isNotBlank()) history.add(command)
    }

    fun historySnapshot(): List<String> = history.toList()

    fun clearOutput() {
        _output.value = emptyList()
    }

    fun setOutputLimit(limit: Int) {
        outputLimit = limit
        trim()
    }

    /**
     * Executes [command] with a timeout; streams stdout/stderr into the
     * buffer and returns the exit code. Cancellation kills the process.
     *
     * When [persistWorkingDir] is true (interactive Termux sessions), appends a
     * hidden `pwd` sentinel probe so `cd` / `pushd` update the session's
     * working directory seamlessly across subsequent commands.
     */
    suspend fun execute(
        command: String,
        timeoutMs: Long = 120_000,
        env: Map<String, String> = emptyMap(),
        workingDir: File? = null,
        persistWorkingDir: Boolean = false,
        showExitSummary: Boolean = true,
        promptEcho: String? = null,
        allowExternalStorageMount: Boolean = true
    ): Int = withContext(io) {
        if (!executeMutex.tryLock()) {
            emit(TerminalLine.system(id, "A command is already running in this session."))
            return@withContext -1
        }
        try {
            recordCommand(command)
            _state.value = TerminalState.RUNNING
            val echo = promptEcho ?: "$ $command"
            if (echo.isNotEmpty()) {
                emit(TerminalLine.system(id, echo))
            }
            val started = System.currentTimeMillis()
            val exitDeferred = CompletableDeferred<Int>()
            val pwdSentinel = "__NEURON_PWD_${id}__"
            val shellScript = if (persistWorkingDir) {
                "$command\n__neuron_rc=$?\nprintf '%s%s%s\\n' '$pwdSentinel' \"\$(pwd)\" '$pwdSentinel'\nexit \$__neuron_rc"
            } else {
                command
            }
            val job = scope.launch {
                try {
                    if (context != null) {
                        LinuxEnvironment.initialize(context)
                    }
                    // Per-command override (AI tools pin the workspace root);
                    // falls back to the session's working directory (user panel).
                    val dir = workingDir?.takeIf { it.isDirectory }
                        ?: _workingDir.value.takeIf { it.isDirectory }
                        ?: context?.let { LinuxEnvironment.getWorkspaceDir(it) }
                        ?: File("/").takeIf { it.canRead() }
                    val shell = LinuxEnvironment.resolveShell(context)
                    val fullEnv = LinuxEnvironment.buildEnvironment(context, dir) + env
                    val argv = LinuxEnvironment.buildProcessCommand(
                        context = context,
                        shellInfo = shell,
                        command = shellScript,
                        workingDir = dir,
                        allowExternalStorageMount = allowExternalStorageMount
                    )
                    val pty = if (shell.mode == LinuxEnvironment.ShellMode.NATIVE_TERMUX ||
                        shell.mode == LinuxEnvironment.ShellMode.SYSTEM_TERMUX_APP ||
                        shell.mode == LinuxEnvironment.ShellMode.INBUILT_PROOT_TERMUX ||
                        shell.mode == LinuxEnvironment.ShellMode.INBUILT_PROOT_ALPINE
                    ) {
                        NativePtyBridge.spawn(
                            argv = argv.toTypedArray(),
                            envMap = fullEnv,
                            cwd = dir?.absolutePath
                        )
                    } else null

                    if (pty != null) {
                        activePtyProcess = pty
                        val stdoutThread = drainThread(
                            stream = pty.inputStream,
                            streamKind = TerminalLine.Stream.STDOUT,
                            pwdSentinel = if (persistWorkingDir) pwdSentinel else null
                        )
                        stdoutThread.start()
                        val code = pty.waitFor()
                        pty.close()
                        stdoutThread.join(1_500)
                        exitDeferred.complete(code)
                    } else {
                        val process = ProcessBuilder(argv)
                            .apply {
                                directory(dir)
                                if (shell.mode != LinuxEnvironment.ShellMode.SYSTEM_TERMUX_APP &&
                                    shell.mode != LinuxEnvironment.ShellMode.NATIVE_TERMUX
                                ) {
                                    environment().remove("LD_PRELOAD")
                                }
                                environment().putAll(fullEnv)
                                redirectErrorStream(false)
                            }
                            .start()
                        activeProcess = process

                        val stdoutThread = drainThread(
                            stream = process.inputStream,
                            streamKind = TerminalLine.Stream.STDOUT,
                            pwdSentinel = if (persistWorkingDir) pwdSentinel else null
                        )
                        val stderrThread = drainThread(
                            stream = process.errorStream,
                            streamKind = TerminalLine.Stream.STDERR,
                            pwdSentinel = null
                        )
                        stdoutThread.start()
                        stderrThread.start()

                        val code = process.waitFor()
                        stdoutThread.join(2_000)
                        stderrThread.join(2_000)
                        exitDeferred.complete(code)
                    }
                } catch (cancelled: CancellationException) {
                    activePtyProcess?.destroyForcibly()
                    activeProcess?.destroyForcibly()
                    emit(TerminalLine.system(id, "^C stopped"))
                    exitDeferred.complete(130)
                    throw cancelled
                } catch (t: Throwable) {
                    emit(TerminalLine.system(id, "shell error: ${t.message ?: "unknown"}"))
                    exitDeferred.complete(127)
                }
            }
            activeJob = job

            val exitCode = try {
                withTimeout(timeoutMs) { exitDeferred.await() }
            } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                activePtyProcess?.destroyForcibly()
                activeProcess?.destroyForcibly()
                emit(TerminalLine.system(id, "timed out after ${timeoutMs / 1000}s"))
                job.cancel()
                124
            } catch (cancelled: CancellationException) {
                withContext(NonCancellable) {
                    activePtyProcess?.destroyForcibly()
                    activeProcess?.destroyForcibly()
                    job.cancel()
                    withTimeoutOrNull(1_000) { job.join() }
                }
                throw cancelled
            } finally {
                withContext(NonCancellable) {
                    withTimeoutOrNull(2_000) { job.join() }
                    activeJob = null
                    activePtyProcess = null
                    activeProcess = null
                }
            }
            _lastExitCode.value = exitCode
            val elapsed = System.currentTimeMillis() - started
            if (showExitSummary) {
                emit(TerminalLine.system(id, "[exit $exitCode · ${elapsed}ms]"))
            } else if (exitCode != 0 && exitCode != 130) {
                emit(TerminalLine.system(id, "[Process completed (code $exitCode)]"))
            }
            exitCode
        } finally {
            if (_state.value != TerminalState.CLOSED) {
                _state.value = TerminalState.IDLE
            }
            executeMutex.unlock()
        }
    }

    /** Best-effort stop of the running command (user Stop / AI cancel). */
    fun stop() {
        _state.compareAndSet(TerminalState.RUNNING, TerminalState.STOPPING)
        activeJob?.cancel()
        activePtyProcess?.destroyForcibly()
        activeProcess?.destroyForcibly()
    }

    /** Sends raw text / stdin bytes into the active PTY or process (e.g. interactive confirmation). */
    fun sendInput(text: String) {
        scope.launch(io) {
            runCatching {
                val pty = activePtyProcess
                if (pty != null) {
                    pty.outputStream.write(text.toByteArray(Charsets.UTF_8))
                    pty.outputStream.flush()
                } else {
                    activeProcess?.outputStream?.apply {
                        write(text.toByteArray(Charsets.UTF_8))
                        flush()
                    }
                }
            }
        }
    }

    /** Changes the working directory if it exists (workspace-validated upstream). */
    suspend fun changeDir(path: File): Boolean = withContext(io) {
        if (path.isDirectory) {
            _workingDir.value = path.canonicalFile
            emit(TerminalLine.system(id, path.canonicalPath))
            true
        } else {
            false
        }
    }

    internal fun close() {
        stop()
        _state.value = TerminalState.CLOSED
    }

    companion object {
        /** Resolves best shell (in-built Termux/Linux bash first, fallback to /system/bin/sh). */
        internal fun shellPath(context: android.content.Context? = null): String =
            LinuxEnvironment.resolveShell(context).path
    }

    private fun drainThread(
        stream: java.io.InputStream,
        streamKind: TerminalLine.Stream,
        pwdSentinel: String?
    ): Thread =
        Thread {
            try {
                stream.bufferedReader().useLines { lines ->
                    lines.forEach { rawLine ->
                        val cleanedLine = if (pwdSentinel != null && rawLine.contains(pwdSentinel)) {
                            val markerIdx = rawLine.indexOf(pwdSentinel)
                            val before = rawLine.substring(0, markerIdx)
                            val afterStart = markerIdx + pwdSentinel.length
                            val endIdx = rawLine.indexOf(pwdSentinel, afterStart)
                            if (endIdx > afterStart) {
                                val nextPath = rawLine.substring(afterStart, endIdx).trim()
                                val nextDir = File(nextPath)
                                if (nextDir.isDirectory) {
                                    _workingDir.value = nextDir.canonicalFile
                                }
                            }
                            before
                        } else {
                            rawLine
                        }
                        if (pwdSentinel == null || !rawLine.contains(pwdSentinel) || cleanedLine.isNotEmpty()) {
                            emit(
                                TerminalLine(
                                    sessionId = id,
                                    text = cleanedLine,
                                    stream = streamKind,
                                    atEpochMs = System.currentTimeMillis()
                                )
                            )
                        }
                    }
                }
            } catch (_: Exception) {
                // Pipe broken by a process kill — nothing more to read.
            }
        }.apply { isDaemon = true }

    private fun emit(line: TerminalLine) {
        val numbered = line.copy(seq = lineSeq.incrementAndGet())
        // Atomic CAS update — drain threads and the executor coroutine emit concurrently.
        _output.update { list ->
            val next = list + numbered
            if (next.size > outputLimit) next.takeLast(outputLimit) else next
        }
    }

    private fun trim() {
        _output.update { it.takeLast(outputLimit) }
    }
}

/**
 * Owns terminal sessions keyed by workspace/conversation context. The user
 * panel and AI tools resolve the SAME session per conversation — one shared
 * process infrastructure, no duplicate stacks.
 */
class TerminalManager(
    private val dispatchers: DispatcherProvider,
    private val context: android.content.Context? = null
) {

    private val scope = CoroutineScope(SupervisorJob() + dispatchers.default)
    private val io = dispatchers.io
    private val sessions = ConcurrentHashMap<String, TerminalSession>()
    private val _activeSessions = MutableStateFlow<List<TerminalSession>>(emptyList())

    /** Live list of active sessions for the terminal sessions drawer. */
    val activeSessions: StateFlow<List<TerminalSession>> = _activeSessions.asStateFlow()

    /** Resolves the currently active Linux/Termux/BusyBox shell runtime. */
    fun activeShellInfo(): LinuxEnvironment.ShellInfo = LinuxEnvironment.resolveShell(context)

    fun appContext(): android.content.Context? = context

    /** Returns (creating if needed) the session bound to [contextKey]. */
    fun sessionFor(contextKey: String, workspaceId: String?, workingDir: File?): TerminalSession {
        var created = false
        val session = sessions.getOrPut(contextKey) {
            created = true
            TerminalSession(
                id = "term-" + UUID.randomUUID().toString().take(8),
                contextKey = contextKey,
                workspaceId = workspaceId,
                workingDir = workingDir,
                scope = scope,
                io = io,
                context = context
            )
        }
        if (created) publishSessions()
        return session
    }

    fun closeSession(contextKey: String) {
        val removed = sessions.remove(contextKey)
        if (removed != null) {
            removed.close()
            publishSessions()
        }
    }

    /** True while any session in [contextKey] has a live process. */
    fun hasRunningProcess(contextKey: String): Boolean {
        val session = sessions[contextKey] ?: return false
        val state = session.state.value
        return state == TerminalState.RUNNING || state == TerminalState.STOPPING
    }

    /** Closes a session only when idle; returns false if a process is live. */
    fun closeIfIdle(contextKey: String): Boolean {
        val session = sessions[contextKey] ?: return true
        if (hasRunningProcess(contextKey)) return false
        closeSession(contextKey)
        return true
    }

    fun closeAll() {
        sessions.keys.toList().forEach { key ->
            sessions.remove(key)?.close()
        }
        publishSessions()
    }

    private fun publishSessions() {
        _activeSessions.value = sessions.values.toList()
    }
}
