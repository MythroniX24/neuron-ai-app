package com.neuron.ai.core.voice

import java.util.Locale

/**
 * Speech-To-Text (Voice input) engine selection.
 */
enum class SttEngineType {
    /** Built-in Android SpeechRecognizer (OS default recognizer). */
    SYSTEM,
    /** On-device neural AI speech recognizer via Sherpa-ONNX (Whisper / SenseVoice / Moonshine). */
    AI_MODEL,
    /** OpenAI Audio Transcriptions API (`/v1/audio/transcriptions`). */
    OPENAI_WHISPER,
    /** Groq Whisper Turbo API (`/openai/v1/audio/transcriptions`). */
    GROQ_WHISPER,
    /** Deepgram Nova API (`/v1/listen`). */
    DEEPGRAM,
    /** ElevenLabs Scribe STT API (`/v1/speech-to-text`). */
    ELEVENLABS_STT,
    /** Google Cloud Speech-to-Text REST API. */
    GOOGLE_CLOUD,
    /** Microsoft Azure Cognitive Services Speech-to-Text REST API. */
    AZURE_SPEECH,
    /** Amazon AWS Transcribe (legacy alias kept for stored preference compatibility). */
    AWS_TRANSCRIBE,
    /** User-defined OpenAI-compatible or custom REST STT endpoint. */
    CUSTOM_API;

    val isCloud: Boolean
        get() = this != SYSTEM && this != AI_MODEL

    val label: String
        get() = when (this) {
            SYSTEM -> "System Recognizer (Default)"
            AI_MODEL -> "On-Device Neural STT (Offline)"
            OPENAI_WHISPER -> "OpenAI Whisper API"
            GROQ_WHISPER -> "Groq Whisper Turbo"
            DEEPGRAM -> "Deepgram Nova-2"
            ELEVENLABS_STT -> "ElevenLabs Scribe"
            GOOGLE_CLOUD -> "Google Cloud Speech"
            AZURE_SPEECH -> "Azure Speech-to-Text"
            AWS_TRANSCRIBE -> "AWS Transcribe"
            CUSTOM_API -> "Custom STT API"
        }

    val defaultBaseUrl: String
        get() = when (this) {
            OPENAI_WHISPER -> "https://api.openai.com/v1"
            GROQ_WHISPER -> "https://api.groq.com/openai/v1"
            DEEPGRAM -> "https://api.deepgram.com"
            ELEVENLABS_STT -> "https://api.elevenlabs.io"
            GOOGLE_CLOUD -> "https://speech.googleapis.com"
            AZURE_SPEECH -> "https://eastus.stt.speech.microsoft.com"
            AWS_TRANSCRIBE -> "https://transcribe.us-east-1.amazonaws.com"
            CUSTOM_API -> "https://api.openai.com/v1"
            SYSTEM, AI_MODEL -> ""
        }

    val defaultModel: String
        get() = when (this) {
            OPENAI_WHISPER -> "whisper-1"
            GROQ_WHISPER -> "whisper-large-v3-turbo"
            DEEPGRAM -> "nova-2"
            ELEVENLABS_STT -> "scribe_v1"
            GOOGLE_CLOUD -> "latest_long"
            AZURE_SPEECH -> "conversation"
            AWS_TRANSCRIBE -> "standard"
            CUSTOM_API -> "whisper-1"
            SYSTEM, AI_MODEL -> ""
        }

    val suggestedModels: List<String>
        get() = when (this) {
            OPENAI_WHISPER -> listOf("whisper-1", "gpt-4o-transcribe", "gpt-4o-mini-transcribe")
            GROQ_WHISPER -> listOf("whisper-large-v3-turbo", "whisper-large-v3", "distil-whisper-large-v3-en")
            DEEPGRAM -> listOf("nova-2", "nova-3", "enhanced")
            ELEVENLABS_STT -> listOf("scribe_v1")
            GOOGLE_CLOUD -> listOf("latest_long", "latest_short", "command_and_search")
            AZURE_SPEECH -> listOf("conversation", "dictation")
            CUSTOM_API -> listOf("whisper-1", "whisper-large-v3", "Systran/faster-whisper-small")
            else -> emptyList()
        }

