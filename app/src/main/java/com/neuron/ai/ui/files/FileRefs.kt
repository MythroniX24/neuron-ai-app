package com.neuron.ai.ui.files

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.core.content.FileProvider
import com.neuron.ai.data.storage.DeviceStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream

/**
 * A file the chat (or an A2UI card) points at. Paths may be a device path
 * relative to shared storage, an absolute path, a `file://` URI or a
 * `content://` URI from an attachment.
 */
data class FileRef(
    val name: String,
    val uri: Uri,
    val file: File?,
    val sizeBytes: Long?,
    val mime: String?
) {
    val extension: String get() = name.substringAfterLast('.', "").lowercase()

    val isHtml: Boolean get() = extension in HTML_EXTENSIONS

    val isImage: Boolean
        get() = mime?.startsWith("image/") == true || extension in IMAGE_EXTENSIONS

    val is3dModel: Boolean get() = extension in MODEL_EXTENSIONS

    val isVideo: Boolean
        get() = mime?.startsWith("video/") == true || extension in VIDEO_EXTENSIONS

    val language: String? get() = LANGUAGE_BY_EXTENSION[extension]

    val isTextual: Boolean
        get() = language != null ||
            extension in TEXT_EXTENSIONS ||
            mime?.startsWith("text/") == true

    val sizeLabel: String
        get() = sizeBytes?.takeIf { it > 0 }?.let { bytes ->
            when {
                bytes >= 1_048_576 -> String.format("%.1f MB", bytes / 1_048_576.0)
                bytes >= 1_024 -> "${bytes / 1_024} KB"
                else -> "$bytes B"
            }
        } ?: "unknown size"

    /** File contents for the in-app code/text viewer; null when too big. */
    fun readText(context: Context, limitChars: Int = 400_000): String? = runCatching {
        if ((sizeBytes ?: 0) > 4L * 1_048_576) return null
        openStream(context)?.use { input ->
            input.bufferedReader().use { it.readText() }.take(limitChars)
        }
    }.getOrNull()

    fun openStream(context: Context): InputStream? =
        if (file != null) file.inputStream() else context.contentResolver.openInputStream(uri)

    companion object {
        private val HTML_EXTENSIONS = setOf("html", "htm", "xhtml")
        private val MODEL_EXTENSIONS = setOf(
            "glb", "gltf", "obj", "stl", "ply", "usdz", "dae", "3mf", "fbx", "off", "3ds", "blend"
        )
        private val VIDEO_EXTENSIONS = setOf("mp4", "webm", "mkv", "mov", "m4v")
        private val IMAGE_EXTENSIONS =
            setOf("png", "jpg", "jpeg", "webp", "gif", "bmp", "heic", "heif", "svg")
        private val TEXT_EXTENSIONS = setOf(
            "txt", "md", "markdown", "json", "jsonl", "xml", "csv", "tsv", "yaml", "yml",
            "toml", "ini", "cfg", "conf", "log", "gradle", "kts", "properties", "sql",
            "sh", "bash", "zsh", "bat", "ps1", "env", "gitignore", "lock", "html", "htm",
            "css", "js", "mjs", "ts", "jsx", "tsx", "kt", "java", "py", "go", "rs", "c",
            "h", "cpp", "hpp", "cs", "swift", "dart", "php", "rb", "lua"
        )
        private val LANGUAGE_BY_EXTENSION = mapOf(
            "kt" to "kotlin", "kts" to "kotlin",
            "java" to "java",
            "py" to "python",
            "js" to "javascript", "mjs" to "javascript", "cjs" to "javascript",
            "ts" to "javascript", "tsx" to "javascript", "jsx" to "javascript",
            "go" to "go",
            "rs" to "rust",
            "html" to "html", "htm" to "html",
            "css" to "css",
            "json" to "json", "jsonl" to "json",
            "md" to "markdown", "markdown" to "markdown",
            "xml" to "xml",
            "sh" to "bash", "bash" to "bash",
            "sql" to "sql",
            "yml" to "yaml", "yaml" to "yaml",
            "txt" to "text", "log" to "text", "csv" to "text"
        )

        private val FALLBACK_MIME = mapOf(
            "glb" to "model/gltf-binary",
            "gltf" to "model/gltf+json",
            "stl" to "model/stl",
            "obj" to "text/plain",
            "usdz" to "model/vnd.usdz+zip",
            "md" to "text/markdown",
            "markdown" to "text/markdown",
            "json" to "application/json",
            "csv" to "text/csv",
            "pdf" to "application/pdf",
            "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "html" to "text/html",
            "htm" to "text/html"
        )

        private data class CachedResolve(val ref: FileRef?, val expiresAtMs: Long)
        private const val RESOLVE_CACHE_TTL_MS = 12_000L
        private const val RESOLVE_CACHE_CAP = 64
        private val resolveCache = object : LinkedHashMap<String, CachedResolve>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedResolve>?): Boolean =
                size > RESOLVE_CACHE_CAP
        }

        suspend fun resolveAsync(context: Context, raw: String, explicitName: String? = null): FileRef? =
            withContext(Dispatchers.IO) { resolve(context, raw, explicitName) }

        /** Resolves any of the path shapes the agent uses into a readable file. */
        fun resolve(context: Context, raw: String, explicitName: String? = null): FileRef? {
            val decoded = runCatching { Uri.decode(raw) }.getOrDefault(raw)
            val path = decoded.trim().trim('"', '\'', '`')
            if (path.isEmpty()) return null
            if (path.startsWith("http://") || path.startsWith("https://")) return null

            val cacheKey = "$path|${explicitName.orEmpty()}"
            val nowMs = System.currentTimeMillis()
            synchronized(resolveCache) {
                resolveCache[cacheKey]?.let { hit ->
                    val stillValid = nowMs < hit.expiresAtMs &&
                        (hit.ref == null || hit.ref.file == null || (hit.ref.file.exists() && hit.ref.file.isFile))
                    if (stillValid) return hit.ref
                }
            }

            if (path.startsWith("content://")) {
                val uri = Uri.parse(path)
                val meta = queryMeta(context, uri)
                val name = explicitName ?: meta.first ?: "file"
                val ref = FileRef(
                    name = name,
                    uri = uri,
                    file = null,
                    sizeBytes = meta.second,
                    mime = runCatching { context.contentResolver.getType(uri) }.getOrNull() ?: mimeFor(name)
                )
                synchronized(resolveCache) {
                    resolveCache[cacheKey] = CachedResolve(ref, nowMs + RESOLVE_CACHE_TTL_MS)
                }
                return ref
            }

            val file = if (path.startsWith("file://")) {
                runCatching { File(Uri.parse(path).path.orEmpty()) }.getOrNull()?.takeIf { it.exists() && it.isFile }
            } else {
                findFirstExistingFile(context, path)
            } ?: explicitName?.trim()?.trim('"', '\'', '`')
                ?.takeIf { it.isNotBlank() && it != path }
                ?.let { alt -> findFirstExistingFile(context, alt) }

            val result = if (file != null) {
                val name = explicitName?.takeIf { it.isNotBlank() } ?: file.name
                FileRef(
                    name = name,
                    uri = Uri.fromFile(file),
                    file = file,
                    sizeBytes = file.length(),
                    mime = mimeFor(name)
                )
            } else {
                null
            }
            // Cache positive hits cleanly; cache negative hits shorter (3s) so newly written files appear quickly.
            val ttl = if (result != null) RESOLVE_CACHE_TTL_MS else 3_000L
            synchronized(resolveCache) {
                resolveCache[cacheKey] = CachedResolve(result, nowMs + ttl)
            }
            return result
        }

        private val SKIP_PUBLIC_MEDIA_DIRS = setOf(
            "android", "dcim", "pictures", "music", "movies", "ringtones",
            "notifications", "alarms", "podcasts", "audiobooks", "obb", "data"
        )

        private fun findFirstExistingFile(context: Context, path: String): File? {
            val clean = path.trim()
                .removePrefix("sandbox://")
                .removePrefix("./")
            if (clean.isEmpty()) return null
            val direct = File(clean)
            if (direct.isAbsolute && direct.exists() && direct.isFile) return direct

            val relative = clean.removePrefix("/")
            val pkg = context.packageName
            val stripped = relative
                .removePrefix("storage/emulated/0/")
                .removePrefix("sdcard/")
                .removePrefix("data/user/0/$pkg/files/")
                .removePrefix("data/data/$pkg/files/")
                .removePrefix("data/data/com.termux/files/home/")
                .removePrefix("data/data/com.termux/files/usr/tmp/")
                .removePrefix("data/data/com.termux/files/")
                .removePrefix("workspace/")
                .removePrefix("workspaces/")
                .removePrefix("root/")
                .removePrefix("home/")
                .let { s ->
                    if (relative.startsWith("home/") && s.contains('/')) {
                        s.substringAfter('/')
                    } else {
                        s
                    }
                }
            val relVariants = linkedSetOf(
                relative,
                stripped,
                stripped.removePrefix("studio3d/"),
                stripped.removePrefix("Download/"),
                stripped.removePrefix("Download/NeuronAI/")
            ).filter { it.isNotBlank() }

            val filesDir = context.filesDir
            val storageRoot = DeviceStorage.root(context)
            val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val documentsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
            val extFilesDir = context.getExternalFilesDir(null)

            val baseRoots = buildList {
                add(File(filesDir, "workspace/studio3d"))
                add(File(filesDir, "workspace"))
                add(File(filesDir, "studio3d"))
                add(File(filesDir, "studio3d/studio3d"))
                add(File(filesDir, "artifacts"))
                add(File(filesDir, "documents"))
                add(File(filesDir, "downloads"))
                add(File(filesDir, "captures"))
                add(File(filesDir, "attachments"))
                add(File(filesDir, "usr/home"))
                add(File(filesDir, "usr/tmp"))
                add(filesDir)
                storageRoot?.let {
                    add(File(it, "Download/NeuronAI/studio3d"))
                    add(File(it, "Download/NeuronAI"))
                    add(File(it, "Download"))
                    add(File(it, "studio3d"))
                    add(File(it, "Documents"))
                    add(it)
                }
                downloadsDir?.let { add(File(it, "NeuronAI")); add(it) }
                documentsDir?.let { add(it) }
                extFilesDir?.let { add(it) }
                val workspacesDir = File(filesDir, "workspaces")
                if (workspacesDir.isDirectory) {
                    workspacesDir.listFiles()?.forEach { wsDir ->
                        if (wsDir.isDirectory) {
                            add(File(wsDir, "studio3d"))
                            add(wsDir)
                        }
                    }
                }
                val termuxRoot = File(filesDir, "linux/termux/rootfs")
                if (termuxRoot.isDirectory) {
                    if (direct.isAbsolute) add(termuxRoot)
                    add(File(termuxRoot, "data/data/com.termux/files/home"))
                    add(File(termuxRoot, "home"))
                }
                val alpineRoot = File(filesDir, "linux/alpine/rootfs")
                if (alpineRoot.isDirectory) {
                    if (direct.isAbsolute) add(alpineRoot)
                    add(File(alpineRoot, "root"))
                    add(File(alpineRoot, "home"))
                }
            }

            // Fast O(1) stat probes first — bail out immediately on first hit without FUSE tree walks
            for (root in baseRoots) {
                for (rel in relVariants) {
                    val candidate = File(root, rel)
                    if (candidate.exists() && candidate.isFile) return candidate
                }
            }

            // Bounded deep basename scan only as a last resort, capped to 250ms total
            val baseName = File(clean).name
            if (baseName.isNotBlank() && !clean.startsWith("content://")) {
                val deadlineMs = System.currentTimeMillis() + 250L
                val searchRoots = buildList {
                    add(File(filesDir, "workspace/studio3d"))
                    add(File(filesDir, "workspace"))
                    add(File(filesDir, "studio3d"))
                    add(File(filesDir, "artifacts"))
                    add(File(filesDir, "documents"))
                    add(File(filesDir, "workspaces"))
                    add(File(filesDir, "downloads"))
                    add(File(filesDir, "attachments"))
                    add(File(filesDir, "usr/home"))
                    add(File(filesDir, "usr/tmp"))
                    storageRoot?.let {
                        add(File(it, "Download/NeuronAI"))
                        add(File(it, "Download"))
                        add(it)
                    }
                    downloadsDir?.let { add(it) }
                }
                for (root in searchRoots) {
                    if (System.currentTimeMillis() > deadlineMs) break
                    if (!root.isDirectory) continue
                    val isSharedStorage = root == storageRoot || root == downloadsDir
                    val depth = if (isSharedStorage) 1 else 4
                    findByName(root, baseName, maxDepth = depth, deadlineMs = deadlineMs, skipMediaDirs = isSharedStorage)?.let {
                        return it
                    }
                }
            }
            return null
        }

        private fun findByName(
            dir: File,
            targetName: String,
            maxDepth: Int,
            deadlineMs: Long,
            skipMediaDirs: Boolean
        ): File? {
            if (maxDepth < 0 || !dir.isDirectory || System.currentTimeMillis() > deadlineMs) return null
            val children = dir.listFiles() ?: return null
            for (child in children) {
                if (child.isFile && child.name.equals(targetName, ignoreCase = false)) return child
            }
            for (child in children) {
                if (child.isFile && child.name.equals(targetName, ignoreCase = true)) return child
            }
            if (maxDepth == 0) return null
            var scanned = 0
            for (child in children) {
                if (System.currentTimeMillis() > deadlineMs) break
                val lower = child.name.lowercase()
                if (child.isDirectory && !child.name.startsWith(".") && lower != "node_modules" &&
                    (!skipMediaDirs || lower !in SKIP_PUBLIC_MEDIA_DIRS)
                ) {
                    if (scanned++ > 32) break
                    findByName(child, targetName, maxDepth - 1, deadlineMs, skipMediaDirs)?.let { return it }
                }
            }
            return null
        }

        private fun queryMeta(context: Context, uri: Uri): Pair<String?, Long?> = runCatching {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null to null
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                val name = if (nameIndex >= 0) cursor.getString(nameIndex) else null
                val size = if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                    cursor.getLong(sizeIndex)
                } else {
                    null
                }
                name to size
            }
        }.getOrNull() ?: (null to null)

        fun mimeFor(name: String): String? {
            val ext = name.substringAfterLast('.', "").lowercase()
            return FALLBACK_MIME[ext]
                ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
        }
    }
}

