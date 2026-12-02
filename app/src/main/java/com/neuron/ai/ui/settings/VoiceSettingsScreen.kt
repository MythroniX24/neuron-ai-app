package com.neuron.ai.ui.settings

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.neuron.ai.core.voice.CloudSttConfig
import com.neuron.ai.core.voice.CloudTtsConfig
import com.neuron.ai.core.voice.KokoroSpeakers
import com.neuron.ai.core.voice.SttEngineType
import com.neuron.ai.core.voice.SttSessionState
import com.neuron.ai.core.voice.TtsEngineType
import com.neuron.ai.core.voice.VoiceEngineLoadState
import com.neuron.ai.core.voice.VoiceFallbackNotice
import com.neuron.ai.core.voice.VoiceLanguages
import com.neuron.ai.core.voice.VoiceModelCategory
import com.neuron.ai.core.voice.VoiceModelDefinition
import com.neuron.ai.core.voice.VoiceModelStatus
import com.neuron.ai.core.voice.VoiceSettings
import com.neuron.ai.di.AppContainer
import com.neuron.ai.ui.components.AudioWaveformVisualizer
import com.neuron.ai.ui.theme.LocalAppDarkMode
import com.neuron.ai.ui.theme.MinTouchTarget
import com.neuron.ai.ui.theme.Radius
import com.neuron.ai.ui.theme.Spacing
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun VoiceSettingsScreen(
    container: AppContainer,
    onBack: () -> Unit
) {
    val viewModel: VoiceSettingsViewModel = viewModel(
        factory = VoiceSettingsViewModelFactory(container)
    )
    val context = LocalContext.current

    val settings by viewModel.voiceSettings.collectAsStateWithLifecycle()
    val modelStatuses by viewModel.modelStatuses.collectAsStateWithLifecycle()
    val cloudKeyVersion by viewModel.cloudKeyVersion.collectAsStateWithLifecycle()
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
    val availableVoices by viewModel.availableVoices.collectAsStateWithLifecycle()
    val testTranscript by viewModel.testTranscript.collectAsStateWithLifecycle()
    val testSttError by viewModel.testSttError.collectAsStateWithLifecycle()
    val actionStatusMessage by viewModel.actionStatusMessage.collectAsStateWithLifecycle()

    val isDark = LocalAppDarkMode.current
    val screenBg = if (isDark) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.surfaceContainer
    val cardBg = MaterialTheme.colorScheme.surface
    val cardBorderColor = MaterialTheme.colorScheme.outline

    // Start on Cloud tab if user currently has Cloud selected for either STT or TTS
    var selectedTab by rememberSaveable {
        mutableIntStateOf(if (settings.sttEngine.isCloud || settings.ttsEngine.isCloud) 1 else 0)
    }

    var testVoicePhrase by rememberSaveable { mutableStateOf("") }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.startTestMic()
        } else {
            android.widget.Toast.makeText(
                context,
                "Microphone permission required to test speech recognition",
                android.widget.Toast.LENGTH_SHORT
            ).show()
        }
    }

    fun triggerTestMic() {
        if (isListening || sttSessionState is SttSessionState.Processing) {
            viewModel.finishTestMic()
            return
        }
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            viewModel.startTestMic()
        } else {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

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
                Column {
                    Text(
                        text = "Voice & Speech",
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 20.sp
                        ),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Mic: ${settings.sttEngine.label} · Voice: ${settings.ttsEngine.label}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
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
            color = cardBorderColor.copy(alpha = 0.5f),
            thickness = 0.8.dp
        )

        // Local vs Cloud Segmented Tab Switcher
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg, vertical = Spacing.md),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            val tabs = listOf(
                Triple("Local (On-Device)", Icons.Outlined.PhoneAndroid, "Offline & System"),
                Triple("Cloud (APIs)", Icons.Outlined.Cloud, "Pre-made & Custom")
            )
            tabs.forEachIndexed { index, (title, icon, sub) ->
                val isSelected = selectedTab == index
                Card(
                    onClick = { selectedTab = index },
                    modifier = Modifier.weight(1f),
                    colors = CardDefaults.cardColors(
                        containerColor = if (isSelected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            cardBg
                        }
                    ),
                    border = BorderStroke(
                        width = if (isSelected) 1.5.dp else 1.dp,
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)
                        } else {
                            cardBorderColor.copy(alpha = 0.7f)
                        }
                    ),
                    shape = RoundedCornerShape(Radius.md),
                    elevation = CardDefaults.cardElevation(defaultElevation = if (isSelected) 2.dp else 0.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Spacing.md, vertical = 12.dp),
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
                        Column {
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
                            Text(
                                text = sub,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.75f)
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Spacing.lg, vertical = Spacing.xs),
            verticalArrangement = Arrangement.spacedBy(Spacing.lg)
        ) {
            // Visible Fallback Notification Banner whenever an engine fell back to System
            val activeFallback: VoiceFallbackNotice? = sttFallbackNotice ?: ttsFallbackNotice
            AnimatedVisibility(
                visible = activeFallback != null,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                activeFallback?.let { notice ->
                    FallbackNoticeBanner(
                        notice = notice,
                        onDismiss = { viewModel.clearFallbackNotices() }
                    )
                }
            }

            // Visible transient feedback banner (Model loaded / API saved / TTS error)
            val feedbackBanner = ttsError ?: actionStatusMessage
            AnimatedVisibility(visible = feedbackBanner != null) {
                feedbackBanner?.let { msg ->
                    val isError = ttsError != null || msg.contains("Failed", ignoreCase = true)
                    Surface(
                        shape = RoundedCornerShape(Radius.md),
                        color = if (isError) {
                            MaterialTheme.colorScheme.errorContainer
                        } else {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.75f)
                        },
                        border = BorderStroke(1.dp, cardBorderColor.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = Spacing.md, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                color = if (isError) {
                                    MaterialTheme.colorScheme.onErrorContainer
                                } else {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                },
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = {
                                    viewModel.clearTtsError()
                                    viewModel.clearActionMessage()
                                },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = "Dismiss",
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Active Engine & Loaded Models Overview Card (always visible)
            ActiveSpeechRuntimeCard(
                settings = settings,
                sttLoadState = sttLoadState,
                ttsLoadState = ttsLoadState,
                cardBg = cardBg,
                cardBorderColor = cardBorderColor,
                onUnloadStt = { viewModel.unloadSttModel() },
                onUnloadTts = { viewModel.unloadTtsModel() },
                onLoadActiveStt = { viewModel.loadSttModel(settings.activeSttModelId) },
                onLoadActiveTts = { viewModel.loadTtsModel(settings.activeTtsModelId) },
                isSttModelDownloaded = viewModel.modelManager.isModelDownloaded(settings.activeSttModelId),
                isTtsModelDownloaded = viewModel.modelManager.isModelDownloaded(settings.activeTtsModelId)
            )

            // Interactive Voice & Mic Test Lab (works with whichever Local or Cloud engine is active!)
            LiveSpeechTestLabCard(
                settings = settings,
                isListening = isListening,
                sttSessionState = sttSessionState,
                audioLevel = audioLevel,
                testTranscript = testTranscript,
                testSttError = testSttError,
                isSpeaking = isSpeaking,
                activeTtsEngineLabel = activeTtsEngineLabel,
                testVoicePhrase = testVoicePhrase,
                onTestVoicePhraseChange = { testVoicePhrase = it },
                onToggleMicTest = { triggerTestMic() },
                onCancelMicTest = { viewModel.cancelTestMic() },
                onTestVoice = { viewModel.testVoice(testVoicePhrase) },
                cardBg = cardBg,
                cardBorderColor = cardBorderColor
            )

            if (selectedTab == 0) {
                // =============================================================
                // TAB 0: LOCAL (ON-DEVICE SYSTEM + DOWNLOADABLE NEURAL MODELS)
                // =============================================================
                LocalVoiceSettingsContent(
                    settings = settings,
                    modelStatuses = modelStatuses,
                    sttLoadState = sttLoadState,
                    ttsLoadState = ttsLoadState,
                    availableVoices = availableVoices,
                    cardBg = cardBg,
                    cardBorderColor = cardBorderColor,
                    viewModel = viewModel
                )
            } else {
                // =============================================================
                // TAB 1: CLOUD (PRE-MADE APIS + CUSTOM ENDPOINTS)
                // =============================================================
                CloudVoiceSettingsContent(
                    settings = settings,
                    cloudKeyVersion = cloudKeyVersion,
                    cardBg = cardBg,
                    cardBorderColor = cardBorderColor,
                    viewModel = viewModel
                )
            }

            // Global Speech Controls (Shared across Local & Cloud)
            SharedBehaviorAndPlaybackCard(
                settings = settings,
                cardBg = cardBg,
                cardBorderColor = cardBorderColor,
                viewModel = viewModel
            )

            Spacer(Modifier.height(Spacing.xl))
        }
    }
}

@Composable
private fun FallbackNoticeBanner(
    notice: VoiceFallbackNotice,
    onDismiss: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(Radius.md),
        color = MaterialTheme.colorScheme.secondaryContainer,
        border = BorderStroke(1.2.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = Spacing.md, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            Icon(
                imageVector = Icons.Outlined.WarningAmber,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Switched to System Engine (Fallback)",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
                Text(
                    text = notice.bannerMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.9f)
                )
            }
            IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = "Dismiss fallback notice",
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
private fun ActiveSpeechRuntimeCard(
    settings: VoiceSettings,
    sttLoadState: VoiceEngineLoadState,
    ttsLoadState: VoiceEngineLoadState,
    cardBg: Color,
    cardBorderColor: Color,
    isSttModelDownloaded: Boolean,
    isTtsModelDownloaded: Boolean,
    onLoadActiveStt: () -> Unit,
    onUnloadStt: () -> Unit,
    onLoadActiveTts: () -> Unit,
    onUnloadTts: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = cardBg),
        border = BorderStroke(1.dp, cardBorderColor),
        shape = RoundedCornerShape(Radius.lg),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Memory,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = "Active Engines & Memory Status",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            RuntimeSlotRow(
                label = "Listen (STT)",
                engineName = settings.sttEngine.label,
                subDetail = when (settings.sttEngine) {
                    SttEngineType.AI_MODEL -> {
                        val modelName = VoiceModelDefinition.PRESET_MODELS
                            .firstOrNull { it.id == settings.activeSttModelId }?.name
                            ?: settings.activeSttModelId
                        when (sttLoadState) {
                            is VoiceEngineLoadState.Loaded -> "Loaded in RAM: ${sttLoadState.modelName} (${sttLoadState.loadTimeMs}ms)"
                            is VoiceEngineLoadState.Loading -> "Loading ${sttLoadState.modelName} into RAM…"
                            is VoiceEngineLoadState.Error -> "Load failed: ${sttLoadState.message}"
                            VoiceEngineLoadState.Unloaded -> if (isSttModelDownloaded) {
                                "Selected: $modelName · Ready to load"
                            } else {
                                "Selected: $modelName · Not downloaded (will fallback)"
                            }
                        }
                    }
                    SttEngineType.SYSTEM -> "Built-in Android OS speech recognition"
                    else -> "Cloud model: ${settings.effectiveCloudSttConfig(settings.sttEngine).model}"
                },
                showLoadAction = settings.sttEngine == SttEngineType.AI_MODEL && isSttModelDownloaded,
                isLoaded = sttLoadState is VoiceEngineLoadState.Loaded,
                isLoading = sttLoadState is VoiceEngineLoadState.Loading,
                onLoad = onLoadActiveStt,
                onUnload = onUnloadStt
            )

            HorizontalDivider(color = cardBorderColor.copy(alpha = 0.4f), thickness = 0.7.dp)

            RuntimeSlotRow(
                label = "Read Aloud (TTS)",
                engineName = settings.ttsEngine.label,
                subDetail = when (settings.ttsEngine) {
                    TtsEngineType.AI_MODEL -> {
                        val modelName = VoiceModelDefinition.PRESET_MODELS
                            .firstOrNull { it.id == settings.activeTtsModelId }?.name
                            ?: settings.activeTtsModelId
                        when (ttsLoadState) {
                            is VoiceEngineLoadState.Loaded -> "Loaded in RAM: ${ttsLoadState.modelName} (${ttsLoadState.loadTimeMs}ms)"
                            is VoiceEngineLoadState.Loading -> "Loading ${ttsLoadState.modelName} into RAM…"
                            is VoiceEngineLoadState.Error -> "Load failed: ${ttsLoadState.message}"
                            VoiceEngineLoadState.Unloaded -> if (isTtsModelDownloaded) {
                                "Selected: $modelName · Ready to load"
                            } else {
                                "Selected: $modelName · Not downloaded (will fallback)"
                            }
                        }
                    }
                    TtsEngineType.SYSTEM -> "Voice: ${settings.activeVoiceName ?: "Device Default"}"
                    else -> "Voice: ${settings.effectiveCloudTtsConfig(settings.ttsEngine).voiceId}"
                },
                showLoadAction = settings.ttsEngine == TtsEngineType.AI_MODEL && isTtsModelDownloaded,
                isLoaded = ttsLoadState is VoiceEngineLoadState.Loaded,
                isLoading = ttsLoadState is VoiceEngineLoadState.Loading,
                onLoad = onLoadActiveTts,
                onUnload = onUnloadTts
            )
        }
    }
}

