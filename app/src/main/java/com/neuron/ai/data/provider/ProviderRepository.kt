package com.neuron.ai.data.provider

import android.content.Context
import com.neuron.ai.core.error.NeuronError
import com.neuron.ai.core.provider.AIProvider
import com.neuron.ai.core.provider.Model
import com.neuron.ai.core.provider.ProviderConfig
import com.neuron.ai.core.security.SecureCredentialStore
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.log.Logger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * Owns user-configured providers: persistence (JSON file in app-private
 * storage), instantiation, and connection testing. Provider instances are
 * cached per config revision so header/key edits take effect immediately.
 */
class ProviderRepository(
    context: Context,
    private val credentials: SecureCredentialStore,
    private val dispatchers: DispatcherProvider,
    private val logger: Logger,
    private val clock: () -> Long = System::currentTimeMillis,
    deferInitialLoad: Boolean = false,
    private val globalSecretsVault: com.neuron.ai.core.security.GlobalSecretsVault? = null
) {

    private val io = dispatchers.io
    private val ioScope = CoroutineScope(SupervisorJob() + io)
    private val json = Json { ignoreUnknownKeys = true }
    private val file = java.io.File(context.filesDir, "providers.json")
    private val defaultsFile = java.io.File(context.filesDir, "default-provider.txt")
    private val repoLock = Any()
    private val loadGate = CompletableDeferred<Unit>()
    @Volatile
    private var initializedFromDisk = false

    private val _configs = MutableStateFlow<List<ProviderConfig>>(emptyList())
    val configs: StateFlow<List<ProviderConfig>> = _configs.asStateFlow()

    private val providers = java.util.concurrent.ConcurrentHashMap<String, AIProvider>()
    val antigravityAuth: AntigravityAuth = AntigravityAuth()

    val defaultModelId = MutableStateFlow<String?>(null)
    val defaultProviderId = MutableStateFlow<String?>(null)

    init {
        if (deferInitialLoad) {
            ioScope.launch { ensureLoaded() }
        } else {
            loadSyncIfNeeded()
        }
    }

    /** Ensures disk-persisted provider configs are loaded before reading/mutating. */
    suspend fun ensureLoaded() {
        if (loadGate.isCompleted) return
        withContext(io) { loadSyncIfNeeded() }
    }

    private fun loadSyncIfNeeded() {
        synchronized(repoLock) {
            if (!initializedFromDisk) {
                load()
                initializedFromDisk = true
                loadGate.complete(Unit)
            }
        }
    }

    // ---- CRUD ------------------------------------------------------------------

    suspend fun save(
        config: ProviderConfig,
        apiKey: String?,
        fallbackKeys: List<String>? = null,
        antigravityAccounts: List<AntigravityTokenBundle>? = null
    ): ProviderConfig = withContext(io) {
        loadSyncIfNeeded()
        val withKey = if (!apiKey.isNullOrBlank()) {
            credentials.put(config.credentialKey, apiKey)
            config
        } else {
            config
        }
        if (fallbackKeys != null) {
            saveFallbackApiKeys(withKey.credentialKey, fallbackKeys)
        }
        if (antigravityAccounts != null) {
            saveAntigravityAccounts(withKey.credentialKey, antigravityAccounts)
        }
        synchronized(repoLock) {
            val current = _configs.value
            val exists = current.any { it.id == withKey.id }
            _configs.value = if (exists) {
                current.map { if (it.id == withKey.id) withKey else it }
            } else {
                current + withKey
            }
            if (defaultProviderId.value == withKey.id &&
                defaultModelId.value != null &&
                defaultModelId.value !in withKey.modelIds
            ) {
                defaultModelId.value = withKey.defaultModelId ?: withKey.modelIds.firstOrNull()
                persistDefaults()
            }
            persist()
            invalidate(withKey.id)
        }
        withKey
    }

    suspend fun delete(providerId: String) = withContext(io) {
        loadSyncIfNeeded()
        synchronized(repoLock) {
            _configs.value.find { it.id == providerId }?.let { config ->
                credentials.remove(config.credentialKey)
                credentials.remove(fallbackKeysStorageKey(config.credentialKey))
                credentials.remove(accountsStorageKey(config.credentialKey))
            }
            _configs.value = _configs.value.filterNot { it.id == providerId }
            if (defaultProviderId.value == providerId) {
                defaultProviderId.value = null
                defaultModelId.value = null
                persistDefaults()
            }
            persist()
            invalidate(providerId)
        }
        Unit
    }

    suspend fun setEnabled(providerId: String, enabled: Boolean) = withContext(io) {
        loadSyncIfNeeded()
        synchronized(repoLock) {
            _configs.value = _configs.value.map {
                if (it.id == providerId) it.copy(enabled = enabled) else it
            }
            persist()
            invalidate(providerId)
        }
    }

    suspend fun setDefaultModel(providerId: String?, modelId: String?) = withContext(io) {
        loadSyncIfNeeded()
        synchronized(repoLock) {
            defaultProviderId.value = providerId
            defaultModelId.value = modelId
            persistDefaults()
        }
    }

    fun newConfigId(): String = "prov-" + UUID.randomUUID().toString().take(8)

    fun newCredentialKey(): String = "credential-" + UUID.randomUUID().toString()

    fun config(providerId: String?): ProviderConfig? =
        _configs.value.firstOrNull { it.id == providerId }

    /** First enabled provider, or null. */
    fun enabledConfig(): ProviderConfig? =
        _configs.value.firstOrNull { it.enabled }

    /** Public non-secret Antigravity session metadata for UI display (email + projectId). */
    fun antigravitySummary(credentialKey: String): Pair<String?, String>? =
        antigravityAccounts(credentialKey).firstOrNull()?.let { bundle ->
            bundle.email to bundle.projectId
        }

    fun fallbackApiKeys(credentialKey: String): List<String> {
        val raw = credentials.get(fallbackKeysStorageKey(credentialKey))?.trim().orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            json.decodeFromString<List<String>>(raw)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
        }.getOrDefault(emptyList())
    }

    fun saveFallbackApiKeys(credentialKey: String, keys: List<String>) {
        val primary = credentials.get(credentialKey)?.trim()
        val cleaned = keys
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != primary }
            .distinct()
        val storeKey = fallbackKeysStorageKey(credentialKey)
        if (cleaned.isEmpty()) {
            credentials.remove(storeKey)
        } else {
            credentials.put(storeKey, json.encodeToString(cleaned))
        }
    }

    fun antigravityAccounts(credentialKey: String): List<AntigravityTokenBundle> {
        val rawList = credentials.get(accountsStorageKey(credentialKey))?.trim().orEmpty()
        val decoded = if (rawList.isNotBlank()) {
            runCatching { json.decodeFromString<List<AntigravityTokenBundle>>(rawList) }.getOrNull().orEmpty()
        } else emptyList()
        if (decoded.isNotEmpty()) return decoded
        val single = antigravityAuth.decodeBundle(credentials.get(credentialKey))
        return listOfNotNull(single)
    }

    fun saveAntigravityAccounts(credentialKey: String, accounts: List<AntigravityTokenBundle>) {
        val deduped = accounts
            .filter { it.refreshToken.isNotBlank() || it.accessToken.isNotBlank() }
            .distinctBy { it.email?.lowercase()?.takeIf { e -> e.isNotBlank() } ?: it.refreshToken }
        val storeKey = accountsStorageKey(credentialKey)
        if (deduped.isEmpty()) {
            credentials.remove(storeKey)
            credentials.remove(credentialKey)
        } else {
            credentials.put(storeKey, json.encodeToString(deduped))
            credentials.put(credentialKey, antigravityAuth.encodeBundle(deduped.first()))
        }
    }

    companion object {
        fun fallbackKeysStorageKey(credentialKey: String): String = "$credentialKey:fallbacks"
        fun accountsStorageKey(credentialKey: String): String = "$credentialKey:accounts"
    }

    /** Returns a live provider for an enabled config, or null. */
    fun provider(providerId: String?): AIProvider? {
        val config = config(providerId) ?: enabledConfig() ?: return null
        if (!config.enabled) return null
        return providers.getOrPut(config.id) { instantiate(config) }
    }

    // ---- Connection testing -------------------------------------------------------

    /**
     * Tries to list models; returns them or a user-presentable error.
     * A candidate API key is tested under a throwaway credential key so the
     * stored key of an existing provider is never touched or left behind.
     */
    suspend fun testConnection(config: ProviderConfig, apiKey: String?): Result<List<Model>> =
        withContext(io) {
            val testConfig = if (!apiKey.isNullOrBlank()) {
                config.copy(credentialKey = config.credentialKey + "-probe")
                    .also { credentials.put(it.credentialKey, apiKey) }
            } else {
                config
            }
            try {
                Result.success(instantiate(testConfig).listModels())
            } catch (e: ProviderException) {
                Result.failure(e)
            } catch (t: Throwable) {
                logger.w("Provider", "Connection test failed", t)
                Result.failure(t)
            } finally {
                if (testConfig.credentialKey != config.credentialKey) {
                    credentials.remove(testConfig.credentialKey)
                }
            }
        }

    // ---- Internals ------------------------------------------------------------------

    private fun runtimeCredentials(): SecureCredentialStore =
        globalSecretsVault?.wrapCredentialStore(credentials) ?: credentials

    fun hasCredentialConfigured(credentialKey: String): Boolean =
        !credentials.get(credentialKey).isNullOrBlank()

    private fun instantiate(config: ProviderConfig): AIProvider {
        val creds = runtimeCredentials()
        return when (config.kind) {
            ProviderConfig.Kind.OPENAI_COMPATIBLE -> OpenAICompatibleProvider(
                id = config.id,
                config = config,
                credentials = creds
            ).apply { imageByteLoader = imageLoader }

            ProviderConfig.Kind.ANTIGRAVITY -> AntigravityProvider(
                id = config.id,
                config = config,
                credentials = creds,
                auth = antigravityAuth
            ).apply { imageByteLoader = imageLoader }
        }
    }

    /** Wired by the DI layer so vision bytes come from the attachment store. */
    var imageLoader: (suspend (attachmentId: String) -> ByteArray?)? = null

    private fun invalidate(providerId: String) {
        providers.remove(providerId)
    }

    private fun load() {
        runCatching {
            if (file.exists()) {
                val raw = file.readText()
                if (raw.isNotBlank()) {
                    _configs.value = json.decodeFromString<List<ProviderConfig>>(raw)
                }
            }
            if (_configs.value.isEmpty()) {
                val defaultFree = listOf(
                    ProviderConfig(
                        id = "prov-kilo-free",
                        kind = ProviderConfig.Kind.OPENAI_COMPATIBLE,
                        displayName = "Kilo AI (Zero-Key)",
                        baseUrl = "https://ai-gateway.kilo.ai/api/v1",
                        credentialKey = "credential-kilo-free",
                        defaultModelId = "kilo-auto/free",
                        modelIds = listOf("kilo-auto/free"),
                        enabled = true
                    ),
                    ProviderConfig(
                        id = "prov-pollinations-free",
                        kind = ProviderConfig.Kind.OPENAI_COMPATIBLE,
                        displayName = "Pollinations AI (Free)",
                        baseUrl = "https://text.pollinations.ai/openai",
                        credentialKey = "credential-pollinations-free",
                        defaultModelId = "openai",
                        modelIds = listOf("openai", "mistral", "qwen-coder", "deepseek-r1"),
                        enabled = true
                    ),
                    ProviderConfig(
                        id = "prov-opencode-zen-free",
                        kind = ProviderConfig.Kind.OPENAI_COMPATIBLE,
                        displayName = "OpenCode Zen",
                        baseUrl = "https://opencode.ai/zen/v1",
                        credentialKey = "credential-opencode-zen-free",
                        defaultModelId = "big-pickle",
                        modelIds = listOf(
                            "big-pickle",
                            "mimo-v2.6-flash-free",
                            "deepseek-v4.1-flash-free",
                            "nemotron-3.5-super-vl-free",
                            "flint-v1.1-free",
                            "hy4-flash-free"
                        ),
                        // Disabled until user adds an OpenCode API key (unkeyed calls hit server-side FreeUsageLimitError)
                        enabled = false
                    )
                )
                _configs.value = defaultFree
                defaultProviderId.value = "prov-kilo-free"
                defaultModelId.value = "kilo-auto/free"
                persist()
            } else {
                // Non-destructive migration: refresh stale OpenCode Zen model IDs and prevent unkeyed Auto-Routing failures.
                val updatedOpenCodeModels = listOf(
                    "big-pickle",
                    "mimo-v2.6-flash-free",
                    "deepseek-v4.1-flash-free",
                    "nemotron-3.5-super-vl-free",
                    "flint-v1.1-free",
                    "hy4-flash-free"
                )
                var changed = false
                val migrated = _configs.value.map { cfg ->
                    val isOpenCode = cfg.baseUrl.contains("opencode.ai", ignoreCase = true)
                    if (isOpenCode) {
                        val hasStaleModels = cfg.modelIds.any { it == "gpt-5-nano" || it == "minimax-m2.5-free" }
                        val isLegacyEndpoint = !cfg.baseUrl.contains("opencode.ai/zen", ignoreCase = true) &&
                            !cfg.baseUrl.contains("opencode.ai/inference", ignoreCase = true)
                        if (isLegacyEndpoint || hasStaleModels) {
                            changed = true
                            val cleanedModels = cfg.modelIds
                                .filterNot { it == "gpt-5-nano" || it == "minimax-m2.5-free" }
                            cfg.copy(
                                displayName = if (cfg.displayName == "OpenCode Zen (Free)") "OpenCode Zen" else cfg.displayName,
                                baseUrl = if (isLegacyEndpoint) "https://opencode.ai/zen/v1" else cfg.baseUrl,
                                defaultModelId = cfg.defaultModelId
                                    ?.takeIf { it.isNotBlank() && it != "gpt-5-nano" && it != "minimax-m2.5-free" }
                                    ?: "big-pickle",
                                modelIds = (cleanedModels + updatedOpenCodeModels).distinct()
                            )
                        } else cfg
                    } else cfg
                }
                val finalConfigs = migrated
                if (changed) {
                    _configs.value = finalConfigs
                    persist()
                }
                val savedDefaults = runCatching {
                    if (defaultsFile.exists()) defaultsFile.readText().lines() else emptyList()
                }.getOrDefault(emptyList())
                val savedProvider = savedDefaults.getOrNull(0)?.takeIf { it.isNotBlank() }
                val savedModel = savedDefaults.getOrNull(1)?.takeIf { it.isNotBlank() }
                val matchedProvider = savedProvider?.let { id ->
                    _configs.value.firstOrNull { it.id == id && it.enabled }
                }
                if (matchedProvider != null) {
                    defaultProviderId.value = matchedProvider.id
                    defaultModelId.value = savedModel ?: matchedProvider.defaultModelId
                        ?: matchedProvider.modelIds.firstOrNull()
                } else {
                    val firstEnabled = _configs.value.firstOrNull { it.enabled }
                    if (firstEnabled != null) {
                        defaultProviderId.value = firstEnabled.id
                        defaultModelId.value = firstEnabled.defaultModelId ?: firstEnabled.modelIds.firstOrNull()
                    }
                }
            }
        }.onFailure { logger.w("Provider", "Could not load provider configs", it) }
    }

    private fun writeAtomically(target: File, content: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(content)
        if (!tmp.renameTo(target)) {
            target.writeText(content)
            tmp.delete()
        }
    }

    private fun persistDefaults() {
        runCatching {
            val pid = defaultProviderId.value.orEmpty()
            val mid = defaultModelId.value.orEmpty()
            if (pid.isBlank() && mid.isBlank()) {
                defaultsFile.delete()
            } else {
                writeAtomically(defaultsFile, "$pid\n$mid")
            }
        }.onFailure { logger.w("Provider", "Could not save default provider", it) }
    }

    private fun persist() {
        runCatching {
            writeAtomically(file, json.encodeToString<List<ProviderConfig>>(_configs.value))
        }.onFailure { logger.w("Provider", "Could not save provider configs", it) }
    }
}
