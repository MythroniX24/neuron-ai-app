package com.neuron.ai.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.neuron.ai.core.voice.CloudSttConfig
import com.neuron.ai.core.voice.CloudTtsConfig
import com.neuron.ai.core.voice.SttEngineType
import com.neuron.ai.core.voice.SttSessionState
import com.neuron.ai.core.voice.TtsEngineType
import com.neuron.ai.core.voice.VoiceEngineLoadState
import com.neuron.ai.core.voice.VoiceFallbackNotice
import com.neuron.ai.core.voice.VoiceModelDefinition
import com.neuron.ai.core.voice.VoiceModelStatus
import com.neuron.ai.core.voice.VoiceSettings
import com.neuron.ai.di.AppContainer
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class VoiceSettingsViewModel(
    private val container: AppContainer
) : ViewModel() {

    private val voiceRepo = container.voiceSettingsRepository
    val modelManager = container.voiceModelManager
    val ttsManager = container.textToSpeechManager
    val sttManager = container.speechToTextManager

    val voiceSettings: StateFlow<VoiceSettings> = voiceRepo.voiceSettings.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = VoiceSettings()
    )

    val modelStatuses: StateFlow<Map<String, VoiceModelStatus>> = modelManager.statusMap
    val cloudKeyVersion: StateFlow<Int> = voiceRepo.cloudKeyVersion

    val sttLoadState: StateFlow<VoiceEngineLoadState> = sttManager.loadState
    val ttsLoadState: StateFlow<VoiceEngineLoadState> = ttsManager.loadState

    val sttFallbackNotice: StateFlow<VoiceFallbackNotice?> = sttManager.fallbackNotice
    val ttsFallbackNotice: StateFlow<VoiceFallbackNotice?> = ttsManager.fallbackNotice

    val isListening: StateFlow<Boolean> = sttManager.isListening
    val sttSessionState: StateFlow<SttSessionState> = sttManager.sessionState
    val audioLevel: StateFlow<Float> = sttManager.audioLevel

    val isSpeaking: StateFlow<Boolean> = ttsManager.isSpeaking
    val activeTtsEngineLabel: StateFlow<String> = ttsManager.activeEngineLabel
    val ttsError: StateFlow<String?> = ttsManager.lastError
    val availableVoices: StateFlow<List<android.speech.tts.Voice>> = ttsManager.availableVoices

    private val _testTranscript = MutableStateFlow("")
    val testTranscript: StateFlow<String> = _testTranscript.asStateFlow()

    private val _testSttError = MutableStateFlow<String?>(null)
    val testSttError: StateFlow<String?> = _testSttError.asStateFlow()

    private val _actionStatusMessage = MutableStateFlow<String?>(null)
    val actionStatusMessage: StateFlow<String?> = _actionStatusMessage.asStateFlow()

    fun setSttEngine(engine: SttEngineType) {
        viewModelScope.launch { voiceRepo.setSttEngine(engine) }
    }

    fun setTtsEngine(engine: TtsEngineType) {
        viewModelScope.launch { voiceRepo.setTtsEngine(engine) }
    }

    fun setActiveSttModel(modelId: String) {
        viewModelScope.launch {
            voiceRepo.setActiveSttModelId(modelId)
            voiceRepo.setSttEngine(SttEngineType.AI_MODEL)
        }
    }

    fun setActiveTtsModel(modelId: String) {
        viewModelScope.launch {
            voiceRepo.setActiveTtsModelId(modelId)
            voiceRepo.setTtsEngine(TtsEngineType.AI_MODEL)
        }
    }

    fun loadSttModel(modelId: String) {
        viewModelScope.launch {
            voiceRepo.setActiveSttModelId(modelId)
            voiceRepo.setSttEngine(SttEngineType.AI_MODEL)
            val result = sttManager.loadModel(modelId)
            result.onSuccess { loaded ->
                _actionStatusMessage.value = "Loaded ${loaded.modelName} in ${loaded.loadTimeMs}ms"
            }.onFailure { err ->
                _actionStatusMessage.value = "Failed to load STT model: ${err.message}"
            }
        }
    }

    fun unloadSttModel() {
        sttManager.unloadModel()
        _actionStatusMessage.value = "Unloaded on-device STT model from memory"
    }

    fun loadTtsModel(modelId: String) {
        viewModelScope.launch {
            voiceRepo.setActiveTtsModelId(modelId)
            voiceRepo.setTtsEngine(TtsEngineType.AI_MODEL)
            val result = ttsManager.loadModel(modelId)
            result.onSuccess { loaded ->
                _actionStatusMessage.value = "Loaded ${loaded.modelName} in ${loaded.loadTimeMs}ms"
            }.onFailure { err ->
                _actionStatusMessage.value = "Failed to load TTS model: ${err.message}"
            }
        }
    }

    fun unloadTtsModel() {
        ttsManager.unloadModel()
        _actionStatusMessage.value = "Unloaded on-device TTS model from memory"
    }

    fun setActiveVoiceName(voiceName: String?) {
        viewModelScope.launch { voiceRepo.setActiveVoiceName(voiceName) }
    }

    fun setKokoroSpeakerId(speakerId: Int) {
        viewModelScope.launch { voiceRepo.setKokoroSpeakerId(speakerId) }
    }

    fun setSpeechRate(rate: Float) {
        viewModelScope.launch { voiceRepo.setSpeechRate(rate) }
    }

    fun setSpeechPitch(pitch: Float) {
        viewModelScope.launch { voiceRepo.setSpeechPitch(pitch) }
    }

    fun setSttLanguage(language: String) {
        viewModelScope.launch { voiceRepo.setSttLanguage(language) }
    }

    fun setAutoStopOnSilence(enabled: Boolean) {
        viewModelScope.launch { voiceRepo.setAutoStopOnSilence(enabled) }
    }

    fun setAutoSendVoice(enabled: Boolean) {
        viewModelScope.launch { voiceRepo.setAutoSendVoice(enabled) }
    }

    fun setNoiseSuppression(enabled: Boolean) {
        viewModelScope.launch { voiceRepo.setNoiseSuppression(enabled) }
    }

    fun setFallbackToSystemOnFailure(enabled: Boolean) {
        viewModelScope.launch { voiceRepo.setFallbackToSystemOnFailure(enabled) }
    }

    fun setAutoLoadModelsOnStartup(enabled: Boolean) {
        viewModelScope.launch { voiceRepo.setAutoLoadModelsOnStartup(enabled) }
    }

    fun setInferenceThreads(threads: Int) {
        viewModelScope.launch { voiceRepo.setInferenceThreads(threads) }
    }

    fun downloadModel(definition: VoiceModelDefinition) {
        modelManager.downloadModel(definition)
    }

    fun cancelDownload(definition: VoiceModelDefinition) {
        modelManager.cancelDownload(definition)
    }

    fun deleteModel(definition: VoiceModelDefinition) {
        val sttLoaded = (sttLoadState.value as? VoiceEngineLoadState.Loaded)?.modelId == definition.id
        if (sttLoaded) sttManager.unloadModel()
        val ttsLoaded = (ttsLoadState.value as? VoiceEngineLoadState.Loaded)?.modelId == definition.id
        if (ttsLoaded) ttsManager.unloadModel()
        modelManager.deleteModel(definition)
    }

    suspend fun getCloudSttApiKey(engine: SttEngineType): String =
        voiceRepo.getCloudSttApiKey(engine).orEmpty()

    suspend fun getCloudTtsApiKey(engine: TtsEngineType): String =
        voiceRepo.getCloudTtsApiKey(engine).orEmpty()

    fun saveCloudSttConfig(
        engine: SttEngineType,
        config: CloudSttConfig,
        apiKey: String,
        activate: Boolean
    ) {
        viewModelScope.launch {
            voiceRepo.saveCloudSttConfig(engine, config)
            voiceRepo.setCloudSttApiKey(engine, apiKey)
            if (activate) {
                voiceRepo.setSttEngine(engine)
                _actionStatusMessage.value = "Activated Cloud STT: ${engine.label}"
            } else {
                _actionStatusMessage.value = "Saved ${engine.label} settings"
            }
        }
    }

    fun saveCloudTtsConfig(
        engine: TtsEngineType,
        config: CloudTtsConfig,
        apiKey: String,
        activate: Boolean
    ) {
        viewModelScope.launch {
            voiceRepo.saveCloudTtsConfig(engine, config)
            voiceRepo.setCloudTtsApiKey(engine, apiKey)
            if (activate) {
                voiceRepo.setTtsEngine(engine)
                _actionStatusMessage.value = "Activated Cloud TTS: ${engine.label}"
            } else {
                _actionStatusMessage.value = "Saved ${engine.label} settings"
            }
        }
    }

    fun startTestMic() {
        _testSttError.value = null
        _testTranscript.value = ""
        sttManager.startListening(
            onPartial = { partial ->
                _testTranscript.value = partial
            },
            onFinal = { finalText ->
                _testTranscript.value = finalText
            },
            onError = { error ->
                _testSttError.value = error
            }
        )
    }

    fun finishTestMic() {
        sttManager.finishListening()
    }

    fun cancelTestMic() {
        sttManager.stopListening()
    }

    fun testVoice(customText: String? = null) {
        if (ttsManager.isSpeaking.value) {
            ttsManager.stop()
            return
        }
        val settings = voiceSettings.value
        val sampleText = customText?.trim()?.takeIf { it.isNotEmpty() } ?: when (settings.ttsEngine) {
            TtsEngineType.AI_MODEL -> when (settings.activeTtsModelId) {
                "kokoro-tts-82m" -> "Hello! I am your Kokoro Studio on-device neural voice running natively inside Neuron."
                "piper-voice-hi" -> "नमस्ते! मैं न्यूरॉन एआई का ऑफ़लाइन हिंदी न्यूरल वॉयस इंजन हूँ।"
                "piper-voice-ryan" -> "Hello! Piper Ryan neural voice engine is loaded and speaking offline."
                else -> "Hello! On-device Piper neural speech synthesis is active and ready."
            }
            TtsEngineType.SYSTEM -> "This is a test of the Android system text-to-speech voice."
            else -> "Hello! Testing cloud voice synthesis powered by ${settings.ttsEngine.label}."
        }
        ttsManager.speak(sampleText)
    }

    fun clearFallbackNotices() {
        sttManager.clearFallbackNotice()
        ttsManager.clearFallbackNotice()
    }

    fun clearActionMessage() {
        _actionStatusMessage.value = null
    }

    fun clearTtsError() {
        ttsManager.clearError()
    }

    fun modelDiskUsageFormatted(modelId: String): String? {
        val bytes = modelManager.modelDiskUsageBytes(modelId)
        if (bytes <= 0L) return null
        return String.format(Locale.US, "%.1f MB on disk", bytes / (1024.0 * 1024.0))
    }

    override fun onCleared() {
        super.onCleared()
        ttsManager.stop()
        sttManager.stopListening()
    }
}

class VoiceSettingsViewModelFactory(
    private val container: AppContainer
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        return VoiceSettingsViewModel(container) as T
    }
}
