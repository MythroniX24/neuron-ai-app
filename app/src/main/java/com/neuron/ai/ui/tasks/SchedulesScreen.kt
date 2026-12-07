package com.neuron.ai.ui.tasks

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.AlertDialog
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
import com.neuron.ai.core.schedule.ScheduleKind
import com.neuron.ai.core.schedule.ScheduledRunStatus
import com.neuron.ai.core.schedule.ScheduledTask
import com.neuron.ai.di.AppContainer
import com.neuron.ai.ui.components.NeuronAnimatedSwitch
import com.neuron.ai.ui.theme.LocalAppDarkMode
import com.neuron.ai.ui.theme.Radius
import com.neuron.ai.ui.theme.Spacing
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SchedulesScreen(
    container: AppContainer,
    onBack: () -> Unit,
    onOpenChat: (String) -> Unit = {}
) {
    val scope = rememberCoroutineScope()
    val manager = container.scheduledTaskManager
    val tasks by manager.tasks.collectAsStateWithLifecycle(initialValue = emptyList())

    var showCreateDialog by remember { mutableStateOf(false) }
    var editingTask by remember { mutableStateOf<ScheduledTask?>(null) }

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
                        text = "Scheduled Tasks",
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
            FloatingActionButton(onClick = { showCreateDialog = true }) {
                Icon(Icons.Outlined.Add, contentDescription = "Add schedule")
            }
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = Spacing.lg, vertical = Spacing.sm),
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            if (tasks.isEmpty()) {
                item(key = "sched_empty") {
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
                                    .background(Color(0xFFF59E0B).copy(alpha = 0.12f), RoundedCornerShape(12.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Schedule,
                                    contentDescription = null,
                                    tint = Color(0xFFF59E0B)
                                )
                            }
                            Text(
                                text = "No scheduled tasks",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                            )
                            Text(
                                text = "Schedule automated AI workers here or ask the AI directly in chat.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(tasks, key = { it.id }) { task ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { editingTask = task },
                        shape = RoundedCornerShape(Radius.lg),
                        color = cardBg,
                        border = BorderStroke(1.dp, cardBorder)
                    ) {
                        Column(
                            modifier = Modifier.padding(Spacing.lg),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .background(Color(0xFFF59E0B).copy(alpha = 0.12f), RoundedCornerShape(10.dp)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Schedule,
                                        contentDescription = null,
                                        tint = Color(0xFFF59E0B),
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = task.title,
                                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val cadence = if (task.scheduleKind == ScheduleKind.ONCE) {
                                        "Once (${task.intervalMinutes}m)"
                                    } else {
                                        "Every ${task.intervalMinutes}m"
                                    }
                                    Text(
                                        text = "$cadence · ${task.lastRunStatus.name}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                NeuronAnimatedSwitch(
                                    checked = task.enabled,
                                    onCheckedChange = { checked ->
                                        scope.launch { manager.updateTask(id = task.id, enabled = checked) }
                                    }
                                )
                            }

                            Text(
                                text = task.prompt,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )

                            if (!task.lastRunSummary.isNullOrBlank()) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                                ) {
                                    Text(
                                        text = task.lastRunSummary,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (task.lastRunStatus == ScheduledRunStatus.FAILED) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val cid = task.conversationId
                                if (!cid.isNullOrBlank()) {
                                    TextButton(onClick = { onOpenChat(cid) }) {
                                        Text("Open Chat")
                                    }
                                }
                                IconButton(onClick = { manager.runNow(task.id) }) {
                                    Icon(
                                        Icons.Outlined.PlayArrow,
                                        contentDescription = "Run now",
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                                IconButton(onClick = { scope.launch { manager.deleteTask(task.id) } }) {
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

            item(key = "sched_spacer") { Spacer(Modifier.height(72.dp)) }
        }
    }

    if (showCreateDialog || editingTask != null) {
        val current = editingTask
        var title by remember(current) { mutableStateOf(current?.title.orEmpty()) }
        var prompt by remember(current) { mutableStateOf(current?.prompt.orEmpty()) }
        var kind by remember(current) { mutableStateOf(current?.scheduleKind ?: ScheduleKind.INTERVAL) }
        var minutesText by remember(current) { mutableStateOf((current?.intervalMinutes ?: 60L).toString()) }

        AlertDialog(
            onDismissRequest = {
                showCreateDialog = false
                editingTask = null
            },
            title = { Text(if (current == null) "Schedule AI Worker" else "Edit Schedule") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = kind == ScheduleKind.INTERVAL,
                            onClick = { kind = ScheduleKind.INTERVAL },
                            label = { Text("Recurring") }
                        )
                        FilterChip(
                            selected = kind == ScheduleKind.ONCE,
                            onClick = { kind = ScheduleKind.ONCE },
                            label = { Text("One-time") }
                        )
                    }
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it },
                        label = { Text("Title") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = prompt,
                        onValueChange = { prompt = it },
                        label = { Text("Task prompt") },
                        minLines = 3,
                        maxLines = 5,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = minutesText,
                        onValueChange = { minutesText = it.filter { ch -> ch.isDigit() } },
                        label = { Text(if (kind == ScheduleKind.INTERVAL) "Interval minutes (min 15)" else "Delay minutes") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showCreateDialog = false
                    editingTask = null
                }) { Text("Cancel") }
            },
            confirmButton = {
                TextButton(
                    enabled = title.isNotBlank() && prompt.isNotBlank(),
                    onClick = {
                        val mins = minutesText.toLongOrNull() ?: 60L
                        val existing = current
                        showCreateDialog = false
                        editingTask = null
                        scope.launch {
                            if (existing == null) {
                                manager.createTask(
                                    title = title,
                                    prompt = prompt,
                                    scheduleKind = kind,
                                    intervalMinutes = mins,
                                    providerId = container.providerRepository.defaultProviderId.value,
                                    modelId = container.providerRepository.defaultModelId.value
                                )
                            } else {
                                manager.updateTask(
                                    id = existing.id,
                                    title = title,
                                    prompt = prompt,
                                    scheduleKind = kind,
                                    intervalMinutes = mins
                                )
                            }
                        }
                    }
                ) { Text("Save") }
            }
        )
    }
}
