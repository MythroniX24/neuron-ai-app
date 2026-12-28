package com.neuron.ai.data.voice

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.NoiseSuppressor
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Base64
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineMoonshineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.log.Logger
import com.neuron.ai.core.voice.CloudSttConfig
import com.neuron.ai.core.voice.SttEngineType
import com.neuron.ai.core.voice.SttSessionState
import com.neuron.ai.core.voice.VoiceEngineLoadState
import com.neuron.ai.core.voice.VoiceFallbackNotice
import com.neuron.ai.core.voice.VoiceLanguages
import com.neuron.ai.core.voice.VoiceModelArchitecture
import com.neuron.ai.core.voice.VoiceModelCategory
import com.neuron.ai.core.voice.VoiceModelDefinition
import com.neuron.ai.core.voice.VoiceSettings
import com.neuron.ai.core.voice.VoiceSettingsRepository
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.log10
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

class SpeechToTextManager(
    private val context: Context,
    private val settingsRepository: VoiceSettingsRepository,
    private val modelManager: VoiceModelManager,
    private val dispatchers: DispatcherProvider,
    private val logger: Logger? = null,
    httpClient: OkHttpClient? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatchers.main)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val json = Json { ignoreUnknownKeys = true }

    private val client: OkHttpClient by lazy {
        (httpClient ?: OkHttpClient()).newBuilder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    private val modelLock = Mutex()
    private var recognizer: OfflineRecognizer? = null
    private var loadedModelId: String? = null
    private var loadedLanguage: String? = null
    private var loadedThreads: Int = -1

    private var androidRecognizer: SpeechRecognizer? = null
    private var activeListenJob: Job? = null
    private val finishRecordingRequested = AtomicBoolean(false)
    private val cancelRecordingRequested = AtomicBoolean(false)

    private val _isListening = MutableStateFlow(false)
    val isListening: StateFlow<Boolean> = _isListening.asStateFlow()

    private val _audioLevel = MutableStateFlow(0f)
    val audioLevel: StateFlow<Float> = _audioLevel.asStateFlow()

    private val _sessionState = MutableStateFlow<SttSessionState>(SttSessionState.Idle)
    val sessionState: StateFlow<SttSessionState> = _sessionState.asStateFlow()

    private val _loadState = MutableStateFlow<VoiceEngineLoadState>(VoiceEngineLoadState.Unloaded)
    val loadState: StateFlow<VoiceEngineLoadState> = _loadState.asStateFlow()

    private val _fallbackNotice = MutableStateFlow<VoiceFallbackNotice?>(null)
    val fallbackNotice: StateFlow<VoiceFallbackNotice?> = _fallbackNotice.asStateFlow()

    init {
        scope.launch(dispatchers.io) {
            val settings = settingsRepository.voiceSettings.first()
            if (settings.autoLoadModelsOnStartup && settings.sttEngine == SttEngineType.AI_MODEL) {
                if (modelManager.isModelDownloaded(settings.activeSttModelId)) {
                    loadModel(settings.activeSttModelId)
                }
            }
        }
    }

    fun isRecognitionAvailable(): Boolean {
        return SpeechRecognizer.isRecognitionAvailable(context)
    }

    fun clearFallbackNotice() {
        _fallbackNotice.value = null
    }

    suspend fun loadModel(modelId: String): Result<VoiceEngineLoadState.Loaded> = withContext(dispatchers.io) {
        val resolved = modelManager.resolveModelFiles(modelId)
            ?: return@withContext Result.failure(IllegalStateException("STT model '$modelId' is not downloaded yet"))
        val settings = settingsRepository.voiceSettings.first()
        val lang = settings.sttLanguage
        val threads = settings.inferenceThreads

        modelLock.withLock {
            if (recognizer != null &&
                loadedModelId == modelId &&
                loadedLanguage == lang &&
                loadedThreads == threads &&
                _loadState.value is VoiceEngineLoadState.Loaded
            ) {
                return@withLock Result.success(_loadState.value as VoiceEngineLoadState.Loaded)
            }

            _loadState.value = VoiceEngineLoadState.Loading(modelId, resolved.definition.name)
            val startMs = System.currentTimeMillis()
            try {
                recognizer?.release()
                recognizer = null
                loadedModelId = null

                val langForWhisper = if (lang == "auto") "" else lang
                val modelConfig = when (resolved.definition.architecture) {
                    VoiceModelArchitecture.WHISPER -> OfflineModelConfig(
                        whisper = OfflineWhisperModelConfig(
                            encoder = resolved.encoderModel!!.absolutePath,
                            decoder = resolved.decoderModel!!.absolutePath,
                            language = langForWhisper,
                            task = "transcribe",
                            tailPaddings = 1000
                        ),
                        tokens = resolved.tokensFile.absolutePath,
                        modelType = "whisper",
                        numThreads = threads,
                        provider = "cpu"
                    )
                    VoiceModelArchitecture.SENSE_VOICE -> OfflineModelConfig(
                        senseVoice = OfflineSenseVoiceModelConfig(
                            model = resolved.mainModel!!.absolutePath,
                            language = if (lang == "auto") "auto" else lang,
                            useInverseTextNormalization = true
                        ),
                        tokens = resolved.tokensFile.absolutePath,
                        numThreads = threads,
                        provider = "cpu"
                    )
                    VoiceModelArchitecture.MOONSHINE -> OfflineModelConfig(
                        moonshine = OfflineMoonshineModelConfig(
                            preprocessor = resolved.preprocessorModel?.absolutePath.orEmpty(),
                            encoder = resolved.encoderModel!!.absolutePath,
                            uncachedDecoder = resolved.uncachedDecoderModel?.absolutePath.orEmpty(),
                            cachedDecoder = resolved.cachedDecoderModel?.absolutePath.orEmpty(),
                            mergedDecoder = resolved.mergedDecoderModel?.absolutePath.orEmpty()
                        ),
                        tokens = resolved.tokensFile.absolutePath,
                        numThreads = threads,
                        provider = "cpu"
                    )
                    else -> throw IllegalArgumentException("Model ${resolved.definition.name} is not an STT model")
                }

                val config = OfflineRecognizerConfig(
                    featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                    modelConfig = modelConfig,
                    decodingMethod = "greedy_search"
                )
                val instance = OfflineRecognizer(assetManager = null, config = config)
                recognizer = instance
                loadedModelId = modelId
                loadedLanguage = lang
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
                recognizer = null
                loadedModelId = null
                val msg = t.message ?: t.javaClass.simpleName
                logger?.w("SpeechToTextManager", "Failed loading STT model $modelId: $msg", t)
                _loadState.value = VoiceEngineLoadState.Error(modelId, msg)
                Result.failure(Exception(msg, t))
            }
        }
    }

    fun unloadModel() {
        scope.launch(dispatchers.io) {
            modelLock.withLock {
                runCatching { recognizer?.release() }
                recognizer = null
                loadedModelId = null
                loadedLanguage = null
                loadedThreads = -1
                _loadState.value = VoiceEngineLoadState.Unloaded
            }
        }
    }

    fun startListening(
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        stopListening()
        _fallbackNotice.value = null

        activeListenJob = scope.launch {
            val settings = settingsRepository.voiceSettings.first()
            when (settings.sttEngine) {
                SttEngineType.SYSTEM -> {
                    startSystemSpeechRecognizer(
                        language = settings.sttLanguage,
                        isFallback = false,
                        fallbackReason = null,
                        onPartial = onPartial,
                        onFinal = onFinal,
                        onError = onError
                    )
                }

                SttEngineType.AI_MODEL -> {
                    val def = VoiceModelDefinition.PRESET_MODELS.firstOrNull { it.id == settings.activeSttModelId }
                    val engineLabel = def?.name ?: "Local Neural STT"

                    if (!modelManager.isModelDownloaded(settings.activeSttModelId)) {
                        handlePreStartFallbackOrError(
                            settings = settings,
                            requestedLabel = engineLabel,
                            reason = "Model not downloaded",
                            onPartial = onPartial,
                            onFinal = onFinal,
                            onError = onError
                        )
                        return@launch
                    }

                    // Ensure model is loaded into memory cleanly
                    _sessionState.value = SttSessionState.Processing("Loading $engineLabel…")
                    val loadRes = loadModel(settings.activeSttModelId)
                    if (loadRes.isFailure) {
                        val reason = loadRes.exceptionOrNull()?.message ?: "Failed to load model"
                        handlePreStartFallbackOrError(
                            settings = settings,
                            requestedLabel = engineLabel,
                            reason = reason,
                            onPartial = onPartial,
                            onFinal = onFinal,
                            onError = onError
                        )
                        return@launch
                    }

                    recordAndTranscribe(
                        settings = settings,
                        engineLabel = engineLabel,
                        isOnDeviceAi = true,
                        onPartial = onPartial,
                        onFinal = onFinal,
                        onError = onError
                    ) { pcmSamples ->
                        transcribeWithSherpa(pcmSamples)
                    }
                }

                else -> {
                    val cloudEngine = settings.sttEngine
                    val cloudConfig = settings.effectiveCloudSttConfig(cloudEngine)
                    val apiKey = settingsRepository.getCloudSttApiKey(cloudEngine).orEmpty()

                    if (apiKey.isBlank() && cloudEngine != SttEngineType.CUSTOM_API) {
                        handlePreStartFallbackOrError(
                            settings = settings,
                            requestedLabel = cloudEngine.label,
                            reason = "Missing API key",
                            onPartial = onPartial,
                            onFinal = onFinal,
                            onError = onError
                        )
                        return@launch
                    }

                    recordAndTranscribe(
                        settings = settings,
                        engineLabel = cloudEngine.label,
                        isOnDeviceAi = false,
                        onPartial = onPartial,
                        onFinal = onFinal,
                        onError = onError
                    ) { pcmSamples ->
                        transcribeWithCloudApi(cloudEngine, cloudConfig, apiKey, pcmSamples)
                    }
                }
            }
        }
    }

    private fun handlePreStartFallbackOrError(
        settings: VoiceSettings,
        requestedLabel: String,
        reason: String,
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        if (settings.fallbackToSystemOnFailure) {
            val notice = VoiceFallbackNotice(
                channel = VoiceModelCategory.STT,
                requestedEngineLabel = requestedLabel,
                fallbackEngineLabel = "System Recognizer",
                reason = reason
            )
            _fallbackNotice.value = notice
            logger?.w("SpeechToTextManager", notice.bannerMessage)
            startSystemSpeechRecognizer(
                language = settings.sttLanguage,
                isFallback = true,
                fallbackReason = notice.bannerMessage,
                onPartial = onPartial,
                onFinal = onFinal,
                onError = onError
            )
        } else {
            _isListening.value = false
            _sessionState.value = SttSessionState.Idle
            onError("$requestedLabel unavailable: $reason")
        }
    }

    private suspend fun recordAndTranscribe(
        settings: VoiceSettings,
        engineLabel: String,
        isOnDeviceAi: Boolean,
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onError: (String) -> Unit,
        transcribe: suspend (FloatArray) -> Result<String>
    ) {
        finishRecordingRequested.set(false)
        cancelRecordingRequested.set(false)

        val pcmShorts = try {
            withContext(dispatchers.io) {
                captureMicrophoneAudio(
                    engineLabel = engineLabel,
                    isOnDeviceAi = isOnDeviceAi,
                    autoStopOnSilence = settings.autoStopOnSilence,
                    enableNoiseSuppressor = settings.noiseSuppression
                )
            }
        } catch (e: CancellationException) {
            _isListening.value = false
            _audioLevel.value = 0f
            _sessionState.value = SttSessionState.Idle
            throw e
        } catch (e: Exception) {
            _isListening.value = false
            _audioLevel.value = 0f
            _sessionState.value = SttSessionState.Idle
            if (settings.fallbackToSystemOnFailure && SpeechRecognizer.isRecognitionAvailable(context)) {
                handlePreStartFallbackOrError(
                    settings = settings,
                    requestedLabel = engineLabel,
                    reason = e.message ?: "Microphone capture failed",
                    onPartial = onPartial,
                    onFinal = onFinal,
                    onError = onError
                )
            } else {
                onError(e.message ?: "Failed to access microphone")
            }
            return
        }

        if (cancelRecordingRequested.get()) {
            _isListening.value = false
            _audioLevel.value = 0f
            _sessionState.value = SttSessionState.Idle
            return
        }

        if (pcmShorts.size < SAMPLE_RATE / 4) { // < 0.25s
            _isListening.value = false
            _audioLevel.value = 0f
            _sessionState.value = SttSessionState.Idle
            onError("Recording too short. Speak clearly and try again.")
            return
        }

        _isListening.value = false
        _audioLevel.value = 0f
        _sessionState.value = SttSessionState.Processing("Transcribing with $engineLabel…")

        val floatSamples = FloatArray(pcmShorts.size) { idx -> pcmShorts[idx] / 32768.0f }
        val result = withContext(dispatchers.io) { transcribe(floatSamples) }
        _sessionState.value = SttSessionState.Idle

        result.onSuccess { transcript ->
            if (transcript.isBlank()) {
                onError("No speech recognized. Try speaking closer to the mic.")
            } else {
                onFinal(transcript.trim())
            }
        }.onFailure { err ->
            val reason = err.message ?: "Transcription failed"
            if (settings.fallbackToSystemOnFailure) {
                _fallbackNotice.value = VoiceFallbackNotice(
                    channel = VoiceModelCategory.STT,
                    requestedEngineLabel = engineLabel,
                    fallbackEngineLabel = "System Recognizer",
                    reason = reason
                )
            }
            onError("$engineLabel error: $reason")
        }
    }

    @SuppressLint("MissingPermission")
    private fun captureMicrophoneAudio(
        engineLabel: String,
        isOnDeviceAi: Boolean,
        autoStopOnSilence: Boolean,
        enableNoiseSuppressor: Boolean
    ): ShortArray {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(SAMPLE_RATE / 5)

        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            minBuf * 2
        )
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            throw IOException("AudioRecord failed to initialize")
        }

        var suppressor: NoiseSuppressor? = null
        if (enableNoiseSuppressor && NoiseSuppressor.isAvailable()) {
            suppressor = runCatching {
                NoiseSuppressor.create(record.audioSessionId)?.apply { enabled = true }
            }.getOrNull()
        }

        val buffer = ShortArray(480) // 30ms @ 16kHz
        val pcmChunks = ArrayList<ShortArray>(256)
        var totalSamples = 0
        val startTime = System.currentTimeMillis()
        var speechDetected = false
        var activeSpeechMs = 0L
        var silenceMs = 0L
        var lastLevelUiUpdate = 0L

        try {
            record.startRecording()
            _isListening.value = true
            _sessionState.value = SttSessionState.Listening(
                engineLabel = engineLabel,
                isFallbackToSystem = false,
                isOnDeviceAi = isOnDeviceAi,
                elapsedMs = 0L
            )

            while (!finishRecordingRequested.get() && !cancelRecordingRequested.get()) {
                val read = record.read(buffer, 0, buffer.size)
                if (read < 0) break
                if (read == 0) continue

                pcmChunks.add(buffer.copyOf(read))
                totalSamples += read

                // Compute normalized RMS audio level
                var sumSq = 0.0
                for (i in 0 until read) {
                    val v = buffer[i] / 32768.0
                    sumSq += v * v
                }
                val rms = sqrt(sumSq / read)
                val db = if (rms > 1e-6) 20.0 * log10(rms) else -60.0
                // Map [-52 dB .. -10 dB] -> [0.04f .. 1.0f]
                val level = ((db + 52.0) / 42.0).toFloat().coerceIn(0.03f, 1.0f)

                val frameDurationMs = (read * 1000L) / SAMPLE_RATE
                val now = System.currentTimeMillis()
                val elapsedMs = now - startTime

                if (now - lastLevelUiUpdate >= 30L) {
                    lastLevelUiUpdate = now
                    _audioLevel.value = level
                    _sessionState.value = SttSessionState.Listening(
                        engineLabel = engineLabel,
                        isFallbackToSystem = false,
                        isOnDeviceAi = isOnDeviceAi,
                        elapsedMs = elapsedMs
                    )
                }

                if (autoStopOnSilence) {
                    if (level >= 0.22f) {
                        activeSpeechMs += frameDurationMs
                        silenceMs = 0L
                        if (activeSpeechMs >= 180L) {
                            speechDetected = true
                        }
                    } else if (speechDetected) {
                        silenceMs += frameDurationMs
                        if (silenceMs >= SILENCE_AUTO_STOP_MS && elapsedMs >= 1300L) {
                            break
                        }
                    }
                }

                // Safety cap at 60 seconds
                if (elapsedMs >= MAX_RECORDING_MS) {
                    break
                }
            }
        } finally {
            runCatching { record.stop() }
            runCatching { suppressor?.release() }
            runCatching { record.release() }
        }

        val combined = ShortArray(totalSamples)
        var offset = 0
        for (chunk in pcmChunks) {
            chunk.copyInto(combined, offset)
            offset += chunk.size
        }
        return combined
    }

    private suspend fun transcribeWithSherpa(samples: FloatArray): Result<String> {
        return modelLock.withLock {
            val active = recognizer ?: return@withLock Result.failure(
                IllegalStateException("Local speech model is not loaded")
            )
            try {
                val stream = active.createStream()
                try {
                    stream.acceptWaveform(samples, SAMPLE_RATE)
                    active.decode(stream)
                    val res = active.getResult(stream)
                    Result.success(res.text.trim())
                } finally {
                    stream.release()
                }
            } catch (t: Throwable) {
                Result.failure(Exception(t.message ?: "Sherpa STT failed", t))
            }
        }
    }

    private fun transcribeWithCloudApi(
        engine: SttEngineType,
        config: CloudSttConfig,
        apiKey: String,
        samples: FloatArray
    ): Result<String> {
        return try {
            val wavBytes = encodeFloatPcmToWav(samples, SAMPLE_RATE)
            val langCode = config.language.takeIf { it != "auto" && it.isNotBlank() }

            val requestBuilder = when (engine) {
                SttEngineType.OPENAI_WHISPER,
                SttEngineType.GROQ_WHISPER,
                SttEngineType.CUSTOM_API -> {
                    val base = config.baseUrl.trimEnd('/')
                    val endpoint = if (base.endsWith("/audio/transcriptions")) base else "$base/audio/transcriptions"
                    val mpBuilder = MultipartBody.Builder()
                        .setType(MultipartBody.FORM)
                        .addFormDataPart(
                            "file",
                            "speech.wav",
                            wavBytes.toRequestBody("audio/wav".toMediaType())
                        )
                        .addFormDataPart("model", config.model.ifBlank { engine.defaultModel })
                    if (langCode != null) {
                        mpBuilder.addFormDataPart("language", langCode)
                    }
                    Request.Builder()
                        .url(endpoint)
                        .post(mpBuilder.build())
                        .apply {
                            if (apiKey.isNotBlank()) header("Authorization", "Bearer $apiKey")
                        }
                }

                SttEngineType.ELEVENLABS_STT -> {
                    val base = config.baseUrl.trimEnd('/')
                    val endpoint = if (base.endsWith("/speech-to-text")) base else "$base/v1/speech-to-text"
                    val mpBuilder = MultipartBody.Builder()
                        .setType(MultipartBody.FORM)
                        .addFormDataPart(
                            "file",
                            "speech.wav",
                            wavBytes.toRequestBody("audio/wav".toMediaType())
                        )
                        .addFormDataPart("model_id", config.model.ifBlank { engine.defaultModel })
                    if (langCode != null) {
                        mpBuilder.addFormDataPart("language_code", langCode)
                    }
                    Request.Builder()
                        .url(endpoint)
                        .post(mpBuilder.build())
                        .header("xi-api-key", apiKey)
                }

                SttEngineType.DEEPGRAM -> {
                    val base = config.baseUrl.trimEnd('/')
                    val langQuery = if (langCode != null) "&language=$langCode" else "&detect_language=true"
                    val model = config.model.ifBlank { engine.defaultModel }
                    val endpoint = "$base/v1/listen?model=$model&smart_format=true$langQuery"
                    Request.Builder()
                        .url(endpoint)
                        .post(wavBytes.toRequestBody("audio/wav".toMediaType()))
                        .header("Authorization", "Token $apiKey")
                }

                SttEngineType.GOOGLE_CLOUD -> {
                    val b64 = Base64.encodeToString(
                        encodeFloatPcmToLinear16Bytes(samples),
                        Base64.NO_WRAP
                    )
                    val bcp = VoiceLanguages.toBcp47Tag(config.language)
                    val payload = """
                        {
                          "config": {
                            "encoding": "LINEAR16",
                            "sampleRateHertz": $SAMPLE_RATE,
                            "languageCode": "$bcp",
                            "model": "${config.model.ifBlank { "latest_long" }}",
                            "enableAutomaticPunctuation": true
                          },
                          "audio": { "content": "$b64" }
                        }
                    """.trimIndent()
                    val base = config.baseUrl.trimEnd('/')
                    Request.Builder()
                        .url("$base/v1/speech:recognize?key=$apiKey")
                        .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                }

                SttEngineType.AZURE_SPEECH -> {
                    val region = config.region.ifBlank { "eastus" }
                    val bcp = VoiceLanguages.toBcp47Tag(config.language)
                    val endpoint = "https://$region.stt.speech.microsoft.com/speech/recognition/conversation/cognitiveservices/v1?language=$bcp"
                    Request.Builder()
                        .url(endpoint)
                        .post(wavBytes.toRequestBody("audio/wav".toMediaType()))
                        .header("Ocp-Apim-Subscription-Key", apiKey)
                }

                else -> throw IllegalStateException("${engine.label} is not supported for direct audio upload")
            }

            if (config.customHeaderName.isNotBlank() && config.customHeaderValue.isNotBlank()) {
                requestBuilder.header(config.customHeaderName, config.customHeaderValue)
            }

            client.newCall(requestBuilder.build()).execute().use { resp ->
                val rawBody = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IOException("HTTP ${resp.code}: ${rawBody.take(200)}")
                }
                val transcript = parseCloudSttResponse(engine, rawBody)
                Result.success(transcript)
            }
        } catch (t: Throwable) {
            Result.failure(Exception(t.message ?: "Cloud STT request failed", t))
        }
    }

    private fun parseCloudSttResponse(engine: SttEngineType, body: String): String {
        val root = json.parseToJsonElement(body).jsonObject
        return when (engine) {
            SttEngineType.DEEPGRAM -> {
                root["results"]?.jsonObject
                    ?.get("channels")?.jsonArray?.firstOrNull()?.jsonObject
                    ?.get("alternatives")?.jsonArray?.firstOrNull()?.jsonObject
                    ?.get("transcript")?.jsonPrimitive?.contentOrNull.orEmpty()
            }
            SttEngineType.GOOGLE_CLOUD -> {
                val results: JsonArray? = root["results"]?.jsonArray
                results?.joinToString(" ") { item ->
                    item.jsonObject["alternatives"]?.jsonArray?.firstOrNull()?.jsonObject
                        ?.get("transcript")?.jsonPrimitive?.contentOrNull.orEmpty()
                }.orEmpty()
            }
            SttEngineType.AZURE_SPEECH -> {
                root["DisplayText"]?.jsonPrimitive?.contentOrNull
                    ?: root["Text"]?.jsonPrimitive?.contentOrNull.orEmpty()
            }
            else -> {
                val obj: JsonObject = root
                obj["text"]?.jsonPrimitive?.contentOrNull
                    ?: obj["transcript"]?.jsonPrimitive?.contentOrNull.orEmpty()
            }
        }.trim()
    }

    private fun startSystemSpeechRecognizer(
        language: String,
        isFallback: Boolean,
        fallbackReason: String?,
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        mainHandler.post {
            destroyAndroidRecognizer()

            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                _isListening.value = false
                _sessionState.value = SttSessionState.Idle
                onError(
                    if (fallbackReason != null) {
                        "$fallbackReason And Android System Speech Recognition is unavailable on this device."
                    } else {
                        "Speech recognition service is not available on this device"
                    }
                )
                return@post
            }

            try {
                val newRecognizer = SpeechRecognizer.createSpeechRecognizer(context)
                val engineLabel = if (isFallback) "System Recognizer (Fallback)" else "System Recognizer"

                androidRecognizer = newRecognizer.apply {
                    setRecognitionListener(object : RecognitionListener {
                        override fun onReadyForSpeech(params: Bundle?) {
                            _isListening.value = true
                            _sessionState.value = SttSessionState.Listening(
                                engineLabel = engineLabel,
                                isFallbackToSystem = isFallback,
                                isOnDeviceAi = false
                            )
                        }

                        override fun onBeginningOfSpeech() {
                            _isListening.value = true
                        }

                        override fun onRmsChanged(rmsdB: Float) {
                            val normalized = ((rmsdB + 2f) / 10f).coerceIn(0.06f, 1f)
                            _audioLevel.value = normalized
                        }

                        override fun onBufferReceived(buffer: ByteArray?) {}

                        override fun onEndOfSpeech() {
                            _audioLevel.value = 0f
                        }

                        override fun onError(error: Int) {
                            _isListening.value = false
                            _audioLevel.value = 0f
                            _sessionState.value = SttSessionState.Idle
                            destroyAndroidRecognizer()
                            val message = when (error) {
                                SpeechRecognizer.ERROR_AUDIO -> "Audio recording error"
                                SpeechRecognizer.ERROR_CLIENT -> "Client error"
                                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Audio recording permission required"
                                SpeechRecognizer.ERROR_NETWORK -> "Network error"
                                SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Network timeout"
                                SpeechRecognizer.ERROR_NO_MATCH -> "No speech recognized"
                                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recognizer busy"
                                SpeechRecognizer.ERROR_SERVER -> "Server error"
                                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech heard"
                                else -> "Speech recognition error ($error)"
                            }
                            logger?.w("SpeechToTextManager", "Speech recognition error: $message")
                            onError(message)
                        }

                        override fun onResults(results: Bundle?) {
                            _isListening.value = false
                            _audioLevel.value = 0f
                            _sessionState.value = SttSessionState.Idle
                            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            val recognizedText = matches?.firstOrNull()?.trim().orEmpty()
                            destroyAndroidRecognizer()
                            if (recognizedText.isNotBlank()) {
                                onFinal(recognizedText)
                            } else {
                                onError("No speech recognized")
                            }
                        }

                        override fun onPartialResults(partialResults: Bundle?) {
                            val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            val partialText = matches?.firstOrNull()?.trim().orEmpty()
                            if (partialText.isNotBlank()) {
                                onPartial(partialText)
                            }
                        }

                        override fun onEvent(eventType: Int, params: Bundle?) {}
                    })
                }

                val bcpLang = VoiceLanguages.toBcp47Tag(language)
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, bcpLang)
                }

                androidRecognizer?.startListening(intent)
                _isListening.value = true
                _sessionState.value = SttSessionState.Listening(
                    engineLabel = engineLabel,
                    isFallbackToSystem = isFallback,
                    isOnDeviceAi = false
                )
            } catch (e: Exception) {
                _isListening.value = false
                _audioLevel.value = 0f
                _sessionState.value = SttSessionState.Idle
                destroyAndroidRecognizer()
                logger?.w("SpeechToTextManager", "Failed to start listening: ${e.message}", e)
                onError("Failed to start voice input: ${e.message}")
            }
        }
    }

    /**
     * Finishes current voice capture cleanly and runs transcription if recording on-device/cloud.
     */
    fun finishListening() {
        finishRecordingRequested.set(true)
        mainHandler.post {
            androidRecognizer?.let {
                runCatching { it.stopListening() }
            }
        }
    }

    /**
     * Immediately stops & cancels listening without delivering results.
     */
    fun stopListening() {
        cancelRecordingRequested.set(true)
        finishRecordingRequested.set(true)
        activeListenJob?.cancel()
        activeListenJob = null
        mainHandler.post {
            destroyAndroidRecognizer()
        }
        _isListening.value = false
        _audioLevel.value = 0f
        _sessionState.value = SttSessionState.Idle
    }

    private fun destroyAndroidRecognizer() {
        try {
            androidRecognizer?.stopListening()
            androidRecognizer?.cancel()
            androidRecognizer?.destroy()
        } catch (e: Exception) {
            logger?.w("SpeechToTextManager", "Error stopping recognizer: ${e.message}", e)
        } finally {
            androidRecognizer = null
        }
    }

    companion object {
        const val SAMPLE_RATE = 16000
        private const val SILENCE_AUTO_STOP_MS = 1800L
        private const val MAX_RECORDING_MS = 60_000L

        fun encodeFloatPcmToWav(samples: FloatArray, sampleRate: Int): ByteArray {
            val pcmBytes = encodeFloatPcmToLinear16Bytes(samples)
            val totalDataLen = pcmBytes.size + 36
            val byteRate = sampleRate * 2 // 16-bit mono
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray(Charsets.US_ASCII))
                putInt(totalDataLen)
                put("WAVE".toByteArray(Charsets.US_ASCII))
                put("fmt ".toByteArray(Charsets.US_ASCII))
                putInt(16) // PCM subchunk size
                putShort(1) // AudioFormat = 1 (PCM)
                putShort(1) // NumChannels = 1
                putInt(sampleRate)
                putInt(byteRate)
                putShort(2) // BlockAlign
                putShort(16) // BitsPerSample
                put("data".toByteArray(Charsets.US_ASCII))
                putInt(pcmBytes.size)
            }.array()
            return ByteArrayOutputStream(44 + pcmBytes.size).apply {
                write(header)
                write(pcmBytes)
            }.toByteArray()
        }

        private fun encodeFloatPcmToLinear16Bytes(samples: FloatArray): ByteArray {
            val out = ByteArray(samples.size * 2)
            for (i in samples.indices) {
                val clamped = samples[i].coerceIn(-1f, 1f)
                val s = (clamped * 32767.0f).toInt().toShort()
                out[i * 2] = (s.toInt() and 0xFF).toByte()
                out[i * 2 + 1] = ((s.toInt() shr 8) and 0xFF).toByte()
            }
            return out
        }
    }
}