private val fileIoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

private fun showFileToast(context: Context, message: String) {
    val appCtx = context.applicationContext
    if (Looper.myLooper() == Looper.getMainLooper()) {
        Toast.makeText(appCtx, message, Toast.LENGTH_SHORT).show()
    } else {
        mainHandler.post { Toast.makeText(appCtx, message, Toast.LENGTH_SHORT).show() }
    }
}

private val shareUriCache = object : LinkedHashMap<String, Uri>(32, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Uri>?): Boolean = size > 32
}

/**
 * Returns a crash-safe `content://` URI for external sharing/opening (never leaks `file://` URIs
 * which throw `FileUriExposedException` on modern Android). Falls back to copying into
 * `cacheDir/shared_exports` when a file resides outside `file_paths.xml` roots.
 */
fun toShareableUriBlocking(context: Context, ref: FileRef): Uri? {
    val appCtx = context.applicationContext
    val srcFile = ref.file
    if (srcFile == null) {
        return ref.uri.takeIf { it.scheme.equals("content", ignoreCase = true) }
    }
    if (!srcFile.exists() || !srcFile.isFile) return null
    val cacheKey = "${srcFile.absolutePath}|${srcFile.length()}|${srcFile.lastModified()}"
    synchronized(shareUriCache) {
        shareUriCache[cacheKey]?.let { return it }
    }
    val authority = "${appCtx.packageName}.fileprovider"
    val resolvedUri = runCatching { FileProvider.getUriForFile(appCtx, authority, srcFile) }.getOrNull()
        ?: runCatching { FileProvider.getUriForFile(appCtx, authority, srcFile.canonicalFile) }.getOrNull()
        ?: runCatching {
            val shareDir = File(appCtx.cacheDir, "shared_exports").apply { mkdirs() }
            val dst = File(shareDir, sanitizeName(ref.name))
            if (!dst.exists() || dst.length() != srcFile.length() || dst.lastModified() < srcFile.lastModified()) {
                srcFile.inputStream().use { input ->
                    dst.outputStream().use { output -> input.copyTo(output) }
                }
            }
            FileProvider.getUriForFile(appCtx, authority, dst)
        }.getOrNull()
    if (resolvedUri != null) {
        synchronized(shareUriCache) { shareUriCache[cacheKey] = resolvedUri }
    }
    return resolvedUri
}

