package com.neuron.ai.ui.workspace

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.neuron.ai.core.conversation.Conversation
import com.neuron.ai.core.editor.CodeDiagnostic
import com.neuron.ai.core.editor.CodeIdeIntelligence
import com.neuron.ai.core.editor.CodeSymbol
import com.neuron.ai.core.editor.EditorLanguage
import com.neuron.ai.core.editor.EditorSettings
import com.neuron.ai.core.editor.EditorTabKind
import com.neuron.ai.core.editor.ExplorerSortOrder
import com.neuron.ai.core.editor.FileInfo
import com.neuron.ai.core.editor.FileTreeNode
import com.neuron.ai.core.editor.OpenEditorTab
import com.neuron.ai.core.workspace.Workspace
import com.neuron.ai.data.terminal.TerminalSession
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
    // Explorer starts CLOSED by default so the Code Editor fills 100% width; opens as 70% slide-over overlay
    val showExplorerPanel: Boolean = false,
    val showSearchBar: Boolean = false,
    val showFindReplace: Boolean = false,
    val findCaseSensitive: Boolean = false,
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
    val statusMessage: String? = null,
    val cursorLine: Int = 1,
    val cursorCol: Int = 1,
    val diagnostics: List<CodeDiagnostic> = emptyList(),
    val outlineSymbols: List<CodeSymbol> = emptyList(),
    val showOutlineSheet: Boolean = false,
    val showDiagnosticsSheet: Boolean = false,
    val showTerminalDrawer: Boolean = false,
    val showHtmlPreviewDialog: Boolean = false
) {
    val activeTab: OpenEditorTab?
        get() = openTabs.firstOrNull { it.filePath == activeTabPath } ?: openTabs.firstOrNull()
}

/**
 * Full-featured Coding IDE ViewModel owning 70% overlay File Explorer, real Copy/Cut/Paste/Duplicate,
 * multi-tab editing, Undo/Redo, auto-indent & bracket auto-close, symbol outline, diagnostics,
 * code formatter, HTML preview, and integrated terminal run.
 */