    companion object {
        val CLOUD_ENGINES: List<SttEngineType> = listOf(
            OPENAI_WHISPER,
            GROQ_WHISPER,
            DEEPGRAM,
            ELEVENLABS_STT,
            GOOGLE_CLOUD,
            AZURE_SPEECH,
            CUSTOM_API
        )

        fun fromNameOrDefault(name: String?): SttEngineType =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: SYSTEM
    }
}

/**
 * Text-To-Speech (Read aloud) engine selection.
 */
enum class TtsEngineType {
    /** Built-in Android TextToSpeech engine. */
    SYSTEM,
    /** On-device neural AI voice synthesis via Sherpa-ONNX (Kokoro / Piper VITS). */
    AI_MODEL,
    /** OpenAI Audio Speech API (`/v1/audio/speech`). */
    OPENAI_TTS,
    /** ElevenLabs Text-to-Speech API (`/v1/text-to-speech/{voice_id}`). */
    ELEVENLABS_TTS,
    /** Deepgram Aura TTS API (`/v1/speak`). */
    DEEPGRAM_TTS,
    /** Cartesia Sonic TTS API (`/tts/bytes`). */
    CARTESIA,
    /** Google Cloud Text-to-Speech REST API. */
    GOOGLE_CLOUD_TTS,
    /** Microsoft Azure Neural Text-to-Speech REST API. */
    AZURE_TTS,
    /** Amazon AWS Polly (legacy alias kept for stored preference compatibility). */
    AWS_POLLY,
    /** User-defined OpenAI-compatible or custom REST TTS endpoint. */
    CUSTOM_API;

    val isCloud: Boolean
        get() = this != SYSTEM && this != AI_MODEL

    val label: String
        get() = when (this) {
            SYSTEM -> "System Text-to-Speech (Default)"
            AI_MODEL -> "On-Device Neural TTS (Offline)"
            OPENAI_TTS -> "OpenAI TTS API"
            ELEVENLABS_TTS -> "ElevenLabs Voices API"
            DEEPGRAM_TTS -> "Deepgram Aura TTS"
            CARTESIA -> "Cartesia Sonic TTS"
            GOOGLE_CLOUD_TTS -> "Google Cloud TTS"
            AZURE_TTS -> "Azure Neural TTS"
            AWS_POLLY -> "AWS Polly"
            CUSTOM_API -> "Custom TTS API"
        }

    val defaultBaseUrl: String
        get() = when (this) {
            OPENAI_TTS -> "https://api.openai.com/v1"
            ELEVENLABS_TTS -> "https://api.elevenlabs.io"
            DEEPGRAM_TTS -> "https://api.deepgram.com"
            CARTESIA -> "https://api.cartesia.ai"
            GOOGLE_CLOUD_TTS -> "https://texttospeech.googleapis.com"
            AZURE_TTS -> "https://eastus.tts.speech.microsoft.com"
            AWS_POLLY -> "https://polly.us-east-1.amazonaws.com"
            CUSTOM_API -> "https://api.openai.com/v1"
            SYSTEM, AI_MODEL -> ""
        }

    val defaultModel: String
        get() = when (this) {
            OPENAI_TTS -> "gpt-4o-mini-tts"
            ELEVENLABS_TTS -> "eleven_multilingual_v2"
            DEEPGRAM_TTS -> "aura-asteria-en"
            CARTESIA -> "sonic-2"
            GOOGLE_CLOUD_TTS -> "en-US-Neural2-F"
            AZURE_TTS -> "en-US-AvaMultilingualNeural"
            AWS_POLLY -> "Joanna"
            CUSTOM_API -> "tts-1"
            SYSTEM, AI_MODEL -> ""
        }

    val defaultVoice: String
        get() = when (this) {
            OPENAI_TTS -> "nova"
            ELEVENLABS_TTS -> "21m00Tcm4TlvDq8ikWAM" // Rachel
            DEEPGRAM_TTS -> "aura-asteria-en"
            CARTESIA -> "a0e99841-438c-4a64-b679-ae501e7d6091" // Barbershop Man
            GOOGLE_CLOUD_TTS -> "en-US-Neural2-F"
            AZURE_TTS -> "en-US-AvaMultilingualNeural"
            AWS_POLLY -> "Joanna"
            CUSTOM_API -> "alloy"
            SYSTEM, AI_MODEL -> ""
        }

