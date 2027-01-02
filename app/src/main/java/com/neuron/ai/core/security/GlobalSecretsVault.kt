package com.neuron.ai.core.security

import android.content.Context
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.log.Logger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.net.URLEncoder
import java.util.Base64

enum class SecretOwner {
    USER,
    AI
}

@Serializable
data class SecretMetadata(
    val name: String,
    val description: String = "",
    val owner: SecretOwner = SecretOwner.USER,
    val createdAtEpochMs: Long = 0L,
    val updatedAtEpochMs: Long = 0L,
    val allowedTools: List<String> = DEFAULT_ALLOWED_TOOLS,
    val envVarName: String? = null
) {
    companion object {
        val DEFAULT_ALLOWED_TOOLS = listOf("http.request", "providers.configure", "voice.configure")
    }
}

/**
 * Hardware-backed encrypted Global Secrets Vault under Personal Intelligence.
 *
 * Security invariants:
 * - Secret values live exclusively in [SecureCredentialStore] (AES-256-GCM EncryptedSharedPreferences).
 * - Metadata stored on disk never contains values, prefixes, or lengths.
 * - AI tools can inspect ONLY names/descriptions/owners via [listForAi] and can bind secrets
 *   blindly via `{{SECRET:NAME}}` placeholders or `secretRefs` — never reading any value back.
 * - [redact] scrubs raw, trimmed, Base64, URL-encoded, JSON-escaped, and reversed forms of every
 *   stored secret from tool outputs, logs, and messages before reaching any LLM context or chat feed.
 */
