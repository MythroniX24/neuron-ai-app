package com.neuron.ai.core.settings

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.preferencesDataStore
import com.neuron.ai.core.coroutines.DispatcherProvider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** User-facing appearance preference. LIGHT is the product default. */
enum class ThemeMode {
    LIGHT, DARK, SYSTEM;

    val label: String
        get() = when (this) {
            LIGHT -> "Light"
            DARK -> "Dark"
            SYSTEM -> "System"
        }

    companion object {
        fun fromNameOrDefault(name: String?): ThemeMode =
            entries.firstOrNull { it.name == name } ?: LIGHT
    }
}

/**
 * How much vertical room each AI reply gets between lines. Stored as a name so
 * a future option can be added without renumbering anyone's saved choice.
 */
enum class ResponseSpacing(
    val label: String,
    /** Multiplier for text line-height; 1.0 keeps the design-system default. */
    val lineHeightScale: Float,
    /** Gap between markdown blocks; scales gently with the line spacing. */
    val blockGapScale: Float
) {
    COMPACT("Compact", 0.86f, 0.7f),
    COMFORTABLE("Default", 1f, 1f),
    RELAXED("Relaxed", 1.18f, 1.2f),
    AIRY("Airy", 1.38f, 1.45f);

    val previewGap get() = (3f * blockGapScale).dp

    companion object {
        fun fromNameOrNull(name: String?): ResponseSpacing? =
            entries.firstOrNull { it.name.equals(name?.trim(), ignoreCase = true) }

        fun fromNameOrDefault(name: String?): ResponseSpacing =
            fromNameOrNull(name) ?: COMFORTABLE
    }
}

/**
 * AI-selected readability per markdown block kind. Paragraphs and lists get
 * independent presets so a dense list does not inherit the airy line height
 * chosen for prose (and vice versa). There is no user-facing spacing setting:
 * the model picks it per reply through the `ui.reply_spacing` tool.
 */
data class ReplySpacingProfile(
    /** Line spacing for prose paragraphs, quotes and headings. */
    val paragraph: ResponseSpacing = ResponseSpacing.COMFORTABLE,
    /** Line spacing inside bullet and numbered lists. */
    val list: ResponseSpacing = ResponseSpacing.COMFORTABLE,
    /**
     * Air BETWEEN blocks (paragraph gaps). Independent of line spacing, so a
     * reply can keep lines tight and paragraphs airy, or the reverse.
     */
    val gap: ResponseSpacing = ResponseSpacing.COMFORTABLE
) {
    companion object {
        /**
         * Reads what the message stored, falling back per field to
         * [defaultLine] / [defaultGap] — never collapsing the line-spacing
         * choice and the paragraph-gap choice into one value.
         */
        fun fromNames(
            paragraph: String?,
            list: String?,
            legacy: String? = null,
            gap: String? = null,
            defaultLine: ResponseSpacing = ResponseSpacing.COMFORTABLE,
            defaultGap: ResponseSpacing = ResponseSpacing.COMFORTABLE
        ): ReplySpacingProfile = ReplySpacingProfile(
            paragraph = ResponseSpacing.fromNameOrNull(paragraph)
                ?: ResponseSpacing.fromNameOrNull(legacy)
                ?: defaultLine,
            list = ResponseSpacing.fromNameOrNull(list)
                ?: ResponseSpacing.fromNameOrNull(legacy)
                ?: defaultLine,
            // Legacy replies only ever stored one value: it seeds line
            // spacing, while the paragraph gap keeps its own default.
            gap = ResponseSpacing.fromNameOrNull(gap) ?: defaultGap
        )
    }
}

interface SettingsRepository {
    val themeMode: Flow<ThemeMode>
    suspend fun setThemeMode(mode: ThemeMode)

    /** Fast synchronous boot cache for Frame-1 theme composition (backed by DataStore). */
    fun initialThemeModeSnapshot(): ThemeMode = ThemeMode.LIGHT

    /** Fast synchronous boot cache for Frame-1 start route (null only on first launch after update). */
    fun initialSetupCompletedSnapshot(): Boolean? = null

    /** Last model the user picked — survives restarts and pre-fills new chats. */
    val lastModelSelection: Flow<Pair<String, String>?>
    suspend fun setLastModelSelection(providerId: String, modelId: String)

