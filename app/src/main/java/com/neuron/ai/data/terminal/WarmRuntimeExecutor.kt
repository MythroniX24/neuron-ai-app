package com.neuron.ai.data.terminal

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.UUID

/**
 * Warm persistent `python3` & `bash` worker pool for agent tools (`python.run`, `terminal.run`).
 *
 * Eliminates ~650-900ms cold-process spawn + base64 wrapper token leakage on repeated tool calls:
 * - Python worker pre-imports common stdlib modules once and executes code over stdin/stdout JSON-RPC.
 * - Shell worker runs persistent `bash` with `NO_COLOR=1`, `TERM=dumb`, ANSI stripping, and `$WORKSPACE_DIR`.
 */
object WarmRuntimeExecutor {

    private val ANSI_REGEX = Regex("""\u001B\[[0-9;?]*[ -/]*[@-~]|\u001B\][^\u0007]*\u0007""")
    private val WORKSPACE_PREFIX_REGEX = Regex("""(?<![A-Za-z0-9_.-])/workspace(?=/|\s|$|['";|&])""")

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val pyMutex = Mutex()
    private val shMutex = Mutex()

    @Volatile private var cachedBinaries: List<String>? = null
    @Volatile private var pyWorker: PersistentProcess? = null
    @Volatile private var shWorker: PersistentProcess? = null

    data class ExecOutcome(
        val exitCode: Int,
        val output: String,
        val elapsedMs: Long
    )

    private class PersistentProcess(
        val key: String,
        val process: Process,
        val writer: BufferedWriter,
        val reader: BufferedReader
    ) {
        fun isAlive(): Boolean = runCatching { process.isAlive }.getOrDefault(false)
        fun destroyQuietly() {
            runCatching { writer.close() }
            runCatching { reader.close() }
            runCatching { process.destroyForcibly() }
        }
    }

    fun stripAnsiAndNoise(raw: String): String =
        ANSI_REGEX.replace(raw, "")
            .replace("\r\n", "\n")
            .replace("\r", "")
            .trimEnd()

    /**
     * Maps virtual `/workspace` references onto [workingDir] cleanly when `/workspace` does not
     * exist as an OS root mount (e.g. non-PRoot native Termux mode).
     */
    fun normalizeWorkspacePaths(command: String, workingDir: File?): String {
        val dir = workingDir?.canonicalPath ?: return command
        if (!command.contains("/workspace")) return command
        if (File("/workspace").exists()) return command
        return WORKSPACE_PREFIX_REGEX.replace(command, Regex.escapeReplacement(dir))
    }

    /**
     * Probes available CLI binaries inside Termux/system PATH once and caches the list.
     */
    fun installedCliBinaries(context: Context?): List<String> {
        cachedBinaries?.let { return it }
        val candidates = listOf(
            "bash", "sh", "python3", "git", "curl", "jq", "sqlite3", "tar", "unzip",
            "node", "npm", "pip", "pip3", "rg", "fd", "fzf", "ffmpeg", "adb", "ssh"
        )
        val env = LinuxEnvironment.buildEnvironment(context, null)
        val pathDirs = (env["PATH"] ?: "").split(":").filter { it.isNotBlank() }.map { File(it) }
        val found = candidates.filter { bin ->
            pathDirs.any { d -> File(d, bin).let { f -> f.isFile && f.canExecute() } }
        }
        if (found.isNotEmpty()) cachedBinaries = found
        return found.ifEmpty { listOf("sh") }
    }

    fun invalidateBinaryCache() {
        cachedBinaries = null
    }

    /** Pre-warms the persistent Python worker in background IO so first `python.run` takes ~20ms instead of ~1.7s. */
    suspend fun warmUpPythonWorker(
        context: Context?,
        workingDir: File?,
        allowExternalStorageMount: Boolean = false
    ) = withContext(Dispatchers.IO) {
        val shell = LinuxEnvironment.resolveShell(context)
        if (shell.mode == LinuxEnvironment.ShellMode.SYSTEM_TERMUX_APP) return@withContext
        pyMutex.withLock {
            val workerKey = "${shell.mode}:${workingDir?.canonicalPath.orEmpty()}:$allowExternalStorageMount"
            val existing = pyWorker
            if (existing == null || !existing.isAlive() || existing.key != workerKey) {
                existing?.destroyQuietly()
                pyWorker = spawnPythonWorker(context, workerKey, workingDir, allowExternalStorageMount)
            }
        }
    }

