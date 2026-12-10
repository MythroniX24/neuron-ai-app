package com.neuron.ai.data.workspace

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.neuron.ai.core.editor.EditorLanguage
import com.neuron.ai.core.editor.ExplorerSortOrder
import com.neuron.ai.core.editor.FileInfo
import com.neuron.ai.core.editor.FileTreeNode
import java.io.File

/**
 * Pure Android & JVM filesystem engine backing the Code Editor & File Explorer.
 * Handles tree enumeration, search, CRUD, conflict-safe copy/move/duplicate,
 * metadata inspection, and Storage Access Framework file + recursive folder imports.
 */
object WorkspaceFileOperations {

    private const val MAX_EDITABLE_BYTES = 1_500_000L

    fun buildFileTree(
        root: File,
        expandedPaths: Set<String>,
        searchQuery: String = "",
        sortOrder: ExplorerSortOrder = ExplorerSortOrder.NAME,
        showHiddenFiles: Boolean = true
    ): List<FileTreeNode> {
        if (!root.exists() || !root.isDirectory) return emptyList()
        val trimmedQuery = searchQuery.trim()
        if (trimmedQuery.isNotBlank()) {
            return searchRecursive(root, trimmedQuery, depth = 0, sortOrder = sortOrder, showHiddenFiles = showHiddenFiles)
        }
        val out = mutableListOf<FileTreeNode>()
        // Include root directory at depth 0 (matching reference MyProject root node)
        val rootExpanded = root.absolutePath in expandedPaths
        out += FileTreeNode(
            path = root.absolutePath,
            name = root.name.ifBlank { "Workspace" },
            isDirectory = true,
            sizeBytes = 0L,
            lastModifiedMs = root.lastModified(),
            depth = 0,
            isExpanded = rootExpanded
        )
        if (rootExpanded) {
            appendChildren(
                dir = root,
                depth = 1,
                expandedPaths = expandedPaths,
                sortOrder = sortOrder,
                showHiddenFiles = showHiddenFiles,
                out = out
            )
        }
        return out
    }

    fun collectAllDirectoryPaths(root: File, showHiddenFiles: Boolean = true, maxDirs: Int = 250): Set<String> {
        if (!root.exists() || !root.isDirectory) return emptySet()
        val dirs = linkedSetOf(root.absolutePath)
        fun walk(d: File, depth: Int) {
            if (dirs.size >= maxDirs || depth > 12) return
            d.listFiles()
                ?.filter { it.isDirectory && (showHiddenFiles || !it.name.startsWith(".")) }
                ?.forEach { sub ->
                    dirs += sub.absolutePath
                    walk(sub, depth + 1)
                }
        }
        walk(root, 0)
        return dirs
    }