class GlobalSecretsVault(
    vaultDir: File,
    private val credentials: SecureCredentialStore,
    private val dispatchers: DispatcherProvider,
    private val logger: Logger,
    private val clock: () -> Long = System::currentTimeMillis
) {
    constructor(
        context: Context,
        credentials: SecureCredentialStore,
        dispatchers: DispatcherProvider,
        logger: Logger,
        clock: () -> Long = System::currentTimeMillis
    ) : this(context.filesDir, credentials, dispatchers, logger, clock)

    private val json = Json { ignoreUnknownKeys = true }
    private val metaFile = File(vaultDir, "global_secrets_meta.json")
    private val lock = Any()

    private val _entries = MutableStateFlow<List<SecretMetadata>>(emptyList())
    val entries: StateFlow<List<SecretMetadata>> = _entries.asStateFlow()

    @Volatile
    private var redactionTargets: List<String> = emptyList()

    init {
        loadFromDiskSync()
    }

    private fun loadFromDiskSync() {
        synchronized(lock) {
            val loaded = runCatching {
                if (metaFile.exists()) {
                    val raw = metaFile.readText()
                    if (raw.isNotBlank()) json.decodeFromString<List<SecretMetadata>>(raw) else emptyList()
                } else {
                    emptyList()
                }
            }.onFailure { err ->
                logger.w("GlobalSecrets", "Failed loading secret metadata", err)
            }.getOrDefault(emptyList())
            _entries.value = loaded.sortedBy { it.name.lowercase() }
            rebuildRedactionTargetsLocked()
        }
    }

    private fun persistLocked() {
        runCatching {
            metaFile.parentFile?.mkdirs()
            val tmp = File(metaFile.parentFile, "${metaFile.name}.tmp")
            tmp.writeText(json.encodeToString(_entries.value))
            if (!tmp.renameTo(metaFile)) {
                metaFile.writeText(tmp.readText())
                tmp.delete()
            }
        }.onFailure { err ->
            logger.w("GlobalSecrets", "Failed persisting secret metadata", err)
        }
    }

    private fun rebuildRedactionTargetsLocked() {
        val targets = LinkedHashSet<String>()
        for (meta in _entries.value) {
            val raw = credentials.get(storageKey(meta.name)) ?: continue
            val rawTrim = raw.trim()
            val bytes = raw.toByteArray(Charsets.UTF_8)
            val hexLower = if (raw.length >= 6) {
                bytes.joinToString("") { b -> "%02x".format(b) }
            } else null
            val hexUpper = hexLower?.uppercase()
            val urlEnc = if (raw.length >= 6) runCatching { URLEncoder.encode(raw, "UTF-8") }.getOrNull() else null
            val variants = listOfNotNull(
                raw,
                rawTrim,
                if (raw.length >= 6) runCatching { Base64.getEncoder().encodeToString(bytes) }.getOrNull() else null,
                if (raw.length >= 6) runCatching { Base64.getEncoder().withoutPadding().encodeToString(bytes) }.getOrNull() else null,
                if (raw.length >= 6) runCatching { Base64.getUrlEncoder().encodeToString(bytes) }.getOrNull() else null,
                if (raw.length >= 6) runCatching { Base64.getUrlEncoder().withoutPadding().encodeToString(bytes) }.getOrNull() else null,
                hexLower,
                hexUpper,
                urlEnc,
                urlEnc?.replace("+", "%20"),
                if (raw.length >= 6) raw.reversed() else null,
                raw.replace("\\", "\\\\").replace("\"", "\\\""),
                raw.replace("'", "'\\''")
            )
            variants.forEach { v ->
                if (v.length >= 4) targets.add(v)
            }
        }
        redactionTargets = targets.sortedByDescending { it.length }
    }

    /** Returns safe non-secret metadata only. Never includes values. */
    fun listForAi(): List<SecretMetadata> = _entries.value

    fun exists(name: String): Boolean {
        val norm = normalizeName(name)
        return _entries.value.any { normalizeName(it.name) == norm }
    }

    fun getMetadata(name: String): SecretMetadata? {
        val norm = normalizeName(name)
        return _entries.value.firstOrNull { normalizeName(it.name) == norm }
    }

    fun isToolAllowed(name: String, toolId: String): Boolean {
        val meta = getMetadata(name) ?: return false
        val normalizedTool = normalizeToolScopeId(toolId)
        val scopes = meta.allowedTools.ifEmpty { SecretMetadata.DEFAULT_ALLOWED_TOOLS }
            .map(::normalizeToolScopeId)
        return "*" in scopes || normalizedTool in scopes
    }

    fun resolveEnvVarName(name: String): String {
        val meta = getMetadata(name)
        val custom = meta?.envVarName?.trim()?.takeIf { isValidEnvVarName(it) }
        return custom ?: "NEURON_SECRET_${normalizeName(meta?.name ?: name).replace(Regex("[^A-Z0-9_]"), "_")}"
    }

    /**
     * USER-UI ONLY: retrieves plaintext value for Settings reveal/edit modal.
     * Must NEVER be called by any AI tool, agent loop, prompt builder, or logger.
     */
    fun getValueForUserUi(name: String): String? {
        val meta = getMetadata(name) ?: return null
        return credentials.get(storageKey(meta.name))
    }

    suspend fun saveSecret(
        rawName: String,
        value: String,
        description: String = "",
        owner: SecretOwner = SecretOwner.USER,
        allowedTools: List<String>? = null,
        envVarName: String? = null
    ): Result<SecretMetadata> = withContext(dispatchers.io) {
        val cleanName = sanitizeDisplayName(rawName)
        if (cleanName.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Secret name cannot be empty."))
        }
        if (value.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Secret value cannot be empty."))
        }
        synchronized(lock) {
            val now = clock()
            val norm = normalizeName(cleanName)
            val existing = _entries.value.firstOrNull { normalizeName(it.name) == norm }
            val effectiveName = existing?.name ?: cleanName
            val normalizedScopes = allowedTools
                ?.map(::normalizeToolScopeId)
                ?.filter { it.isNotBlank() }
                ?.distinct()
                ?.ifEmpty { SecretMetadata.DEFAULT_ALLOWED_TOOLS }
            val cleanEnvVar = envVarName?.trim()?.takeIf { isValidEnvVarName(it) }
            val updatedMeta = if (existing != null) {
                existing.copy(
                    description = if (description.isNotBlank()) description.trim() else existing.description,
                    owner = if (existing.owner == SecretOwner.USER) SecretOwner.USER else owner,
                    updatedAtEpochMs = now,
                    allowedTools = normalizedScopes ?: existing.allowedTools,
                    envVarName = cleanEnvVar ?: existing.envVarName
                )
            } else {
                SecretMetadata(
                    name = effectiveName,
                    description = description.trim(),
                    owner = owner,
                    createdAtEpochMs = now,
                    updatedAtEpochMs = now,
                    allowedTools = normalizedScopes ?: SecretMetadata.DEFAULT_ALLOWED_TOOLS,
                    envVarName = cleanEnvVar
                )
            }
                    name = effectiveName,
                    description = description.trim(),
                    owner = owner,
                    createdAtEpochMs = now,
                    updatedAtEpochMs = now
                )
            }
            credentials.put(storageKey(effectiveName), value)
            _entries.value = (_entries.value.filterNot { normalizeName(it.name) == norm } + updatedMeta)
                .sortedBy { it.name.lowercase() }
            persistLocked()
            rebuildRedactionTargetsLocked()
            Result.success(updatedMeta)
        }
    }

    suspend fun deleteSecret(name: String): Boolean = withContext(dispatchers.io) {
        val norm = normalizeName(name)
        synchronized(lock) {
            val existing = _entries.value.firstOrNull { normalizeName(it.name) == norm }
                ?: return@withContext false
            credentials.remove(storageKey(existing.name))
            _entries.value = _entries.value.filterNot { normalizeName(it.name) == norm }
            persistLocked()
            rebuildRedactionTargetsLocked()
            true
        }
    }

    /** Internal runtime-only secret lookup for blind execution sinks. */
    internal fun resolveSecretValue(name: String): String? {
        val meta = getMetadata(name) ?: return null
        return credentials.get(storageKey(meta.name))
    }

    fun extractReferencedNames(text: String): List<String> {
        if (text.isBlank()) return emptyList()
        return PLACEHOLDER_REGEX.findAll(text)
            .mapNotNull { m -> getMetadata(m.groupValues[1])?.name ?: m.groupValues[1].trim() }
            .distinct()
            .toList()
    }

    fun containsPlaceholder(text: String): Boolean =
        text.isNotBlank() && PLACEHOLDER_REGEX.containsMatchIn(text)

    /** Resolves `{{SECRET:NAME}}` placeholders strictly at HTTP/runtime dispatch time. */
    fun resolvePlaceholders(input: String): String {
        if (input.isBlank() || !containsPlaceholder(input)) return input
        return PLACEHOLDER_REGEX.replace(input) { match ->
            val name = match.groupValues[1]
            val resolved = resolveSecretValue(name)
            resolved ?: match.value
        }
    }

    /** Scrubs every stored secret (and encoded variants) out of arbitrary text. */
    fun redact(text: String): String {
        if (text.isEmpty()) return text
        val targets = redactionTargets
        if (targets.isEmpty()) return text
        var out = text
        for (secret in targets) {
            if (out.contains(secret)) {
                out = out.replace(secret, REDACTED_MARKER)
            }
        }
        return out
    }

    /** Returns a credential store wrapper that resolves `{{SECRET:NAME}}` placeholders cleanly. */
    fun wrapCredentialStore(delegate: SecureCredentialStore): SecureCredentialStore =
        object : SecureCredentialStore {
            override fun put(key: String, value: String) = delegate.put(key, value)
            override fun get(key: String): String? =
                delegate.get(key)?.let { resolvePlaceholders(it) }
            override fun remove(key: String) = delegate.remove(key)
            override fun clear() = delegate.clear()
        }

    companion object {
        const val REDACTED_MARKER = "[REDACTED:SECRET]"
        val PLACEHOLDER_REGEX = Regex("""\{\{SECRET:([A-Za-z0-9_.\-]+)\}\}""", RegexOption.IGNORE_CASE)
        val DEFAULT_ALLOWED_TOOLS = SecretMetadata.DEFAULT_ALLOWED_TOOLS
        val ALL_SCOPE_OPTIONS = listOf(
            "http.request",
            "providers.configure",
            "voice.configure",
            "terminal.run",
            "python.run"
        )
        private val ENV_NAME_REGEX = Regex("""^[A-Za-z_][A-Za-z0-9_]{1,63}$""")

        fun isValidEnvVarName(raw: String): Boolean = ENV_NAME_REGEX.matches(raw.trim())

        fun normalizeToolScopeId(raw: String): String = when (raw.trim().lowercase()) {
            "terminal_run", "terminal.run" -> "terminal.run"
            "python_run", "python.run" -> "python.run"
            "http_request", "http.request" -> "http.request"
            "providers_configure", "providers.configure" -> "providers.configure"
            "voice_configure", "voice.configure" -> "voice.configure"
            else -> raw.trim().lowercase()
        }

        fun sanitizeDisplayName(raw: String): String =
            raw.trim()
                .replace(Regex("""\s+"""), "_")
                .replace(Regex("""[^A-Za-z0-9_.\-]"""), "_")
                .trim('_')
                .take(48)

        fun normalizeName(raw: String): String = sanitizeDisplayName(raw).uppercase()

        fun formatPlaceholder(name: String): String = "{{SECRET:${sanitizeDisplayName(name)}}}"

        private fun storageKey(canonicalName: String): String = "gsec_val:${normalizeName(canonicalName)}"
    }
}
