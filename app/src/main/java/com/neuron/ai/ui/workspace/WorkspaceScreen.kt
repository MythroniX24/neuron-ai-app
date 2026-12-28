package com.neuron.ai.ui.workspace

import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOff
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.neuron.ai.core.editor.EditorLanguage
import com.neuron.ai.core.editor.FileInfo
import com.neuron.ai.core.editor.FileTreeNode
import com.neuron.ai.data.terminal.TerminalLine
import com.neuron.ai.data.terminal.TerminalState
import com.neuron.ai.di.AppContainer
import com.neuron.ai.ui.chat.SandboxedWebView
import com.neuron.ai.ui.chat.wrapHtmlDocumentIfFragment
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun WorkspaceScreen(
    container: AppContainer,
    conversationId: String,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val vm: CodeEditorViewModel = viewModel(
        key = "workspace-editor-$conversationId",
        factory = CodeEditorViewModel.Factory(container, conversationId)
    )
    val state by vm.state.collectAsStateWithLifecycle()
    val palette = remember(state.settings.theme) {
        EditorColorSchemes.forPreset(state.settings.theme)
    }

    var showSettingsScreen by remember { mutableStateOf(false) }
    var showNewFileDialog by remember { mutableStateOf(false) }
    var showNewFolderDialog by remember { mutableStateOf(false) }
    var showGoToLineDialog by remember { mutableStateOf(false) }
    var showQuickOpenDialog by remember { mutableStateOf(false) }
    var showSnippetsDialog by remember { mutableStateOf(false) }
    var showDocStatsDialog by remember { mutableStateOf(false) }
    var showPathInputDialog by remember { mutableStateOf(false) }
    var renamingNode by remember { mutableStateOf<FileTreeNode?>(null) }
    var deletingNode by remember { mutableStateOf<FileTreeNode?>(null) }
    val clipboardManager = androidx.compose.ui.platform.LocalClipboardManager.current

    val uploadFileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) vm.importFileUri(context, uri)
    }

    val uploadFolderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri: Uri? ->
        if (treeUri != null) vm.importFolderUri(context, treeUri)
    }

    val selectWorkspaceFolderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            val resolved = resolveTreeUriToFile(uri)
            if (resolved != null && resolved.exists() && resolved.isDirectory) {
                vm.selectExternalFolder(resolved)
            } else {
                showPathInputDialog = true
            }
        }
    }

    LaunchedEffect(state.statusMessage) {
        if (state.statusMessage != null) {
            delay(3200)
            vm.clearStatus()
        }
    }

    BackHandler(enabled = state.showExplorerPanel || showSettingsScreen) {
        when {
            showSettingsScreen -> showSettingsScreen = false
            state.showExplorerPanel -> vm.closeExplorerPanel()
        }
    }

    val screenMode = when {
        showSettingsScreen -> "settings"
        state.activeWorkspace == null || state.showWorkspacePicker -> "picker"
        else -> "editor"
    }

    AnimatedContent(
        targetState = screenMode,
        transitionSpec = {
            (slideInHorizontally(tween(260, easing = FastOutSlowInEasing)) { fullW -> fullW / 8 } + fadeIn(tween(220)))
                .togetherWith(slideOutHorizontally(tween(220, easing = FastOutSlowInEasing)) { fullW -> -fullW / 10 } + fadeOut(tween(180)))
        },
        label = "workspaceScreenTransition"
    ) { mode ->
        when (mode) {
            "settings" -> EditorSettingsScreen(
                settings = state.settings,
                palette = palette,
                activeWorkspace = state.activeWorkspace,
                allowOutsideWorkspace = state.conversation?.allowOutsideWorkspace ?: true,
                askPermissionOutsideWorkspace = state.conversation?.askPermissionOutsideWorkspace ?: false,
                onUpdateSettings = vm::updateSettings,
                onUpdateWorkspacePolicy = vm::setWorkspacePolicy,
                onChangeWorkspace = {
                    showSettingsScreen = false
                    vm.toggleWorkspacePicker(true)
                },
                onClose = { showSettingsScreen = false }
            )

            "picker" -> WorkspacePickerView(
                state = state,
                palette = palette,
                onBack = {
                    if (state.activeWorkspace != null && state.showWorkspacePicker) {
                        vm.toggleWorkspacePicker(false)
                    } else {
                        onBack()
                    }
                },
                onSelectNoWorkspace = {
                    vm.setNoWorkspace()
                    onBack()
                },
                onSelectAppWorkspace = vm::selectAppWorkspace,
                onPickExternalFolder = { selectWorkspaceFolderLauncher.launch(null) },
                onEnterPathManually = { showPathInputDialog = true },
                onUpdatePolicy = vm::setWorkspacePolicy
            )

            else -> {
                // Full-Screen Coding IDE: 100% width Code Editor by default + 70% Slide-Over File Explorer
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(palette.outerBg)
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .imePadding()
                ) {
                    // Compact IDE Top Bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            ToolbarIconSquare(
                                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "Back to Chat",
                                active = false,
                                palette = palette,
                                onClick = onBack
                            )
                            ToolbarIconSquare(
                                icon = Icons.Rounded.Menu,
                                contentDescription = "Toggle File Explorer Drawer",
                                active = state.showExplorerPanel,
                                palette = palette,
                                onClick = vm::toggleExplorerPanel
                            )
                            Column(modifier = Modifier.padding(start = 2.dp)) {
                                Text(
                                    text = state.activeTab?.fileName ?: (state.activeWorkspace?.name ?: "Workspace IDE"),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = palette.text,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = state.activeWorkspace?.name ?: "IDE",
                                    fontSize = 10.sp,
                                    color = palette.gutterText,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            if (state.activeTab != null && !state.activeTab!!.isMediaTab) {
                                ToolbarIconSquare(
                                    icon = Icons.Outlined.PlayArrow,
                                    contentDescription = if (state.activeTab?.language == EditorLanguage.HTML) "Preview HTML" else "Run File",
                                    active = state.showHtmlPreviewDialog,
                                    palette = palette,
                                    onClick = vm::runActiveFileInTerminal
                                )
                            }
                            ToolbarIconSquare(
                                icon = Icons.Rounded.Search,
                                contentDescription = "Search & Find",
                                active = state.showFindReplace,
                                palette = palette,
                                onClick = {
                                    val active = state.activeTab
                                    if (active != null && !active.isMediaTab) vm.toggleFindReplace()
                                    else showQuickOpenDialog = true
                                }
                            )
                            ToolbarIconSquare(
                                icon = Icons.Outlined.Settings,
                                contentDescription = "IDE Settings",
                                active = false,
                                palette = palette,
                                onClick = { showSettingsScreen = true }
                            )
                        }
                    }

                    // Main Full-Width Editor + Toggleable Bottom Terminal + 70% Slide-Over Overlay Explorer
                    BoxWithConstraints(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp)
                            .padding(bottom = 4.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(palette.surfaceBg)
                            .border(1.dp, palette.border, RoundedCornerShape(18.dp))
                    ) {
                        val density = LocalDensity.current
                        val drawerFraction by animateFloatAsState(
                            targetValue = if (state.showExplorerPanel) 1f else 0f,
                            animationSpec = tween(durationMillis = 480, easing = FastOutSlowInEasing),
                            label = "drawerSlide"
                        )
                        val drawerWidthDp = maxWidth * 0.85f
                        val drawerWidthPx = with(density) { drawerWidthDp.toPx() }

                        // 1. Underlying 100%-width Coding IDE Surface
                        Column(modifier = Modifier.fillMaxSize()) {
                            CodeEditorArea(
                                openTabs = state.openTabs,
                                activeTab = state.activeTab,
                                settings = state.settings,
                                palette = palette,
                                showFindReplace = state.showFindReplace,
                                findCaseSensitive = state.findCaseSensitive,
                                findQuery = state.findQuery,
                                replaceQuery = state.replaceQuery,
                                cursorLine = state.cursorLine,
                                cursorCol = state.cursorCol,
                                diagnostics = state.diagnostics,
                                onSelectTab = vm::selectTab,
                                onCloseTab = vm::closeTab,
                                onCloseOtherTabs = vm::closeOtherTabs,
                                onCloseAllTabs = vm::closeAllTabs,
                                onReloadActiveTab = { vm.reloadTabFromDisk() },
                                onSaveAllTabs = vm::saveAllTabs,
                                onTextChange = vm::onEditorTextChange,
                                onSaveActive = { vm.saveTab() },
                                onUndoActive = vm::undo,
                                onRedoActive = vm::redo,
                                onInsertTab = vm::insertTabSpaces,
                                onInsertSnippet = vm::insertSnippet,
                                onFormatCode = vm::formatActiveDocument,
                                onToggleComment = vm::toggleCommentOnActiveSelection,
                                onDuplicateLine = vm::duplicateActiveLine,
                                onMoveLine = vm::moveActiveLine,
                                onToggleOutline = vm::toggleOutlineSheet,
                                onToggleDiagnostics = vm::toggleDiagnosticsSheet,
                                onGoToLineClick = { showGoToLineDialog = true },
                                onToggleFindReplace = vm::toggleFindReplace,
                                onToggleFindCaseSensitive = vm::toggleFindCaseSensitive,
                                onFindQueryChange = vm::setFindQuery,
                                onReplaceQueryChange = vm::setReplaceQuery,
                                onReplaceNext = { vm.replaceNext(state.findQuery, state.replaceQuery) },
                                onReplaceAll = { vm.replaceAll(state.findQuery, state.replaceQuery) },
                                onOpenExplorer = vm::toggleExplorerPanel,
                                onQuickOpenFile = { showQuickOpenDialog = true },
                                onOpenSnippets = { showSnippetsDialog = true },
                                onShowDocStats = { showDocStatsDialog = true },
                                onToggleTerminal = vm::toggleTerminalDrawer,
                                onCopyFilePath = {
                                    state.activeTab?.filePath?.let { path ->
                                        clipboardManager.setText(androidx.compose.ui.text.AnnotatedString(path))
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                            )

                            AnimatedVisibility(
                                visible = state.showTerminalDrawer,
                                enter = expandVertically(tween(240, easing = FastOutSlowInEasing)) + fadeIn(),
                                exit = shrinkVertically(tween(200, easing = FastOutSlowInEasing)) + fadeOut()
                            ) {
                                IdeTerminalDrawer(
                                    vm = vm,
                                    onClose = vm::toggleTerminalDrawer
                                )
                            }
                        }

                        // 2. Backdrop Scrim (30% exposed area + behind drawer): tap anywhere outside Explorer to close
                        if (drawerFraction > 0.01f) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color.Black.copy(alpha = 0.36f * drawerFraction))
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                        onClick = vm::closeExplorerPanel
                                    )
                            )

                            // 3. 70% Width Slide-Over File Explorer Overlay Drawer
                            Box(
                                modifier = Modifier
                                    .width(drawerWidthDp)
                                    .fillMaxHeight()
                                    .graphicsLayer {
                                        translationX = -drawerWidthPx * (1f - drawerFraction)
                                    }
                                    .shadow(16.dp, RoundedCornerShape(topEnd = 16.dp, bottomEnd = 16.dp))
                                    .clip(RoundedCornerShape(topEnd = 16.dp, bottomEnd = 16.dp))
                                    .background(palette.surfaceBg)
                                    .border(
                                        width = 1.dp,
                                        color = palette.border,
                                        shape = RoundedCornerShape(topEnd = 16.dp, bottomEnd = 16.dp)
                                    )
                                    // Swallow taps inside the drawer so they don't close the scrim
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                        onClick = {}
                                    )
                            ) {
                                FileTreePanel(
                                    workspaceName = state.activeWorkspace?.name ?: "Workspace",
                                    workspacePath = state.activeWorkspace?.rootPath.orEmpty(),
                                    nodes = state.treeNodes,
                                    selectedPath = state.selectedPath,
                                    searchQuery = state.searchQuery,
                                    sortOrder = state.settings.sortOrder,
                                    showHiddenFiles = state.settings.showHiddenFiles,
                                    pendingTransfer = state.pendingTransfer,
                                    palette = palette,
                                    onSearchQueryChange = vm::setSearchQuery,
                                    onSelectNode = { node -> vm.selectNode(node.path, node.isDirectory) },
                                    onCreateNewFile = { showNewFileDialog = true },
                                    onCreateNewFolder = { showNewFolderDialog = true },
                                    onUploadFile = { uploadFileLauncher.launch(arrayOf("*/*")) },
                                    onUploadFolder = { uploadFolderLauncher.launch(null) },
                                    onRename = { node -> renamingNode = node },
                                    onDuplicate = { node -> vm.duplicateEntry(node.path) },
                                    onMove = { node -> vm.startTransfer(node.path, node.name, PendingFileTransferMode.MOVE) },
                                    onCopy = { node -> vm.startTransfer(node.path, node.name, PendingFileTransferMode.COPY) },
                                    onDelete = { node -> deletingNode = node },
                                    onFileInfo = { node -> vm.showFileInfo(node.path) },
                                    onPasteToFolder = { destDir -> vm.applyTransferToFolder(destDir) },
                                    onPasteToCurrentFolder = vm::pasteClipboardToCurrentFolder,
                                    onCancelTransfer = vm::cancelTransfer,
                                    onExpandAll = vm::expandAllDirectories,
                                    onCollapseAll = vm::collapseAllDirectories,
                                    onSortChange = vm::setSortOrder,
                                    onToggleHidden = vm::toggleShowHiddenFiles,
                                    onOpenWorkspaceSettings = { vm.toggleWorkspacePicker(true) },
                                    onOpenIdeSettings = {
                                        vm.closeExplorerPanel()
                                        showSettingsScreen = true
                                    },
                                    onCloseDrawer = vm::closeExplorerPanel
                                )
                            }
                        }

                        // Floating Status Pill
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = if (state.activeTab != null) 88.dp else 16.dp, start = 14.dp, end = 14.dp)
                        ) {
                            androidx.compose.animation.AnimatedVisibility(
                                visible = state.statusMessage != null,
                                enter = slideInVertically(tween(240, easing = FastOutSlowInEasing)) { it / 2 } + fadeIn(tween(200)),
                                exit = slideOutVertically(tween(200)) { it / 2 } + fadeOut(tween(180))
                            ) {
                                state.statusMessage?.let { msg ->
                                    Row(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(Color(0xFF0F172A).copy(alpha = 0.92f))
                                            .padding(horizontal = 12.dp, vertical = 7.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(msg, fontSize = 12.sp, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        Spacer(Modifier.width(8.dp))
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = "Dismiss",
                                            tint = Color.White.copy(alpha = 0.7f),
                                            modifier = Modifier
                                                .size(14.dp)
                                                .clickable(onClick = vm::clearStatus)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // --- Functional IDE & File Dialogs ---
    if (showNewFileDialog) {
        NewFileDialog(
            onDismiss = { showNewFileDialog = false },
            onCreate = { fileName, withTemplate ->
                showNewFileDialog = false
                vm.createFile(fileName, withTemplate)
            }
        )
    }

    if (showNewFolderDialog) {
        NewFolderDialog(
            onDismiss = { showNewFolderDialog = false },
            onCreate = { folderName ->
                showNewFolderDialog = false
                vm.createFolder(folderName)
            }
        )
    }

    if (showGoToLineDialog) {
        GoToLineDialog(
            currentLine = state.cursorLine,
            maxLines = (state.activeTab?.content?.count { it == '\n' } ?: 0) + 1,
            onDismiss = { showGoToLineDialog = false },
            onJump = { line ->
                showGoToLineDialog = false
                vm.jumpToLine(line)
            }
        )
    }

    if (state.showOutlineSheet) {
        AlertDialog(
            onDismissRequest = vm::toggleOutlineSheet,
            title = { Text("Code Outline (${state.outlineSymbols.size})") },
            text = {
                if (state.outlineSymbols.isEmpty()) {
                    Text("No functions, classes, or headings found in this file.")
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                        items(
                            items = state.outlineSymbols,
                            key = { sym -> "${sym.lineNumber}:${sym.kind}:${sym.name}" }
                        ) { sym ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { vm.jumpToLine(sym.lineNumber) }
                                    .padding(horizontal = 8.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(
                                        text = sym.kind,
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFF1D72E8),
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(5.dp))
                                            .background(Color(0xFFDBEAFE))
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                    Text(sym.name, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Text("L${sym.lineNumber}", fontSize = 11.5.sp, color = Color(0xFF64748B))
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = vm::toggleOutlineSheet) { Text("Close") }
            }
        )
    }

    if (state.showDiagnosticsSheet) {
        AlertDialog(
            onDismissRequest = vm::toggleDiagnosticsSheet,
            title = { Text("Problems (${state.diagnostics.size})") },
            text = {
                if (state.diagnostics.isEmpty()) {
                    Text("No syntax or delimiter issues detected in the current file.")
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 300.dp)) {
                        items(
                            items = state.diagnostics,
                            key = { diag -> "${diag.lineNumber}:${diag.severity}:${diag.message}" }
                        ) { diag ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { vm.jumpToLine(diag.lineNumber) }
                                    .padding(horizontal = 8.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                Text(
                                    text = "L${diag.lineNumber}",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (diag.severity == "ERROR") Color(0xFFDC2626) else Color(0xFFB45309),
                                    modifier = Modifier.padding(end = 8.dp)
                                )
                                Text(diag.message, fontSize = 12.5.sp)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = vm::toggleDiagnosticsSheet) { Text("Close") }
            }
        )
    }

    if (state.showHtmlPreviewDialog && state.activeTab != null) {
        val tab = state.activeTab!!
        Dialog(
            onDismissRequest = { vm.toggleHtmlPreview(false) },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
        ) {
            Surface(color = Color.White, modifier = Modifier.fillMaxSize().systemBarsPadding()) {
                Column(Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Color(0xFFF4F7FC))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Live Preview · ${tab.fileName}",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF0F172A)
                        )
                        IconButton(onClick = { vm.toggleHtmlPreview(false) }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Close Preview")
                        }
                    }
                    SandboxedWebView(
                        html = wrapHtmlDocumentIfFragment(tab.content),
                        reloadNonce = 0,
                        onConsoleLog = {},
                        modifier = Modifier.weight(1f).fillMaxWidth()
                    )
                }
            }
        }
    }

    renamingNode?.let { node ->
        RenameEntryDialog(
            initialName = node.name,
            isDirectory = node.isDirectory,
            onDismiss = { renamingNode = null },
            onRename = { newName ->
                renamingNode = null
                vm.renameEntry(node.path, newName)
            }
        )
    }

    deletingNode?.let { node ->
        AlertDialog(
            onDismissRequest = { deletingNode = null },
            title = { Text("Delete ${if (node.isDirectory) "Folder" else "File"}?") },
            text = {
                Text(
                    if (node.isDirectory) {
                        "Are you sure you want to permanently delete '${node.name}' and all its contents?"
                    } else {
                        "Are you sure you want to permanently delete '${node.name}'?"
                    }
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        deletingNode = null
                        vm.deleteEntry(node.path)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626))
                ) {
                    Text("Delete", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingNode = null }) { Text("Cancel") }
            }
        )
    }

    if (showQuickOpenDialog) {
        QuickOpenFileDialog(
            nodes = state.treeNodes.filter { !it.isDirectory },
            openTabs = state.openTabs,
            onDismiss = { showQuickOpenDialog = false },
            onSelectPath = { path ->
                showQuickOpenDialog = false
                vm.selectNode(path, isDirectory = false)
            }
        )
    }

    if (showSnippetsDialog && state.activeTab != null) {
        SnippetsDialog(
            language = state.activeTab!!.language,
            onDismiss = { showSnippetsDialog = false },
            onInsert = { snippet, cursorOffsetFromEnd ->
                showSnippetsDialog = false
                vm.insertSnippet(snippet, cursorOffsetFromEnd)
            }
        )
    }

    if (showDocStatsDialog && state.activeTab != null) {
        val tab = state.activeTab!!
        val text = tab.content
        val lineCount = if (text.isEmpty()) 0 else text.count { it == '\n' } + 1
        val wordCount = text.trim().split(Regex("\\s+")).count { it.isNotEmpty() }
        val byteCount = text.toByteArray(Charsets.UTF_8).size.toLong()
        AlertDialog(
            onDismissRequest = { showDocStatsDialog = false },
            title = { Text("Document Statistics") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("File: ${tab.fileName}", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    Text("Language: ${tab.language.label}", fontSize = 12.5.sp)
                    Text("Lines: $lineCount", fontSize = 12.5.sp)
                    Text("Words: $wordCount", fontSize = 12.5.sp)
                    Text("Characters: ${text.length}", fontSize = 12.5.sp)
                    Text("Size: ${formatByteCount(byteCount)}", fontSize = 12.5.sp)
                    Text("Encoding: UTF-8 · Indent: ${state.settings.tabSize} spaces", fontSize = 12.5.sp)
                }
            },
            confirmButton = {
                TextButton(onClick = { showDocStatsDialog = false }) { Text("Close") }
            }
        )
    }

    state.inspectingFileInfo?.let { info ->
        FileInfoDialog(info = info, onDismiss = vm::dismissFileInfo)
    }

    if (showPathInputDialog) {
        val defaultSd = remember { Environment.getExternalStorageDirectory().absolutePath }
        var pathDraft by remember { mutableStateOf(defaultSd) }
        AlertDialog(
            onDismissRequest = { showPathInputDialog = false },
            title = { Text("Workspace Folder Path") },
            text = {
                OutlinedTextField(
                    value = pathDraft,
                    onValueChange = { pathDraft = it },
                    label = { Text("Directory path") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    enabled = pathDraft.isNotBlank(),
                    onClick = {
                        val dir = File(pathDraft.trim())
                        if (dir.exists() && dir.isDirectory) {
                            showPathInputDialog = false
                            vm.selectExternalFolder(dir)
                        }
                    }
                ) { Text("Select") }
            },
            dismissButton = {
                TextButton(onClick = { showPathInputDialog = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun IdeTerminalDrawer(
    vm: CodeEditorViewModel,
    onClose: () -> Unit
) {
    val session = remember(vm) { vm.getTerminalSession() }
    val lines by session.output.collectAsStateWithLifecycle()
    val termState by session.state.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var cmdInput by remember { mutableStateOf("") }

    LaunchedEffect(lines.size) {
        if (lines.isNotEmpty()) {
            listState.animateScrollToItem(lines.lastIndex)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(210.dp)
            .background(Color(0xFF0B1120))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF111827))
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Outlined.Terminal, null, tint = Color(0xFF38BDF8), modifier = Modifier.size(15.dp))
                Text("IDE Terminal", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color.White)
                if (termState == TerminalState.RUNNING) {
                    Text("RUNNING", fontSize = 9.5.sp, fontWeight = FontWeight.Bold, color = Color(0xFF4ADE80))
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (termState == TerminalState.RUNNING) {
                    IconButton(onClick = { session.stop() }, modifier = Modifier.size(26.dp)) {
                        Icon(Icons.Outlined.Stop, contentDescription = "Stop", tint = Color(0xFFF87171), modifier = Modifier.size(15.dp))
                    }
                }
                IconButton(onClick = { session.clearOutput() }, modifier = Modifier.size(26.dp)) {
                    Icon(Icons.Outlined.DeleteOutline, contentDescription = "Clear", tint = Color(0xFF94A3B8), modifier = Modifier.size(15.dp))
                }
                IconButton(onClick = onClose, modifier = Modifier.size(26.dp)) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close Terminal", tint = Color(0xFF94A3B8), modifier = Modifier.size(15.dp))
                }
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            items(lines, key = { it.seq }) { line ->
                val color = when (line.stream) {
                    TerminalLine.Stream.STDERR -> Color(0xFFF87171)
                    TerminalLine.Stream.SYSTEM -> Color(0xFF38BDF8)
                    else -> Color(0xFFE2E8F0)
                }
                Text(
                    text = line.text,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = color
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF111827))
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("$ ", fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = Color(0xFF4ADE80))
            BasicTextField(
                value = cmdInput,
                onValueChange = { cmdInput = it },
                singleLine = true,
                textStyle = TextStyle(color = Color.White, fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                cursorBrush = SolidColor(Color(0xFF38BDF8)),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(
                    onSend = {
                        val c = cmdInput.trim()
                        if (c.isNotEmpty()) {
                            cmdInput = ""
                            scope.launch { session.execute(command = c, persistWorkingDir = true) }
                        }
                    }
                ),
                modifier = Modifier.weight(1f)
            )
            IconButton(
                enabled = cmdInput.isNotBlank(),
                onClick = {
                    val c = cmdInput.trim()
                    if (c.isNotEmpty()) {
                        cmdInput = ""
                        scope.launch { session.execute(command = c, persistWorkingDir = true) }
                    }
                },
                modifier = Modifier.size(26.dp)
            ) {
                Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Execute", tint = Color(0xFF38BDF8), modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
private fun ToolbarIconSquare(
    icon: ImageVector,
    contentDescription: String,
    active: Boolean,
    palette: EditorColorScheme,
    onClick: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.90f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "toolbarScale"
    )
    val bgColor by animateColorAsState(
        targetValue = if (active) palette.activeRowBg else palette.surfaceBg,
        animationSpec = tween(200),
        label = "toolbarBg"
    )
    val borderColor by animateColorAsState(
        targetValue = if (active) Color(0xFF93C5FD) else palette.border,
        animationSpec = tween(200),
        label = "toolbarBorder"
    )
    Box(
        modifier = Modifier
            .size(36.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(10.dp))
            .background(bgColor)
            .border(width = 1.dp, color = borderColor, shape = RoundedCornerShape(10.dp))
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = Color(0xFF1D4ED8),
            modifier = Modifier.size(19.dp)
        )
    }
}

@Composable
private fun NewFileDialog(
    onDismiss: () -> Unit,
    onCreate: (String, Boolean) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var useTemplate by remember { mutableStateOf(true) }
    val extensions = listOf(".kt", ".java", ".py", ".js", ".ts", ".html", ".css", ".json", ".xml", ".md", ".sh", ".sql", ".yaml", ".txt")
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New File") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Filename (e.g. MainActivity.kt)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    extensions.forEach { ext ->
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(0xFFEFF6FF))
                                .border(1.dp, Color(0xFFBFDBFE), RoundedCornerShape(8.dp))
                                .clickable {
                                    val base = name.trim().substringBeforeLast('.')
                                    name = if (base.isEmpty()) "main$ext" else "$base$ext"
                                }
                                .padding(horizontal = 9.dp, vertical = 4.dp)
                        ) {
                            Text(ext, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF1D4ED8))
                        }
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.clickable { useTemplate = !useTemplate }
                ) {
                    Checkbox(checked = useTemplate, onCheckedChange = { useTemplate = it })
                    Text("Include starter boilerplate template", fontSize = 12.5.sp)
                }
            }
        },
        confirmButton = {
            Button(
                enabled = name.isNotBlank(),
                onClick = { onCreate(name.trim(), useTemplate) },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1D72E8))
            ) { Text("Create", color = Color.White) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun GoToLineDialog(
    currentLine: Int,
    maxLines: Int,
    onDismiss: () -> Unit,
    onJump: (Int) -> Unit
) {
    var draft by remember(currentLine) { mutableStateOf(currentLine.toString()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Go to Line") },
        text = {
            OutlinedTextField(
                value = draft,
                onValueChange = { txt -> draft = txt.filter { it.isDigit() } },
                label = { Text("Line number (1..$maxLines)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            Button(
                enabled = draft.toIntOrNull() != null,
                onClick = { onJump((draft.toIntOrNull() ?: 1).coerceIn(1, maxLines)) },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1D72E8))
            ) { Text("Jump", color = Color.White) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun NewFolderDialog(
    onDismiss: () -> Unit,
    onCreate: (String) -> Unit
) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New Folder") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Folder name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            Button(
                enabled = name.isNotBlank(),
                onClick = { onCreate(name.trim()) },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1D72E8))
            ) { Text("Create", color = Color.White) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun RenameEntryDialog(
    initialName: String,
    isDirectory: Boolean,
    onDismiss: () -> Unit,
    onRename: (String) -> Unit
) {
    var name by remember(initialName) { mutableStateOf(initialName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename ${if (isDirectory) "Folder" else "File"}") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("New name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            Button(
                enabled = name.isNotBlank() && name.trim() != initialName,
                onClick = { onRename(name.trim()) },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1D72E8))
            ) { Text("Rename", color = Color.White) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun FileInfoDialog(info: FileInfo, onDismiss: () -> Unit) {
    val formatter = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(info.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                InfoRow("Type", info.languageLabel)
                InfoRow("Size", formatByteCount(info.sizeBytes))
                if (info.isDirectory) InfoRow("Items", "${info.itemCount}")
                InfoRow("Modified", formatter.format(Date(info.lastModifiedMs)))
                InfoRow("Access", "${if (info.canRead) "Read" else "No Read"} / ${if (info.canWrite) "Write" else "Read-Only"}")
                InfoRow("Path", info.path)
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1D72E8))
            ) { Text("Close", color = Color.White) }
        }
    )
}

@Composable
private fun InfoRow(label: String, value: String) {
    Column {
        Text(label, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF64748B))
        Text(value, fontSize = 12.5.sp, color = Color(0xFF0F172A))
    }
}

private fun formatByteCount(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
}

@Composable
private fun WorkspacePickerView(
    state: CodeEditorUiState,
    palette: EditorColorScheme,
    onBack: () -> Unit,
    onSelectNoWorkspace: () -> Unit,
    onSelectAppWorkspace: () -> Unit,
    onPickExternalFolder: () -> Unit,
    onEnterPathManually: () -> Unit,
    onUpdatePolicy: (Boolean, Boolean) -> Unit
) {
    val currentId = state.conversation?.workspaceId
    val allowOutside = state.conversation?.allowOutsideWorkspace ?: true
    val askOutside = state.conversation?.askPermissionOutsideWorkspace ?: false

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.outerBg)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ToolbarIconSquare(
                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "Back",
                active = false,
                palette = palette,
                onClick = onBack
            )
            Spacer(Modifier.width(12.dp))
            Text(
                text = "Workspace",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = palette.text
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            WorkspaceModeCard(
                icon = Icons.Outlined.FolderOff,
                title = "No Workspace",
                subtitle = "AI works anywhere without binding a project folder.",
                selected = currentId == null,
                palette = palette,
                onClick = onSelectNoWorkspace
            )
            WorkspaceModeCard(
                icon = Icons.Outlined.Folder,
                title = "App Workspace",
                subtitle = "Open built-in private project workspace with Coding IDE.",
                selected = currentId == "app-workspace",
                palette = palette,
                onClick = onSelectAppWorkspace
            )
            WorkspaceModeCard(
                icon = Icons.Outlined.FolderOpen,
                title = "Select Folder",
                subtitle = state.activeWorkspace?.takeIf { currentId != "app-workspace" }?.rootPath
                    ?: "Choose any folder on device storage to browse & code.",
                selected = currentId != null && currentId != "app-workspace",
                palette = palette,
                onClick = onPickExternalFolder,
                trailingAction = {
                    OutlinedButton(onClick = onEnterPathManually, shape = RoundedCornerShape(8.dp)) {
                        Text("Enter Path", fontSize = 11.5.sp)
                    }
                }
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(palette.surfaceBg)
                    .border(1.dp, palette.border, RoundedCornerShape(16.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "AI Access Controls",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF1D72E8)
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Access Outside Workspace", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = palette.text)
                        Text("Allow AI to read & modify files outside selected folder", fontSize = 11.5.sp, color = palette.gutterText)
                    }
                    Switch(
                        checked = allowOutside,
                        onCheckedChange = { onUpdatePolicy(it, askOutside) },
                        colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = Color(0xFF1D72E8))
                    )
                }
                HorizontalDivider(color = palette.border)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Ask Permission Outside", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = palette.text)
                        Text("Require confirmation before editing files outside workspace", fontSize = 11.5.sp, color = palette.gutterText)
                    }
                    Switch(
                        checked = askOutside,
                        enabled = allowOutside,
                        onCheckedChange = { onUpdatePolicy(allowOutside, it) },
                        colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = Color(0xFF1D72E8))
                    )
                }
            }
        }
    }
}

