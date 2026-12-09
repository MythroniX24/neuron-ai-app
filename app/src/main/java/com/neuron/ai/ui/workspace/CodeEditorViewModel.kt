package com.neuron.ai.ui.workspace

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.neuron.ai.core.conversation.Conversation
import com.neuron.ai.core.editor.EditorSettings
import com.neuron.ai.core.editor.FileInfo
import com.neuron.ai.core.editor.FileTreeNode
import com.neuron.ai.core.editor.OpenEditorTab
import com.neuron.ai.core.workspace.Workspace
import com.neuron.ai.data.workspace.WorkspaceFileOperations
import com.neuron.ai.data.workspace.WorkspaceManagerImpl
import com.neuron.ai.di.AppContainer
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class PendingFileTransferMode { COPY, MOVE }

data class PendingFileTransfer(
    val sourcePath: String,
    val sourceName: String,
    val mode: PendingFileTransferMode
)

data class CodeEditorUiState(
    val conversation: Conversation? = null,
    val activeWorkspace: Workspace? = null,
    val showWorkspacePicker: Boolean = false,
    val showExplorerPanel: Boolean = true,
    val showSearchBar: Boolean = false,
    val showFindReplace: Boolean = false,
    val searchQuery: String = "",
    val findQuery: String = "",
    val replaceQuery: String = "",
    val expandedPaths: Set<String> = emptySet(),
    val treeNodes: List<FileTreeNode> = emptyList(),
    val selectedPath: String? = null,
    val openTabs: List<OpenEditorTab> = emptyList(),
    val activeTabPath: String? = null,
    val settings: EditorSettings = EditorSettings(),
    val pendingTransfer: PendingFileTransfer? = null,
    val inspectingFileInfo: FileInfo? = null,
    val statusMessage: String? = null
) {
    val activeTab: OpenEditorTab?
        get() = openTabs.firstOrNull { it.filePath == activeTabPath } ?: openTabs.firstOrNull()
}

/**
 * ViewModel owning File Explorer state, multi-tab code editing, undo/auto-indent,
 * auto-save, find/replace, real Android SAF uploads, and workspace policy toggles.
 */
