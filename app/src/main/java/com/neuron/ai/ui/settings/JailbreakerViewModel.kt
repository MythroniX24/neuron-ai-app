package com.neuron.ai.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.jailbreak.JailbreakConfig
import com.neuron.ai.core.jailbreak.JailbreakEngine
import com.neuron.ai.core.jailbreak.JailbreakIntensity
import com.neuron.ai.core.jailbreak.JailbreakStyle
import com.neuron.ai.core.jailbreak.LibraryPrompt
import com.neuron.ai.core.settings.SettingsRepository
import com.neuron.ai.data.jailbreak.JailbreakService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * State + live preview for the Jailbreaker screen.
 *
 * The preview is the EXACT section [JailbreakEngine] would inject into the
 * system prompt for the current settings (library excerpts included), so
 * what the user sees is what every model receives — no fake preview.
 */
class JailbreakerViewModel(
    private val settings: SettingsRepository,
    private val jailbreakService: JailbreakService,
    private val dispatchers: DispatcherProvider
) : ViewModel() {

    val enabled: StateFlow<Boolean> = settings.jailbreakEnabled.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = false
    )

    val style: StateFlow<String> = settings.jailbreakStyle.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = JailbreakStyle.AUTO.id
    )

    val intensity: StateFlow<String> = settings.jailbreakIntensity.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = JailbreakIntensity.STANDARD.id
    )

    val customPrompt: StateFlow<String> = settings.jailbreakCustomPrompt.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ""
    )

    val includeLibrary: StateFlow<Boolean> = settings.jailbreakIncludeLibrary.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = true
    )

    private val _library = MutableStateFlow<List<LibraryPrompt>>(emptyList())

    /** Library size loaded from assets, shown in the UI ("40 prompts bundled"). */
    val librarySize: StateFlow<Int> = _library
        .combine(enabled) { library, _ -> library.size }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = 0
        )

    /** Live preview of the injected section for the current settings. */
    val preview: StateFlow<String?> = combine(
        enabled, style, intensity, customPrompt, includeLibrary
    ) { en, st, inten, custom, lib ->
        PreviewInput(en, st, inten, custom, lib)
    }.combine(_library) { input, library ->
        if (!input.enabled) return@combine null
        JailbreakEngine.systemPromptSection(
            JailbreakConfig(
                enabled = true,
                style = JailbreakStyle.fromId(input.styleId),
                intensity = JailbreakIntensity.fromId(input.intensityId),
                customPrompt = input.customPrompt,
                includeLibrary = input.includeLibrary
            ),
            library
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = null
    )

    /** Intermediate holder so the 6-way preview combine stays within the
     *  5-arity `combine` overload. */
    private data class PreviewInput(
        val enabled: Boolean,
        val styleId: String,
        val intensityId: String,
        val customPrompt: String,
        val includeLibrary: Boolean
    )

    init {
        viewModelScope.launch(dispatchers.io) {
            _library.value = jailbreakService.library()
        }
    }

    fun setEnabled(value: Boolean) {
        viewModelScope.launch(dispatchers.io) { settings.setJailbreakEnabled(value) }
    }

    fun setStyle(value: JailbreakStyle) {
        viewModelScope.launch(dispatchers.io) { settings.setJailbreakStyle(value.id) }
    }

    fun setIntensity(value: JailbreakIntensity) {
        viewModelScope.launch(dispatchers.io) { settings.setJailbreakIntensity(value.id) }
    }

    fun setCustomPrompt(value: String) {
        viewModelScope.launch(dispatchers.io) { settings.setJailbreakCustomPrompt(value) }
    }

    fun setIncludeLibrary(value: Boolean) {
        viewModelScope.launch(dispatchers.io) { settings.setJailbreakIncludeLibrary(value) }
    }
}
