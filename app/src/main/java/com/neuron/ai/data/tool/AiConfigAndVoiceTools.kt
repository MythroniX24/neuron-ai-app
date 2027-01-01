package com.neuron.ai.data.tool

import com.neuron.ai.core.agent.RiskLevel
import com.neuron.ai.core.agent.Tool
import com.neuron.ai.core.agent.ToolResult
import com.neuron.ai.core.permissions.Capability
import com.neuron.ai.core.permissions.PermissionManager
import com.neuron.ai.core.provider.ProviderConfig
import com.neuron.ai.core.security.GlobalSecretsVault
import com.neuron.ai.core.voice.CloudSttConfig
import com.neuron.ai.core.voice.CloudTtsConfig
import com.neuron.ai.core.voice.SttEngineType
import com.neuron.ai.core.voice.TtsEngineType
import com.neuron.ai.core.voice.VoiceModelCategory
import com.neuron.ai.core.voice.VoiceModelDefinition
import com.neuron.ai.core.voice.VoiceModelStatus
import com.neuron.ai.core.voice.VoiceSettingsRepository
import com.neuron.ai.data.intelligence.ModelDiscoveryService
import com.neuron.ai.data.provider.OmniRouteManager
import com.neuron.ai.data.provider.ProviderPresets
import com.neuron.ai.data.provider.ProviderRepository
import com.neuron.ai.data.voice.VoiceModelManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * AI-accessible management tools for:
 * - AI Providers (`providers.list`, `providers.configure`, `providers.toggle`)
 * - OmniRoute local gateway (`omniroute.status`, `omniroute.manage`)
 * - Voice & Speech configuration + local Sherpa-ONNX model downloads (`voice.status`, `voice.configure`, `voice.download_model`)
 *
 * All credential reads are replaced strictly with boolean `hasApiKey` flags so sensitive API keys
 * never re-enter the LLM context; keys may be written directly or bound blindly via `{{SECRET:NAME}}`.
 */
object AiConfigAndVoiceTools {

    private val json = Json { ignoreUnknownKeys = true }

    private fun parseObj(argumentsJson: String): JsonObject? =
        runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()

    private fun JsonObject.str(vararg keys: String): String? =
        keys.firstNotNullOfOrNull { k -> (this[k] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() } }

    private fun JsonObject.boolVal(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.booleanOrNull

    private fun JsonObject.strList(key: String): List<String>? =
        (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotBlank() } }

    fun all(
        providerRepository: ProviderRepository,
        modelDiscoveryService: ModelDiscoveryService?,
        omniRouteManager: OmniRouteManager,
        voiceSettingsRepository: VoiceSettingsRepository,
        voiceModelManager: VoiceModelManager,
        secretsVault: GlobalSecretsVault,
        permissions: PermissionManager
    ): List<Tool> = listOf(
        ListProviders(providerRepository),
        ConfigureProvider(providerRepository, modelDiscoveryService, secretsVault, permissions),
        ToggleProvider(providerRepository),
        OmniRouteStatusTool(omniRouteManager),
        OmniRouteManageTool(omniRouteManager, permissions),
        VoiceStatusTool(voiceSettingsRepository, voiceModelManager),
        VoiceConfigureTool(voiceSettingsRepository, secretsVault, permissions),
        VoiceDownloadModelTool(voiceModelManager, voiceSettingsRepository, permissions)
    )

    // ---- AI Providers -------------------------------------------------------------------------

