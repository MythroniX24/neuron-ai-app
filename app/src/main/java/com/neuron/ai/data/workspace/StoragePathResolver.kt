package com.neuron.ai.data.workspace

import java.io.File

/**
 * Unified Android storage & workspace path resolver shared by filesystem,
 * coding, document, and presentation tools.
 *
 * Prevents explicit `/sdcard/...` or `/storage/emulated/0/...` paths from
 * silently nesting inside `workspaceRoot/storage/emulated/0/...` while still
 * strictly enforcing `../` bounds and `allowOutsideWorkspace`.
 */
object StoragePathResolver {

    sealed interface Result {
        data class Allowed(val file: File) : Result
        data class Blocked(val reason: String) : Result
    }

    private val PUBLIC_STORAGE_ALIASES = setOf(
        "download",
        "downloads",
        "documents",
        "pictures",
        "dcim",
        "movies",
        "music"
    )

    fun isPublicShortcut(rawPath: String): Boolean {
        val clean = rawPath.trim().trimStart('/').replace('\\', '/')
        if (clean.isEmpty()) return false
        val firstSeg = clean.substringBefore('/').lowercase()
        return firstSeg in PUBLIC_STORAGE_ALIASES
    }

    fun normalizePublicShortcut(rawPath: String): String {
        val clean = rawPath.trim().trimStart('/').replace('\\', '/')
        val firstSeg = clean.substringBefore('/').lowercase()
        val rest = clean.substringAfter('/', "")
        val mappedRoot = when (firstSeg) {
            "downloads", "download" -> "Download"
            "documents" -> "Documents"
            "pictures" -> "Pictures"
            "dcim" -> "DCIM"
            "movies" -> "Movies"
            "music" -> "Music"
            else -> firstSeg
        }
        return if (rest.isBlank()) mappedRoot else "$mappedRoot/$rest"
    }

    fun normalizeAbsoluteAlias(rawPath: String, externalStorageRoot: File?): String? {
        val trimmed = rawPath.trim()
        if (!trimmed.startsWith("/") && !trimmed.startsWith("~/")) return null
        val extPath = externalStorageRoot?.canonicalPath?.trimEnd('/') ?: "/storage/emulated/0"
        return when {
            trimmed == "/sdcard" -> extPath
            trimmed.startsWith("/sdcard/") -> extPath + trimmed.removePrefix("/sdcard")
            trimmed.startsWith("~/") -> extPath + "/" + trimmed.removePrefix("~/")
            else -> trimmed
        }
    }

    fun isInsideDirectory(candidate: File, directory: File): Boolean {
        val rootCanon = directory.canonicalFile
        val targetCanon = candidate.canonicalFile
        val prefix = if (rootCanon.path.endsWith(File.separator)) {
            rootCanon.path
        } else {
            rootCanon.path + File.separator
        }
        return targetCanon.path == rootCanon.path || targetCanon.path.startsWith(prefix)
    }

    fun resolvePath(
        rawPath: String,
        workspaceRoot: File,
        allowOutside: Boolean,
        externalStorageRoot: File? = null
    ): Result {
        val clean = rawPath.trim()
        val wsCanon = workspaceRoot.canonicalFile
        if (clean.isEmpty() || clean == "." || clean == "/" || clean == "/workspace" || clean == "/workspace/") {
            return Result.Allowed(wsCanon)
        }

        // 1. Virtual `/workspace/...` always targets the workspace root
        if (clean.startsWith("/workspace/")) {
            val sub = clean.removePrefix("/workspace/").trimStart('/')
            val candidate = File(wsCanon, sub).canonicalFile
            return if (isInsideDirectory(candidate, wsCanon)) {
                Result.Allowed(candidate)
            } else {
                Result.Blocked("Path escapes workspace: $rawPath")
            }
        }

        // 2. Friendly Android folder shortcuts (`Download/...`, `Documents/...`, `Pictures/...`)
        if (allowOutside && !clean.startsWith("/") && isPublicShortcut(clean)) {
            val wsCandidate = File(wsCanon, clean).canonicalFile
            if (isInsideDirectory(wsCandidate, wsCanon) && wsCandidate.exists()) {
                return Result.Allowed(wsCandidate)
            }
            val extRoot = externalStorageRoot?.canonicalFile
                ?: return Result.Blocked(
                    "Shared storage access not available for '$rawPath'. " +
                        "Ask the user to grant All files access in Settings → Storage access."
                )
            val mapped = File(extRoot, normalizePublicShortcut(clean)).canonicalFile
            return if (isInsideDirectory(mapped, extRoot)) {
                Result.Allowed(mapped)
            } else {
                Result.Blocked("Path escapes external storage: $rawPath")
            }
        }

        // 3. Explicit absolute paths (`/sdcard/...`, `/storage/emulated/0/...`, `/data/...`)
        val absNormalized = normalizeAbsoluteAlias(clean, externalStorageRoot)
        if (absNormalized != null) {
            val target = runCatching { File(absNormalized).canonicalFile }.getOrNull()
                ?: return Result.Blocked("Invalid path: $rawPath")
            if (isInsideDirectory(target, wsCanon)) {
                return Result.Allowed(target)
            }
            if (!allowOutside) {
                return Result.Blocked("Path outside workspace is not permitted: $rawPath")
            }
            if (externalStorageRoot != null && isInsideDirectory(target, externalStorageRoot)) {
                return Result.Allowed(target)
            }
            // Allow app sandbox/Termux files if explicitly readable/writable
            val appOwnedPrefix = wsCanon.parentFile?.canonicalFile
            if (appOwnedPrefix != null && isInsideDirectory(target, appOwnedPrefix)) {
                return Result.Allowed(target)
            }
            return Result.Blocked("Path '$rawPath' is outside permitted storage and workspace roots.")
        }

        // 4. Relative path inside workspace
        val candidate = File(wsCanon, clean).canonicalFile
        return if (isInsideDirectory(candidate, wsCanon)) {
            Result.Allowed(candidate)
        } else {
            Result.Blocked("Path escapes workspace: $rawPath")
        }
    }
}
