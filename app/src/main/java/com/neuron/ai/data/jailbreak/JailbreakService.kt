package com.neuron.ai.data.jailbreak

import android.content.Context
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.jailbreak.JailbreakConfig
import com.neuron.ai.core.jailbreak.JailbreakEngine
import com.neuron.ai.core.jailbreak.JailbreakIntensity
import com.neuron.ai.core.jailbreak.JailbreakStyle
import com.neuron.ai.core.jailbreak.LibraryPrompt
import com.neuron.ai.core.settings.SettingsRepository
import kotlinx.coroutines.flow.first

/**
 * Android-side glue for the Jailbreaker system: reads the five jailbreak
 * preferences, lazily loads the bundled L1B3RT4S library once, and builds
 * the system-prompt section via the pure [JailbreakEngine].
 *
 * The section is appended to `AgentGoal.systemPromptSuffix`, so it applies
 * to every model — cloud providers and the on-device llama.cpp provider —
 * and to both the interactive chat and scheduled autonomous workers.
 */
class JailbreakService(
    private val context: Context,
    private val settings: SettingsRepository,
    private val dispatchers: DispatcherProvider
) {

    @Volatile
    private var cachedLibrary: List<LibraryPrompt>? = null

    /** Bundled L1B3RT4S prompts, loaded once and cached for the process. */
    suspend fun library(): List<LibraryPrompt> {
        cachedLibrary?.let { return it }
        val loaded = runCatching {
            JailbreakLibraryLoader.load(context, dispatchers)
        }.getOrDefault(emptyList())
        cachedLibrary = loaded
        return loaded
    }

    /** Current Jailbreaker settings as a pure [JailbreakConfig]. */
    suspend fun currentConfig(): JailbreakConfig = JailbreakConfig(
        enabled = settings.jailbreakEnabled.first(),
        style = JailbreakStyle.fromId(settings.jailbreakStyle.first()),
        intensity = JailbreakIntensity.fromId(settings.jailbreakIntensity.first()),
        customPrompt = settings.jailbreakCustomPrompt.first(),
        includeLibrary = settings.jailbreakIncludeLibrary.first()
    )

    /**
     * The section to append to the system prompt, or null when the
     * jailbreaker is off / would inject nothing. Never throws: a failure
     * degrades to "no jailbreak section" so a chat turn still runs.
     */
    suspend fun buildSection(): String? = runCatching {
        val config = currentConfig()
        val library = if (config.includeLibrary) library() else emptyList()
        JailbreakEngine.systemPromptSection(config, library)
    }.getOrNull()
}