@Composable
private fun WorkspaceModeCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    selected: Boolean,
    palette: EditorColorScheme,
    onClick: () -> Unit,
    trailingAction: (@Composable () -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(if (selected) palette.activeRowBg else palette.surfaceBg)
            .border(
                width = if (selected) 1.5.dp else 1.dp,
                color = if (selected) Color(0xFF1D72E8) else palette.border,
                shape = RoundedCornerShape(16.dp)
            )
            .clickable(onClick = onClick)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Color(0xFF1D72E8),
            modifier = Modifier.size(24.dp)
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = palette.text)
            Text(subtitle, fontSize = 12.sp, color = palette.gutterText, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (trailingAction != null) {
            Spacer(Modifier.width(8.dp))
            trailingAction()
        } else if (selected) {
            Icon(Icons.Rounded.Check, contentDescription = "Selected", tint = Color(0xFF1D72E8))
        }
    }
}

private fun resolveTreeUriToFile(uri: Uri): File? = runCatching {
    val docId = DocumentsContract.getTreeDocumentId(uri) ?: return null
    val parts = docId.split(":")
    val rootId = parts.firstOrNull() ?: return null
    val rel = parts.getOrNull(1).orEmpty()
    if (rootId.equals("primary", ignoreCase = true)) {
        val base = Environment.getExternalStorageDirectory()
        if (rel.isBlank()) base else File(base, rel)
    } else if (rootId.equals("home", ignoreCase = true)) {
        val docs = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
        if (rel.isBlank()) docs else File(docs, rel)
    } else {
        val candidate = File("/storage/$rootId", rel)
        candidate.takeIf { it.exists() }
    }
}.getOrNull()

