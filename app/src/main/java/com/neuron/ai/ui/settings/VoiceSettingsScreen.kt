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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.neuron.ai.core.voice.SttEngineType
import com.neuron.ai.core.voice.TtsEngineType
import com.neuron.ai.core.voice.VoiceModelCategory
import com.neuron.ai.core.voice.VoiceModelDefinition
import com.neuron.ai.core.voice.VoiceModelStatus
import com.neuron.ai.di.AppContainer
import com.neuron.ai.ui.theme.LocalAppDarkMode
import com.neuron.ai.ui.theme.MinTouchTarget
import com.neuron.ai.ui.theme.Radius
import com.neuron.ai.ui.theme.Spacing
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceSettingsScreen(
    container: AppContainer,
    onBack: () -> Unit
) {
    val viewModel: VoiceSettingsViewModel = viewModel(
        factory = VoiceSettingsViewModelFactory(container)
    )

    val settings by viewModel.voiceSettings.collectAsStateWithLifecycle()
    val modelStatuses by viewModel.modelStatuses.collectAsStateWithLifecycle()
    val isSpeaking by viewModel.isSpeaking.collectAsStateWithLifecycle()
    val availableVoices by viewModel.availableVoices.collectAsStateWithLifecycle()

    val isDark = LocalAppDarkMode.current
    val screenBg = if (isDark) {
        MaterialTheme.colorScheme.background
    } else {
        MaterialTheme.colorScheme.surfaceContainer
    }
    val cardBg = MaterialTheme.colorScheme.surface
    val cardBorderColor = MaterialTheme.colorScheme.outline

    var selectedTab by rememberSaveable { mutableIntStateOf(0) } // 0 = Local, 1 = Cloud

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(screenBg)
            .systemBarsPadding()
    ) {
        TopAppBar(
            title = {
                Text(
                    text = "Voice & Speech",
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 20.sp
                    ),
                    color = MaterialTheme.colorScheme.onSurface
                )
            },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                        contentDescription = "Back",
                        tint = MaterialTheme.colorScheme.onSurface
                    )
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = screenBg,
                scrolledContainerColor = screenBg
            )
        )

        HorizontalDivider(
            color = cardBorderColor.copy(alpha = 0.6f),
            thickness = 0.8.dp
        )

        // Local / Cloud Tab Row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg, vertical = Spacing.md),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            val tabs = listOf(
                "On-Device" to Icons.Outlined.PhoneAndroid,
                "Cloud" to Icons.Outlined.Cloud
            )
            tabs.forEachIndexed { index, (title, icon) ->
                val isSelected = selectedTab == index
                Card(
                    onClick = { selectedTab = index },
                    modifier = Modifier.weight(1f),
                    colors = CardDefaults.cardColors(
                        containerColor = if (isSelected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
                        }
                    ),
                    border = BorderStroke(
                        width = if (isSelected) 1.5.dp else 1.dp,
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
                        } else {
                            cardBorderColor
                        }
                    ),
                    shape = RoundedCornerShape(Radius.md),
                    elevation = CardDefaults.cardElevation(
                        defaultElevation = if (isSelected) 2.dp else 0.dp
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.md, vertical = Spacing.md),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = if (isSelected) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(Spacing.sm))
                        Text(
                            text = title,
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                            ),
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Spacing.lg, vertical = Spacing.sm),
            verticalArrangement = Arrangement.spacedBy(Spacing.lg)
        ) {
            if (selectedTab == 1) {
                Surface(
                    shape = RoundedCornerShape(Radius.md),
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
                    border = BorderStroke(1.dp, cardBorderColor),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Cloud speech providers require API integration and are coming in a future release. On-device System and AI voice engines remain active.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(Spacing.md)
                    )
                }
            }

            // =================================================================
            // Section 1: Speech-To-Text (STT) - Voice Input
            // =================================================================
            VoiceSectionHeader(
                icon = Icons.Outlined.Mic,
                title = "Speech to Text (Voice Input)",
                subtitle = if (selectedTab == 0) {
                    "Choose Android's built-in speech recognizer or an offline Whisper model."
                } else {
                    "Cloud transcription providers (preview)."
                }
            )

            Card(
                colors = CardDefaults.cardColors(containerColor = cardBg),
                border = BorderStroke(1.dp, cardBorderColor),
                shape = RoundedCornerShape(Radius.lg),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(Spacing.lg)) {
                    Text(
                        text = "Voice Input Engine",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(Spacing.sm))

                    if (selectedTab == 0) {
                        EngineOptionRow(
                            title = "System Speech Recognizer",
                            subtitle = "Android default recognition. Instant, battery-efficient, no download needed.",
                            selected = settings.sttEngine == SttEngineType.SYSTEM,
                            onSelect = { viewModel.setSttEngine(SttEngineType.SYSTEM) }
                        )

                        Spacer(Modifier.height(Spacing.sm))

                        EngineOptionRow(
                            title = "Whisper AI Model",
                            subtitle = "On-device neural speech recognition. High accuracy, private, works offline.",
                            selected = settings.sttEngine == SttEngineType.AI_MODEL,
                            onSelect = { viewModel.setSttEngine(SttEngineType.AI_MODEL) }
                        )
                    } else {
                        EngineOptionRow(
                            title = "Google Cloud Speech-to-Text",
                            subtitle = "Enterprise-grade cloud speech recognition with multi-language support.",
                            selected = false,
                            enabled = false,
                            badgeText = "Coming soon",
                            onSelect = {}
                        )

                        Spacer(Modifier.height(Spacing.sm))

                        EngineOptionRow(
                            title = "Microsoft Azure Speech-to-Text",
                            subtitle = "Real-time transcription with custom models and speaker diarization.",
                            selected = false,
                            enabled = false,
                            badgeText = "Coming soon",
                            onSelect = {}
                        )

                        Spacer(Modifier.height(Spacing.sm))

                        EngineOptionRow(
                            title = "Amazon AWS Transcribe",
                            subtitle = "Scalable cloud transcription with real-time streaming support.",
                            selected = false,
                            enabled = false,
                            badgeText = "Coming soon",
                            onSelect = {}
                        )

                        Spacer(Modifier.height(Spacing.sm))

                        EngineOptionRow(
                            title = "OpenAI Whisper API",
                            subtitle = "OpenAI's hosted Whisper model for cloud transcription.",
                            selected = false,
                            enabled = false,
                            badgeText = "Coming soon",
                            onSelect = {}
                        )

                        Spacer(Modifier.height(Spacing.sm))

                        EngineOptionRow(
                            title = "Custom STT API Endpoint",
                            subtitle = "Use your own speech-to-text API endpoint with custom headers and auth.",
                            selected = false,
                            enabled = false,
                            badgeText = "Coming soon",
                            onSelect = {}
                        )
                    }
                }
            }

            if (selectedTab == 0) {
                Text(
                    text = "Downloadable STT AI Models",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                VoiceModelDefinition.PRESET_MODELS.filter { it.category == VoiceModelCategory.STT }.forEach { model ->
                    VoiceModelDownloadCard(
                        model = model,
                        status = modelStatuses[model.id] ?: VoiceModelStatus.NotDownloaded,
                        isActive = settings.sttEngine == SttEngineType.AI_MODEL && settings.activeSttModelId == model.id,
                        cardBg = cardBg,
                        cardBorderColor = cardBorderColor,
                        onDownload = { viewModel.downloadModel(model) },
                        onCancel = { viewModel.cancelDownload(model) },
                        onDelete = { viewModel.deleteModel(model) },
                        onSelectActive = {
                            viewModel.setActiveSttModel(model.id)
                            viewModel.setSttEngine(SttEngineType.AI_MODEL)
                        }
                    )
                }
            }

            Spacer(Modifier.height(Spacing.sm))

            // =================================================================
            // Section 2: Text-To-Speech (TTS) - Read Aloud
            // =================================================================
            VoiceSectionHeader(
                icon = Icons.Outlined.VolumeUp,
                title = "Text to Speech (Read Aloud)",
                subtitle = if (selectedTab == 0) {
                    "Choose your TTS engine to read AI responses aloud, or download neural voice packs."
                } else {
                    "Cloud voice synthesis providers (preview)."
                }
            )

            Card(
                colors = CardDefaults.cardColors(containerColor = cardBg),
                border = BorderStroke(1.dp, cardBorderColor),
                shape = RoundedCornerShape(Radius.lg),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(Spacing.lg)) {
                    Text(
                        text = "Read Aloud Engine",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(Spacing.sm))

                    if (selectedTab == 0) {
                        EngineOptionRow(
                            title = "System Text-to-Speech",
                            subtitle = "Uses Android's installed TTS voices (Google / Samsung / OEM).",
                            selected = settings.ttsEngine == TtsEngineType.SYSTEM,
                            onSelect = { viewModel.setTtsEngine(TtsEngineType.SYSTEM) }
                        )

                        Spacer(Modifier.height(Spacing.sm))

                        EngineOptionRow(
                            title = "Neural AI Voice Model",
                            subtitle = "High-fidelity on-device voice synthesis with natural human prosody.",
                            selected = settings.ttsEngine == TtsEngineType.AI_MODEL,
                            onSelect = { viewModel.setTtsEngine(TtsEngineType.AI_MODEL) }
                        )

                        if (settings.ttsEngine == TtsEngineType.AI_MODEL) {
                            Spacer(Modifier.height(Spacing.sm))
                            Surface(
                                shape = RoundedCornerShape(Radius.sm),
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.1f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Check,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(Spacing.sm))
                                    Text(
                                        text = if (settings.activeTtsModelId == "kokoro-tts-82m") {
                                            "Kokoro Studio Neural Female Persona Active"
                                        } else {
                                            "Piper Natural Crisp Male Persona Active"
                                        },
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        } else {
                            val topVoices = availableVoices.take(8)
                            if (topVoices.isNotEmpty()) {
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    text = "Installed Device Voice",
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(Modifier.height(Spacing.xs))
                                LazyRow(
                                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    item(key = "default-voice") {
                                        FilterChip(
                                            selected = settings.activeVoiceName == null,
                                            onClick = { viewModel.setActiveVoiceName(null) },
                                            label = { Text("Default") }
                                        )
                                    }
                                    items(topVoices, key = { it.name }) { voice ->
                                        val isSelected = settings.activeVoiceName == voice.name
                                        val displayLabel = voice.name
                                            .substringAfterLast("-")
                                            .ifBlank { voice.name.takeLast(8) }
                                        FilterChip(
                                            selected = isSelected,
                                            onClick = { viewModel.setActiveVoiceName(voice.name) },
                                            label = { Text(displayLabel) }
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        EngineOptionRow(
                            title = "Google Cloud Text-to-Speech",
                            subtitle = "Natural-sounding voices with WaveNet and Neural2 models in 40+ languages.",
                            selected = false,
                            enabled = false,
                            badgeText = "Coming soon",
                            onSelect = {}
                        )

                        Spacer(Modifier.height(Spacing.sm))

                        EngineOptionRow(
                            title = "Microsoft Azure Text-to-Speech",
                            subtitle = "Neural voices with custom voice models and real-time streaming.",
                            selected = false,
                            enabled = false,
                            badgeText = "Coming soon",
                            onSelect = {}
                        )

                        Spacer(Modifier.height(Spacing.sm))

                        EngineOptionRow(
                            title = "Amazon AWS Polly",
                            subtitle = "Life-like neural voices with real-time streaming and SSML support.",
                            selected = false,
                            enabled = false,
                            badgeText = "Coming soon",
                            onSelect = {}
                        )

                        Spacer(Modifier.height(Spacing.sm))

                        EngineOptionRow(
                            title = "OpenAI TTS API",
                            subtitle = "OpenAI's hosted TTS models with expressive voices.",
                            selected = false,
                            enabled = false,
                            badgeText = "Coming soon",
                            onSelect = {}
                        )

                        Spacer(Modifier.height(Spacing.sm))

                        EngineOptionRow(
                            title = "Custom TTS API Endpoint",
                            subtitle = "Use your own text-to-speech API endpoint with custom headers and auth.",
                            selected = false,
                            enabled = false,
                            badgeText = "Coming soon",
                            onSelect = {}
                        )
                    }

                    Spacer(Modifier.height(Spacing.lg))
                    HorizontalDivider(color = cardBorderColor.copy(alpha = 0.5f), thickness = 0.8.dp)
                    Spacer(Modifier.height(Spacing.lg))

                    // Speech Rate Slider
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Speech Rate",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = String.format(Locale.US, "%.2fx", settings.speechRate),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Slider(
                        value = settings.speechRate,
                        onValueChange = { viewModel.setSpeechRate(it) },
                        valueRange = 0.75f..1.5f,
                        steps = 5
                    )

                    Spacer(Modifier.height(Spacing.sm))

                    // Speech Pitch Slider
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Voice Pitch",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = String.format(Locale.US, "%.2fx", settings.speechPitch),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Slider(
                        value = settings.speechPitch,
                        onValueChange = { viewModel.setSpeechPitch(it) },
                        valueRange = 0.8f..1.2f,
                        steps = 4
                    )

                    Spacer(Modifier.height(Spacing.md))

                    // Test Voice Button
                    Button(
                        onClick = { viewModel.testVoice() },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isSpeaking) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                        ),
                        shape = RoundedCornerShape(Radius.md),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(
                            imageVector = if (isSpeaking) Icons.Outlined.Stop else Icons.Outlined.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.width(Spacing.sm))
                        Text(if (isSpeaking) "Stop Speaking" else "Test Voice Playback")
                    }
                }
            }

            if (selectedTab == 0) {
                Text(
                    text = "Downloadable TTS AI Voice Models",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                VoiceModelDefinition.PRESET_MODELS.filter { it.category == VoiceModelCategory.TTS }.forEach { model ->
                    VoiceModelDownloadCard(
                        model = model,
                        status = modelStatuses[model.id] ?: VoiceModelStatus.NotDownloaded,
                        isActive = settings.ttsEngine == TtsEngineType.AI_MODEL && settings.activeTtsModelId == model.id,
                        cardBg = cardBg,
                        cardBorderColor = cardBorderColor,
                        onDownload = { viewModel.downloadModel(model) },
                        onCancel = { viewModel.cancelDownload(model) },
                        onDelete = { viewModel.deleteModel(model) },
                        onSelectActive = {
                            viewModel.setActiveTtsModel(model.id)
                            viewModel.setTtsEngine(TtsEngineType.AI_MODEL)
                        }
                    )
                }
            }

            Spacer(Modifier.height(Spacing.xl))
        }
    }
}

