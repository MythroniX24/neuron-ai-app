package com.neuron.ai.ui.drawer

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.neuron.ai.core.conversation.Conversation
import com.neuron.ai.di.AppContainer
import com.neuron.ai.ui.components.BrandMark
import com.neuron.ai.ui.components.pressScale
import com.neuron.ai.ui.theme.Spacing
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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
    isDrawerVisibleState: State<Boolean>? = null,
    onOpenChat: (String) -> Unit,
    onNewChat: () -> Unit,
    onOpenSearch: () -> Unit = {},
    onOpenProjects: () -> Unit = {},
    onOpenSettings: () -> Unit,
    onOpenTerminal: () -> Unit = {}
) {
    val conversations by container.conversationRepository.conversations
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val projects by container.projectRepository.projects
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val projectsById = remember(projects) { projects.associateBy { it.id } }
    var activeTasks by remember { mutableStateOf<List<com.neuron.ai.core.task.Task>>(emptyList()) }
    androidx.compose.runtime.LaunchedEffect(container) {
        // Yield briefly on initial composition so the drawer starts ready without stalling Frame 1.
        delay(180L)
        container.taskManager.tasks.collect { activeTasks = it }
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

    // Rename & Delete dialog targets.
    var renameTarget by remember { mutableStateOf<Conversation?>(null) }
    var deleteTarget by remember { mutableStateOf<Conversation?>(null) }

    ModalDrawerSheet(
        drawerContainerColor = MaterialTheme.colorScheme.background,
        drawerTonalElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
        ) {
            // ---- Brand header + top-right compact Search button --------------
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = Spacing.lg, end = Spacing.sm, top = Spacing.md, bottom = Spacing.sm)
            ) {
                BrandMark()
                Spacer(Modifier.size(Spacing.sm))
                Text(
                    text = "Neuron AI",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f)
                )
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
                ) {
                    IconButton(
                        onClick = onOpenSearch,
                        modifier = Modifier.size(38.dp)
                    ) {
                        Icon(
                            Icons.Outlined.Search,
                            contentDescription = "Search chats",
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
            }

            // ---- Projects navigation (replaces old top New Chat slot) -------
            val projectsInteraction = remember { MutableInteractionSource() }
            NavigationDrawerItem(
                icon = { Icon(Icons.Outlined.FolderOpen, contentDescription = null) },
                label = { Text("Projects") },
                badge = if (projects.isNotEmpty()) {
                    {
                        Text(
                            text = projects.size.toString(),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else null,
                selected = false,
                onClick = onOpenProjects,
                interactionSource = projectsInteraction,
                modifier = Modifier
                    .padding(horizontal = Spacing.md)
                    .pressScale(projectsInteraction, pressedScale = 0.98f)
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = Spacing.sm))

            Text(
                text = "Chats",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.xs)
            )

            val (pinnedChats, recentChats) = remember(conversations) {
                conversations.partition { it.pinned }
            }

            LazyColumn(modifier = Modifier.weight(1f)) {
                if (conversations.isEmpty()) {
                    item(key = "empty-chats", contentType = "drawer_empty") {
                        Text(
                            text = "No conversations yet",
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
                            project = conversation.projectId?.let { projectsById[it] },
                            dateLabel = remember(conversation.updatedAtEpochMs) {
                                dateFormat.format(Date(conversation.updatedAtEpochMs))
                            },
                            isSelected = conversation.id == activeConversationId,
                            isWorking = conversation.id in workingConversationIds,
                            isDrawerVisibleState = isDrawerVisibleState,
                            onClick = { onOpenChat(conversation.id) },
                            onTogglePin = {
                                scope.launch { repo.setConversationPinned(conversation.id, !conversation.pinned) }
                            },
                            onRename = { renameTarget = conversation },
                            onDelete = { deleteTarget = conversation },
                            modifier = Modifier.animateItem(
                                fadeInSpec = tween(180),
                                fadeOutSpec = tween(140),
                                placementSpec = spring(dampingRatio = 0.85f, stiffness = 360f)
                            )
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
                    items(
                        items = recentChats,
                        key = { it.id },
                        contentType = { "drawer_chat" }
                    ) { conversation ->
                        DrawerChatItem(
                            conversation = conversation,
                            project = conversation.projectId?.let { projectsById[it] },
                            dateLabel = remember(conversation.updatedAtEpochMs) {
                                dateFormat.format(Date(conversation.updatedAtEpochMs))
                            },
                            isSelected = conversation.id == activeConversationId,
                            isWorking = conversation.id in workingConversationIds,
                            isDrawerVisibleState = isDrawerVisibleState,
                            onClick = { onOpenChat(conversation.id) },
                            onTogglePin = {
                                scope.launch { repo.setConversationPinned(conversation.id, !conversation.pinned) }
                            },
                            onRename = { renameTarget = conversation },
                            onDelete = { deleteTarget = conversation },
                            modifier = Modifier.animateItem(
                                fadeInSpec = tween(180),
                                fadeOutSpec = tween(140),
                                placementSpec = spring(dampingRatio = 0.85f, stiffness = 360f)
                            )
                        )
                    }
                }
            }

            HorizontalDivider(modifier = Modifier.padding(top = Spacing.xs, bottom = Spacing.sm))

            // ---- Bottom row: Icon-only Settings + Blue rounded New Chat box -
            val settingsInteraction = remember { MutableInteractionSource() }
            val newChatInteraction = remember { MutableInteractionSource() }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = Spacing.md, end = Spacing.md, bottom = Spacing.md)
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .pressScale(settingsInteraction, pressedScale = 0.94f)
                        .clickable(
                            interactionSource = settingsInteraction,
                            indication = LocalIndication.current,
                            onClick = onOpenSettings
                        )
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                        Icon(
                            Icons.Outlined.Settings,
                            contentDescription = "Settings",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = Color(0xFF2563EB),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .pressScale(newChatInteraction, pressedScale = 0.97f)
                        .clickable(
                            interactionSource = newChatInteraction,
                            indication = LocalIndication.current,
                            onClick = onNewChat
                        )
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier.fillMaxSize()
                    ) {
                        Icon(
                            Icons.Outlined.Add,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "New chat",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = Color.White
                        )
                    }
                }
            }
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
    project: com.neuron.ai.core.project.Project? = null,
    dateLabel: String,
    isSelected: Boolean,
    isWorking: Boolean,
    isDrawerVisibleState: State<Boolean>? = null,
    onClick: () -> Unit,
    onTogglePin: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showMenu by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val itemBg by animateColorAsState(
        targetValue = if (isSelected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
        } else {
            MaterialTheme.colorScheme.background
        },
        animationSpec = tween(180),
        label = "drawerItemBg"
    )
    val itemBorderColor by animateColorAsState(
        targetValue = if (isSelected) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.42f)
        } else {
            Color.Transparent
        },
        animationSpec = tween(180),
        label = "drawerItemBorder"
    )

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = itemBg,
        border = if (isSelected) BorderStroke(1.dp, itemBorderColor) else null,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.md, vertical = 2.dp)
            .clip(RoundedCornerShape(20.dp))
            .pressScale(interaction, pressedScale = 0.985f)
            .combinedClickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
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
                if (project != null) {
                    Spacer(Modifier.height(2.dp))
                    val projColor = Color(project.colorHex)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Outlined.Folder,
                            contentDescription = null,
                            tint = projColor,
                            modifier = Modifier.size(11.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = project.name,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                            color = projColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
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
                    DrawerChatWorkingAnimation(
                        active = isDrawerVisibleState?.value != false,
                        modifier = Modifier.padding(start = Spacing.xs)
                    )
                }
                if (showMenu) {
                    DropdownMenu(
                        expanded = true,
                        onDismissRequest = { showMenu = false },
                    shape = RoundedCornerShape(16.dp),
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    tonalElevation = 2.dp,
                    shadowElevation = 2.dp,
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
private fun DrawerChatWorkingAnimation(
    active: Boolean = true,
    modifier: Modifier = Modifier
) {
    val tint = MaterialTheme.colorScheme.primary
    Box(
        modifier = modifier
            .size(22.dp)
            .clip(CircleShape)
            .background(tint.copy(alpha = 0.10f))
            .then(DrawerSpinnerElement(tint = tint, active = active))
    )
}

private data class DrawerSpinnerElement(
    val tint: Color,
    val active: Boolean
) : ModifierNodeElement<DrawerSpinnerNode>() {
    override fun create(): DrawerSpinnerNode = DrawerSpinnerNode(tint, active)
    override fun update(node: DrawerSpinnerNode) = node.updateParams(tint, active)
    override fun InspectorInfo.inspectableProperties() {
        name = "drawerChatWorking"
        properties["active"] = active
    }
}

private class DrawerSpinnerNode(
    private var tint: Color,
    private var active: Boolean
) : Modifier.Node(), DrawModifierNode {
    private val orbit = Animatable(0f)
    private var job: Job? = null

    override fun onAttach() {
        if (active) startSpin()
    }

    override fun onDetach() {
        job?.cancel()
        job = null
    }

    fun updateParams(newTint: Color, newActive: Boolean) {
        val colorChanged = tint != newTint
        tint = newTint
        if (active != newActive) {
            active = newActive
            if (isAttached) {
                if (active) startSpin()
                else {
                    job?.cancel()
                    job = null
                }
            }
        }
        if (colorChanged) invalidateDraw()
    }

    private fun startSpin() {
        job?.cancel()
        job = coroutineScope.launch {
            while (true) {
                orbit.snapTo(0f)
                orbit.animateTo(360f, tween(durationMillis = 1200, easing = LinearEasing)) {
                    invalidateDraw()
                }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        val stroke = 2.dp.toPx()
        val pad = 3.5.dp.toPx()
        val radius = ((size.minDimension - pad * 2f - stroke) / 2f).coerceAtLeast(2f)
        drawCircle(
            color = tint.copy(alpha = 0.22f),
            radius = radius,
            style = Stroke(width = stroke)
        )
        drawArc(
            color = tint,
            startAngle = orbit.value,
            sweepAngle = 120f,
            useCenter = false,
            topLeft = androidx.compose.ui.geometry.Offset(center.x - radius, center.y - radius),
            size = androidx.compose.ui.geometry.Size(radius * 2f, radius * 2f),
            style = Stroke(width = stroke, cap = StrokeCap.Round)
        )
        drawCircle(
            color = tint,
            radius = 2.2.dp.toPx(),
            center = center
        )
    }
}
