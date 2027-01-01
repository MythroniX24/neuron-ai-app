package com.neuron.ai.core.voice

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.security.SecureCredentialStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

interface VoiceSettingsRepository {
    val voiceSettings: Flow<VoiceSettings>
    val cloudKeyVersion: StateFlow<Int>

    suspend fun setSttEngine(engine: SttEngineType)
    suspend fun setTtsEngine(engine: TtsEngineType)
    suspend fun setActiveSttModelId(modelId: String)
    suspend fun setActiveTtsModelId(modelId: String)
    suspend fun setActiveVoiceName(voiceName: String?)
    suspend fun setKokoroSpeakerId(speakerId: Int)
    suspend fun setSpeechRate(rate: Float)
    suspend fun setSpeechPitch(pitch: Float)
    suspend fun setSttLanguage(language: String)
    suspend fun setAutoStopOnSilence(enabled: Boolean)
    suspend fun setAutoSendVoice(enabled: Boolean)
    suspend fun setNoiseSuppression(enabled: Boolean)
    suspend fun setFallbackToSystemOnFailure(enabled: Boolean)
    suspend fun setAutoLoadModelsOnStartup(enabled: Boolean)
    suspend fun setInferenceThreads(threads: Int)
    suspend fun saveCloudSttConfig(engine: SttEngineType, config: CloudSttConfig)
    suspend fun saveCloudTtsConfig(engine: TtsEngineType, config: CloudTtsConfig)

    suspend fun getCloudSttApiKey(engine: SttEngineType): String?
    suspend fun setCloudSttApiKey(engine: SttEngineType, apiKey: String)
    suspend fun getCloudTtsApiKey(engine: TtsEngineType): String?
    suspend fun setCloudTtsApiKey(engine: TtsEngineType, apiKey: String)
}

@Serializable
private data class StoredCloudSttEntry(
    val baseUrl: String = "",
    val model: String = "",
    val language: String = "auto",
    val region: String = "eastus",
    val customHeaderName: String = "",
    val customHeaderValue: String = ""
)

@Serializable
private data class StoredCloudTtsEntry(
    val baseUrl: String = "",
    val model: String = "",
    val voiceId: String = "",
    val region: String = "eastus",
    val responseFormat: String = "mp3",
    val customHeaderName: String = "",
    val customHeaderValue: String = ""
)

private val Context.voiceDataStore by preferencesDataStore(name = "neuron_voice_settings")