    class ListProviders(private val repo: ProviderRepository) : Tool {
        override val id = "providers.list"
        override val title = "Checking AI providers"
        override val description =
            "Lists configured AI providers (enabled state, URLs, models, hasApiKey flag — API keys hidden) plus built-in preset IDs (openai, anthropic, gemini, groq, openrouter, deepseek, mistral, omniroute, ollama, etc.)."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val timeoutMs = 10_000L
        override val parametersSchemaJson = """{"type":"object","properties":{"includePresets":{"type":"boolean","description":"Include preset catalog IDs (default true)"}}}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            repo.ensureLoaded()
            val includePresets = parseObj(argumentsJson)?.boolVal("includePresets") ?: true
            val configs = repo.configs.value
            val out = buildJsonObject {
                put("defaultProviderId", repo.defaultProviderId.value ?: "")
                put("defaultModelId", repo.defaultModelId.value ?: "")
                put("configured", buildJsonArray {
                    configs.forEach { cfg ->
                        add(buildJsonObject {
                            put("id", cfg.id)
                            put("displayName", cfg.displayName)
                            put("kind", cfg.kind.name)
                            put("baseUrl", cfg.baseUrl)
                            put("enabled", cfg.enabled)
                            put("defaultModelId", cfg.defaultModelId ?: "")
                            put("modelsCount", cfg.modelIds.size)
                            put("modelsSample", cfg.modelIds.take(15).joinToString(", "))
                            put("hasApiKey", repo.hasCredentialConfigured(cfg.credentialKey))
                        })
                    }
                })
                if (includePresets) {
                    put("presets", buildJsonArray {
                        ProviderPresets.ALL.forEach { p ->
                            add(buildJsonObject {
                                put("presetId", p.id)
                                put("displayName", p.displayName)
                                put("baseUrl", p.baseUrl)
                                put("requiresApiKey", p.requiresApiKey)
                            })
                        }
                    })
                }
            }
            return ToolResult.Success(out.toString())
        }
    }

    class ConfigureProvider(
        private val repo: ProviderRepository,
        private val discovery: ModelDiscoveryService?,
        private val vault: GlobalSecretsVault,
        private val permissions: PermissionManager
    ) : Tool {
        override val id = "providers.configure"
        override val title = "Configuring AI provider"
        override val description =
            "Adds a new AI provider (from presetId or custom baseUrl/displayName) or updates an existing provider's models, baseUrl, enabled flag, or API key. Supports blind {{SECRET:NAME}} references without exposing stored keys."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.ELEVATED
        override val timeoutMs = 20_000L
        override val parametersSchemaJson = """
        {
          "type": "object",
          "properties": {
            "providerId": { "type": "string", "description": "Existing provider ID to update (omit to create new or match by presetId)" },
            "presetId": { "type": "string", "description": "Optional preset ID from providers.list (e.g. 'openai', 'openrouter', 'groq', 'gemini', 'ollama')" },
            "displayName": { "type": "string" },
            "baseUrl": { "type": "string" },
            "apiKey": { "type": "string", "description": "Optional API key OR blind Global Secret placeholder {{SECRET:NAME}} (write-only)" },
            "modelIds": { "type": "array", "items": { "type": "string" } },
            "defaultModelId": { "type": "string" },
            "enabled": { "type": "boolean" },
            "setAsDefault": { "type": "boolean" }
          }
        }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            repo.ensureLoaded()
            val obj = parseObj(argumentsJson) ?: return ToolResult.Failure("Invalid JSON arguments.")
            val providerId = obj.str("providerId")
            val presetId = obj.str("presetId")
            val preset = presetId?.let { pid -> ProviderPresets.ALL.firstOrNull { it.id.equals(pid, true) } }
            val existing = providerId?.let { repo.config(it) }
                ?: preset?.let { p ->
                    repo.configs.value.firstOrNull {
                        it.baseUrl.trimEnd('/').equals(p.baseUrl.trimEnd('/'), ignoreCase = true) ||
                            it.displayName.equals(p.displayName, ignoreCase = true)
                    }
                }

