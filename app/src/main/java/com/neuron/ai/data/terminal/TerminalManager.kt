package com.neuron.ai.data.terminal

import com.neuron.ai.core.terminal.TuiAutomationCodec
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.termux.terminal.TerminalSession as TermuxEmulatorSession
import com.termux.terminal.TerminalSessionClient as TermuxEmulatorSessionClient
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
                        val code = try {
                            pty.waitFor()
                        } finally {
                            stdoutThread.join(1_500)
                            runCatching { pty.close() }
                        }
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
                val reader = java.io.BufferedReader(java.io.InputStreamReader(stream, Charsets.UTF_8), 4096)
                val lineBuf = StringBuilder()
                val charBuf = CharArray(2048)
                var liveLineSeq: Long? = null

                fun handleSentinel(rawLine: String): Pair<Boolean, String> {
                    if (pwdSentinel == null || !rawLine.contains(pwdSentinel)) return false to rawLine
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
                    return true to before
                }

                fun publishLine(text: String, finalize: Boolean) {
                    val (hadSentinel, cleaned) = handleSentinel(text)
                    if (hadSentinel && cleaned.isEmpty()) {
                        liveLineSeq?.let { seqToDrop ->
                            _output.update { list -> list.filterNot { it.seq == seqToDrop } }
                            liveLineSeq = null
                        }
                        return
                    }
                    val activeSeq = liveLineSeq
                    if (activeSeq != null) {
                        _output.update { list ->
                            val idx = list.indexOfFirst { it.seq == activeSeq }
                            if (idx >= 0) {
                                list.toMutableList().also {
                                    it[idx] = it[idx].copy(text = cleaned, atEpochMs = System.currentTimeMillis())
                                }
                            } else {
                                list + TerminalLine(id, cleaned, streamKind, System.currentTimeMillis(), seq = activeSeq)
                            }
                        }
                        if (finalize) liveLineSeq = null
                    } else {
                        val newSeq = lineSeq.incrementAndGet()
                        val entry = TerminalLine(id, cleaned, streamKind, System.currentTimeMillis(), seq = newSeq)
                        _output.update { list ->
                            val next = list + entry
                            if (next.size > outputLimit) next.takeLast(outputLimit) else next
                        }
                        if (!finalize) liveLineSeq = newSeq
                    }
                }

                val decoder = PtyLineDecoder { text, finalize -> publishLine(text, finalize) }
                while (true) {
                    val count = reader.read(charBuf)
                    if (count < 0) break
                    decoder.feed(charBuf, count)
                    // Flush interactive prompts (like `[Y/n] ` or `>>> `) immediately without waiting for `\n`
                    decoder.flushPendingIf(!reader.ready())
                }
                decoder.finish()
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

    private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)
    private val io = dispatchers.io
    private val sessions = ConcurrentHashMap<String, TerminalSession>()
    private val _activeSessions = MutableStateFlow<List<TerminalSession>>(emptyList())

    /** Live list of active sessions for the terminal sessions drawer. */
    val activeSessions: StateFlow<List<TerminalSession>> = _activeSessions.asStateFlow()

    // Interactive Termux emulator sessions (`com.termux.terminal.TerminalSession`) kept alive across navigation.
    private val _termuxSessions = MutableStateFlow<List<TermuxUiSessionHolder>>(emptyList())
    val termuxSessions: StateFlow<List<TermuxUiSessionHolder>> = _termuxSessions.asStateFlow()

    class TermuxUiSessionHolder(
        val key: String,
        val session: TermuxEmulatorSession,
        val clientDelegate: DelegatingTermuxSessionClient
    )

    class DelegatingTermuxSessionClient : TermuxEmulatorSessionClient {
        @Volatile var delegate: TermuxEmulatorSessionClient? = null
        @Volatile var lastOutputEpochMs: Long = System.currentTimeMillis()
        val outputRevision = AtomicLong(0L)

        override fun onTextChanged(changedSession: TermuxEmulatorSession) {
            lastOutputEpochMs = System.currentTimeMillis()
            outputRevision.incrementAndGet()
            delegate?.onTextChanged(changedSession)
        }
        override fun onTitleChanged(changedSession: TermuxEmulatorSession) {
            lastOutputEpochMs = System.currentTimeMillis()
            outputRevision.incrementAndGet()
            delegate?.onTitleChanged(changedSession)
        }
        override fun onSessionFinished(finishedSession: TermuxEmulatorSession) {
            lastOutputEpochMs = System.currentTimeMillis()
            outputRevision.incrementAndGet()
            delegate?.onSessionFinished(finishedSession)
        }
        override fun onCopyTextToClipboard(session: TermuxEmulatorSession, text: String?) {
            delegate?.onCopyTextToClipboard(session, text)
        }
        override fun onPasteTextFromClipboard(session: TermuxEmulatorSession?) {
            delegate?.onPasteTextFromClipboard(session)
        }
        override fun onBell(session: TermuxEmulatorSession) {
            delegate?.onBell(session)
        }
        override fun onColorsChanged(session: TermuxEmulatorSession) {
            delegate?.onColorsChanged(session)
        }
        override fun onTerminalCursorStateChange(state: Boolean) {
            delegate?.onTerminalCursorStateChange(state)
        }
        override fun setTerminalShellPid(session: TermuxEmulatorSession, pid: Int) {
            delegate?.setTerminalShellPid(session, pid)
        }
        override fun getTerminalCursorStyle(): Int? =
            delegate?.getTerminalCursorStyle()
        override fun logError(tag: String?, message: String?) { delegate?.logError(tag, message) }
        override fun logWarn(tag: String?, message: String?) { delegate?.logWarn(tag, message) }
        override fun logInfo(tag: String?, message: String?) { delegate?.logInfo(tag, message) }
        override fun logDebug(tag: String?, message: String?) { delegate?.logDebug(tag, message) }
        override fun logVerbose(tag: String?, message: String?) { delegate?.logVerbose(tag, message) }
        override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) {
            delegate?.logStackTraceWithMessage(tag, message, e)
        }
        override fun logStackTrace(tag: String?, e: Exception?) { delegate?.logStackTrace(tag, e) }
        override fun hasLogLevelDebug(): Boolean = delegate?.hasLogLevelDebug() ?: false
        override fun hasLogLevelVerbose(): Boolean = delegate?.hasLogLevelVerbose() ?: false
    }

    private val aiTuiPreviousLines = ConcurrentHashMap<String, List<String>>()

    @Synchronized
    fun nextUniqueTermuxSessionKey(prefix: String = "termux"): String {
        val existing = _termuxSessions.value.map { it.key }.toSet()
        var n = 1
        while ("$prefix-$n" in existing) n++
        return "$prefix-$n"
    }

    fun getOrCreateTermuxSession(
        key: String,
        forceRestart: Boolean = false,
        workingDir: File? = null,
        initialCommand: String? = null
    ): TermuxUiSessionHolder? {
        val ctx = context ?: return null
        val existing = _termuxSessions.value.firstOrNull { it.key == key }
        if (existing != null && !forceRestart) return existing
        if (existing != null && forceRestart) {
            runCatching { existing.session.finishIfRunning() }
        }
        val spec = LinuxEnvironment.buildInteractiveShellSpec(
            context = ctx,
            workingDir = workingDir,
            initialCommand = initialCommand
        )
        val delegate = existing?.clientDelegate ?: DelegatingTermuxSessionClient()
        val session = TermuxEmulatorSession(
            spec.executablePath,
            spec.cwd,
            spec.argv,
            spec.env,
            2000,
            delegate
        )
        session.mSessionName = key
        val holder = TermuxUiSessionHolder(key, session, delegate)
        _termuxSessions.update { list ->
            val filtered = list.filterNot { it.key == key }
            filtered + holder
        }
        return holder
    }

    fun closeTermuxSession(key: String) {
        val removed = _termuxSessions.value.firstOrNull { it.key == key }
        if (removed != null) {
            runCatching { removed.session.finishIfRunning() }
            _termuxSessions.update { list -> list.filterNot { it.key == key } }
        }
        aiTuiPreviousLines.remove(key)
    }

    data class AiTuiSessionSummary(
        val sessionId: String,
        val title: String,
        val running: Boolean,
        val pid: Int,
        val exitCode: Int?,
        val cols: Int,
        val rows: Int,
        val altBuffer: Boolean
    )

    data class AiTuiReadResult(
        val state: TuiAutomationCodec.TuiScreenState,
        val previousLines: List<String>?
    )

    suspend fun startAiTuiSession(
        command: String,
        workingDir: File? = null,
        cols: Int = 100,
        rows: Int = 32,
        waitMs: Long = 600L,
        waitForPattern: String? = null
    ): Result<AiTuiReadResult> {
        val ctx = context ?: return Result.failure(IllegalStateException("Terminal context unavailable"))
        val safeCols = cols.coerceIn(40, 240)
        val safeRows = rows.coerceIn(12, 100)
        val key = nextUniqueTermuxSessionKey(prefix = "ai-tui")
        val trimmedCmd = command.trim()
        val holder = withContext(io) {
            LinuxEnvironment.initialize(ctx)
            getOrCreateTermuxSession(
                key = key,
                forceRestart = true,
                workingDir = workingDir,
                initialCommand = trimmedCmd.takeIf { it.isNotEmpty() }
            )
        } ?: return Result.failure(IllegalStateException("Failed to create PTY session"))

        withContext(dispatchers.main) {
            holder.session.mSessionName = trimmedCmd.ifBlank { key }.take(40)
            if (holder.session.emulator == null) {
                holder.session.initializeEmulator(safeCols, safeRows, 16, 32)
            }
        }

        val state = awaitTuiSettleOrPattern(
            holder = holder,
            sessionId = key,
            minWaitMs = waitMs.coerceIn(100L, 5_000L),
            timeoutMs = waitMs.coerceIn(500L, 10_000L),
            waitForPattern = waitForPattern
        )
        aiTuiPreviousLines[key] = state.screenLines
        return Result.success(AiTuiReadResult(state = state, previousLines = null))
    }

    suspend fun sendAiTuiInput(
        sessionId: String,
        keys: List<String> = emptyList(),
        rawText: String? = null,
        mouseCol: Int? = null,
        mouseRow: Int? = null,
        mouseButton: Int = 0,
        waitMs: Long = 350L,
        waitForPattern: String? = null,
        timeoutMs: Long = 4_000L
    ): Result<AiTuiReadResult> {
        val holder = _termuxSessions.value.firstOrNull { it.key == sessionId }
            ?: return Result.failure(IllegalArgumentException("Unknown TUI session '$sessionId'"))
        val prevSnapshot = captureTuiScreenState(holder, sessionId)
        val payload = buildString {
            if (!rawText.isNullOrEmpty()) append(rawText)
            if (keys.isNotEmpty()) {
                append(
                    TuiAutomationCodec.encodeKeys(
                        keys = keys,
                        cursorAppMode = prevSnapshot.cursorAppMode,
                        keypadAppMode = prevSnapshot.keypadAppMode
                    )
                )
            }
            if (mouseCol != null && mouseRow != null) {
                append(
                    TuiAutomationCodec.encodeSgrMouseClick(
                        col1Based = mouseCol,
                        row1Based = mouseRow,
                        cols = prevSnapshot.cols,
                        rows = prevSnapshot.rows,
                        button = mouseButton.coerceIn(0, 65)
                    )
                )
            }
        }
        if (payload.isEmpty()) {
            return Result.failure(IllegalArgumentException("No keys, text, or mouse event provided"))
        }
        if (!holder.session.isRunning) {
            return Result.failure(IllegalStateException("TUI session '$sessionId' has already exited (${holder.session.exitStatus})"))
        }
        val prevLines = aiTuiPreviousLines[sessionId] ?: prevSnapshot.screenLines
        withContext(dispatchers.main) {
            holder.session.write(payload)
        }
        val nextState = awaitTuiSettleOrPattern(
            holder = holder,
            sessionId = sessionId,
            minWaitMs = waitMs.coerceIn(60L, 4_000L),
            timeoutMs = timeoutMs.coerceIn(300L, 15_000L),
            waitForPattern = waitForPattern
        )
        aiTuiPreviousLines[sessionId] = nextState.screenLines
        return Result.success(AiTuiReadResult(state = nextState, previousLines = prevLines))
    }

    suspend fun readAiTuiScreen(
        sessionId: String,
        waitForPattern: String? = null,
        timeoutMs: Long = 2_000L
    ): Result<AiTuiReadResult> {
        val holder = _termuxSessions.value.firstOrNull { it.key == sessionId }
            ?: return Result.failure(IllegalArgumentException("Unknown TUI session '$sessionId'"))
        val prevLines = aiTuiPreviousLines[sessionId]
        val state = if (!waitForPattern.isNullOrBlank()) {
            awaitTuiSettleOrPattern(
                holder = holder,
                sessionId = sessionId,
                minWaitMs = 60L,
                timeoutMs = timeoutMs.coerceIn(200L, 15_000L),
                waitForPattern = waitForPattern
            )
        } else {
            captureTuiScreenState(holder, sessionId)
        }
        aiTuiPreviousLines[sessionId] = state.screenLines
        return Result.success(AiTuiReadResult(state = state, previousLines = prevLines))
    }

    suspend fun resizeAiTuiSession(sessionId: String, cols: Int, rows: Int): Result<AiTuiReadResult> {
        val holder = _termuxSessions.value.firstOrNull { it.key == sessionId }
            ?: return Result.failure(IllegalArgumentException("Unknown TUI session '$sessionId'"))
        val safeCols = cols.coerceIn(40, 240)
        val safeRows = rows.coerceIn(12, 100)
        val prevLines = aiTuiPreviousLines[sessionId]
        withContext(dispatchers.main) {
            holder.session.updateSize(safeCols, safeRows, 16, 32)
        }
        kotlinx.coroutines.delay(140L)
        val state = captureTuiScreenState(holder, sessionId)
        aiTuiPreviousLines[sessionId] = state.screenLines
        return Result.success(AiTuiReadResult(state = state, previousLines = prevLines))
    }

    suspend fun listAiTuiSessions(): List<AiTuiSessionSummary> {
        val snapshot = _termuxSessions.value
        return withContext(dispatchers.main) {
            snapshot.map { holder ->
                val s = holder.session
                val emu = s.emulator
                AiTuiSessionSummary(
                    sessionId = holder.key,
                    title = s.title?.takeIf { it.isNotBlank() } ?: s.mSessionName.orEmpty(),
                    running = s.isRunning,
                    pid = s.pid,
                    exitCode = if (s.isRunning) null else s.exitStatus,
                    cols = emu?.mColumns ?: 0,
                    rows = emu?.mRows ?: 0,
                    altBuffer = emu?.isAlternateBufferActive == true
                )
            }
        }
    }

    fun closeAiTuiSession(sessionId: String): Boolean {
        val exists = _termuxSessions.value.any { it.key == sessionId }
        if (!exists) return false
        closeTermuxSession(sessionId)
        return true
    }

    private suspend fun awaitTuiSettleOrPattern(
        holder: TermuxUiSessionHolder,
        sessionId: String,
        minWaitMs: Long,
        timeoutMs: Long,
        waitForPattern: String?
    ): TuiAutomationCodec.TuiScreenState {
        val patternRegex = waitForPattern?.takeIf { it.isNotBlank() }?.let { raw ->
            runCatching { Regex(raw, setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE)) }
                .getOrElse { Regex(Regex.escape(raw), RegexOption.IGNORE_CASE) }
        }
        val startMs = System.currentTimeMillis()
        val deadline = startMs + timeoutMs.coerceAtLeast(minWaitMs)
        var latest = captureTuiScreenState(holder, sessionId)

        while (true) {
            val now = System.currentTimeMillis()
            val joinedScreen = latest.screenLines.joinToString("\n")
            if (patternRegex != null && patternRegex.containsMatchIn(joinedScreen)) {
                return latest
            }
            if (!latest.running && now - startMs >= 80L) {
                return latest
            }
            if (patternRegex == null && now - startMs >= minWaitMs &&
                now - holder.clientDelegate.lastOutputEpochMs >= 130L
            ) {
                return latest
            }
            if (now >= deadline) {
                return latest
            }
            kotlinx.coroutines.delay(55L)
            latest = captureTuiScreenState(holder, sessionId)
        }
    }

    private suspend fun captureTuiScreenState(
        holder: TermuxUiSessionHolder,
        sessionId: String
    ): TuiAutomationCodec.TuiScreenState = withContext(dispatchers.main) {
        val s = holder.session
        val emu = s.emulator
        val cols = emu?.mColumns?.coerceAtLeast(1) ?: 80
        val rows = emu?.mRows?.coerceAtLeast(1) ?: 24
        val lines = if (emu != null) {
            val raw = runCatching {
                emu.screen.getSelectedText(0, 0, cols - 1, rows - 1, false, false)
            }.getOrNull().orEmpty()
            val split = raw.split('\n')
            if (split.size >= rows) split.take(rows) else split + List(rows - split.size) { "" }
        } else {
            emptyList()
        }
        TuiAutomationCodec.TuiScreenState(
            sessionId = sessionId,
            title = s.title?.takeIf { it.isNotBlank() } ?: s.mSessionName.orEmpty(),
            cols = cols,
            rows = rows,
            cursorRow = emu?.cursorRow ?: 0,
            cursorCol = emu?.cursorCol ?: 0,
            altBuffer = emu?.isAlternateBufferActive == true,
            mouseTracking = emu?.isMouseTrackingActive == true,
            cursorAppMode = emu?.isCursorKeysApplicationMode == true,
            keypadAppMode = emu?.isKeypadApplicationMode == true,
            running = s.isRunning,
            exitCode = if (s.isRunning) null else s.exitStatus,
            screenLines = lines
        )
    }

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
        _termuxSessions.value.forEach { holder ->
            runCatching { holder.session.finishIfRunning() }
        }
        _termuxSessions.value = emptyList()
        publishSessions()
    }

    private fun publishSessions() {
        _activeSessions.value = sessions.values.toList()
    }
}