class CodeEditorViewModel(
    private val container: AppContainer,
    private val conversationId: String
) : ViewModel() {

    private val _state = MutableStateFlow(CodeEditorUiState())
    val state: StateFlow<CodeEditorUiState> = _state.asStateFlow()

    private var autoSaveJob: Job? = null

    init {
        viewModelScope.launch {
            container.settingsRepository.editorSettings.collect { loaded ->
                _state.update { it.copy(settings = loaded) }
            }
        }
        refreshWorkspace()
    }

    fun refreshWorkspace() {
        viewModelScope.launch {
            val conv = container.conversationRepository.getConversation(conversationId)
            val wsId = conv?.workspaceId
            val ws = when {
                wsId == null -> null
                wsId == WorkspaceManagerImpl.APP_WORKSPACE_ID -> container.workspaceManager.ensureAppWorkspace()
                else -> container.workspaceManager.get(wsId)
            }
            val rootPath = ws?.rootPath
            val expanded = _state.value.expandedPaths.toMutableSet().apply {
                if (rootPath != null) add(rootPath)
            }
            _state.update {
                it.copy(
                    conversation = conv,
                    activeWorkspace = ws,
                    expandedPaths = expanded,
                    selectedPath = it.selectedPath ?: rootPath
                )
            }
            rebuildTree()
        }
    }

    private suspend fun ensureConversation() {
        if (container.conversationRepository.getConversation(conversationId) == null) {
            container.conversationRepository.createConversation("New chat", conversationId)
        }
    }

    fun setNoWorkspace() {
        viewModelScope.launch {
            ensureConversation()
            container.conversationRepository.setConversationWorkspace(conversationId, null)
            _state.update { it.copy(showWorkspacePicker = false, statusMessage = "Mode: No Workspace") }
            refreshWorkspace()
        }
    }

    fun selectAppWorkspace() {
        viewModelScope.launch {
            ensureConversation()
            val ws = container.workspaceManager.ensureAppWorkspace()
            container.conversationRepository.setConversationWorkspace(conversationId, ws.id)
            _state.update { it.copy(showWorkspacePicker = false, statusMessage = null) }
            refreshWorkspace()
        }
    }

    fun selectExternalFolder(folder: File) {
        viewModelScope.launch {
            ensureConversation()
            val ws = container.workspaceManager.registerExternalFolder(folder)
            container.conversationRepository.setConversationWorkspace(conversationId, ws.id)
            _state.update {
                it.copy(
                    showWorkspacePicker = false,
                    statusMessage = "Workspace: ${folder.absolutePath}"
                )
            }
            refreshWorkspace()
        }
    }

    fun setWorkspacePolicy(allowOutside: Boolean, askPermOutside: Boolean) {
        viewModelScope.launch {
            ensureConversation()
            container.conversationRepository.setWorkspacePolicy(
                conversationId = conversationId,
                allowOutsideWorkspace = allowOutside,
                askPermissionOutsideWorkspace = askPermOutside
            )
            refreshWorkspace()
        }
    }

    fun toggleWorkspacePicker(show: Boolean) {
        _state.update { it.copy(showWorkspacePicker = show) }
    }

    fun toggleExplorerPanel() {
        _state.update { it.copy(showExplorerPanel = !it.showExplorerPanel) }
    }

    fun toggleSearchBar() {
        _state.update {
            val next = !it.showSearchBar
            it.copy(
                showSearchBar = next,
                showFindReplace = if (!next) false else it.showFindReplace,
                searchQuery = if (!next) "" else it.searchQuery
            )
        }
        viewModelScope.launch { rebuildTree() }
    }

    fun toggleFindReplace() {
        _state.update { it.copy(showFindReplace = !it.showFindReplace) }
    }

    fun setSearchQuery(q: String) {
        _state.update { it.copy(searchQuery = q) }
        viewModelScope.launch { rebuildTree() }
    }

    fun setFindQuery(q: String) {
        _state.update { it.copy(findQuery = q) }
    }

    fun setReplaceQuery(q: String) {
        _state.update { it.copy(replaceQuery = q) }
    }

    fun updateSettings(next: EditorSettings) {
        _state.update { it.copy(settings = next) }
        viewModelScope.launch {
            container.settingsRepository.setEditorSettings(next)
        }
    }

    fun clearStatus() {
        _state.update { it.copy(statusMessage = null) }
    }

    fun dismissFileInfo() {
        _state.update { it.copy(inspectingFileInfo = null) }
    }

    fun cancelTransfer() {
        _state.update { it.copy(pendingTransfer = null) }
    }

    fun startTransfer(path: String, name: String, mode: PendingFileTransferMode) {
        _state.update {
            it.copy(
                pendingTransfer = PendingFileTransfer(path, name, mode),
                statusMessage = "${if (mode == PendingFileTransferMode.COPY) "Select destination folder to copy" else "Select destination folder to move"} '$name'"
            )
        }
    }

    fun toggleDirectoryExpanded(dirPath: String) {
        val current = _state.value.expandedPaths
        val next = if (dirPath in current) current - dirPath else current + dirPath
        _state.update { it.copy(expandedPaths = next, selectedPath = dirPath) }
        viewModelScope.launch { rebuildTree() }
    }

    fun selectNode(path: String, isDirectory: Boolean) {
        if (isDirectory) {
            toggleDirectoryExpanded(path)
        } else {
            openFile(File(path))
        }
    }

    fun openFile(file: File) {
        val existing = _state.value.openTabs.firstOrNull { it.filePath == file.absolutePath }
        if (existing != null) {
            _state.update {
                it.copy(activeTabPath = existing.filePath, selectedPath = existing.filePath)
            }
            return
        }
        viewModelScope.launch {
            val res = withContext(container.dispatchers.io) {
                WorkspaceFileOperations.readFileText(file)
            }
            res.onSuccess { text ->
                val tab = OpenEditorTab(
                    filePath = file.absolutePath,
                    fileName = file.name,
                    content = text,
                    savedContent = text,
                    lastModifiedMs = file.lastModified()
                )
                _state.update {
                    it.copy(
                        openTabs = it.openTabs + tab,
                        activeTabPath = tab.filePath,
                        selectedPath = tab.filePath,
                        statusMessage = null
                    )
                }
            }.onFailure { err ->
                _state.update { it.copy(statusMessage = err.message ?: "Cannot open file") }
            }
        }
    }

    fun selectTab(filePath: String) {
        val current = _state.value.activeTab
        if (current != null && current.isDirty && _state.value.settings.autoSave) {
            saveTab(current.filePath)
        }
        _state.update { it.copy(activeTabPath = filePath, selectedPath = filePath) }
    }

    fun closeTab(filePath: String) {
        val tab = _state.value.openTabs.firstOrNull { it.filePath == filePath }
        if (tab != null && tab.isDirty && _state.value.settings.autoSave) {
            saveTab(tab.filePath)
        }
        _state.update { st ->
            val remaining = st.openTabs.filterNot { it.filePath == filePath }
            val nextActive = if (st.activeTabPath == filePath) remaining.lastOrNull()?.filePath else st.activeTabPath
            st.copy(openTabs = remaining, activeTabPath = nextActive)
        }
    }

    fun onEditorTextChange(newContent: String, selStart: Int, selEnd: Int) {
        val currentTab = _state.value.activeTab ?: return
        val settings = _state.value.settings

        var resolvedContent = newContent
        var resolvedSel = selStart

        // Auto-indent when user types a single newline
        if (settings.autoIndent && newContent.length == currentTab.content.length + 1 &&
            selStart > 0 && selStart <= newContent.length && newContent[selStart - 1] == '\n'
        ) {
            val beforeNewline = newContent.substring(0, selStart - 1)
            val prevLine = beforeNewline.substringAfterLast('\n')
            val baseIndent = prevLine.takeWhile { it == ' ' || it == '\t' }
            val extraIndent = if (prevLine.trimEnd().let { it.endsWith("{") || it.endsWith(":") }) {
                " ".repeat(settings.tabSize.coerceIn(2, 8))
            } else ""
            val insert = baseIndent + extraIndent
            if (insert.isNotEmpty()) {
                resolvedContent = newContent.substring(0, selStart) + insert + newContent.substring(selStart)
                resolvedSel = selStart + insert.length
            }
        }

        val pushUndo = if (resolvedContent != currentTab.content &&
            (currentTab.undoStack.isEmpty() || kotlin.math.abs(resolvedContent.length - currentTab.content.length) >= 4 || resolvedContent.contains('\n'))
        ) {
            (currentTab.undoStack + currentTab.content).takeLast(35)
        } else currentTab.undoStack

        val updatedTab = currentTab.copy(
            content = resolvedContent,
            selectionStart = resolvedSel.coerceIn(0, resolvedContent.length),
            selectionEnd = (if (resolvedContent == newContent) selEnd else resolvedSel).coerceIn(0, resolvedContent.length),
            undoStack = pushUndo
        )

        _state.update { st ->
            st.copy(openTabs = st.openTabs.map { if (it.filePath == updatedTab.filePath) updatedTab else it })
        }

        if (settings.autoSave && updatedTab.isDirty) {
            autoSaveJob?.cancel()
            autoSaveJob = viewModelScope.launch {
                delay(650)
                saveTab(updatedTab.filePath)
            }
        }
    }

    fun insertTabSpaces() {
        val tab = _state.value.activeTab ?: return
        val spaces = " ".repeat(_state.value.settings.tabSize.coerceIn(2, 8))
        val pos = tab.selectionStart.coerceIn(0, tab.content.length)
        val end = tab.selectionEnd.coerceIn(pos, tab.content.length)
        val updated = tab.content.substring(0, pos) + spaces + tab.content.substring(end)
        onEditorTextChange(updated, pos + spaces.length, pos + spaces.length)
    }

    fun undo() {
        val tab = _state.value.activeTab ?: return
        val previous = tab.undoStack.lastOrNull() ?: return
        val restored = tab.copy(
            content = previous,
            undoStack = tab.undoStack.dropLast(1),
            redoStack = (tab.redoStack + tab.content).takeLast(25),
            selectionStart = previous.length.coerceAtMost(tab.selectionStart),
            selectionEnd = previous.length.coerceAtMost(tab.selectionStart)
        )
        _state.update { st ->
            st.copy(openTabs = st.openTabs.map { if (it.filePath == tab.filePath) restored else it })
        }
    }

    fun replaceNext(find: String, replace: String) {
        val tab = _state.value.activeTab ?: return
        if (find.isEmpty()) return
        val startFrom = tab.selectionEnd.coerceIn(0, tab.content.length)
        val idx = tab.content.indexOf(find, startFrom, ignoreCase = true)
            .takeIf { it >= 0 } ?: tab.content.indexOf(find, 0, ignoreCase = true)
        if (idx < 0) {
            _state.update { it.copy(statusMessage = "No matches for '$find'") }
            return
        }
        val updated = tab.content.replaceRange(idx, idx + find.length, replace)
        onEditorTextChange(updated, idx + replace.length, idx + replace.length)
    }

    fun replaceAll(find: String, replace: String) {
        val tab = _state.value.activeTab ?: return
        if (find.isEmpty()) return
        val regex = Regex(Regex.escape(find), RegexOption.IGNORE_CASE)
        val matches = regex.findAll(tab.content).count()
        if (matches == 0) {
            _state.update { it.copy(statusMessage = "No matches for '$find'") }
            return
        }
        val updated = regex.replace(tab.content, Regex.escapeReplacement(replace))
        onEditorTextChange(updated, updated.length, updated.length)
        _state.update { it.copy(statusMessage = "Replaced $matches occurrence(s)") }
    }

    fun saveTab(filePath: String? = _state.value.activeTabPath) {
        val targetPath = filePath ?: return
        val tab = _state.value.openTabs.firstOrNull { it.filePath == targetPath } ?: return
        viewModelScope.launch {
            val res = withContext(container.dispatchers.io) {
                WorkspaceFileOperations.writeFileText(File(targetPath), tab.content)
            }
            res.onSuccess {
                _state.update { st ->
                    st.copy(
                        openTabs = st.openTabs.map {
                            if (it.filePath == targetPath) it.copy(savedContent = tab.content) else it
                        }
                    )
                }
            }.onFailure { err ->
                _state.update { it.copy(statusMessage = "Save error: ${err.message}") }
            }
        }
    }

    fun targetDirectoryForCreate(): File? {
        val rootPath = _state.value.activeWorkspace?.rootPath ?: return null
        val selected = _state.value.selectedPath?.let(::File)
        return when {
            selected == null -> File(rootPath)
            selected.isDirectory -> selected
            else -> selected.parentFile ?: File(rootPath)
        }
    }

    fun createFile(name: String) {
        val dir = targetDirectoryForCreate() ?: return
        viewModelScope.launch {
            val res = withContext(container.dispatchers.io) {
                WorkspaceFileOperations.createNewFile(dir, name)
            }
            res.onSuccess { file ->
                _state.update { it.copy(expandedPaths = it.expandedPaths + dir.absolutePath) }
                rebuildTree()
                openFile(file)
            }.onFailure { err ->
                _state.update { it.copy(statusMessage = err.message) }
            }
        }
    }

    fun createFolder(name: String) {
        val dir = targetDirectoryForCreate() ?: return
        viewModelScope.launch {
            val res = withContext(container.dispatchers.io) {
                WorkspaceFileOperations.createNewFolder(dir, name)
            }
            res.onSuccess { created ->
                _state.update {
                    it.copy(
                        expandedPaths = it.expandedPaths + dir.absolutePath + created.absolutePath,
                        selectedPath = created.absolutePath
                    )
                }
                rebuildTree()
            }.onFailure { err ->
                _state.update { it.copy(statusMessage = err.message) }
            }
        }
    }

    fun renameEntry(path: String, newName: String) {
        viewModelScope.launch {
            val res = withContext(container.dispatchers.io) {
                WorkspaceFileOperations.renameEntry(File(path), newName)
            }
            res.onSuccess { renamed ->
                _state.update { st ->
                    st.copy(
                        selectedPath = if (st.selectedPath == path) renamed.absolutePath else st.selectedPath,
                        activeTabPath = if (st.activeTabPath == path) renamed.absolutePath else st.activeTabPath,
                        openTabs = st.openTabs.map { tab ->
                            if (tab.filePath == path) tab.copy(filePath = renamed.absolutePath, fileName = renamed.name) else tab
                        },
                        statusMessage = "Renamed to ${renamed.name}"
                    )
                }
                rebuildTree()
            }.onFailure { err ->
                _state.update { it.copy(statusMessage = err.message) }
            }
        }
    }

    fun duplicateEntry(path: String) {
        viewModelScope.launch {
            val res = withContext(container.dispatchers.io) {
                WorkspaceFileOperations.duplicateEntry(File(path))
            }
            res.onSuccess { dup ->
                _state.update { it.copy(selectedPath = dup.absolutePath, statusMessage = "Created ${dup.name}") }
                rebuildTree()
            }.onFailure { err ->
                _state.update { it.copy(statusMessage = err.message) }
            }
        }
    }

    fun applyTransferToFolder(destDirPath: String) {
        val pending = _state.value.pendingTransfer ?: return
        viewModelScope.launch {
            val src = File(pending.sourcePath)
            val dstDir = File(destDirPath)
            val res = withContext(container.dispatchers.io) {
                when (pending.mode) {
                    PendingFileTransferMode.COPY -> WorkspaceFileOperations.copyEntry(src, dstDir)
                    PendingFileTransferMode.MOVE -> WorkspaceFileOperations.moveEntry(src, dstDir)
                }
            }
            res.onSuccess { resultFile ->
                _state.update { st ->
                    val updatedTabs = if (pending.mode == PendingFileTransferMode.MOVE) {
                        st.openTabs.map { tab ->
                            if (tab.filePath == src.absolutePath) tab.copy(filePath = resultFile.absolutePath) else tab
                        }
                    } else st.openTabs
                    val nextActive = if (pending.mode == PendingFileTransferMode.MOVE && st.activeTabPath == src.absolutePath) {
                        resultFile.absolutePath
                    } else st.activeTabPath
                    st.copy(
                        pendingTransfer = null,
                        openTabs = updatedTabs,
                        activeTabPath = nextActive,
                        expandedPaths = st.expandedPaths + dstDir.absolutePath,
                        statusMessage = "${if (pending.mode == PendingFileTransferMode.COPY) "Copied" else "Moved"} ${resultFile.name}"
                    )
                }
                rebuildTree()
            }.onFailure { err ->
                _state.update { it.copy(pendingTransfer = null, statusMessage = err.message) }
            }
        }
    }

    fun deleteEntry(path: String) {
        viewModelScope.launch {
            val target = File(path)
            val res = withContext(container.dispatchers.io) {
                WorkspaceFileOperations.deleteEntry(target)
            }
            res.onSuccess {
                _state.update { st ->
                    val remainingTabs = st.openTabs.filterNot {
                        it.filePath == path || it.filePath.startsWith(path + File.separator)
                    }
                    val nextActive = if (st.activeTabPath in remainingTabs.map { t -> t.filePath }) st.activeTabPath
                    else remainingTabs.lastOrNull()?.filePath
                    st.copy(
                        openTabs = remainingTabs,
                        activeTabPath = nextActive,
                        statusMessage = "Deleted ${target.name}"
                    )
                }
                rebuildTree()
            }.onFailure { err ->
                _state.update { it.copy(statusMessage = err.message) }
            }
        }
    }

    fun showFileInfo(path: String) {
        viewModelScope.launch {
            val info = withContext(container.dispatchers.io) {
                WorkspaceFileOperations.inspectInfo(File(path))
            }
            _state.update { it.copy(inspectingFileInfo = info) }
        }
    }

    fun importFileUri(context: Context, uri: Uri) {
        val dir = targetDirectoryForCreate() ?: return
        viewModelScope.launch {
            val res = withContext(container.dispatchers.io) {
                WorkspaceFileOperations.importDocumentUri(context, uri, dir)
            }
            res.onSuccess { imported ->
                _state.update {
                    it.copy(
                        expandedPaths = it.expandedPaths + dir.absolutePath,
                        statusMessage = "Imported ${imported.name}"
                    )
                }
                rebuildTree()
                openFile(imported)
            }.onFailure { err ->
                _state.update { it.copy(statusMessage = "Import failed: ${err.message}") }
            }
        }
    }

    fun importFolderUri(context: Context, treeUri: Uri) {
        val dir = targetDirectoryForCreate() ?: return
        viewModelScope.launch {
            val res = withContext(container.dispatchers.io) {
                WorkspaceFileOperations.importFolderTreeUri(context, treeUri, dir)
            }
            res.onSuccess { (importedDir, count) ->
                _state.update {
                    it.copy(
                        expandedPaths = it.expandedPaths + dir.absolutePath + importedDir.absolutePath,
                        selectedPath = importedDir.absolutePath,
                        statusMessage = "Imported folder '${importedDir.name}' ($count files)"
                    )
                }
                rebuildTree()
            }.onFailure { err ->
                _state.update { it.copy(statusMessage = "Folder import failed: ${err.message}") }
            }
        }
    }

    private suspend fun rebuildTree() {
        val rootPath = _state.value.activeWorkspace?.rootPath ?: return
        val expanded = _state.value.expandedPaths
        val query = _state.value.searchQuery
        val nodes = withContext(container.dispatchers.io) {
            WorkspaceFileOperations.buildFileTree(File(rootPath), expanded, query)
        }
        _state.update { it.copy(treeNodes = nodes) }
    }

    class Factory(
        private val container: AppContainer,
        private val conversationId: String
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            CodeEditorViewModel(container, conversationId) as T
    }
}