class VoiceSettingsRepositoryImpl(
    context: Context,
    private val dispatchers: DispatcherProvider,
    private val credentials: SecureCredentialStore? = null,
    private val globalSecretsVault: com.neuron.ai.core.security.GlobalSecretsVault? = null
) : VoiceSettingsRepository {

    private val dataStore = context.applicationContext.voiceDataStore
    private val json = Json { ignoreUnknownKeys = true }

    private val _cloudKeyVersion = MutableStateFlow(0)
    override val cloudKeyVersion: StateFlow<Int> = _cloudKeyVersion.asStateFlow()

    override val voiceSettings: Flow<VoiceSettings> = dataStore.data.map { prefs ->
        val sttMap = decodeCloudSttMap(prefs[KEY_CLOUD_STT_CONFIGS])
        val ttsMap = decodeCloudTtsMap(prefs[KEY_CLOUD_TTS_CONFIGS])
        VoiceSettings(
            sttEngine = SttEngineType.fromNameOrDefault(prefs[KEY_STT_ENGINE]),
            ttsEngine = TtsEngineType.fromNameOrDefault(prefs[KEY_TTS_ENGINE]),
            activeSttModelId = prefs[KEY_ACTIVE_STT_MODEL] ?: "whisper-tiny-gguf",
            activeTtsModelId = prefs[KEY_ACTIVE_TTS_MODEL] ?: "kokoro-tts-82m",
            activeVoiceName = prefs[KEY_ACTIVE_VOICE_NAME],
            kokoroSpeakerId = prefs[KEY_KOKORO_SPEAKER_ID] ?: 1,
            speechRate = (prefs[KEY_SPEECH_RATE] ?: 1.0f).coerceIn(0.5f, 2.0f),
            speechPitch = (prefs[KEY_SPEECH_PITCH] ?: 1.0f).coerceIn(0.75f, 1.5f),
            sttLanguage = prefs[KEY_STT_LANGUAGE] ?: "auto",
            autoStopOnSilence = prefs[KEY_AUTO_STOP_SILENCE] ?: true,
            autoSendVoice = prefs[KEY_AUTO_SEND_VOICE] ?: false,
            noiseSuppression = prefs[KEY_NOISE_SUPPRESSION] ?: true,
            fallbackToSystemOnFailure = prefs[KEY_FALLBACK_TO_SYSTEM] ?: true,
            autoLoadModelsOnStartup = prefs[KEY_AUTO_LOAD_MODELS] ?: false,
            inferenceThreads = (prefs[KEY_INFERENCE_THREADS] ?: 2).coerceIn(1, 6),
            cloudSttConfigs = sttMap,
            cloudTtsConfigs = ttsMap
        )
    }

    override suspend fun setSttEngine(engine: SttEngineType) {
        dataStore.edit { prefs -> prefs[KEY_STT_ENGINE] = engine.name }
    }

    override suspend fun setTtsEngine(engine: TtsEngineType) {
        dataStore.edit { prefs -> prefs[KEY_TTS_ENGINE] = engine.name }
    }

    override suspend fun setActiveSttModelId(modelId: String) {
        dataStore.edit { prefs -> prefs[KEY_ACTIVE_STT_MODEL] = modelId }
    }

    override suspend fun setActiveTtsModelId(modelId: String) {
        dataStore.edit { prefs -> prefs[KEY_ACTIVE_TTS_MODEL] = modelId }
    }

    override suspend fun setActiveVoiceName(voiceName: String?) {
        dataStore.edit { prefs ->
            if (voiceName != null) {
                prefs[KEY_ACTIVE_VOICE_NAME] = voiceName
            } else {
                prefs.remove(KEY_ACTIVE_VOICE_NAME)
            }
        }
    }

    override suspend fun setKokoroSpeakerId(speakerId: Int) {
        dataStore.edit { prefs -> prefs[KEY_KOKORO_SPEAKER_ID] = speakerId.coerceIn(0, 10) }
    }

    override suspend fun setSpeechRate(rate: Float) {
        dataStore.edit { prefs -> prefs[KEY_SPEECH_RATE] = rate.coerceIn(0.5f, 2.0f) }
    }

    override suspend fun setSpeechPitch(pitch: Float) {
        dataStore.edit { prefs -> prefs[KEY_SPEECH_PITCH] = pitch.coerceIn(0.75f, 1.5f) }
    }

    override suspend fun setSttLanguage(language: String) {
        dataStore.edit { prefs -> prefs[KEY_STT_LANGUAGE] = language.ifBlank { "auto" } }
    }

    override suspend fun setAutoStopOnSilence(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[KEY_AUTO_STOP_SILENCE] = enabled }
    }

    override suspend fun setAutoSendVoice(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[KEY_AUTO_SEND_VOICE] = enabled }
    }

    override suspend fun setNoiseSuppression(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[KEY_NOISE_SUPPRESSION] = enabled }
    }

    override suspend fun setFallbackToSystemOnFailure(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[KEY_FALLBACK_TO_SYSTEM] = enabled }
    }

    override suspend fun setAutoLoadModelsOnStartup(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[KEY_AUTO_LOAD_MODELS] = enabled }
    }

    override suspend fun setInferenceThreads(threads: Int) {
        dataStore.edit { prefs -> prefs[KEY_INFERENCE_THREADS] = threads.coerceIn(1, 6) }
    }

    override suspend fun saveCloudSttConfig(engine: SttEngineType, config: CloudSttConfig) {
        dataStore.edit { prefs ->
            val current = decodeRawSttMap(prefs[KEY_CLOUD_STT_CONFIGS]).toMutableMap()
            current[engine.name] = StoredCloudSttEntry(
                baseUrl = config.baseUrl.trim(),
                model = config.model.trim(),
                language = config.language.trim().ifBlank { "auto" },
                region = config.region.trim().ifBlank { "eastus" },
                customHeaderName = config.customHeaderName.trim(),
                customHeaderValue = config.customHeaderValue.trim()
            )
            prefs[KEY_CLOUD_STT_CONFIGS] = json.encodeToString(current)
        }
    }

    override suspend fun saveCloudTtsConfig(engine: TtsEngineType, config: CloudTtsConfig) {
        dataStore.edit { prefs ->
            val current = decodeRawTtsMap(prefs[KEY_CLOUD_TTS_CONFIGS]).toMutableMap()
            current[engine.name] = StoredCloudTtsEntry(
                baseUrl = config.baseUrl.trim(),
                model = config.model.trim(),
                voiceId = config.voiceId.trim(),
                region = config.region.trim().ifBlank { "eastus" },
                responseFormat = config.responseFormat.trim().ifBlank { "mp3" },
                customHeaderName = config.customHeaderName.trim(),
                customHeaderValue = config.customHeaderValue.trim()
            )
            prefs[KEY_CLOUD_TTS_CONFIGS] = json.encodeToString(current)
        }
    }

    override suspend fun getCloudSttApiKey(engine: SttEngineType): String? = withContext(dispatchers.io) {
        credentials?.get(sttKeyAlias(engine))?.let { raw ->
            globalSecretsVault?.resolvePlaceholders(raw) ?: raw
        }
    }

    override suspend fun setCloudSttApiKey(engine: SttEngineType, apiKey: String) {
        withContext(dispatchers.io) {
            val trimmed = apiKey.trim()
            if (trimmed.isEmpty()) {
                credentials?.remove(sttKeyAlias(engine))
            } else {
                credentials?.put(sttKeyAlias(engine), trimmed)
            }
        }
        _cloudKeyVersion.value = _cloudKeyVersion.value + 1
    }

    override suspend fun getCloudTtsApiKey(engine: TtsEngineType): String? = withContext(dispatchers.io) {
        credentials?.get(ttsKeyAlias(engine))?.let { raw ->
            globalSecretsVault?.resolvePlaceholders(raw) ?: raw
        }
    }

    override suspend fun setCloudTtsApiKey(engine: TtsEngineType, apiKey: String) {
        withContext(dispatchers.io) {
            val trimmed = apiKey.trim()
            if (trimmed.isEmpty()) {
                credentials?.remove(ttsKeyAlias(engine))
            } else {
                credentials?.put(ttsKeyAlias(engine), trimmed)
            }
        }
        _cloudKeyVersion.value = _cloudKeyVersion.value + 1
    }

    private fun decodeRawSttMap(raw: String?): Map<String, StoredCloudSttEntry> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            json.decodeFromString<Map<String, StoredCloudSttEntry>>(raw)
        }.getOrDefault(emptyMap())
    }

    private fun decodeRawTtsMap(raw: String?): Map<String, StoredCloudTtsEntry> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            json.decodeFromString<Map<String, StoredCloudTtsEntry>>(raw)
        }.getOrDefault(emptyMap())
    }

    private fun decodeCloudSttMap(raw: String?): Map<SttEngineType, CloudSttConfig> {
        return decodeRawSttMap(raw).entries.mapNotNull { (key, value) ->
            val engine = SttEngineType.entries.firstOrNull { it.name == key } ?: return@mapNotNull null
            engine to CloudSttConfig(
                baseUrl = value.baseUrl,
                model = value.model,
                language = value.language,
                region = value.region,
                customHeaderName = value.customHeaderName,
                customHeaderValue = value.customHeaderValue
            )
        }.toMap()
    }

    private fun decodeCloudTtsMap(raw: String?): Map<TtsEngineType, CloudTtsConfig> {
        return decodeRawTtsMap(raw).entries.mapNotNull { (key, value) ->
            val engine = TtsEngineType.entries.firstOrNull { it.name == key } ?: return@mapNotNull null
            engine to CloudTtsConfig(
                baseUrl = value.baseUrl,
                model = value.model,
                voiceId = value.voiceId,
                region = value.region,
                responseFormat = value.responseFormat,
                customHeaderName = value.customHeaderName,
                customHeaderValue = value.customHeaderValue
            )
        }.toMap()
    }

    companion object {
        val KEY_STT_ENGINE = stringPreferencesKey("voice_stt_engine")
        val KEY_TTS_ENGINE = stringPreferencesKey("voice_tts_engine")
        val KEY_ACTIVE_STT_MODEL = stringPreferencesKey("voice_active_stt_model")
        val KEY_ACTIVE_TTS_MODEL = stringPreferencesKey("voice_active_tts_model")
        val KEY_ACTIVE_VOICE_NAME = stringPreferencesKey("voice_active_voice_name")
        val KEY_KOKORO_SPEAKER_ID = intPreferencesKey("voice_kokoro_speaker_id")
        val KEY_SPEECH_RATE = floatPreferencesKey("voice_speech_rate")
        val KEY_SPEECH_PITCH = floatPreferencesKey("voice_speech_pitch")
        val KEY_STT_LANGUAGE = stringPreferencesKey("voice_stt_language")
        val KEY_AUTO_STOP_SILENCE = booleanPreferencesKey("voice_auto_stop_silence")
        val KEY_AUTO_SEND_VOICE = booleanPreferencesKey("voice_auto_send_voice")
        val KEY_NOISE_SUPPRESSION = booleanPreferencesKey("voice_noise_suppression")
        val KEY_FALLBACK_TO_SYSTEM = booleanPreferencesKey("voice_fallback_to_system")
        val KEY_AUTO_LOAD_MODELS = booleanPreferencesKey("voice_auto_load_models")
        val KEY_INFERENCE_THREADS = intPreferencesKey("voice_inference_threads")
        val KEY_CLOUD_STT_CONFIGS = stringPreferencesKey("voice_cloud_stt_configs")
        val KEY_CLOUD_TTS_CONFIGS = stringPreferencesKey("voice_cloud_tts_configs")

        fun sttKeyAlias(engine: SttEngineType): String = "voice_cloud_stt_api_key_${engine.name}"
        fun ttsKeyAlias(engine: TtsEngineType): String = "voice_cloud_tts_api_key_${engine.name}"
    }
}