/**
 * Decodes PTY/pipe characters into lines, distinguishing `\r\n` (line break: finalize true)
 * from standalone `\r` (in-place carriage-return overwrite: finalize false).
 */
internal class PtyLineDecoder(
    private val onLine: (text: String, finalize: Boolean) -> Unit
) {
    private val buf = StringBuilder()
    private var pendingCr = false

    fun feed(chars: CharArray, count: Int) {
        for (i in 0 until count) {
            val ch = chars[i]
            if (pendingCr && ch != '\n') {
                onLine(buf.toString(), false)
                buf.setLength(0)
            }
            pendingCr = false
            when (ch) {
                '\n' -> {
                    onLine(buf.toString(), true)
                    buf.setLength(0)
                }
                '\r' -> pendingCr = true
                else -> buf.append(ch)
            }
        }
    }

    fun flushPendingIf(shouldFlush: Boolean) {
        if (shouldFlush && buf.isNotEmpty() && !pendingCr) {
            onLine(buf.toString(), false)
        }
    }

    fun finish() {
        if (pendingCr && buf.isNotEmpty()) {
            onLine(buf.toString(), false)
            buf.setLength(0)
        }
        pendingCr = false
        if (buf.isNotEmpty()) {
            onLine(buf.toString(), true)
            buf.setLength(0)
        }
    }
}