    val suggestedVoices: List<Pair<String, String>>
        get() = when (this) {
            OPENAI_TTS -> listOf(
                "nova" to "Nova",
                "alloy" to "Alloy",
                "shimmer" to "Shimmer",
                "echo" to "Echo",
                "onyx" to "Onyx",
                "fable" to "Fable",
                "coral" to "Coral",
                "sage" to "Sage"
            )
            ELEVENLABS_TTS -> listOf(
                "21m00Tcm4TlvDq8ikWAM" to "Rachel",
                "pNInz6obpgDQGcFmaJgB" to "Adam",
                "EXAVITQu4vr4xnSDxMaL" to "Bella",
                "ErXwobaYiN019PkySvjV" to "Antoni",
                "JBFqnCBsd6RMkjVDRZzb" to "George"
            )
            DEEPGRAM_TTS -> listOf(
                "aura-asteria-en" to "Asteria (EN-US)",
                "aura-luna-en" to "Luna (EN-US)",
                "aura-orion-en" to "Orion (EN-US)",
                "aura-arcas-en" to "Arcas (EN-US)",
                "aura-athena-en" to "Athena (EN-GB)"
            )
            GOOGLE_CLOUD_TTS -> listOf(
                "en-US-Neural2-F" to "US Neural2-F",
                "en-US-Neural2-D" to "US Neural2-D",
                "en-IN-Neural2-A" to "India Neural2-A",
                "hi-IN-Neural2-A" to "Hindi Neural2-A"
            )
            AZURE_TTS -> listOf(
                "en-US-AvaMultilingualNeural" to "Ava Multilingual",
                "en-US-AndrewMultilingualNeural" to "Andrew Multilingual",
                "en-IN-NeerjaNeural" to "Neerja (IN)",
                "hi-IN-SwaraNeural" to "Swara (Hindi)"
            )
            CARTESIA -> listOf(
                "a0e99841-438c-4a64-b679-ae501e7d6091" to "Sonic Barbershop",
                "79a125e8-cd45-4c13-8a67-188112f4dd22" to "British Lady",
                "694f9389-aac1-45b6-b726-9d9369183238" to "Reflective Woman"
            )
            CUSTOM_API -> listOf(
                "alloy" to "Alloy",
                "nova" to "Nova",
                "af_heart" to "Kokoro Heart",
                "af_bella" to "Kokoro Bella"
            )
            else -> emptyList()
        }

    val suggestedModels: List<String>
        get() = when (this) {
            OPENAI_TTS -> listOf("gpt-4o-mini-tts", "tts-1", "tts-1-hd")
            ELEVENLABS_TTS -> listOf("eleven_multilingual_v2", "eleven_flash_v2_5", "eleven_turbo_v2_5")
            DEEPGRAM_TTS -> listOf("aura-asteria-en", "aura-2-thalia-en")
            CARTESIA -> listOf("sonic-2", "sonic-turbo", "sonic-multilingual")
            CUSTOM_API -> listOf("tts-1", "kokoro", "piper")
            else -> emptyList()
        }

    companion object {
        val CLOUD_ENGINES: List<TtsEngineType> = listOf(
            OPENAI_TTS,
            ELEVENLABS_TTS,
            DEEPGRAM_TTS,
            CARTESIA,
            GOOGLE_CLOUD_TTS,
            AZURE_TTS,
            CUSTOM_API
        )

        fun fromNameOrDefault(name: String?): TtsEngineType =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: SYSTEM
    }
}

enum class VoiceModelCategory {
    STT,
    TTS
}

enum class VoiceModelArchitecture {
    WHISPER,
    SENSE_VOICE,
    MOONSHINE,
    KOKORO,
    PIPER_VITS
}

/**
 * Built-in speakers shipped inside `kokoro-int8-en-v0_19` `voices.bin`.
 */
data class KokoroSpeakerOption(
    val id: Int,
    val code: String,
    val displayName: String,
    val accent: String
)