    /**
     * Executes inline Python code or a `.py` file via the persistent warm `python3` worker,
     * falling back cleanly if the worker cannot start or crashes.
     */
    suspend fun runPython(
        context: Context?,
        code: String?,
        scriptFile: File?,
        args: List<String>,
        workingDir: File?,
        timeoutMs: Long,
        allowExternalStorageMount: Boolean
    ): ExecOutcome? = withContext(Dispatchers.IO) {
        val shell = LinuxEnvironment.resolveShell(context)
        if (shell.mode == LinuxEnvironment.ShellMode.SYSTEM_TERMUX_APP) return@withContext null

        val started = System.currentTimeMillis()
        pyMutex.withLock {
            val workerKey = "${shell.mode}:${workingDir?.canonicalPath.orEmpty()}:$allowExternalStorageMount"
            var worker = pyWorker
            if (worker == null || !worker.isAlive() || worker.key != workerKey) {
                worker?.destroyQuietly()
                worker = spawnPythonWorker(context, workerKey, workingDir, allowExternalStorageMount)
                pyWorker = worker
            }
            val active = worker ?: return@withLock null

            val reqId = UUID.randomUUID().toString().take(8)
            val payload = kotlinx.serialization.json.buildJsonObject {
                put("id", JsonPrimitive(reqId))
                if (code != null) put("code", JsonPrimitive(code))
                if (scriptFile != null) put("scriptPath", JsonPrimitive(scriptFile.canonicalPath))
                put("cwd", JsonPrimitive(workingDir?.canonicalPath ?: "."))
                put("args", kotlinx.serialization.json.buildJsonArray {
                    args.forEach { add(JsonPrimitive(it)) }
                })
            }.toString()

            val responseLine = withTimeoutOrNull(timeoutMs) {
                runCatching {
                    active.writer.write(payload)
                    active.writer.newLine()
                    active.writer.flush()
                    while (true) {
                        val line = active.reader.readLine() ?: return@runCatching null
                        if (line.startsWith("__NEURON_PY__")) {
                            return@runCatching line.removePrefix("__NEURON_PY__")
                        }
                    }
                    @Suppress("UNREACHABLE_CODE")
                    null
                }.getOrNull()
            }

            if (responseLine == null) {
                // Timed out or pipe broken — kill corrupted worker cleanly so next call gets fresh state
                active.destroyQuietly()
                pyWorker = null
                return@withLock ExecOutcome(
                    exitCode = 124,
                    output = "Python execution timed out or worker terminated after ${timeoutMs / 1000}s.",
                    elapsedMs = System.currentTimeMillis() - started
                )
            }

            val parsed = runCatching { json.parseToJsonElement(responseLine).jsonObject }.getOrNull()
                ?: return@withLock null
            if ((parsed["id"] as? JsonPrimitive)?.contentOrNull != reqId) {
                active.destroyQuietly()
                pyWorker = null
                return@withLock null
            }
            val codeExit = (parsed["exit"] as? JsonPrimitive)?.intOrNull ?: 0
            val outText = stripAnsiAndNoise((parsed["out"] as? JsonPrimitive)?.contentOrNull.orEmpty())
            ExecOutcome(
                exitCode = codeExit,
                output = outText,
                elapsedMs = System.currentTimeMillis() - started
            )
        }
    }

