package com.neuron.ai.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.neuron.ai.core.mcp.McpServerConfig
import com.neuron.ai.core.mcp.McpTransport
import com.neuron.ai.di.AppContainer
import com.neuron.ai.ui.components.NeuronAnimatedSwitch
import com.neuron.ai.ui.components.screenContentEntrance
import com.neuron.ai.ui.theme.LocalAppDarkMode
import com.neuron.ai.ui.theme.Radius
import com.neuron.ai.ui.theme.Spacing
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun McpScreen(
    container: AppContainer,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val manager = container.mcpServerManager
    val servers by manager.servers.collectAsStateWithLifecycle(initialValue = emptyList())

    var syncingId by remember { mutableStateOf<String?>(null) }
    var editingServer by remember { mutableStateOf<McpServerConfig?>(null) }
    var showAddDialog by remember { mutableStateOf(false) }

    val isDark = LocalAppDarkMode.current
    val screenBg = if (isDark) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.surfaceContainer
    val cardBg = MaterialTheme.colorScheme.surface
    val cardBorder = MaterialTheme.colorScheme.outline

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
                        text = "MCP Servers",
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 20.sp
                        )
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = screenBg)
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { showAddDialog = true }) {
                Icon(Icons.Outlined.Add, contentDescription = "Add MCP server")
            }
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .screenContentEntrance(),
            contentPadding = PaddingValues(horizontal = Spacing.lg, vertical = Spacing.sm),
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            if (servers.isEmpty()) {
                item(key = "mcp_empty") {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(Radius.lg),
                        color = cardBg,
                        border = BorderStroke(1.dp, cardBorder)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = Spacing.lg, vertical = 28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .background(Color(0xFF06B6D4).copy(alpha = 0.12f), RoundedCornerShape(12.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Extension,
                                    contentDescription = null,
                                    tint = Color(0xFF06B6D4)
                                )
                            }
                            Text(
                                text = "No MCP servers connected",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                            )
                            Text(
                                text = "Add remote HTTP/SSE or local Termux stdio servers here, or ask the AI directly in chat.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(servers, key = { it.id }) { server ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { editingServer = server },
                        shape = RoundedCornerShape(Radius.lg),
                        color = cardBg,
                        border = BorderStroke(1.dp, cardBorder)
                    ) {
                        Column(
                            modifier = Modifier.padding(Spacing.lg),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .background(Color(0xFF06B6D4).copy(alpha = 0.12f), RoundedCornerShape(10.dp)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Extension,
                                        contentDescription = null,
                                        tint = Color(0xFF06B6D4),
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = server.name,
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = if (server.transport == McpTransport.HTTP_SSE) {
                                            server.url.substringBefore('?')
                                        } else {
                                            "${server.command} ${server.args.joinToString(" ")}".trim()
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                NeuronAnimatedSwitch(
                                    checked = server.enabled,
                                    onCheckedChange = { checked ->
                                        scope.launch { manager.setEnabled(server.id, checked) }
                                    }
                                )
                            }

                            if (!server.lastError.isNullOrBlank()) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.4f)
                                ) {
                                    Text(
                                        text = server.lastError,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                    )
                                }
                            }

                            if (server.tools.isNotEmpty()) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    server.tools.take(12).forEach { t ->
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
                                        ) {
                                            Text(
                                                text = t.name,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                            )
                                        }
                                    }
                                    if (server.tools.size > 12) {
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.1f)
                                        ) {
                                            Text(
                                                text = "+${server.tools.size - 12} more",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                            )
                                        }
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.1f)
                                ) {
                                    Text(
                                        text = "${server.transport.label} · ${server.tools.size} tools",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                                Row {
                                    IconButton(
                                        enabled = syncingId != server.id,
                                        onClick = {
                                            syncingId = server.id
                                            scope.launch {
                                                try {
                                                    manager.syncServer(server.id)
                                                } finally {
                                                    syncingId = null
                                                }
                                            }
                                        }
                                    ) {
                                        if (syncingId == server.id) {
                                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                        } else {
                                            Icon(Icons.Outlined.Refresh, contentDescription = "Sync tools", modifier = Modifier.size(18.dp))
                                        }
                                    }
                                    IconButton(onClick = { editingServer = server }) {
                                        Icon(Icons.Outlined.Edit, contentDescription = "Edit", modifier = Modifier.size(18.dp))
                                    }
                                    IconButton(onClick = { scope.launch { manager.deleteServer(server.id) } }) {
                                        Icon(
                                            Icons.Outlined.DeleteOutline,
                                            contentDescription = "Delete",
                                            tint = MaterialTheme.colorScheme.error.copy(alpha = 0.85f),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item(key = "mcp_spacer") { Spacer(Modifier.height(72.dp)) }
        }
    }

    if (showAddDialog || editingServer != null) {
        val current = editingServer
        var name by remember(current) { mutableStateOf(current?.name.orEmpty()) }
        var transport by remember(current) { mutableStateOf(current?.transport ?: McpTransport.HTTP_SSE) }
        var url by remember(current) { mutableStateOf(current?.url.orEmpty()) }
        var command by remember(current) { mutableStateOf(current?.command.orEmpty()) }
        var argsText by remember(current) { mutableStateOf(current?.args?.joinToString(" ").orEmpty()) }
        var headersText by remember(current) {
            mutableStateOf(
                current?.headers?.entries?.joinToString("\n") { "${it.key}: ${it.value}" }.orEmpty()
            )
        }

        val canSave = name.isNotBlank() && (
            (transport == McpTransport.HTTP_SSE && url.isNotBlank()) ||
                (transport == McpTransport.STDIO && command.isNotBlank())
            )

        AlertDialog(
            onDismissRequest = {
                showAddDialog = false
                editingServer = null
            },
            title = { Text(if (current == null) "Add MCP Server" else "Edit MCP Server") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = transport == McpTransport.HTTP_SSE,
                            onClick = { transport = McpTransport.HTTP_SSE },
                            label = { Text("HTTP / SSE") }
                        )
                        FilterChip(
                            selected = transport == McpTransport.STDIO,
                            onClick = { transport = McpTransport.STDIO },
                            label = { Text("Local Stdio") }
                        )
                    }
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("Server name") },
                        placeholder = { Text("e.g. Context7 Docs") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (transport == McpTransport.HTTP_SSE) {
                        OutlinedTextField(
                            value = url,
                            onValueChange = { url = it },
                            label = { Text("Server URL") },
                            placeholder = { Text("https://mcp.example.com/mcp") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = headersText,
                            onValueChange = { headersText = it },
                            label = { Text("Headers (optional)") },
                            placeholder = { Text("Authorization: Bearer ...") },
                            minLines = 2,
                            maxLines = 4,
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        OutlinedTextField(
                            value = command,
                            onValueChange = { command = it },
                            label = { Text("Command") },
                            placeholder = { Text("e.g. npx or python3") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = argsText,
                            onValueChange = { argsText = it },
                            label = { Text("Arguments") },
                            placeholder = { Text("-y @modelcontextprotocol/server-memory") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showAddDialog = false
                    editingServer = null
                }) { Text("Cancel") }
            },
            confirmButton = {
                TextButton(
                    enabled = canSave,
                    onClick = {
                        val parsedHeaders = headersText.lineSequence()
                            .mapNotNull { line ->
                                val idx = line.indexOf(':')
                                if (idx <= 0) null
                                else line.substring(0, idx).trim() to line.substring(idx + 1).trim()
                            }
                            .filter { it.first.isNotBlank() && it.second.isNotBlank() }
                            .toMap()
                        val parsedArgs = argsText.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
                        val existing = current
                        showAddDialog = false
                        editingServer = null
                        scope.launch {
                            if (existing == null) {
                                manager.addServer(
                                    name = name,
                                    transport = transport,
                                    url = url,
                                    command = command,
                                    args = parsedArgs,
                                    headers = parsedHeaders
                                )
                            } else {
                                manager.updateServer(
                                    id = existing.id,
                                    name = name,
                                    transport = transport,
                                    url = url,
                                    command = command,
                                    args = parsedArgs,
                                    headers = parsedHeaders
                                )
                            }
                        }
                    }
                ) { Text("Save & Sync") }
            }
        )
    }
}
