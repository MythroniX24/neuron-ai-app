package com.neuron.ai.ui.providers

import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.provider.Model
import com.neuron.ai.core.provider.ProviderConfig
import com.neuron.ai.data.provider.AntigravityAuth
import com.neuron.ai.data.provider.AntigravityOAuthAppConfig
import com.neuron.ai.data.provider.AntigravityTokenBundle
import com.neuron.ai.data.provider.ProviderException
import com.neuron.ai.data.provider.ProviderPresets
import com.neuron.ai.data.provider.ProviderRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** State of the provider editor form. */
data class ProviderFormState(
    val presetId: String? = null,
    val kind: ProviderConfig.Kind = ProviderConfig.Kind.OPENAI_COMPATIBLE,
    val name: String = "",
    val baseUrl: String = "",
    val apiKey: String = "",
    val fallbackApiKeys: List<String> = emptyList(),
    val newFallbackKeyInput: String = "",
    val modelIdsText: String = "",
    val headersText: String = "",
    val visionEnabled: Boolean = true,
    val toolsEnabled: Boolean = true,
    val isTesting: Boolean = false,
    val testResult: TestResult? = null,
    val testMessage: String? = null,
    val isSaving: Boolean = false,
    val saved: Boolean = false,
    // ---- Model loading (/models / fetchAvailableModels) -----------------------
    val isLoadingModels: Boolean = false,
    val discoveredModels: List<String> = emptyList(),
    val selectedModels: Set<String> = emptySet(),
    val modelsError: String? = null,
    // ---- Google Antigravity OAuth sign-in & import ----------------------------
    val isAntigravitySigningIn: Boolean = false,
    val antigravityStatus: String? = null,
    val antigravityError: String? = null,
    val antigravityEmail: String? = null,
    val antigravityProjectId: String? = null,
    val antigravityBundleJson: String? = null,
    val antigravityAccounts: List<AntigravityTokenBundle> = emptyList(),
    val antigravityAddAsFallback: Boolean = false,
    val pendingAuthUrl: String? = null,
    val pendingVerifier: String? = null,
    val pendingState: String? = null,
    val pendingAppConfig: AntigravityOAuthAppConfig? = null,
    val manualCallbackInput: String = "",
    val customClientId: String = "",
    val customClientSecret: String = ""
) {
    enum class TestResult { SUCCESS, FAILURE }
}