object KokoroSpeakers {
    val ALL: List<KokoroSpeakerOption> = listOf(
        KokoroSpeakerOption(0, "af", "Natural Default (US Female)", "US"),
        KokoroSpeakerOption(1, "af_bella", "Bella (Warm Female)", "US"),
        KokoroSpeakerOption(2, "af_nicole", "Nicole (Soft Female)", "US"),
        KokoroSpeakerOption(3, "af_sarah", "Sarah (Clear Female)", "US"),
        KokoroSpeakerOption(4, "af_sky", "Sky (Bright Female)", "US"),
        KokoroSpeakerOption(5, "am_adam", "Adam (Deep Male)", "US"),
        KokoroSpeakerOption(6, "am_michael", "Michael (Studio Male)", "US"),
        KokoroSpeakerOption(7, "bf_emma", "Emma (British Female)", "UK"),
        KokoroSpeakerOption(8, "bf_isabella", "Isabella (British Female)", "UK"),
        KokoroSpeakerOption(9, "bm_george", "George (British Male)", "UK"),
        KokoroSpeakerOption(10, "bm_lewis", "Lewis (British Male)", "UK")
    )

    fun labelFor(id: Int): String =
        ALL.firstOrNull { it.id == id }?.displayName ?: "Speaker #$id"
}

/**
 * Supported STT language codes for Whisper / SenseVoice / Cloud STT.
 */
object VoiceLanguages {
    val OPTIONS: List<Pair<String, String>> = listOf(
        "auto" to "Auto Detect",
        "en" to "English",
        "hi" to "Hindi",
        "es" to "Spanish",
        "fr" to "French",
        "de" to "German",
        "ja" to "Japanese",
        "zh" to "Chinese",
        "ar" to "Arabic",
        "pt" to "Portuguese",
        "ru" to "Russian"
    )

    fun toBcp47Tag(code: String): String = when (code.lowercase(Locale.US)) {
        "auto", "" -> Locale.getDefault().toLanguageTag()
        "en" -> "en-US"
        "hi" -> "hi-IN"
        "es" -> "es-ES"
        "fr" -> "fr-FR"
        "de" -> "de-DE"
        "ja" -> "ja-JP"
        "zh" -> "zh-CN"
        "ar" -> "ar-SA"
        "pt" -> "pt-BR"
        "ru" -> "ru-RU"
        else -> code
    }
}

/**
 * Metadata for a downloadable on-device speech or voice model archive (`.tar.bz2`).
 */
