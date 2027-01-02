package com.neuron.ai.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.neuron.ai.core.security.GlobalSecretsVault
import com.neuron.ai.core.security.SecretMetadata
import com.neuron.ai.core.security.SecretOwner
import com.neuron.ai.di.AppContainer
import com.neuron.ai.ui.theme.LocalAppDarkMode
import com.neuron.ai.ui.theme.Radius
import com.neuron.ai.ui.theme.Spacing
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun GlobalSecretsScreen(
    container: AppContainer,
    onBack: () -> Unit
) {
    val vault = container.globalSecretsVault
    val allEntries by vault.entries.collectAsStateWithLifecycle()
    val entries = remember(allEntries) { allEntries.filter { it.projectId == null } }
    val scope = rememberCoroutineScope()
    val isDark = LocalAppDarkMode.current
    val screenBg = if (isDark) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.surfaceContainer

    var showEditor by remember { mutableStateOf(false) }
    var editingMeta by remember { mutableStateOf<SecretMetadata?>(null) }
    var deletingMeta by remember { mutableStateOf<SecretMetadata?>(null) }
    var revealedValues by remember { mutableStateOf<Map<String, String>>(emptyMap()) }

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
                        "Global Secrets",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 20.sp)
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
            FloatingActionButton(
                onClick = {
                    editingMeta = null
                    showEditor = true
                }
            ) {
                Icon(Icons.Outlined.Add, contentDescription = "Add secret")
            }
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = Spacing.lg, vertical = Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            item {
                Surface(
                    shape = RoundedCornerShape(Radius.lg),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(Spacing.md),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            Icons.Outlined.Lock,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 2.dp).size(20.dp)
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = "Encrypted in Android Keystore. AI can list secret names and bind them via {{SECRET:NAME}} in HTTP/API calls, providers, and voice settings, but can never read or inspect saved values.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (entries.isEmpty()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(Radius.lg),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                Icons.Outlined.VpnKey,
                                contentDescription = null,
                                tint = Color(0xFFE11D48),
                                modifier = Modifier.size(32.dp)
                            )
                            Spacer(Modifier.height(8.dp))
                            Text("No global secrets saved", style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Tap + to store API keys, tokens, or passwords safely.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(entries, key = { it.name }) { entry ->
                    val revealed = revealedValues[entry.name]
                    Surface(
                        shape = RoundedCornerShape(Radius.lg),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .background(Color(0xFFE11D48).copy(alpha = 0.12f), RoundedCornerShape(10.dp)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        Icons.Outlined.VpnKey,
                                        contentDescription = null,
                                        tint = Color(0xFFE11D48),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            entry.name,
                                            style = MaterialTheme.typography.titleSmall.copy(
                                                fontFamily = FontFamily.Monospace,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = if (entry.owner == SecretOwner.AI) {
                                                MaterialTheme.colorScheme.secondaryContainer
                                            } else {
                                                MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                                            }
                                        ) {
                                            Text(
                                                text = if (entry.owner == SecretOwner.AI) "AI-managed" else "User",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (entry.owner == SecretOwner.AI) {
                                                    MaterialTheme.colorScheme.onSecondaryContainer
                                                } else {
                                                    MaterialTheme.colorScheme.primary
                                                },
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                    if (entry.description.isNotBlank()) {
                                        Text(
                                            entry.description,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                IconButton(onClick = {
                                    revealedValues = if (revealed != null) {
                                        revealedValues - entry.name
                                    } else {
                                        revealedValues + (entry.name to (vault.getValueForUserUi(entry.name) ?: ""))
                                    }
                                }) {
                                    Icon(
                                        if (revealed != null) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                        contentDescription = if (revealed != null) "Hide" else "Reveal"
                                    )
                                }
                                IconButton(onClick = {
                                    editingMeta = entry
                                    showEditor = true
                                }) {
                                    Icon(Icons.Outlined.Edit, contentDescription = "Edit")
                                }
                                IconButton(onClick = { deletingMeta = entry }) {
                                    Icon(
                                        Icons.Outlined.DeleteOutline,
                                        contentDescription = "Delete",
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = if (revealed != null) revealed else "••••••••••••••••  (${GlobalSecretsVault.formatPlaceholder(entry.name)})",
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(6.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                val scopes = entry.allowedTools.ifEmpty { GlobalSecretsVault.DEFAULT_ALLOWED_TOOLS }
                                scopes.forEach { scopeId ->
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh
                                    ) {
                                        Text(
                                            text = scopeId,
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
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

    if (showEditor) {
        var nameText by remember(editingMeta) { mutableStateOf(editingMeta?.name.orEmpty()) }
        var valueText by remember(editingMeta) {
            mutableStateOf(editingMeta?.let { vault.getValueForUserUi(it.name).orEmpty() }.orEmpty())
        }
        var descText by remember(editingMeta) { mutableStateOf(editingMeta?.description.orEmpty()) }
        var envVarText by remember(editingMeta) { mutableStateOf(editingMeta?.envVarName.orEmpty()) }
        var selectedScopes by remember(editingMeta) {
            mutableStateOf(
                editingMeta?.allowedTools?.ifEmpty { GlobalSecretsVault.DEFAULT_ALLOWED_TOOLS }?.toSet()
                    ?: GlobalSecretsVault.DEFAULT_ALLOWED_TOOLS.toSet()
            )
        }
        var showSecret by remember { mutableStateOf(false) }
        var errorText by remember { mutableStateOf<String?>(null) }

        AlertDialog(
            onDismissRequest = { showEditor = false },
            title = { Text(if (editingMeta == null) "Add Global Secret" else "Edit ${editingMeta?.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = nameText,
                        onValueChange = { nameText = it },
                        enabled = editingMeta == null,
                        label = { Text("Secret name (e.g. OPENAI_KEY)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = valueText,
                        onValueChange = { valueText = it },
                        label = { Text("Secret value / token / password") },
                        visualTransformation = if (showSecret) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { showSecret = !showSecret }) {
                                Icon(
                                    if (showSecret) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                    contentDescription = null
                                )
                            }
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = descText,
                        onValueChange = { descText = it },
                        label = { Text("Optional description (visible to AI)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = envVarText,
                        onValueChange = { envVarText = it },
                        label = { Text("Env var name (optional, e.g. GITHUB_TOKEN)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        "Allowed Tools (terminal/python require explicit opt-in):",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        GlobalSecretsVault.ALL_SCOPE_OPTIONS.forEach { scopeOption ->
                            val selected = scopeOption in selectedScopes
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    selectedScopes = if (selected && selectedScopes.size > 1) {
                                        selectedScopes - scopeOption
                                    } else {
                                        selectedScopes + scopeOption
                                    }
                                },
                                label = {
                                    Text(
                                        scopeOption,
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace)
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors()
                            )
                        }
                    }
                    if (errorText != null) {
                        Text(errorText!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    scope.launch {
                        val res = vault.saveSecret(
                            rawName = editingMeta?.name ?: nameText,
                            value = valueText,
                            description = descText,
                            owner = editingMeta?.owner ?: SecretOwner.USER,
                            allowedTools = selectedScopes.toList(),
                            envVarName = envVarText.takeIf { it.isNotBlank() }
                        )
                        if (res.isSuccess) {
                            revealedValues = revealedValues - (editingMeta?.name ?: nameText)
                            showEditor = false
                        } else {
                            errorText = res.exceptionOrNull()?.message ?: "Could not save secret."
                        }
                    }
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showEditor = false }) { Text("Cancel") }
            }
        )
    }

    deletingMeta?.let { target ->
        AlertDialog(
            onDismissRequest = { deletingMeta = null },
            title = { Text("Delete '${target.name}'?") },
            text = { Text("Tools referencing {{SECRET:${target.name}}} will stop receiving this credential.") },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        vault.deleteSecret(target.name)
                        revealedValues = revealedValues - target.name
                        deletingMeta = null
                    }
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deletingMeta = null }) { Text("Cancel") }
            }
        )
    }
}