            val apiKey = (obj["apiKey"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            if (apiKey != null && vault.containsPlaceholder(apiKey)) {
                val missing = vault.extractReferencedNames(apiKey).filterNot { vault.exists(it) }
                if (missing.isNotEmpty()) {
                    return ToolResult.Failure("Unknown global secret(s): ${missing.joinToString()}.")
                }
            }

            val actionDesc = if (existing != null) "update provider '${existing.displayName}'" else "add AI provider '${obj.str("displayName") ?: preset?.displayName ?: "Custom"}'"
            val allowed = permissions.request(
                capability = Capability.SECRETS,
                reason = "AI requested to $actionDesc in app settings.",
                requestedBy = title,
                riskLevel = RiskLevel.ELEVATED
            )
            if (!allowed) return ToolResult.Denied("User declined provider configuration.")

            val models = obj.strList("modelIds")
                ?: existing?.modelIds
                ?: preset?.defaultModels
                ?: emptyList()
            val targetName = obj.str("displayName") ?: existing?.displayName ?: preset?.displayName
                ?: return ToolResult.Failure("Provide 'displayName' or 'presetId' when creating a new provider.")
            val targetUrl = obj.str("baseUrl") ?: existing?.baseUrl ?: preset?.baseUrl
                ?: return ToolResult.Failure("Provide 'baseUrl' or 'presetId' when creating a new provider.")
            val targetDefaultModel = obj.str("defaultModelId") ?: existing?.defaultModelId ?: models.firstOrNull()
            val targetEnabled = obj.boolVal("enabled") ?: existing?.enabled ?: true

            val cfg = if (existing != null) {
                existing.copy(
                    displayName = targetName,
                    baseUrl = targetUrl,
                    modelIds = models,
                    defaultModelId = targetDefaultModel,
                    enabled = targetEnabled
                )
            } else {
                ProviderConfig(
                    id = if (preset?.id == OmniRouteManager.OMNIROUTE_PROVIDER_ID) OmniRouteManager.OMNIROUTE_PROVIDER_ID else repo.newConfigId(),
                    kind = if (preset?.id == "antigravity") ProviderConfig.Kind.ANTIGRAVITY else ProviderConfig.Kind.OPENAI_COMPATIBLE,
                    displayName = targetName,
                    baseUrl = targetUrl,
                    credentialKey = repo.newCredentialKey(),
                    defaultModelId = targetDefaultModel,
                    modelIds = models,
                    enabled = targetEnabled
                )
            }
            val saved = repo.save(cfg, apiKey = apiKey)
            if (obj.boolVal("setAsDefault") == true && saved.enabled) {
                repo.setDefaultModel(saved.id, saved.defaultModelId ?: saved.modelIds.firstOrNull())
            }
            runCatching { discovery?.syncAllCatalogs(includeRemoteProbe = false) }
            return ToolResult.Success(
                "Saved provider '${saved.displayName}' (id=${saved.id}, enabled=${saved.enabled}, models=${saved.modelIds.size}, apiKeyUpdated=${apiKey != null}; stored key remains hidden)."
            )
        }
    }

    class ToggleProvider(private val repo: ProviderRepository) : Tool {
        override val id = "providers.toggle"
        override val title = "Updating AI provider"
        override val description = "Enables or disables an AI provider by ID or name, or sets it as default."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val timeoutMs = 10_000L
        override val parametersSchemaJson = """
        {
          "type": "object",
          "properties": {
            "providerId": { "type": "string" },
            "name": { "type": "string", "description": "Optional provider displayName match if providerId is unknown" },
            "enabled": { "type": "boolean" },
            "defaultModelId": { "type": "string", "description": "Optional model ID to make active default on this provider" }
          }
        }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            repo.ensureLoaded()
            val obj = parseObj(argumentsJson) ?: return ToolResult.Failure("Invalid JSON arguments.")
            val pid = obj.str("providerId")
            val name = obj.str("name")
            val target = pid?.let { repo.config(it) }
                ?: name?.let { n -> repo.configs.value.firstOrNull { it.displayName.contains(n, ignoreCase = true) } }
                ?: return ToolResult.Failure("Provider not found. Call providers.list first.")

            val en = obj.boolVal("enabled")
            if (en != null) repo.setEnabled(target.id, en)
            val defModel = obj.str("defaultModelId")
            if (defModel != null) repo.setDefaultModel(target.id, defModel)
            val now = repo.config(target.id) ?: target
            return ToolResult.Success("Provider '${now.displayName}' updated: enabled=${now.enabled}, defaultModel=${now.defaultModelId ?: "none"}.")
        }
    }

    // ---- OmniRoute Gateway ---------------------------------------------------------------------

    class OmniRouteStatusTool(private val omni: OmniRouteManager) : Tool {
        override val id = "omniroute.status"
        override val title = "Checking OmniRoute"
        override val description =
            "Checks local OmniRoute AI gateway installation, running state, port, discovered/imported models, and recent status/error."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val timeoutMs = 12_000L
        override val parametersSchemaJson = """{"type":"object","properties":{}}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            val st = omni.refreshStatus()
            val payload = buildJsonObject {
                put("installed", st.installed)
                put("running", st.running)
                put("busy", st.busy)
                put("port", st.port)
                put("baseUrl", st.baseUrl)
                put("dashboardUrl", st.dashboardUrl)
                put("importedModels", st.importedModels.joinToString(", "))
                put("discoveredModels", st.discoveredModels.joinToString(", "))
                st.statusMessage?.let { put("statusMessage", it) }
                st.lastError?.let { put("lastError", it) }
            }
            return ToolResult.Success(payload.toString())
        }
    }