@Composable
private fun VoiceSectionHeader(
    icon: ImageVector,
    title: String,
    subtitle: String
) {
    Column {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp)
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        Spacer(Modifier.height(Spacing.xs))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun EngineOptionRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    enabled: Boolean = true,
    badgeText: String? = null,
    onSelect: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radius.md))
            .clickable(enabled = enabled, onClick = onSelect)
            .alpha(if (enabled) 1f else 0.6f)
            .padding(Spacing.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(
            selected = selected,
            enabled = enabled,
            onClick = if (enabled) onSelect else null
        )
        Spacer(Modifier.width(Spacing.sm))
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (badgeText != null) {
                    Surface(
                        shape = RoundedCornerShape(Radius.sm),
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Text(
                            text = badgeText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun VoiceModelDownloadCard(
    model: VoiceModelDefinition,
    status: VoiceModelStatus,
    isActive: Boolean,
    cardBg: Color,
    cardBorderColor: Color,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
    onSelectActive: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = cardBg),
        border = BorderStroke(
            width = if (isActive) 1.5.dp else 1.dp,
            color = if (isActive) MaterialTheme.colorScheme.primary else cardBorderColor
        ),
        shape = RoundedCornerShape(Radius.lg),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(Spacing.lg)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = model.name,
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 15.sp
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (isActive) {
                            Spacer(Modifier.width(Spacing.sm))
                            Surface(
                                shape = RoundedCornerShape(Radius.sm),
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
                            ) {
                                Text(
                                    text = "Active",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 11.sp
                                    ),
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "${model.formattedSize} • ${model.description}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(Modifier.height(Spacing.md))

            when (status) {
                is VoiceModelStatus.NotDownloaded -> {
                    FilledTonalButton(
                        onClick = onDownload,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Download,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(Spacing.sm))
                        Text("Download Model (${model.formattedSize})")
                    }
                }

                is VoiceModelStatus.Downloading -> {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Downloading… ${status.progressPercent}%",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                color = MaterialTheme.colorScheme.primary
                            )
                            IconButton(
                                onClick = onCancel,
                                modifier = Modifier.size(MinTouchTarget)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = "Cancel download",
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        LinearProgressIndicator(
                            progress = { status.progressPercent / 100f },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp))
                        )
                    }
                }

                is VoiceModelStatus.Downloaded -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (!isActive) {
                            Button(
                                onClick = onSelectActive,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text("Use This Model")
                            }
                        } else {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                                modifier = Modifier.weight(1f)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 10.dp),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Check,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = "In Use (Active Profile)",
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }

                        OutlinedButton(
                            onClick = onDelete,
                            shape = RoundedCornerShape(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Delete,
                                contentDescription = "Delete model",
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                is VoiceModelStatus.Error -> {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Error: ${status.message}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                        FilledTonalButton(
                            onClick = onDownload,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Retry Download")
                        }
                    }
                }
            }
        }
    }
}
