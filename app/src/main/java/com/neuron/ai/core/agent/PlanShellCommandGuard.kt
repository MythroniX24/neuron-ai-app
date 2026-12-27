package com.neuron.ai.core.agent

/**
 * Strict read-only shell command guard for `AgentMode.PLAN`
 * (combining Cline's `command-guard.ts` allow/block rules with OpenCode's
 * fail-closed dynamic-shell rejection).
 *
 * Allows fast inspection commands (`git status/diff/log`, `ls`, `cat`, `rg`,
 * `find`, `./gradlew tasks`, etc.) while blocking file mutations, redirections,
 * inline interpreters (`python -c`, `node -e`, `bash -c`), and dynamic substitutions.
 */
object PlanShellCommandGuard {

    data class Verdict(
        val allowed: Boolean,
        val reason: String? = null
    )

    private val wrappers = setOf("sudo", "env", "time", "nice", "nohup", "command", "builtin", "timeout")

    private val readOnlyBinaries = setOf(
        "ls", "ll", "la", "dir", "pwd", "cat", "head", "tail", "less", "more", "nl",
        "wc", "sort", "uniq", "cut", "tr", "fold", "fmt", "column", "diff", "cmp",
        "file", "stat", "readlink", "realpath", "basename", "dirname", "which", "type",
        "whereis", "echo", "printf", "true", "false", "test", "[", "rg", "grep",
        "egrep", "fgrep", "ag", "ack", "find", "fd", "locate", "tree", "jq", "yq",
        "md5sum", "sha1sum", "sha256sum", "uname", "id", "whoami", "date", "cal",
        "printenv", "ps", "df", "du", "free", "uptime", "nproc", "lscpu", "lsblk"
    )

    private val readOnlyGitSubcommands = setOf(
        "status", "diff", "log", "show", "rev-parse", "ls-files", "ls-tree",
        "cat-file", "describe", "shortlog", "blame", "grep", "reflog", "check-ignore"
    )

    private val blockedMutatingBinaries = setOf(
        "rm", "rmdir", "mv", "cp", "install", "touch", "mkdir", "chmod", "chown", "chgrp",
        "ln", "unlink", "dd", "mkfs", "truncate", "shred", "tee", "patch", "ed", "ex",
        "vi", "vim", "nano", "eval", "exec", "source", ".", "xargs", "pkg", "apt",
        "apt-get", "dpkg", "apk", "pip", "pip3", "npm", "pnpm", "yarn", "bun", "cargo",
        "adb", "su", "rish"
    )

    private val blockedInlineExecBinaries = setOf(
        "sh", "bash", "zsh", "ash", "dash", "fish", "python", "python3", "node",
        "ruby", "perl", "php", "lua", "awk", "gawk"
    )

