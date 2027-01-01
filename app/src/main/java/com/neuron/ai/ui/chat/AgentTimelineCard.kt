package com.neuron.ai.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.CalendarToday
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material.icons.outlined.ManageSearch
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.NoteAdd
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Router
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.TableChart
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.ViewInAr
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.neuron.ai.core.agent.AgentTimelinePlanner
import com.neuron.ai.core.agent.TimelinePhaseSegment
import com.neuron.ai.core.conversation.AgentStepRecord
import com.neuron.ai.core.settings.ReplySpacingProfile
import com.neuron.ai.ui.components.neuronPulse
import com.neuron.ai.ui.markdown.MarkdownText
import com.neuron.ai.ui.theme.Spacing
import kotlin.math.max
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Collapsible "Worked for …" header shown above one agent turn. Tapping it
 * hides/shows the Thought + tool rows; the final answer text stays visible.
 */
@Composable
fun AgentTurnHeader(
    elapsedMs: Long,
    expanded: Boolean,
    isLive: Boolean,
    onToggle: () -> Unit
) {
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 0f else -180f,
        animationSpec = tween(200, easing = FastOutSlowInEasing),
        label = "runHeaderChevron"
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (isLive) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .background(MaterialTheme.colorScheme.primary, CircleShape)
                    .neuronPulse(enabled = true)
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = if (isLive) {
                "Working for ${formatRunDuration(elapsedMs)}"
            } else {
                "Worked for ${formatRunDuration(elapsedMs)}"
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        Icon(
            imageVector = Icons.Outlined.KeyboardArrowDown,
            contentDescription = if (expanded) "Collapse work" else "Expand work",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .size(18.dp)
                .graphicsLayer { rotationZ = rotation }
        )
    }
}

/** "56m 39s" / "1h 2m 3s" — compact duration label. */
fun formatRunDuration(elapsedMs: Long): String {
    val totalSeconds = (elapsedMs / 1_000L).coerceAtLeast(0L)
    val hours = totalSeconds / 3_600L
    val minutes = (totalSeconds % 3_600L) / 60L
    val seconds = totalSeconds % 60L
    return when {
        hours > 0 -> "${hours}h ${minutes}m ${seconds}s"
        minutes > 0 -> "${minutes}m ${seconds}s"
        else -> "${seconds}s"
    }
}

/** "5.7s" / "1m 12s" — fractional-second label matching "Thought for 5.7s". */
fun formatThoughtDuration(elapsedMs: Long): String {
    val clamped = elapsedMs.coerceAtLeast(0L)
    if (clamped < 60_000L) {
        val tenths = ((clamped + 50L) / 100L).coerceAtLeast(1L)
        return "${tenths / 10}.${tenths % 10}s"
    }
    return formatRunDuration(clamped)
}

/** Total span of a persisted turn, falling back to stored generation time. */
fun runDurationMs(
    steps: List<AgentStepRecord>,
    fallbackMs: Long? = null
): Long {
    val starts = steps.mapNotNull { it.startedAtEpochMs.takeIf { time -> time > 0L } }
    val ends = steps.mapNotNull { it.finishedAtEpochMs }
    val span = if (starts.isNotEmpty() && ends.isNotEmpty()) {
        (ends.maxOrNull() ?: 0L) - (starts.minOrNull() ?: 0L)
    } else {
        0L
    }
    return max(fallbackMs ?: 0L, span.coerceAtLeast(0L))
}

/**
 * Borderless agent timeline (Thinking cards + grouped tool calls).
 * Every row expands downward with clean, human-readable details (diffs for edits,
 * file paths for reads, structured summaries for GitHub/search — never raw JSON).
 */
