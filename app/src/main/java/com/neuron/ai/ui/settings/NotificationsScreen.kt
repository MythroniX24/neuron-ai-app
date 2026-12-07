package com.neuron.ai.ui.settings

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
fun NotificationsScreen(
    container: AppContainer,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    val repo = container.settingsRepository
    val notifDao = container.database.notificationLogDao()
    val capturedNotifs by notifDao.observeRecent(100).collectAsStateWithLifecycle(initialValue = emptyList())
    var listenerGranted by remember {
        mutableStateOf(
            com.neuron.ai.data.notification.NeuronNotificationListenerService.isAccessEnabled(context)
        )
    }

    val enabled by repo.notificationsEnabled.collectAsStateWithLifecycle(initialValue = true)
    val whenMode by repo.notifyWhenMode.collectAsStateWithLifecycle(initialValue = "minimized")
    val onComplete by repo.notifyOnComplete.collectAsStateWithLifecycle(initialValue = true)
    val onError by repo.notifyOnError.collectAsStateWithLifecycle(initialValue = true)
    val savedStyle by repo.notificationStylePrompt.collectAsStateWithLifecycle(initialValue = "")

    var styleDraft by remember { mutableStateOf("") }
    var synced by remember { mutableStateOf(false) }
    LaunchedEffect(savedStyle) {
        if (!synced || styleDraft == savedStyle) {
            styleDraft = savedStyle
            synced = true
        }
    }

    val isDark = LocalAppDarkMode.current
    val screenBg = if (isDark) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.surfaceContainer
    val cardBg = MaterialTheme.colorScheme.surface
    val cardBorder = MaterialTheme.colorScheme.outline

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(screenBg)
            .systemBarsPadding()
    ) {
        TopAppBar(
            title = {
                Text(
                    text = "Notifications",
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
                border = BorderStroke(1.dp, cardBorder)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { scope.launch { repo.setNotificationsEnabled(!enabled) } }
                        .padding(horizontal = Spacing.lg, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .background(Color(0xFFEC4899).copy(alpha = 0.12f), RoundedCornerShape(10.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.NotificationsActive,
                            contentDescription = null,
                            tint = Color(0xFFEC4899),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Spacer(Modifier.width(14.dp))
                    Text(
                        text = "AI Notifications",
                        style = MaterialTheme.typography.bodyLarge.copy(
                            fontWeight = FontWeight.Medium,
                            fontSize = 15.sp
                        ),
                        modifier = Modifier.weight(1f)
                    )
                    NeuronAnimatedSwitch(
                        checked = enabled,
                        onCheckedChange = { scope.launch { repo.setNotificationsEnabled(it) } }
                    )
                }
            }

            AnimatedVisibility(visible = enabled) {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.lg)) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .staggeredEntrance(1),
                        shape = RoundedCornerShape(Radius.lg),
                        color = cardBg,
                        border = BorderStroke(1.dp, cardBorder)
                    ) {
                        Column(modifier = Modifier.padding(vertical = 6.dp)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = Spacing.lg, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "Send when",
                                    style = MaterialTheme.typography.bodyLarge.copy(
                                        fontWeight = FontWeight.Medium,
                                        fontSize = 15.sp
                                    )
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilterChip(
                                        selected = whenMode == "minimized",
                                        onClick = { scope.launch { repo.setNotifyWhenMode("minimized") } },
                                        label = { Text("Minimized") }
                                    )
                                    FilterChip(
                                        selected = whenMode == "always",
                                        onClick = { scope.launch { repo.setNotifyWhenMode("always") } },
                                        label = { Text("Always") }
                                    )
                                }
                            }

                            HorizontalDivider(
                                modifier = Modifier.padding(start = 66.dp, end = 16.dp),
                                thickness = 0.6.dp,
                                color = cardBorder.copy(alpha = 0.5f)
                            )

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { scope.launch { repo.setNotifyOnComplete(!onComplete) } }
                                    .padding(horizontal = Spacing.lg, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .background(Color(0xFF10B981).copy(alpha = 0.12f), RoundedCornerShape(10.dp)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.CheckCircle,
                                        contentDescription = null,
                                        tint = Color(0xFF10B981),
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                Spacer(Modifier.width(14.dp))
                                Text(
                                    text = "On completion",
                                    style = MaterialTheme.typography.bodyLarge.copy(
                                        fontWeight = FontWeight.Medium,
                                        fontSize = 15.sp
                                    ),
                                    modifier = Modifier.weight(1f)
                                )
                                NeuronAnimatedSwitch(
                                    checked = onComplete,
                                    onCheckedChange = { scope.launch { repo.setNotifyOnComplete(it) } }
                                )
                            }

                            HorizontalDivider(
                                modifier = Modifier.padding(start = 66.dp, end = 16.dp),
                                thickness = 0.6.dp,
                                color = cardBorder.copy(alpha = 0.5f)
                            )

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { scope.launch { repo.setNotifyOnError(!onError) } }
                                    .padding(horizontal = Spacing.lg, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .background(Color(0xFFEF4444).copy(alpha = 0.12f), RoundedCornerShape(10.dp)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.ErrorOutline,
                                        contentDescription = null,
                                        tint = Color(0xFFEF4444),
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                Spacer(Modifier.width(14.dp))
                                Text(
                                    text = "On error",
                                    style = MaterialTheme.typography.bodyLarge.copy(
                                        fontWeight = FontWeight.Medium,
                                        fontSize = 15.sp
                                    ),
                                    modifier = Modifier.weight(1f)
                                )
                                NeuronAnimatedSwitch(
                                    checked = onError,
                                    onCheckedChange = { scope.launch { repo.setNotifyOnError(it) } }
                                )
                            }
                        }
                    }

                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .staggeredEntrance(2),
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
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "Notification Reader Digest",
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                                )
                                Text(
                                    text = if (listenerGranted) "Enabled · ${capturedNotifs.size}" else "Off",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (listenerGranted) Color(0xFF10B981) else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = {
                                        runCatching {
                                            context.startActivity(
                                                com.neuron.ai.data.notification.NeuronNotificationListenerService
                                                    .notificationListenerSettingsIntent(context)
                                            )
                                        }
                                        listenerGranted = com.neuron.ai.data.notification.NeuronNotificationListenerService
                                            .isAccessEnabled(context)
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(if (listenerGranted) "Notification Access" else "Grant Access")
                                }
                                if (capturedNotifs.isNotEmpty()) {
                                    TextButton(onClick = { scope.launch { notifDao.clearAll() } }) {
                                        Text("Clear")
                                    }
                                }
                            }
                        }
                    }

                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .staggeredEntrance(3),
                        shape = RoundedCornerShape(Radius.lg),
                        color = cardBg,
                        border = BorderStroke(1.dp, cardBorder)
                    ) {
                        Column(
                            modifier = Modifier.padding(Spacing.lg),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "Custom Notification Instructions",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                            )
                            OutlinedTextField(
                                value = styleDraft,
                                onValueChange = { styleDraft = it },
                                placeholder = {
                                    Text("Tone, language, conditions, or what to include…")
                                },
                                minLines = 3,
                                maxLines = 6,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End
                            ) {
                                if (styleDraft.isNotBlank()) {
                                    TextButton(
                                        onClick = {
                                            styleDraft = ""
                                            scope.launch { repo.setNotificationStylePrompt("") }
                                        }
                                    ) {
                                        Text("Reset")
                                    }
                                    Spacer(Modifier.width(8.dp))
                                }
                                Button(
                                    enabled = styleDraft.trim() != savedStyle.trim(),
                                    onClick = {
                                        scope.launch { repo.setNotificationStylePrompt(styleDraft.trim()) }
                                    }
                                ) {
                                    Text("Save")
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(Spacing.lg))
        }
    }
}