    fun evaluate(rawCommand: String): Verdict {
        val cmd = rawCommand.trim()
        if (cmd.isEmpty()) return Verdict(false, "Empty command is not allowed.")

        // Fail closed on command substitution or backticks (unverifiable dynamic code).
        if (containsUnquotedSubstitutionOrRedirect(cmd)) {
            return Verdict(false, "Dynamic substitution (\$(...), `...`) or output redirection (>, >>) is blocked in Plan mode.")
        }

        val segments = splitSegments(cmd)
        if (segments.isEmpty()) return Verdict(false, "Unable to parse shell segments safely.")

        for (seg in segments) {
            val tokens = tokenize(seg)
            if (tokens.isEmpty()) continue
            var idx = 0
            // Skip inline KEY=VAL env prefixes and safe wrappers
            while (idx < tokens.size && isEnvAssign(tokens[idx])) idx++
            while (idx < tokens.size && tokens[idx] in wrappers) idx++
            if (idx >= tokens.size) continue

            val bin = tokens[idx].substringAfterLast('/').lowercase()
            val args = tokens.drop(idx + 1)

            if (bin in blockedMutatingBinaries) {
                return Verdict(false, "Mutating command '$bin' is blocked in Plan mode.")
            }

            if (bin in blockedInlineExecBinaries) {
                // Only allow version checks (--version/-V)
                if (args.size == 1 && args[0] in setOf("--version", "-v", "-V")) continue
                return Verdict(false, "Interpreter/shell execution '$bin' is blocked in Plan mode (use fs.readfile/plan tools instead).")
            }

            when (bin) {
                "find" -> {
                    val badFind = args.firstOrNull { a ->
                        val lower = a.lowercase()
                        lower == "-delete" ||
                            lower == "-exec" || lower.startsWith("-exec=") ||
                            lower == "-execdir" || lower.startsWith("-execdir=") ||
                            lower == "-ok" || lower == "-okdir" ||
                            lower == "-fls" || lower.startsWith("-fprint")
                    }
                    if (badFind != null) {
                        return Verdict(false, "Mutating/executing flag 'find $badFind' is blocked in Plan mode.")
                    }
                    continue
                }
                "sort" -> {
                    if (args.any { it == "-o" || it.startsWith("-o") && !it.startsWith("--") && it.length > 2 || it == "--output" || it.startsWith("--output=") }) {
                        return Verdict(false, "'sort -o/--output' is blocked in Plan mode.")
                    }
                    continue
                }
                "sed" -> {
                    if (args.any {
                            it == "-i" || it.startsWith("-i") || it.startsWith("--in-place") ||
                                it == "-f" || it.startsWith("-f") || it == "--file" || it.startsWith("--file=")
                        }
                    ) {
                        return Verdict(false, "In-place or file-script 'sed' is blocked in Plan mode.")
                    }
                    val suspiciousScript = args.any { arg ->
                        !arg.startsWith("-") && Regex("""(?:^|[;/])\s*(?:w|e)\b""", RegexOption.IGNORE_CASE).containsMatchIn(arg)
                    }
                    if (suspiciousScript) {
                        return Verdict(false, "Mutating/executing 'sed' command (w/e) is blocked in Plan mode.")
                    }
                    continue
                }
                "curl", "wget" -> {
                    return Verdict(false, "Network download tool '$bin' is blocked in Plan mode (use web.read/web.search).")
                }
                "git" -> {
                    val sub = args.firstOrNull { !it.startsWith("-") }?.lowercase()
                    if (sub == null || args.contains("--help") || args.contains("--version") || sub in readOnlyGitSubcommands) {
                        continue
                    }
                    if (sub == "branch" && args.none { it in setOf("-d", "-D", "-m", "-M", "-c", "-C") }) {
                        continue
                    }
                    if (sub == "stash" && args.getOrNull(args.indexOf("stash") + 1) in setOf("list", "show")) {
                        continue
                    }
                    if (sub == "worktree" && args.getOrNull(args.indexOf("worktree") + 1) == "list") {
                        continue
                    }
                    return Verdict(false, "Mutating git command 'git $sub' is blocked in Plan mode.")
                }
                "./gradlew", "gradlew" -> {
                    val task = args.firstOrNull { !it.startsWith("-") }?.lowercase()
                    if (task in setOf("tasks", "dependencies", "projects", "properties", "help")) {
                        continue
                    }
                    return Verdict(false, "Gradle task '${task ?: ""}' is blocked in Plan mode (only inspection tasks like tasks/dependencies allowed).")
                }
                else -> {
                    if (bin !in readOnlyBinaries) {
                        return Verdict(false, "Command '$bin' is not on the Plan-mode read-only allowlist.")
                    }
                }
            }
        }
        return Verdict(true, null)
    }

    private fun isEnvAssign(tok: String): Boolean =
        tok.contains('=') && !tok.startsWith("-") && tok.substringBefore('=').all { it.isLetterOrDigit() || it == '_' }