@Composable
fun AgentTimelineCard(
    steps: List<AgentStepRecord>,
    modifier: Modifier = Modifier,
    replySpacing: ReplySpacingProfile = ReplySpacingProfile(),
    fullResultResolver: (String) -> String? = { null }
) {
    val phaseSegments = remember(steps) { AgentTimelinePlanner.buildPhases(steps) }
    if (phaseSegments.isEmpty()) return

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        phaseSegments.forEachIndexed { idx, segment ->
            val segmentKey = when (segment) {
                is TimelinePhaseSegment.FlatWork -> "flat"
                is TimelinePhaseSegment.PhaseRoot -> segment.phaseId
                is TimelinePhaseSegment.InterleavedReply -> "reply_${segment.stepId}_$idx"
            }
            key(segmentKey) {
                when (segment) {
                    is TimelinePhaseSegment.FlatWork -> {
                        val entries = remember(segment.steps) { buildAgentRunEntries(segment.steps) }
                        AgentRunEntriesColumn(entries = entries, fullResultResolver = fullResultResolver)
                    }
                    is TimelinePhaseSegment.PhaseRoot -> {
                        AgentPhaseRootBlock(
                            phase = segment,
                            fullResultResolver = fullResultResolver
                        )
                    }
                    is TimelinePhaseSegment.InterleavedReply -> {
                        MarkdownText(
                            markdown = segment.text,
                            spacing = replySpacing,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = Spacing.xs)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AgentRunEntriesColumn(
    entries: List<AgentRunEntry>,
    fullResultResolver: (String) -> String?
) {
    if (entries.isEmpty()) return
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        entries.forEachIndexed { idx, entry ->
            val entryKey = when (entry) {
                is AgentRunEntry.Thought -> entry.stepId
                is AgentRunEntry.Tools -> entry.group.calls.firstOrNull()?.step?.stepId ?: "tools_$idx"
            }
            key(entryKey) {
                when (entry) {
                    is AgentRunEntry.Thought -> AgentThoughtBlock(
                        entry = entry
                    )
                    is AgentRunEntry.Tools -> AgentToolGroupBlock(
                        group = entry.group,
                        fullResultResolver = fullResultResolver
                    )
                }
            }
        }
    }
}

@Composable
private fun AgentPhaseRootBlock(
    phase: TimelinePhaseSegment.PhaseRoot,
    fullResultResolver: (String) -> String?
) {
    var expanded by remember(phase.phaseId) { mutableStateOf(true) }
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 0f else -180f,
        animationSpec = tween(200, easing = FastOutSlowInEasing),
        label = "phaseRootChevron"
    )
    val childEntries = remember(phase.steps) { buildAgentRunEntries(phase.steps) }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(vertical = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Outlined.AccountTree,
                contentDescription = null,
                tint = when {
                    phase.hasFailed -> MaterialTheme.colorScheme.error
                    phase.isRunning -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.size(17.dp)
            )
            Spacer(Modifier.width(Spacing.sm))
            Text(
                text = phase.summaryLabel,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = if (phase.hasFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Icon(
                imageVector = Icons.Outlined.KeyboardArrowDown,
                contentDescription = if (expanded) "Collapse phase" else "Expand phase",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .size(16.dp)
                    .graphicsLayer { rotationZ = rotation }
            )
        }
        AnimatedVisibility(
            visible = expanded && childEntries.isNotEmpty(),
            enter = expandVertically(tween(210, easing = FastOutSlowInEasing)) + fadeIn(tween(160)),
            exit = shrinkVertically(tween(180, easing = FastOutSlowInEasing)) + fadeOut(tween(120))
        ) {
            val threadLineColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .drawBehind {
                        val lineWidth = 2.dp.toPx()
                        val topPad = 4.dp.toPx()
                        val bottomPad = 4.dp.toPx()
                        val h = (size.height - topPad - bottomPad).coerceAtLeast(0f)
                        if (h > 0f) {
                            drawRoundRect(
                                color = threadLineColor,
                                topLeft = Offset(7.dp.toPx(), topPad),
                                size = Size(lineWidth, h),
                                cornerRadius = CornerRadius(1.dp.toPx(), 1.dp.toPx())
                            )
                        }
                    }
                    .padding(bottom = Spacing.xs)
            ) {
                Spacer(
                    modifier = Modifier
                        .padding(start = 7.dp)
                        .width(2.dp)
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    AgentRunEntriesColumn(
                        entries = childEntries,
                        fullResultResolver = fullResultResolver
                    )
                }
            }
        }
    }
}

@Composable
private fun AgentThoughtBlock(
    entry: AgentRunEntry.Thought
) {
    var expanded by rememberSaveable(entry.stepId) {
        mutableStateOf(entry.isActive && entry.isNarration)
    }
    var userExpanded by rememberSaveable("${entry.stepId}:uExp") { mutableStateOf(false) }
    var userCollapsed by rememberSaveable("${entry.stepId}:uCol") { mutableStateOf(false) }

    LaunchedEffect(entry.stepId, entry.isActive, entry.isNarration) {
        if (entry.isActive) {
            if (entry.isNarration && !userCollapsed) {
                expanded = true
            }
        } else {
            // Auto-collapse completed / superseded thinking blocks unless manually opened by the user
            if (!userExpanded && expanded) {
                expanded = false
            }
        }
    }
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 0f else -180f,
        animationSpec = tween(180, easing = FastOutSlowInEasing),
        label = "thoughtChevron"
    )

    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    val next = !expanded
                    expanded = next
                    if (next) {
                        userExpanded = true
                        userCollapsed = false
                    } else {
                        userExpanded = false
                        userCollapsed = true
                    }
                }
                .padding(vertical = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Outlined.Psychology,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(Spacing.sm))
            Text(
                text = entry.title,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            if (entry.durationLabel != null) {
                Text(
                    text = entry.durationLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = 6.dp)
                )
            }
            Icon(
                imageVector = Icons.Outlined.KeyboardArrowDown,
                contentDescription = if (expanded) "Collapse thought" else "Expand thought",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .size(16.dp)
                    .graphicsLayer { rotationZ = rotation }
            )
        }
        AnimatedVisibility(
            visible = expanded && entry.text.isNotBlank(),
            enter = expandVertically(tween(190)) + fadeIn(tween(160)),
            exit = shrinkVertically(tween(160)) + fadeOut(tween(120))
        ) {
            val scrollState = rememberScrollState()
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 26.dp, bottom = Spacing.sm)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp)
                        .verticalScroll(scrollState)
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = entry.text,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun AgentToolGroupBlock(
    group: AgentToolGroup,
    fullResultResolver: (String) -> String?
) {
    var expanded by remember(group.key) { mutableStateOf(false) }
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 0f else -180f,
        animationSpec = tween(180, easing = FastOutSlowInEasing),
        label = "toolChevron"
    )
    val count = group.calls.size
    val anyRunning = group.calls.any { it.step.status == AgentStepRecord.STATUS_RUNNING }
    val header = if (count > 1) {
        val label = if (anyRunning) group.kind.runningGroupLabel else group.kind.groupLabel
        "$label · $count calls"
    } else {
        group.calls.firstOrNull()?.title ?: group.kind.singleLabel
    }
    val path = group.calls.firstOrNull()?.path
    val failed = group.calls.any { it.step.status == AgentStepRecord.STATUS_FAILED }

    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(vertical = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = group.kind.icon,
                contentDescription = null,
                tint = if (failed) MaterialTheme.colorScheme.error else group.kind.tint,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(Spacing.sm))
            Text(
                text = header,
                style = MaterialTheme.typography.bodyMedium,
                color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (count == 1 && !path.isNullOrBlank()) {
                Spacer(Modifier.width(Spacing.sm))
                Text(
                    text = path,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            } else {
                Spacer(Modifier.weight(1f))
            }
            Icon(
                imageVector = Icons.Outlined.KeyboardArrowDown,
                contentDescription = if (expanded) "Collapse tool call" else "Expand tool call",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .size(16.dp)
                    .graphicsLayer { rotationZ = rotation }
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(tween(200)) + fadeIn(tween(160)),
            exit = shrinkVertically(tween(160)) + fadeOut(tween(120))
        ) {
            Column(
                modifier = Modifier.padding(start = 26.dp, bottom = Spacing.sm),
                verticalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                group.calls.forEach { call ->
                    key(call.step.stepId) {
                        AgentToolCallDetail(
                            kind = group.kind,
                            call = call,
                            fullResultResolver = fullResultResolver
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AgentToolCallDetail(
    kind: AgentToolKind,
    call: AgentToolCall,
    fullResultResolver: (String) -> String?
) {
    val argsObj = remember(call.step.toolArgsJson) { parseJsonObjOrNull(call.step.toolArgsJson) }
    val rawOutput = fullResultResolver(call.step.stepId) ?: call.step.detail
    val isFailed = call.step.status == AgentStepRecord.STATUS_FAILED

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        border = BorderStroke(
            width = 0.8.dp,
            color = if (isFailed) {
                MaterialTheme.colorScheme.error.copy(alpha = 0.4f)
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
            }
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        val detailScroll = rememberScrollState()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 280.dp)
                .verticalScroll(detailScroll)
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            when (kind) {
                AgentToolKind.CREATE,
                AgentToolKind.EDIT -> renderEditDetail(call, argsObj, rawOutput)
                AgentToolKind.READ, AgentToolKind.LIST, AgentToolKind.FIND -> renderFileReadOrListDetail(call, argsObj, rawOutput)
                AgentToolKind.GITHUB -> renderGitHubDetail(call, argsObj, rawOutput)
                AgentToolKind.SKILL -> renderSkillDetail(call, argsObj, rawOutput)
                AgentToolKind.MEMORY,
                AgentToolKind.CONTEXT_COMPACTION,
                AgentToolKind.CONVERSATION_SEARCH,
                AgentToolKind.HISTORICAL_RETRIEVAL,
                AgentToolKind.CONTEXT_RECONSTRUCTION -> renderMemoryDetail(call, argsObj, rawOutput)
                AgentToolKind.MCP -> renderMcpDetail(call, argsObj, rawOutput)
                AgentToolKind.SCHEDULE -> renderScheduleDetail(call, argsObj, rawOutput)
                AgentToolKind.KNOWLEDGE -> renderKnowledgeDetail(call, argsObj, rawOutput)
                AgentToolKind.DEVICE -> renderDeviceDetail(call, argsObj, rawOutput)
                AgentToolKind.TOOL_SEARCH -> renderToolSearchDetail(call, argsObj, rawOutput)
                AgentToolKind.STUDIO_3D,
                AgentToolKind.STUDIO_3D_PRESENT -> renderStudio3DDetail(call, argsObj, rawOutput)
                AgentToolKind.PRESENT -> renderPresentDetail(call, argsObj, rawOutput)
                else -> renderGenericToolDetail(call, argsObj, rawOutput)
            }
        }
    }
}

@Composable
private fun renderEditDetail(
    call: AgentToolCall,
    argsObj: JsonObject?,
    rawOutput: String?
) {
    val filePath = argsObj?.str("path")
        ?: argsObj?.str("from")
        ?: call.path
        ?: call.step.actionDetail
    val newName = argsObj?.str("newName")
    val toDir = argsObj?.str("toDir")

    if (!filePath.isNullOrBlank()) {
        val label = when {
            !newName.isNullOrBlank() -> "Renamed: $filePath → $newName"
            !toDir.isNullOrBlank() -> "Moved: $filePath → $toDir/"
            else -> "File: $filePath"
        }
        ToolHeaderBadge(label)
    }

    val removedText = argsObj?.str("oldText")
        ?: argsObj?.str("expectedText")
        ?: argsObj?.str("old_text")
        ?: argsObj?.str("target")
    val addedText = argsObj?.str("newText")
        ?: argsObj?.str("replacement")
        ?: argsObj?.str("new_text")
        ?: argsObj?.str("content")

    if (!removedText.isNullOrBlank()) {
        DiffBlock(
            title = "Removed",
            code = removedText,
            isAddition = false
        )
    }

    if (!addedText.isNullOrBlank()) {
        DiffBlock(
            title = if (removedText.isNullOrBlank()) "Written Content" else "Added",
            code = addedText,
            isAddition = true
        )
    }

    if (!rawOutput.isNullOrBlank() && rawOutput != filePath) {
        Text(
            text = rawOutput.take(24_000),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun renderFileReadOrListDetail(
    call: AgentToolCall,
    argsObj: JsonObject?,
    rawOutput: String?
) {
    val targetPath = argsObj?.str("path")
        ?: argsObj?.str("url")
        ?: argsObj?.str("query")
        ?: call.path
        ?: call.step.actionDetail
    val startLine = argsObj?.str("startLine")
    val endLine = argsObj?.str("endLine")
    val rangeSuffix = if (!startLine.isNullOrBlank() || !endLine.isNullOrBlank()) {
        " (Lines ${startLine ?: "1"}–${endLine ?: "end"})"
    } else ""

    if (!targetPath.isNullOrBlank()) {
        ToolHeaderBadge("Target: $targetPath$rangeSuffix")
    }

    if (!rawOutput.isNullOrBlank()) {
        val cleanOut = remember(rawOutput) { formatPossibleJsonForHuman(rawOutput) }
        Text(
            text = cleanOut.take(24_000),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    MaterialTheme.colorScheme.surface.copy(alpha = 0.65f),
                    RoundedCornerShape(8.dp)
                )
                .padding(8.dp)
        )
    }
}

@Composable
private fun renderGitHubDetail(
    call: AgentToolCall,
    argsObj: JsonObject?,
    rawOutput: String?
) {
    val actionTitle = call.title
    val owner = argsObj?.str("owner")
    val repo = argsObj?.str("repo")
    val repoLabel = if (!owner.isNullOrBlank() && !repo.isNullOrBlank()) "$owner/$repo" else repo ?: owner
    val query = argsObj?.str("query")
    val path = argsObj?.str("path")
    val branch = argsObj?.str("branch") ?: argsObj?.str("ref")
    val title = argsObj?.str("title")
    val issueNum = argsObj?.str("issueNumber") ?: argsObj?.str("pullNumber") ?: argsObj?.str("number")
    val stateFilter = argsObj?.str("state")

    val summaryLines = buildList {
        add("Action" to actionTitle)
        if (!repoLabel.isNullOrBlank()) add("Repository" to repoLabel)
        if (!query.isNullOrBlank()) add("Search Query" to query)
        if (!path.isNullOrBlank()) add("File Path" to path)
        if (!branch.isNullOrBlank()) add("Branch" to branch)
        if (!issueNum.isNullOrBlank()) add("Number" to "#$issueNum")
        if (!title.isNullOrBlank()) add("Title" to title)
        if (!stateFilter.isNullOrBlank()) add("State" to stateFilter)
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        summaryLines.forEach { (k, v) ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "$k:",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = v,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }

    if (!rawOutput.isNullOrBlank()) {
        val formatted = remember(rawOutput) { formatPossibleJsonForHuman(rawOutput) }
        Text(
            text = formatted.take(24_000),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    MaterialTheme.colorScheme.surface.copy(alpha = 0.65f),
                    RoundedCornerShape(8.dp)
                )
                .padding(8.dp)
        )
    }
}

@Composable
private fun renderSkillDetail(
    call: AgentToolCall,
    argsObj: JsonObject?,
    rawOutput: String?
) {
    val skillName = argsObj?.str("skill")
        ?: argsObj?.str("name")
        ?: argsObj?.str("id")
        ?: call.path
        ?: call.step.actionDetail
    val description = argsObj?.str("description")

    if (!skillName.isNullOrBlank()) {
        ToolHeaderBadge("Skill: $skillName")
    }
    if (!description.isNullOrBlank()) {
        Text(
            text = description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
    if (!rawOutput.isNullOrBlank()) {
        Text(
            text = rawOutput.take(24_000),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    MaterialTheme.colorScheme.surface.copy(alpha = 0.65f),
                    RoundedCornerShape(8.dp)
                )
                .padding(8.dp)
        )
    }
}

@Composable
private fun renderMemoryDetail(
    call: AgentToolCall,
    argsObj: JsonObject?,
    rawOutput: String?
) {
    val key = argsObj?.str("key")
    val value = argsObj?.str("value")
    val type = argsObj?.str("type")
    val categoryLabel = when (type?.uppercase()) {
        "USER_PREFERENCE" -> "Personal"
        "PROJECT" -> "Project"
        else -> type
    }

    if (!key.isNullOrBlank() || !categoryLabel.isNullOrBlank()) {
        val header = listOfNotNull(categoryLabel, key).joinToString(" · ")
        ToolHeaderBadge(header)
    }

    if (!value.isNullOrBlank()) {
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    MaterialTheme.colorScheme.surface.copy(alpha = 0.65f),
                    RoundedCornerShape(8.dp)
                )
                .padding(8.dp)
        )
    } else if (!rawOutput.isNullOrBlank()) {
        Text(
            text = rawOutput.take(4_000),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    MaterialTheme.colorScheme.surface.copy(alpha = 0.65f),
                    RoundedCornerShape(8.dp)
                )
                .padding(8.dp)
        )
    } else if (!call.step.actionDetail.isNullOrBlank()) {
        ToolHeaderBadge(call.step.actionDetail)
    }
}

@Composable
private fun renderMcpDetail(
    call: AgentToolCall,
    argsObj: JsonObject?,
    rawOutput: String?
) {
    val toolId = call.step.toolId.orEmpty()
    val serverName = argsObj?.str("name")
        ?: argsObj?.str("server")
        ?: if (toolId.count { it == '.' } >= 2) {
            toolId.removePrefix("mcp.").substringBefore('.')
        } else null
    val mcpToolName = argsObj?.str("tool")
        ?: if (toolId.count { it == '.' } >= 2) {
            toolId.substringAfterLast('.')
        } else null
    val transport = argsObj?.str("transport")
    val endpoint = argsObj?.str("url") ?: argsObj?.str("command")

    val badges = buildList {
        if (!serverName.isNullOrBlank()) add("Server: $serverName")
        if (!mcpToolName.isNullOrBlank()) add("Tool: $mcpToolName")
        if (!transport.isNullOrBlank()) {
            add(if (transport.equals("STDIO", true)) "Local Shell" else "HTTP / SSE")
        }
    }
    if (badges.isNotEmpty()) {
        ToolHeaderBadge(badges.joinToString(" · "))
    }
    if (!endpoint.isNullOrBlank()) {
        Text(
            text = "Endpoint: ${endpoint.substringBefore('?')}",
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
            color = MaterialTheme.colorScheme.onSurface
        )
    }

    val nestedArgs = (argsObj?.get("arguments") as? JsonObject) ?: argsObj
    val paramRows = remember(nestedArgs) {
        val skip = setOf("name", "server", "tool", "transport", "url", "command", "arguments")
        val sensitive = listOf("token", "key", "secret", "auth", "password", "cookie", "headers")
        nestedArgs?.entries?.take(8)?.mapNotNull { (k, v) ->
            if (k in skip) return@mapNotNull null
            val label = k.replace('_', ' ').replaceFirstChar { it.uppercaseChar() }
            val valueText = if (sensitive.any { k.contains(it, ignoreCase = true) }) {
                "Configured (redacted)"
            } else {
                when (v) {
                    is JsonPrimitive -> v.content
                    else -> formatPossibleJsonForHuman(v.toString())
                }
            }.trim()
            if (valueText.isBlank()) null else label to valueText.take(220)
        }.orEmpty()
    }
    if (paramRows.isNotEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            paramRows.forEach { (label, value) ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "$label:",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = value,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }

    if (!rawOutput.isNullOrBlank()) {
        val readable = remember(rawOutput) { formatPossibleJsonForHuman(rawOutput) }
        Text(
            text = readable.take(16_000),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    MaterialTheme.colorScheme.surface.copy(alpha = 0.65f),
                    RoundedCornerShape(8.dp)
                )
                .padding(8.dp)
        )
    }
}

@Composable
private fun renderScheduleDetail(
    call: AgentToolCall,
    argsObj: JsonObject?,
    rawOutput: String?
) {
    val taskTitle = argsObj?.str("title")
        ?: argsObj?.str("task")
        ?: call.step.actionDetail?.substringBefore(" · ")
    val mins = argsObj?.get("intervalMinutes")?.let { (it as? JsonPrimitive)?.content }
        ?: argsObj?.get("delayMinutes")?.let { (it as? JsonPrimitive)?.content }
    val kind = argsObj?.str("kind")?.lowercase()
    val cadence = when {
        mins != null && kind == "once" -> "Once in ${mins}m"
        mins != null -> "Every ${mins}m"
        else -> null
    }
    val workerPrompt = argsObj?.str("prompt")

    val header = listOfNotNull(taskTitle, cadence).joinToString(" · ")
    if (header.isNotBlank()) {
        ToolHeaderBadge(header)
    }
    if (!workerPrompt.isNullOrBlank()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    MaterialTheme.colorScheme.surface.copy(alpha = 0.65f),
                    RoundedCornerShape(8.dp)
                )
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = "Worker Task",
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = workerPrompt,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
    if (!rawOutput.isNullOrBlank()) {
        val readable = remember(rawOutput) { formatPossibleJsonForHuman(rawOutput) }
        Text(
            text = readable.take(12_000),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun renderKnowledgeDetail(
    call: AgentToolCall,
    argsObj: JsonObject?,
    rawOutput: String?
) {
    val query = argsObj?.str("query")
    val scope = argsObj?.str("scope")
    val docTitle = argsObj?.str("title")
        ?: argsObj?.str("document")
        ?: argsObj?.str("path")?.substringAfterLast('/')
    val header = when {
        !query.isNullOrBlank() && !scope.isNullOrBlank() -> "Query: \"$query\" ($scope)"
        !query.isNullOrBlank() -> "Query: \"$query\""
        !docTitle.isNullOrBlank() -> "Document: $docTitle"
        else -> call.step.actionDetail
    }
    if (!header.isNullOrBlank()) {
        ToolHeaderBadge(header)
    }
    if (!rawOutput.isNullOrBlank()) {
        val readable = remember(rawOutput) { formatPossibleJsonForHuman(rawOutput) }
        Text(
            text = readable.take(16_000),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    MaterialTheme.colorScheme.surface.copy(alpha = 0.65f),
                    RoundedCornerShape(8.dp)
                )
                .padding(8.dp)
        )
    }
}

@Composable
private fun renderDeviceDetail(
    call: AgentToolCall,
    argsObj: JsonObject?,
    rawOutput: String?
) {
    val detail = call.step.actionDetail
    val targetApp = argsObj?.str("app")
    val message = argsObj?.str("message")
    val header = when {
        !targetApp.isNullOrBlank() -> "App: $targetApp"
        !detail.isNullOrBlank() -> detail
        !message.isNullOrBlank() -> message
        else -> null
    }
    if (!header.isNullOrBlank()) {
        ToolHeaderBadge(header)
    }
    if (!rawOutput.isNullOrBlank()) {
        val readable = remember(rawOutput) { formatPossibleJsonForHuman(rawOutput) }
        Text(
            text = readable.take(12_000),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    MaterialTheme.colorScheme.surface.copy(alpha = 0.65f),
                    RoundedCornerShape(8.dp)
                )
                .padding(8.dp)
        )
    }
}

@Composable
private fun renderToolSearchDetail(
    call: AgentToolCall,
    argsObj: JsonObject?,
    rawOutput: String?
) {
    val query = argsObj?.str("query")
    val category = argsObj?.str("category")
    val header = when {
        !query.isNullOrBlank() && !category.isNullOrBlank() -> "Query: \"$query\" · $category"
        !query.isNullOrBlank() -> "Query: \"$query\""
        !category.isNullOrBlank() -> "Category: $category"
        else -> call.step.actionDetail
    }
    if (!header.isNullOrBlank()) {
        ToolHeaderBadge(header)
    }
    val cleanedOutput = remember(rawOutput) {
        rawOutput?.let { com.neuron.ai.core.agent.ToolDiscoveryEngine.stripInternalMarkersForUi(it) }.orEmpty()
    }
    if (cleanedOutput.isNotBlank()) {
        val toolLines = remember(cleanedOutput) {
            cleanedOutput.lineSequence()
                .map { it.trim() }
                .filter { it.startsWith("• ") }
                .map { it.removePrefix("• ").trim() }
                .toList()
        }
        if (toolLines.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                toolLines.forEach { entry ->
                    val toolIdPart = entry.substringBefore(" [").substringBefore(" —").trim()
                    val descPart = entry.substringAfter("— ", "").substringBefore(" (params:").trim()
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = toolIdPart,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = Color(0xFF0EA5E9)
                            )
                            if (descPart.isNotBlank()) {
                                Text(
                                    text = descPart,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        } else {
            Text(
                text = cleanedOutput.take(4_000),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        MaterialTheme.colorScheme.surface.copy(alpha = 0.65f),
                        RoundedCornerShape(8.dp)
                    )
                    .padding(8.dp)
            )
        }
    }
}

@Composable
private fun renderStudio3DDetail(
    call: AgentToolCall,
    argsObj: JsonObject?,
    rawOutput: String?
) {
    val scene = argsObj?.str("sceneName")
        ?: argsObj?.str("title")
        ?: argsObj?.str("fileName")
        ?: argsObj?.str("assetIdOrPath")?.substringAfterLast('/')
        ?: argsObj?.str("path")?.substringAfterLast('/')
    val stage = argsObj?.str("stage")
    val style = argsObj?.str("style")
    val engineName = argsObj?.str("engine")
    val hdri = argsObj?.str("hdriPreset")

    val summaryLines = buildList {
        add("Action" to call.title)
        if (!scene.isNullOrBlank()) add("Target" to scene)
        if (!stage.isNullOrBlank()) {
            val modeTxt = listOfNotNull(stage, engineName ?: style).joinToString(" · ")
            add("Stage" to modeTxt)
        }
        if (!hdri.isNullOrBlank()) add("HDRI" to hdri)
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        summaryLines.forEach { (k, v) ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "$k:",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = v,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }

    if (!rawOutput.isNullOrBlank()) {
        val cleaned = remember(rawOutput) {
            com.neuron.ai.core.studio3d.Studio3DMarkers.stripInternalMarkers(rawOutput)
        }
        if (cleaned.isNotBlank()) {
            Text(
                text = cleaned.take(6_000),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        MaterialTheme.colorScheme.surface.copy(alpha = 0.65f),
                        RoundedCornerShape(8.dp)
                    )
                    .padding(8.dp)
            )
        }
    }
}

@Composable
private fun renderPresentDetail(
    call: AgentToolCall,
    argsObj: JsonObject?,
    rawOutput: String?
) {
    val path = argsObj?.str("path") ?: call.path
    val title = argsObj?.str("title") ?: argsObj?.str("name")
    val kind = argsObj?.str("kind")
    val placement = argsObj?.str("placement")
    val badge = listOfNotNull(
        title?.takeIf { it.isNotBlank() },
        kind?.takeIf { it.isNotBlank() }?.uppercase(),
        placement?.takeIf { it.isNotBlank() }?.let { "placement: $it" }
    ).joinToString(" · ")
    if (badge.isNotBlank()) {
        ToolHeaderBadge(badge)
    }
    if (!path.isNullOrBlank()) {
        ToolHeaderBadge("Path: $path")
    }
    if (!rawOutput.isNullOrBlank()) {
        val cleaned = remember(rawOutput) {
            rawOutput.substringBefore(com.neuron.ai.data.tool.PresentTool.MARKER_PREFIX).trim()
        }
        if (cleaned.isNotBlank()) {
            Text(
                text = cleaned.take(4_000),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        MaterialTheme.colorScheme.surface.copy(alpha = 0.65f),
                        RoundedCornerShape(8.dp)
                    )
                    .padding(8.dp)
            )
        }
    }
}

@Composable
private fun renderGenericToolDetail(
    call: AgentToolCall,
    argsObj: JsonObject?,
    rawOutput: String?
) {
    val detailPairs = remember(argsObj) {
        argsObj?.entries?.take(6)?.mapNotNull { (k, v) ->
            val txt = (v as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            k.replaceFirstChar { it.uppercaseChar() } to txt.take(240)
        }.orEmpty()
    }

    if (detailPairs.isNotEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            detailPairs.forEach { (k, v) ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "$k:",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = v,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    } else {
        val fallbackDetail = call.step.actionDetail ?: call.path
        if (!fallbackDetail.isNullOrBlank()) {
            ToolHeaderBadge(fallbackDetail)
        }
    }

    if (!rawOutput.isNullOrBlank()) {
        val formatted = remember(rawOutput) { formatPossibleJsonForHuman(rawOutput) }
        Text(
            text = formatted.take(24_000),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    MaterialTheme.colorScheme.surface.copy(alpha = 0.65f),
                    RoundedCornerShape(8.dp)
                )
                .padding(8.dp)
        )
    }
}

@Composable
private fun ToolHeaderBadge(text: String) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.primary,
            fontFamily = FontFamily.Monospace,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun DiffBlock(
    title: String,
    code: String,
    isAddition: Boolean
) {
    val bgColor = if (isAddition) {
        Color(0xFF10B981).copy(alpha = 0.12f)
    } else {
        Color(0xFFEF4444).copy(alpha = 0.12f)
    }
    val accentColor = if (isAddition) Color(0xFF10B981) else Color(0xFFEF4444)
    val prefix = if (isAddition) "+ " else "- "
    val formattedLines = remember(code, prefix) {
        val lines = code.lines()
        lines.take(250).joinToString("\n") { "$prefix$it" } +
            if (lines.size > 250) "\n… (${lines.size - 250} more lines)" else ""
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(bgColor, RoundedCornerShape(8.dp))
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
            color = accentColor
        )
        Text(
            text = formattedLines,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            fontFamily = FontFamily.Monospace
        )
    }
}

private val timelineJson = Json { ignoreUnknownKeys = true }

private fun parseJsonObjOrNull(raw: String?): JsonObject? {
    if (raw.isNullOrBlank()) return null
    val trimmed = raw.trim()
    if (!trimmed.startsWith("{")) return null
    return runCatching { timelineJson.parseToJsonElement(trimmed) as? JsonObject }.getOrNull()
}

private fun JsonObject.str(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

/**
 * Turns raw JSON API outputs (like GitHub tool responses) into clean, readable
 * bullet/key-value summaries instead of dumping raw braces and quotes.
 */
private fun formatPossibleJsonForHuman(raw: String): String {
    val trimmed = raw.trim()
    if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) return raw
    val element = runCatching { timelineJson.parseToJsonElement(trimmed) }.getOrNull() ?: return raw
    val sb = StringBuilder()
    renderJsonHuman(element, sb, depth = 0)
    return sb.toString().trim().ifEmpty { raw }
}

private fun renderJsonHuman(element: JsonElement, out: StringBuilder, depth: Int) {
    if (depth > 3) return
    val indent = "  ".repeat(depth)
    when (element) {
        is JsonPrimitive -> out.append(element.contentOrNull ?: element.toString())
        is JsonObject -> {
            val priorityKeys = listOf("full_name", "name", "title", "number", "state", "description", "path", "html_url", "message", "login")
            val ordered = element.entries.sortedBy { (k, _) ->
                val idx = priorityKeys.indexOf(k)
                if (idx >= 0) idx else 100
            }
            for ((k, v) in ordered.take(15)) {
                if (v is JsonPrimitive) {
                    val value = v.contentOrNull
                    if (!value.isNullOrBlank()) {
                        out.append("$indent• $k: $value\n")
                    }
                } else if (v is JsonArray && v.isNotEmpty()) {
                    out.append("$indent• $k (${v.size} items):\n")
                    v.take(6).forEach { child ->
                        renderJsonHuman(child, out, depth + 1)
                    }
                } else if (v is JsonObject) {
                    val label = v.str("login") ?: v.str("name") ?: v.str("full_name")
                    if (label != null) {
                        out.append("$indent• $k: $label\n")
                    }
                }
            }
        }
        is JsonArray -> {
            element.take(8).forEachIndexed { idx, item ->
                if (item is JsonObject) {
                    val title = item.str("full_name") ?: item.str("title") ?: item.str("name") ?: item.str("path") ?: "Item ${idx + 1}"
                    val sub = item.str("description") ?: item.str("state") ?: item.str("html_url") ?: ""
                    out.append("$indent• $title${if (sub.isNotBlank()) " — $sub" else ""}\n")
                } else {
                    out.append("$indent• ")
                    renderJsonHuman(item, out, depth + 1)
                    out.append("\n")
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Pure mapping: persisted/live steps → renderable Thinking and tool groups
// ---------------------------------------------------------------------------

internal sealed interface AgentRunEntry {
    data class Thought(
        val stepId: String,
        val title: String,
        val text: String,
        val isNarration: Boolean,
        val durationLabel: String? = null,
        val isActive: Boolean = false
    ) : AgentRunEntry

    data class Tools(val group: AgentToolGroup) : AgentRunEntry
}

internal data class AgentToolGroup(
    val key: String,
    val kind: AgentToolKind,
    val calls: List<AgentToolCall>
)

internal data class AgentToolCall(
    val step: AgentStepRecord,
    val title: String,
    val path: String?
)

internal enum class AgentToolKind(
    val groupLabel: String,
    val runningGroupLabel: String,
    val singleLabel: String,
    val icon: ImageVector,
    val tint: Color
) {
    SEARCH("Searched", "Searching", "Searched", Icons.Outlined.Search, Color(0xFFE6B450)),
    READ("Read", "Reading", "Read file", Icons.Outlined.Description, Color(0xFF7BC47F)),
    LIST("Listed", "Listing", "Listed folder", Icons.Outlined.FolderOpen, Color(0xFF7BC47F)),
    FIND("Found files", "Finding files", "Found files", Icons.Outlined.Search, Color(0xFFE6B450)),
    TOOL_SEARCH("Found tools", "Finding tools", "Found tools", Icons.Outlined.ManageSearch, Color(0xFF0EA5E9)),
    CREATE("Created", "Creating", "Created file", Icons.Outlined.NoteAdd, Color(0xFF10B981)),
    EDIT("Edited", "Editing", "Edited file", Icons.Outlined.Edit, Color(0xFF9AA4B2)),
    COMMAND("Ran", "Running", "Ran command", Icons.Outlined.Terminal, Color(0xFF9AA4B2)),
    BUILD("Built", "Building", "Built", Icons.Outlined.Build, Color(0xFF9AA4B2)),
    GIT_COMMIT("Committed", "Committing", "Committed", Icons.Outlined.CheckCircle, Color(0xFFF97316)),
    GIT_PUSH("Pushed", "Pushing", "Pushed", Icons.Outlined.Upload, Color(0xFF3B82F6)),
    GIT_COMMIT_AND_PUSH("Committed & pushed", "Committing & pushing", "Committed & pushed", Icons.Outlined.CheckCircle, Color(0xFF10B981)),
    GITHUB("GitHub", "GitHub", "GitHub", Icons.Outlined.Code, Color(0xFF8B5CF6)),
    GMAIL("Gmail", "Gmail", "Gmail", Icons.Outlined.MailOutline, Color(0xFFEA4335)),
    GOOGLE_DRIVE("Google Drive", "Google Drive", "Google Drive", Icons.Outlined.Folder, Color(0xFF4285F4)),
    GOOGLE_DOCS("Google Docs", "Google Docs", "Google Docs", Icons.Outlined.Description, Color(0xFF4285F4)),
    GOOGLE_SHEETS("Google Sheets", "Google Sheets", "Google Sheets", Icons.Outlined.TableChart, Color(0xFF0F9D58)),
    GOOGLE_CALENDAR("Google Calendar", "Google Calendar", "Google Calendar", Icons.Outlined.CalendarToday, Color(0xFFFBBC04)),
    GOOGLE_SLIDES("Google Slides", "Google Slides", "Google Slides", Icons.Outlined.Description, Color(0xFFF4B400)),
    SKILL("Used skill", "Using skill", "Used skill", Icons.Outlined.AutoAwesome, Color(0xFF8B5CF6)),
    CONTEXT_COMPACTION("Context Compaction", "Compacting context", "Context Compaction", Icons.Outlined.Layers, Color(0xFF6366F1)),
    MEMORY("Memory Extraction / Update", "Updating memory", "Memory Extraction / Update", Icons.Outlined.Psychology, Color(0xFF3B82F6)),
    CONVERSATION_SEARCH("Conversation Search", "Searching conversations", "Conversation Search", Icons.Outlined.Forum, Color(0xFF0EA5E9)),
    HISTORICAL_RETRIEVAL("Historical Message Retrieval", "Retrieving history", "Historical Message Retrieval", Icons.Outlined.History, Color(0xFF14B8A6)),
    CONTEXT_RECONSTRUCTION("Context Reconstruction", "Reconstructing context", "Context Reconstruction", Icons.Outlined.AccountTree, Color(0xFFF59E0B)),
    PARALLEL_EXECUTION("Parallel Task Execution", "Running parallel tasks", "Parallel Task Execution", Icons.Outlined.Bolt, Color(0xFF8B5CF6)),
    MCP("MCP", "Using MCP", "MCP", Icons.Outlined.Extension, Color(0xFF06B6D4)),
    SCHEDULE("Scheduled", "Scheduling", "Scheduled", Icons.Outlined.Schedule, Color(0xFFF59E0B)),
    KNOWLEDGE("Knowledge", "Searching knowledge", "Knowledge", Icons.Outlined.MenuBook, Color(0xFF10B981)),
    DEVICE("Device", "Device action", "Device", Icons.Outlined.PhoneAndroid, Color(0xFF6366F1)),
    TEAM("Agent Team", "Running team", "Agent Team", Icons.Outlined.Groups, Color(0xFF6366F1)),
    WATCHDOG("Watchdog", "Checking watchdog", "Watchdog", Icons.Outlined.Visibility, Color(0xFF06B6D4)),
    DOCUMENT("Document", "Creating document", "Document", Icons.Outlined.Description, Color(0xFFEF4444)),
    STUDY("Study Deck", "Creating flashcards", "Study Deck", Icons.Outlined.School, Color(0xFF8B5CF6)),
    VIDEO("Video", "Analyzing video", "Video", Icons.Outlined.VideoLibrary, Color(0xFFEF4444)),
    STUDIO_3D("3D Studio", "Working on 3D scene", "3D Studio", Icons.Outlined.ViewInAr, Color(0xFF8B5CF6)),
    STUDIO_3D_PRESENT("Presented 3D card", "Presenting 3D card", "Presented 3D card", Icons.Outlined.ViewInAr, Color(0xFF10B981)),
    PRESENT("Presented item", "Presenting item", "Presented item", Icons.Outlined.OpenInNew, Color(0xFF10B981)),
    NOTIFICATION("Android Context", "Checking context", "Android Context", Icons.Outlined.NotificationsActive, Color(0xFFEC4899)),
    SECRETS("Global Secrets", "Checking secrets", "Global Secrets", Icons.Outlined.VpnKey, Color(0xFFE11D48)),
    PROVIDERS("AI Providers", "Configuring AI provider", "AI Providers", Icons.Outlined.Hub, Color(0xFF6366F1)),
    OMNIROUTE("OmniRoute", "Managing OmniRoute", "OmniRoute", Icons.Outlined.Router, Color(0xFF06B6D4)),
    VOICE("Voice & Speech", "Configuring voice & speech", "Voice & Speech", Icons.Outlined.GraphicEq, Color(0xFF10B981)),
    HTTP("HTTP API", "Calling HTTP API", "HTTP API", Icons.Outlined.Language, Color(0xFF0EA5E9)),
    OTHER("Used tool", "Running tool", "Used tool", Icons.Outlined.Build, Color(0xFF9AA4B2))
}

internal fun buildAgentRunEntries(steps: List<AgentStepRecord>): List<AgentRunEntry> {
    val visible = AgentTimelinePlanner.filterVisibleSteps(steps)
    val entries = mutableListOf<AgentRunEntry>()
    var index = 0
    while (index < visible.size) {
        val step = visible[index]
        if (isThought(step)) {
            val groupedThoughts = mutableListOf(step)
            var lookahead = index + 1
            while (lookahead < visible.size && isThought(visible[lookahead])) {
                groupedThoughts += visible[lookahead]
                lookahead++
            }
            val narration = groupedThoughts
                .mapNotNull { it.detail?.trim()?.takeIf { d -> d.isNotBlank() } }
                .distinct()
                .joinToString("\n\n")
                .takeIf { it.isNotBlank() }
            val startMs = groupedThoughts.mapNotNull { it.startedAtEpochMs.takeIf { s -> s > 0L } }.minOrNull()
            val endMs = groupedThoughts.mapNotNull { it.finishedAtEpochMs }.maxOrNull()
            val elapsedMs = if (startMs != null && endMs != null && endMs > startMs) endMs - startMs else null
            val durLabel = elapsedMs?.let(::formatThoughtDuration)
            val isRunning = groupedThoughts.any { it.status == AgentStepRecord.STATUS_RUNNING }
            val isFailed = groupedThoughts.any { it.status == AgentStepRecord.STATUS_FAILED }

            val title = when {
                isRunning -> "Thinking…"
                isFailed -> "Thinking interrupted"
                durLabel != null -> "Thought for $durLabel"
                else -> "Thought"
            }
            val body = narration ?: when {
                isRunning -> "Thinking through the request…"
                groupedThoughts.size > 1 -> "Completed ${groupedThoughts.size} steps (this provider/model did not return raw reasoning tokens for expansion)."
                else -> "This provider/model did not stream raw reasoning tokens for this step."
            }

            val hasSubsequentStep = lookahead < visible.size
            val isActive = isRunning && !hasSubsequentStep
            entries += AgentRunEntry.Thought(
                stepId = step.stepId,
                title = title,
                text = body,
                isNarration = narration != null,
                durationLabel = if (isRunning) durLabel else null,
                isActive = isActive
            )
            index = lookahead
            continue
        }

        var kind = kindOf(step)
        val calls = mutableListOf<AgentToolCall>()

        val nextStep = visible.getOrNull(index + 1)
        val isCommitPushPair = nextStep != null && !isThought(nextStep) && (
            (kind == AgentToolKind.GIT_COMMIT && kindOf(nextStep) == AgentToolKind.GIT_PUSH) ||
            (kind == AgentToolKind.GIT_PUSH && kindOf(nextStep) == AgentToolKind.GIT_COMMIT)
        )

        if (isCommitPushPair) {
            kind = AgentToolKind.GIT_COMMIT_AND_PUSH
            calls += AgentToolCall(step, displayTitle(step), actionPath(step))
            index++
            val secondStep = visible[index]
            calls += AgentToolCall(secondStep, displayTitle(secondStep), actionPath(secondStep))
            index++
        } else {
            val anchorAction = step.label.substringBefore(": ").trim().lowercase()
            while (index < visible.size && !isThought(visible[index])) {
                val callStep = visible[index]
                if (kindOf(callStep) != kind) break
                if (kind == AgentToolKind.STUDIO_3D || kind == AgentToolKind.STUDIO_3D_PRESENT) {
                    val stepAction = callStep.label.substringBefore(": ").trim().lowercase()
                    if (stepAction != anchorAction) break
                }
                calls += AgentToolCall(
                    step = callStep,
                    title = displayTitle(callStep),
                    path = actionPath(callStep)
                )
                index++
            }
        }

        entries += AgentRunEntry.Tools(
            AgentToolGroup(
                key = "${kind.name}-${calls.first().step.stepId}",
                kind = kind,
                calls = calls
            )
        )
    }
    return entries
}

private fun isThought(step: AgentStepRecord): Boolean =
    step.type == AgentStepRecord.TYPE_THINKING

private fun kindOf(step: AgentStepRecord): AgentToolKind {
    val tool = step.toolId.orEmpty()
    val label = step.label.lowercase()
    val detail = (step.actionDetail ?: "").lowercase()

    return when {
        step.type == AgentStepRecord.TYPE_GIT_COMMIT_PUSH ||
            ("commit" in label && "push" in label) ||
            ("git commit" in detail && "git push" in detail) ->
            AgentToolKind.GIT_COMMIT_AND_PUSH

        step.type == AgentStepRecord.TYPE_GIT_COMMIT ||
            label.startsWith("commit") ||
            ("git commit" in detail) ->
            AgentToolKind.GIT_COMMIT

        step.type == AgentStepRecord.TYPE_GIT_PUSH ||
            label.startsWith("push") ||
            ("git push" in detail) ->
            AgentToolKind.GIT_PUSH

        tool.startsWith("github.") || step.type == AgentStepRecord.TYPE_GITHUB || "github" in label ->
            AgentToolKind.GITHUB

        tool.startsWith("skill.") || step.type == AgentStepRecord.TYPE_SKILL ->
            AgentToolKind.SKILL

        step.type == AgentStepRecord.TYPE_CONTEXT_COMPACTION || "context compaction" in label ->
            AgentToolKind.CONTEXT_COMPACTION

        tool == "search_conversations" || tool == "chat.search" || step.type == AgentStepRecord.TYPE_CONVERSATION_SEARCH ->
            AgentToolKind.CONVERSATION_SEARCH

        tool == "search_messages" || tool == "get_conversation" || step.type == AgentStepRecord.TYPE_HISTORICAL_RETRIEVAL ->
            AgentToolKind.HISTORICAL_RETRIEVAL

        tool == "get_message_context" || step.type == AgentStepRecord.TYPE_CONTEXT_RECONSTRUCTION ->
            AgentToolKind.CONTEXT_RECONSTRUCTION

        tool == "parallel_execute" || step.type == AgentStepRecord.TYPE_PARALLEL_EXECUTION ->
            AgentToolKind.PARALLEL_EXECUTION

        tool.startsWith("memory.") || tool == "search_memory" || step.type == AgentStepRecord.TYPE_MEMORY ->
            AgentToolKind.MEMORY

        tool.startsWith("mcp.") || step.type == AgentStepRecord.TYPE_MCP ->
            AgentToolKind.MCP

        tool.startsWith("schedule.") || step.type == AgentStepRecord.TYPE_SCHEDULE ->
            AgentToolKind.SCHEDULE

        tool.startsWith("rag.") || step.type == AgentStepRecord.TYPE_RAG ->
            AgentToolKind.KNOWLEDGE

        tool.startsWith("device.") || step.type == AgentStepRecord.TYPE_DEVICE ->
            AgentToolKind.DEVICE

        tool.startsWith("team.") || step.type == AgentStepRecord.TYPE_TEAM ->
            AgentToolKind.TEAM

        tool.startsWith("watchdog.") || step.type == AgentStepRecord.TYPE_WATCHDOG ->
            AgentToolKind.WATCHDOG

        tool == com.neuron.ai.core.conversation.PresentationLayout.PRESENT_TOOL_ID ||
            step.type == com.neuron.ai.core.conversation.AgentStepRecord.TYPE_PRESENT ||
            tool in setOf("ui.rich_items", "ui.show_images", "ui.compare", "study.create_deck") ->
            AgentToolKind.PRESENT

        tool.startsWith("doc.") || step.type == AgentStepRecord.TYPE_DOCUMENT ->
            AgentToolKind.DOCUMENT

        tool.startsWith("study.") || step.type == AgentStepRecord.TYPE_STUDY ->
            AgentToolKind.STUDY

        tool.startsWith("video.") || step.type == AgentStepRecord.TYPE_VIDEO ->
            AgentToolKind.VIDEO

        tool == "studio3d.present" -> AgentToolKind.STUDIO_3D_PRESENT

        tool.startsWith("studio3d.") || step.type == AgentStepRecord.TYPE_3D_STUDIO ->
            AgentToolKind.STUDIO_3D

        tool.startsWith("android.") || step.type == AgentStepRecord.TYPE_NOTIFICATION ->
            AgentToolKind.NOTIFICATION

        tool.startsWith("secrets.") || step.type == AgentStepRecord.TYPE_SECRETS ->
            AgentToolKind.SECRETS

        tool.startsWith("providers.") || step.type == AgentStepRecord.TYPE_PROVIDERS ->
            AgentToolKind.PROVIDERS

        tool.startsWith("omniroute.") || step.type == AgentStepRecord.TYPE_OMNIROUTE ->
            AgentToolKind.OMNIROUTE

        tool.startsWith("voice.") || step.type == AgentStepRecord.TYPE_VOICE ->
            AgentToolKind.VOICE

        tool == "http.request" || step.type == AgentStepRecord.TYPE_HTTP ->
            AgentToolKind.HTTP

        tool.startsWith("google.gmail.") || "gmail" in label || "email" in label ->
            AgentToolKind.GMAIL

        tool.startsWith("google.drive.") || "drive" in label ->
            AgentToolKind.GOOGLE_DRIVE

        tool.startsWith("google.docs.") || "doc" in label ->
            AgentToolKind.GOOGLE_DOCS

        tool.startsWith("google.sheets.") || "sheet" in label ->
            AgentToolKind.GOOGLE_SHEETS

        tool.startsWith("google.calendar.") || "calendar" in label ->
            AgentToolKind.GOOGLE_CALENDAR

        tool.startsWith("google.slides.") || "slide" in label ->
            AgentToolKind.GOOGLE_SLIDES

        tool.startsWith("web.search") || tool.startsWith("browser.") -> AgentToolKind.SEARCH
        tool == "web.read" || tool == "fs.read" || tool == "fs.readfile" || tool == "code.read" || tool == "code.outline" -> AgentToolKind.READ
        tool == "fs.listdir" || tool == "fs.list" -> AgentToolKind.LIST
        tool == "fs.search" || tool == "fs.glob" || tool == "fs.find" || tool == "fs.searchfiles" || tool == "code.grep" || tool == "code.glob" -> AgentToolKind.FIND
        tool == com.neuron.ai.core.agent.ToolDiscoveryEngine.TOOL_SEARCH_ID ||
            step.type == AgentStepRecord.TYPE_TOOL_SEARCH -> AgentToolKind.TOOL_SEARCH
        step.type == AgentStepRecord.TYPE_FILE_CREATE || tool == "fs.mkdir" -> AgentToolKind.CREATE
        tool == "fs.writefile" && (
            label.startsWith("created", ignoreCase = true) ||
                label.startsWith("creating", ignoreCase = true) ||
                step.detail?.trimStart()?.startsWith("Created:", ignoreCase = true) == true
            ) -> AgentToolKind.CREATE
        tool in setOf("fs.writefile", "fs.rename", "fs.move", "fs.copy", "code.edit", "code.patch") ->
            AgentToolKind.EDIT
        tool.startsWith("terminal.") || tool.startsWith("python.") -> AgentToolKind.COMMAND
        tool == "code.build" || tool == "code.test" -> AgentToolKind.BUILD
        else -> when (step.type) {
            AgentStepRecord.TYPE_WEB_SEARCH -> AgentToolKind.SEARCH
            AgentStepRecord.TYPE_FILE_READ -> AgentToolKind.READ
            AgentStepRecord.TYPE_FILE_CREATE -> AgentToolKind.CREATE
            AgentStepRecord.TYPE_FILE_EDIT -> AgentToolKind.EDIT
            AgentStepRecord.TYPE_COMMAND -> AgentToolKind.COMMAND
            AgentStepRecord.TYPE_BUILD_TEST -> AgentToolKind.BUILD
            else -> {
                val l = step.label.lowercase()
                when {
                    "search" in l || "find" in l -> AgentToolKind.SEARCH
                    "list" in l -> AgentToolKind.LIST
                    "read" in l -> AgentToolKind.READ
                    "created" in l || "creating" in l -> AgentToolKind.CREATE
                    "edit" in l || "write" in l || "patch" in l -> AgentToolKind.EDIT
                    "run" in l || "terminal" in l -> AgentToolKind.COMMAND
                    "build" in l || "test" in l -> AgentToolKind.BUILD
                    else -> AgentToolKind.OTHER
                }
            }
        }
    }
}

private fun displayTitle(step: AgentStepRecord): String {
    val label = step.label
    val kind = kindOf(step)
    val base = when (kind) {
        AgentToolKind.GIT_COMMIT -> if (step.status == AgentStepRecord.STATUS_RUNNING) "Committing…" else "Committed"
        AgentToolKind.GIT_PUSH -> if (step.status == AgentStepRecord.STATUS_RUNNING) "Pushing…" else "Pushed"
        AgentToolKind.GIT_COMMIT_AND_PUSH -> if (step.status == AgentStepRecord.STATUS_RUNNING) "Committing & pushing…" else "Committed & pushed"
        AgentToolKind.GITHUB -> if (label.contains(": ")) label.substringBefore(": ") else "GitHub"
        AgentToolKind.GMAIL -> if (label.contains(": ")) label.substringBefore(": ") else "Gmail"
        AgentToolKind.GOOGLE_DRIVE -> if (label.contains(": ")) label.substringBefore(": ") else "Google Drive"
        AgentToolKind.GOOGLE_DOCS -> if (label.contains(": ")) label.substringBefore(": ") else "Google Docs"
        AgentToolKind.GOOGLE_SHEETS -> if (label.contains(": ")) label.substringBefore(": ") else "Google Sheets"
        AgentToolKind.GOOGLE_CALENDAR -> if (label.contains(": ")) label.substringBefore(": ") else "Google Calendar"
        AgentToolKind.GOOGLE_SLIDES -> if (label.contains(": ")) label.substringBefore(": ") else "Google Slides"
        AgentToolKind.READ -> {
            val rawBase = label.substringBefore(": ").trim()
            when {
                rawBase.contains("page", ignoreCase = true) || step.toolId == "web.read" -> "Reading page"
                rawBase.contains("symbol", ignoreCase = true) || step.toolId == "code.outline" -> "Inspecting symbols"
                else -> "Reading file"
            }
        }
        AgentToolKind.CREATE -> {
            val rawBase = label.substringBefore(": ").trim()
            if (rawBase.contains("folder", ignoreCase = true) || step.toolId == "fs.mkdir") {
                "Creating folder"
            } else {
                "Creating file"
            }
        }
        AgentToolKind.EDIT -> {
            val rawBase = label.substringBefore(": ").trim()
            when {
                rawBase.contains("folder", ignoreCase = true) -> "Creating folder"
                rawBase.startsWith("Renaming", ignoreCase = true) || rawBase.startsWith("Renamed", ignoreCase = true) -> "Renaming file"
                rawBase.startsWith("Moving", ignoreCase = true) || rawBase.startsWith("Moved", ignoreCase = true) -> "Moving file"
                rawBase.startsWith("Copying", ignoreCase = true) || rawBase.startsWith("Copied", ignoreCase = true) -> "Copying file"
                else -> "Editing file"
            }
        }
        AgentToolKind.SKILL -> if (label.contains(": ")) label.substringBefore(": ") else "Using skill"
        AgentToolKind.MEMORY -> {
            val rawBase = label.substringBefore(": ").trim()
            when {
                rawBase.contains("recall", ignoreCase = true) -> "Recalling memory"
                rawBase.contains("search", ignoreCase = true) -> "Searching memory"
                rawBase.contains("delete", ignoreCase = true) || rawBase.contains("forget", ignoreCase = true) -> "Deleting memory"
                else -> "Updating memory"
            }
        }
        AgentToolKind.CONTEXT_COMPACTION -> "Compacting context"
        AgentToolKind.CONVERSATION_SEARCH -> "Searching conversations"
        AgentToolKind.HISTORICAL_RETRIEVAL -> "Retrieving history"
        AgentToolKind.CONTEXT_RECONSTRUCTION -> "Reconstructing context"
        AgentToolKind.MCP -> if (label.contains(": ")) label.substringBefore(": ") else "Using MCP"
        AgentToolKind.SCHEDULE -> if (label.contains(": ")) label.substringBefore(": ") else "Scheduling task"
        AgentToolKind.KNOWLEDGE -> if (label.contains(": ")) label.substringBefore(": ") else "Searching knowledge"
        AgentToolKind.DEVICE -> if (label.contains(": ")) label.substringBefore(": ") else "Device action"
        AgentToolKind.TEAM -> if (label.contains(": ")) label.substringBefore(": ") else "Running agent team"
        AgentToolKind.WATCHDOG -> if (label.contains(": ")) label.substringBefore(": ") else "Checking watchdog"
        AgentToolKind.DOCUMENT -> if (label.contains(": ")) label.substringBefore(": ") else "Creating document"
        AgentToolKind.STUDY -> if (label.contains(": ")) label.substringBefore(": ") else "Creating flashcards"
        AgentToolKind.VIDEO -> if (label.contains(": ")) label.substringBefore(": ") else "Analyzing video"
        AgentToolKind.STUDIO_3D -> label.substringBefore(": ").ifBlank { "Working on 3D scene" }
        AgentToolKind.STUDIO_3D_PRESENT -> label.substringBefore(": ").ifBlank { "Presenting 3D card" }
        AgentToolKind.PRESENT -> label.substringBefore(": ").ifBlank { "Presenting item" }
        AgentToolKind.NOTIFICATION -> if (label.contains(": ")) label.substringBefore(": ") else "Checking notifications"
        AgentToolKind.SECRETS -> if (label.contains(": ")) label.substringBefore(": ") else "Checking secrets"
        AgentToolKind.PROVIDERS -> if (label.contains(": ")) label.substringBefore(": ") else "Configuring AI provider"
        AgentToolKind.OMNIROUTE -> if (label.contains(": ")) label.substringBefore(": ") else "Managing OmniRoute"
        AgentToolKind.VOICE -> if (label.contains(": ")) label.substringBefore(": ") else "Configuring voice & speech"
        AgentToolKind.HTTP -> if (label.contains(": ")) label.substringBefore(": ") else "Calling HTTP API"
        AgentToolKind.TOOL_SEARCH -> {
            val rawBase = label.substringBefore(": ").trim()
            when {
                step.status == AgentStepRecord.STATUS_RUNNING -> "Finding tools"
                rawBase.startsWith("Found ", ignoreCase = true) -> rawBase
                else -> "Found tools"
            }
        }
        else -> label.substringBefore(": ").ifBlank { "Tool" }
    }
    return formatToolTense(base, step.status)
}

internal fun formatToolTense(rawTitle: String, status: String): String {
    val clean = rawTitle.trim().trimEnd('…', '.')
    if (status == AgentStepRecord.STATUS_RUNNING) {
        return if (rawTitle.endsWith("…")) rawTitle else "$clean…"
    }
    if (status == AgentStepRecord.STATUS_FAILED) {
        return "$clean failed"
    }
    // Completed: map present participles / base verbs cleanly to past tense.
    val prefixReplacements = listOf(
        "Reading " to "Read ",
        "Editing " to "Edited ",
        "Updating " to "Updated ",
        "Adding " to "Added ",
        "Removing " to "Removed ",
        "Scheduling " to "Scheduled ",
        "Calling " to "Called ",
        "Indexing " to "Indexed ",
        "Scanning " to "Scanned ",
        "Setting " to "Set ",
        "Copying " to "Copied ",
        "Generating " to "Generated ",
        "Creating " to "Created ",
        "Writing " to "Created ",
        "Deleting " to "Deleted ",
        "Removing " to "Removed ",
        "Renaming " to "Renamed ",
        "Moving " to "Moved ",
        "Copying " to "Copied ",
        "Searching " to "Searched ",
        "Finding " to "Found ",
        "Inspecting " to "Inspected ",
        "Listing " to "Listed ",
        "Running writing " to "Created ",
        "Running " to "Ran ",
        "Executing " to "Ran ",
        "Building " to "Built ",
        "Rigging " to "Rigged ",
        "Animating " to "Animated ",
        "Controlling " to "Controlled ",
        "Presenting " to "Presented ",
        "Importing " to "Imported ",
        "Exporting " to "Exported ",
        "Undoing " to "Undid ",
        "Path-tracing " to "Path-traced ",
        "Configuring " to "Configured ",
        "Simulating " to "Simulated ",
        "Rendering " to "Rendered ",
        "Converting " to "Converted ",
        "Testing " to "Tested ",
        "Checking " to "Checked ",
        "Fetching " to "Fetched ",
        "Opening " to "Opened ",
        "Remembering " to "Remembered ",
        "Recalling " to "Recalled ",
        "Using " to "Used ",
        "Applying " to "Applied ",
        "Compacting " to "Compacted ",
        "Retrieving " to "Retrieved ",
        "Reconstructing " to "Constructed ",
        "Diffing " to "Diffed ",
        "Showing " to "Showed ",
        "Adjusting " to "Adjusted ",
        "Viewing " to "Viewed ",
        "Saving " to "Saved ",
        "Downloading " to "Downloaded ",
        "Starting " to "Started ",
        "Stopping " to "Stopped ",
        "Selecting " to "Selected ",
        "Managing " to "Managed ",
        "Asking " to "Asked "
    )
    prefixReplacements.forEach { (ing, past) ->
        if (clean.startsWith(ing, ignoreCase = true)) {
            return past + clean.substring(ing.length)
        }
    }
    val exactReplacements = mapOf(
        "reading" to "Read",
        "editing" to "Edited",
        "updating" to "Updated",
        "creating" to "Created",
        "writing" to "Created",
        "searching" to "Searched",
        "finding" to "Found",
        "listing" to "Listed",
        "running" to "Ran",
        "building" to "Built",
        "testing" to "Tested"
    )
    exactReplacements[clean.lowercase()]?.let { return it }
    if (clean.startsWith("Create ", ignoreCase = true)) return "Created " + clean.substring(7)
    if (clean.startsWith("Send ", ignoreCase = true)) return "Sent " + clean.substring(5)
    if (clean.startsWith("Read ", ignoreCase = true)) return "Read " + clean.substring(5)
    if (clean.startsWith("Search ", ignoreCase = true)) return "Searched " + clean.substring(7)
    if (clean.startsWith("List ", ignoreCase = true)) return "Listed " + clean.substring(5)
    if (clean.startsWith("Edit ", ignoreCase = true)) return "Edited " + clean.substring(5)
    if (clean.startsWith("Delete ", ignoreCase = true)) return "Deleted " + clean.substring(7)
    if (clean.startsWith("Move ", ignoreCase = true)) return "Moved " + clean.substring(5)
    if (clean.startsWith("Save ", ignoreCase = true)) return "Saved " + clean.substring(5)
    return clean
}

private fun actionPath(step: AgentStepRecord): String? {
    val detail = step.actionDetail?.trim()
    if (!detail.isNullOrBlank()) return detail
    val fromLabel = step.label.substringAfter(": ", "").trim()
    return fromLabel.takeIf { it.isNotBlank() }
}