@Stable
class ProvidersViewModel(
    private val providers: ProviderRepository,
    private val dispatchers: DispatcherProvider
) : ViewModel() {

    val configs: StateFlow<List<ProviderConfig>> = providers.configs

    private var authCallbackJob: Job? = null
    private var loadCredentialsJob: Job? = null

    // ---- List actions -----------------------------------------------------------

    fun delete(providerId: String) {
        viewModelScope.launch(dispatchers.io) { providers.delete(providerId) }
    }

    fun setEnabled(providerId: String, enabled: Boolean) {
        viewModelScope.launch(dispatchers.io) { providers.setEnabled(providerId, enabled) }
    }

    // ---- Editor -------------------------------------------------------------------

    private val _form = MutableStateFlow(ProviderFormState())
    val form: StateFlow<ProviderFormState> = _form.asStateFlow()

    /** Provider currently being edited, if any. */
    private var editingId: String? = null
    private var loadedRouteKey: String? = null

    /** Fills the form from a preset (new provider) or stored config (edit). */
    fun applyPreset(presetId: String) {
        val preset = ProviderPresets.byId(presetId) ?: return
        authCallbackJob?.cancel()
        loadCredentialsJob?.cancel()
        editingId = null
        loadedRouteKey = "preset:$presetId"
        val isAntigravity = presetId == "antigravity"
        _form.value = ProviderFormState(
            presetId = presetId,
            kind = if (isAntigravity) ProviderConfig.Kind.ANTIGRAVITY else ProviderConfig.Kind.OPENAI_COMPATIBLE,
            name = if (presetId == "custom") "" else preset.displayName.substringBefore(" ("),
            baseUrl = preset.baseUrl,
            modelIdsText = preset.defaultModels.joinToString(", ")
        )
    }

    /** Fills the form when editing an existing provider. Idempotent across recreation. */
    fun loadForEdit(providerId: String?, presetId: String? = null) {
        val routeKey = "edit:${providerId.orEmpty()}:${presetId.orEmpty()}"
        if (loadedRouteKey == routeKey) return
        loadedRouteKey = routeKey

        if (providerId == null && presetId != null) {
            applyPreset(presetId)
            return
        }

        editingId = providerId
        if (providerId == null) {
            if (_form.value.presetId == null && _form.value.name.isBlank()) {
                _form.value = ProviderFormState(presetId = "custom")
            }
            return
        }
        loadCredentialsJob?.cancel()
        fun formForConfig(config: ProviderConfig) = ProviderFormState(
            presetId = if (config.kind == ProviderConfig.Kind.ANTIGRAVITY) "antigravity" else null,
            kind = config.kind,
            name = config.displayName,
            baseUrl = config.baseUrl,
            modelIdsText = "",
            selectedModels = config.modelIds.toSet(),
            discoveredModels = config.modelIds,
            headersText = config.customHeaders.entries
                .joinToString("\n") { "${it.key}: ${it.value}" },
            visionEnabled = config.visionEnabled,
            toolsEnabled = config.toolsEnabled
        )

        val immediateConfig = providers.config(providerId)
        if (immediateConfig != null) {
            _form.value = formForConfig(immediateConfig)
        }

        loadCredentialsJob = viewModelScope.launch(dispatchers.io) {
            if (immediateConfig == null) {
                providers.ensureLoaded()
            }
            val config = immediateConfig ?: providers.config(providerId) ?: return@launch
            if (immediateConfig == null && editingId == providerId) {
                _form.value = formForConfig(config)
            }
            // Keep EncryptedSharedPreferences / JSON decoding off the main thread.
            val accounts = if (config.kind == ProviderConfig.Kind.ANTIGRAVITY) {
                providers.antigravityAccounts(config.credentialKey)
            } else emptyList()
            val fallbacks = if (config.kind == ProviderConfig.Kind.OPENAI_COMPATIBLE) {
                providers.fallbackApiKeys(config.credentialKey)
            } else emptyList()
            if (editingId == providerId) {
                val primaryAccount = accounts.firstOrNull()
                _form.value = _form.value.copy(
                    fallbackApiKeys = fallbacks,
                    antigravityEmail = primaryAccount?.email,
                    antigravityProjectId = primaryAccount?.projectId,
                    antigravityAccounts = accounts
                )
            }
        }
    }

    fun updateForm(transform: (ProviderFormState) -> ProviderFormState) {
        _form.value = transform(_form.value)
    }

    fun toggleModel(modelId: String) {
        val state = _form.value
        val wasSelected = modelId in state.selectedModels
        val next = if (wasSelected) {
            state.selectedModels - modelId
        } else {
            state.selectedModels + modelId
        }
        val nextText = if (wasSelected && state.modelIdsText.isNotBlank()) {
            state.modelIdsText.split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() && it != modelId }
                .joinToString(", ")
        } else state.modelIdsText
        _form.value = state.copy(selectedModels = next, modelIdsText = nextText)
    }

    /**
     * Starts Google Antigravity PKCE sign-in, launches the system browser via [onLaunchBrowser],
     * and waits on `127.0.0.1:51121/oauth-callback` (while allowing manual redirect URL fallback).
     */
    fun addFallbackApiKey() {
        val state = _form.value
        val candidate = state.newFallbackKeyInput.trim()
        if (candidate.isBlank()) return
        val updated = (state.fallbackApiKeys + candidate).distinct()
        _form.value = state.copy(fallbackApiKeys = updated, newFallbackKeyInput = "")
    }

    fun removeFallbackApiKey(index: Int) {
        val state = _form.value
        if (index !in state.fallbackApiKeys.indices) return
        val updated = state.fallbackApiKeys.toMutableList().apply { removeAt(index) }
        _form.value = state.copy(fallbackApiKeys = updated)
    }

    fun removeAntigravityAccount(index: Int) {
        val state = _form.value
        if (index !in state.antigravityAccounts.indices) return
        val updated = state.antigravityAccounts.toMutableList().apply { removeAt(index) }
        val primary = updated.firstOrNull()
        _form.value = state.copy(
            antigravityAccounts = updated,
            antigravityEmail = primary?.email,
            antigravityProjectId = primary?.projectId,
            antigravityBundleJson = primary?.let { providers.antigravityAuth.encodeBundle(it) }
        )
    }

    fun promoteAntigravityAccount(index: Int) {
        val state = _form.value
        if (index <= 0 || index !in state.antigravityAccounts.indices) return
        val updated = state.antigravityAccounts.toMutableList()
        val chosen = updated.removeAt(index)
        updated.add(0, chosen)
        _form.value = state.copy(
            antigravityAccounts = updated,
            antigravityEmail = chosen.email,
            antigravityProjectId = chosen.projectId,
            antigravityBundleJson = providers.antigravityAuth.encodeBundle(chosen)
        )
    }

    fun startAntigravitySignIn(
        asFallbackAccount: Boolean = false,
        onLaunchBrowser: (String) -> Unit
    ) {
        authCallbackJob?.cancel()
        val stateSnapshot = _form.value
        _form.value = stateSnapshot.copy(
            kind = ProviderConfig.Kind.ANTIGRAVITY,
            isAntigravitySigningIn = true,
            antigravityAddAsFallback = asFallbackAccount,
            antigravityStatus = if (asFallbackAccount) "Preparing fallback Google account OAuth…" else "Preparing Google OAuth session…",
            antigravityError = null,
            manualCallbackInput = ""
        )

        authCallbackJob = viewModelScope.launch(dispatchers.io) {
            val appConfig = try {
                providers.antigravityAuth.resolveAppConfig(
                    overrideClientId = stateSnapshot.customClientId,
                    overrideClientSecret = stateSnapshot.customClientSecret
                )
            } catch (t: Throwable) {
                val msg = (t as? ProviderException)?.error?.message ?: t.message ?: "OAuth setup failed."
                _form.value = _form.value.copy(
                    isAntigravitySigningIn = false,
                    antigravityStatus = null,
                    antigravityError = msg
                )
                return@launch
            }

            val session = providers.antigravityAuth.createAuthorizationSession(
                appConfig = appConfig,
                projectIdHint = stateSnapshot.antigravityProjectId.orEmpty()
            )
            _form.value = _form.value.copy(
                antigravityStatus = "Waiting for Google sign-in in browser…",
                pendingAuthUrl = session.authUrl,
                pendingVerifier = session.verifier,
                pendingState = session.state,
                pendingAppConfig = session.appConfig
            )
            withContext(dispatchers.main) {
                onLaunchBrowser(session.authUrl)
            }

            val callback = providers.antigravityAuth.awaitLocalhostCallback(expectedState = session.state)
            callback.fold(
                onSuccess = { (code, _) ->
                    finishAntigravityExchange(code, session.verifier, session.appConfig)
                },
                onFailure = { err ->
                    _form.value = _form.value.copy(
                        isAntigravitySigningIn = false,
                        antigravityStatus = null,
                        antigravityError = err.message ?: "Google sign-in did not complete."
                    )
                }
            )
        }
    }

    fun cancelAntigravitySignIn() {
        authCallbackJob?.cancel()
        _form.value = _form.value.copy(
            isAntigravitySigningIn = false,
            antigravityStatus = null
        )
    }

    fun submitManualAntigravityCallback() {
        val state = _form.value
        val verifier = state.pendingVerifier
        if (verifier.isNullOrBlank()) {
            _form.value = state.copy(antigravityError = "Tap Sign in with Google first to start an OAuth session.")
            return
        }
        val parsed = AntigravityAuth.parseCallbackInput(state.manualCallbackInput)
        if (parsed == null) {
            _form.value = state.copy(antigravityError = "Paste the full redirect URL (or authorization code).")
            return
        }
        val (code, returnedState) = parsed
        if (!state.pendingState.isNullOrBlank() && !returnedState.isNullOrBlank() && returnedState != state.pendingState) {
            _form.value = state.copy(antigravityError = "OAuth state mismatch. Retry sign-in.")
            return
        }
        authCallbackJob?.cancel()
        _form.value = state.copy(
            isAntigravitySigningIn = true,
            antigravityStatus = "Exchanging Google authorization code…",
            antigravityError = null
        )
        viewModelScope.launch(dispatchers.io) {
            val appConfig = state.pendingAppConfig ?: providers.antigravityAuth.resolveAppConfig(
                overrideClientId = state.customClientId,
                overrideClientSecret = state.customClientSecret
            )
            finishAntigravityExchange(code, verifier, appConfig)
        }
    }

    private suspend fun finishAntigravityExchange(
        code: String,
        verifier: String,
        appConfig: AntigravityOAuthAppConfig
    ) {
        try {
            _form.value = _form.value.copy(
                antigravityStatus = "Signing in & discovering Antigravity project…"
            )
            val bundle = providers.antigravityAuth.exchangeCodeForBundle(code, verifier, appConfig)
            _form.value = _form.value.copy(
                antigravityStatus = "Importing available Antigravity models…"
            )
            val models = runCatching {
                providers.antigravityAuth.fetchAvailableModels(bundle.accessToken, bundle.projectId)
            }.getOrDefault(emptyList())

            val prevAccounts = _form.value.antigravityAccounts
            val updatedAccounts = if (_form.value.antigravityAddAsFallback && prevAccounts.isNotEmpty()) {
                val emailKey = bundle.email?.lowercase()?.trim()
                val withoutDup = prevAccounts.filterNot {
                    (emailKey != null && it.email?.lowercase()?.trim() == emailKey) ||
                        it.refreshToken == bundle.refreshToken
                }
                withoutDup + bundle
            } else {
                // Keep fallback accounts (tail) intact while updating primary (index 0)
                val tail = prevAccounts.drop(1).filterNot {
                    (bundle.email != null && it.email.equals(bundle.email, ignoreCase = true)) ||
                        it.refreshToken == bundle.refreshToken
                }
                listOf(bundle) + tail
            }
            val primaryAccount = updatedAccounts.first()
            val encodedBundle = providers.antigravityAuth.encodeBundle(primaryAccount)
            val modelIds = models.map { it.id }.distinct()
            val prevSelected = _form.value.selectedModels
            val nextSelected = if (prevSelected.isNotEmpty() && modelIds.isNotEmpty()) {
                (prevSelected intersect modelIds.toSet()).ifEmpty { modelIds.toSet() }
            } else {
                modelIds.toSet()
            }

            _form.value = _form.value.copy(
                kind = ProviderConfig.Kind.ANTIGRAVITY,
                name = _form.value.name.ifBlank {
                    primaryAccount.email?.let { "Antigravity ($it)" } ?: "Google Antigravity"
                },
                baseUrl = _form.value.baseUrl.ifBlank { AntigravityAuth.ANTIGRAVITY_ENDPOINT },
                isAntigravitySigningIn = false,
                antigravityAddAsFallback = false,
                antigravityBundleJson = encodedBundle,
                antigravityAccounts = updatedAccounts,
                antigravityEmail = primaryAccount.email,
                antigravityProjectId = primaryAccount.projectId,
                antigravityStatus = if (_form.value.antigravityAddAsFallback) {
                    "Added fallback account${bundle.email?.let { " ($it)" }.orEmpty()} — total ${updatedAccounts.size} accounts."
                } else if (modelIds.isNotEmpty()) {
                    "Signed in! Imported ${modelIds.size} Antigravity models."
                } else {
                    "Signed in to Antigravity (tap Fetch Models or enter IDs)."
                },
                antigravityError = null,
                pendingAuthUrl = null,
                pendingVerifier = null,
                pendingState = null,
                manualCallbackInput = "",
                discoveredModels = modelIds,
                selectedModels = nextSelected,
                modelsError = null
            )
        } catch (t: Throwable) {
            val msg = (t as? ProviderException)?.error?.message ?: t.message ?: "Antigravity sign-in failed."
            _form.value = _form.value.copy(
                isAntigravitySigningIn = false,
                antigravityStatus = null,
                antigravityError = msg
            )
        }
    }

    /**
     * Live /models (or Antigravity `fetchAvailableModels`) lookup using the current form credential.
     */
    fun loadModels() {
        val state = _form.value
        if (state.isLoadingModels) return
        if (state.kind == ProviderConfig.Kind.OPENAI_COMPATIBLE && state.baseUrl.isBlank()) return
        _form.value = state.copy(isLoadingModels = true, modelsError = null)

        viewModelScope.launch(dispatchers.io) {
            val probeConfig = buildConfig(state, existingId = editingId)
            val overrideSecret = if (state.kind == ProviderConfig.Kind.ANTIGRAVITY) {
                state.antigravityBundleJson?.ifBlank { null }
            } else {
                state.apiKey.ifBlank { null }
            }
            val result = providers.testConnection(
                probeConfig.copy(modelIds = emptyList()),
                overrideSecret
            )
            val found = result.getOrDefault(emptyList()).map { it.id }.distinct()
            val curSelected = _form.value.selectedModels
            _form.value = _form.value.copy(
                isLoadingModels = false,
                discoveredModels = found,
                selectedModels = if (curSelected.isEmpty()) found.toSet() else curSelected,
                modelsError = result.exceptionOrNull()?.let { error ->
                    (error as? ProviderException)?.error?.message
                        ?: error.message
                        ?: "Could not load models."
                }
            )
        }
    }

    /** Tests the connection using the current form values. */
    fun testConnection() {
        val state = _form.value
        if (state.isTesting) return
        _form.value = state.copy(isTesting = true, testResult = null, testMessage = null)

        viewModelScope.launch(dispatchers.io) {
            val config = buildConfig(state, existingId = editingId)
            val secretOverride = if (state.kind == ProviderConfig.Kind.ANTIGRAVITY) {
                state.antigravityBundleJson?.ifBlank { null }
            } else {
                state.apiKey.ifBlank { null }
            }
            val result = providers.testConnection(config, secretOverride)
            _form.value = _form.value.copy(
                isTesting = false,
                testResult = if (result.isSuccess) {
                    ProviderFormState.TestResult.SUCCESS
                } else {
                    ProviderFormState.TestResult.FAILURE
                },
                testMessage = result.exceptionOrNull()?.let { error ->
                    (error as? ProviderException)?.error?.message
                        ?: error.message
                        ?: "Connection failed."
                }
            )
        }
    }

    fun save(existingId: String?) {
        val state = _form.value
        if (state.isSaving) return
        _form.value = state.copy(isSaving = true)

        viewModelScope.launch(dispatchers.io) {
            val targetId = existingId ?: editingId
            val config = buildConfig(state, targetId)
            val secret = if (state.kind == ProviderConfig.Kind.ANTIGRAVITY) {
                state.antigravityBundleJson?.ifBlank { null }
            } else {
                state.apiKey.ifBlank { null }
            }
            // Blank secret on edit means "keep the stored credential".
            providers.save(
                config = config,
                apiKey = secret,
                fallbackKeys = if (state.kind == ProviderConfig.Kind.OPENAI_COMPATIBLE) state.fallbackApiKeys else null,
                antigravityAccounts = if (state.kind == ProviderConfig.Kind.ANTIGRAVITY && state.antigravityAccounts.isNotEmpty()) state.antigravityAccounts else null
            )

            // First configured provider becomes the app default; if editing the active default
            // provider and its default model was deselected, advance defaultModelId cleanly.
            if (providers.defaultProviderId.value == null) {
                val modelId = config.defaultModelId
                    ?: config.modelIds.firstOrNull()
                providers.setDefaultModel(config.id, modelId)
            } else if (providers.defaultProviderId.value == config.id &&
                providers.defaultModelId.value != null &&
                providers.defaultModelId.value !in config.modelIds
            ) {
                providers.setDefaultModel(config.id, config.defaultModelId ?: config.modelIds.firstOrNull())
            }

            _form.value = _form.value.copy(isSaving = false, saved = true)
        }
    }

    private fun parseHeaders(headersText: String): Map<String, String> =
        headersText.lines().mapNotNull { line ->
            val idx = line.indexOf(':')
            if (idx <= 0) null else line.substring(0, idx).trim() to line.substring(idx + 1).trim()
        }.toMap()

    private fun buildConfig(state: ProviderFormState, existingId: String?): ProviderConfig {
        val deselectedDiscovered = state.discoveredModels.toSet() - state.selectedModels
        val manualModels = state.modelIdsText.split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() && it !in deselectedDiscovered }
        val mergedModels = if (state.discoveredModels.isNotEmpty() || state.selectedModels.isNotEmpty()) {
            (state.selectedModels.toList() + manualModels).distinct()
        } else {
            manualModels
        }
        val prevConfig = existingId?.let { providers.config(it) }
        val preservedDefault = prevConfig?.defaultModelId?.takeIf { it in mergedModels }
            ?: mergedModels.firstOrNull()
        val effectiveUrl = when (state.kind) {
            ProviderConfig.Kind.ANTIGRAVITY ->
                state.baseUrl.trim().ifBlank { AntigravityAuth.ANTIGRAVITY_ENDPOINT }
            ProviderConfig.Kind.OPENAI_COMPATIBLE -> state.baseUrl.trim()
        }

        return ProviderConfig(
            id = existingId ?: providers.newConfigId(),
            kind = state.kind,
            displayName = state.name.ifBlank {
                if (state.kind == ProviderConfig.Kind.ANTIGRAVITY) "Google Antigravity" else "Provider"
            },
            baseUrl = effectiveUrl,
            credentialKey = prevConfig?.credentialKey ?: providers.newCredentialKey(),
            defaultModelId = preservedDefault,
            modelIds = mergedModels,
            customHeaders = parseHeaders(state.headersText),
            visionEnabled = state.visionEnabled,
            toolsEnabled = state.toolsEnabled,
            enabled = prevConfig?.enabled ?: true
        )
    }

    override fun onCleared() {
        authCallbackJob?.cancel()
        super.onCleared()
    }
}