    /** User's custom system instructions / persona applied to every conversation. */
    val customInstructions: Flow<String>
    suspend fun setCustomInstructions(instructions: String)

    /** Whether custom instructions are currently active (allows toggling without deleting text). */
    val customInstructionsEnabled: Flow<Boolean>
    suspend fun setCustomInstructionsEnabled(enabled: Boolean)

    /** Automatically match & surface relevant skills to the AI during chat turns. */
    val autoRecommendSkills: Flow<Boolean>
    suspend fun setAutoRecommendSkills(enabled: Boolean)

    /** Whether the first-time setup / onboarding wizard was completed or skipped. */
    val hasCompletedInitialSetup: Flow<Boolean>
    suspend fun setCompletedInitialSetup(completed: Boolean)

    /** Optional user-provided SearXNG instance URL for private/self-hosted image & web search. */
    val searxngBaseUrl: Flow<String>
        get() = flowOf("")

    suspend fun setSearxngBaseUrl(url: String) {}

    /** Whether AI task notifications are enabled. */
    val notificationsEnabled: Flow<Boolean>
        get() = flowOf(true)

    suspend fun setNotificationsEnabled(enabled: Boolean) {}

    /** Delivery mode: "minimized" (background only) or "always". */
    val notifyWhenMode: Flow<String>
        get() = flowOf("minimized")

    suspend fun setNotifyWhenMode(mode: String) {}

    /** Notify when a task finishes successfully. */
    val notifyOnComplete: Flow<Boolean>
        get() = flowOf(true)

    suspend fun setNotifyOnComplete(enabled: Boolean) {}

    /** Notify when a task fails or stops with an error. */
    val notifyOnError: Flow<Boolean>
        get() = flowOf(true)

    suspend fun setNotifyOnError(enabled: Boolean) {}

    /** Editable AI instructions controlling when and how notifications are phrased. */
    val notificationStylePrompt: Flow<String>
        get() = flowOf("")

    suspend fun setNotificationStylePrompt(prompt: String) {}

    /** Automatically launch local OmniRoute AI router on app start. */
    val omniRouteAutoStart: Flow<Boolean>
        get() = flowOf(false)

    suspend fun setOmniRouteAutoStart(enabled: Boolean) {}

    /** TCP port for local OmniRoute AI router (default 20128). */
    val omniRoutePort: Flow<Int>
        get() = flowOf(20128)

    suspend fun setOmniRoutePort(port: Int) {}

    /** Persisted Code Editor settings (light theme default). */
    val editorSettings: Flow<com.neuron.ai.core.editor.EditorSettings>
        get() = flowOf(com.neuron.ai.core.editor.EditorSettings())

    suspend fun setEditorSettings(settings: com.neuron.ai.core.editor.EditorSettings) {}

    /** Persisted Auto Model Routing policy & preferences. */
    val routingPreference: Flow<com.neuron.ai.core.intelligence.RoutingPreferenceConfig>
        get() = flowOf(com.neuron.ai.core.intelligence.RoutingPreferenceConfig())

    suspend fun setRoutingPreference(pref: com.neuron.ai.core.intelligence.RoutingPreferenceConfig) {}

    /** User's selected reasoning/thinking effort level for effort-capable models. */
    val reasoningEffort: Flow<String?>
        get() = flowOf(null)

    suspend fun setReasoningEffort(effort: String?) {}

    /** Fast synchronous boot cache for Permission Mode (`ask_every_time`, `ask_when_needed`, `fully_automated`). */
    fun initialPermissionModeSnapshot(): String = "ask_when_needed"

    /** Persisted tool Permission Mode (Strict / Smart / Auto). */
    val permissionMode: Flow<String>
        get() = flowOf("ask_when_needed")

    suspend fun setPermissionMode(modeKey: String) {}
}

private val Context.neuronDataStore by preferencesDataStore(name = "neuron_settings")