@Composable
private fun QuickOpenFileDialog(
    nodes: List<FileTreeNode>,
    openTabs: List<com.neuron.ai.core.editor.OpenEditorTab>,
    onDismiss: () -> Unit,
    onSelectPath: (String) -> Unit
) {
    var query by remember { mutableStateOf("") }
    val combined = remember(nodes, openTabs, query) {
        val openSet = openTabs.map { it.filePath }.toSet()
        val allPaths = (openTabs.map { it.filePath to it.fileName } + nodes.map { it.path to it.name })
            .distinctBy { it.first }
        allPaths.filter { (path, name) ->
            query.isBlank() || name.contains(query, ignoreCase = true) || path.contains(query, ignoreCase = true)
        }.sortedByDescending { (path, _) -> path in openSet }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Quick Open File") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Type filename or path...") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (combined.isEmpty()) {
                    Text("No matching files found.", fontSize = 12.5.sp, color = Color(0xFF64748B))
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 260.dp)) {
                        items(
                            items = combined,
                            key = { (path, _) -> path }
                        ) { (path, name) ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable { onSelectPath(path) }
                                    .padding(horizontal = 8.dp, vertical = 7.dp)
                            ) {
                                Text(name, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(path.substringAfterLast('/', path), fontSize = 10.5.sp, color = Color(0xFF64748B), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

@Composable
private fun SnippetsDialog(
    language: EditorLanguage,
    onDismiss: () -> Unit,
    onInsert: (snippet: String, cursorOffsetFromEnd: Int) -> Unit
) {
    val snippets = remember(language) {
        when (language) {
            EditorLanguage.KOTLIN -> listOf(
                Triple("Function", "fun name() {\n    \n}", 2),
                Triple("Data Class", "data class Item(\n    val id: String\n)", 0),
                Triple("Composable", "@Composable\nfun Screen() {\n    \n}", 2),
                Triple("Try / Catch", "try {\n    \n} catch (e: Exception) {\n    \n}", 26)
            )
            EditorLanguage.PYTHON -> listOf(
                Triple("Main Guard", "def main():\n    pass\n\nif __name__ == \"__main__\":\n    main()\n", 0),
                Triple("Function", "def solve(x):\n    return x\n", 0),
                Triple("Try / Except", "try:\n    pass\nexcept Exception as exc:\n    print(exc)\n", 0)
            )
            EditorLanguage.JAVASCRIPT, EditorLanguage.TYPESCRIPT -> listOf(
                Triple("Async Function", "async function run() {\n  \n}", 2),
                Triple("Fetch JSON", "const res = await fetch(\"\");\nconst data = await res.json();", 0),
                Triple("Console Log", "console.log();", 2)
            )
            EditorLanguage.HTML -> listOf(
                Triple("HTML5 Starter", "<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n  <meta charset=\"UTF-8\">\n  <title>App</title>\n</head>\n<body>\n  \n</body>\n</html>", 16),
                Triple("Flex Container", "<div style=\"display:flex;gap:12px;align-items:center;\">\n  \n</div>", 8)
            )
            else -> listOf(
                Triple("TODO Note", "// TODO: ", 0),
                Triple("Block Comment", "/*\n * \n */", 4),
                Triple("JSON Pair", "\"key\": \"value\"", 0)
            )
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Snippets (${language.label})") },
        text = {
            LazyColumn(modifier = Modifier.heightIn(max = 280.dp)) {
                items(
                    items = snippets,
                    key = { (title, _, _) -> title }
                ) { (title, code, offset) ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onInsert(code, offset) }
                            .padding(horizontal = 8.dp, vertical = 8.dp)
                    ) {
                        Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = code.lines().take(2).joinToString(" "),
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = Color(0xFF64748B),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}
