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
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MenuBook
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
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import java.io.File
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

private enum class WorkspaceChoiceMode { DEDICATED, APP_WORKSPACE, EXTERNAL_FOLDER, NONE }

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
    onOpenWorkspaceEditor: (conversationId: String?, workspaceId: String?) -> Unit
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
    val allSecrets by container.globalSecretsVault.entries.collectAsStateWithLifecycle()
    val projectSecrets = remember(allSecrets, projectId) {
        allSecrets.filter { it.projectId == projectId }
    }
    val workspaces by container.workspaceManager.workspaces.collectAsStateWithLifecycle(initialValue = emptyList())

    var selectedTab by remember { mutableIntStateOf(0) }
    var showEditProject by remember { mutableStateOf(false) }
    var showSecretEditor by remember { mutableStateOf(false) }
    var editingSecret by remember { mutableStateOf<SecretMetadata?>(null) }
    var revealedValues by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var knowledgeDraft by remember(project?.id, project?.knowledgePrompt) {
        mutableStateOf(project?.knowledgePrompt.orEmpty())
    }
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
                    val ws = container.workspaceManager.registerExternalFolder(folder)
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
                        IconButton(onClick = {
                            val editorConvId = projectChats.firstOrNull()?.id
                            onOpenWorkspaceEditor(editorConvId, proj.workspaceId)
                        }) {
                            Icon(Icons.Outlined.Code, contentDescription = "Open Code & File Editor")
                        }
                        IconButton(onClick = { showEditProject = true }) {
                            Icon(Icons.Outlined.Edit, contentDescription = "Edit Project")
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
            // Project Workspace + New Chat quick action bar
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
                            modifier = Modifier.weight(1f)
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
                                    text = activeWorkspace?.name ?: "No workspace bound",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = activeWorkspace?.rootPath ?: "Select workspace for Code & File Editor",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(
                                onClick = { folderPickerLauncher.launch(null) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text("Folder", style = MaterialTheme.typography.labelSmall)
                            }
                            OutlinedButton(
                                onClick = {
                                    val convId = projectChats.firstOrNull()?.id
                                    onOpenWorkspaceEditor(convId, proj.workspaceId)
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Icon(Icons.Outlined.Code, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Editor", style = MaterialTheme.typography.labelSmall)
                            }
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

            TabRow(selectedTabIndex = selectedTab) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("Chats (${projectChats.size})") }
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("Knowledge (${proj.knowledgeFiles.size})") }
                )
                Tab(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    text = { Text("Secrets (${projectSecrets.size})") }
                )
            }

            when (selectedTab) {
                0 -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(Spacing.md),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (projectChats.isEmpty()) {
                            item {
                                Text(
                                    text = "No chats inside this project yet. Tap \"New chat in ${proj.name}\" above to start one — it will also appear in the side panel.",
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

                1 -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(Spacing.md),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = "Project Knowledge & Instructions",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                        )
                        Text(
                            text = "Automatically injected into every chat inside \"${proj.name}\". Never shared outside this project.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedTextField(
                            value = knowledgeDraft,
                            onValueChange = { knowledgeDraft = it },
                            label = { Text("Knowledge & System Rules") },
                            placeholder = { Text("Architecture notes, API conventions, domain rules, coding guidelines…") },
                            minLines = 5,
                            maxLines = 10,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    scope.launch {
                                        container.projectRepository.setProjectKnowledge(
                                            proj.id,
                                            knowledgeDraft,
                                            proj.knowledgeFiles
                                        )
                                    }
                                }
                            ) {
                                Text("Save Knowledge")
                            }
                            OutlinedButton(onClick = { attachKnowledgeDocLauncher.launch(arrayOf("text/*", "application/json", "*/*")) }) {
                                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Attach File")
                            }
                            OutlinedButton(onClick = { showPasteKnowledgeDialog = true }) {
                                Icon(Icons.Outlined.MenuBook, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Add Note")
                            }
                        }

                        if (proj.knowledgeFiles.isNotEmpty()) {
                            Text(
                                text = "Attached Knowledge Files (${proj.knowledgeFiles.size})",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
                            )
                            proj.knowledgeFiles.forEach { kf ->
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

                2 -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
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
                                        "Strict Isolation: Project secrets work ONLY inside chats of \"${proj.name}\". Chats outside this project cannot list or resolve them.",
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
            }
        }
    }

    if (showEditProject && proj != null) {
        ProjectEditorDialog(
            container = container,
            existingProject = proj,
            onDismiss = { showEditProject = false },
            onSaved = { showEditProject = false }
        )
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProjectEditorDialog(
    container: AppContainer,
    existingProject: Project?,
    onDismiss: () -> Unit,
    onSaved: (Project) -> Unit
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var name by remember { mutableStateOf(existingProject?.name.orEmpty()) }
    var description by remember { mutableStateOf(existingProject?.description.orEmpty()) }
    var knowledgePrompt by remember { mutableStateOf(existingProject?.knowledgePrompt.orEmpty()) }
    var colorHex by remember { mutableLongStateOf(existingProject?.colorHex ?: PROJECT_COLORS.first()) }
    var wsMode by remember {
        mutableStateOf(
            when (existingProject?.workspaceId) {
                null -> if (existingProject == null) WorkspaceChoiceMode.DEDICATED else WorkspaceChoiceMode.NONE
                WorkspaceManagerImpl.APP_WORKSPACE_ID -> WorkspaceChoiceMode.APP_WORKSPACE
                else -> WorkspaceChoiceMode.DEDICATED
            }
        )
    }
    var pickedExternalFolder by remember { mutableStateOf<File?>(null) }

    // Initial project secret optional quick-add during project creation
    var initialSecretName by remember { mutableStateOf("") }
    var initialSecretValue by remember { mutableStateOf("") }

    val folderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }
            val dir = resolveTreeUriToFile(uri)
            if (dir != null && dir.exists() && dir.isDirectory) {
                pickedExternalFolder = dir
                wsMode = WorkspaceChoiceMode.EXTERNAL_FOLDER
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existingProject == null) "Create New Project" else "Edit Project") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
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

                Text("Project Workspace (Code & File Editor)", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = wsMode == WorkspaceChoiceMode.DEDICATED,
                        onClick = { wsMode = WorkspaceChoiceMode.DEDICATED },
                        label = { Text(if (existingProject?.workspaceId != null) "Keep / Dedicated" else "Dedicated Folder") }
                    )
                    FilterChip(
                        selected = wsMode == WorkspaceChoiceMode.EXTERNAL_FOLDER,
                        onClick = { folderLauncher.launch(null) },
                        label = { Text(pickedExternalFolder?.name ?: "Pick Device Folder") }
                    )
                    FilterChip(
                        selected = wsMode == WorkspaceChoiceMode.APP_WORKSPACE,
                        onClick = { wsMode = WorkspaceChoiceMode.APP_WORKSPACE },
                        label = { Text("App Workspace") }
                    )
                    FilterChip(
                        selected = wsMode == WorkspaceChoiceMode.NONE,
                        onClick = { wsMode = WorkspaceChoiceMode.NONE },
                        label = { Text("None") }
                    )
                }

                OutlinedTextField(
                    value = knowledgePrompt,
                    onValueChange = { knowledgePrompt = it },
                    label = { Text("Project Knowledge / Instructions") },
                    placeholder = { Text("Context, tech stack, coding rules for this project…") },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth()
                )

                if (existingProject == null) {
                    Text("Optional Initial Project Secret (isolated to project)", style = MaterialTheme.typography.labelMedium)
                    OutlinedTextField(
                        value = initialSecretName,
                        onValueChange = { initialSecretName = it },
                        label = { Text("Secret Name (e.g. PROJ_API_KEY)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (initialSecretName.isNotBlank()) {
                        OutlinedTextField(
                            value = initialSecretValue,
                            onValueChange = { initialSecretValue = it },
                            label = { Text("Secret Value") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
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
                        val resolvedWsId: String? = when (wsMode) {
                            WorkspaceChoiceMode.NONE -> null
                            WorkspaceChoiceMode.APP_WORKSPACE -> container.workspaceManager.ensureAppWorkspace().id
                            WorkspaceChoiceMode.EXTERNAL_FOLDER -> {
                                val f = pickedExternalFolder
                                if (f != null) container.workspaceManager.registerExternalFolder(f, name.trim()).id
                                else existingProject?.workspaceId
                            }
                            WorkspaceChoiceMode.DEDICATED -> {
                                existingProject?.workspaceId
                                    ?: container.workspaceManager.create("Project: ${name.trim()}").id
                            }
                        }
                        if (existingProject == null) {
                            val created = container.projectRepository.createProject(
                                name = name,
                                description = description,
                                knowledgePrompt = knowledgePrompt,
                                workspaceId = resolvedWsId,
                                colorHex = colorHex
                            )
                            if (initialSecretName.isNotBlank() && initialSecretValue.isNotBlank()) {
                                container.globalSecretsVault.saveSecret(
                                    rawName = initialSecretName,
                                    value = initialSecretValue,
                                    description = "Project secret for ${created.name}",
                                    owner = SecretOwner.USER,
                                    projectId = created.id
                                )
                            }
                            onSaved(created)
                        } else {
                            val updated = existingProject.copy(
                                name = name.trim(),
                                description = description.trim(),
                                knowledgePrompt = knowledgePrompt.trim(),
                                workspaceId = resolvedWsId,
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