data class VoiceModelDefinition(
    val id: String,
    val name: String,
    val category: VoiceModelCategory,
    val architecture: VoiceModelArchitecture,
    val description: String,
    val sizeBytes: Long,
    val downloadUrl: String,
    val fileName: String,
    val fallbackUrl: String? = null,
    val languagesLabel: String = "Multilingual"
) {
    val formattedSize: String
        get() {
            val mb = sizeBytes / (1024.0 * 1024.0)
            return String.format(Locale.US, "%.1f MB", mb)
        }

    companion object {
        val PRESET_MODELS = listOf(
            VoiceModelDefinition(
                id = "whisper-tiny-gguf",
                name = "Whisper Tiny (99+ Languages)",
                category = VoiceModelCategory.STT,
                architecture = VoiceModelArchitecture.WHISPER,
                description = "Fast offline neural STT via Sherpa-ONNX. Supports English, Hindi & 99+ languages.",
                sizeBytes = 116_204_861L,
                downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-tiny.tar.bz2",
                fileName = "sherpa-onnx-whisper-tiny.tar.bz2",
                languagesLabel = "99+ Languages"
            ),
            VoiceModelDefinition(
                id = "whisper-base-gguf",
                name = "Whisper Base (Higher Accuracy)",
                category = VoiceModelCategory.STT,
                architecture = VoiceModelArchitecture.WHISPER,
                description = "Better accuracy on accents, Hinglish & technical speech (~198 MB archive).",
                sizeBytes = 207_557_382L,
                downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-base.tar.bz2",
                fileName = "sherpa-onnx-whisper-base.tar.bz2",
                languagesLabel = "99+ Languages"
            ),
            VoiceModelDefinition(
                id = "sense-voice-int8",
                name = "SenseVoice Int8 (Fast Punctuation)",
                category = VoiceModelCategory.STT,
                architecture = VoiceModelArchitecture.SENSE_VOICE,
                description = "Ultra-fast quantized multilingual STT with automatic punctuation.",
                sizeBytes = 163_002_883L,
                downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17.tar.bz2",
                fileName = "sherpa-onnx-sense-voice-int8.tar.bz2",
                languagesLabel = "EN · ZH · JA · KO"
            ),
            VoiceModelDefinition(
                id = "moonshine-tiny-en",
                name = "Moonshine Tiny (English Low-Latency)",
                category = VoiceModelCategory.STT,
                architecture = VoiceModelArchitecture.MOONSHINE,
                description = "Edge-optimized lightweight English speech model for snappy voice commands.",
                sizeBytes = 107_600_538L,
                downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-moonshine-tiny-en-int8.tar.bz2",
                fileName = "sherpa-onnx-moonshine-tiny-en-int8.tar.bz2",
                languagesLabel = "English"
            ),
            VoiceModelDefinition(
                id = "kokoro-tts-82m",
                name = "Kokoro-82M Neural Studio (11 Voices)",
                category = VoiceModelCategory.TTS,
                architecture = VoiceModelArchitecture.KOKORO,
                description = "High-fidelity multi-speaker neural TTS (11 studio US/UK voices) powered by Sherpa-ONNX.",
                sizeBytes = 103_248_205L,
                downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-int8-en-v0_19.tar.bz2",
                fileName = "kokoro-int8-en-v0_19.tar.bz2",
                languagesLabel = "English (11 Voices)"
            ),
            VoiceModelDefinition(
                id = "piper-voice-en",
                name = "Piper Lessac High (US Female)",
                category = VoiceModelCategory.TTS,
                architecture = VoiceModelArchitecture.PIPER_VITS,
                description = "Compact (~33 MB), expressive, ultra-fast offline VITS neural female voice.",
                sizeBytes = 35_022_847L,
                downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-en_US-lessac-high-int8.tar.bz2",
                fileName = "vits-piper-en_US-lessac-high-int8.tar.bz2",
                languagesLabel = "English (US)"
            ),
            VoiceModelDefinition(
                id = "piper-voice-ryan",
                name = "Piper Ryan Natural (US Male)",
                category = VoiceModelCategory.TTS,
                architecture = VoiceModelArchitecture.PIPER_VITS,
                description = "Warm, crisp offline neural male voice synthesis via Sherpa-ONNX VITS.",
                sizeBytes = 67_213_100L,
                downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-en_US-ryan-medium.tar.bz2",
                fileName = "vits-piper-en_US-ryan-medium.tar.bz2",
                languagesLabel = "English (US)"
            ),
            VoiceModelDefinition(
                id = "piper-voice-hi",
                name = "Piper Rohan (Hindi Neural Voice)",
                category = VoiceModelCategory.TTS,
                architecture = VoiceModelArchitecture.PIPER_VITS,
                description = "Compact (~20 MB) offline Hindi neural text-to-speech voice pack.",
                sizeBytes = 21_064_499L,
                downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-hi_IN-rohan-medium-int8.tar.bz2",
                fileName = "vits-piper-hi_IN-rohan-medium-int8.tar.bz2",
                languagesLabel = "Hindi (hi-IN)"
            )
        )
    }
}

/**
 * State of a downloadable voice model on disk / network.
 */
sealed interface VoiceModelStatus {
    data object NotDownloaded : VoiceModelStatus
    data class Downloading(
        val progressPercent: Int,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val phaseLabel: String = "Downloading"
    ) : VoiceModelStatus
    data object Downloaded : VoiceModelStatus
    data class Error(val message: String) : VoiceModelStatus
}

/**
 * In-memory load state for a local neural STT or TTS model.
 */
sealed interface VoiceEngineLoadState {
    data object Unloaded : VoiceEngineLoadState
    data class Loading(val modelId: String, val modelName: String) : VoiceEngineLoadState
    data class Loaded(
        val modelId: String,
        val modelName: String,
        val loadTimeMs: Long,
        val threads: Int
    ) : VoiceEngineLoadState
    data class Error(val modelId: String, val message: String) : VoiceEngineLoadState
}

/**
 * Live state emitted by [com.neuron.ai.data.voice.SpeechToTextManager] while listening or transcribing.
 */
sealed interface SttSessionState {
    data object Idle : SttSessionState
    data class Listening(
        val engineLabel: String,
        val isFallbackToSystem: Boolean,
        val isOnDeviceAi: Boolean,
        val elapsedMs: Long = 0L
    ) : SttSessionState
    data class Processing(
        val engineLabel: String
    ) : SttSessionState
}

