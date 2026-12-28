package com.neuron.ai.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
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
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.neuron.ai.core.voice.CloudSttConfig
import com.neuron.ai.core.voice.CloudTtsConfig
import com.neuron.ai.core.voice.KokoroSpeakers
import com.neuron.ai.core.voice.SttEngineType
import com.neuron.ai.core.voice.TtsEngineType
import com.neuron.ai.core.voice.VoiceEngineLoadState
import com.neuron.ai.core.voice.VoiceLanguages
import com.neuron.ai.core.voice.VoiceModelCategory
import com.neuron.ai.core.voice.VoiceModelDefinition
import com.neuron.ai.core.voice.VoiceModelStatus
import com.neuron.ai.di.AppContainer
import com.neuron.ai.ui.components.NeuronAnimatedSwitch
import com.neuron.ai.ui.components.screenContentEntrance
import com.neuron.ai.ui.theme.LocalAppDarkMode
import com.neuron.ai.ui.theme.MinTouchTarget
import com.neuron.ai.ui.theme.Radius
import com.neuron.ai.ui.theme.Spacing
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceSttModelsScreen(
    container: AppContainer,
    onBack: () -> Unit
) {
    val viewModel: VoiceSettingsViewModel = viewModel(factory = VoiceSettingsViewModelFactory(container))
    val settings by viewModel.voiceSettings.collectAsStateWithLifecycle()
    val modelStatuses by viewModel.modelStatuses.collectAsStateWithLifecycle()
    val sttLoadState by viewModel.sttLoadState.collectAsStateWithLifecycle()

    val isDark = LocalAppDarkMode.current
    val screenBg = if (isDark) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.surfaceContainer
    val cardBg = MaterialTheme.colorScheme.surface
    val borderColor = MaterialTheme.colorScheme.outline

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(screenBg)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        TopAppBar(
            title = { Text("Speech-to-Text", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold)) },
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
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            Card(
                colors = CardDefaults.cardColors(containerColor = cardBg),
                border = BorderStroke(1.dp, borderColor),
                shape = RoundedCornerShape(Radius.lg),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(Spacing.md)) {
                    CompactModeRow(
                        title = "System Speech",
                        selected = settings.sttEngine == SttEngineType.SYSTEM,
                        onSelect = { viewModel.setSttEngine(SttEngineType.SYSTEM) }
                    )
                    CompactModeRow(
                        title = "On-Device Neural (Offline)",
                        selected = settings.sttEngine == SttEngineType.AI_MODEL,
                        onSelect = { viewModel.setSttEngine(SttEngineType.AI_MODEL) }
                    )
                    Spacer(Modifier.height(Spacing.sm))
                    Text("Language", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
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

            VoiceModelDefinition.PRESET_MODELS
                .filter { it.category == VoiceModelCategory.STT }
                .forEach { model ->
                    SubScreenModelCard(
                        model = model,
                        status = modelStatuses[model.id] ?: VoiceModelStatus.NotDownloaded,
                        isSelected = settings.sttEngine == SttEngineType.AI_MODEL && settings.activeSttModelId == model.id,
                        loadState = sttLoadState,
                        diskUsage = viewModel.modelDiskUsageFormatted(model.id),
                        cardBg = cardBg,
                        borderColor = borderColor,
                        onDownload = { viewModel.downloadModel(model) },
                        onCancel = { viewModel.cancelDownload(model) },
                        onDelete = { viewModel.deleteModel(model) },
                        onLoadAndUse = { viewModel.loadSttModel(model.id) },
                        onUnload = { viewModel.unloadSttModel() }
                    )
                }

            Spacer(Modifier.height(Spacing.lg))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun VoiceTtsVoicesScreen(
    container: AppContainer,
    onBack: () -> Unit
) {
    val viewModel: VoiceSettingsViewModel = viewModel(factory = VoiceSettingsViewModelFactory(container))
    val settings by viewModel.voiceSettings.collectAsStateWithLifecycle()
    val modelStatuses by viewModel.modelStatuses.collectAsStateWithLifecycle()
    val ttsLoadState by viewModel.ttsLoadState.collectAsStateWithLifecycle()
    val availableVoices by viewModel.availableVoices.collectAsStateWithLifecycle()

    val isDark = LocalAppDarkMode.current
    val screenBg = if (isDark) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.surfaceContainer
    val cardBg = MaterialTheme.colorScheme.surface
    val borderColor = MaterialTheme.colorScheme.outline

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(screenBg)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        TopAppBar(
            title = { Text("Text-to-Speech", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold)) },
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
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            Card(
                colors = CardDefaults.cardColors(containerColor = cardBg),
                border = BorderStroke(1.dp, borderColor),
                shape = RoundedCornerShape(Radius.lg),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(Spacing.md)) {
                    CompactModeRow(
                        title = "System TTS",
                        selected = settings.ttsEngine == TtsEngineType.SYSTEM,
                        onSelect = { viewModel.setTtsEngine(TtsEngineType.SYSTEM) }
                    )
                    CompactModeRow(
                        title = "On-Device Neural (Offline)",
                        selected = settings.ttsEngine == TtsEngineType.AI_MODEL,
                        onSelect = { viewModel.setTtsEngine(TtsEngineType.AI_MODEL) }
                    )

                    if (settings.ttsEngine == TtsEngineType.AI_MODEL && settings.activeTtsModelId == "kokoro-tts-82m") {
                        Spacer(Modifier.height(Spacing.sm))
                        Text("Kokoro Speaker", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.height(6.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            KokoroSpeakers.ALL.forEach { spk ->
                                FilterChip(
                                    selected = settings.kokoroSpeakerId == spk.id,
                                    onClick = { viewModel.setKokoroSpeakerId(spk.id) },
                                    label = { Text("${spk.displayName} (${spk.accent})") }
                                )
                            }
                        }
                    } else if (settings.ttsEngine == TtsEngineType.SYSTEM && availableVoices.isNotEmpty()) {
                        Spacer(Modifier.height(Spacing.sm))
                        Text("System Voices", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.height(6.dp))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            item {
                                FilterChip(
                                    selected = settings.activeVoiceName == null,
                                    onClick = { viewModel.setActiveVoiceName(null) },
                                    label = { Text("Default") }
                                )
                            }
                            items(availableVoices.take(15), key = { it.name }) { voice ->
                                val short = voice.name.substringAfterLast("-").ifBlank { voice.name.takeLast(10) }
                                FilterChip(
                                    selected = settings.activeVoiceName == voice.name,
                                    onClick = { viewModel.setActiveVoiceName(voice.name) },
                                    label = { Text("${voice.locale.language.uppercase()} · $short") }
                                )
                            }
                        }
                    }
                }
            }

            VoiceModelDefinition.PRESET_MODELS
                .filter { it.category == VoiceModelCategory.TTS }
                .forEach { model ->
                    SubScreenModelCard(
                        model = model,
                        status = modelStatuses[model.id] ?: VoiceModelStatus.NotDownloaded,
                        isSelected = settings.ttsEngine == TtsEngineType.AI_MODEL && settings.activeTtsModelId == model.id,
                        loadState = ttsLoadState,
                        diskUsage = viewModel.modelDiskUsageFormatted(model.id),
                        cardBg = cardBg,
                        borderColor = borderColor,
                        onDownload = { viewModel.downloadModel(model) },
                        onCancel = { viewModel.cancelDownload(model) },
                        onDelete = { viewModel.deleteModel(model) },
                        onLoadAndUse = { viewModel.loadTtsModel(model.id) },
                        onUnload = { viewModel.unloadTtsModel() }
                    )
                }

            Spacer(Modifier.height(Spacing.lg))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun VoiceCloudApisScreen(
    container: AppContainer,
    onBack: () -> Unit
) {
    val viewModel: VoiceSettingsViewModel = viewModel(factory = VoiceSettingsViewModelFactory(container))
    val settings by viewModel.voiceSettings.collectAsStateWithLifecycle()
    val cloudKeyVersion by viewModel.cloudKeyVersion.collectAsStateWithLifecycle()
    val actionStatus by viewModel.actionStatusMessage.collectAsStateWithLifecycle()

    var sectionTab by rememberSaveable { mutableIntStateOf(0) } // 0 = STT, 1 = TTS

    val isDark = LocalAppDarkMode.current
    val screenBg = if (isDark) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.surfaceContainer
    val cardBg = MaterialTheme.colorScheme.surface
    val borderColor = MaterialTheme.colorScheme.outline

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(screenBg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
    ) {
        TopAppBar(
            title = { Text("Cloud Speech APIs", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold)) },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back")
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = screenBg)
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg, vertical = Spacing.xs),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            listOf("Speech-to-Text (STT)", "Text-to-Speech (TTS)").forEachIndexed { idx, label ->
                val selected = sectionTab == idx
                Card(
                    onClick = { sectionTab = idx },
                    modifier = Modifier.weight(1f),
                    colors = CardDefaults.cardColors(
                        containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer else cardBg
                    ),
                    border = BorderStroke(
                        width = if (selected) 1.5.dp else 1.dp,
                        color = if (selected) MaterialTheme.colorScheme.primary else borderColor
                    ),
                    shape = RoundedCornerShape(Radius.md)
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Spacing.lg, vertical = Spacing.sm)
                .screenContentEntrance(),
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            if (!actionStatus.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(Radius.md),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = Spacing.md, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = actionStatus!!,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = { viewModel.clearActionMessage() }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Outlined.Close, contentDescription = "Dismiss", modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }

            if (sectionTab == 0) {
                var editingStt by rememberSaveable {
                    mutableStateOf(
                        if (settings.sttEngine in SttEngineType.CLOUD_ENGINES) settings.sttEngine else SttEngineType.OPENAI_WHISPER
                    )
                }
                val initial = remember(editingStt, settings.cloudSttConfigs) {
                    settings.effectiveCloudSttConfig(editingStt)
                }
                var baseUrl by remember(editingStt, initial) { mutableStateOf(initial.baseUrl) }
                var model by remember(editingStt, initial) { mutableStateOf(initial.model) }
                var region by remember(editingStt, initial) { mutableStateOf(initial.region) }
                var headerName by remember(editingStt, initial) { mutableStateOf(initial.customHeaderName) }
                var headerVal by remember(editingStt, initial) { mutableStateOf(initial.customHeaderValue) }
                var apiKey by remember(editingStt, cloudKeyVersion) { mutableStateOf("") }
                var showKey by remember { mutableStateOf(false) }

                LaunchedEffect(editingStt, cloudKeyVersion) {
                    apiKey = viewModel.getCloudSttApiKey(editingStt)
                }

                Card(
                    colors = CardDefaults.cardColors(containerColor = cardBg),
                    border = BorderStroke(1.dp, borderColor),
                    shape = RoundedCornerShape(Radius.lg),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(Spacing.md),
                        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                    ) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            SttEngineType.CLOUD_ENGINES.forEach { engine ->
                                FilterChip(
                                    selected = editingStt == engine,
                                    onClick = { editingStt = engine },
                                    leadingIcon = if (settings.sttEngine == engine) {
                                        { Icon(Icons.Outlined.Check, contentDescription = null, modifier = Modifier.size(15.dp)) }
                                    } else null,
                                    label = { Text(engine.label) }
                                )
                            }
                        }

                        OutlinedTextField(
                            value = apiKey,
                            onValueChange = { apiKey = it },
                            label = { Text("API Key") },
                            leadingIcon = { Icon(Icons.Outlined.Key, contentDescription = null) },
                            trailingIcon = {
                                IconButton(onClick = { showKey = !showKey }) {
                                    Icon(
                                        imageVector = if (showKey) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                        contentDescription = null
                                    )
                                }
                            },
                            visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            singleLine = true,
                            shape = RoundedCornerShape(Radius.md),
                            modifier = Modifier.fillMaxWidth()
                        )

                        if (editingStt == SttEngineType.AZURE_SPEECH) {
                            OutlinedTextField(
                                value = region,
                                onValueChange = { region = it },
                                label = { Text("Azure Region") },
                                singleLine = true,
                                shape = RoundedCornerShape(Radius.md),
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            OutlinedTextField(
                                value = baseUrl,
                                onValueChange = { baseUrl = it },
                                label = { Text("Base URL") },
                                singleLine = true,
                                shape = RoundedCornerShape(Radius.md),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        OutlinedTextField(
                            value = model,
                            onValueChange = { model = it },
                            label = { Text("Model") },
                            singleLine = true,
                            shape = RoundedCornerShape(Radius.md),
                            modifier = Modifier.fillMaxWidth()
                        )

                        if (editingStt.suggestedModels.isNotEmpty()) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(editingStt.suggestedModels, key = { it }) { m ->
                                    FilterChip(selected = model == m, onClick = { model = m }, label = { Text(m) })
                                }
                            }
                        }

                        if (editingStt == SttEngineType.CUSTOM_API) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = headerName,
                                    onValueChange = { headerName = it },
                                    label = { Text("Header") },
                                    singleLine = true,
                                    shape = RoundedCornerShape(Radius.md),
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = headerVal,
                                    onValueChange = { headerVal = it },
                                    label = { Text("Value") },
                                    singleLine = true,
                                    shape = RoundedCornerShape(Radius.md),
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }

                        val cfg = CloudSttConfig(baseUrl, model, settings.sttLanguage, region, headerName, headerVal)
                        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(
                                onClick = { viewModel.saveCloudSttConfig(editingStt, cfg, apiKey, activate = false) },
                                shape = RoundedCornerShape(Radius.md),
                                modifier = Modifier.weight(1f)
                            ) { Text("Save") }
                            Button(
                                onClick = { viewModel.saveCloudSttConfig(editingStt, cfg, apiKey, activate = true) },
                                shape = RoundedCornerShape(Radius.md),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Outlined.Bolt, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Save & Use")
                            }
                        }
                    }
                }
            } else {
                var editingTts by rememberSaveable {
                    mutableStateOf(
                        if (settings.ttsEngine in TtsEngineType.CLOUD_ENGINES) settings.ttsEngine else TtsEngineType.OPENAI_TTS
                    )
                }
                val initial = remember(editingTts, settings.cloudTtsConfigs) {
                    settings.effectiveCloudTtsConfig(editingTts)
                }
                var baseUrl by remember(editingTts, initial) { mutableStateOf(initial.baseUrl) }
                var model by remember(editingTts, initial) { mutableStateOf(initial.model) }
                var voiceId by remember(editingTts, initial) { mutableStateOf(initial.voiceId) }
                var region by remember(editingTts, initial) { mutableStateOf(initial.region) }
                var headerName by remember(editingTts, initial) { mutableStateOf(initial.customHeaderName) }
                var headerVal by remember(editingTts, initial) { mutableStateOf(initial.customHeaderValue) }
                var apiKey by remember(editingTts, cloudKeyVersion) { mutableStateOf("") }
                var showKey by remember { mutableStateOf(false) }

                LaunchedEffect(editingTts, cloudKeyVersion) {
                    apiKey = viewModel.getCloudTtsApiKey(editingTts)
                }

                Card(
                    colors = CardDefaults.cardColors(containerColor = cardBg),
                    border = BorderStroke(1.dp, borderColor),
                    shape = RoundedCornerShape(Radius.lg),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(Spacing.md),
                        verticalArrangement = Arrangement.spacedBy(Spacing.sm)
                    ) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            TtsEngineType.CLOUD_ENGINES.forEach { engine ->
                                FilterChip(
                                    selected = editingTts == engine,
                                    onClick = { editingTts = engine },
                                    leadingIcon = if (settings.ttsEngine == engine) {
                                        { Icon(Icons.Outlined.Check, contentDescription = null, modifier = Modifier.size(15.dp)) }
                                    } else null,
                                    label = { Text(engine.label) }
                                )
                            }
                        }

                        OutlinedTextField(
                            value = apiKey,
                            onValueChange = { apiKey = it },
                            label = { Text("API Key") },
                            leadingIcon = { Icon(Icons.Outlined.Key, contentDescription = null) },
                            trailingIcon = {
                                IconButton(onClick = { showKey = !showKey }) {
                                    Icon(
                                        imageVector = if (showKey) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                        contentDescription = null
                                    )
                                }
                            },
                            visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            singleLine = true,
                            shape = RoundedCornerShape(Radius.md),
                            modifier = Modifier.fillMaxWidth()
                        )

                        if (editingTts == TtsEngineType.AZURE_TTS) {
                            OutlinedTextField(
                                value = region,
                                onValueChange = { region = it },
                                label = { Text("Azure Region") },
                                singleLine = true,
                                shape = RoundedCornerShape(Radius.md),
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            OutlinedTextField(
                                value = baseUrl,
                                onValueChange = { baseUrl = it },
                                label = { Text("Base URL") },
                                singleLine = true,
                                shape = RoundedCornerShape(Radius.md),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }

                        OutlinedTextField(
                            value = model,
                            onValueChange = { model = it },
                            label = { Text("Model") },
                            singleLine = true,
                            shape = RoundedCornerShape(Radius.md),
                            modifier = Modifier.fillMaxWidth()
                        )

                        if (editingTts.suggestedModels.isNotEmpty()) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(editingTts.suggestedModels, key = { it }) { m ->
                                    FilterChip(selected = model == m, onClick = { model = m }, label = { Text(m) })
                                }
                            }
                        }

                        OutlinedTextField(
                            value = voiceId,
                            onValueChange = { voiceId = it },
                            label = { Text("Voice ID") },
                            singleLine = true,
                            shape = RoundedCornerShape(Radius.md),
                            modifier = Modifier.fillMaxWidth()
                        )

                        if (editingTts.suggestedVoices.isNotEmpty()) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(editingTts.suggestedVoices, key = { it.first }) { (id, label) ->
                                    FilterChip(selected = voiceId == id, onClick = { voiceId = id }, label = { Text(label) })
                                }
                            }
                        }

                        if (editingTts == TtsEngineType.CUSTOM_API) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = headerName,
                                    onValueChange = { headerName = it },
                                    label = { Text("Header") },
                                    singleLine = true,
                                    shape = RoundedCornerShape(Radius.md),
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = headerVal,
                                    onValueChange = { headerVal = it },
                                    label = { Text("Value") },
                                    singleLine = true,
                                    shape = RoundedCornerShape(Radius.md),
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }

                        val cfg = CloudTtsConfig(baseUrl, model, voiceId, region, "mp3", headerName, headerVal)
                        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), modifier = Modifier.fillMaxWidth()) {
                            OutlinedButton(
                                onClick = { viewModel.saveCloudTtsConfig(editingTts, cfg, apiKey, activate = false) },
                                shape = RoundedCornerShape(Radius.md),
                                modifier = Modifier.weight(1f)
                            ) { Text("Save") }
                            Button(
                                onClick = { viewModel.saveCloudTtsConfig(editingTts, cfg, apiKey, activate = true) },
                                shape = RoundedCornerShape(Radius.md),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Outlined.Bolt, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Save & Use")
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(Spacing.lg))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceTuningScreen(
    container: AppContainer,
    onBack: () -> Unit
) {
    val viewModel: VoiceSettingsViewModel = viewModel(factory = VoiceSettingsViewModelFactory(container))
    val settings by viewModel.voiceSettings.collectAsStateWithLifecycle()

    val isDark = LocalAppDarkMode.current
    val screenBg = if (isDark) MaterialTheme.colorScheme.background else MaterialTheme.colorScheme.surfaceContainer
    val cardBg = MaterialTheme.colorScheme.surface
    val borderColor = MaterialTheme.colorScheme.outline

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(screenBg)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        TopAppBar(
            title = { Text("Audio Tuning", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold)) },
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
            verticalArrangement = Arrangement.spacedBy(Spacing.md)
        ) {
            Card(
                colors = CardDefaults.cardColors(containerColor = cardBg),
                border = BorderStroke(1.dp, borderColor),
                shape = RoundedCornerShape(Radius.lg),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(Spacing.md),
                    verticalArrangement = Arrangement.spacedBy(Spacing.md)
                ) {
                    SliderRow(
                        label = "Speech Speed",
                        valueLabel = String.format(Locale.US, "%.2fx", settings.speechRate),
                        value = settings.speechRate,
                        range = 0.6f..1.8f,
                        steps = 11,
                        onChange = { viewModel.setSpeechRate(it) }
                    )
                    SliderRow(
                        label = "Pitch",
                        valueLabel = String.format(Locale.US, "%.2fx", settings.speechPitch),
                        value = settings.speechPitch,
                        range = 0.75f..1.45f,
                        steps = 6,
                        onChange = { viewModel.setSpeechPitch(it) }
                    )
                    SliderRow(
                        label = "CPU Threads",
                        valueLabel = "${settings.inferenceThreads}",
                        value = settings.inferenceThreads.toFloat(),
                        range = 1f..6f,
                        steps = 4,
                        onChange = { viewModel.setInferenceThreads(it.toInt().coerceIn(1, 6)) }
                    )
                }
            }

            Card(
                colors = CardDefaults.cardColors(containerColor = cardBg),
                border = BorderStroke(1.dp, borderColor),
                shape = RoundedCornerShape(Radius.lg),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.xs)) {
                    CompactSwitchRow("Fallback to System", settings.fallbackToSystemOnFailure) {
                        viewModel.setFallbackToSystemOnFailure(it)
                    }
                    HorizontalDivider(color = borderColor.copy(alpha = 0.4f), thickness = 0.6.dp)
                    CompactSwitchRow("Auto-Stop on Silence", settings.autoStopOnSilence) {
                        viewModel.setAutoStopOnSilence(it)
                    }
                    HorizontalDivider(color = borderColor.copy(alpha = 0.4f), thickness = 0.6.dp)
                    CompactSwitchRow("Noise Suppression", settings.noiseSuppression) {
                        viewModel.setNoiseSuppression(it)
                    }
                    HorizontalDivider(color = borderColor.copy(alpha = 0.4f), thickness = 0.6.dp)
                    CompactSwitchRow("Auto-Send Dictation", settings.autoSendVoice) {
                        viewModel.setAutoSendVoice(it)
                    }
                    HorizontalDivider(color = borderColor.copy(alpha = 0.4f), thickness = 0.6.dp)
                    CompactSwitchRow("Preload Neural Models", settings.autoLoadModelsOnStartup) {
                        viewModel.setAutoLoadModelsOnStartup(it)
                    }
                }
            }

            Spacer(Modifier.height(Spacing.lg))
        }
    }
}