    class OmniRouteManageTool(
        private val omni: OmniRouteManager,
        private val permissions: PermissionManager
    ) : Tool {
        override val id = "omniroute.manage"
        override val title = "Managing OmniRoute"
        override val description =
            "Downloads/installs OmniRoute into the app's Termux runtime, starts or stops the local OmniRoute server, fetches /v1/models, imports selected models, or updates port/auto-start."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.ELEVATED
        override val timeoutMs = 300_000L
        override val parametersSchemaJson = """
        {
          "type": "object",
          "properties": {
            "action": { "type": "string", "enum": ["install", "start", "stop", "fetch_models", "select_models", "configure"] },
            "cleanReset": { "type": "boolean", "description": "Optional reset before install" },
            "port": { "type": "integer", "description": "Port number (default 20128)" },
            "autoStart": { "type": "boolean" },
            "models": { "type": "array", "items": { "type": "string" }, "description": "Model IDs for select_models action" }
          },
          "required": ["action"]
        }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = parseObj(argumentsJson) ?: return ToolResult.Failure("Invalid JSON arguments.")
            val action = obj.str("action")?.lowercase() ?: return ToolResult.Failure("Missing required 'action'.")

            if (action == "install" || action == "start") {
                val ok = permissions.request(
                    capability = Capability.EXECUTE,
                    reason = "Allow AI to $action OmniRoute gateway?",
                    requestedBy = title,
                    riskLevel = RiskLevel.ELEVATED
                )
                if (!ok) return ToolResult.Denied("Permission denied for OmniRoute action '$action'.")
            }

            return when (action) {
                "install" -> {
                    val clean = obj.boolVal("cleanReset") ?: false
                    omni.installOmniRoute(cleanReset = clean)
                    val finished = withTimeoutOrNull(270_000L) {
                        while (omni.status.value.busy) {
                            delay(500L)
                        }
                        true
                    } ?: false
                    val st = omni.refreshStatus()
                    if (!finished) {
                        ToolResult.TimedOut(270_000L)
                    } else if (st.installed && st.lastError.isNullOrBlank()) {
                        ToolResult.Success("OmniRoute installed successfully (running=${st.running}, port=${st.port}, url=${st.baseUrl}).")
                    } else {
                        val tail = st.logs.takeLast(10).joinToString("\n")
                        ToolResult.Failure("OmniRoute install failed: ${st.lastError ?: "unknown"}\n$tail")
                    }
                }
                "start" -> {
                    val port = obj.str("port")?.toIntOrNull() ?: (obj["port"] as? JsonPrimitive)?.intOrNull
                    val started = omni.startServer(port)
                    val st = omni.refreshStatus()
                    if (started) ToolResult.Success("OmniRoute started at ${st.baseUrl} (dashboard=${st.dashboardUrl}).")
                    else ToolResult.Failure("OmniRoute failed to start: ${st.lastError ?: st.logs.takeLast(5).joinToString(" | ")}")
                }
                "stop" -> {
                    omni.stopServer()
                    ToolResult.Success("OmniRoute server stopped.")
                }
                "fetch_models" -> {
                    val fetchRes = omni.fetchAvailableModels()
                    val models = fetchRes.getOrNull().orEmpty()
                    if (models.isNotEmpty()) {
                        ToolResult.Success("Fetched ${models.size} OmniRoute model(s): ${models.joinToString(", ")}")
                    } else {
                        val err = fetchRes.exceptionOrNull()?.message ?: omni.status.value.lastError ?: "is OmniRoute running?"
                        ToolResult.Failure("No models returned from OmniRoute ($err).")
                    }
                }
                "select_models" -> {
                    val models = obj.strList("models")
                        ?: return ToolResult.Failure("Missing required 'models' array for select_models.")
                    omni.clearSelectedModels()
                    omni.selectModels(models)
                    omni.saveSelectedModels()
                    ToolResult.Success("Saved ${models.size} OmniRoute model(s) into active providers.")
                }
                "configure" -> {
                    (obj["port"] as? JsonPrimitive)?.intOrNull?.let { omni.setPort(it) }
                    obj.boolVal("autoStart")?.let { omni.setAutoStart(it) }
                    val st = omni.refreshStatus()
                    ToolResult.Success("OmniRoute configured: port=${st.port}.")
                }
                else -> ToolResult.Failure("Unsupported OmniRoute action '$action'.")
            }
        }
    }

    // ---- Voice & Speech Configuration & Local Model Downloads ---------------------------------

    class VoiceStatusTool(
        private val repo: VoiceSettingsRepository,
        private val models: VoiceModelManager
    ) : Tool {
        override val id = "voice.status"
        override val title = "Checking voice settings"
        override val description =
            "Reads current Speech-to-Text (STT) & Text-to-Speech (TTS) engine settings, available local neural voice models (downloaded vs downloadable), and redacted hasApiKey booleans (never reveals stored API keys)."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.SAFE
        override val timeoutMs = 10_000L
        override val parametersSchemaJson = """{"type":"object","properties":{}}"""

        override suspend fun execute(argumentsJson: String): ToolResult {
            models.refreshStatuses()
            val vs = repo.voiceSettings.first()
            val statuses = models.statusMap.value
            val sttHasKey = repo.getCloudSttApiKey(vs.sttEngine)?.isNotBlank() == true
            val ttsHasKey = repo.getCloudTtsApiKey(vs.ttsEngine)?.isNotBlank() == true

            val payload = buildJsonObject {
                put("sttEngine", vs.sttEngine.name)
                put("ttsEngine", vs.ttsEngine.name)
                put("activeSttModelId", vs.activeSttModelId)
                put("activeTtsModelId", vs.activeTtsModelId)
                put("sttLanguage", vs.sttLanguage)
                put("speechRate", vs.speechRate)
                put("speechPitch", vs.speechPitch)
                put("kokoroSpeakerId", vs.kokoroSpeakerId)
                vs.activeVoiceName?.let { put("activeVoiceName", it) }
                put("activeCloudSttHasApiKey", sttHasKey)
                put("activeCloudTtsHasApiKey", ttsHasKey)
                put("localModels", buildJsonArray {
                    VoiceModelDefinition.PRESET_MODELS.forEach { def ->
                        val st = statuses[def.id]
                        add(buildJsonObject {
                            put("id", def.id)
                            put("name", def.name)
                            put("category", def.category.name)
                            put("size", def.formattedSize)
                            put("downloaded", st is VoiceModelStatus.Downloaded || models.isModelDownloaded(def.id))
                        })
                    }
                })
            }
            return ToolResult.Success(payload.toString())
        }
    }

    class VoiceConfigureTool(
        private val repo: VoiceSettingsRepository,
        private val vault: GlobalSecretsVault,
        private val permissions: PermissionManager
    ) : Tool {
        override val id = "voice.configure"
        override val title = "Configuring voice & speech"
        override val description =
            "Configures Speech-to-Text (STT) or Text-to-Speech (TTS) engine, language, speechRate, speechPitch, voice/model IDs, cloud endpoint, or sets Cloud STT/TTS API key (supports blind {{SECRET:NAME}} references; never reads stored keys back)."
        override val requiredCapabilities = emptySet<Capability>()
        override val riskLevel = RiskLevel.ELEVATED
        override val timeoutMs = 15_000L
        override val parametersSchemaJson = """
        {
          "type": "object",
          "properties": {
            "sttEngine": { "type": "string", "description": "SYSTEM, AI_MODEL, OPENAI_WHISPER, GROQ_WHISPER, DEEPGRAM, ELEVENLABS_STT, GOOGLE_CLOUD, AZURE_SPEECH, CUSTOM_API" },
            "ttsEngine": { "type": "string", "description": "SYSTEM, AI_MODEL, OPENAI_TTS, ELEVENLABS_TTS, DEEPGRAM_TTS, CARTESIA, GOOGLE_CLOUD_TTS, AZURE_TTS, CUSTOM_API" },
            "activeSttModelId": { "type": "string" },
            "activeTtsModelId": { "type": "string" },
            "sttLanguage": { "type": "string" },
            "speechRate": { "type": "number" },
            "speechPitch": { "type": "number" },
            "kokoroSpeakerId": { "type": "integer" },
            "activeVoiceName": { "type": "string" },
            "sttApiKey": { "type": "string", "description": "Write-only Cloud STT key or {{SECRET:NAME}}" },
            "ttsApiKey": { "type": "string", "description": "Write-only Cloud TTS key or {{SECRET:NAME}}" },
            "cloudBaseUrl": { "type": "string" },
            "cloudModel": { "type": "string" },
            "cloudVoiceId": { "type": "string" },
            "cloudRegion": { "type": "string" }
          }
        }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = parseObj(argumentsJson) ?: return ToolResult.Failure("Invalid JSON arguments.")
            val sttKey = (obj["sttApiKey"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            val ttsKey = (obj["ttsApiKey"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

            listOfNotNull(sttKey, ttsKey).forEach { k ->
                if (vault.containsPlaceholder(k)) {
                    val missing = vault.extractReferencedNames(k).filterNot { vault.exists(it) }
                    if (missing.isNotEmpty()) return ToolResult.Failure("Unknown secret(s): ${missing.joinToString()}.")
                }
            }

            if (sttKey != null || ttsKey != null) {
                val ok = permissions.request(
                    capability = Capability.SECRETS,
                    reason = "Allow AI to update Voice & Speech Cloud API credential(s)?",
                    requestedBy = title,
                    riskLevel = RiskLevel.ELEVATED
                )
                if (!ok) return ToolResult.Denied("User declined Voice & Speech credential update.")
            }

            var current = repo.voiceSettings.first()
            obj.str("sttEngine")?.let { raw ->
                val eng = SttEngineType.entries.firstOrNull { it.name.equals(raw, true) }
                    ?: return ToolResult.Failure("Invalid sttEngine '$raw'.")
                repo.setSttEngine(eng)
            }
            obj.str("ttsEngine")?.let { raw ->
                val eng = TtsEngineType.entries.firstOrNull { it.name.equals(raw, true) }
                    ?: return ToolResult.Failure("Invalid ttsEngine '$raw'.")
                repo.setTtsEngine(eng)
            }
            current = repo.voiceSettings.first()

            obj.str("activeSttModelId")?.let { repo.setActiveSttModelId(it) }
            obj.str("activeTtsModelId")?.let { repo.setActiveTtsModelId(it) }
            obj.str("sttLanguage")?.let { repo.setSttLanguage(it) }
            (obj["speechRate"] as? JsonPrimitive)?.floatOrNull?.let { repo.setSpeechRate(it) }
            (obj["speechPitch"] as? JsonPrimitive)?.floatOrNull?.let { repo.setSpeechPitch(it) }
            (obj["kokoroSpeakerId"] as? JsonPrimitive)?.intOrNull?.let { repo.setKokoroSpeakerId(it) }
            obj.str("activeVoiceName")?.let { repo.setActiveVoiceName(it) }

            val baseUrl = obj.str("cloudBaseUrl")
            val cloudModel = obj.str("cloudModel")
            val cloudVoiceId = obj.str("cloudVoiceId")
            val cloudRegion = obj.str("cloudRegion")

            if (sttKey != null) {
                if (!current.sttEngine.isCloud) {
                    return ToolResult.Failure("Select a cloud sttEngine (e.g. OPENAI_WHISPER, GROQ_WHISPER, DEEPGRAM) to set sttApiKey.")
                }
                repo.setCloudSttApiKey(current.sttEngine, sttKey)
            }
            if (ttsKey != null) {
                if (!current.ttsEngine.isCloud) {
                    return ToolResult.Failure("Select a cloud ttsEngine (e.g. OPENAI_TTS, ELEVENLABS_TTS, DEEPGRAM_TTS, CARTESIA) to set ttsApiKey.")
                }
                repo.setCloudTtsApiKey(current.ttsEngine, ttsKey)
            }
            if ((baseUrl != null || cloudModel != null || cloudRegion != null) && current.sttEngine.isCloud) {
                val prev = current.cloudSttConfigs[current.sttEngine] ?: CloudSttConfig()
                repo.saveCloudSttConfig(
                    current.sttEngine,
                    prev.copy(
                        baseUrl = baseUrl ?: prev.baseUrl,
                        model = cloudModel ?: prev.model,
                        region = cloudRegion ?: prev.region
                    )
                )
            }
            if ((baseUrl != null || cloudModel != null || cloudVoiceId != null || cloudRegion != null) && current.ttsEngine.isCloud) {
                val prev = current.cloudTtsConfigs[current.ttsEngine] ?: CloudTtsConfig()
                repo.saveCloudTtsConfig(
                    current.ttsEngine,
                    prev.copy(
                        baseUrl = baseUrl ?: prev.baseUrl,
                        model = cloudModel ?: prev.model,
                        voiceId = cloudVoiceId ?: prev.voiceId,
                        region = cloudRegion ?: prev.region
                    )
                )
            }

            val updated = repo.voiceSettings.first()
            return ToolResult.Success(
                "Updated Voice & Speech: stt=${updated.sttEngine.name} (${updated.activeSttModelId}), " +
                    "tts=${updated.ttsEngine.name} (${updated.activeTtsModelId}), rate=${updated.speechRate}, " +
                    "keyUpdated=${sttKey != null || ttsKey != null} (credentials hidden)."
            )
        }
    }

    class VoiceDownloadModelTool(
        private val models: VoiceModelManager,
        private val repo: VoiceSettingsRepository,
        private val permissions: PermissionManager
    ) : Tool {
        override val id = "voice.download_model"
        override val title = "Downloading voice model"
        override val description =
            "Downloads and installs an offline neural Speech-to-Text or Text-to-Speech model (Whisper, SenseVoice, Moonshine, Kokoro-82M, Piper VITS) cleanly for Voice & Speech."
        override val requiredCapabilities = setOf(Capability.NETWORK)
        override val riskLevel = RiskLevel.ELEVATED
        override val timeoutMs = 300_000L
        override val parametersSchemaJson = """
        {
          "type": "object",
          "properties": {
            "modelId": { "type": "string", "description": "Model ID from voice.status (e.g. 'whisper-tiny-gguf', 'kokoro-tts-82m', 'piper-voice-en')" },
            "activate": { "type": "boolean", "description": "Switch active STT/TTS engine to AI_MODEL using this downloaded model (default true)" }
          },
          "required": ["modelId"]
        }
        """.trimIndent()

        override suspend fun execute(argumentsJson: String): ToolResult {
            val obj = parseObj(argumentsJson) ?: return ToolResult.Failure("Invalid JSON arguments.")
            val modelId = obj.str("modelId") ?: return ToolResult.Failure("Missing required 'modelId'.")
            val def = VoiceModelDefinition.PRESET_MODELS.firstOrNull { it.id.equals(modelId, true) }
                ?: return ToolResult.Failure(
                    "Unknown voice model '$modelId'. Available: ${VoiceModelDefinition.PRESET_MODELS.joinToString { it.id }}"
                )
            val activate = obj.boolVal("activate") ?: true

            if (models.isModelDownloaded(def.id)) {
                if (activate) activateDownloadedModel(def)
                return ToolResult.Success("Voice model '${def.name}' (${def.id}) is already installed${if (activate) " and activated" else ""}.")
            }

            val ok = permissions.request(
                capability = Capability.EXECUTE,
                reason = "Download offline voice model '${def.name}' (${def.formattedSize})?",
                requestedBy = title,
                riskLevel = RiskLevel.ELEVATED
            )
            if (!ok) return ToolResult.Denied("User declined downloading voice model '${def.name}'.")

            models.downloadModel(def)
            val completed = withTimeoutOrNull(270_000L) {
                while (true) {
                    val st = models.statusMap.value[def.id]
                    when (st) {
                        is VoiceModelStatus.Downloaded -> return@withTimeoutOrNull Result.success(Unit)
                        is VoiceModelStatus.Error -> return@withTimeoutOrNull Result.failure(IllegalStateException(st.message))
                        is VoiceModelStatus.NotDownloaded -> if (models.isModelDownloaded(def.id)) return@withTimeoutOrNull Result.success(Unit)
                        else -> Unit
                    }
                    delay(450L)
                }
                @Suppress("UNREACHABLE_CODE")
                Result.failure(IllegalStateException("Timed out"))
            }

            return when {
                completed == null -> ToolResult.TimedOut(270_000L)
                completed.isSuccess -> {
                    if (activate) activateDownloadedModel(def)
                    ToolResult.Success("Downloaded and installed '${def.name}' (${def.formattedSize})${if (activate) " — activated for on-device AI voice" else ""}.")
                }
                else -> ToolResult.Failure("Voice model download failed: ${completed.exceptionOrNull()?.message ?: "unknown error"}")
            }
        }

        private suspend fun activateDownloadedModel(def: VoiceModelDefinition) {
            if (def.category == VoiceModelCategory.STT) {
                repo.setActiveSttModelId(def.id)
                repo.setSttEngine(com.neuron.ai.core.voice.SttEngineType.AI_MODEL)
            } else {
                repo.setActiveTtsModelId(def.id)
                repo.setTtsEngine(com.neuron.ai.core.voice.TtsEngineType.AI_MODEL)
            }
        }
    }
}