    private fun fileComparator(sortOrder: ExplorerSortOrder): Comparator<File> = when (sortOrder) {
        ExplorerSortOrder.NAME -> compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase() }
        ExplorerSortOrder.MODIFIED -> compareByDescending<File> { it.isDirectory }.thenByDescending { it.lastModified() }.thenBy { it.name.lowercase() }
        ExplorerSortOrder.SIZE -> compareByDescending<File> { it.isDirectory }.thenByDescending { if (it.isFile) it.length() else 0L }.thenBy { it.name.lowercase() }
        ExplorerSortOrder.TYPE -> compareByDescending<File> { it.isDirectory }.thenBy { it.name.substringAfterLast('.', "").lowercase() }.thenBy { it.name.lowercase() }
    }

    private fun appendChildren(
        dir: File,
        depth: Int,
        expandedPaths: Set<String>,
        sortOrder: ExplorerSortOrder,
        showHiddenFiles: Boolean,
        out: MutableList<FileTreeNode>
    ) {
        val children = dir.listFiles()
            ?.filter { showHiddenFiles || !it.name.startsWith(".") }
            ?.sortedWith(fileComparator(sortOrder))
            .orEmpty()
        for (child in children) {
            val isDir = child.isDirectory
            val isExp = isDir && (child.absolutePath in expandedPaths)
            out += FileTreeNode(
                path = child.absolutePath,
                name = child.name,
                isDirectory = isDir,
                sizeBytes = if (isDir) 0L else child.length(),
                lastModifiedMs = child.lastModified(),
                depth = depth,
                isExpanded = isExp
            )
            if (isExp && depth < 16) {
                appendChildren(child, depth + 1, expandedPaths, sortOrder, showHiddenFiles, out)
            }
        }
    }

    private fun searchRecursive(
        dir: File,
        query: String,
        depth: Int,
        sortOrder: ExplorerSortOrder = ExplorerSortOrder.NAME,
        showHiddenFiles: Boolean = true,
        limit: Int = 200
    ): List<FileTreeNode> {
        val hits = mutableListOf<FileTreeNode>()
        fun walk(current: File, d: Int) {
            if (hits.size >= limit || d > 12) return
            val children = current.listFiles()
                ?.filter { showHiddenFiles || !it.name.startsWith(".") }
                ?.sortedWith(fileComparator(sortOrder))
                .orEmpty()
            for (child in children) {
                if (hits.size >= limit) break
                if (child.name.contains(query, ignoreCase = true)) {
                    hits += FileTreeNode(
                        path = child.absolutePath,
                        name = child.name,
                        isDirectory = child.isDirectory,
                        sizeBytes = if (child.isDirectory) 0L else child.length(),
                        lastModifiedMs = child.lastModified(),
                        depth = 0,
                        isExpanded = false
                    )
                }
                if (child.isDirectory) walk(child, d + 1)
            }
        }
        walk(dir, depth)
        return hits
    }

    fun createNewFile(parentDir: File, fileName: String, initialContent: String = ""): Result<File> = runCatching {
        val clean = sanitizeName(fileName)
        require(clean.isNotBlank()) { "Filename cannot be empty." }
        if (!parentDir.exists()) parentDir.mkdirs()
        val target = File(parentDir, clean)
        require(!target.exists()) { "A file or folder named '$clean' already exists." }
        check(target.createNewFile()) { "Failed to create file '$clean'." }
        if (initialContent.isNotEmpty()) {
            target.writeText(initialContent, Charsets.UTF_8)
        }
        target
    }

    fun createNewFolder(parentDir: File, folderName: String): Result<File> = runCatching {
        val clean = sanitizeName(folderName)
        require(clean.isNotBlank()) { "Folder name cannot be empty." }
        val target = File(parentDir, clean)
        require(!target.exists()) { "A folder named '$clean' already exists." }
        check(target.mkdirs()) { "Failed to create folder '$clean'." }
        target
    }

    fun renameEntry(file: File, newName: String): Result<File> = runCatching {
        val clean = sanitizeName(newName)
        require(clean.isNotBlank()) { "Name cannot be empty." }
        val parent = file.parentFile ?: error("Cannot rename root directory.")
        val target = File(parent, clean)
        require(!target.exists()) { "'$clean' already exists in this folder." }
        check(file.renameTo(target)) { "Failed to rename '${file.name}' to '$clean'." }
        target
    }

    fun duplicateEntry(file: File): Result<File> = runCatching {
        val parent = file.parentFile ?: error("Cannot duplicate root directory.")
        val target = deduplicateFile(parent, copyNameFor(file.name, file.isDirectory))
        if (file.isDirectory) {
            check(file.copyRecursively(target, overwrite = false)) { "Failed to duplicate folder." }
        } else {
            file.copyTo(target, overwrite = false)
        }
        target
    }

    fun copyEntry(source: File, targetDir: File): Result<File> = runCatching {
        require(targetDir.exists() && targetDir.isDirectory) { "Destination must be an existing folder." }
        val srcCanonical = source.canonicalFile
        val dstCanonical = targetDir.canonicalFile
        if (srcCanonical.isDirectory && (dstCanonical == srcCanonical || dstCanonical.path.startsWith(srcCanonical.path + File.separator))) {
            error("Cannot copy a folder into itself.")
        }
        val preferredName = if (File(targetDir, source.name).exists()) {
            copyNameFor(source.name, source.isDirectory)
        } else {
            source.name
        }
        val dest = deduplicateFile(targetDir, preferredName)
        if (source.isDirectory) {
            check(source.copyRecursively(dest, overwrite = false)) { "Failed to copy folder." }
        } else {
            source.copyTo(dest, overwrite = false)
        }
        dest
    }

    fun moveEntry(source: File, targetDir: File): Result<File> = runCatching {
        require(targetDir.exists() && targetDir.isDirectory) { "Destination must be an existing folder." }
        val srcCanonical = source.canonicalFile
        val dstCanonical = targetDir.canonicalFile
        if (srcCanonical.isDirectory && (dstCanonical == srcCanonical || dstCanonical.path.startsWith(srcCanonical.path + File.separator))) {
            error("Cannot move a folder into itself.")
        }
        if (srcCanonical.parentFile == dstCanonical) {
            error("Already in that folder.")
        }
        val dest = deduplicateFile(targetDir, source.name)
        if (!source.renameTo(dest)) {
            if (source.isDirectory) {
                check(source.copyRecursively(dest, overwrite = false)) { "Failed to copy folder during move." }
                source.deleteRecursively()
            } else {
                source.copyTo(dest, overwrite = false)
                source.delete()
            }
        }
        dest
    }

    fun deleteEntry(file: File): Result<Unit> = runCatching {
        check(file.deleteRecursively()) { "Could not delete '${file.name}'." }
    }

    fun readFileText(file: File): Result<String> = runCatching {
        require(file.isFile) { "'${file.name}' is not a regular file." }
        require(file.length() <= MAX_EDITABLE_BYTES) { "File exceeds 1.5 MB text editor limit." }
        val bytes = file.readBytes()
        val nullBytes = bytes.take(2048).count { it == 0.toByte() }
        require(nullBytes == 0) { "'${file.name}' appears to be a binary file." }
        bytes.toString(Charsets.UTF_8)
    }

    fun writeFileText(file: File, text: String): Result<Unit> = runCatching {
        file.parentFile?.let { if (!it.exists()) it.mkdirs() }
        file.writeText(text, Charsets.UTF_8)
    }

    fun inspectInfo(file: File): FileInfo {
        val isDir = file.isDirectory
        val count = if (isDir) file.listFiles()?.size ?: 0 else 0
        val size = if (isDir) computeDirSize(file) else file.length()
        return FileInfo(
            name = file.name,
            path = file.absolutePath,
            isDirectory = isDir,
            sizeBytes = size,
            itemCount = count,
            lastModifiedMs = file.lastModified(),
            languageLabel = if (isDir) "Directory" else EditorLanguage.fromFileName(file.name).label,
            canRead = file.canRead(),
            canWrite = file.canWrite()
        )
    }

    fun importDocumentUri(context: Context, uri: Uri, targetDir: File): Result<File> = runCatching {
        if (!targetDir.exists()) targetDir.mkdirs()
        val displayName = queryDisplayName(context, uri) ?: "imported-${System.currentTimeMillis()}.txt"
        val dest = deduplicateFile(targetDir, sanitizeName(displayName).ifBlank { "imported.txt" })
        context.contentResolver.openInputStream(uri)?.use { input ->
            dest.outputStream().use { out -> input.copyTo(out) }
        } ?: error("Cannot open selected file stream.")
        dest
    }

    /**
     * Recursively imports an Android Storage Access Framework directory tree
     * using framework [DocumentsContract] APIs (no external library needed).
     */
    fun importFolderTreeUri(context: Context, treeUri: Uri, targetDir: File): Result<Pair<File, Int>> = runCatching {
        val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val rootDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)
        val rootName = queryDocumentName(context, rootDocUri) ?: "ImportedFolder"
        val destRoot = deduplicateFile(targetDir, sanitizeName(rootName).ifBlank { "ImportedFolder" })
        destRoot.mkdirs()
        var importedFiles = 0

        fun copyTreeRecursive(parentDocId: String, localDir: File) {
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
            )
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
                while (cursor.moveToNext()) {
                    val childId = cursor.getString(idCol)
                    val childName = sanitizeName(cursor.getString(nameCol) ?: "item")
                    val mime = cursor.getString(mimeCol)
                    if (childName.isBlank()) continue
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        val subDir = File(localDir, childName).apply { mkdirs() }
                        copyTreeRecursive(childId, subDir)
                    } else {
                        val fileUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
                        val destFile = deduplicateFile(localDir, childName)
                        context.contentResolver.openInputStream(fileUri)?.use { input ->
                            destFile.outputStream().use { out -> input.copyTo(out) }
                            importedFiles++
                        }
                    }
                }
            }
        }

        copyTreeRecursive(treeDocId, destRoot)
        destRoot to importedFiles
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')

    private fun queryDocumentName(context: Context, docUri: Uri): String? = runCatching {
        context.contentResolver.query(
            docUri,
            arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
            null,
            null,
            null
        )?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    private fun computeDirSize(dir: File): Long {
        var total = 0L
        dir.walkTopDown().maxDepth(8).forEach { if (it.isFile) total += it.length() }
        return total
    }

    private fun sanitizeName(raw: String): String =
        raw.trim().replace("/", "_").replace("\\", "_").take(140)

    private fun copyNameFor(name: String, isDir: Boolean): String {
        if (isDir) return "$name (copy)"
        val dot = name.lastIndexOf('.')
        return if (dot > 0) "${name.substring(0, dot)} (copy)${name.substring(dot)}" else "$name (copy)"
    }

    fun deduplicateFile(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var n = 2
        while (candidate.exists() && n < 500) {
            candidate = File(dir, "$stem ($n)$ext")
            n++
        }
        return candidate
    }
}