/** DataStore-backed settings. Add new preferences here as the app grows. */
class SettingsRepositoryImpl(
    context: Context,
    @Suppress("UNUSED_PARAMETER") dispatchers: DispatcherProvider
) : SettingsRepository {

    private val appCtx = context.applicationContext
    private val dataStore = appCtx.neuronDataStore
    private val bootPrefs by lazy(LazyThreadSafetyMode.PUBLICATION) {
        appCtx.getSharedPreferences(BOOT_CACHE_PREFS, Context.MODE_PRIVATE)
    }

    override fun initialThemeModeSnapshot(): ThemeMode =
        ThemeMode.fromNameOrDefault(bootPrefs.getString(BOOT_KEY_THEME_MODE, null))

    override fun initialSetupCompletedSnapshot(): Boolean? =
        if (bootPrefs.contains(BOOT_KEY_SETUP_DONE)) bootPrefs.getBoolean(BOOT_KEY_SETUP_DONE, false) else null

    override val themeMode: Flow<ThemeMode> = dataStore.data
        .map { prefs -> ThemeMode.fromNameOrDefault(prefs[KEY_THEME_MODE]) }
        .onEach { mode ->
            if (bootPrefs.getString(BOOT_KEY_THEME_MODE, null) != mode.name) {
                bootPrefs.edit().putString(BOOT_KEY_THEME_MODE, mode.name).apply()
            }
        }

    override suspend fun setThemeMode(mode: ThemeMode) {
        bootPrefs.edit().putString(BOOT_KEY_THEME_MODE, mode.name).apply()
        dataStore.edit { prefs -> prefs[KEY_THEME_MODE] = mode.name }
    }

    override val lastModelSelection: Flow<Pair<String, String>?> = dataStore.data
        .map { prefs ->
            val provider = prefs[KEY_LAST_PROVIDER]
            val model = prefs[KEY_LAST_MODEL]
            if (provider != null && model != null) {
                provider to model
            } else {
                com.neuron.ai.data.intelligence.ParallelOrchestrator.AUTO_PROVIDER_ID to "auto"
            }
        }

    override suspend fun setLastModelSelection(providerId: String, modelId: String) {
        dataStore.edit { prefs ->
            prefs[KEY_LAST_PROVIDER] = providerId
            prefs[KEY_LAST_MODEL] = modelId
        }
    }

    override val customInstructions: Flow<String> = dataStore.data
        .map { prefs -> prefs[KEY_CUSTOM_INSTRUCTIONS].orEmpty() }

    override suspend fun setCustomInstructions(instructions: String) {
        dataStore.edit { prefs ->
            prefs[KEY_CUSTOM_INSTRUCTIONS] = instructions
        }
    }

    override val customInstructionsEnabled: Flow<Boolean> = dataStore.data
        .map { prefs -> prefs[KEY_CUSTOM_INSTRUCTIONS_ENABLED] ?: true }

    override suspend fun setCustomInstructionsEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_CUSTOM_INSTRUCTIONS_ENABLED] = enabled
        }
    }

    override val autoRecommendSkills: Flow<Boolean> = dataStore.data
        .map { prefs -> prefs[KEY_AUTO_RECOMMEND_SKILLS] ?: true }

    override suspend fun setAutoRecommendSkills(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_AUTO_RECOMMEND_SKILLS] = enabled
        }
    }

    override val hasCompletedInitialSetup: Flow<Boolean> = dataStore.data
        .map { prefs ->
            (prefs[KEY_SETUP_VERSION] ?: 0) >= CURRENT_SETUP_VERSION
        }
        .onEach { done ->
            if (!bootPrefs.contains(BOOT_KEY_SETUP_DONE) ||
                bootPrefs.getBoolean(BOOT_KEY_SETUP_DONE, false) != done
            ) {
                bootPrefs.edit().putBoolean(BOOT_KEY_SETUP_DONE, done).apply()
            }
        }

    override suspend fun setCompletedInitialSetup(completed: Boolean) {
        bootPrefs.edit().putBoolean(BOOT_KEY_SETUP_DONE, completed).apply()
        dataStore.edit { prefs ->
            prefs[KEY_COMPLETED_INITIAL_SETUP] = completed
            prefs[KEY_SETUP_VERSION] = if (completed) CURRENT_SETUP_VERSION else 0
        }
    }

    override val searxngBaseUrl: Flow<String> = dataStore.data
        .map { prefs -> prefs[KEY_SEARXNG_BASE_URL].orEmpty() }

    override suspend fun setSearxngBaseUrl(url: String) {
        dataStore.edit { prefs ->
            prefs[KEY_SEARXNG_BASE_URL] = url.trim().trimEnd('/')
        }
    }

    override val notificationsEnabled: Flow<Boolean> = dataStore.data
        .map { prefs -> prefs[KEY_NOTIFICATIONS_ENABLED] ?: true }

    override suspend fun setNotificationsEnabled(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[KEY_NOTIFICATIONS_ENABLED] = enabled }
    }

    override val notifyWhenMode: Flow<String> = dataStore.data
        .map { prefs -> prefs[KEY_NOTIFY_WHEN_MODE] ?: "minimized" }

    override suspend fun setNotifyWhenMode(mode: String) {
        dataStore.edit { prefs -> prefs[KEY_NOTIFY_WHEN_MODE] = mode }
    }

    override val notifyOnComplete: Flow<Boolean> = dataStore.data
        .map { prefs -> prefs[KEY_NOTIFY_ON_COMPLETE] ?: true }

    override suspend fun setNotifyOnComplete(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[KEY_NOTIFY_ON_COMPLETE] = enabled }
    }

    override val notifyOnError: Flow<Boolean> = dataStore.data
        .map { prefs -> prefs[KEY_NOTIFY_ON_ERROR] ?: true }

    override suspend fun setNotifyOnError(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[KEY_NOTIFY_ON_ERROR] = enabled }
    }

    override val notificationStylePrompt: Flow<String> = dataStore.data
        .map { prefs -> prefs[KEY_NOTIFICATION_STYLE_PROMPT].orEmpty() }

    override suspend fun setNotificationStylePrompt(prompt: String) {
        dataStore.edit { prefs -> prefs[KEY_NOTIFICATION_STYLE_PROMPT] = prompt }
    }

    override val omniRouteAutoStart: Flow<Boolean> = dataStore.data
        .map { prefs -> prefs[KEY_OMNIROUTE_AUTO_START] ?: false }

    override suspend fun setOmniRouteAutoStart(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[KEY_OMNIROUTE_AUTO_START] = enabled }
    }

    override val omniRoutePort: Flow<Int> = dataStore.data
        .map { prefs -> prefs[KEY_OMNIROUTE_PORT] ?: 20128 }

    override suspend fun setOmniRoutePort(port: Int) {
        dataStore.edit { prefs -> prefs[KEY_OMNIROUTE_PORT] = port.coerceIn(1024, 65535) }
    }

    private val editorJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    override val editorSettings: Flow<com.neuron.ai.core.editor.EditorSettings> = dataStore.data
        .map { prefs ->
            prefs[KEY_EDITOR_SETTINGS]?.let { raw ->
                runCatching { editorJson.decodeFromString<com.neuron.ai.core.editor.EditorSettings>(raw) }.getOrNull()
            } ?: com.neuron.ai.core.editor.EditorSettings()
        }

    override suspend fun setEditorSettings(settings: com.neuron.ai.core.editor.EditorSettings) {
        dataStore.edit { prefs ->
            prefs[KEY_EDITOR_SETTINGS] = editorJson.encodeToString(settings)
        }
    }

    override val routingPreference: Flow<com.neuron.ai.core.intelligence.RoutingPreferenceConfig> = dataStore.data
        .map { prefs ->
            prefs[KEY_ROUTING_PREFERENCE]?.let { raw ->
                runCatching {
                    editorJson.decodeFromString<com.neuron.ai.core.intelligence.RoutingPreferenceConfig>(raw)
                }.getOrNull()
            } ?: com.neuron.ai.core.intelligence.RoutingPreferenceConfig()
        }

    override suspend fun setRoutingPreference(pref: com.neuron.ai.core.intelligence.RoutingPreferenceConfig) {
        dataStore.edit { prefs ->
            prefs[KEY_ROUTING_PREFERENCE] = editorJson.encodeToString(pref)
        }
    }

    override val reasoningEffort: Flow<String?> = dataStore.data
        .map { prefs -> prefs[KEY_REASONING_EFFORT]?.takeIf { it.isNotBlank() } }

    override suspend fun setReasoningEffort(effort: String?) {
        dataStore.edit { prefs ->
            val cleaned = effort?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
            if (cleaned != null) {
                prefs[KEY_REASONING_EFFORT] = cleaned
            } else {
                prefs.remove(KEY_REASONING_EFFORT)
            }
        }
    }

    override fun initialPermissionModeSnapshot(): String =
        bootPrefs.getString(BOOT_KEY_PERMISSION_MODE, null)?.takeIf { it.isNotBlank() }
            ?: com.neuron.ai.core.permissions.PermissionMode.ASK_WHEN_NEEDED.storageKey

    override val permissionMode: Flow<String> = dataStore.data
        .map { prefs ->
            val stored = prefs[KEY_PERMISSION_MODE]
            com.neuron.ai.core.permissions.PermissionMode.fromKey(stored).storageKey
        }
        .onEach { modeKey ->
            if (bootPrefs.getString(BOOT_KEY_PERMISSION_MODE, null) != modeKey) {
                bootPrefs.edit().putString(BOOT_KEY_PERMISSION_MODE, modeKey).apply()
            }
        }

    override suspend fun setPermissionMode(modeKey: String) {
        val normalized = com.neuron.ai.core.permissions.PermissionMode.fromKey(modeKey).storageKey
        bootPrefs.edit().putString(BOOT_KEY_PERMISSION_MODE, normalized).apply()
        dataStore.edit { prefs ->
            prefs[KEY_PERMISSION_MODE] = normalized
        }
    }

    private companion object {
        const val BOOT_CACHE_PREFS = "neuron_boot_cache"
        const val BOOT_KEY_THEME_MODE = "theme_mode"
        const val BOOT_KEY_SETUP_DONE = "setup_completed"
        const val BOOT_KEY_PERMISSION_MODE = "permission_mode"
        const val CURRENT_SETUP_VERSION = 2
        val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
        val KEY_LAST_PROVIDER = stringPreferencesKey("last_provider_id")
        val KEY_LAST_MODEL = stringPreferencesKey("last_model_id")
        val KEY_CUSTOM_INSTRUCTIONS = stringPreferencesKey("custom_instructions")
        val KEY_CUSTOM_INSTRUCTIONS_ENABLED = androidx.datastore.preferences.core.booleanPreferencesKey("custom_instructions_enabled")
        val KEY_AUTO_RECOMMEND_SKILLS = androidx.datastore.preferences.core.booleanPreferencesKey("auto_recommend_skills")
        val KEY_COMPLETED_INITIAL_SETUP = androidx.datastore.preferences.core.booleanPreferencesKey("completed_initial_setup")
        val KEY_SETUP_VERSION = androidx.datastore.preferences.core.intPreferencesKey("setup_wizard_version")
        val KEY_SEARXNG_BASE_URL = stringPreferencesKey("searxng_base_url")
        val KEY_NOTIFICATIONS_ENABLED = androidx.datastore.preferences.core.booleanPreferencesKey("notifications_enabled")
        val KEY_NOTIFY_WHEN_MODE = stringPreferencesKey("notify_when_mode")
        val KEY_NOTIFY_ON_COMPLETE = androidx.datastore.preferences.core.booleanPreferencesKey("notify_on_complete")
        val KEY_NOTIFY_ON_ERROR = androidx.datastore.preferences.core.booleanPreferencesKey("notify_on_error")
        val KEY_NOTIFICATION_STYLE_PROMPT = stringPreferencesKey("notification_style_prompt")
        val KEY_OMNIROUTE_AUTO_START = androidx.datastore.preferences.core.booleanPreferencesKey("omniroute_auto_start")
        val KEY_OMNIROUTE_PORT = androidx.datastore.preferences.core.intPreferencesKey("omniroute_port")
        val KEY_EDITOR_SETTINGS = stringPreferencesKey("code_editor_settings_json")
        val KEY_ROUTING_PREFERENCE = stringPreferencesKey("auto_routing_preference_json")
        val KEY_REASONING_EFFORT = stringPreferencesKey("reasoning_effort")
        val KEY_PERMISSION_MODE = stringPreferencesKey("permission_mode")
    }
}
