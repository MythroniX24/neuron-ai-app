package com.neuron.ai.data.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Base64
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.log.Logger
import com.neuron.ai.core.voice.CloudTtsConfig
import com.neuron.ai.core.voice.TtsEngineType
import com.neuron.ai.core.voice.TtsSpokenProgress
import com.neuron.ai.core.voice.VoiceEngineLoadState
import com.neuron.ai.core.voice.VoiceFallbackNotice
import com.neuron.ai.core.voice.VoiceModelArchitecture
import com.neuron.ai.core.voice.VoiceModelCategory
import com.neuron.ai.core.voice.VoiceModelDefinition
import com.neuron.ai.core.voice.VoiceSettings
import com.neuron.ai.core.voice.VoiceSettingsRepository
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

class TextToSpeechManager(
    private val context: Context,
    private val settingsRepository: VoiceSettingsRepository,
    private val modelManager: VoiceModelManager,
    private val dispatchers: DispatcherProvider,
    private val logger: Logger? = null,
    httpClient: OkHttpClient? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatchers.main)
    private val json = Json { ignoreUnknownKeys = true }

    private val client: OkHttpClient by lazy {
        (httpClient ?: OkHttpClient()).newBuilder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    private val modelLock = Mutex()
    private var sherpaTts: OfflineTts? = null
    private var loadedModelId: String? = null
    private var loadedThreads: Int = -1

    private var androidTts: TextToSpeech? = null
    @Volatile
    private var isAndroidTtsInitialized = false
    private var activeSpeakJob: Job? = null
    @Volatile
    private var activeAudioTrack: AudioTrack? = null
    @Volatile
    private var activeMediaPlayer: MediaPlayer? = null

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking.asStateFlow()

    private val _currentUtteranceId = MutableStateFlow<String?>(null)
    val currentUtteranceId: StateFlow<String?> = _currentUtteranceId.asStateFlow()

    private val _activeSpeechProgress = MutableStateFlow<TtsSpokenProgress?>(null)
    val activeSpeechProgress: StateFlow<TtsSpokenProgress?> = _activeSpeechProgress.asStateFlow()

    private val _availableVoices = MutableStateFlow<List<android.speech.tts.Voice>>(emptyList())
    val availableVoices: StateFlow<List<android.speech.tts.Voice>> = _availableVoices.asStateFlow()

    private val _isUsingFallback = MutableStateFlow(false)
    val isUsingFallback: StateFlow<Boolean> = _isUsingFallback.asStateFlow()

    private val _fallbackNotice = MutableStateFlow<VoiceFallbackNotice?>(null)
    val fallbackNotice: StateFlow<VoiceFallbackNotice?> = _fallbackNotice.asStateFlow()

    private val _loadState = MutableStateFlow<VoiceEngineLoadState>(VoiceEngineLoadState.Unloaded)
    val loadState: StateFlow<VoiceEngineLoadState> = _loadState.asStateFlow()

    private val _activeEngineLabel = MutableStateFlow("System Text-to-Speech")
    val activeEngineLabel: StateFlow<String> = _activeEngineLabel.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    @Volatile
    private var lastSpokenCleanText: String = ""
    @Volatile
    private var expectedFinalUtteranceId: String? = null
    @Volatile
    private var currentChunkOffsets: List<Int> = emptyList()

    init {
        scope.launch {
            kotlinx.coroutines.delay(1_400L)
            if (!isAndroidTtsInitialized && androidTts == null) {
                initAndroidTts()
            }
            val settings = settingsRepository.voiceSettings.first()
            if (settings.autoLoadModelsOnStartup && settings.ttsEngine == TtsEngineType.AI_MODEL) {
                if (modelManager.isModelDownloaded(settings.activeTtsModelId)) {
                    loadModel(settings.activeTtsModelId)
                }
            }
        }
    }

    private fun initAndroidTts() {
        androidTts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                androidTts?.language = Locale.getDefault()
                androidTts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        _isSpeaking.value = true
                        _currentUtteranceId.value = utteranceId?.substringBefore("::")
                    }

                    override fun onDone(utteranceId: String?) {
                        if (utteranceId == null || utteranceId == expectedFinalUtteranceId) {
                            _isSpeaking.value = false
                            _currentUtteranceId.value = null
                            _activeSpeechProgress.value = null
                        }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        _isSpeaking.value = false
                        _currentUtteranceId.value = null
                        _activeSpeechProgress.value = null
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        _isSpeaking.value = false
                        _currentUtteranceId.value = null
                        _activeSpeechProgress.value = null
                        logger?.w("TextToSpeechManager", "TTS error code $errorCode for utterance $utteranceId")
                    }

                    override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
                        if (utteranceId != null && start >= 0) {
                            val text = lastSpokenCleanText
                            val chunkIndex = utteranceId.substringAfter("::", "0").toIntOrNull() ?: 0
                            val chunkBase = currentChunkOffsets.getOrElse(chunkIndex) { 0 }
                            val absStart = chunkBase + start
                            val absEnd = chunkBase + end
                            val word = if (absEnd <= text.length && absStart < absEnd) {
                                text.substring(absStart, absEnd).trim()
                            } else {
                                ""
                            }
                            if (word.isNotBlank()) {
                                val cleanId = utteranceId.substringBefore("::")
                                val priorText = if (absStart <= text.length) text.substring(0, absStart) else ""
                                val wordOccurrence = Regex("""(?i)\b${Regex.escape(word)}\b""").findAll(priorText).count()
                                _activeSpeechProgress.value = TtsSpokenProgress(
                                    utteranceId = cleanId,
                                    start = absStart,
                                    end = absEnd,
                                    word = word,
                                    wordOccurrence = wordOccurrence
                                )
                            }
                        }
                    }
                })
                isAndroidTtsInitialized = true
                _availableVoices.value = getAvailableVoices()
            } else {
                logger?.w("TextToSpeechManager", "Failed to initialize Android TextToSpeech, status=$status")
            }
        }
    }

    fun getAvailableVoices(): List<android.speech.tts.Voice> {
        if (!isAndroidTtsInitialized && androidTts == null) {
            initAndroidTts()
        }
        return androidTts?.voices?.toList()?.sortedWith(
            compareByDescending<android.speech.tts.Voice> { it.quality }
                .thenBy { it.name }
        ).orEmpty()
    }

    fun clearFallbackNotice() {
        _fallbackNotice.value = null
        _isUsingFallback.value = false
    }

    fun clearError() {
        _lastError.value = null
    }

    suspend fun loadModel(modelId: String): Result<VoiceEngineLoadState.Loaded> = withContext(dispatchers.io) {
        val resolved = modelManager.resolveModelFiles(modelId)
            ?: return@withContext Result.failure(IllegalStateException("TTS model '$modelId' is not downloaded yet"))
        val settings = settingsRepository.voiceSettings.first()
        val threads = settings.inferenceThreads

        modelLock.withLock {
            if (sherpaTts != null &&
                loadedModelId == modelId &&
                loadedThreads == threads &&
                _loadState.value is VoiceEngineLoadState.Loaded
            ) {
                return@withLock Result.success(_loadState.value as VoiceEngineLoadState.Loaded)
            }

            _loadState.value = VoiceEngineLoadState.Loading(modelId, resolved.definition.name)
            val startMs = System.currentTimeMillis()
            try {
                runCatching { sherpaTts?.release() }
                sherpaTts = null
                loadedModelId = null

                val espeakPath = resolved.espeakDataDir?.absolutePath.orEmpty()
                val lexiconPath = resolved.lexiconFile?.absolutePath.orEmpty()

                val modelConfig = when (resolved.definition.architecture) {
                    VoiceModelArchitecture.KOKORO -> OfflineTtsModelConfig(
                        kokoro = OfflineTtsKokoroModelConfig(
                            model = resolved.mainModel!!.absolutePath,
                            voices = resolved.voicesFile!!.absolutePath,
                            tokens = resolved.tokensFile.absolutePath,
                            dataDir = espeakPath,
                            lexicon = lexiconPath,
                            lang = "en"
                        ),
                        numThreads = threads.coerceAtLeast(2),
                        provider = "cpu"
                    )
                    VoiceModelArchitecture.PIPER_VITS -> OfflineTtsModelConfig(
                        vits = OfflineTtsVitsModelConfig(
                            model = resolved.mainModel!!.absolutePath,
                            tokens = resolved.tokensFile.absolutePath,
                            lexicon = lexiconPath,
                            dataDir = espeakPath
                        ),
                        numThreads = threads,
                        provider = "cpu"
                    )
                    else -> throw IllegalArgumentException("Model ${resolved.definition.name} is not a TTS model")
                }

                val instance = OfflineTts(
                    assetManager = null,
                    config = OfflineTtsConfig(
                        model = modelConfig,
                        maxNumSentences = 1,
                        silenceScale = 0.2f
                    )
                )
                sherpaTts = instance
                loadedModelId = modelId
                loadedThreads = threads

                val elapsed = System.currentTimeMillis() - startMs
                val loaded = VoiceEngineLoadState.Loaded(
                    modelId = modelId,
                    modelName = resolved.definition.name,
                    loadTimeMs = elapsed,
                    threads = threads
                )
                _loadState.value = loaded
                Result.success(loaded)
            } catch (t: Throwable) {
                sherpaTts = null
                loadedModelId = null
                val msg = t.message ?: t.javaClass.simpleName
                logger?.w("TextToSpeechManager", "Failed loading TTS model $modelId: $msg", t)
                _loadState.value = VoiceEngineLoadState.Error(modelId, msg)
                Result.failure(Exception(msg, t))
            }
        }
    }

    fun unloadModel() {
        scope.launch(dispatchers.io) {
            modelLock.withLock {
                runCatching { sherpaTts?.release() }
                sherpaTts = null
                loadedModelId = null
                loadedThreads = -1
                _loadState.value = VoiceEngineLoadState.Unloaded
            }
        }
    }

    fun speak(rawMarkdown: String, utteranceId: String = UUID.randomUUID().toString()) {
        val cleanText = cleanMarkdownForSpeech(rawMarkdown)
        if (cleanText.isBlank()) return

        stop()
        _lastError.value = null
        _fallbackNotice.value = null
        _isUsingFallback.value = false

        activeSpeakJob = scope.launch {
            val settings = settingsRepository.voiceSettings.first()
            lastSpokenCleanText = cleanText

            when (settings.ttsEngine) {
                TtsEngineType.SYSTEM -> {
                    _activeEngineLabel.value = "System Text-to-Speech"
                    speakWithAndroidTts(cleanText, utteranceId, settings)
                }

                TtsEngineType.AI_MODEL -> {
                    val def = VoiceModelDefinition.PRESET_MODELS.firstOrNull { it.id == settings.activeTtsModelId }
                    val modelLabel = def?.name ?: "Neural AI Voice"

                    if (!modelManager.isModelDownloaded(settings.activeTtsModelId)) {
                        handleFallbackOrError(
                            cleanText = cleanText,
                            utteranceId = utteranceId,
                            settings = settings,
                            requestedLabel = modelLabel,
                            reason = "Model not downloaded"
                        )
                        return@launch
                    }

                    _activeEngineLabel.value = modelLabel
                    _isSpeaking.value = true
                    _currentUtteranceId.value = utteranceId

                    val loadRes = loadModel(settings.activeTtsModelId)
                    if (loadRes.isFailure) {
                        val reason = loadRes.exceptionOrNull()?.message ?: "Failed to load model"
                        handleFallbackOrError(
                            cleanText = cleanText,
                            utteranceId = utteranceId,
                            settings = settings,
                            requestedLabel = modelLabel,
                            reason = reason
                        )
                        return@launch
                    }

                    val speakerSid = if (def?.architecture == VoiceModelArchitecture.KOKORO) {
                        settings.kokoroSpeakerId
                    } else {
                        0
                    }

                    val synthResult = withContext(dispatchers.io) {
                        speakWithSherpaTts(
                            text = cleanText,
                            utteranceId = utteranceId,
                            speakerId = speakerSid,
                            speed = settings.speechRate.coerceIn(0.6f, 2.0f)
                        )
                    }

                    synthResult.onFailure { err ->
                        if (err !is CancellationException) {
                            handleFallbackOrError(
                                cleanText = cleanText,
                                utteranceId = utteranceId,
                                settings = settings,
                                requestedLabel = modelLabel,
                                reason = err.message ?: "Neural synthesis failed"
                            )
                        }
                    }.onSuccess {
                        _isSpeaking.value = false
                        _currentUtteranceId.value = null
                        _activeSpeechProgress.value = null
                    }
                }

                else -> {
                    val cloudEngine = settings.ttsEngine
                    val cloudConfig = settings.effectiveCloudTtsConfig(cloudEngine)
                    val apiKey = settingsRepository.getCloudTtsApiKey(cloudEngine).orEmpty()

                    if (apiKey.isBlank() && cloudEngine != TtsEngineType.CUSTOM_API) {
                        handleFallbackOrError(
                            cleanText = cleanText,
                            utteranceId = utteranceId,
                            settings = settings,
                            requestedLabel = cloudEngine.label,
                            reason = "Missing API key"
                        )
                        return@launch
                    }

                    _activeEngineLabel.value = cloudEngine.label
                    _isSpeaking.value = true
                    _currentUtteranceId.value = utteranceId

                    val cloudRes = withContext(dispatchers.io) {
                        speakWithCloudApi(
                            engine = cloudEngine,
                            config = cloudConfig,
                            apiKey = apiKey,
                            text = cleanText,
                            speed = settings.speechRate.coerceIn(0.5f, 2.0f)
                        )
                    }

                    cloudRes.onFailure { err ->
                        if (err !is CancellationException) {
                            handleFallbackOrError(
                                cleanText = cleanText,
                                utteranceId = utteranceId,
                                settings = settings,
                                requestedLabel = cloudEngine.label,
                                reason = err.message ?: "Cloud TTS request failed"
                            )
                        }
                    }.onSuccess {
                        _isSpeaking.value = false
                        _currentUtteranceId.value = null
                        _activeSpeechProgress.value = null
                    }
                }
            }
        }
    }

    private fun handleFallbackOrError(
        cleanText: String,
        utteranceId: String,
        settings: VoiceSettings,
        requestedLabel: String,
        reason: String
    ) {
        if (settings.fallbackToSystemOnFailure) {
            val notice = VoiceFallbackNotice(
                channel = VoiceModelCategory.TTS,
                requestedEngineLabel = requestedLabel,
                fallbackEngineLabel = "System Text-to-Speech",
                reason = reason
            )
            _fallbackNotice.value = notice
            _isUsingFallback.value = true
            _activeEngineLabel.value = "System Text-to-Speech (Fallback)"
            logger?.w("TextToSpeechManager", notice.bannerMessage)
            speakWithAndroidTts(cleanText, utteranceId, settings)
        } else {
            _isSpeaking.value = false
            _currentUtteranceId.value = null
            _activeSpeechProgress.value = null
            _lastError.value = "$requestedLabel unavailable: $reason"
        }
    }

    private suspend fun speakWithSherpaTts(
        text: String,
        utteranceId: String,
        speakerId: Int,
        speed: Float
    ): Result<Unit> {
        val engine = modelLock.withLock { sherpaTts }
            ?: return Result.failure(IllegalStateException("TTS model is not loaded"))

        return try {
            val sentences = splitIntoSpeechSentences(text, maxChars = 320)
            val sampleRate = engine.sampleRate().coerceAtLeast(16000)
            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_FLOAT
            ).coerceAtLeast(4096)

            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setSampleRate(sampleRate)
                        .build()
                )
                .setBufferSizeInBytes(minBuf * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            activeAudioTrack = track
            track.play()

            var textCursor = 0
            for (sentence in sentences) {
                if (!_isSpeaking.value) break
                val startIdx = text.indexOf(sentence, textCursor).takeIf { it >= 0 } ?: textCursor
                textCursor = startIdx + sentence.length

                // Emit first word of sentence cleanly so karaoke indicator follows active sentence
                val firstWord = Regex("""\S+""").find(sentence)?.value.orEmpty()
                if (firstWord.isNotBlank()) {
                    val prior = text.substring(0, startIdx)
                    val occ = Regex("""(?i)\b${Regex.escape(firstWord)}\b""").findAll(prior).count()
                    _activeSpeechProgress.value = TtsSpokenProgress(
                        utteranceId = utteranceId,
                        start = startIdx,
                        end = startIdx + firstWord.length,
                        word = firstWord,
                        wordOccurrence = occ
                    )
                }

                val generated = engine.generate(
                    text = sentence,
                    sid = speakerId.coerceIn(0, (engine.numSpeakers() - 1).coerceAtLeast(0)),
                    speed = speed
                )
                val samples = generated.samples
                var offset = 0
                val chunk = 2048
                while (offset < samples.size && _isSpeaking.value) {
                    val len = minOf(chunk, samples.size - offset)
                    val written = track.write(samples, offset, len, AudioTrack.WRITE_BLOCKING)
                    if (written < 0) break
                    offset += written
                }
            }

            runCatching {
                track.stop()
                track.release()
            }
            if (activeAudioTrack === track) activeAudioTrack = null
            Result.success(Unit)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            runCatching {
                activeAudioTrack?.stop()
                activeAudioTrack?.release()
            }
            activeAudioTrack = null
            Result.failure(Exception(t.message ?: "Local neural TTS failed", t))
        }
    }

    private suspend fun speakWithCloudApi(
        engine: TtsEngineType,
        config: CloudTtsConfig,
        apiKey: String,
        text: String,
        speed: Float
    ): Result<Unit> {
        var tempFile: File? = null
        return try {
            val trimmedText = text.take(4000)
            val ext = if (engine == TtsEngineType.CARTESIA) "wav" else "mp3"
            val requestBuilder = when (engine) {
                TtsEngineType.OPENAI_TTS,
                TtsEngineType.CUSTOM_API -> {
                    val base = config.baseUrl.trimEnd('/')
                    val endpoint = if (base.endsWith("/audio/speech")) base else "$base/audio/speech"
                    val model = config.model.ifBlank { engine.defaultModel }
                    val voice = config.voiceId.ifBlank { engine.defaultVoice }
                    val format = config.responseFormat.ifBlank { "mp3" }
                    val payload = """
                        {
                          "model": ${jsonEscape(model)},
                          "input": ${jsonEscape(trimmedText)},
                          "voice": ${jsonEscape(voice)},
                          "response_format": ${jsonEscape(format)},
                          "speed": $speed
                        }
                    """.trimIndent()
                    Request.Builder()
                        .url(endpoint)
                        .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                        .apply {
                            if (apiKey.isNotBlank()) header("Authorization", "Bearer $apiKey")
                        }
                }

                TtsEngineType.ELEVENLABS_TTS -> {
                    val base = config.baseUrl.trimEnd('/')
                    val voice = config.voiceId.ifBlank { engine.defaultVoice }
                    val model = config.model.ifBlank { engine.defaultModel }
                    val endpoint = "$base/v1/text-to-speech/$voice"
                    val payload = """
                        {
                          "text": ${jsonEscape(trimmedText)},
                          "model_id": ${jsonEscape(model)}
                        }
                    """.trimIndent()
                    Request.Builder()
                        .url(endpoint)
                        .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                        .header("xi-api-key", apiKey)
                        .header("Accept", "audio/mpeg")
                }

                TtsEngineType.DEEPGRAM_TTS -> {
                    val base = config.baseUrl.trimEnd('/')
                    val voice = config.voiceId.ifBlank { engine.defaultVoice }
                    val endpoint = "$base/v1/speak?model=$voice"
                    val payload = """{"text": ${jsonEscape(trimmedText)}}"""
                    Request.Builder()
                        .url(endpoint)
                        .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                        .header("Authorization", "Token $apiKey")
                }

                TtsEngineType.CARTESIA -> {
                    val base = config.baseUrl.trimEnd('/')
                    val voice = config.voiceId.ifBlank { engine.defaultVoice }
                    val model = config.model.ifBlank { engine.defaultModel }
                    val payload = """
                        {
                          "model_id": ${jsonEscape(model)},
                          "transcript": ${jsonEscape(trimmedText)},
                          "voice": {"mode": "id", "id": ${jsonEscape(voice)}},
                          "output_format": {"container": "wav", "encoding": "pcm_s16le", "sample_rate": 24000}
                        }
                    """.trimIndent()
                    Request.Builder()
                        .url("$base/tts/bytes")
                        .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                        .header("X-API-Key", apiKey)
                        .header("Cartesia-Version", "2024-06-10")
                }

                TtsEngineType.GOOGLE_CLOUD_TTS -> {
                    val base = config.baseUrl.trimEnd('/')
                    val voiceName = config.voiceId.ifBlank { engine.defaultVoice }
                    val lang = voiceName.split("-").take(2).joinToString("-").ifBlank { "en-US" }
                    val payload = """
                        {
                          "input": {"text": ${jsonEscape(trimmedText)}},
                          "voice": {"languageCode": ${jsonEscape(lang)}, "name": ${jsonEscape(voiceName)}},
                          "audioConfig": {"audioEncoding": "MP3", "speakingRate": $speed}
                        }
                    """.trimIndent()
                    Request.Builder()
                        .url("$base/v1/text:synthesize?key=$apiKey")
                        .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                }

                TtsEngineType.AZURE_TTS -> {
                    val region = config.region.ifBlank { "eastus" }
                    val voiceName = config.voiceId.ifBlank { engine.defaultVoice }
                    val lang = voiceName.split("-").take(2).joinToString("-").ifBlank { "en-US" }
                    val pct = (((speed - 1.0f) * 100f).toInt()).coerceIn(-50, 100)
                    val rateAttr = if (pct >= 0) "+$pct%" else "$pct%"
                    val ssml = """<speak version='1.0' xml:lang='$lang'><voice xml:lang='$lang' name='$voiceName'><prosody rate='$rateAttr'>${escapeXml(trimmedText)}</prosody></voice></speak>"""
                    Request.Builder()
                        .url("https://$region.tts.speech.microsoft.com/cognitiveservices/v1")
                        .post(ssml.toRequestBody("application/ssml+xml; charset=utf-8".toMediaType()))
                        .header("Ocp-Apim-Subscription-Key", apiKey)
                        .header("X-Microsoft-OutputFormat", "audio-16khz-128kbitrate-mono-mp3")
                }

                else -> throw IllegalStateException("${engine.label} is not supported")
            }

            if (config.customHeaderName.isNotBlank() && config.customHeaderValue.isNotBlank()) {
                requestBuilder.header(config.customHeaderName, config.customHeaderValue)
            }

            val audioBytes: ByteArray = client.newCall(requestBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val err = resp.body?.string().orEmpty().take(180)
                    throw IOException("HTTP ${resp.code}: $err")
                }
                if (engine == TtsEngineType.GOOGLE_CLOUD_TTS) {
                    val bodyStr = resp.body?.string().orEmpty()
                    val b64 = json.parseToJsonElement(bodyStr).jsonObject["audioContent"]
                        ?.jsonPrimitive?.contentOrNull
                        ?: throw IOException("Google Cloud TTS returned empty audioContent")
                    Base64.decode(b64, Base64.DEFAULT)
                } else {
                    resp.body?.bytes() ?: throw IOException("Empty audio response")
                }
            }

            tempFile = File(context.cacheDir, "neuron_cloud_tts_${UUID.randomUUID()}.$ext")
            tempFile.writeBytes(audioBytes)

            playAudioFileSuspend(tempFile)
            Result.success(Unit)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Result.failure(Exception(t.message ?: "Cloud TTS failed", t))
        } finally {
            runCatching { tempFile?.delete() }
        }
    }

    private suspend fun playAudioFileSuspend(file: File) {
        suspendCancellableCoroutine { cont ->
            val player = MediaPlayer()
            activeMediaPlayer = player
            try {
                player.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                player.setDataSource(file.absolutePath)
                player.setOnCompletionListener {
                    runCatching { it.release() }
                    if (activeMediaPlayer === it) activeMediaPlayer = null
                    if (cont.isActive) cont.resume(Unit)
                }
                player.setOnErrorListener { mp, what, extra ->
                    runCatching { mp.release() }
                    if (activeMediaPlayer === mp) activeMediaPlayer = null
                    if (cont.isActive) cont.resume(Unit)
                    true
                }
                player.prepare()
                player.start()
            } catch (t: Throwable) {
                runCatching { player.release() }
                if (activeMediaPlayer === player) activeMediaPlayer = null
                if (cont.isActive) cont.resume(Unit)
            }

            cont.invokeOnCancellation {
                runCatching {
                    if (player.isPlaying) player.stop()
                    player.release()
                }
                if (activeMediaPlayer === player) activeMediaPlayer = null
            }
        }
    }

    private fun speakWithAndroidTts(text: String, utteranceId: String, settings: VoiceSettings) {
        if (!isAndroidTtsInitialized || androidTts == null) {
            initAndroidTts()
            _isSpeaking.value = false
            _currentUtteranceId.value = null
            _lastError.value = "Android System TTS engine is still initializing — please try again."
            return
        }

        androidTts?.let { engine ->
            engine.stop()
            if (!settings.activeVoiceName.isNullOrBlank()) {
                val matched = engine.voices?.firstOrNull { it.name == settings.activeVoiceName }
                if (matched != null) runCatching { engine.voice = matched }
            }
            engine.setSpeechRate(settings.speechRate.coerceIn(0.5f, 2.0f))
            engine.setPitch(settings.speechPitch.coerceIn(0.75f, 1.5f))

            val params = Bundle().apply {
                putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, utteranceId)
            }
            _currentUtteranceId.value = utteranceId
            _isSpeaking.value = true

            val chunks = splitTextIntoChunks(text, 3500)
            if (chunks.isEmpty()) {
                _isSpeaking.value = false
                _currentUtteranceId.value = null
                _activeSpeechProgress.value = null
                return
            }

            val offsets = mutableListOf<Int>()
            var cur = 0
            for (ch in chunks) {
                val idx = text.indexOf(ch, cur).takeIf { it >= 0 } ?: cur
                offsets.add(idx)
                cur = idx + ch.length
            }
            currentChunkOffsets = offsets
            expectedFinalUtteranceId = if (chunks.size > 1) "$utteranceId::${chunks.size - 1}" else utteranceId

            val firstStatus = engine.speak(chunks[0], TextToSpeech.QUEUE_FLUSH, params, utteranceId)
            if (firstStatus == TextToSpeech.ERROR) {
                _isSpeaking.value = false
                _currentUtteranceId.value = null
                _activeSpeechProgress.value = null
                _lastError.value = "System TTS playback failed"
                logger?.w("TextToSpeechManager", "engine.speak failed for utterance $utteranceId")
                return
            }
            for (i in 1 until chunks.size) {
                val subId = "$utteranceId::$i"
                val subParams = Bundle().apply {
                    putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, subId)
                }
                engine.speak(chunks[i], TextToSpeech.QUEUE_ADD, subParams, subId)
            }
        }
    }

    fun stop() {
        _isSpeaking.value = false
        activeSpeakJob?.cancel()
        activeSpeakJob = null
        runCatching { androidTts?.stop() }
        runCatching {
            activeAudioTrack?.stop()
            activeAudioTrack?.release()
        }
        activeAudioTrack = null
        runCatching {
            activeMediaPlayer?.let {
                if (it.isPlaying) it.stop()
                it.release()
            }
        }
        activeMediaPlayer = null
        _currentUtteranceId.value = null
        _activeSpeechProgress.value = null
    }

    fun shutdown() {
        stop()
        runCatching { androidTts?.shutdown() }
        androidTts = null
        isAndroidTtsInitialized = false
        unloadModel()
    }

    private fun jsonEscape(value: String): String {
        val sb = StringBuilder(value.length + 2).append('"')
        for (c in value) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> sb.append(c)
            }
        }
        return sb.append('"').toString()
    }

    private fun escapeXml(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    companion object {
        fun selectBestVoiceForPersona(
            allVoices: Set<android.speech.tts.Voice>?,
            isFemale: Boolean,
            preferredLocale: Locale = Locale.getDefault()
        ): android.speech.tts.Voice? {
            if (allVoices.isNullOrEmpty()) return null

            val matchingLang = allVoices.filter {
                it.locale.language.equals(preferredLocale.language, ignoreCase = true)
            }.ifEmpty {
                allVoices.filter { it.locale.language.equals("en", ignoreCase = true) }
            }.ifEmpty {
                allVoices.toList()
            }

            val femaleKeywords = listOf(
                "female", "woman", "-sfg", "-iol", "-cfl", "-end", "-hia", "-hic", "-efa",
                "f0", "f1", "voice_2", "voice_4", "eva", "jenny", "samantha"
            )
            val maleKeywords = listOf(
                "male", "man", "-tpd", "-iob", "-iom", "-enc", "-hid", "-hie", "-emc",
                "m0", "m1", "voice_1", "voice_3", "guy", "alex", "daniel"
            )

            val targetKeywords = if (isFemale) femaleKeywords else maleKeywords
            val oppositeKeywords = if (isFemale) maleKeywords else femaleKeywords

            return matchingLang.maxByOrNull { v ->
                var score = 0
                val nameLower = v.name.lowercase()
                if (targetKeywords.any { nameLower.contains(it) }) score += 100
                if (oppositeKeywords.any { nameLower.contains(it) }) score -= 50
                if (v.quality == android.speech.tts.Voice.QUALITY_VERY_HIGH) score += 30
                if (v.quality == android.speech.tts.Voice.QUALITY_HIGH) score += 20
                if (!v.isNetworkConnectionRequired) score += 10
                score
            } ?: matchingLang.firstOrNull()
        }

        fun cleanMarkdownForSpeech(raw: String): String {
            var text = raw
            text = text.replace(Regex("```[\\s\\S]*?```"), " ")
            text = text.replace(Regex("`[^`]*`"), " ")
            text = text.replace(Regex("!\\[[^\\]]*\\]\\([^\\)]*\\)"), " ")
            text = text.replace(Regex("\\[([^\\]]+)\\]\\([^\\)]*\\)"), "$1")
            text = text.replace(Regex("<[^>]*>"), " ")
            text = text.replace(Regex("(?m)^#{1,6}\\s+"), "")
            text = text.replace(Regex("[*_~#]"), "")
            text = text.replace(Regex("\\s+"), " ").trim()
            return text
        }

        private fun splitIntoSpeechSentences(text: String, maxChars: Int): List<String> {
            if (text.length <= maxChars) return listOf(text)
            val result = mutableListOf<String>()
            var remaining = text
            while (remaining.isNotEmpty()) {
                if (remaining.length <= maxChars) {
                    result.add(remaining)
                    break
                }
                val slice = remaining.substring(0, maxChars)
                val splitAt = listOf(
                    slice.lastIndexOf('.'),
                    slice.lastIndexOf('!'),
                    slice.lastIndexOf('?'),
                    slice.lastIndexOf('।'),
                    slice.lastIndexOf(',')
                ).maxOrNull()?.takeIf { it > 40 }
                    ?: slice.lastIndexOf(' ').takeIf { it > 40 }
                    ?: maxChars
                val piece = remaining.substring(0, minOf(splitAt + 1, remaining.length)).trim()
                if (piece.isNotEmpty()) result.add(piece)
                remaining = remaining.substring(minOf(splitAt + 1, remaining.length)).trim()
            }
            return result
        }

        private fun splitTextIntoChunks(text: String, maxChunkSize: Int): List<String> {
            if (text.length <= maxChunkSize) return listOf(text)
            val chunks = mutableListOf<String>()
            var start = 0
            while (start < text.length) {
                var end = (start + maxChunkSize).coerceAtMost(text.length)
                if (end < text.length) {
                    val periodIndex = text.lastIndexOf('.', end)
                    if (periodIndex > start + 100) {
                        end = periodIndex + 1
                    }
                }
                chunks.add(text.substring(start, end).trim())
                start = end
            }
            return chunks
        }
    }
}
