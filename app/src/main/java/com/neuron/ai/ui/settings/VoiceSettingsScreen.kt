package com.neuron.ai.ui.settings

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.neuron.ai.core.voice.SttEngineType
import com.neuron.ai.core.voice.SttSessionState
import com.neuron.ai.core.voice.TtsEngineType
import com.neuron.ai.core.voice.VoiceEngineLoadState
import com.neuron.ai.core.voice.VoiceFallbackNotice
import com.neuron.ai.core.voice.VoiceModelDefinition
import com.neuron.ai.di.AppContainer
import com.neuron.ai.ui.components.AudioWaveformVisualizer
import com.neuron.ai.ui.components.neuronPulse
import com.neuron.ai.ui.components.pressScale
import com.neuron.ai.ui.components.screenContentEntrance
import com.neuron.ai.ui.components.sectionEntrance
import com.neuron.ai.ui.theme.LocalAppDarkMode
import com.neuron.ai.ui.theme.Radius
import com.neuron.ai.ui.theme.Spacing
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceSettingsScreen(
    container: AppContainer,
    onBack: () -> Unit,
    onOpenSttModels: () -> Unit = {},
    onOpenTtsVoices: () -> Unit = {},
    onOpenCloudApis: () -> Unit = {},
    onOpenTuning: () -> Unit = {}
) {
    val viewModel: VoiceSettingsViewModel = viewModel(
        factory = VoiceSettingsViewModelFactory(container)
    )
    val context = LocalContext.current

    val settings by viewModel.voiceSettings.collectAsStateWithLifecycle()
    val sttLoadState by viewModel.sttLoadState.collectAsStateWithLifecycle()
    val ttsLoadState by viewModel.ttsLoadState.collectAsStateWithLifecycle()
    val sttFallbackNotice by viewModel.sttFallbackNotice.collectAsStateWithLifecycle()
    val ttsFallbackNotice by viewModel.ttsFallbackNotice.collectAsStateWithLifecycle()
    val isListening by viewModel.isListening.collectAsStateWithLifecycle()
    val sttSessionState by viewModel.sttSessionState.collectAsStateWithLifecycle()
    val audioLevel by viewModel.audioLevel.collectAsStateWithLifecycle()
    val isSpeaking by viewModel.isSpeaking.collectAsStateWithLifecycle()
    val activeTtsEngineLabel by viewModel.activeTtsEngineLabel.collectAsStateWithLifecycle()
    val ttsError by viewModel.ttsError.collectAsStateWithLifecycle()
    val testTranscript by viewModel.testTranscript.collectAsStateWithLifecycle()
    val testSttError by viewModel.testSttError.collectAsStateWithLifecycle()
    val actionStatusMessage by viewModel.actionStatusMessage.collectAsStateWithLifecycle()

    var testPhrase by rememberSaveable { mutableStateOf("") }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) viewModel.startTestMic()
    }

    fun triggerMicTest() {
        if (isListening || sttSessionState is SttSessionState.Processing) {
            viewModel.finishTestMic()
            return
        }
        val granted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) viewModel.startTestMic()
        else micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    val isDark = LocalAppDarkMode.current
    val screenBg = if (isDark) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.surfaceContainer
    val cardBg = MaterialTheme.colorScheme.surface
    val cardBorderColor = MaterialTheme.colorScheme.outline

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(screenBg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
    ) {
        TopAppBar(
            title = {
                Text(
                    text = "Voice & Speech",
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
                .padding(horizontal = Spacing.lg, vertical = Spacing.xs)
                .screenContentEntrance(),
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            val activeFallback: VoiceFallbackNotice? = sttFallbackNotice ?: ttsFallbackNotice
            AnimatedVisibility(
                visible = activeFallback != null,
                enter = expandVertically(tween(220, easing = FastOutSlowInEasing)) + fadeIn(tween(180)),
                exit = shrinkVertically(tween(180, easing = FastOutSlowInEasing)) + fadeOut(tween(140))
            ) {
                activeFallback?.let { notice ->
                    VoiceFallbackCard(
                        notice = notice,
                        onDismiss = { viewModel.clearFallbackNotices() }
                    )
                }
            }

            val bannerMsg = ttsError ?: actionStatusMessage
            AnimatedVisibility(
                visible = bannerMsg != null,
                enter = expandVertically(tween(220, easing = FastOutSlowInEasing)) + fadeIn(tween(180)),
                exit = shrinkVertically(tween(180, easing = FastOutSlowInEasing)) + fadeOut(tween(140))
            ) {
                bannerMsg?.let { msg ->
                    val isErr = ttsError != null || msg.contains("Failed", ignoreCase = true)
                    Surface(
                        shape = RoundedCornerShape(Radius.md),
                        color = if (isErr) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = Spacing.md, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isErr) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = {
                                    viewModel.clearTtsError()
                                    viewModel.clearActionMessage()
                                },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(Icons.Outlined.Close, contentDescription = "Dismiss", modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }

            // 1. Active Runtime Status Card
            val sttModelName = VoiceModelDefinition.PRESET_MODELS
                .firstOrNull { it.id == settings.activeSttModelId }?.name ?: settings.activeSttModelId
            val ttsModelName = VoiceModelDefinition.PRESET_MODELS
                .firstOrNull { it.id == settings.activeTtsModelId }?.name ?: settings.activeTtsModelId

            Card(
                colors = CardDefaults.cardColors(containerColor = cardBg),
                border = BorderStroke(1.dp, cardBorderColor),
                shape = RoundedCornerShape(Radius.lg),
                modifier = Modifier
                    .fillMaxWidth()
                    .sectionEntrance(index = 0)
            ) {
                Column(
                    modifier = Modifier.padding(Spacing.md),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    RuntimeEngineRow(
                        label = "Input (STT)",
                        value = when (settings.sttEngine) {
                            SttEngineType.SYSTEM -> "System"
                            SttEngineType.AI_MODEL -> sttModelName
                            else -> settings.sttEngine.label
                        },
                        statusText = when (sttLoadState) {
                            is VoiceEngineLoadState.Loaded -> "RAM Loaded"
                            is VoiceEngineLoadState.Loading -> "Loading…"
                            is VoiceEngineLoadState.Error -> "Error"
                            VoiceEngineLoadState.Unloaded -> if (settings.sttEngine == SttEngineType.AI_MODEL) {
                                if (viewModel.modelManager.isModelDownloaded(settings.activeSttModelId)) "Ready" else "Not Downloaded"
                            } else "Active"
                        },
                        showLoadToggle = settings.sttEngine == SttEngineType.AI_MODEL &&
                            viewModel.modelManager.isModelDownloaded(settings.activeSttModelId),
                        isLoaded = sttLoadState is VoiceEngineLoadState.Loaded,
                        isLoading = sttLoadState is VoiceEngineLoadState.Loading,
                        onLoad = { viewModel.loadSttModel(settings.activeSttModelId) },
                        onUnload = { viewModel.unloadSttModel() }
                    )

                    HorizontalDivider(color = cardBorderColor.copy(alpha = 0.45f), thickness = 0.7.dp)

                    RuntimeEngineRow(
                        label = "Output (TTS)",
                        value = when (settings.ttsEngine) {
                            TtsEngineType.SYSTEM -> "System"
                            TtsEngineType.AI_MODEL -> ttsModelName
                            else -> settings.ttsEngine.label
                        },
                        statusText = when (ttsLoadState) {
                            is VoiceEngineLoadState.Loaded -> "RAM Loaded"
                            is VoiceEngineLoadState.Loading -> "Loading…"
                            is VoiceEngineLoadState.Error -> "Error"
                            VoiceEngineLoadState.Unloaded -> if (settings.ttsEngine == TtsEngineType.AI_MODEL) {
                                if (viewModel.modelManager.isModelDownloaded(settings.activeTtsModelId)) "Ready" else "Not Downloaded"
                            } else "Active"
                        },
                        showLoadToggle = settings.ttsEngine == TtsEngineType.AI_MODEL &&
                            viewModel.modelManager.isModelDownloaded(settings.activeTtsModelId),
                        isLoaded = ttsLoadState is VoiceEngineLoadState.Loaded,
                        isLoading = ttsLoadState is VoiceEngineLoadState.Loading,
                        onLoad = { viewModel.loadTtsModel(settings.activeTtsModelId) },
                        onUnload = { viewModel.unloadTtsModel() }
                    )
                }
            }

            // 2. Navigation Menu Card (4 Dedicated Sub-Screens)
            Surface(
                shape = RoundedCornerShape(Radius.lg),
                color = cardBg,
                border = BorderStroke(1.dp, cardBorderColor),
                modifier = Modifier
                    .fillMaxWidth()
                    .sectionEntrance(index = 1)
            ) {
                Column(modifier = Modifier.padding(vertical = 4.dp)) {
                    VoiceNavRow(
                        icon = Icons.Outlined.Mic,
                        iconTint = Color(0xFF06B6D4),
                        title = "Speech-to-Text Models",
                        badge = if (settings.sttEngine == SttEngineType.AI_MODEL) sttModelName else settings.sttEngine.label,
                        onClick = onOpenSttModels
                    )
                    HorizontalDivider(
                        modifier = Modifier.padding(start = 66.dp, end = 16.dp),
                        thickness = 0.6.dp,
                        color = cardBorderColor.copy(alpha = 0.5f)
                    )
                    VoiceNavRow(
                        icon = Icons.Outlined.RecordVoiceOver,
                        iconTint = Color(0xFF8B5CF6),
                        title = "Text-to-Speech Voices",
                        badge = if (settings.ttsEngine == TtsEngineType.AI_MODEL) ttsModelName else settings.ttsEngine.label,
                        onClick = onOpenTtsVoices
                    )
                    HorizontalDivider(
                        modifier = Modifier.padding(start = 66.dp, end = 16.dp),
                        thickness = 0.6.dp,
                        color = cardBorderColor.copy(alpha = 0.5f)
                    )
                    VoiceNavRow(
                        icon = Icons.Outlined.Cloud,
                        iconTint = Color(0xFF3B82F6),
                        title = "Cloud Speech APIs",
                        badge = if (settings.sttEngine.isCloud || settings.ttsEngine.isCloud) "Active" else "APIs",
                        onClick = onOpenCloudApis
                    )
                    HorizontalDivider(
                        modifier = Modifier.padding(start = 66.dp, end = 16.dp),
                        thickness = 0.6.dp,
                        color = cardBorderColor.copy(alpha = 0.5f)
                    )
                    VoiceNavRow(
                        icon = Icons.Outlined.Tune,
                        iconTint = Color(0xFF10B981),
                        title = "Audio & Playback Tuning",
                        badge = String.format(Locale.US, "%.1fx", settings.speechRate),
                        onClick = onOpenTuning
                    )
                }
            }

            // 3. Compact Live Speech Tester
            val isProcessing = sttSessionState is SttSessionState.Processing
            Card(
                colors = CardDefaults.cardColors(containerColor = cardBg),
                border = BorderStroke(1.dp, cardBorderColor),
                shape = RoundedCornerShape(Radius.lg),
                modifier = Modifier
                    .fillMaxWidth()
                    .sectionEntrance(index = 2)
            ) {
                Column(
                    modifier = Modifier.padding(Spacing.md),
                    verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.GraphicEq,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "Live Tester",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                        )
                    }

                    AnimatedVisibility(
                        visible = isListening || isProcessing,
                        enter = expandVertically(tween(220, easing = FastOutSlowInEasing)) + fadeIn(tween(180)),
                        exit = shrinkVertically(tween(180, easing = FastOutSlowInEasing)) + fadeOut(tween(140))
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val status = when (val s = sttSessionState) {
                                    is SttSessionState.Listening -> "${s.engineLabel} · ${s.elapsedMs / 1000L}s"
                                    is SttSessionState.Processing -> s.engineLabel
                                    SttSessionState.Idle -> "Listening…"
                                }
                                Text(
                                    text = status,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                TextButton(onClick = { viewModel.cancelTestMic() }) {
                                    Text("Cancel")
                                }
                            }
                            if (isProcessing) {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            } else {
                                AudioWaveformVisualizer(
                                    audioLevel = audioLevel,
                                    barCount = 28,
                                    maxHeight = 32.dp,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }

                    if (testTranscript.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(Radius.md),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = testTranscript,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }

                    if (!testSttError.isNullOrBlank()) {
                        Text(
                            text = testSttError!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }

                    OutlinedTextField(
                        value = testPhrase,
                        onValueChange = { testPhrase = it },
                        placeholder = { Text("Sample phrase (optional)") },
                        singleLine = true,
                        shape = RoundedCornerShape(Radius.md),
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                    ) {
                        FilledTonalButton(
                            onClick = { triggerMicTest() },
                            enabled = !isProcessing,
                            shape = RoundedCornerShape(Radius.md),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = if (isListening) Icons.Outlined.Stop else Icons.Outlined.Mic,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(if (isListening) "Stop Mic" else "Test Mic")
                        }

                        Button(
                            onClick = { viewModel.testVoice(testPhrase) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isSpeaking) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                            ),
                            shape = RoundedCornerShape(Radius.md),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = if (isSpeaking) Icons.Outlined.Stop else Icons.Outlined.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier
                                    .size(18.dp)
                                    .then(if (isSpeaking) Modifier.neuronPulse(enabled = true) else Modifier)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(if (isSpeaking) "Stop" else "Test Voice")
                        }
                    }

                    if (isSpeaking) {
                        Text(
                            text = activeTtsEngineLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            Spacer(Modifier.height(Spacing.lg))
        }
    }
}

@Composable
private fun RuntimeEngineRow(
    label: String,
    value: String,
    statusText: String,
    showLoadToggle: Boolean,
    isLoaded: Boolean,
    isLoading: Boolean,
    onLoad: () -> Unit,
    onUnload: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = statusText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (showLoadToggle) {
            if (isLoading) {
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            } else if (isLoaded) {
                OutlinedButton(onClick = onUnload, shape = RoundedCornerShape(10.dp)) {
                    Text("Unload")
                }
            } else {
                FilledTonalButton(onClick = onLoad, shape = RoundedCornerShape(10.dp)) {
                    Text("Load")
                }
            }
        }
    }
}

@Composable
private fun VoiceNavRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    badge: String,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 58.dp)
            .pressScale(interaction, pressedScale = 0.985f)
            .clickable(
                interactionSource = interaction,
                indication = LocalIndication.current,
                onClick = onClick
            )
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
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium, fontSize = 15.sp),
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = badge,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.width(4.dp))
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
private fun VoiceFallbackCard(
    notice: VoiceFallbackNotice,
    onDismiss: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(Radius.md),
        color = MaterialTheme.colorScheme.secondaryContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = Spacing.md, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            Icon(
                imageVector = Icons.Outlined.WarningAmber,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Fallback to System Engine",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold)
                )
                Text(
                    text = notice.bannerMessage,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                Icon(Icons.Outlined.Close, contentDescription = "Dismiss", modifier = Modifier.size(16.dp))
            }
        }
    }
}