@Composable
private fun CompactModeRow(
    title: String,
    selected: Boolean,
    onSelect: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radius.md))
            .clickable(onClick = onSelect)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = onSelect)
        Spacer(Modifier.width(Spacing.sm))
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium)
        )
    }
}

@Composable
private fun SliderRow(
    label: String,
    valueLabel: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    onChange: (Float) -> Unit
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(label, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium))
            Text(valueLabel, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        }
        Slider(value = value, onValueChange = onChange, valueRange = range, steps = steps)
    }
}

@Composable
private fun CompactSwitchRow(
    title: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onChange(!checked) }
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
            modifier = Modifier.weight(1f)
        )
        NeuronAnimatedSwitch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun SubScreenModelCard(
    model: VoiceModelDefinition,
    status: VoiceModelStatus,
    isSelected: Boolean,
    loadState: VoiceEngineLoadState,
    diskUsage: String?,
    cardBg: Color,
    borderColor: Color,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
    onLoadAndUse: () -> Unit,
    onUnload: () -> Unit
) {
    val isLoading = loadState is VoiceEngineLoadState.Loading && loadState.modelId == model.id
    val isLoaded = loadState is VoiceEngineLoadState.Loaded && loadState.modelId == model.id
    val errorMsg = (loadState as? VoiceEngineLoadState.Error)?.takeIf { it.modelId == model.id }?.message

    Card(
        colors = CardDefaults.cardColors(containerColor = cardBg),
        border = BorderStroke(
            width = if (isSelected || isLoaded) 1.5.dp else 1.dp,
            color = if (isSelected || isLoaded) MaterialTheme.colorScheme.primary else borderColor
        ),
        shape = RoundedCornerShape(Radius.lg),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = model.name,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${model.languagesLabel} · ${diskUsage ?: model.formattedSize}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (isLoaded) {
                    Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                        Text(
                            text = "Loaded",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                } else if (isSelected) {
                    Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)) {
                        Text(
                            text = "Selected",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
            }

            if (errorMsg != null) {
                Text(errorMsg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }

            when (status) {
                is VoiceModelStatus.NotDownloaded -> {
                    FilledTonalButton(
                        onClick = onDownload,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Download (${model.formattedSize})")
                    }
                }
                is VoiceModelStatus.Downloading -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "${status.phaseLabel}… ${status.progressPercent}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = onCancel, modifier = Modifier.size(MinTouchTarget)) {
                            Icon(Icons.Outlined.Close, contentDescription = "Cancel", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                        }
                    }
                    LinearProgressIndicator(
                        progress = { status.progressPercent / 100f },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                is VoiceModelStatus.Downloaded -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm), modifier = Modifier.fillMaxWidth()) {
                        when {
                            isLoading -> FilledTonalButton(onClick = {}, enabled = false, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp)) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(6.dp))
                                Text("Loading…")
                            }
                            isLoaded -> FilledTonalButton(onClick = onUnload, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp)) {
                                Icon(Icons.Outlined.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Unload")
                            }
                            else -> Button(onClick = onLoadAndUse, modifier = Modifier.weight(1f), shape = RoundedCornerShape(10.dp)) {
                                Icon(Icons.Outlined.Memory, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(if (isSelected) "Load" else "Load & Use")
                            }
                        }
                        OutlinedButton(onClick = onDelete, shape = RoundedCornerShape(10.dp)) {
                            Icon(Icons.Outlined.Delete, contentDescription = "Delete", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                        }
                    }
                }
                is VoiceModelStatus.Error -> {
                    Text(status.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    FilledTonalButton(onClick = onDownload, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Text("Retry")
                    }
                }
            }
        }
    }
}