suspend fun toShareableUri(context: Context, ref: FileRef): Uri? =
    withContext(Dispatchers.IO) { toShareableUriBlocking(context, ref) }

/** Saves a device file into the public Downloads folder off the Main Thread. */
fun downloadToDownloads(context: Context, ref: FileRef) {
    val appCtx = context.applicationContext
    val name = sanitizeName(ref.name)
    val safeMime = ref.mime?.takeIf { '/' in it && !it.contains('*') }
        ?: FileRef.mimeFor(name)
        ?: "application/octet-stream"
    fileIoScope.launch {
        val outcome = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = appCtx.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, safeMime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val target = runCatching {
                    resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                }.getOrNull()
                if (target != null) {
                    val copied = runCatching {
                        val input = ref.openStream(appCtx) ?: error("File unreadable")
                        input.use { ins ->
                            val out = resolver.openOutputStream(target) ?: error("Downloads stream unavailable")
                            out.use { outs -> ins.copyTo(outs) }
                        }
                        values.clear()
                        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                        resolver.update(target, values, null, null)
                        "Saved to Downloads/$name"
                    }
                    if (copied.isSuccess) return@runCatching copied.getOrThrow()
                    runCatching { resolver.delete(target, null, null) }
                }
            }
            val legacyDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                ?: appCtx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                ?: File(appCtx.filesDir, "downloads")
            val targetDir = if (legacyDir.exists() || legacyDir.mkdirs()) {
                legacyDir
            } else {
                File(appCtx.filesDir, "downloads").apply { mkdirs() }
            }
            val target = File(targetDir, name)
            val input = ref.openStream(appCtx) ?: error("File unreadable")
            input.use { ins ->
                target.outputStream().use { outs -> ins.copyTo(outs) }
            }
            runCatching {
                MediaScannerConnection.scanFile(appCtx, arrayOf(target.absolutePath), arrayOf(safeMime), null)
            }
            "Saved to ${targetDir.name}/$name"
        }
        outcome.onSuccess { msg ->
            showFileToast(appCtx, msg)
        }.onFailure { err ->
            val reason = err.message?.take(60) ?: "unknown error"
            showFileToast(appCtx, "Could not save $name ($reason)")
        }
    }
}