    /**
     * Executes stateless workspace/CLI shell commands via a warm `bash --norc --noprofile`
     * worker with `NO_COLOR=1`, `TERM=dumb`, and UUID sentinel framing.
     */
    suspend fun runShell(
        context: Context?,
        rawCommand: String,
        workingDir: File?,
        timeoutMs: Long,
        allowExternalStorageMount: Boolean
    ): ExecOutcome? = withContext(Dispatchers.IO) {
        val shell = LinuxEnvironment.resolveShell(context)
        if (shell.mode == LinuxEnvironment.ShellMode.SYSTEM_TERMUX_APP) return@withContext null

        val command = normalizeWorkspacePaths(rawCommand, workingDir)
        val started = System.currentTimeMillis()
        shMutex.withLock {
            val workerKey = "${shell.mode}:${workingDir?.canonicalPath.orEmpty()}:$allowExternalStorageMount"
            var worker = shWorker
            if (worker == null || !worker.isAlive() || worker.key != workerKey) {
                worker?.destroyQuietly()
                worker = spawnShellWorker(context, workerKey, workingDir, allowExternalStorageMount)
                shWorker = worker
            }
            val active = worker ?: return@withLock null

            val sentinel = "__NEURON_SH_${UUID.randomUUID().toString().replace("-", "").take(12)}__"
            val cwdEsc = (workingDir?.canonicalPath ?: ".").replace("'", "'\"'\"'")
            val wrappedScript = buildString {
                appendLine("cd '$cwdEsc' 2>/dev/null || true")
                appendLine("{")
                appendLine(command)
                appendLine("} 2>&1")
                appendLine("__neuron_rc=$?")
                appendLine("printf '\\n${sentinel}:%d\\n' \"\$__neuron_rc\"")
            }

            val result = withTimeoutOrNull(timeoutMs) {
                runCatching {
                    active.writer.write(wrappedScript)
                    active.writer.flush()
                    val sb = StringBuilder()
                    var exitCode = 0
                    while (true) {
                        val line = active.reader.readLine() ?: return@runCatching null
                        val idx = line.indexOf("$sentinel:")
                        if (idx >= 0) {
                            if (idx > 0) sb.append(line.substring(0, idx)).append('\n')
                            exitCode = line.substring(idx + sentinel.length + 1).trim().toIntOrNull() ?: 0
                            break
                        }
                        if (sb.length < 180_000) {
                            sb.append(line).append('\n')
                        }
                    }
                    ExecOutcome(
                        exitCode = exitCode,
                        output = stripAnsiAndNoise(sb.toString()),
                        elapsedMs = System.currentTimeMillis() - started
                    )
                }.getOrNull()
            }

            if (result == null) {
                active.destroyQuietly()
                shWorker = null
                return@withLock null
            }
            result
        }
    }

