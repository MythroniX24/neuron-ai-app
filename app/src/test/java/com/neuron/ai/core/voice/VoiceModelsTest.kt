package com.neuron.ai.core.voice

import com.neuron.ai.data.voice.SpeechToTextManager
import com.neuron.ai.data.voice.TextToSpeechManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceModelsTest {

    @Test
    fun testSttEngineTypeMapping() {
        assertEquals(SttEngineType.SYSTEM, SttEngineType.fromNameOrDefault("SYSTEM"))
        assertEquals(SttEngineType.AI_MODEL, SttEngineType.fromNameOrDefault("AI_MODEL"))
        assertEquals(SttEngineType.AI_MODEL, SttEngineType.fromNameOrDefault("ai_model"))
        assertEquals(SttEngineType.GROQ_WHISPER, SttEngineType.fromNameOrDefault("groq_whisper"))
        assertEquals(SttEngineType.OPENAI_WHISPER, SttEngineType.fromNameOrDefault("OPENAI_WHISPER"))
        assertEquals(SttEngineType.CUSTOM_API, SttEngineType.fromNameOrDefault("CUSTOM_API"))
        assertEquals(SttEngineType.SYSTEM, SttEngineType.fromNameOrDefault(null))
        assertEquals(SttEngineType.SYSTEM, SttEngineType.fromNameOrDefault("UNKNOWN"))

        assertTrue(!SttEngineType.SYSTEM.isCloud)
        assertTrue(!SttEngineType.AI_MODEL.isCloud)
        assertTrue(SttEngineType.CLOUD_ENGINES.all { it.isCloud })
    }

    @Test
    fun testTtsEngineTypeMapping() {
        assertEquals(TtsEngineType.SYSTEM, TtsEngineType.fromNameOrDefault("SYSTEM"))
        assertEquals(TtsEngineType.AI_MODEL, TtsEngineType.fromNameOrDefault("AI_MODEL"))
        assertEquals(TtsEngineType.ELEVENLABS_TTS, TtsEngineType.fromNameOrDefault("ELEVENLABS_TTS"))
        assertEquals(TtsEngineType.DEEPGRAM_TTS, TtsEngineType.fromNameOrDefault("deepgram_tts"))
        assertEquals(TtsEngineType.CARTESIA, TtsEngineType.fromNameOrDefault("CARTESIA"))
        assertEquals(TtsEngineType.SYSTEM, TtsEngineType.fromNameOrDefault(null))
        assertEquals(TtsEngineType.SYSTEM, TtsEngineType.fromNameOrDefault("INVALID"))

        assertTrue(!TtsEngineType.SYSTEM.isCloud)
        assertTrue(!TtsEngineType.AI_MODEL.isCloud)
        assertTrue(TtsEngineType.CLOUD_ENGINES.all { it.isCloud })
    }

    @Test
    fun testPresetVoiceModels() {
        val models = VoiceModelDefinition.PRESET_MODELS
        assertTrue("Preset voice models should not be empty", models.isNotEmpty())

        val sttModels = models.filter { it.category == VoiceModelCategory.STT }
        val ttsModels = models.filter { it.category == VoiceModelCategory.TTS }

        assertTrue("Should have multiple STT models", sttModels.size >= 3)
        assertTrue("Should have multiple TTS models", ttsModels.size >= 3)

        models.forEach { model ->
            assertTrue("Model id must not be blank", model.id.isNotBlank())
            assertTrue("Model name must not be blank", model.name.isNotBlank())
            assertTrue("Model file name must not be blank", model.fileName.isNotBlank())
            assertTrue("Model downloadUrl must be valid https URL", model.downloadUrl.startsWith("https://"))
            assertTrue("Model fallbackUrl must be valid https URL if present", model.fallbackUrl == null || model.fallbackUrl!!.startsWith("https://"))
            assertTrue("Model size must be positive", model.sizeBytes > 0)
            assertNotNull("Formatted size must not be null", model.formattedSize)
        }
    }

    @Test
    fun testKokoroModelIntegrityAndSpeakers() {
        val kokoro = VoiceModelDefinition.PRESET_MODELS.first { it.id == "kokoro-tts-82m" }
        assertEquals(VoiceModelCategory.TTS, kokoro.category)
        assertEquals(VoiceModelArchitecture.KOKORO, kokoro.architecture)
        assertTrue(kokoro.downloadUrl.contains("sherpa-onnx"))
        assertTrue(kokoro.downloadUrl.endsWith(".tar.bz2"))
        assertTrue(kokoro.sizeBytes > 90_000_000L)
        assertTrue(KokoroSpeakers.ALL.size >= 10)
        assertEquals("Bella (Warm Female)", KokoroSpeakers.labelFor(1))
    }

    @Test
    fun testCloudEffectiveConfigDefaultsAndOverrides() {
        val settings = VoiceSettings(
            sttLanguage = "hi",
            cloudSttConfigs = mapOf(
                SttEngineType.CUSTOM_API to CloudSttConfig(
                    baseUrl = "https://my-whisper.example.com/v1",
                    model = "faster-whisper-large-v3"
                )
            )
        )

        val groqDefault = settings.effectiveCloudSttConfig(SttEngineType.GROQ_WHISPER)
        assertEquals("https://api.groq.com/openai/v1", groqDefault.baseUrl)
        assertEquals("whisper-large-v3-turbo", groqDefault.model)
        assertEquals("hi", groqDefault.language)

        val customStt = settings.effectiveCloudSttConfig(SttEngineType.CUSTOM_API)
        assertEquals("https://my-whisper.example.com/v1", customStt.baseUrl)
        assertEquals("faster-whisper-large-v3", customStt.model)

        val elevenDefault = settings.effectiveCloudTtsConfig(TtsEngineType.ELEVENLABS_TTS)
        assertEquals("https://api.elevenlabs.io", elevenDefault.baseUrl)
        assertEquals("eleven_multilingual_v2", elevenDefault.model)
        assertTrue(elevenDefault.voiceId.isNotBlank())
    }

    @Test
    fun testFallbackNoticeMessageFormatting() {
        val notice = VoiceFallbackNotice(
            channel = VoiceModelCategory.STT,
            requestedEngineLabel = "Whisper Tiny",
            fallbackEngineLabel = "System Recognizer",
            reason = "Model not downloaded"
        )
        assertTrue(notice.bannerMessage.contains("Whisper Tiny"))
        assertTrue(notice.bannerMessage.contains("Model not downloaded"))
        assertTrue(notice.bannerMessage.contains("System Recognizer"))
    }

    @Test
    fun testWavHeaderEncoding() {
        val samples = floatArrayOf(0f, 0.5f, -0.5f, 1.0f, -1.0f)
        val wav = SpeechToTextManager.encodeFloatPcmToWav(samples, 16000)
        assertEquals(44 + samples.size * 2, wav.size)
        assertEquals('R'.code.toByte(), wav[0])
        assertEquals('I'.code.toByte(), wav[1])
        assertEquals('F'.code.toByte(), wav[2])
        assertEquals('F'.code.toByte(), wav[3])
        assertEquals('W'.code.toByte(), wav[8])
        assertEquals('A'.code.toByte(), wav[9])
        assertEquals('V'.code.toByte(), wav[10])
        assertEquals('E'.code.toByte(), wav[11])
    }

    @Test
    fun testLanguageTagConversion() {
        assertEquals("hi-IN", VoiceLanguages.toBcp47Tag("hi"))
        assertEquals("en-US", VoiceLanguages.toBcp47Tag("en"))
        assertTrue(VoiceLanguages.toBcp47Tag("auto").isNotBlank())
    }

    @Test
    fun testCleanMarkdownForSpeech() {
        val markdown = """
            # Header Title
            Here is **bold** and *italic* text.
            Here is a [Google Link](https://google.com).
            ```python
            def foo():
                print("hidden code")
            ```
            And inline `code_block`.
            Final text.
        """.trimIndent()

        val clean = TextToSpeechManager.cleanMarkdownForSpeech(markdown)

        assertTrue("Code block should be stripped", !clean.contains("hidden code"))
        assertTrue("Inline code should be stripped", !clean.contains("code_block"))
        assertTrue("Links should only keep link label", clean.contains("Google Link"))
        assertTrue("Link URL should not be in clean text", !clean.contains("https://google.com"))
        assertTrue("Markdown asterisks should be stripped", !clean.contains("**") && !clean.contains("*italic*"))
        assertTrue("Bold text should remain without asterisks", clean.contains("bold"))
        assertTrue("Italic text should remain without asterisks", clean.contains("italic"))
        assertTrue("Header text should remain without hash", clean.contains("Header Title") && !clean.contains("#"))
    }

    @Test
    fun testTtsSpokenProgress() {
        val progress = TtsSpokenProgress(
            utteranceId = "msg-123",
            start = 5,
            end = 10,
            word = "Hello",
            wordOccurrence = 2
        )
        assertEquals("msg-123", progress.utteranceId)
        assertEquals(5, progress.start)
        assertEquals(10, progress.end)
        assertEquals("Hello", progress.word)
        assertEquals(2, progress.wordOccurrence)
    }

    @Test
    fun testVoiceSettingsDefaultsAndActiveVoice() {
        val defaultSettings = VoiceSettings()
        assertEquals(SttEngineType.SYSTEM, defaultSettings.sttEngine)
        assertEquals(TtsEngineType.SYSTEM, defaultSettings.ttsEngine)
        assertEquals("whisper-tiny-gguf", defaultSettings.activeSttModelId)
        assertEquals("kokoro-tts-82m", defaultSettings.activeTtsModelId)
        assertEquals(null, defaultSettings.activeVoiceName)
        assertEquals(1.0f, defaultSettings.speechRate)
        assertEquals(1.0f, defaultSettings.speechPitch)
        assertTrue(defaultSettings.fallbackToSystemOnFailure)
    }

    @Test
    fun testOccurrenceIndexCalculation() {
        val text = "What is what? That is what we know."
        val word = "what"
        val pattern = Regex("""(?i)\b${Regex.escape(word)}\b""")

        val matches = pattern.findAll(text).toList()
        assertEquals(3, matches.size)

        val firstOcc = pattern.findAll(text.substring(0, matches[0].range.first)).count()
        val secondOcc = pattern.findAll(text.substring(0, matches[1].range.first)).count()
        val thirdOcc = pattern.findAll(text.substring(0, matches[2].range.first)).count()
        assertEquals(0, firstOcc)
        assertEquals(1, secondOcc)
        assertEquals(2, thirdOcc)
    }

    @Test
    fun testVoiceInputDraftNoDuplicateLogic() {
        fun computeDraft(base: String, speech: String): String {
            val clean = speech.trim()
            if (clean.isBlank()) return base
            return if (base.isEmpty()) clean else "$base $clean"
        }

        var currentDraft = computeDraft("", "Hello")
        assertEquals("Hello", currentDraft)
        currentDraft = computeDraft("", "Hello world")
        assertEquals("Hello world", currentDraft)

        currentDraft = computeDraft("Explain", "quantum computing")
        assertEquals("Explain quantum computing", currentDraft)
    }
}