/**
 * Emitted whenever a requested STT or TTS engine falls back to Android's built-in System engine.
 */
data class VoiceFallbackNotice(
    val channel: VoiceModelCategory,
    val requestedEngineLabel: String,
    val fallbackEngineLabel: String,
    val reason: String,
    val timestampMs: Long = System.currentTimeMillis()
) {
    val bannerMessage: String
        get() = "Fallback active: $requestedEngineLabel unavailable ($reason) — switched to $fallbackEngineLabel."
}

/**
 * Non-secret endpoint/model configuration for a Cloud STT provider.
 * The API key is stored encrypted in SecureCredentialStore.
 */
data class CloudSttConfig(
    val baseUrl: String = "",
    val model: String = "",
    val language: String = "auto",
    val region: String = "eastus",
    val customHeaderName: String = "",
    val customHeaderValue: String = ""
)

/**
 * Non-secret endpoint/voice configuration for a Cloud TTS provider.
 * The API key is stored encrypted in SecureCredentialStore.
 */
data class CloudTtsConfig(
    val baseUrl: String = "",
    val model: String = "",
    val voiceId: String = "",
    val region: String = "eastus",
    val responseFormat: String = "mp3",
    val customHeaderName: String = "",
    val customHeaderValue: String = ""
)

/**
 * Voice & speech configuration state.
 */
data class VoiceSettings(
    val sttEngine: SttEngineType = SttEngineType.SYSTEM,
    val ttsEngine: TtsEngineType = TtsEngineType.SYSTEM,
    val activeSttModelId: String = "whisper-tiny-gguf",
    val activeTtsModelId: String = "kokoro-tts-82m",
    val activeVoiceName: String? = null,
    val kokoroSpeakerId: Int = 1,
    val speechRate: Float = 1.0f,
    val speechPitch: Float = 1.0f,
    val sttLanguage: String = "auto",
    val autoStopOnSilence: Boolean = true,
    val autoSendVoice: Boolean = false,
    val noiseSuppression: Boolean = true,
    val fallbackToSystemOnFailure: Boolean = true,
    val autoLoadModelsOnStartup: Boolean = false,
    val inferenceThreads: Int = 2,
    val cloudSttConfigs: Map<SttEngineType, CloudSttConfig> = emptyMap(),
    val cloudTtsConfigs: Map<TtsEngineType, CloudTtsConfig> = emptyMap()
) {
    fun effectiveCloudSttConfig(engine: SttEngineType): CloudSttConfig {
        val stored = cloudSttConfigs[engine]
        return CloudSttConfig(
            baseUrl = stored?.baseUrl?.takeIf { it.isNotBlank() } ?: engine.defaultBaseUrl,
            model = stored?.model?.takeIf { it.isNotBlank() } ?: engine.defaultModel,
            language = stored?.language?.takeIf { it.isNotBlank() } ?: sttLanguage,
            region = stored?.region?.takeIf { it.isNotBlank() } ?: "eastus",
            customHeaderName = stored?.customHeaderName.orEmpty(),
            customHeaderValue = stored?.customHeaderValue.orEmpty()
        )
    }

    fun effectiveCloudTtsConfig(engine: TtsEngineType): CloudTtsConfig {
        val stored = cloudTtsConfigs[engine]
        return CloudTtsConfig(
            baseUrl = stored?.baseUrl?.takeIf { it.isNotBlank() } ?: engine.defaultBaseUrl,
            model = stored?.model?.takeIf { it.isNotBlank() } ?: engine.defaultModel,
            voiceId = stored?.voiceId?.takeIf { it.isNotBlank() } ?: engine.defaultVoice,
            region = stored?.region?.takeIf { it.isNotBlank() } ?: "eastus",
            responseFormat = stored?.responseFormat?.takeIf { it.isNotBlank() } ?: "mp3",
            customHeaderName = stored?.customHeaderName.orEmpty(),
            customHeaderValue = stored?.customHeaderValue.orEmpty()
        )
    }
}

/**
 * Real-time karaoke speech progress emitted by TTS engine.
 */
data class TtsSpokenProgress(
    val utteranceId: String,
    val start: Int,
    val end: Int,
    val word: String,
    val wordOccurrence: Int = 0
)