    private fun spawnPythonWorker(
        context: Context?,
        workerKey: String,
        workingDir: File?,
        allowExternalStorageMount: Boolean
    ): PersistentProcess? = runCatching {
        val pyBootstrap = """
            import sys, os, json, math, re, pathlib, sqlite3, time, io, contextlib, traceback, builtins
            _WS_DIR = os.environ.get("WORKSPACE_DIR") or "."
            _orig_open = builtins.open
            _orig_path_fns = {fn: getattr(os.path, fn) for fn in ("exists", "isfile", "isdir", "abspath", "realpath", "getsize", "getmtime")}
            _orig_exists = _orig_path_fns["exists"]
            _orig_isdir = _orig_path_fns["isdir"]
            _HAS_REAL_WS_MOUNT = _orig_exists("/workspace")
            def _map_ws(p):
                if isinstance(p, os.PathLike):
                    s = os.fspath(p)
                    is_pl = True
                elif isinstance(p, (str, bytes)):
                    s = p.decode() if isinstance(p, bytes) else p
                    is_pl = False
                else:
                    return p
                if not _HAS_REAL_WS_MOUNT and (s == "/workspace" or s.startswith("/workspace/")):
                    rel = s[len("/workspace"):].lstrip("/")
                    mapped = os.path.join(_WS_DIR, rel) if rel else _WS_DIR
                    if is_pl:
                        return pathlib.Path(mapped)
                    return mapped.encode() if isinstance(p, bytes) else mapped
                return p
            builtins.open = lambda file, *a, **kw: _orig_open(_map_ws(file), *a, **kw)
            for _fn, _orig in _orig_path_fns.items():
                setattr(os.path, _fn, (lambda o: (lambda p, *a, **kw: o(_map_ws(p), *a, **kw)))(_orig))
            for _fn in ("listdir", "scandir", "stat", "lstat", "remove", "unlink", "rmdir"):
                if hasattr(os, _fn):
                    _orig = getattr(os, _fn)
                    setattr(os, _fn, (lambda o: (lambda p=".", *a, **kw: o(_map_ws(p), *a, **kw)))(_orig))
            _orig_makedirs = os.makedirs
            os.makedirs = lambda name, *a, **kw: _orig_makedirs(_map_ws(name), *a, **kw)
            while True:
                line = sys.stdin.readline()
                if not line:
                    break
                line = line.strip()
                if not line:
                    continue
                req_id = ""
                exit_code = 0
                buf = io.StringIO()
                try:
                    req = json.loads(line)
                    req_id = req.get("id", "")
                    cwd = _map_ws(req.get("cwd") or ".")
                    if isinstance(cwd, str) and _orig_isdir(cwd):
                        os.chdir(cwd)
                    _WS_DIR = os.getcwd()
                    os.environ["WORKSPACE_DIR"] = _WS_DIR
                    args = req.get("args") or []
                    script_path = _map_ws(req.get("scriptPath")) if req.get("scriptPath") else None
                    sys.argv = [script_path or "<neuron_python>"] + [str(a) for a in args]
                    ns = {"__name__": "__main__", "__file__": script_path or "<neuron_python>"}
                    with contextlib.redirect_stdout(buf), contextlib.redirect_stderr(buf):
                        if script_path:
                            with _orig_open(script_path, "r", encoding="utf-8") as f:
                                src = f.read()
                            exec(compile(src, script_path, "exec"), ns)
                        else:
                            src = req.get("code") or ""
                            exec(compile(src, "<neuron_python>", "exec"), ns)
                except SystemExit as se:
                    if isinstance(se.code, int):
                        exit_code = se.code
                    elif se.code:
                        buf.write(str(se.code) + "\n")
                        exit_code = 1
                except Exception:
                    traceback.print_exc(file=buf)
                    exit_code = 1
                resp = json.dumps({"id": req_id, "exit": exit_code, "out": buf.getvalue()})
                sys.stdout.write("__NEURON_PY__" + resp + "\n")
                sys.stdout.flush()
        """.trimIndent()
        val b64 = android.util.Base64.encodeToString(pyBootstrap.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)
        val cmd = """PY=${'$'}(command -v python3 || command -v python || true); if [ -z "${'$'}PY" ]; then exit 127; fi; exec "${'$'}PY" -u -c "import base64; exec(base64.b64decode('$b64'))" """
        val shell = LinuxEnvironment.resolveShell(context)
        val dir = workingDir?.takeIf { it.isDirectory } ?: context?.let { LinuxEnvironment.getWorkspaceDir(it) }
        val fullEnv = LinuxEnvironment.buildEnvironment(context, dir) + mapOf(
            "NO_COLOR" to "1",
            "TERM" to "dumb",
            "CLICOLOR" to "0",
            "WORKSPACE_DIR" to (dir?.canonicalPath ?: ".")
        )
        val argv = LinuxEnvironment.buildProcessCommand(context, shell, cmd, dir, allowExternalStorageMount)
        val pb = ProcessBuilder(argv).apply {
            directory(dir)
            if (shell.mode != LinuxEnvironment.ShellMode.NATIVE_TERMUX) {
                environment().remove("LD_PRELOAD")
            }
            environment().putAll(fullEnv)
            redirectErrorStream(false)
        }
        val proc = pb.start()
        PersistentProcess(
            key = workerKey,
            process = proc,
            writer = BufferedWriter(OutputStreamWriter(proc.outputStream, Charsets.UTF_8)),
            reader = BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8))
        )
    }.getOrNull()

    private fun spawnShellWorker(
        context: Context?,
        workerKey: String,
        workingDir: File?,
        allowExternalStorageMount: Boolean
    ): PersistentProcess? = runCatching {
        val shell = LinuxEnvironment.resolveShell(context)
        val dir = workingDir?.takeIf { it.isDirectory } ?: context?.let { LinuxEnvironment.getWorkspaceDir(it) }
        val fullEnv = LinuxEnvironment.buildEnvironment(context, dir) + mapOf(
            "NO_COLOR" to "1",
            "TERM" to "dumb",
            "CLICOLOR" to "0",
            "PS1" to "",
            "WORKSPACE_DIR" to (dir?.canonicalPath ?: ".")
        )
        val initScript = "export NO_COLOR=1 TERM=dumb CLICOLOR=0 WORKSPACE_DIR='${(dir?.canonicalPath ?: ".").replace("'", "'\\''")}'; exec \${SHELL:-sh}"
        val argv = if (shell.mode == LinuxEnvironment.ShellMode.NATIVE_TERMUX || shell.mode == LinuxEnvironment.ShellMode.SYSTEM_FALLBACK) {
            listOf(shell.path, "--norc", "--noprofile")
        } else {
            LinuxEnvironment.buildProcessCommand(context, shell, initScript, dir, allowExternalStorageMount)
        }
        val pb = ProcessBuilder(argv).apply {
            directory(dir)
            if (shell.mode != LinuxEnvironment.ShellMode.NATIVE_TERMUX) {
                environment().remove("LD_PRELOAD")
            }
            environment().putAll(fullEnv)
            redirectErrorStream(true)
        }
        val proc = pb.start()
        PersistentProcess(
            key = workerKey,
            process = proc,
            writer = BufferedWriter(OutputStreamWriter(proc.outputStream, Charsets.UTF_8)),
            reader = BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8))
        )
    }.getOrNull()
}