/** Hands the file to whichever installed app can display it, safely off UI thread. */
fun openExternally(context: Context, ref: FileRef) {
    val appCtx = context.applicationContext
    val mime = ref.mime?.takeIf { '/' in it } ?: FileRef.mimeFor(ref.name) ?: "*/*"
    fileIoScope.launch {
        val uri = toShareableUriBlocking(appCtx, ref)
        if (uri == null) {
            showFileToast(appCtx, "File unavailable: ${ref.name}")
            return@launch
        }
        mainHandler.post {
            val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val launched = runCatching { appCtx.startActivity(viewIntent) }.isSuccess
            if (!launched) {
                val chooser = Intent.createChooser(viewIntent, "Open ${ref.name}")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                val chooserLaunched = runCatching { appCtx.startActivity(chooser) }.isSuccess
                if (!chooserLaunched) {
                    showFileToast(appCtx, "No app installed to open ${ref.name}")
                }
            }
        }
    }
}

/** Opens the Android share sheet for a local or content file safely. */
fun shareFile(context: Context, ref: FileRef, subject: String = ref.name) {
    val appCtx = context.applicationContext
    val mime = ref.mime?.takeIf { '/' in it } ?: FileRef.mimeFor(ref.name) ?: "*/*"
    fileIoScope.launch {
        val uri = toShareableUriBlocking(appCtx, ref)
        if (uri == null) {
            showFileToast(appCtx, "File unavailable: ${ref.name}")
            return@launch
        }
        mainHandler.post {
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, subject)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runCatching {
                appCtx.startActivity(
                    Intent.createChooser(sendIntent, "Share $subject")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }.onFailure {
                showFileToast(appCtx, "Could not open share sheet for ${ref.name}")
            }
        }
    }
}

private fun sanitizeName(name: String): String =
    name.replace(Regex("[/\\\\:*?\"<>|]"), "_").takeIf { it.isNotBlank() } ?: "neuron-file"