class CodeEditorViewModel(
    private val container: AppContainer,
    private val conversationId: String,
    private val explicitWorkspaceId: String? = null
) : ViewModel() {

    private val _state = MutableStateFlow(CodeEditorUiState())
    val state: StateFlow<CodeEditorUiState> = _state.asStateFlow()

    private var autoSaveJob: Job? = null
    private var analysisJob: Job? = null

    init {
        viewModelScope.launch {
            container.settingsRepository.editorSettings.collect { loaded ->
                val sortChanged = loaded.sortOrder != _state.value.settings.sortOrder ||
                    loaded.showHiddenFiles != _state.value.settings.showHiddenFiles
                _state.update { it.copy(settings = loaded) }
                if (sortChanged) rebuildTree()
            }
        }
        viewModelScope.launch {
            container.conversationRepository.conversations.collect { list ->
                val conv = list.find { it.id == conversationId } ?: return@collect
                val prevConv = _state.value.conversation
                if (prevConv != conv) {
                    val wsChanged = prevConv?.workspaceId != conv.workspaceId
                    _state.update { it.copy(conversation = conv) }
                    if (wsChanged) refreshWorkspace()
                }
            }
        }
        refreshWorkspace()
    }

    fun refreshWorkspace() {
        viewModelScope.launch {
            val conv = container.conversationRepository.getConversation(conversationId)
            val projectWsId = conv?.projectId?.let { pid ->
                runCatching { container.projectRepository.getProject(pid)?.workspaceId }.getOrNull()
            }
            val wsId = explicitWorkspaceId?.takeIf { it.isNotBlank() }
                ?: conv?.workspaceId
                ?: projectWsId
                ?: if (conv == null) WorkspaceManagerImpl.APP_WORKSPACE_ID else null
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

    fun getTerminalSession(): TerminalSession {
        val rootDir = _state.value.activeWorkspace?.rootPath?.let(::File)?.takeIf { it.isDirectory }
        return container.terminalManager.sessionFor(
            contextKey = conversationId,
            workspaceId = _state.value.activeWorkspace?.id,
            workingDir = rootDir
        )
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
        _state.update { current ->
            current.copy(
                conversation = current.conversation?.copy(
                    allowOutsideWorkspace = allowOutside,
                    askPermissionOutsideWorkspace = askPermOutside
                ),
                statusMessage = if (allowOutside) {
                    "Outside workspace access enabled"
                } else {
                    "AI strictly confined to workspace"
                }
            )
        }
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
        _state.update { it.copy(showWorkspacePicker = show, showExplorerPanel = false) }
    }

    fun toggleExplorerPanel() {
        _state.update { it.copy(showExplorerPanel = !it.showExplorerPanel) }
    }

    fun closeExplorerPanel() {
        _state.update { it.copy(showExplorerPanel = false) }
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

    fun toggleFindCaseSensitive() {
        _state.update { it.copy(findCaseSensitive = !it.findCaseSensitive) }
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

    fun setSortOrder(order: ExplorerSortOrder) {
        updateSettings(_state.value.settings.copy(sortOrder = order))
    }

    fun toggleShowHiddenFiles() {
        updateSettings(_state.value.settings.copy(showHiddenFiles = !_state.value.settings.showHiddenFiles))
    }

    fun updateSettings(next: EditorSettings) {
        val rebuildNeeded = next.sortOrder != _state.value.settings.sortOrder ||
            next.showHiddenFiles != _state.value.settings.showHiddenFiles
        _state.update { it.copy(settings = next) }
        viewModelScope.launch {
            container.settingsRepository.setEditorSettings(next)
            if (rebuildNeeded) rebuildTree()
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
                statusMessage = "${if (mode == PendingFileTransferMode.COPY) "Copied" else "Cut"} '$name' — tap Paste on any folder"
            )
        }
    }

    fun pasteClipboardToCurrentFolder() {
        val dir = targetDirectoryForCreate() ?: return
        applyTransferToFolder(dir.absolutePath)
    }

    fun toggleDirectoryExpanded(dirPath: String) {
        val current = _state.value.expandedPaths
        val next = if (dirPath in current) current - dirPath else current + dirPath
        _state.update { it.copy(expandedPaths = next, selectedPath = dirPath) }
        viewModelScope.launch { rebuildTree() }
    }

    fun expandAllDirectories() {
        val rootPath = _state.value.activeWorkspace?.rootPath ?: return
        val showHidden = _state.value.settings.showHiddenFiles
        viewModelScope.launch {
            val all = withContext(container.dispatchers.io) {
                WorkspaceFileOperations.collectAllDirectoryPaths(File(rootPath), showHidden)
            }
            _state.update { it.copy(expandedPaths = all) }
            rebuildTree()
        }
    }

    fun collapseAllDirectories() {
        val rootPath = _state.value.activeWorkspace?.rootPath ?: return
        _state.update { it.copy(expandedPaths = setOf(rootPath)) }
        viewModelScope.launch { rebuildTree() }
    }

    fun selectNode(path: String, isDirectory: Boolean) {
        if (isDirectory) {
            toggleDirectoryExpanded(path)
        } else {
            openFile(File(path))
            _state.update { it.copy(showExplorerPanel = false) }
        }
    }

    fun openFile(file: File) {
        val existing = _state.value.openTabs.firstOrNull { it.filePath == file.absolutePath }
        if (existing != null) {
            _state.update {
                it.copy(activeTabPath = existing.filePath, selectedPath = existing.filePath)
            }
            if (!existing.isMediaTab) {
                scheduleAnalysis(existing.content, existing.language, existing.selectionStart)
            } else {
                analysisJob?.cancel()
                _state.update { it.copy(diagnostics = emptyList(), outlineSymbols = emptyList(), showFindReplace = false) }
            }
            return
        }
        val kind = EditorTabKind.fromFileName(file.name)
        if (kind != EditorTabKind.CODE) {
            if (!file.isFile) {
                _state.update { it.copy(statusMessage = "'${file.name}' not found") }
                return
            }
            val tab = OpenEditorTab(
                filePath = file.absolutePath,
                fileName = file.name,
                content = "",
                savedContent = "",
                lastModifiedMs = file.lastModified(),
                tabKind = kind
            )
            analysisJob?.cancel()
            _state.update {
                it.copy(
                    openTabs = it.openTabs + tab,
                    activeTabPath = tab.filePath,
                    selectedPath = tab.filePath,
                    diagnostics = emptyList(),
                    outlineSymbols = emptyList(),
                    showFindReplace = false,
                    statusMessage = null
                )
            }
            syncEditorTelemetry()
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
                syncEditorTelemetry()
                scheduleAnalysis(tab.content, tab.language, tab.selectionStart)
            }.onFailure { err ->
                _state.update { it.copy(statusMessage = err.message ?: "Cannot open file") }
            }
        }
    }

    fun reloadTabFromDisk(filePath: String = _state.value.activeTabPath.orEmpty()) {
        if (filePath.isBlank()) return
        val existingTab = _state.value.openTabs.firstOrNull { it.filePath == filePath }
        if (existingTab?.isMediaTab == true) {
            val f = File(filePath)
            _state.update { st ->
                st.copy(
                    openTabs = st.openTabs.map { t ->
                        if (t.filePath == filePath) t.copy(lastModifiedMs = f.lastModified()) else t
                    },
                    statusMessage = "Reloaded ${f.name}"
                )
            }
            return
        }
        viewModelScope.launch {
            val file = File(filePath)
            val res = withContext(container.dispatchers.io) {
                WorkspaceFileOperations.readFileText(file)
            }
            res.onSuccess { text ->
                _state.update { st ->
                    st.copy(
                        openTabs = st.openTabs.map { t ->
                            if (t.filePath == filePath) t.copy(content = text, savedContent = text, undoStack = emptyList(), redoStack = emptyList())
                            else t
                        },
                        statusMessage = "Reloaded ${file.name}"
                    )
                }
                _state.value.activeTab?.let { scheduleAnalysis(it.content, it.language, it.selectionStart) }
            }.onFailure { err ->
                _state.update { it.copy(statusMessage = "Reload failed: ${err.message}") }
            }
        }
    }

    fun selectTab(filePath: String) {
        val current = _state.value.activeTab
        if (current != null && !current.isMediaTab && current.isDirty && _state.value.settings.autoSave) {
            saveTab(current.filePath)
        }
        _state.update { it.copy(activeTabPath = filePath, selectedPath = filePath) }
        syncEditorTelemetry()
        val active = _state.value.activeTab
        if (active != null && !active.isMediaTab) {
            scheduleAnalysis(active.content, active.language, active.selectionStart)
        } else {
            analysisJob?.cancel()
            _state.update { it.copy(diagnostics = emptyList(), outlineSymbols = emptyList(), showFindReplace = false) }
        }
    }

    fun closeTab(filePath: String) {
        val tab = _state.value.openTabs.firstOrNull { it.filePath == filePath }
        if (tab != null && !tab.isMediaTab && tab.isDirty && _state.value.settings.autoSave) {
            saveTab(tab.filePath)
        }
        _state.update { st ->
            val remaining = st.openTabs.filterNot { it.filePath == filePath }
            val nextActive = if (st.activeTabPath == filePath) remaining.lastOrNull()?.filePath else st.activeTabPath
            st.copy(openTabs = remaining, activeTabPath = nextActive)
        }
        syncEditorTelemetry()
        val active = _state.value.activeTab
        if (active != null && !active.isMediaTab) {
            scheduleAnalysis(active.content, active.language, active.selectionStart)
        } else {
            analysisJob?.cancel()
            _state.update { it.copy(diagnostics = emptyList(), outlineSymbols = emptyList(), cursorLine = 1, cursorCol = 1) }
        }
    }

    private fun syncEditorTelemetry() {
        val st = _state.value
        container.contextCoordinatorBridge.updateEditorTelemetry(
            conversationId = conversationId,
            activeFilePath = st.activeTabPath,
            openTabPaths = st.openTabs.map { it.filePath }
        )
    }

    fun closeOtherTabs(keepPath: String) {
        _state.update { st ->
            val keep = st.openTabs.filter { it.filePath == keepPath }
            st.copy(openTabs = keep, activeTabPath = keep.firstOrNull()?.filePath)
        }
        syncEditorTelemetry()
    }

    fun closeAllTabs() {
        saveAllTabs()
        _state.update {
            it.copy(
                openTabs = emptyList(),
                activeTabPath = null,
                diagnostics = emptyList(),
                outlineSymbols = emptyList(),
                cursorLine = 1,
                cursorCol = 1
            )
        }
    }

    fun saveAllTabs() {
        _state.value.openTabs.filter { it.isDirty }.forEach { saveTab(it.filePath) }
    }

    private var lastUndoPushMs = 0L

    fun onEditorTextChange(newContent: String, selStart: Int, selEnd: Int) {
        val currentTab = _state.value.activeTab ?: return
        if (currentTab.isMediaTab) return
        val settings = _state.value.settings

        var resolvedContent = newContent
        var resolvedSel = selStart

        val singleCharAdded = newContent.length == currentTab.content.length + 1 &&
            selStart > 0 && selStart <= newContent.length && selStart == selEnd

        if (singleCharAdded) {
            val typed = newContent[selStart - 1]
            if (settings.autoIndent && typed == '\n') {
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
            } else if (settings.autoCloseBrackets && currentTab.selectionStart == currentTab.selectionEnd) {
                val closing = when (typed) {
                    '(' -> ')'
                    '[' -> ']'
                    '{' -> '}'
                    '"' -> '"'
                    '\'' -> '\''
                    else -> null
                }
                val nextChar = newContent.getOrNull(selStart)
                if (closing != null && nextChar != closing) {
                    resolvedContent = newContent.substring(0, selStart) + closing + newContent.substring(selStart)
                    resolvedSel = selStart
                }
            }
        }

        val nowMs = System.currentTimeMillis()
        val insertedNewline = selStart > 0 && newContent.getOrNull(selStart - 1) == '\n' &&
            newContent.length > currentTab.content.length
        val pushUndo = if (resolvedContent != currentTab.content &&
            (currentTab.undoStack.isEmpty() ||
                (nowMs - lastUndoPushMs) >= 650L ||
                kotlin.math.abs(resolvedContent.length - currentTab.content.length) >= 16 ||
                insertedNewline)
        ) {
            lastUndoPushMs = nowMs
            (currentTab.undoStack + currentTab.content).takeLast(45)
        } else currentTab.undoStack

        val safeSelStart = resolvedSel.coerceIn(0, resolvedContent.length)
        val safeSelEnd = (if (resolvedContent == newContent) selEnd else resolvedSel).coerceIn(0, resolvedContent.length)

        val updatedTab = currentTab.copy(
            content = resolvedContent,
            selectionStart = safeSelStart,
            selectionEnd = safeSelEnd,
            undoStack = pushUndo,
            redoStack = if (resolvedContent != currentTab.content) emptyList() else currentTab.redoStack
        )

        val (ln, col) = CodeIdeIntelligence.cursorLineAndColumn(resolvedContent, safeSelStart)

        _state.update { st ->
            st.copy(
                openTabs = st.openTabs.map { if (it.filePath == updatedTab.filePath) updatedTab else it },
                cursorLine = ln,
                cursorCol = col
            )
        }

        scheduleAnalysis(resolvedContent, updatedTab.language, safeSelStart)

        if (settings.autoSave && updatedTab.isDirty) {
            autoSaveJob?.cancel()
            autoSaveJob = viewModelScope.launch {
                delay(650)
                saveTab(updatedTab.filePath)
            }
        }
    }

    private fun scheduleAnalysis(content: String, language: EditorLanguage, selStart: Int) {
        val (ln, col) = CodeIdeIntelligence.cursorLineAndColumn(content, selStart)
        _state.update { it.copy(cursorLine = ln, cursorCol = col) }
        analysisJob?.cancel()
        analysisJob = viewModelScope.launch {
            delay(220)
            val (diags, syms) = withContext(container.dispatchers.default) {
                CodeIdeIntelligence.analyzeDiagnostics(content, language) to
                    CodeIdeIntelligence.extractSymbols(content, language)
            }
            _state.update { it.copy(diagnostics = diags, outlineSymbols = syms) }
        }
    }

    fun insertTabSpaces() {
        val spaces = " ".repeat(_state.value.settings.tabSize.coerceIn(2, 8))
        insertSnippet(spaces, cursorOffsetFromEnd = 0)
    }

    fun insertSnippet(snippet: String, cursorOffsetFromEnd: Int = 0) {
        val tab = _state.value.activeTab ?: return
        val start = tab.selectionStart.coerceIn(0, tab.content.length)
        val end = tab.selectionEnd.coerceIn(start, tab.content.length)
        val updated = tab.content.substring(0, start) + snippet + tab.content.substring(end)
        val newCursor = (start + snippet.length - cursorOffsetFromEnd).coerceIn(0, updated.length)
        applyProgrammaticEdit(updated, newCursor, newCursor)
    }

    fun undo() {
        val tab = _state.value.activeTab ?: return
        val previous = tab.undoStack.lastOrNull() ?: return
        val restored = tab.copy(
            content = previous,
            undoStack = tab.undoStack.dropLast(1),
            redoStack = (tab.redoStack + tab.content).takeLast(30),
            selectionStart = previous.length.coerceAtMost(tab.selectionStart),
            selectionEnd = previous.length.coerceAtMost(tab.selectionStart)
        )
        _state.update { st ->
            st.copy(openTabs = st.openTabs.map { if (it.filePath == tab.filePath) restored else it })
        }
        scheduleAnalysis(restored.content, restored.language, restored.selectionStart)
    }

    fun redo() {
        val tab = _state.value.activeTab ?: return
        val next = tab.redoStack.lastOrNull() ?: return
        val restored = tab.copy(
            content = next,
            undoStack = (tab.undoStack + tab.content).takeLast(45),
            redoStack = tab.redoStack.dropLast(1),
            selectionStart = next.length.coerceAtMost(tab.selectionStart),
            selectionEnd = next.length.coerceAtMost(tab.selectionStart)
        )
        _state.update { st ->
            st.copy(openTabs = st.openTabs.map { if (it.filePath == tab.filePath) restored else it })
        }
        scheduleAnalysis(restored.content, restored.language, restored.selectionStart)
    }

    fun formatActiveDocument() {
        val tab = _state.value.activeTab ?: return
        if (tab.isMediaTab) return
        val formatted = CodeIdeIntelligence.formatCode(tab.content, tab.language, _state.value.settings.tabSize)
        if (formatted == tab.content) {
            _state.update { it.copy(statusMessage = "Already cleanly formatted") }
            return
        }
        val cursor = tab.selectionStart.coerceIn(0, formatted.length)
        applyProgrammaticEdit(formatted, cursor, cursor, status = "Formatted ${tab.fileName}")
    }

    fun toggleCommentOnActiveSelection() {
        val tab = _state.value.activeTab ?: return
        val (updated, range) = CodeIdeIntelligence.toggleLineComment(
            content = tab.content,
            selStart = tab.selectionStart,
            selEnd = tab.selectionEnd,
            language = tab.language
        )
        applyProgrammaticEdit(updated, range.first, range.last)
    }

    fun duplicateActiveLine() {
        val tab = _state.value.activeTab ?: return
        val (updated, nextCursor) = CodeIdeIntelligence.duplicateLine(tab.content, tab.selectionStart)
        applyProgrammaticEdit(updated, nextCursor, nextCursor)
    }

    fun moveActiveLine(up: Boolean) {
        val tab = _state.value.activeTab ?: return
        val (updated, nextCursor) = CodeIdeIntelligence.moveLineUpDown(tab.content, tab.selectionStart, up)
        if (updated != tab.content) applyProgrammaticEdit(updated, nextCursor, nextCursor)
    }

    fun jumpToLine(lineNumber: Int) {
        val tab = _state.value.activeTab ?: return
        val offset = CodeIdeIntelligence.offsetForLine(tab.content, lineNumber)
        val (ln, col) = CodeIdeIntelligence.cursorLineAndColumn(tab.content, offset)
        _state.update { st ->
            st.copy(
                openTabs = st.openTabs.map { if (it.filePath == tab.filePath) it.copy(selectionStart = offset, selectionEnd = offset) else it },
                cursorLine = ln,
                cursorCol = col,
                showOutlineSheet = false,
                showDiagnosticsSheet = false
            )
        }
    }

    private fun applyProgrammaticEdit(newContent: String, selStart: Int, selEnd: Int, status: String? = null) {
        val tab = _state.value.activeTab ?: return
        val updatedTab = tab.copy(
            content = newContent,
            selectionStart = selStart.coerceIn(0, newContent.length),
            selectionEnd = selEnd.coerceIn(0, newContent.length),
            undoStack = if (newContent != tab.content) (tab.undoStack + tab.content).takeLast(45) else tab.undoStack,
            redoStack = emptyList()
        )
        val (ln, col) = CodeIdeIntelligence.cursorLineAndColumn(newContent, updatedTab.selectionStart)
        _state.update { st ->
            st.copy(
                openTabs = st.openTabs.map { if (it.filePath == tab.filePath) updatedTab else it },
                cursorLine = ln,
                cursorCol = col,
                statusMessage = status ?: st.statusMessage
            )
        }
        scheduleAnalysis(newContent, updatedTab.language, updatedTab.selectionStart)
        if (_state.value.settings.autoSave && updatedTab.isDirty) {
            saveTab(updatedTab.filePath)
        }
    }

    fun replaceNext(find: String, replace: String) {
        val tab = _state.value.activeTab ?: return
        if (find.isEmpty()) return
        val ignoreCase = !_state.value.findCaseSensitive
        val startFrom = tab.selectionEnd.coerceIn(0, tab.content.length)
        val idx = tab.content.indexOf(find, startFrom, ignoreCase = ignoreCase)
            .takeIf { it >= 0 } ?: tab.content.indexOf(find, 0, ignoreCase = ignoreCase)
        if (idx < 0) {
            _state.update { it.copy(statusMessage = "No matches for '$find'") }
            return
        }
        val updated = tab.content.replaceRange(idx, idx + find.length, replace)
        applyProgrammaticEdit(updated, idx + replace.length, idx + replace.length)
    }

    fun replaceAll(find: String, replace: String) {
        val tab = _state.value.activeTab ?: return
        if (find.isEmpty()) return
        val options = if (_state.value.findCaseSensitive) emptySet() else setOf(RegexOption.IGNORE_CASE)
        val regex = Regex(Regex.escape(find), options)
        val matches = regex.findAll(tab.content).count()
        if (matches == 0) {
            _state.update { it.copy(statusMessage = "No matches for '$find'") }
            return
        }
        val updated = regex.replace(tab.content, Regex.escapeReplacement(replace))
        applyProgrammaticEdit(updated, updated.length, updated.length, status = "Replaced $matches occurrence(s)")
    }

    fun saveTab(filePath: String? = _state.value.activeTabPath) {
        val targetPath = filePath ?: return
        val tab = _state.value.openTabs.firstOrNull { it.filePath == targetPath } ?: return
        if (tab.isMediaTab) return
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

    fun toggleOutlineSheet() {
        _state.update { it.copy(showOutlineSheet = !it.showOutlineSheet, showDiagnosticsSheet = false) }
    }

    fun toggleDiagnosticsSheet() {
        _state.update { it.copy(showDiagnosticsSheet = !it.showDiagnosticsSheet, showOutlineSheet = false) }
    }

    fun toggleTerminalDrawer() {
        _state.update { it.copy(showTerminalDrawer = !it.showTerminalDrawer) }
    }

    fun toggleHtmlPreview(show: Boolean) {
        _state.update { it.copy(showHtmlPreviewDialog = show) }
    }

    fun runActiveFileInTerminal() {
        val tab = _state.value.activeTab ?: return
        if (tab.isMediaTab) return
        if (tab.isDirty) saveTab(tab.filePath)
        if (tab.language == EditorLanguage.HTML) {
            _state.update { it.copy(showHtmlPreviewDialog = true) }
            return
        }
        val escapedPath = "'" + tab.filePath.replace("'", "'\"'\"'") + "'"
        val cmd = when (tab.language) {
            EditorLanguage.PYTHON -> "python3 $escapedPath || python $escapedPath"
            EditorLanguage.JAVASCRIPT -> "node $escapedPath"
            EditorLanguage.TYPESCRIPT -> "npx tsx $escapedPath || ts-node $escapedPath"
            EditorLanguage.SHELL -> "bash $escapedPath"
            EditorLanguage.KOTLIN -> "kotlinc $escapedPath -include-runtime -d /tmp/neuron_run.jar && java -jar /tmp/neuron_run.jar"
            EditorLanguage.JAVA -> "java $escapedPath"
            EditorLanguage.GO -> "go run $escapedPath"
            EditorLanguage.DART -> "dart run $escapedPath"
            EditorLanguage.PHP -> "php $escapedPath"
            else -> {
                _state.update { it.copy(showTerminalDrawer = true) }
                return
            }
        }
        _state.update { it.copy(showTerminalDrawer = true) }
        val session = getTerminalSession()
        viewModelScope.launch {
            session.execute(command = cmd)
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

    fun createFile(name: String, withTemplate: Boolean = false) {
        val dir = targetDirectoryForCreate() ?: return
        val initial = if (withTemplate) CodeIdeIntelligence.templateContentFor(name) else ""
        viewModelScope.launch {
            val res = withContext(container.dispatchers.io) {
                WorkspaceFileOperations.createNewFile(dir, name, initialContent = initial)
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
                _state.update { it.copy(selectedPath = dup.absolutePath, statusMessage = "Duplicated as ${dup.name}") }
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
                            if (tab.filePath == src.absolutePath) tab.copy(filePath = resultFile.absolutePath, fileName = resultFile.name) else tab
                        }
                    } else st.openTabs
                    val nextActive = if (pending.mode == PendingFileTransferMode.MOVE && st.activeTabPath == src.absolutePath) {
                        resultFile.absolutePath
                    } else st.activeTabPath
                    st.copy(
                        // Keep Copy on clipboard for multi-paste; clear Move after relocate
                        pendingTransfer = if (pending.mode == PendingFileTransferMode.MOVE) null else st.pendingTransfer,
                        selectedPath = resultFile.absolutePath,
                        openTabs = updatedTabs,
                        activeTabPath = nextActive,
                        expandedPaths = st.expandedPaths + dstDir.absolutePath,
                        statusMessage = "${if (pending.mode == PendingFileTransferMode.COPY) "Pasted copy" else "Moved"} '${resultFile.name}'"
                    )
                }
                rebuildTree()
            }.onFailure { err ->
                _state.update { it.copy(statusMessage = err.message) }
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
        val sort = _state.value.settings.sortOrder
        val showHidden = _state.value.settings.showHiddenFiles
        val nodes = withContext(container.dispatchers.io) {
            WorkspaceFileOperations.buildFileTree(
                root = File(rootPath),
                expandedPaths = expanded,
                searchQuery = query,
                sortOrder = sort,
                showHiddenFiles = showHidden
            )
        }
        _state.update { it.copy(treeNodes = nodes) }
    }

    class Factory(
        private val container: AppContainer,
        private val conversationId: String,
        private val explicitWorkspaceId: String? = null
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            CodeEditorViewModel(container, conversationId, explicitWorkspaceId) as T
    }
}
