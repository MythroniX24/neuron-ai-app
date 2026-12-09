package com.neuron.ai.ui.workspace

import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.NoteAdd
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.neuron.ai.core.conversation.Conversation
import com.neuron.ai.core.workspace.Workspace
import com.neuron.ai.data.workspace.WorkspaceManagerImpl
import com.neuron.ai.di.AppContainer
import com.neuron.ai.ui.components.NeuronAnimatedSwitch
import com.neuron.ai.ui.theme.LocalAppDarkMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Full-screen Workspace Selector, Permission Controller, File Browser & Code Editor.
 * - Supports: No Workspace (default: AI works anywhere), App Workspace (app filesDir/workspace),
 *   or any user-selected external Folder.
 * - Persists per-conversation outside-workspace read/edit access and permission-prompt policy,
 *   editable both before and after entering a workspace.
 * - Turns into a full File Explorer & Line-Numbered Code Editor once a workspace is selected.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkspaceScreen(
    container: AppContainer,
    conversationId: String,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val isDark = LocalAppDarkMode.current
    val screenBg = if (isDark) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.surfaceContainer

    var conversation by remember { mutableStateOf<Conversation?>(null) }
    var activeWorkspace by remember { mutableStateOf<Workspace?>(null) }
    var showSettingsPanel by remember { mutableStateOf(false) }

    var currentDir by remember { mutableStateOf<File?>(null) }
    var dirEntries by remember { mutableStateOf<List<File>>(emptyList()) }
    var openedFile by remember { mutableStateOf<File?>(null) }
    var editorContent by remember { mutableStateOf("") }
    var originalContent by remember { mutableStateOf("") }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var refreshTick by remember { mutableIntStateOf(0) }

    var showNewFileDialog by remember { mutableStateOf(false) }
    var showNewFolderDialog by remember { mutableStateOf(false) }
    var showPathInputDialog by remember { mutableStateOf(false) }
    var renamingTarget by remember { mutableStateOf<File?>(null) }
    var deletingTarget by remember { mutableStateOf<File?>(null) }

    suspend fun ensureConversationExists(): Conversation {
        return container.conversationRepository.getConversation(conversationId)
            ?: container.conversationRepository.createConversation(
                title = "New chat",
                id = conversationId
            )
    }

    suspend fun syncWorkspaceState() {
        val conv = container.conversationRepository.getConversation(conversationId)
        conversation = conv
        val wsId = conv?.workspaceId
        val ws = when {
            wsId == null -> null
            wsId == WorkspaceManagerImpl.APP_WORKSPACE_ID -> container.workspaceManager.ensureAppWorkspace()
            else -> container.workspaceManager.get(wsId)
        }
        activeWorkspace = ws
        if (ws != null) {
            val rootDir = File(ws.rootPath)
            if (currentDir == null || !currentDir!!.path.startsWith(rootDir.path)) {
                currentDir = rootDir
                openedFile = null
            }
        } else {
            currentDir = null
            openedFile = null
        }
    }

    LaunchedEffect(conversationId) {
        syncWorkspaceState()
    }

    LaunchedEffect(currentDir, refreshTick) {
        val dir = currentDir ?: return@LaunchedEffect
        dirEntries = withContext(Dispatchers.IO) {
            dir.listFiles()
                ?.sortedWith(compareByDescending<File> { it.isDirectory }.thenBy { it.name.lowercase() })
                .orEmpty()
        }
    }

    val folderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri == null) return@rememberLauncherForActivityResult
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
        val resolvedDir = resolveTreeUriToFile(treeUri)
        if (resolvedDir != null && (resolvedDir.exists() || resolvedDir.mkdirs())) {
            scope.launch {
                ensureConversationExists()
                val ws = container.workspaceManager.registerExternalFolder(resolvedDir)
                container.conversationRepository.setConversationWorkspace(conversationId, ws.id)
                syncWorkspaceState()
                showSettingsPanel = false
                statusMessage = "Selected folder: ${resolvedDir.absolutePath}"
            }
        } else {
            showPathInputDialog = true
            statusMessage = "Could not resolve direct filesystem path from picker — enter folder path below."
        }
    }

    BackHandler(enabled = openedFile != null || (showSettingsPanel && activeWorkspace != null)) {
        when {
            openedFile != null -> openedFile = null
            showSettingsPanel && activeWorkspace != null -> showSettingsPanel = false
        }
    }

    val allowOutside = conversation?.allowOutsideWorkspace ?: false
    val askOutside = conversation?.askPermissionOutsideWorkspace ?: true
    val showPickerOrSettings = activeWorkspace == null || showSettingsPanel
    val hasUnsavedChanges = openedFile != null && editorContent != originalContent

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(screenBg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
    ) {
        TopAppBar(
            title = {
                Column {
                    Text(
                        text = when {
                            openedFile != null -> (if (hasUnsavedChanges) "● " else "") + openedFile!!.name
                            activeWorkspace != null -> activeWorkspace!!.name
                            else -> "Workspace"
                        },
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = when {
                            openedFile != null -> openedFile!!.parentFile?.absolutePath ?: activeWorkspace?.rootPath.orEmpty()
                            activeWorkspace != null -> activeWorkspace!!.rootPath
                            else -> "No Workspace (AI can work anywhere)"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            },
            navigationIcon = {
                IconButton(onClick = {
                    when {
                        openedFile != null -> openedFile = null
                        showSettingsPanel && activeWorkspace != null -> showSettingsPanel = false
                        else -> onBack()
                    }
                }) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                }
            },
            actions = {
                if (openedFile != null) {
                    IconButton(
                        enabled = hasUnsavedChanges,
                        onClick = {
                            val target = openedFile ?: return@IconButton
                            scope.launch {
                                val ok = withContext(Dispatchers.IO) {
                                    runCatching { target.writeText(editorContent); true }.getOrDefault(false)
                                }
                                if (ok) {
                                    originalContent = editorContent
                                    statusMessage = "Saved ${target.name}"
                                    refreshTick++
                                } else {
                                    statusMessage = "Save failed (check Storage Access permission)"
                                }
                            }
                        }
                    ) {
                        Icon(
                            Icons.Outlined.Save,
                            contentDescription = "Save file",
                            tint = if (hasUnsavedChanges) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (activeWorkspace != null) {
                    IconButton(onClick = { showSettingsPanel = !showSettingsPanel }) {
                        Icon(
                            Icons.Outlined.Tune,
                            contentDescription = "Workspace settings & switch",
                            tint = if (showSettingsPanel) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = screenBg,
                scrolledContainerColor = screenBg
            )
        )

        if (statusMessage != null) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = statusMessage.orEmpty(),
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        Icons.Outlined.Close,
                        contentDescription = "Dismiss",
                        modifier = Modifier
                            .size(16.dp)
                            .clickable { statusMessage = null }
                    )
                }
            }
        }

        if (showPickerOrSettings) {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp)
            ) {
                Text(
                    text = "SELECT WORKSPACE",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.primary
                )

                // Option 1: No Workspace (default)
                WorkspaceOptionCard(
                    icon = Icons.Outlined.Public,
                    title = "No Workspace (Default)",
                    subtitle = "AI works flexibly anywhere on storage without locking to one folder.",
                    selected = activeWorkspace == null,
                    accent = Color(0xFF06B6D4),
                    onClick = {
                        scope.launch {
                            ensureConversationExists()
                            container.conversationRepository.setConversationWorkspace(conversationId, null)
                            syncWorkspaceState()
                            showSettingsPanel = false
                            statusMessage = "Mode set: No Workspace"
                        }
                    }
                )

                // Option 2: App Workspace
                WorkspaceOptionCard(
                    icon = Icons.Outlined.Smartphone,
                    title = "App Workspace",
                    subtitle = "Scoped inside Neuron app storage (${container.workspaceManager.appWorkspaceDir.name}/) + opens Code & File Editor.",
                    selected = activeWorkspace?.id == WorkspaceManagerImpl.APP_WORKSPACE_ID,
                    accent = Color(0xFF6366F1),
                    onClick = {
                        scope.launch {
                            ensureConversationExists()
                            val ws = container.workspaceManager.ensureAppWorkspace()
                            container.conversationRepository.setConversationWorkspace(conversationId, ws.id)
                            syncWorkspaceState()
                            showSettingsPanel = false
                            statusMessage = null
                        }
                    }
                )

                // Option 3: Select Folder
                val isFolderSelected = activeWorkspace != null && activeWorkspace?.id != WorkspaceManagerImpl.APP_WORKSPACE_ID
                WorkspaceOptionCard(
                    icon = Icons.Outlined.FolderOpen,
                    title = "Select Folder",
                    subtitle = if (isFolderSelected) "Active: ${activeWorkspace!!.rootPath}"
                    else "Pick any folder on device storage to edit code & files.",
                    selected = isFolderSelected,
                    accent = Color(0xFF10B981),
                    onClick = { folderPicker.launch(null) }
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { showPathInputDialog = true },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Enter Path Manually")
                    }
                    if (activeWorkspace != null) {
                        Button(
                            onClick = { showSettingsPanel = false },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Outlined.Code, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Open Editor")
                        }
                    }
                }

                Spacer(Modifier.height(4.dp))
                Text(
                    text = "EXTERNAL ACCESS & PERMISSIONS",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.primary
                )

                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(
                                    text = "Allow AI outside workspace",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                                )
                                Text(
                                    text = "Let AI read or edit files outside the chosen workspace folder.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            NeuronAnimatedSwitch(
                                checked = allowOutside,
                                onCheckedChange = { next ->
                                    scope.launch {
                                        ensureConversationExists()
                                        container.conversationRepository.setWorkspacePolicy(
                                            conversationId = conversationId,
                                            allowOutsideWorkspace = next,
                                            askPermissionOutsideWorkspace = askOutside
                                        )
                                        syncWorkspaceState()
                                    }
                                }
                            )
                        }

                        HorizontalDivider()

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(
                                    text = "Require permission outside workspace",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (allowOutside) MaterialTheme.colorScheme.onSurface
                                    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                                )
                                Text(
                                    text = "Ask you with an approval dialog before AI accesses/edits external files.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            NeuronAnimatedSwitch(
                                checked = askOutside,
                                enabled = allowOutside,
                                onCheckedChange = { next ->
                                    scope.launch {
                                        ensureConversationExists()
                                        container.conversationRepository.setWorkspacePolicy(
                                            conversationId = conversationId,
                                            allowOutsideWorkspace = allowOutside,
                                            askPermissionOutsideWorkspace = next
                                        )
                                        syncWorkspaceState()
                                    }
                                }
                            )
                        }
                    }
                }
            }
        } else if (openedFile != null) {
            // Fullscreen Line-Numbered File & Code Editor
            CodeEditorPane(
                file = openedFile!!,
                content = editorContent,
                onContentChange = { editorContent = it },
                hasUnsavedChanges = hasUnsavedChanges,
                onSave = {
                    val target = openedFile ?: return@CodeEditorPane
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            runCatching { target.writeText(editorContent); true }.getOrDefault(false)
                        }
                        if (ok) {
                            originalContent = editorContent
                            statusMessage = "Saved ${target.name}"
                            refreshTick++
                        } else {
                            statusMessage = "Failed to save ${target.name}"
                        }
                    }
                },
                onCloseFile = { openedFile = null }
            )
        } else {
            // Workspace File Explorer
            val root = File(activeWorkspace!!.rootPath)
            val dir = currentDir ?: root
            val relPath = dir.absolutePath.removePrefix(root.absolutePath).ifBlank { "/" }

            Column(Modifier.fillMaxSize()) {
                // Toolbar: path + Up + New File + New Folder + Settings
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 1.dp
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        if (dir.canonicalPath != root.canonicalPath) {
                            IconButton(
                                onClick = {
                                    val parent = dir.parentFile
                                    if (parent != null && parent.canonicalPath.startsWith(root.canonicalPath)) {
                                        currentDir = parent
                                    }
                                },
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(Icons.AutoMirrored.Outlined.DriveFileMove, contentDescription = "Up", modifier = Modifier.size(18.dp))
                            }
                        }
                        Text(
                            text = "${activeWorkspace!!.name}$relPath",
                            style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { showNewFileDialog = true }, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Outlined.NoteAdd, contentDescription = "New File", modifier = Modifier.size(19.dp))
                        }
                        IconButton(onClick = { showNewFolderDialog = true }, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Outlined.CreateNewFolder, contentDescription = "New Folder", modifier = Modifier.size(19.dp))
                        }
                        IconButton(onClick = { refreshTick++ }, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Outlined.Refresh, contentDescription = "Refresh", modifier = Modifier.size(19.dp))
                        }
                    }
                }
                HorizontalDivider()

                if (dirEntries.isEmpty()) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.fillMaxSize().padding(24.dp)
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                Icons.Outlined.Folder,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(40.dp)
                            )
                            Text("Empty folder", style = MaterialTheme.typography.titleSmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilledTonalButton(onClick = { showNewFileDialog = true }) { Text("+ New File") }
                                OutlinedButton(onClick = { showNewFolderDialog = true }) { Text("+ New Folder") }
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(dirEntries, key = { it.absolutePath }) { entry ->
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable {
                                        if (entry.isDirectory) {
                                            currentDir = entry
                                        } else {
                                            scope.launch {
                                                val text = withContext(Dispatchers.IO) {
                                                    runCatching {
                                                        if (entry.length() > 1_000_000L) null
                                                        else entry.readText()
                                                    }.getOrNull()
                                                }
                                                if (text != null) {
                                                    openedFile = entry
                                                    editorContent = text
                                                    originalContent = text
                                                } else {
                                                    statusMessage = "Cannot open binary or oversized file (>1 MB)."
                                                }
                                            }
                                        }
                                    }
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                                ) {
                                    Icon(
                                        imageVector = if (entry.isDirectory) Icons.Outlined.Folder else Icons.Outlined.Description,
                                        contentDescription = null,
                                        tint = if (entry.isDirectory) Color(0xFFF59E0B) else MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = entry.name,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = if (entry.isDirectory) "Folder" else "${entry.length()} bytes",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    IconButton(onClick = { deletingTarget = entry }, modifier = Modifier.size(32.dp)) {
                                        Icon(
                                            Icons.Outlined.DeleteOutline,
                                            contentDescription = "Delete",
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(18.dp)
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

    if (showNewFileDialog) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showNewFileDialog = false },
            title = { Text("New File") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Filename (e.g. main.py, App.kt)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    enabled = name.isNotBlank(),
                    onClick = {
                        val targetDir = currentDir ?: return@Button
                        val clean = name.trim().replace("/", "")
                        showNewFileDialog = false
                        scope.launch {
                            val created = File(targetDir, clean)
                            withContext(Dispatchers.IO) { created.createNewFile() }
                            refreshTick++
                            openedFile = created
                            editorContent = ""
                            originalContent = ""
                        }
                    }
                ) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { showNewFileDialog = false }) { Text("Cancel") } }
        )
    }

    if (showNewFolderDialog) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showNewFolderDialog = false },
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
                    onClick = {
                        val targetDir = currentDir ?: return@Button
                        val clean = name.trim().replace("/", "")
                        showNewFolderDialog = false
                        scope.launch {
                            withContext(Dispatchers.IO) { File(targetDir, clean).mkdirs() }
                            refreshTick++
                        }
                    }
                ) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { showNewFolderDialog = false }) { Text("Cancel") } }
        )
    }

    if (showPathInputDialog) {
        val defaultSd = remember { Environment.getExternalStorageDirectory().absolutePath }
        var pathDraft by remember { mutableStateOf(defaultSd) }
        AlertDialog(
            onDismissRequest = { showPathInputDialog = false },
            title = { Text("Enter Folder Path") },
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
                            scope.launch {
                                ensureConversationExists()
                                val ws = container.workspaceManager.registerExternalFolder(dir)
                                container.conversationRepository.setConversationWorkspace(conversationId, ws.id)
                                syncWorkspaceState()
                                showSettingsPanel = false
                                statusMessage = "Selected folder: ${dir.absolutePath}"
                            }
                        } else {
                            statusMessage = "Folder does not exist: ${dir.absolutePath}"
                        }
                    }
                ) { Text("Select") }
            },
            dismissButton = { TextButton(onClick = { showPathInputDialog = false }) { Text("Cancel") } }
        )
    }

    deletingTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deletingTarget = null },
            title = { Text("Delete ${target.name}?") },
            text = { Text("This deletes the ${if (target.isDirectory) "folder and all contents" else "file"} permanently.") },
            confirmButton = {
                TextButton(onClick = {
                    deletingTarget = null
                    scope.launch {
                        withContext(Dispatchers.IO) { target.deleteRecursively() }
                        refreshTick++
                    }
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deletingTarget = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun WorkspaceOptionCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    selected: Boolean,
    accent: Color,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = if (selected) accent.copy(alpha = 0.10f) else MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            if (selected) 1.5.dp else 1.dp,
            if (selected) accent else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(14.dp)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(accent.copy(alpha = 0.14f))
            ) {
                Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(21.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (selected) {
                Icon(Icons.Outlined.Check, contentDescription = "Active", tint = accent)
            }
        }
    }
}

@Composable
private fun CodeEditorPane(
    file: File,
    content: String,
    onContentChange: (String) -> Unit,
    hasUnsavedChanges: Boolean,
    onSave: () -> Unit,
    onCloseFile: () -> Unit
) {
    val linesCount = remember(content) { content.count { it == '\n' } + 1 }
    val vScroll = rememberScrollState()
    val hScroll = rememberScrollState()
    val isDark = LocalAppDarkMode.current
    val editorBg = if (isDark) Color(0xFF0D1117) else Color(0xFFF8FAFC)
    val gutterBg = if (isDark) Color(0xFF161B22) else Color(0xFFEFF2F6)
    val textColor = if (isDark) Color(0xFFE6EDF3) else Color(0xFF0F172A)

    Column(Modifier.fillMaxSize()) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text(
                    text = "${file.extension.uppercase().ifBlank { "TXT" }} · $linesCount lines · ${content.length} chars",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = onCloseFile) { Text("Files") }
                Button(enabled = hasUnsavedChanges, onClick = onSave) {
                    Text(if (hasUnsavedChanges) "Save" else "Saved")
                }
            }
        }
        HorizontalDivider()

        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(editorBg)
                .verticalScroll(vScroll)
        ) {
            // Line numbers gutter
            Column(
                horizontalAlignment = Alignment.End,
                modifier = Modifier
                    .background(gutterBg)
                    .padding(horizontal = 8.dp, vertical = 12.dp)
            ) {
                val nums = (1..linesCount).joinToString("\n")
                Text(
                    text = nums,
                    style = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        lineHeight = 20.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f)
                    )
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .horizontalScroll(hScroll)
                    .padding(12.dp)
            ) {
                BasicTextField(
                    value = content,
                    onValueChange = onContentChange,
                    textStyle = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        lineHeight = 20.sp,
                        color = textColor
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    modifier = Modifier.fillMaxWidth()
                )
            }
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