    private fun containsUnquotedSubstitutionOrRedirect(cmd: String): Boolean {
        var inSingle = false
        var inDouble = false
        var escaped = false
        var i = 0
        while (i < cmd.length) {
            val c = cmd[i]
            if (escaped) {
                escaped = false
                i++
                continue
            }
            if (c == '\\' && !inSingle) {
                escaped = true
                i++
                continue
            }
            if (c == '\'' && !inDouble) {
                inSingle = !inSingle
                i++
                continue
            }
            if (c == '"' && !inSingle) {
                inDouble = !inDouble
                i++
                continue
            }
            if (!inSingle) {
                if (c == '`') return true
                if (c == '$' && i + 1 < cmd.length && (cmd[i + 1] == '(' || cmd[i + 1] == '{')) return true
            }
            if (!inSingle && !inDouble) {
                if (c == '<' && i + 1 < cmd.length && cmd[i + 1] == '(') {
                    return true
                }
                if (c == '>') {
                    // Skip appended '>' in '>>' when checking destination, but never allow '> 1.txt'.
                    var j = i + 1
                    val isAppend = j < cmd.length && cmd[j] == '>'
                    if (isAppend) j++
                    // Only harmless patterns:
                    // - '>&1' / '>&2' (exact FD duplication, no whitespace before '&', followed by delimiter)
                    // - '>/dev/null' / '2>/dev/null' (exact /dev/null target followed by delimiter)
                    if (!isAppend && j + 1 < cmd.length && cmd[j] == '&' && (cmd[j + 1] == '1' || cmd[j + 1] == '2')) {
                        val afterFd = cmd.getOrNull(j + 2)
                        if (afterFd == null || afterFd.isWhitespace() || afterFd in charArrayOf(';', '|', '&')) {
                            i = j + 2
                            continue
                        }
                    }
                    while (j < cmd.length && cmd[j] == ' ') j++
                    if (cmd.startsWith("/dev/null", j)) {
                        val afterDevNull = cmd.getOrNull(j + "/dev/null".length)
                        if (afterDevNull == null || afterDevNull.isWhitespace() || afterDevNull in charArrayOf(';', '|', '&')) {
                            i = j + "/dev/null".length
                            continue
                        }
                    }
                    return true
                }
            }
            i++
        }
        return inSingle || inDouble // Fail closed on unclosed quotes
    }

    private fun splitSegments(cmd: String): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var inSingle = false
        var inDouble = false
        var escaped = false
        var i = 0
        while (i < cmd.length) {
            val c = cmd[i]
            if (escaped) {
                cur.append(c)
                escaped = false
                i++
                continue
            }
            if (c == '\\' && !inSingle) {
                cur.append(c)
                escaped = true
                i++
                continue
            }
            if (c == '\'' && !inDouble) {
                inSingle = !inSingle
                cur.append(c)
                i++
                continue
            }
            if (c == '"' && !inSingle) {
                inDouble = !inDouble
                cur.append(c)
                i++
                continue
            }
            if (!inSingle && !inDouble) {
                val two = if (i + 1 < cmd.length) "${cmd[i]}${cmd[i + 1]}" else ""
                if (two == "&&" || two == "||") {
                    out += cur.toString()
                    cur.clear()
                    i += 2
                    continue
                }
                if (c == '&') {
                    val prevIsRedirect = i > 0 && cmd[i - 1] == '>'
                    val nextIsRedirectNull = i + 1 < cmd.length && cmd[i + 1] == '>'
                    if (!prevIsRedirect && !nextIsRedirectNull) {
                        // Background command separator `&` splits segments so `ls & rm` cannot bypass the guard.
                        out += cur.toString()
                        cur.clear()
                        i++
                        continue
                    }
                }
                if (c == ';' || c == '|' || c == '\n') {
                    out += cur.toString()
                    cur.clear()
                    i++
                    continue
                }
            }
            cur.append(c)
            i++
        }
        if (cur.isNotEmpty()) out += cur.toString()
        return out
    }

    private fun tokenize(segment: String): List<String> {
        val tokens = mutableListOf<String>()
        val cur = StringBuilder()
        var inSingle = false
        var inDouble = false
        var escaped = false
        for (c in segment) {
            if (escaped) {
                cur.append(c)
                escaped = false
                continue
            }
            if (c == '\\' && !inSingle) {
                escaped = true
                continue
            }
            if (c == '\'' && !inDouble) {
                inSingle = !inSingle
                continue
            }
            if (c == '"' && !inSingle) {
                inDouble = !inDouble
                continue
            }
            if (!inSingle && !inDouble && c.isWhitespace()) {
                if (cur.isNotEmpty()) {
                    tokens += cur.toString()
                    cur.clear()
                }
                continue
            }
            cur.append(c)
        }
        if (cur.isNotEmpty()) tokens += cur.toString()
        return tokens
    }
}