@Composable
private fun RuntimeSlotRow(
    label: String,
    engineName: String,
    subDetail: String,
    showLoadAction: Boolean,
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
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "· $engineName",
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = subDetail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (showLoadAction) {
            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.dp
                )
            } else if (isLoaded) {
                OutlinedButton(
                    onClick = onUnload,
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("Unload", style = MaterialTheme.typography.labelMedium)
                }
            } else {
                FilledTonalButton(
                    onClick = onLoad,
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("Load", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun LiveSpeechTestLabCard(
    settings: VoiceSettings,
    isListening: Boolean,
    sttSessionState: SttSessionState,
    audioLevel: Float,
    testTranscript: String,
    testSttError: String?,
    isSpeaking: Boolean,
    activeTtsEngineLabel: String,
    testVoicePhrase: String,
    onTestVoicePhraseChange: (String) -> Unit,
    onToggleMicTest: () -> Unit,
    onCancelMicTest: () -> Unit,
    onTestVoice: () -> Unit,
    cardBg: Color,
    cardBorderColor: Color
) {
    val isProcessing = sttSessionState is SttSessionState.Processing
    Card(
        colors = CardDefaults.cardColors(containerColor = cardBg),
        border = BorderStroke(1.dp, cardBorderColor),
        shape = RoundedCornerShape(Radius.lg),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                Icon(
                    imageVector = Icons.Outlined.GraphicEq,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Column {
                    Text(
                        text = "Live Voice & Mic Tester",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Verify active ${settings.sttEngine.label} & ${settings.ttsEngine.label} right here.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Live Waveform when testing mic
            AnimatedVisibility(visible = isListening || isProcessing) {
                Surface(
                    shape = RoundedCornerShape(Radius.md),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(Spacing.md),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val label = when (val st = sttSessionState) {
                                is SttSessionState.Listening -> {
                                    val secs = st.elapsedMs / 1000L
                                    "${st.engineLabel} · ${secs}s"
                                }
                                is SttSessionState.Processing -> st.engineLabel
                                SttSessionState.Idle -> "Listening…"
                            }
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.primary
                            )
                            TextButton(onClick = onCancelMicTest) {
                                Text("Cancel")
                            }
                        }
                        if (isProcessing) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        } else {
                            AudioWaveformVisualizer(
                                audioLevel = audioLevel,
                                barCount = 28,
                                maxHeight = 36.dp,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }

            if (testTranscript.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(Radius.md),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(Spacing.md)) {
                        Text(
                            text = "Recognized Transcript:",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = testTranscript,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            if (!testSttError.isNullOrBlank()) {
                Text(
                    text = "Mic error: $testSttError",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            OutlinedTextField(
                value = testVoicePhrase,
                onValueChange = onTestVoicePhraseChange,
                label = { Text("Custom sample phrase (optional)") },
                placeholder = { Text("Leave blank to speak default neural sample…") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(Radius.md)
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                FilledTonalButton(
                    onClick = onToggleMicTest,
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
                    Text(if (isListening) "Finish Mic" else "Test Mic")
                }

                Button(
                    onClick = onTestVoice,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isSpeaking) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                    ),
                    shape = RoundedCornerShape(Radius.md),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = if (isSpeaking) Icons.Outlined.Stop else Icons.Outlined.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(if (isSpeaking) "Stop Voice" else "Test Voice")
                }
            }

            if (isSpeaking) {
                Text(
                    text = "Speaking via: $activeTtsEngineLabel",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LocalVoiceSettingsContent(
    settings: VoiceSettings,
    modelStatuses: Map<String, VoiceModelStatus>,
    sttLoadState: VoiceEngineLoadState,
    ttsLoadState: VoiceEngineLoadState,
    availableVoices: List<android.speech.tts.Voice>,
    cardBg: Color,
    cardBorderColor: Color,
    viewModel: VoiceSettingsViewModel
) {
    // =========================================================================
    // 1. Local Speech-To-Text (Listen)
    // =========================================================================
    VoiceSectionHeader(
        icon = Icons.Outlined.Mic,
        title = "Local Speech to Text (Listen)",
        subtitle = "Choose Android System speech recognizer or run Whisper / SenseVoice / Moonshine 100% offline."
    )

    Card(
        colors = CardDefaults.cardColors(containerColor = cardBg),
        border = BorderStroke(1.dp, cardBorderColor),
        shape = RoundedCornerShape(Radius.lg),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(Spacing.lg)) {
            EngineOptionRow(
                title = "System Speech Recognizer",
                subtitle = "Android's built-in voice input. Instant startup, zero extra RAM.",
                selected = settings.sttEngine == SttEngineType.SYSTEM,
                onSelect = { viewModel.setSttEngine(SttEngineType.SYSTEM) }
            )

            Spacer(Modifier.height(Spacing.sm))

            EngineOptionRow(
                title = "On-Device Neural AI (Sherpa-ONNX)",
                subtitle = "Runs downloaded Whisper, SenseVoice, or Moonshine locally from your microphone.",
                selected = settings.sttEngine == SttEngineType.AI_MODEL,
                badgeText = "Offline",
                onSelect = { viewModel.setSttEngine(SttEngineType.AI_MODEL) }
            )

            Spacer(Modifier.height(Spacing.md))
            HorizontalDivider(color = cardBorderColor.copy(alpha = 0.45f), thickness = 0.7.dp)
            Spacer(Modifier.height(Spacing.md))

            Text(
                text = "Speech Language",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.height(6.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(VoiceLanguages.OPTIONS, key = { it.first }) { (code, label) ->
                    FilterChip(
                        selected = settings.sttLanguage == code,
                        onClick = { viewModel.setSttLanguage(code) },
                        label = { Text(label) }
                    )
                }
            }
        }
    }

    Text(
        text = "On-Device STT Models (Download & Load)",
        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )

    VoiceModelDefinition.PRESET_MODELS
        .filter { it.category == VoiceModelCategory.STT }
        .forEach { model ->
            VoiceModelDownloadCard(
                model = model,
                status = modelStatuses[model.id] ?: VoiceModelStatus.NotDownloaded,
                isSelectedEngineModel = settings.sttEngine == SttEngineType.AI_MODEL && settings.activeSttModelId == model.id,
                loadState = sttLoadState,
                diskUsageLabel = viewModel.modelDiskUsageFormatted(model.id),
                cardBg = cardBg,
                cardBorderColor = cardBorderColor,
                onDownload = { viewModel.downloadModel(model) },
                onCancel = { viewModel.cancelDownload(model) },
                onDelete = { viewModel.deleteModel(model) },
                onLoadAndUse = { viewModel.loadSttModel(model.id) },
                onUnload = { viewModel.unloadSttModel() }
            )
        }

    Spacer(Modifier.height(Spacing.sm))

    // =========================================================================
    // 2. Local Text-To-Speech (Read Aloud)
    // =========================================================================
    VoiceSectionHeader(
        icon = Icons.Outlined.VolumeUp,
        title = "Local Text to Speech (Read Aloud)",
        subtitle = "Switch between Android OS TTS or download real neural Kokoro / Piper offline voice packs."
    )

    Card(
        colors = CardDefaults.cardColors(containerColor = cardBg),
        border = BorderStroke(1.dp, cardBorderColor),
        shape = RoundedCornerShape(Radius.lg),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(Spacing.lg)) {
            EngineOptionRow(
                title = "System Text-to-Speech",
                subtitle = "Uses Android's built-in TTS engine (Google / Samsung / OEM voices).",
                selected = settings.ttsEngine == TtsEngineType.SYSTEM,
                onSelect = { viewModel.setTtsEngine(TtsEngineType.SYSTEM) }
            )

            Spacer(Modifier.height(Spacing.sm))

            EngineOptionRow(
                title = "Neural AI Voice Engine (Sherpa-ONNX)",
                subtitle = "Native Kokoro-82M & Piper VITS waveform synthesis right on your CPU.",
                selected = settings.ttsEngine == TtsEngineType.AI_MODEL,
                badgeText = "Offline",
                onSelect = { viewModel.setTtsEngine(TtsEngineType.AI_MODEL) }
            )

            if (settings.ttsEngine == TtsEngineType.AI_MODEL && settings.activeTtsModelId == "kokoro-tts-82m") {
                Spacer(Modifier.height(Spacing.md))
                HorizontalDivider(color = cardBorderColor.copy(alpha = 0.45f), thickness = 0.7.dp)
                Spacer(Modifier.height(Spacing.md))
                Text(
                    text = "Kokoro-82M Speaker Character",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    KokoroSpeakers.ALL.forEach { speaker ->
                        FilterChip(
                            selected = settings.kokoroSpeakerId == speaker.id,
                            onClick = { viewModel.setKokoroSpeakerId(speaker.id) },
                            label = { Text("${speaker.displayName} (${speaker.accent})") }
                        )
                    }
                }
            } else if (settings.ttsEngine == TtsEngineType.SYSTEM) {
                val topVoices = availableVoices.take(12)
                if (topVoices.isNotEmpty()) {
                    Spacer(Modifier.height(Spacing.md))
                    HorizontalDivider(color = cardBorderColor.copy(alpha = 0.45f), thickness = 0.7.dp)
                    Spacer(Modifier.height(Spacing.md))
                    Text(
                        text = "System Installed Voices",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(6.dp))
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        item(key = "default-voice") {
                            FilterChip(
                                selected = settings.activeVoiceName == null,
                                onClick = { viewModel.setActiveVoiceName(null) },
                                label = { Text("Device Default") }
                            )
                        }
                        items(topVoices, key = { it.name }) { voice ->
                            val isSelected = settings.activeVoiceName == voice.name
                            val displayLabel = voice.name
                                .substringAfterLast("-")
                                .ifBlank { voice.name.takeLast(10) }
                            FilterChip(
                                selected = isSelected,
                                onClick = { viewModel.setActiveVoiceName(voice.name) },
                                label = { Text("${voice.locale.language.uppercase()} · $displayLabel") }
                            )
                        }
                    }
                }
            }
        }
    }

    Text(
        text = "On-Device Neural TTS Voice Packs",
        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )

    VoiceModelDefinition.PRESET_MODELS
        .filter { it.category == VoiceModelCategory.TTS }
        .forEach { model ->
            VoiceModelDownloadCard(
                model = model,
                status = modelStatuses[model.id] ?: VoiceModelStatus.NotDownloaded,
                isSelectedEngineModel = settings.ttsEngine == TtsEngineType.AI_MODEL && settings.activeTtsModelId == model.id,
                loadState = ttsLoadState,
                diskUsageLabel = viewModel.modelDiskUsageFormatted(model.id),
                cardBg = cardBg,
                cardBorderColor = cardBorderColor,
                onDownload = { viewModel.downloadModel(model) },
                onCancel = { viewModel.cancelDownload(model) },
                onDelete = { viewModel.deleteModel(model) },
                onLoadAndUse = { viewModel.loadTtsModel(model.id) },
                onUnload = { viewModel.unloadTtsModel() }
            )
        }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CloudVoiceSettingsContent(
    settings: VoiceSettings,
    cloudKeyVersion: Int,
    cardBg: Color,
    cardBorderColor: Color,
    viewModel: VoiceSettingsViewModel
) {
    // =========================================================================
    // Cloud STT (Pre-made + Custom Endpoint)
    // =========================================================================
    var editingSttProvider by rememberSaveable {
        mutableStateOf(
            if (settings.sttEngine.isCloud && settings.sttEngine in SttEngineType.CLOUD_ENGINES) {
                settings.sttEngine
            } else {
                SttEngineType.OPENAI_WHISPER
            }
        )
    }
    val initialSttCfg = remember(editingSttProvider, settings.cloudSttConfigs) {
        settings.effectiveCloudSttConfig(editingSttProvider)
    }
    var sttBaseUrl by remember(editingSttProvider, initialSttCfg) { mutableStateOf(initialSttCfg.baseUrl) }
    var sttModel by remember(editingSttProvider, initialSttCfg) { mutableStateOf(initialSttCfg.model) }
    var sttRegion by remember(editingSttProvider, initialSttCfg) { mutableStateOf(initialSttCfg.region) }
    var sttHeaderName by remember(editingSttProvider, initialSttCfg) { mutableStateOf(initialSttCfg.customHeaderName) }
    var sttHeaderValue by remember(editingSttProvider, initialSttCfg) { mutableStateOf(initialSttCfg.customHeaderValue) }
    var sttApiKey by remember(editingSttProvider, cloudKeyVersion) { mutableStateOf("") }
    var showSttKey by remember { mutableStateOf(false) }

    LaunchedEffect(editingSttProvider, cloudKeyVersion) {
        sttApiKey = viewModel.getCloudSttApiKey(editingSttProvider)
    }

    VoiceSectionHeader(
        icon = Icons.Outlined.Cloud,
        title = "Cloud Speech-to-Text (Pre-made & Custom)",
        subtitle = "Connect OpenAI Whisper, Groq Turbo, Deepgram, ElevenLabs, Google, Azure or any custom OpenAI-compatible STT server."
    )

    Card(
        colors = CardDefaults.cardColors(containerColor = cardBg),
        border = BorderStroke(1.dp, cardBorderColor),
        shape = RoundedCornerShape(Radius.lg),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            Text(
                text = "Choose Cloud STT Provider",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                SttEngineType.CLOUD_ENGINES.forEach { engine ->
                    val isConfiguredActive = settings.sttEngine == engine
                    FilterChip(
                        selected = editingSttProvider == engine,
                        onClick = { editingSttProvider = engine },
                        leadingIcon = if (isConfiguredActive) {
                            { Icon(Icons.Outlined.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        } else null,
                        label = { Text(engine.label) }
                    )
                }
            }

            OutlinedTextField(
                value = sttApiKey,
                onValueChange = { sttApiKey = it },
                label = {
                    Text(
                        if (editingSttProvider == SttEngineType.CUSTOM_API) {
                            "API Key / Bearer Token (optional for local servers)"
                        } else {
                            "${editingSttProvider.label} API Key"
                        }
                    )
                },
                leadingIcon = { Icon(Icons.Outlined.Key, contentDescription = null) },
                trailingIcon = {
                    IconButton(onClick = { showSttKey = !showSttKey }) {
                        Icon(
                            imageVector = if (showSttKey) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                            contentDescription = if (showSttKey) "Hide key" else "Show key"
                        )
                    }
                },
                visualTransformation = if (showSttKey) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(Radius.md)
            )

            if (editingSttProvider == SttEngineType.AZURE_SPEECH) {
                OutlinedTextField(
                    value = sttRegion,
                    onValueChange = { sttRegion = it },
                    label = { Text("Azure Region (e.g. eastus, centralindia, westeurope)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(Radius.md)
                )
            } else {
                OutlinedTextField(
                    value = sttBaseUrl,
                    onValueChange = { sttBaseUrl = it },
                    label = { Text("Base URL") },
                    placeholder = { Text(editingSttProvider.defaultBaseUrl) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(Radius.md)
                )
            }

            OutlinedTextField(
                value = sttModel,
                onValueChange = { sttModel = it },
                label = { Text("Model ID") },
                placeholder = { Text(editingSttProvider.defaultModel) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(Radius.md)
            )

            if (editingSttProvider.suggestedModels.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(editingSttProvider.suggestedModels) { suggestion ->
                        FilterChip(
                            selected = sttModel == suggestion,
                            onClick = { sttModel = suggestion },
                            label = { Text(suggestion) }
                        )
                    }
                }
            }

            if (editingSttProvider == SttEngineType.CUSTOM_API) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    OutlinedTextField(
                        value = sttHeaderName,
                        onValueChange = { sttHeaderName = it },
                        label = { Text("Custom Header Name") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(Radius.md)
                    )
                    OutlinedTextField(
                        value = sttHeaderValue,
                        onValueChange = { sttHeaderValue = it },
                        label = { Text("Header Value") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(Radius.md)
                    )
                }
            }

            val sttDraftCfg = CloudSttConfig(
                baseUrl = sttBaseUrl,
                model = sttModel,
                language = settings.sttLanguage,
                region = sttRegion,
                customHeaderName = sttHeaderName,
                customHeaderValue = sttHeaderValue
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                OutlinedButton(
                    onClick = {
                        viewModel.saveCloudSttConfig(editingSttProvider, sttDraftCfg, sttApiKey, activate = false)
                    },
                    shape = RoundedCornerShape(Radius.md),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Save Only")
                }
                Button(
                    onClick = {
                        viewModel.saveCloudSttConfig(editingSttProvider, sttDraftCfg, sttApiKey, activate = true)
                    },
                    shape = RoundedCornerShape(Radius.md),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Outlined.Bolt, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (settings.sttEngine == editingSttProvider) "Save & Active" else "Save & Use")
                }
            }
        }
    }

    Spacer(Modifier.height(Spacing.sm))

    // =========================================================================
    // Cloud TTS (Pre-made + Custom Endpoint)
    // =========================================================================
    var editingTtsProvider by rememberSaveable {
        mutableStateOf(
            if (settings.ttsEngine.isCloud && settings.ttsEngine in TtsEngineType.CLOUD_ENGINES) {
                settings.ttsEngine
            } else {
                TtsEngineType.OPENAI_TTS
            }
        )
    }
    val initialTtsCfg = remember(editingTtsProvider, settings.cloudTtsConfigs) {
        settings.effectiveCloudTtsConfig(editingTtsProvider)
    }
    var ttsBaseUrl by remember(editingTtsProvider, initialTtsCfg) { mutableStateOf(initialTtsCfg.baseUrl) }
    var ttsModel by remember(editingTtsProvider, initialTtsCfg) { mutableStateOf(initialTtsCfg.model) }
    var ttsVoiceId by remember(editingTtsProvider, initialTtsCfg) { mutableStateOf(initialTtsCfg.voiceId) }
    var ttsRegion by remember(editingTtsProvider, initialTtsCfg) { mutableStateOf(initialTtsCfg.region) }
    var ttsHeaderName by remember(editingTtsProvider, initialTtsCfg) { mutableStateOf(initialTtsCfg.customHeaderName) }
    var ttsHeaderValue by remember(editingTtsProvider, initialTtsCfg) { mutableStateOf(initialTtsCfg.customHeaderValue) }
    var ttsApiKey by remember(editingTtsProvider, cloudKeyVersion) { mutableStateOf("") }
    var showTtsKey by remember { mutableStateOf(false) }

    LaunchedEffect(editingTtsProvider, cloudKeyVersion) {
        ttsApiKey = viewModel.getCloudTtsApiKey(editingTtsProvider)
    }

    VoiceSectionHeader(
        icon = Icons.Outlined.RecordVoiceOver,
        title = "Cloud Text-to-Speech (Pre-made & Custom)",
        subtitle = "Stream expressive voices from OpenAI, ElevenLabs, Deepgram Aura, Cartesia Sonic, Google, Azure, or custom REST/OpenAI TTS APIs."
    )

    Card(
        colors = CardDefaults.cardColors(containerColor = cardBg),
        border = BorderStroke(1.dp, cardBorderColor),
        shape = RoundedCornerShape(Radius.lg),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            Text(
                text = "Choose Cloud TTS Provider",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                TtsEngineType.CLOUD_ENGINES.forEach { engine ->
                    val isConfiguredActive = settings.ttsEngine == engine
                    FilterChip(
                        selected = editingTtsProvider == engine,
                        onClick = { editingTtsProvider = engine },
                        leadingIcon = if (isConfiguredActive) {
                            { Icon(Icons.Outlined.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        } else null,
                        label = { Text(engine.label) }
                    )
                }
            }

            OutlinedTextField(
                value = ttsApiKey,
                onValueChange = { ttsApiKey = it },
                label = {
                    Text(
                        if (editingTtsProvider == TtsEngineType.CUSTOM_API) {
                            "API Key / Bearer Token (optional for local servers)"
                        } else {
                            "${editingTtsProvider.label} API Key"
                        }
                    )
                },
                leadingIcon = { Icon(Icons.Outlined.Key, contentDescription = null) },
                trailingIcon = {
                    IconButton(onClick = { showTtsKey = !showTtsKey }) {
                        Icon(
                            imageVector = if (showTtsKey) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                            contentDescription = if (showTtsKey) "Hide key" else "Show key"
                        )
                    }
                },
                visualTransformation = if (showTtsKey) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(Radius.md)
            )

            if (editingTtsProvider == TtsEngineType.AZURE_TTS) {
                OutlinedTextField(
                    value = ttsRegion,
                    onValueChange = { ttsRegion = it },
                    label = { Text("Azure Region (e.g. eastus, centralindia, westeurope)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(Radius.md)
                )
            } else {
                OutlinedTextField(
                    value = ttsBaseUrl,
                    onValueChange = { ttsBaseUrl = it },
                    label = { Text("Base URL") },
                    placeholder = { Text(editingTtsProvider.defaultBaseUrl) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(Radius.md)
                )
            }

            OutlinedTextField(
                value = ttsModel,
                onValueChange = { ttsModel = it },
                label = { Text("TTS Model") },
                placeholder = { Text(editingTtsProvider.defaultModel) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(Radius.md)
            )

            if (editingTtsProvider.suggestedModels.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(editingTtsProvider.suggestedModels) { suggestion ->
                        FilterChip(
                            selected = ttsModel == suggestion,
                            onClick = { ttsModel = suggestion },
                            label = { Text(suggestion) }
                        )
                    }
                }
            }

            OutlinedTextField(
                value = ttsVoiceId,
                onValueChange = { ttsVoiceId = it },
                label = { Text("Voice ID / Speaker Name") },
                placeholder = { Text(editingTtsProvider.defaultVoice) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(Radius.md)
            )

            if (editingTtsProvider.suggestedVoices.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(editingTtsProvider.suggestedVoices, key = { it.first }) { (id, display) ->
                        FilterChip(
                            selected = ttsVoiceId == id,
                            onClick = { ttsVoiceId = id },
                            label = { Text(display) }
                        )
                    }
                }
            }

            if (editingTtsProvider == TtsEngineType.CUSTOM_API) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                ) {
                    OutlinedTextField(
                        value = ttsHeaderName,
                        onValueChange = { ttsHeaderName = it },
                        label = { Text("Custom Header Name") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(Radius.md)
                    )
                    OutlinedTextField(
                        value = ttsHeaderValue,
                        onValueChange = { ttsHeaderValue = it },
                        label = { Text("Header Value") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(Radius.md)
                    )
                }
            }

            val ttsDraftCfg = CloudTtsConfig(
                baseUrl = ttsBaseUrl,
                model = ttsModel,
                voiceId = ttsVoiceId,
                region = ttsRegion,
                responseFormat = "mp3",
                customHeaderName = ttsHeaderName,
                customHeaderValue = ttsHeaderValue
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
            ) {
                OutlinedButton(
                    onClick = {
                        viewModel.saveCloudTtsConfig(editingTtsProvider, ttsDraftCfg, ttsApiKey, activate = false)
                    },
                    shape = RoundedCornerShape(Radius.md),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Save Only")
                }
                Button(
                    onClick = {
                        viewModel.saveCloudTtsConfig(editingTtsProvider, ttsDraftCfg, ttsApiKey, activate = true)
                    },
                    shape = RoundedCornerShape(Radius.md),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Outlined.Bolt, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (settings.ttsEngine == editingTtsProvider) "Save & Active" else "Save & Use")
                }
            }
        }
    }
}

@Composable
private fun SharedBehaviorAndPlaybackCard(
    settings: VoiceSettings,
    cardBg: Color,
    cardBorderColor: Color,
    viewModel: VoiceSettingsViewModel
) {
    VoiceSectionHeader(
        icon = Icons.Outlined.Tune,
        title = "Playback, Mic Behavior & Performance",
        subtitle = "Fine-tune speech speed, silence auto-stop, fallback safety, and on-device memory."
    )

    Card(
        colors = CardDefaults.cardColors(containerColor = cardBg),
        border = BorderStroke(1.dp, cardBorderColor),
        shape = RoundedCornerShape(Radius.lg),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(Spacing.lg),
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            // Speech Rate
            Column {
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
                    valueRange = 0.6f..1.8f,
                    steps = 11
                )
            }

            // Voice Pitch (Applies to System TTS)
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Voice Pitch (System TTS)",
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
                    valueRange = 0.75f..1.45f,
                    steps = 6
                )
            }

            // On-device inference CPU threads
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Neural Voice CPU Threads",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "${settings.inferenceThreads} threads",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Slider(
                    value = settings.inferenceThreads.toFloat(),
                    onValueChange = { viewModel.setInferenceThreads(it.toInt().coerceIn(1, 6)) },
                    valueRange = 1f..6f,
                    steps = 4
                )
            }

            HorizontalDivider(color = cardBorderColor.copy(alpha = 0.45f), thickness = 0.7.dp)

            VoiceToggleRow(
                title = "Automatic Fallback to System Engine",
                subtitle = "When a local/cloud voice model isn't downloaded or fails, switch to Android System and show a fallback notice.",
                checked = settings.fallbackToSystemOnFailure,
                onCheckedChange = { viewModel.setFallbackToSystemOnFailure(it) }
            )

            VoiceToggleRow(
                title = "Auto-Stop Mic on Silence (VAD)",
                subtitle = "Automatically stop recording and transcribe ~1.8s after you finish speaking.",
                checked = settings.autoStopOnSilence,
                onCheckedChange = { viewModel.setAutoStopOnSilence(it) }
            )

            VoiceToggleRow(
                title = "Hardware Noise Suppression",
                subtitle = "Filter background fan/room noise during microphone capture.",
                checked = settings.noiseSuppression,
                onCheckedChange = { viewModel.setNoiseSuppression(it) }
            )

            VoiceToggleRow(
                title = "Auto-Send After Dictation",
                subtitle = "Immediately send message once voice transcription finishes in Chat.",
                checked = settings.autoSendVoice,
                onCheckedChange = { viewModel.setAutoSendVoice(it) }
            )

            VoiceToggleRow(
                title = "Preload Selected Local Models on Startup",
                subtitle = "Load downloaded STT/TTS neural weights into RAM automatically when app opens.",
                checked = settings.autoLoadModelsOnStartup,
                onCheckedChange = { viewModel.setAutoLoadModelsOnStartup(it) }
            )
        }
    }
}

@Composable
private fun VoiceToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radius.md))
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.md)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange
        )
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
                        color = MaterialTheme.colorScheme.primaryContainer
                    ) {
                        Text(
                            text = badgeText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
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
    isSelectedEngineModel: Boolean,
    loadState: VoiceEngineLoadState,
    diskUsageLabel: String?,
    cardBg: Color,
    cardBorderColor: Color,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
    onLoadAndUse: () -> Unit,
    onUnload: () -> Unit
) {
    val isThisLoading = loadState is VoiceEngineLoadState.Loading && loadState.modelId == model.id
    val isThisLoaded = loadState is VoiceEngineLoadState.Loaded && loadState.modelId == model.id
    val thisError = (loadState as? VoiceEngineLoadState.Error)?.takeIf { it.modelId == model.id }?.message

    Card(
        colors = CardDefaults.cardColors(containerColor = cardBg),
        border = BorderStroke(
            width = if (isSelectedEngineModel || isThisLoaded) 1.5.dp else 1.dp,
            color = if (isThisLoaded || isSelectedEngineModel) MaterialTheme.colorScheme.primary else cardBorderColor
        ),
        shape = RoundedCornerShape(Radius.lg),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(Spacing.lg)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = model.name,
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 15.sp
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (isThisLoaded) {
                            Surface(
                                shape = RoundedCornerShape(Radius.sm),
                                color = MaterialTheme.colorScheme.primaryContainer
                            ) {
                                Text(
                                    text = "Loaded",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        } else if (isSelectedEngineModel) {
                            Surface(
                                shape = RoundedCornerShape(Radius.sm),
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                            ) {
                                Text(
                                    text = "Selected",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(3.dp))
                    val sizeText = diskUsageLabel ?: model.formattedSize
                    Text(
                        text = "${model.languagesLabel} · $sizeText — ${model.description}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (thisError != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Load error: $thisError",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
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
                        Text("Download Archive (${model.formattedSize})")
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
                                text = "${status.phaseLabel}… ${status.progressPercent}%",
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
                        when {
                            isThisLoading -> {
                                FilledTonalButton(
                                    onClick = {},
                                    enabled = false,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text("Loading into RAM…")
                                }
                            }
                            isThisLoaded -> {
                                FilledTonalButton(
                                    onClick = onUnload,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Check,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text("Loaded in RAM · Unload")
                                }
                            }
                            else -> {
                                Button(
                                    onClick = onLoadAndUse,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Memory,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(if (isSelectedEngineModel) "Load Model" else "Load & Use")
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
