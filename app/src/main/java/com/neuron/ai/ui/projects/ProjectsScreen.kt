package com.neuron.ai.ui.projects

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.neuron.ai.core.project.Project
import com.neuron.ai.core.security.GlobalSecretsVault
import com.neuron.ai.core.security.SecretMetadata
import com.neuron.ai.core.security.SecretOwner
import com.neuron.ai.data.workspace.WorkspaceManagerImpl
import com.neuron.ai.di.AppContainer
import com.neuron.ai.ui.theme.LocalAppDarkMode
import com.neuron.ai.ui.theme.Radius
import com.neuron.ai.ui.theme.Spacing
import com.neuron.ai.ui.workspace.resolveTreeUriToFile
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

private val PROJECT_COLORS = listOf(
    0xFF2563EBL,
    0xFF0D9488L,
    0xFF7C3AEDL,
    0xFFD97706L,
    0xFFE11D48L,
    0xFF059669L
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProjectsScreen(
    container: AppContainer,
    onBack: () -> Unit,
    onOpenProject: (String) -> Unit
) {
    val isDark = LocalAppDarkMode.current
    val screenBg = if (isDark) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.surfaceContainerLow
    val projects by container.projectRepository.projects.collectAsStateWithLifecycle(initialValue = emptyList())
    val conversations by container.conversationRepository.conversations.collectAsStateWithLifecycle(initialValue = emptyList())
    val allSecrets by container.globalSecretsVault.entries.collectAsStateWithLifecycle()
    val workspaces by container.workspaceManager.workspaces.collectAsStateWithLifecycle(initialValue = emptyList())
    val scope = rememberCoroutineScope()

    var showCreateDialog by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<Project?>(null) }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(screenBg)
            .systemBarsPadding(),
        containerColor = screenBg,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        "Projects",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 20.sp)
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    TextButton(onClick = { showCreateDialog = true }) {
                        Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Create New Project", fontWeight = FontWeight.SemiBold)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = screenBg)
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { showCreateDialog = true },
                containerColor = Color(0xFF2563EB),
                contentColor = Color.White
            ) {
                Icon(Icons.Outlined.Add, contentDescription = "Create New Project")
            }
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = Spacing.md, vertical = Spacing.sm),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item(key = "intro-banner") {
                Surface(
                    shape = RoundedCornerShape(Radius.lg),
                    color = Color(0xFF2563EB).copy(alpha = 0.08f),
                    border = BorderStroke(1.dp, Color(0xFF2563EB).copy(alpha = 0.22f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(14.dp)
                    ) {
                        Icon(
                            Icons.Outlined.Folder,
                            contentDescription = null,
                            tint = Color(0xFF2563EB),
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = "Projects keep chats, Knowledge, Workspace files (Code & File Editor), and Project Secrets strictly scoped together.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            if (projects.isEmpty()) {
                item(key = "empty-projects") {
                    Surface(
                        shape = RoundedCornerShape(Radius.lg),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = Spacing.sm)
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(28.dp)
                        ) {
                            Icon(
                                Icons.Outlined.FolderOpen,
                                contentDescription = null,
                                tint = Color(0xFF2563EB),
                                modifier = Modifier.size(38.dp)
                            )
                            Spacer(Modifier.height(10.dp))
                            Text("No projects yet", style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Create a project to organize chats with custom knowledge, dedicated workspace, and project-only secrets.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(16.dp))
                            Button(
                                onClick = { showCreateDialog = true },
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2563EB))
                            ) {
                                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Create New Project")
                            }
                        }
                    }
                }
            }

            items(items = projects, key = { it.id }) { proj ->
                val projChatsCount = remember(conversations, proj.id) {
                    conversations.count { it.projectId == proj.id }
                }
                val projSecretsCount = remember(allSecrets, proj.id) {
                    allSecrets.count { it.projectId == proj.id }
                }
                val wsName = remember(workspaces, proj.workspaceId) {
                    when (proj.workspaceId) {
                        null -> "No workspace"
                        WorkspaceManagerImpl.APP_WORKSPACE_ID -> "App Workspace"
                        else -> workspaces.firstOrNull { it.id == proj.workspaceId }?.name ?: "Custom folder"
                    }
                }
                val accent = Color(proj.colorHex)

                Surface(
                    shape = RoundedCornerShape(Radius.lg),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(Radius.lg))
                        .clickable { onOpenProject(proj.id) }
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(38.dp)
                                    .background(accent.copy(alpha = 0.14f), RoundedCornerShape(11.dp))
                            ) {
                                Icon(
                                    Icons.Outlined.Folder,
                                    contentDescription = null,
                                    tint = accent,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = proj.name,
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (proj.description.isNotBlank()) {
                                    Text(
                                        text = proj.description,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            IconButton(onClick = { deleteTarget = proj }) {
                                Icon(
                                    Icons.Outlined.DeleteOutline,
                                    contentDescription = "Delete project",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Spacer(Modifier.height(10.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            ProjectMetaChip(label = "$projChatsCount chat(s)", tint = accent)
                            ProjectMetaChip(label = wsName, tint = Color(0xFF0D9488))
                            if (projSecretsCount > 0) {
                                ProjectMetaChip(label = "$projSecretsCount secret(s)", tint = Color(0xFFE11D48))
                            }
                            if (proj.knowledgePrompt.isNotBlank() || proj.knowledgeFiles.isNotEmpty()) {
                                ProjectMetaChip(label = "Knowledge", tint = Color(0xFF7C3AED))
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        ProjectEditorDialog(
            container = container,
            existingProject = null,
            onDismiss = { showCreateDialog = false },
            onSaved = { created ->
                showCreateDialog = false
                onOpenProject(created.id)
            }
        )
    }

    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete project \"${target.name}\"?") },
            text = {
                Text("Project knowledge, workspace binding, and project-scoped secrets will be removed. Existing chats stay in history as standard chats.")
            },
            confirmButton = {
                TextButton(onClick = {
                    val id = target.id
                    deleteTarget = null
                    scope.launch { container.projectRepository.deleteProject(id) }
                }) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("Cancel") }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProjectDetailScreen(
    container: AppContainer,
    projectId: String,
    onBack: () -> Unit,
    onOpenChat: (String) -> Unit,
    onOpenWorkspaceEditor: (conversationId: String?, workspaceId: String?) -> Unit = { _, _ -> },
    onOpenProjectSettings: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isDark = LocalAppDarkMode.current
    val screenBg = if (isDark) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.surfaceContainerLow

    val project by container.projectRepository.observeProject(projectId).collectAsStateWithLifecycle(initialValue = null)
    val conversations by container.conversationRepository.conversations.collectAsStateWithLifecycle(initialValue = emptyList())
    val projectChats = remember(conversations, projectId) {
        conversations.filter { it.projectId == projectId }
    }
    val workspaces by container.workspaceManager.workspaces.collectAsStateWithLifecycle(initialValue = emptyList())

    var showWorkspacePicker by remember { mutableStateOf(false) }

    val folderPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        val proj = project ?: return@rememberLauncherForActivityResult
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            val folder = resolveTreeUriToFile(uri)
            if (folder != null && folder.exists() && folder.isDirectory) {
                scope.launch {
                    val ws = container.workspaceManager.registerExternalFolder(folder, proj.name)
                    container.projectRepository.setProjectWorkspace(proj.id, ws.id)
                }
            }
        }
    }

    val activeWorkspace = remember(workspaces, project?.workspaceId) {
        val wsId = project?.workspaceId
        if (wsId == null) null else workspaces.firstOrNull { it.id == wsId }
    }
    val dateFmt = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }

    val proj = project
    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(screenBg)
            .systemBarsPadding(),
        containerColor = screenBg,
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (proj != null) {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .background(Color(proj.colorHex), CircleShape)
                            )
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(
                            text = proj?.name ?: "Project",
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 19.sp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (proj != null) {
                        IconButton(onClick = { onOpenProjectSettings(proj.id) }) {
                            Icon(Icons.Outlined.Settings, contentDescription = "Project Settings")
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = screenBg)
            )
        }
    ) { innerPadding ->
        if (proj == null) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                Text("Project not found", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            return@Scaffold
        }

        val accent = Color(proj.colorHex)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // Minimal Workspace Selector + New Chat Bar
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.md, vertical = 6.dp)
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { showWorkspacePicker = true }
                                .padding(vertical = 4.dp)
                        ) {
                            Icon(
                                Icons.Outlined.FolderOpen,
                                contentDescription = null,
                                tint = accent,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text(
                                    text = activeWorkspace?.name ?: "Select Workspace",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = activeWorkspace?.rootPath ?: "Tap to link a project workspace",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        OutlinedButton(
                            onClick = { showWorkspacePicker = true },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(if (activeWorkspace == null) "Select" else "Change", style = MaterialTheme.typography.labelSmall)
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    Button(
                        onClick = {
                            scope.launch {
                                val created = container.conversationRepository.createConversationInProject(
                                    projectId = proj.id,
                                    title = "New chat",
                                    workspaceId = proj.workspaceId
                                )
                                onOpenChat(created.id)
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2563EB)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("New chat in ${proj.name}", fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(Spacing.md),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (projectChats.isEmpty()) {
                    item {
                        Text(
                            text = "No chats in this project yet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
                items(items = projectChats, key = { it.id }) { conv ->
                    Surface(
                        shape = RoundedCornerShape(Radius.lg),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(Radius.lg))
                            .clickable { onOpenChat(conv.id) }
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(14.dp)
                        ) {
                            Icon(
                                Icons.AutoMirrored.Outlined.Chat,
                                contentDescription = null,
                                tint = accent,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = conv.title,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = dateFmt.format(Date(conv.updatedAtEpochMs)),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(onClick = {
                                scope.launch { container.conversationRepository.deleteConversation(conv.id) }
                            }) {
                                Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete chat")
                            }
                        }
                    }
                }
            }
        }
    }

    if (showWorkspacePicker && proj != null) {
        AlertDialog(
            onDismissRequest = { showWorkspacePicker = false },
            title = { Text("Project Workspace", fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    WorkspaceOptionRow(
                        title = "Dedicated Project Folder",
                        subtitle = "Isolated workspace created inside Neuron",
                        selected = activeWorkspace != null && activeWorkspace.id != WorkspaceManagerImpl.APP_WORKSPACE_ID,
                        onClick = {
                            showWorkspacePicker = false
                            scope.launch {
                                val ws = container.workspaceManager.create("Project: ${proj.name}")
                                container.projectRepository.setProjectWorkspace(proj.id, ws.id)
                            }
                        }
                    )
                    WorkspaceOptionRow(
                        title = "Pick Device Folder",
                        subtitle = "Bind any folder on internal storage",
                        selected = false,
                        onClick = {
                            showWorkspacePicker = false
                            folderPickerLauncher.launch(null)
                        }
                    )
                    WorkspaceOptionRow(
                        title = "App Workspace",
                        subtitle = "Use shared Neuron workspace",
                        selected = proj.workspaceId == WorkspaceManagerImpl.APP_WORKSPACE_ID,
                        onClick = {
                            showWorkspacePicker = false
                            scope.launch {
                                val ws = container.workspaceManager.ensureAppWorkspace()
                                container.projectRepository.setProjectWorkspace(proj.id, ws.id)
                            }
                        }
                    )
                    if (proj.workspaceId != null) {
                        WorkspaceOptionRow(
                            title = "Open Workspace Editor",
                            subtitle = activeWorkspace?.rootPath ?: "Browse & edit files",
                            selected = false,
                            onClick = {
                                showWorkspacePicker = false
                                onOpenWorkspaceEditor(projectChats.firstOrNull()?.id, proj.workspaceId)
                            }
                        )
                        WorkspaceOptionRow(
                            title = "Unbind Workspace",
                            subtitle = "Remove workspace link from this project",
                            selected = false,
                            onClick = {
                                showWorkspacePicker = false
                                scope.launch {
                                    container.projectRepository.setProjectWorkspace(proj.id, null)
                                }
                            }
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showWorkspacePicker = false }) { Text("Close") }
            }
        )
    }
}

@Composable
private fun WorkspaceOptionRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.1f) else MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            1.dp,
            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProjectSettingsScreen(
    container: AppContainer,
    projectId: String,
    onBack: () -> Unit,
    onOpenKnowledge: (String) -> Unit,
    onOpenSecrets: (String) -> Unit,
    onProjectDeleted: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val isDark = LocalAppDarkMode.current
    val screenBg = if (isDark) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.surfaceContainerLow

    val project by container.projectRepository.observeProject(projectId).collectAsStateWithLifecycle(initialValue = null)
    val allSecrets by container.globalSecretsVault.entries.collectAsStateWithLifecycle()
    val projectSecretsCount = remember(allSecrets, projectId) {
        allSecrets.count { it.projectId == projectId }
    }

    var nameDraft by remember(project?.id, project?.name) { mutableStateOf(project?.name.orEmpty()) }
    var descDraft by remember(project?.id, project?.description) { mutableStateOf(project?.description.orEmpty()) }
    var colorDraft by remember(project?.id, project?.colorHex) { mutableLongStateOf(project?.colorHex ?: PROJECT_COLORS.first()) }
    var confirmDelete by remember { mutableStateOf(false) }

    val proj = project
    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(screenBg)
            .systemBarsPadding(),
        containerColor = screenBg,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Project Settings", fontWeight = FontWeight.SemiBold)
                        if (proj != null) {
                            Text(
                                text = proj.name,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = screenBg)
            )
        }
    ) { innerPadding ->
        if (proj == null) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                Text("Project not found", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            return@Scaffold
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(Spacing.md),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(Radius.lg),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("General", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    OutlinedTextField(
                        value = nameDraft,
                        onValueChange = { nameDraft = it },
                        label = { Text("Project Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = descDraft,
                        onValueChange = { descDraft = it },
                        label = { Text("Description (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text("Accent Color", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PROJECT_COLORS.forEach { hex ->
                            val selected = hex == colorDraft
                            Box(
                                modifier = Modifier
                                    .size(26.dp)
                                    .clip(CircleShape)
                                    .background(Color(hex))
                                    .then(
                                        if (selected) Modifier.border(2.5.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                                        else Modifier
                                    )
                                    .clickable { colorDraft = hex }
                            )
                        }
                    }
                    Button(
                        enabled = nameDraft.isNotBlank() &&
                            (nameDraft.trim() != proj.name || descDraft.trim() != proj.description || colorDraft != proj.colorHex),
                        onClick = {
                            scope.launch {
                                container.projectRepository.updateProject(
                                    proj.copy(
                                        name = nameDraft.trim(),
                                        description = descDraft.trim(),
                                        colorHex = colorDraft
                                    )
                                )
                            }
                        },
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Save Changes")
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(Radius.lg),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(Radius.lg))
                    .clickable { onOpenKnowledge(proj.id) }
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(14.dp)
                ) {
                    Icon(Icons.Outlined.MenuBook, contentDescription = null, tint = Color(0xFF7C3AED))
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Project Knowledge", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "${proj.knowledgeFiles.size} file(s) & note(s)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null)
                }
            }

            Surface(
                shape = RoundedCornerShape(Radius.lg),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(Radius.lg))
                    .clickable { onOpenSecrets(proj.id) }
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(14.dp)
                ) {
                    Icon(Icons.Outlined.VpnKey, contentDescription = null, tint = Color(0xFFE11D48))
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Project Secrets", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "$projectSecretsCount isolated secret(s)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null)
                }
            }

            OutlinedButton(
                onClick = { confirmDelete = true },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Outlined.DeleteOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                Spacer(Modifier.width(6.dp))
                Text("Delete Project", color = MaterialTheme.colorScheme.error)
            }
        }
    }

    if (confirmDelete && proj != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete \"${proj.name}\"?") },
            text = {
                Text("Project knowledge, workspace binding, and project-scoped secrets will be removed. Existing chats stay in history.")
            },
            confirmButton = {
                TextButton(onClick = {
                    val id = proj.id
                    confirmDelete = false
                    scope.launch {
                        container.projectRepository.deleteProject(id)
                        onProjectDeleted()
                    }
                }) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("Cancel") }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProjectKnowledgeScreen(
    container: AppContainer,
    projectId: String,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isDark = LocalAppDarkMode.current
    val screenBg = if (isDark) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.surfaceContainerLow

    val project by container.projectRepository.observeProject(projectId).collectAsStateWithLifecycle(initialValue = null)
    var showPasteKnowledgeDialog by remember { mutableStateOf(false) }

    val attachKnowledgeDocLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        val proj = project ?: return@rememberLauncherForActivityResult
        if (uri != null) {
            scope.launch {
                val fileName = runCatching {
                    context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                        val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
                    }
                }.getOrNull() ?: uri.lastPathSegment ?: "knowledge.txt"
                val content = runCatching {
                    context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                }.getOrNull()
                if (!content.isNullOrBlank()) {
                    container.projectRepository.importKnowledgeTextFile(proj.id, fileName, content)
                }
            }
        }
    }

    val proj = project
    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(screenBg)
            .systemBarsPadding(),
        containerColor = screenBg,
        topBar = {
            TopAppBar(
                title = { Text("Project Knowledge", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = screenBg)
            )
        }
    ) { innerPadding ->
        if (proj == null) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                Text("Project not found", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            return@Scaffold
        }

        val accent = Color(proj.colorHex)
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(Spacing.md),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                Text(
                    text = "Knowledge files and notes attached here are automatically available inside \"${proj.name}\" chats only.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { attachKnowledgeDocLauncher.launch(arrayOf("text/*", "application/json", "*/*")) },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Attach File")
                    }
                    OutlinedButton(
                        onClick = { showPasteKnowledgeDialog = true },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Outlined.MenuBook, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Add Note")
                    }
                }
            }

            if (proj.knowledgeFiles.isEmpty()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(Radius.lg),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "No knowledge files attached yet.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
            } else {
                items(items = proj.knowledgeFiles, key = { it.id }) { kf ->
                    Surface(
                        shape = RoundedCornerShape(Radius.md),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(12.dp)
                        ) {
                            Icon(
                                Icons.Outlined.Description,
                                contentDescription = null,
                                tint = accent,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(kf.name, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium))
                                Text(
                                    "${kf.charCount} chars · ${kf.preview}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            IconButton(onClick = {
                                scope.launch { container.projectRepository.removeKnowledgeFile(proj.id, kf.id) }
                            }) {
                                Icon(Icons.Outlined.DeleteOutline, contentDescription = "Remove file")
                            }
                        }
                    }
                }
            }
        }
    }

    if (showPasteKnowledgeDialog && proj != null) {
        var noteTitle by remember { mutableStateOf("") }
        var noteBody by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showPasteKnowledgeDialog = false },
            title = { Text("Add Knowledge Note") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = noteTitle,
                        onValueChange = { noteTitle = it },
                        label = { Text("Title (e.g. API Schema)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = noteBody,
                        onValueChange = { noteBody = it },
                        label = { Text("Content") },
                        minLines = 4,
                        maxLines = 8,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = noteBody.isNotBlank(),
                    onClick = {
                        showPasteKnowledgeDialog = false
                        val fname = (noteTitle.trim().ifBlank { "note" }) + ".md"
                        scope.launch {
                            container.projectRepository.importKnowledgeTextFile(proj.id, fname, noteBody)
                        }
                    }
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showPasteKnowledgeDialog = false }) { Text("Cancel") }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProjectSecretsScreen(
    container: AppContainer,
    projectId: String,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val isDark = LocalAppDarkMode.current
    val screenBg = if (isDark) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.surfaceContainerLow

    val project by container.projectRepository.observeProject(projectId).collectAsStateWithLifecycle(initialValue = null)
    val allSecrets by container.globalSecretsVault.entries.collectAsStateWithLifecycle()
    val projectSecrets = remember(allSecrets, projectId) {
        allSecrets.filter { it.projectId == projectId }
    }

    var showSecretEditor by remember { mutableStateOf(false) }
    var editingSecret by remember { mutableStateOf<SecretMetadata?>(null) }
    var revealedValues by remember { mutableStateOf<Map<String, String>>(emptyMap()) }

    val proj = project
    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(screenBg)
            .systemBarsPadding(),
        containerColor = screenBg,
        topBar = {
            TopAppBar(
                title = { Text("Project Secrets", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = screenBg)
            )
        }
    ) { innerPadding ->
        if (proj == null) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                Text("Project not found", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            return@Scaffold
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(Spacing.md),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                Surface(
                    shape = RoundedCornerShape(Radius.lg),
                    color = Color(0xFFE11D48).copy(alpha = 0.08f),
                    border = BorderStroke(1.dp, Color(0xFFE11D48).copy(alpha = 0.25f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(14.dp)
                    ) {
                        Icon(Icons.Outlined.Lock, contentDescription = null, tint = Color(0xFFE11D48), modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "Strict Isolation: Project secrets work ONLY inside chats of \"${proj.name}\".",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
            item {
                Button(
                    onClick = {
                        editingSecret = null
                        showSecretEditor = true
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Add Project Secret")
                }
            }
            items(items = projectSecrets, key = { "${it.projectId}:${it.name}" }) { meta ->
                val revealed = revealedValues[meta.name]
                Surface(
                    shape = RoundedCornerShape(Radius.lg),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.VpnKey, contentDescription = null, tint = Color(0xFFE11D48), modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(meta.name, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
                                Text(
                                    GlobalSecretsVault.formatPlaceholder(meta.name),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            IconButton(onClick = {
                                revealedValues = if (revealed != null) {
                                    revealedValues - meta.name
                                } else {
                                    val secret = container.globalSecretsVault.getValueForUserUi(meta.name, projectId = proj.id)
                                    if (secret != null) revealedValues + (meta.name to secret) else revealedValues
                                }
                            }) {
                                Icon(
                                    if (revealed != null) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                    contentDescription = "Reveal secret"
                                )
                            }
                            IconButton(onClick = {
                                editingSecret = meta
                                showSecretEditor = true
                            }) {
                                Icon(Icons.Outlined.Edit, contentDescription = "Edit secret")
                            }
                            IconButton(onClick = {
                                scope.launch {
                                    container.globalSecretsVault.deleteSecret(meta.name, projectId = proj.id)
                                }
                            }) {
                                Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete secret")
                            }
                        }
                        if (meta.description.isNotBlank()) {
                            Text(meta.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (revealed != null) {
                            Spacer(Modifier.height(6.dp))
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = revealed,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.padding(8.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showSecretEditor && proj != null) {
        ProjectSecretEditorDialog(
            initialMeta = editingSecret,
            existingValue = editingSecret?.let { container.globalSecretsVault.getValueForUserUi(it.name, projectId = proj.id) }.orEmpty(),
            onDismiss = { showSecretEditor = false },
            onSave = { name, value, desc, scopes ->
                showSecretEditor = false
                scope.launch {
                    container.globalSecretsVault.saveSecret(
                        rawName = name,
                        value = value,
                        description = desc,
                        owner = SecretOwner.USER,
                        allowedTools = scopes,
                        projectId = proj.id
                    )
                }
            }
        )
    }
}

@Composable
private fun ProjectEditorDialog(
    container: AppContainer,
    existingProject: Project?,
    onDismiss: () -> Unit,
    onSaved: (Project) -> Unit
) {
    val scope = rememberCoroutineScope()

    var name by remember { mutableStateOf(existingProject?.name.orEmpty()) }
    var description by remember { mutableStateOf(existingProject?.description.orEmpty()) }
    var colorHex by remember { mutableLongStateOf(existingProject?.colorHex ?: PROJECT_COLORS.first()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existingProject == null) "Create New Project" else "Edit Project") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Project Name *") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("Description (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("Accent Color", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PROJECT_COLORS.forEach { hex ->
                        val selected = hex == colorHex
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .clip(CircleShape)
                                .background(Color(hex))
                                .then(
                                    if (selected) Modifier.border(2.5.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                                    else Modifier
                                )
                                .clickable { colorHex = hex }
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = name.isNotBlank(),
                onClick = {
                    scope.launch {
                        if (existingProject == null) {
                            val created = container.projectRepository.createProject(
                                name = name,
                                description = description,
                                colorHex = colorHex
                            )
                            onSaved(created)
                        } else {
                            val updated = existingProject.copy(
                                name = name.trim(),
                                description = description.trim(),
                                colorHex = colorHex
                            )
                            container.projectRepository.updateProject(updated)
                            onSaved(updated)
                        }
                    }
                }
            ) {
                Text(if (existingProject == null) "Create" else "Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProjectSecretEditorDialog(
    initialMeta: SecretMetadata?,
    existingValue: String,
    onDismiss: () -> Unit,
    onSave: (name: String, value: String, description: String, allowedTools: List<String>) -> Unit
) {
    var name by remember { mutableStateOf(initialMeta?.name.orEmpty()) }
    var value by remember { mutableStateOf(existingValue) }
    var desc by remember { mutableStateOf(initialMeta?.description.orEmpty()) }
    var showVal by remember { mutableStateOf(false) }
    var scopes by remember {
        mutableStateOf(
            initialMeta?.allowedTools?.ifEmpty { SecretMetadata.DEFAULT_ALLOWED_TOOLS }
                ?: SecretMetadata.DEFAULT_ALLOWED_TOOLS
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initialMeta == null) "Add Project Secret" else "Edit ${initialMeta.name}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    enabled = initialMeta == null,
                    label = { Text("Secret Name (e.g. DB_PASSWORD)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    label = { Text("Secret Value") },
                    visualTransformation = if (showVal) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showVal = !showVal }) {
                            Icon(
                                if (showVal) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                contentDescription = "Toggle visibility"
                            )
                        }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = desc,
                    onValueChange = { desc = it },
                    label = { Text("Description (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text("Allowed Tools", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    GlobalSecretsVault.ALL_SCOPE_OPTIONS.forEach { opt ->
                        val active = opt in scopes
                        FilterChip(
                            selected = active,
                            onClick = {
                                scopes = if (active) (scopes - opt) else (scopes + opt)
                            },
                            label = { Text(opt, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = name.isNotBlank() && value.isNotBlank(),
                onClick = { onSave(name, value, desc, scopes.ifEmpty { SecretMetadata.DEFAULT_ALLOWED_TOOLS }) }
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun ProjectMetaChip(label: String, tint: Color) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = tint.copy(alpha = 0.11f)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}
