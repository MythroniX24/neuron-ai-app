package com.neuron.ai.ui.workspace

import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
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
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOff
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.neuron.ai.core.editor.FileInfo
import com.neuron.ai.core.editor.FileTreeNode
import com.neuron.ai.di.AppContainer
import kotlinx.coroutines.delay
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
    val vm: CodeEditorViewModel = viewModel(
        key = "workspace-editor-$conversationId",
        factory = CodeEditorViewModel.Factory(container, conversationId)
    )
    val state by vm.state.collectAsState()
    val palette = remember(state.settings.theme) {
        EditorColorSchemes.forPreset(state.settings.theme)
    }

    var showSettingsScreen by remember { mutableStateOf(false) }
    var showNewFileDialog by remember { mutableStateOf(false) }
    var showNewFolderDialog by remember { mutableStateOf(false) }
    var showPathInputDialog by remember { mutableStateOf(false) }
    var renamingNode by remember { mutableStateOf<FileTreeNode?>(null) }
    var deletingNode by remember { mutableStateOf<FileTreeNode?>(null) }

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
                // Primary Full-Screen Code Editor & File Explorer matching reference design
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(palette.outerBg)
                        .statusBarsPadding()
                        .navigationBarsPadding()
                ) {
                    // Minimal Top Toolbar: [<-] [≡] on left, [🔍] | [⚙] on right
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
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
                                contentDescription = "Toggle File Explorer",
                                active = state.showExplorerPanel,
                                palette = palette,
                                onClick = vm::toggleExplorerPanel
                            )
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            ToolbarIconSquare(
                                icon = Icons.Rounded.Search,
                                contentDescription = "Search Files & Code",
                                active = state.showSearchBar,
                                palette = palette,
                                onClick = vm::toggleSearchBar
                            )
                            VerticalDivider(
                                color = palette.border,
                                thickness = 1.dp,
                                modifier = Modifier.height(22.dp)
                            )
                            ToolbarIconSquare(
                                icon = Icons.Outlined.Settings,
                                contentDescription = "Editor Settings",
                                active = false,
                                palette = palette,
                                onClick = { showSettingsScreen = true }
                            )
                        }
                    }

                    // Expandable Search Bar when 🔍 is toggled
                    AnimatedVisibility(
                        visible = state.showSearchBar,
                        enter = expandVertically(tween(240, easing = FastOutSlowInEasing)) + fadeIn(tween(200)),
                        exit = shrinkVertically(tween(200, easing = FastOutSlowInEasing)) + fadeOut(tween(150))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp)
                                .padding(bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(palette.surfaceBg)
                                    .border(1.dp, palette.border, RoundedCornerShape(10.dp))
                                    .padding(horizontal = 10.dp),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                if (state.searchQuery.isEmpty()) {
                                    Text(
                                        text = "Search files or folders...",
                                        fontSize = 12.5.sp,
                                        color = palette.gutterText
                                    )
                                }
                                BasicTextField(
                                    value = state.searchQuery,
                                    onValueChange = vm::setSearchQuery,
                                    singleLine = true,
                                    textStyle = TextStyle(color = palette.text, fontSize = 12.5.sp),
                                    cursorBrush = SolidColor(Color(0xFF1D72E8)),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            if (state.activeTab != null) {
                                Text(
                                    text = if (state.showFindReplace) "Hide Find" else "Find in File",
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color(0xFF1D4ED8),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(9.dp))
                                        .background(palette.surfaceBg)
                                        .border(1.dp, palette.border, RoundedCornerShape(9.dp))
                                        .clickable(onClick = vm::toggleFindReplace)
                                        .padding(horizontal = 10.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }

                    // Main Split Card Container with animated sliding File Explorer panel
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
                        val explorerWidthFraction by animateFloatAsState(
                            targetValue = if (state.showExplorerPanel) 0.45f else 0f,
                            animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing),
                            label = "explorerWidth"
                        )
                        val totalWidth = maxWidth
                        Row(modifier = Modifier.fillMaxSize()) {
                            if (explorerWidthFraction > 0.005f) {
                                FileTreePanel(
                                    nodes = state.treeNodes,
                                    selectedPath = state.selectedPath,
                                    pendingTransfer = state.pendingTransfer,
                                    palette = palette,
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
                                    onCancelTransfer = vm::cancelTransfer,
                                    modifier = Modifier
                                        .width(totalWidth * explorerWidthFraction)
                                        .fillMaxHeight()
                                        .graphicsLayer {
                                            alpha = (explorerWidthFraction / 0.45f).coerceIn(0f, 1f)
                                        }
                                )
                                VerticalDivider(color = palette.border, thickness = 1.dp)
                            }

                            CodeEditorArea(
                                openTabs = state.openTabs,
                                activeTab = state.activeTab,
                                settings = state.settings,
                                palette = palette,
                                showFindReplace = state.showFindReplace,
                                findQuery = state.findQuery,
                                replaceQuery = state.replaceQuery,
                                onSelectTab = vm::selectTab,
                                onCloseTab = vm::closeTab,
                                onTextChange = vm::onEditorTextChange,
                                onSaveActive = { vm.saveTab() },
                                onUndoActive = vm::undo,
                                onInsertTab = vm::insertTabSpaces,
                                onToggleFindReplace = vm::toggleFindReplace,
                                onFindQueryChange = vm::setFindQuery,
                                onReplaceQueryChange = vm::setReplaceQuery,
                                onReplaceNext = { vm.replaceNext(state.findQuery, state.replaceQuery) },
                                onReplaceAll = { vm.replaceAll(state.findQuery, state.replaceQuery) },
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                            )
                        }

                        // Floating non-intrusive animated status pill
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(14.dp)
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
                                            .background(Color(0xFF0F172A).copy(alpha = 0.9f))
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

    // --- Functional File Dialogs ---
    if (showNewFileDialog) {
        NewFileDialog(
            onDismiss = { showNewFileDialog = false },
            onCreate = { fileName ->
                showNewFileDialog = false
                vm.createFile(fileName)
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
            .size(38.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(11.dp))
            .background(bgColor)
            .border(
                width = 1.dp,
                color = borderColor,
                shape = RoundedCornerShape(11.dp)
            )
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = Color(0xFF1D4ED8),
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
private fun NewFileDialog(
    onDismiss: () -> Unit,
    onCreate: (String) -> Unit
) {
    var name by remember { mutableStateOf("") }
    val extensions = listOf(".kt", ".java", ".py", ".js", ".ts", ".html", ".css", ".json", ".xml", ".md", ".yaml", ".txt")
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
                                    name = if (base.isEmpty()) "untitled$ext" else "$base$ext"
                                }
                                .padding(horizontal = 9.dp, vertical = 4.dp)
                        ) {
                            Text(ext, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFF1D4ED8))
                        }
                    }
                }
            }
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
                subtitle = "Open built-in private project workspace with Explorer & Editor.",
                selected = currentId == "app-workspace",
                palette = palette,
                onClick = onSelectAppWorkspace
            )
            WorkspaceModeCard(
                icon = Icons.Outlined.FolderOpen,
                title = "Select Folder",
                subtitle = state.activeWorkspace?.takeIf { currentId != "app-workspace" }?.rootPath
                    ?: "Choose any folder on device storage to browse & edit.",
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
