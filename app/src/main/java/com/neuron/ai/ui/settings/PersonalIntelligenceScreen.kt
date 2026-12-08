package com.neuron.ai.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Bookmarks
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Quiz
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.neuron.ai.di.AppContainer
import com.neuron.ai.ui.components.NeuronAnimatedSwitch
import com.neuron.ai.ui.components.screenContentEntrance
import com.neuron.ai.ui.components.staggeredEntrance
import com.neuron.ai.ui.theme.LocalAppDarkMode
import com.neuron.ai.ui.theme.Radius
import com.neuron.ai.ui.theme.Spacing
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PersonalIntelligenceScreen(
    container: AppContainer,
    onBack: () -> Unit,
    onOpenCustomInstructions: () -> Unit,
    onOpenSkills: () -> Unit,
    onOpenMemory: () -> Unit = {},
    onOpenMcp: () -> Unit = {},
    onOpenKnowledge: () -> Unit = {},
    onOpenStudyDecks: () -> Unit = {},
    onOpenQuizArena: () -> Unit = {}
) {
    val scope = rememberCoroutineScope()
    val customInstructions by container.settingsRepository.customInstructions
        .collectAsStateWithLifecycle(initialValue = "")
    val instructionsEnabled by container.settingsRepository.customInstructionsEnabled
        .collectAsStateWithLifecycle(initialValue = true)
    val autoRecommendSkills by container.settingsRepository.autoRecommendSkills
        .collectAsStateWithLifecycle(initialValue = true)
    val skills by container.skillStore.skills.collectAsStateWithLifecycle()
    val memoryEntries by container.memoryStore.entries.collectAsStateWithLifecycle(initialValue = emptyList())
    val memoryEnabled by container.memoryStore.enabled.collectAsStateWithLifecycle(initialValue = true)
    val mcpServers by container.mcpServerManager.servers.collectAsStateWithLifecycle(initialValue = emptyList())
    val ragDocs by container.ragRepository.documents.collectAsStateWithLifecycle(initialValue = emptyList())
    val studyDecks by container.flashcardRepository.decks.collectAsStateWithLifecycle(initialValue = emptyList())
    val quizSessions by container.quizRepository.sessions.collectAsStateWithLifecycle(initialValue = emptyList())

    val isDark = LocalAppDarkMode.current
    val screenBg = if (isDark) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.surfaceContainer
    val cardBg = MaterialTheme.colorScheme.surface
    val cardBorderColor = MaterialTheme.colorScheme.outline

    val activeSkillCount = skills.count { it.enabled }
    val instructionsActive = instructionsEnabled && customInstructions.isNotBlank()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(screenBg)
            .systemBarsPadding()
    ) {
        TopAppBar(
            title = {
                Text(
                    text = "Personal Intelligence",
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

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Spacing.lg, vertical = Spacing.sm)
                .screenContentEntrance(),
            verticalArrangement = Arrangement.spacedBy(Spacing.lg)
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .staggeredEntrance(0),
                shape = RoundedCornerShape(Radius.lg),
                color = cardBg,
                border = BorderStroke(1.dp, cardBorderColor)
            ) {
                Column(modifier = Modifier.padding(vertical = 4.dp)) {
                    PiRow(
                        icon = Icons.Outlined.Tune,
                        iconTint = Color(0xFFF59E0B),
                        title = "Custom Instructions",
                        badgeText = if (instructionsActive) "Active" else "Off",
                        badgeActive = instructionsActive,
                        onClick = onOpenCustomInstructions
                    )

                    HorizontalDivider(
                        modifier = Modifier.padding(start = 66.dp, end = 16.dp),
                        thickness = 0.6.dp,
                        color = cardBorderColor.copy(alpha = 0.5f)
                    )

                    PiRow(
                        icon = Icons.Outlined.AutoAwesome,
                        iconTint = Color(0xFF8B5CF6),
                        title = "Skills",
                        badgeText = "$activeSkillCount active",
                        badgeActive = activeSkillCount > 0,
                        onClick = onOpenSkills
                    )

                    HorizontalDivider(
                        modifier = Modifier.padding(start = 66.dp, end = 16.dp),
                        thickness = 0.6.dp,
                        color = cardBorderColor.copy(alpha = 0.5f)
                    )

                    PiRow(
                        icon = Icons.Outlined.Bookmarks,
                        iconTint = Color(0xFF3B82F6),
                        title = "Memory",
                        badgeText = when {
                            !memoryEnabled -> "Off"
                            memoryEntries.isEmpty() -> "0 saved"
                            else -> "${memoryEntries.size} saved"
                        },
                        badgeActive = memoryEnabled && memoryEntries.isNotEmpty(),
                        onClick = onOpenMemory
                    )

                    HorizontalDivider(
                        modifier = Modifier.padding(start = 66.dp, end = 16.dp),
                        thickness = 0.6.dp,
                        color = cardBorderColor.copy(alpha = 0.5f)
                    )

                    val activeMcpCount = mcpServers.count { it.enabled }
                    val mcpToolCount = mcpServers.filter { it.enabled }.sumOf { it.tools.size }
                    PiRow(
                        icon = Icons.Outlined.Extension,
                        iconTint = Color(0xFF06B6D4),
                        title = "MCP Servers",
                        badgeText = if (mcpServers.isEmpty()) "0 servers" else "$activeMcpCount active · $mcpToolCount tools",
                        badgeActive = activeMcpCount > 0,
                        onClick = onOpenMcp
                    )

                    HorizontalDivider(
                        modifier = Modifier.padding(start = 66.dp, end = 16.dp),
                        thickness = 0.6.dp,
                        color = cardBorderColor.copy(alpha = 0.5f)
                    )

                    PiRow(
                        icon = Icons.Outlined.MenuBook,
                        iconTint = Color(0xFF10B981),
                        title = "Knowledge Base",
                        badgeText = "${ragDocs.size} docs",
                        badgeActive = ragDocs.isNotEmpty(),
                        onClick = onOpenKnowledge
                    )

                    HorizontalDivider(
                        modifier = Modifier.padding(start = 66.dp, end = 16.dp),
                        thickness = 0.6.dp,
                        color = cardBorderColor.copy(alpha = 0.5f)
                    )

                    val dueCount = studyDecks.sumOf { it.dueCount }
                    PiRow(
                        icon = Icons.Outlined.School,
                        iconTint = Color(0xFF8B5CF6),
                        title = "Study Flashcards",
                        badgeText = if (studyDecks.isEmpty()) "0 decks" else if (dueCount > 0) "$dueCount due" else "${studyDecks.size} decks",
                        badgeActive = studyDecks.isNotEmpty(),
                        onClick = onOpenStudyDecks
                    )

                    HorizontalDivider(
                        modifier = Modifier.padding(start = 66.dp, end = 16.dp),
                        thickness = 0.6.dp,
                        color = cardBorderColor.copy(alpha = 0.5f)
                    )

                    PiRow(
                        icon = Icons.Outlined.Quiz,
                        iconTint = Color(0xFF06B6D4),
                        title = "Quiz & Mock Test Arena",
                        badgeText = if (quizSessions.isEmpty()) "0 quizzes" else "${quizSessions.size} saved",
                        badgeActive = quizSessions.isNotEmpty(),
                        onClick = onOpenQuizArena
                    )
                }
            }

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .staggeredEntrance(1),
                shape = RoundedCornerShape(Radius.lg),
                color = cardBg,
                border = BorderStroke(1.dp, cardBorderColor)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            scope.launch {
                                container.settingsRepository.setAutoRecommendSkills(!autoRecommendSkills)
                            }
                        }
                        .padding(horizontal = Spacing.lg, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .background(Color(0xFF10B981).copy(alpha = 0.12f), RoundedCornerShape(10.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Psychology,
                            contentDescription = null,
                            tint = Color(0xFF10B981),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(Modifier.width(14.dp))
                    Text(
                        text = "Auto-Recommend Skills",
                        style = MaterialTheme.typography.bodyLarge.copy(
                            fontWeight = FontWeight.Medium,
                            fontSize = 15.sp
                        ),
                        modifier = Modifier.weight(1f)
                    )
                    NeuronAnimatedSwitch(
                        checked = autoRecommendSkills,
                        onCheckedChange = { checked ->
                            scope.launch {
                                container.settingsRepository.setAutoRecommendSkills(checked)
                            }
                        }
                    )
                }
            }

            Spacer(Modifier.height(Spacing.lg))
        }
    }
}

@Composable
private fun PiRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    badgeText: String,
    badgeActive: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .background(iconTint.copy(alpha = 0.12f), RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(20.dp)
            )
        }
        Spacer(Modifier.width(14.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge.copy(
                fontWeight = FontWeight.Medium,
                fontSize = 15.sp
            ),
            modifier = Modifier.weight(1f)
        )
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = if (badgeActive) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            }
        ) {
            Text(
                text = badgeText,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = if (badgeActive) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
            )
        }
        Spacer(Modifier.width(4.dp))
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
            modifier = Modifier.size(20.dp)
        )
    }
}
