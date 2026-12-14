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
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Visibility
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
import com.neuron.ai.ui.components.screenContentEntrance
import com.neuron.ai.ui.theme.LocalAppDarkMode
import com.neuron.ai.ui.theme.Radius
import com.neuron.ai.ui.theme.Spacing
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SchedulesScreen(
    container: AppContainer,
    onBack: () -> Unit,
    onOpenChat: (String) -> Unit = {}
) {
    val scope = rememberCoroutineScope()
    val manager = container.scheduledTaskManager
    val tasks by manager.tasks.collectAsStateWithLifecycle(initialValue = emptyList())
    val watchdogManager = container.watchdogManager
    val watchdogs by watchdogManager.monitors.collectAsStateWithLifecycle(initialValue = emptyList())

    var activeTab by remember { mutableStateOf("schedules") }
    var showCreateDialog by remember { mutableStateOf(false) }
    var showCreateWatchdogDialog by remember { mutableStateOf(false) }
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
                        text = if (activeTab == "schedules") "Scheduled Tasks" else "Live Watchdogs",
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
            FloatingActionButton(
                onClick = {
                    if (activeTab == "schedules") showCreateDialog = true
                    else showCreateWatchdogDialog = true
                }
            ) {
                Icon(Icons.Outlined.Add, contentDescription = "Add item")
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
            item(key = "tab_selector") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = activeTab == "schedules",
                        onClick = { activeTab = "schedules" },
                        label = { Text("Scheduled (${tasks.size})") }
                    )
                    FilterChip(
                        selected = activeTab == "watchdogs",
                        onClick = { activeTab = "watchdogs" },
                        label = { Text("Watchdogs (${watchdogs.size})") }
                    )
                }
            }
            if (activeTab == "watchdogs") {
                if (watchdogs.isEmpty()) {
                    item(key = "wd_empty") {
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
                                        imageVector = Icons.Outlined.Visibility,
                                        contentDescription = null,
                                        tint = Color(0xFF06B6D4)
                                    )
                                }
                                Text(
                                    text = "No watchdogs active",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                                )
                                Text(
                                    text = "Monitor GitHub releases, prices, or websites and notify ONLY on real changes.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                } else {
                    items(watchdogs, key = { it.id }) { wd ->
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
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
                                            .background(Color(0xFF06B6D4).copy(alpha = 0.12f), RoundedCornerShape(10.dp)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Visibility,
                                            contentDescription = null,
                                            tint = Color(0xFF06B6D4),
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = wd.title,
                                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "${wd.mode.name} · every ${wd.intervalMinutes}m",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    NeuronAnimatedSwitch(
                                        checked = wd.enabled,
                                        onCheckedChange = { checked ->
                                            scope.launch { watchdogManager.toggle(wd.id, checked) }
                                        }
                                    )
                                }
                                Text(
                                    text = wd.targetUrl,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (!wd.lastDiffSummary.isNullOrBlank()) {
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                                    ) {
                                        Text(
                                            text = wd.lastDiffSummary,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                        )
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End
                                ) {
                                    IconButton(onClick = { scope.launch { watchdogManager.checkNow(wd.id) } }) {
                                        Icon(Icons.Outlined.Refresh, contentDescription = "Check now", tint = MaterialTheme.colorScheme.primary)
                                    }
                                    IconButton(onClick = { scope.launch { watchdogManager.delete(wd.id) } }) {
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
            } else if (tasks.isEmpty()) {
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
                                    val cadence = when (task.scheduleKind) {
                                        ScheduleKind.DAILY -> "Daily ${task.dailyTimeHhMm ?: "09:00"}"
                                        ScheduleKind.ONCE -> task.delaySeconds?.let { "Once (${it}s)" } ?: "Once (${task.intervalMinutes}m)"
                                        ScheduleKind.INTERVAL -> "Every ${task.intervalMinutes}m"
                                    }
                                    val runLabel = task.maxRuns?.let { "${task.runCount}/$it runs" }
                                        ?: "${task.runCount} run${if (task.runCount == 1) "" else "s"}"
                                    Text(
                                        text = "$cadence · $runLabel · ${task.lastRunStatus.name}",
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

                            if (task.lastToolsUsed.isNotEmpty() || !task.notifyOnComplete || task.requireCharging || !task.requireNetwork) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    if (!task.notifyOnComplete) {
                                        WorkerMetaTag("Silent", MaterialTheme.colorScheme.secondary)
                                    }
                                    if (task.requireCharging) {
                                        WorkerMetaTag("Charging", Color(0xFF0EA5E9))
                                    }
                                    if (!task.requireNetwork) {
                                        WorkerMetaTag("Offline OK", Color(0xFF10B981))
                                    }
                                    task.lastToolsUsed.take(4).forEach { toolId ->
                                        WorkerMetaTag(toolId, MaterialTheme.colorScheme.primary)
                                    }
                                }
                            }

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

                            var showHistory by remember(task.id) { mutableStateOf(false) }
                            if (showHistory && task.recentLogs.isNotEmpty()) {
                                Column(
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(
                                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                                            RoundedCornerShape(8.dp)
                                        )
                                        .padding(8.dp)
                                ) {
                                    val fmt = remember {
                                        java.text.SimpleDateFormat("MMM d, HH:mm", java.util.Locale.getDefault())
                                    }
                                    task.recentLogs.reversed().take(5).forEach { rec ->
                                        Text(
                                            text = "${fmt.format(java.util.Date(rec.atEpochMs))} · ${rec.status.name} · ${rec.durationMs}ms",
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                            color = if (rec.status == ScheduledRunStatus.FAILED) MaterialTheme.colorScheme.error else Color(0xFF10B981)
                                        )
                                        if (!rec.summary.isNullOrBlank()) {
                                            Text(
                                                text = rec.summary,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (task.recentLogs.isNotEmpty()) {
                                    TextButton(onClick = { showHistory = !showHistory }) {
                                        Text("Logs (${task.recentLogs.size})")
                                        Icon(
                                            imageVector = if (showHistory) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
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
        var dailyTimeText by remember(current) { mutableStateOf(current?.dailyTimeHhMm ?: "08:30") }
        var maxRunsText by remember(current) { mutableStateOf(current?.maxRuns?.toString().orEmpty()) }
        var notifyOnComplete by remember(current) { mutableStateOf(current?.notifyOnComplete ?: true) }
        var requireNetwork by remember(current) { mutableStateOf(current?.requireNetwork ?: true) }
        var requireCharging by remember(current) { mutableStateOf(current?.requireCharging ?: false) }

        AlertDialog(
            onDismissRequest = {
                showCreateDialog = false
                editingTask = null
            },
            title = { Text(if (current == null) "Schedule AI Worker" else "Edit Worker") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = kind == ScheduleKind.INTERVAL,
                            onClick = { kind = ScheduleKind.INTERVAL },
                            label = { Text("Interval") }
                        )
                        FilterChip(
                            selected = kind == ScheduleKind.DAILY,
                            onClick = { kind = ScheduleKind.DAILY },
                            label = { Text("Daily") }
                        )
                        FilterChip(
                            selected = kind == ScheduleKind.ONCE,
                            onClick = { kind = ScheduleKind.ONCE },
                            label = { Text("Once") }
                        )
                    }
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it },
                        label = { Text("Worker title") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = prompt,
                        onValueChange = { prompt = it },
                        label = { Text("Autonomous prompt / goal") },
                        minLines = 3,
                        maxLines = 5,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (kind == ScheduleKind.DAILY) {
                        OutlinedTextField(
                            value = dailyTimeText,
                            onValueChange = { dailyTimeText = it },
                            label = { Text("Daily time (24h HH:mm)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        OutlinedTextField(
                            value = minutesText,
                            onValueChange = { minutesText = it.filter { ch -> ch.isDigit() } },
                            label = { Text(if (kind == ScheduleKind.INTERVAL) "Interval minutes (min 15)" else "Delay minutes") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    OutlinedTextField(
                        value = maxRunsText,
                        onValueChange = { maxRunsText = it.filter { ch -> ch.isDigit() } },
                        label = { Text("Max runs (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = notifyOnComplete,
                            onClick = { notifyOnComplete = !notifyOnComplete },
                            label = { Text("Notify") }
                        )
                        FilterChip(
                            selected = requireNetwork,
                            onClick = { requireNetwork = !requireNetwork },
                            label = { Text("Online") }
                        )
                        FilterChip(
                            selected = requireCharging,
                            onClick = { requireCharging = !requireCharging },
                            label = { Text("Charging") }
                        )
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showCreateDialog = false
                    editingTask = null
                }) { Text("Cancel") }
            },
            confirmButton = {
                val dailyOk = kind != ScheduleKind.DAILY || com.neuron.ai.data.schedule.ScheduledTaskManager.parseDailyTime(dailyTimeText) != null
                TextButton(
                    enabled = title.isNotBlank() && prompt.isNotBlank() && dailyOk,
                    onClick = {
                        val mins = minutesText.toLongOrNull() ?: 60L
                        val maxRuns = maxRunsText.toIntOrNull()?.takeIf { it > 0 }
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
                                    modelId = container.providerRepository.defaultModelId.value,
                                    dailyTimeHhMm = if (kind == ScheduleKind.DAILY) dailyTimeText else null,
                                    maxRuns = maxRuns,
                                    notifyOnComplete = notifyOnComplete,
                                    requireNetwork = requireNetwork,
                                    requireCharging = requireCharging
                                )
                            } else {
                                manager.updateTask(
                                    id = existing.id,
                                    title = title,
                                    prompt = prompt,
                                    scheduleKind = kind,
                                    intervalMinutes = mins,
                                    dailyTimeHhMm = if (kind == ScheduleKind.DAILY) dailyTimeText else null,
                                    maxRuns = maxRuns,
                                    notifyOnComplete = notifyOnComplete,
                                    requireNetwork = requireNetwork,
                                    requireCharging = requireCharging
                                )
                            }
                        }
                    }
                ) { Text("Save") }
            }
        )
    }

    if (showCreateWatchdogDialog) {
        var wdTitle by remember { mutableStateOf("") }
        var wdUrl by remember { mutableStateOf("") }
        var wdMode by remember { mutableStateOf(com.neuron.ai.core.schedule.WatchdogMode.WEB_DIFF) }
        var wdThreshold by remember { mutableStateOf("") }
        var wdInterval by remember { mutableStateOf("60") }

        AlertDialog(
            onDismissRequest = { showCreateWatchdogDialog = false },
            title = { Text("New Watchdog Monitor") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = wdMode == com.neuron.ai.core.schedule.WatchdogMode.WEB_DIFF,
                            onClick = { wdMode = com.neuron.ai.core.schedule.WatchdogMode.WEB_DIFF },
                            label = { Text("Web") }
                        )
                        FilterChip(
                            selected = wdMode == com.neuron.ai.core.schedule.WatchdogMode.GITHUB_RELEASE,
                            onClick = { wdMode = com.neuron.ai.core.schedule.WatchdogMode.GITHUB_RELEASE },
                            label = { Text("GitHub") }
                        )
                        FilterChip(
                            selected = wdMode == com.neuron.ai.core.schedule.WatchdogMode.PRICE_DROP,
                            onClick = { wdMode = com.neuron.ai.core.schedule.WatchdogMode.PRICE_DROP },
                            label = { Text("Price") }
                        )
                    }
                    OutlinedTextField(
                        value = wdTitle,
                        onValueChange = { wdTitle = it },
                        label = { Text("Monitor Title") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = wdUrl,
                        onValueChange = { wdUrl = it },
                        label = {
                            Text(if (wdMode == com.neuron.ai.core.schedule.WatchdogMode.GITHUB_RELEASE) "owner/repo or URL" else "Page URL")
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (wdMode == com.neuron.ai.core.schedule.WatchdogMode.PRICE_DROP) {
                        OutlinedTextField(
                            value = wdThreshold,
                            onValueChange = { wdThreshold = it.filter { c -> c.isDigit() || c == '.' } },
                            label = { Text("Target max price (optional)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    OutlinedTextField(
                        value = wdInterval,
                        onValueChange = { wdInterval = it.filter { c -> c.isDigit() } },
                        label = { Text("Check interval minutes (min 15)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreateWatchdogDialog = false }) { Text("Cancel") }
            },
            confirmButton = {
                TextButton(
                    enabled = wdTitle.isNotBlank() && wdUrl.isNotBlank(),
                    onClick = {
                        val titleCopy = wdTitle.trim()
                        val urlCopy = wdUrl.trim()
                        val modeCopy = wdMode
                        val thresholdCopy = wdThreshold.toDoubleOrNull()
                        val intervalCopy = wdInterval.toIntOrNull()?.coerceAtLeast(15) ?: 60
                        showCreateWatchdogDialog = false
                        scope.launch {
                            val created = watchdogManager.create(
                                title = titleCopy,
                                targetUrl = urlCopy,
                                mode = modeCopy,
                                targetThreshold = thresholdCopy,
                                intervalMinutes = intervalCopy
                            )
                            watchdogManager.checkNow(created.id)
                        }
                    }
                ) { Text("Create") }
            }
        )
    }
}

@Composable
private fun WorkerMetaTag(text: String, color: Color) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = color.copy(alpha = 0.12f)
    ) {
        Text(
            text = text,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Medium,
            color = color,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
        )
    }
}
