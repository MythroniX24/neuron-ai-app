package com.neuron.ai.ui.drawer

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import com.neuron.ai.ui.components.entrancePop
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.neuron.ai.core.conversation.Conversation
import com.neuron.ai.di.AppContainer
import com.neuron.ai.ui.components.BrandMark
import com.neuron.ai.ui.components.screenContentEntrance
import com.neuron.ai.ui.theme.Spacing
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Hamburger sidebar: new chat, searchable chat history with long-press
 * actions (pin / rename / delete), settings. Pinned chats float to the top.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppDrawer(
    container: AppContainer,
    activeConversationId: String? = null,
    isDrawerVisible: Boolean = true,
    onOpenChat: (String) -> Unit,
    onNewChat: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenTerminal: () -> Unit = {}
) {
    var conversations by remember { mutableStateOf<List<Conversation>>(emptyList()) }
    var activeTasks by remember { mutableStateOf<List<com.neuron.ai.core.task.Task>>(emptyList()) }
    androidx.compose.runtime.LaunchedEffect(container) {
        if (conversations.isEmpty()) {
            conversations = runCatching { container.conversationRepository.conversations.first() }.getOrDefault(emptyList())
        }
    }
    androidx.compose.runtime.LaunchedEffect(isDrawerVisible, container) {
        if (!isDrawerVisible) return@LaunchedEffect
        launch {
            container.conversationRepository.conversations.collect { conversations = it }
        }
        launch {
            container.taskManager.tasks.collect { activeTasks = it }
        }
    }
    val workingConversationIds = remember(activeTasks) {
        activeTasks
            .filter {
                it.status == com.neuron.ai.core.task.Task.Status.RUNNING ||
                    it.status == com.neuron.ai.core.task.Task.Status.WAITING_FOR_PERMISSION
            }
            .mapNotNull { it.conversationId }
            .toSet()
    }
    val scope = rememberCoroutineScope()
    val repo = container.conversationRepository
    val dateFormat = remember { DateFormat.getDateInstance(DateFormat.SHORT) }
    var entranceSettled by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(isDrawerVisible) {
        if (isDrawerVisible && !entranceSettled) {
            kotlinx.coroutines.delay(320L)
            entranceSettled = true
        }
    }

    // Instant title filter — chat titles derive from their first message, so
    // this doubles as content search for finding older chats.
    var query by rememberSaveable { mutableStateOf("") }
    val filtered = remember(conversations, query) {
        val q = query.trim()
        if (q.isBlank()) conversations
        else conversations.filter { it.title.contains(q, ignoreCase = true) }
    }

    // Rename & Delete dialog targets.
    var renameTarget by remember { mutableStateOf<Conversation?>(null) }
    var deleteTarget by remember { mutableStateOf<Conversation?>(null) }

    ModalDrawerSheet(
        drawerContainerColor = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .screenContentEntrance()
        ) {
            // ---- Brand header ------------------------------------------------
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.lg, vertical = Spacing.lg)
            ) {
                BrandMark()
                Spacer(Modifier.size(Spacing.sm))
                Text(
                    text = "Neuron AI",
                    style = MaterialTheme.typography.titleMedium
                )
            }

            NavigationDrawerItem(
                icon = { Icon(Icons.Outlined.Add, contentDescription = null) },
                label = { Text("New chat") },
                selected = false,
                onClick = onNewChat,
                modifier = Modifier.padding(horizontal = Spacing.md)
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = Spacing.sm))

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search chats") },
                leadingIcon = {
                    Icon(Icons.Outlined.Search, contentDescription = null)
                },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Outlined.Close, contentDescription = "Clear search")
                        }
                    }
                },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.md)
            )

            Text(
                text = "Chats",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.xs)
            )

            val (pinnedChats, recentChats) = remember(filtered) {
                filtered.partition { it.pinned }
            }

            LazyColumn(modifier = Modifier.weight(1f)) {
                if (filtered.isEmpty()) {
                    item(key = "empty-chats", contentType = "drawer_empty") {
                        Text(
                            text = if (query.isNotBlank()) "No chats match \"$query\"" else "No conversations yet",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.md)
                        )
                    }
                }
                if (pinnedChats.isNotEmpty()) {
                    item(key = "header-pinned", contentType = "drawer_header") {
                        Text(
                            text = "Pinned",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.xs)
                        )
                    }
                    items(
                        items = pinnedChats,
                        key = { it.id },
                        contentType = { "drawer_chat" }
                    ) { conversation ->
                        DrawerChatItem(
                            conversation = conversation,
                            dateLabel = remember(conversation.updatedAtEpochMs) {
                                dateFormat.format(Date(conversation.updatedAtEpochMs))
                            },
                            isSelected = conversation.id == activeConversationId,
                            isWorking = isDrawerVisible && (conversation.id in workingConversationIds),
                            onClick = { onOpenChat(conversation.id) },
                            onTogglePin = {
                                scope.launch { repo.setConversationPinned(conversation.id, !conversation.pinned) }
                            },
                            onRename = { renameTarget = conversation },
                            onDelete = { deleteTarget = conversation }
                        )
                    }
                }
                if (recentChats.isNotEmpty()) {
                    if (pinnedChats.isNotEmpty()) {
                        item(key = "header-recent", contentType = "drawer_header") {
                            Text(
                                text = "Recent",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(
                                    start = Spacing.lg,
                                    end = Spacing.lg,
                                    top = Spacing.sm,
                                    bottom = Spacing.xs
                                )
                            )
                        }
                    }
                    itemsIndexed(
                        items = recentChats,
                        key = { _, c -> c.id },
                        contentType = { _, _ -> "drawer_chat" }
                    ) { index, conversation ->
                        Box(
                            Modifier.entrancePop(
                                delayMs = if (!entranceSettled && index < 6) index * 32 else 0,
                                enabled = !entranceSettled
                            )
                        ) {
                            DrawerChatItem(
                                conversation = conversation,
                                dateLabel = remember(conversation.updatedAtEpochMs) {
                                    dateFormat.format(Date(conversation.updatedAtEpochMs))
                                },
                                isSelected = conversation.id == activeConversationId,
                                isWorking = isDrawerVisible && (conversation.id in workingConversationIds),
                                onClick = { onOpenChat(conversation.id) },
                                onTogglePin = {
                                    scope.launch { repo.setConversationPinned(conversation.id, !conversation.pinned) }
                                },
                                onRename = { renameTarget = conversation },
                                onDelete = { deleteTarget = conversation }
                            )
                        }
                    }
                }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = Spacing.sm))

            NavigationDrawerItem(
                icon = { Icon(Icons.Outlined.Settings, contentDescription = null) },
                label = { Text("Settings") },
                selected = false,
                onClick = onOpenSettings,
                modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.xs)
            )
        }
    }

    // ---- Rename dialog ---------------------------------------------------------
    renameTarget?.let { target ->
        var draft by remember(target.id) { mutableStateOf(target.title) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename chat") },
            text = {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(
                    enabled = draft.isNotBlank(),
                    onClick = {
                        renameTarget = null
                        val newTitle = draft.trim()
                        scope.launch { repo.renameConversation(target.id, newTitle) }
                    }
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("Cancel") }
            }
        )
    }

    // ---- Delete confirmation ---------------------------------------------------
    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete chat?") },
            text = {
                Text("\"" + target.title + "\" and all its messages will be removed permanently.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleteTarget = null
                        container.chatTurnRegistry.clear(target.id)
                        scope.launch {
                            repo.deleteConversation(target.id)
                            if (target.id == activeConversationId) {
                                onNewChat()
                            }
                        }
                    }
                ) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("Cancel") }
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DrawerChatItem(
    conversation: Conversation,
    dateLabel: String,
    isSelected: Boolean,
    isWorking: Boolean,
    onClick: () -> Unit,
    onTogglePin: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit
) {
    var showMenu by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = if (isSelected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
        } else {
            MaterialTheme.colorScheme.background
        },
        border = if (isSelected) {
            BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.42f))
        } else {
            null
        },
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.md, vertical = 2.dp)
            .clip(RoundedCornerShape(20.dp))
            .combinedClickable(
                onClick = onClick,
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    showMenu = true
                }
            )
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg, vertical = Spacing.md)
        ) {
            Icon(
                Icons.AutoMirrored.Outlined.Chat,
                contentDescription = null,
                tint = if (isSelected || conversation.pinned) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.size(20.dp)
            )
            Spacer(Modifier.width(Spacing.md))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    conversation.title,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                    ),
                    color = if (isSelected) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    dateLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isSelected) {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.9f)
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
            if (conversation.pinned) {
                Spacer(Modifier.width(Spacing.xs))
                Icon(
                    Icons.Outlined.PushPin,
                    contentDescription = "Pinned",
                    modifier = Modifier.size(14.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
            Box(contentAlignment = Alignment.CenterEnd) {
                if (isWorking) {
                    DrawerChatWorkingAnimation(modifier = Modifier.padding(start = Spacing.xs))
                }
                if (showMenu) {
                    DropdownMenu(
                        expanded = true,
                        onDismissRequest = { showMenu = false },
                    shape = RoundedCornerShape(16.dp),
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    tonalElevation = 4.dp,
                    shadowElevation = 8.dp,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
                ) {
                    DropdownMenuItem(
                        text = { Text(if (conversation.pinned) "Unpin" else "Pin to top") },
                        leadingIcon = {
                            Icon(
                                Icons.Outlined.PushPin,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        onClick = {
                            showMenu = false
                            onTogglePin()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Rename") },
                        leadingIcon = {
                            Icon(
                                Icons.Outlined.DriveFileRenameOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        onClick = {
                            showMenu = false
                            onRename()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                        leadingIcon = {
                            Icon(
                                Icons.Outlined.Delete,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        onClick = {
                            showMenu = false
                            onDelete()
                        }
                    )
                    }
                }
            }
        }
    }
}

@Composable
private fun DrawerChatWorkingAnimation(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "drawerChatWorking")
    val orbitAngle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = androidx.compose.animation.core.LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "drawerWorkingOrbit"
    )
    val corePulse by transition.animateFloat(
        initialValue = 0.4f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 680, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "drawerWorkingPulse"
    )
    val tint = MaterialTheme.colorScheme.primary

    Box(
        modifier = modifier
            .size(22.dp)
            .clip(CircleShape)
            .background(tint.copy(alpha = 0.10f)),
        contentAlignment = Alignment.Center
    ) {
        androidx.compose.foundation.Canvas(modifier = Modifier.size(15.dp)) {
            val stroke = 2.dp.toPx()
            val radius = (size.minDimension - stroke) / 2f
            drawCircle(
                color = tint.copy(alpha = 0.22f),
                radius = radius,
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke)
            )
            drawArc(
                color = tint,
                startAngle = orbitAngle,
                sweepAngle = 120f,
                useCenter = false,
                style = androidx.compose.ui.graphics.drawscope.Stroke(
                    width = stroke,
                    cap = androidx.compose.ui.graphics.StrokeCap.Round
                )
            )
            drawCircle(
                color = tint.copy(alpha = corePulse),
                radius = 2.4.dp.toPx(),
                center = center
            )
        }
    }
}
