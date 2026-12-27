package com.neuron.ai.data.intelligence

import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.intelligence.HealthScope
import com.neuron.ai.core.intelligence.HealthSnapshot
import com.neuron.ai.core.intelligence.HealthState
import com.neuron.ai.core.intelligence.Modality
import com.neuron.ai.core.intelligence.ModelEndpointInfo
import com.neuron.ai.core.intelligence.ModelIdentity
import com.neuron.ai.core.intelligence.PrivacyTier
import com.neuron.ai.core.intelligence.TechnicalMetadata
import com.neuron.ai.core.log.Logger
import com.neuron.ai.core.provider.ProviderConfig
import com.neuron.ai.core.security.SecureCredentialStore
import com.neuron.ai.data.local.LocalModelRepository
import com.neuron.ai.data.local.LocalModelRouter
import com.neuron.ai.data.provider.ModelCapabilities
import com.neuron.ai.data.provider.ProviderPresets
import com.neuron.ai.data.provider.ProviderRepository
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * High-concurrency asynchronous model catalog discovery & metadata sync (§3).
 *
 * - Scales cleanly across 100+ providers/endpoints in parallel ([Semaphore(24)] + pooled OkHttp)
 * - Fast-fails missing credentials (0ms) and offline localhost gateways (900ms)
 * - Partial provider failures isolate cleanly without blocking other providers
 */
class ModelDiscoveryService(
    private val providerRepository: ProviderRepository,
    private val localModelRepository: LocalModelRepository?,
    private val credentials: SecureCredentialStore,
    private val intelligenceRepository: ModelIntelligenceRepository,
    private val dispatchers: DispatcherProvider,
    private val logger: Logger,
    httpClient: OkHttpClient? = null,
    private val json: Json = Json { ignoreUnknownKeys = true }
) {

    private val client: OkHttpClient = (httpClient ?: OkHttpClient()).newBuilder()
        .connectionPool(ConnectionPool(24, 2, TimeUnit.MINUTES))
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(7, TimeUnit.SECONDS)
        .callTimeout(9, TimeUnit.SECONDS)
        .build()

    private val localhostClient: OkHttpClient = client.newBuilder()
        .connectTimeout(900, TimeUnit.MILLISECONDS)
        .readTimeout(2, TimeUnit.SECONDS)
        .callTimeout(3, TimeUnit.SECONDS)
        .build()

    private val concurrencySemaphore = Semaphore(24)

    data class DiscoveryResult(
        val discoveredEndpointsCount: Int,
        val succeededProviders: List<String>,
        val failedProviders: Map<String, String>,
        val durationMs: Long
    )

    /**
     * Checks whether [endpoint] belongs to the active user-selected model list shown in chat
     * (enabled provider + selected `modelIds`, or ticked local GGUF model). Auto Router routes
     * exclusively among these selected models so deselected catalog entries are never used.
     */
    fun isEndpointInUserModelSelectionList(endpoint: ModelEndpointInfo): Boolean {
        if (endpoint.providerId == "local") {
            val local = localModelRepository?.models?.value
                ?.firstOrNull { it.id == endpoint.remoteModelId }
            return local != null && local.enabledForChat && local.sizeBytes > 0L
        }
        val config = providerRepository.config(endpoint.providerId) ?: return false
        if (!config.enabled) return false
        val selectedIds = selectedModelIdsForConfig(config)
        if (selectedIds.isEmpty()) return false
        return endpoint.remoteModelId.trim() in selectedIds
    }

    private fun selectedModelIdsForConfig(config: ProviderConfig): Set<String> =
        config.modelIds
            .map { it.trim() }
            .filter { it.isNotBlank() && !it.equals("auto", ignoreCase = true) }
            .ifEmpty {
                listOfNotNull(
                    config.defaultModelId?.trim()?.takeIf { it.isNotBlank() && !it.equals("auto", ignoreCase = true) }
                )
            }
            .toSet()

    suspend fun syncAllCatalogs(includeRemoteProbe: Boolean = true): DiscoveryResult = withContext(dispatchers.io) {
        val startedAt = System.currentTimeMillis()
        val configs = providerRepository.configs.value
        val identities = mutableListOf<ModelIdentity>()
        val endpoints = mutableListOf<ModelEndpointInfo>()
        val succeeded = mutableListOf<String>()
        val failed = linkedMapOf<String, String>()

        // 1. Local GGUF models (zero network latency)
        val localRecords = localModelRepository?.models?.value.orEmpty()
        for (rec in localRecords) {
            val hasProjector = localModelRepository?.hasVisionProjector(rec) == true
            val caps = LocalModelRouter.capabilities(rec, hasProjector)
            val norm = ModelCanonicalizer.normalize(rec.id, isLocal = true, explicitDisplayName = rec.displayName)
            identities += ModelIdentity(
                canonicalId = norm.canonicalId,
                displayName = norm.displayName,
                family = norm.family,
                version = norm.version,
                aliases = norm.aliases,
                isLocal = true,
                isDeprecated = false,
                discoveredAtEpochMs = rec.importedAtEpochMs,
                updatedAtEpochMs = startedAt
            )
            endpoints += ModelEndpointInfo(
                id = "local::${rec.id}",
                canonicalModelId = norm.canonicalId,
                providerId = "local",
                providerName = "On-device",
                providerKind = "LOCAL_LLAMA",
                baseUrl = "local://gguf",
                remoteModelId = rec.id,
                enabled = rec.enabledForChat,
                isManual = true,
                isAvailable = rec.sizeBytes > 0L,
                privacyTier = PrivacyTier.LOCAL_DEVICE,
                pricingInputPer1M = 0.0,
                pricingOutputPer1M = 0.0,
                technical = TechnicalMetadata(
                    supportsStreaming = true,
                    supportsTools = caps.supportsTools,
                    supportsFunctionCalling = caps.supportsTools,
                    supportsVision = caps.supportsVision,
                    supportsAudio = false,
                    supportsStructuredOutput = false,
                    supportsReasoning = rec.architecture?.contains("r1", true) == true ||
                        rec.displayName.contains("think", true),
                    contextWindowTokens = caps.contextWindowTokens,
                    maxOutputTokens = rec.maxOutputTokens ?: 2048,
                    inputModalities = buildList {
                        add(Modality.TEXT)
                        if (caps.supportsVision) add(Modality.IMAGE)
                    },
                    outputModalities = listOf(Modality.TEXT)
                ),
                lastSyncedAtEpochMs = startedAt
            )
        }
        if (localRecords.isNotEmpty()) succeeded += "local"

        // 2. Discover all providers concurrently in bounded 24-way parallel fan-out
        val providerOutcomes = coroutineScope {
            configs.map { config ->
                async {
                    concurrencySemaphore.withPermit {
                        discoverProvider(config, includeRemoteProbe, startedAt)
                    }
                }
            }.awaitAll()
        }

        val staleRemoteProviders = mutableListOf<String>()
        for ((config, result) in providerOutcomes) {
            result.onSuccess { list ->
                succeeded += config.id
                list.forEach { (id, ep) ->
                    identities += id
                    endpoints += ep
                }
                if (includeRemoteProbe) {
                    staleRemoteProviders += config.id
                }
            }.onFailure { err ->
                failed[config.id] = err.message ?: "Catalog discovery failed"
                logger.w("ModelDiscovery", "Provider ${config.id} discovery failed: ${err.message}")
                val manual = buildFromConfiguredIds(config, startedAt, available = true)
                manual.forEach { (id, ep) ->
                    identities += id
                    endpoints += ep
                }
            }
        }

        intelligenceRepository.upsertDiscoveredCatalog(
            identities = identities,
            endpoints = endpoints,
            syncedRemoteProviderIds = staleRemoteProviders,
            syncTimestampEpochMs = startedAt
        )

        DiscoveryResult(
            discoveredEndpointsCount = endpoints.size,
            succeededProviders = succeeded,
            failedProviders = failed,
            durationMs = System.currentTimeMillis() - startedAt
        )
    }

    private suspend fun discoverProvider(
        config: ProviderConfig,
        includeRemoteProbe: Boolean,
        nowEpochMs: Long
    ): Pair<ProviderConfig, Result<List<Pair<ModelIdentity, ModelEndpointInfo>>>> {
        if (!config.enabled) {
            return config to Result.success(buildFromConfiguredIds(config, nowEpochMs, available = false))
        }

        // Fast credential validity check BEFORE dialing network (prevents Auto from trying unauthenticated endpoints)
        if (!hasValidCredentialForConfig(config)) {
            intelligenceRepository.upsertProviderHealth(
                HealthSnapshot(
                    targetId = config.id,
                    scope = HealthScope.PROVIDER,
                    state = HealthState.UNHEALTHY,
                    authValid = false,
                    lastErrorSummary = "Missing API key or sign-in",
                    updatedAtEpochMs = nowEpochMs
                )
            )
            return config to Result.success(buildFromConfiguredIds(config, nowEpochMs, available = false))
        }

        if (!includeRemoteProbe) {
            return config to Result.success(buildFromConfiguredIds(config, nowEpochMs, available = true))
        }

        val discovered = runCatching {
            when (config.kind) {
                ProviderConfig.Kind.ANTIGRAVITY -> discoverAntigravity(config, nowEpochMs)
                ProviderConfig.Kind.OPENAI_COMPATIBLE -> discoverOpenAiCompatible(config, nowEpochMs)
            }
        }
        if (discovered.isFailure && isLocalhostUrl(config.baseUrl)) {
            intelligenceRepository.upsertProviderHealth(
                HealthSnapshot(
                    targetId = config.id,
                    scope = HealthScope.PROVIDER,
                    state = HealthState.UNHEALTHY,
                    lastErrorSummary = "Local server unreachable (${config.baseUrl})",
                    updatedAtEpochMs = nowEpochMs
                )
            )
        }
        return config to discovered
    }

    internal fun hasValidCredentialForConfig(config: ProviderConfig): Boolean {
        val rawCred = credentials.get(config.credentialKey)?.trim()
        if (config.kind == ProviderConfig.Kind.ANTIGRAVITY) {
            return !rawCred.isNullOrBlank()
        }
        if (!rawCred.isNullOrBlank()) return true
        val lowerUrl = config.baseUrl.lowercase()
        val preset = ProviderPresets.findByBaseUrlPrefix(lowerUrl)
        return preset?.requiresApiKey == false ||
            isLocalhostUrl(lowerUrl) ||
            lowerUrl.contains("ai-gateway.kilo.ai") ||
            lowerUrl.contains("text.pollinations.ai")
    }

    private fun isLocalhostUrl(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("127.0.0.1") || lower.contains("localhost") || lower.contains("10.0.2.2")
    }

    private suspend fun discoverAntigravity(
        config: ProviderConfig,
        nowEpochMs: Long
    ): List<Pair<ModelIdentity, ModelEndpointInfo>> {
        val provider = providerRepository.provider(config.id)
        val liveModels = provider?.listModels().orEmpty()
        val configuredFallback = buildFromConfiguredIds(config, nowEpochMs, available = true)
        if (liveModels.isEmpty()) return configuredFallback

        return liveModels.map { m ->
            val norm = ModelCanonicalizer.normalize(m.id, isLocal = false, explicitDisplayName = m.displayName)
            val id = ModelIdentity(
                canonicalId = norm.canonicalId,
                displayName = norm.displayName,
                family = norm.family,
                version = norm.version,
                aliases = norm.aliases,
                isLocal = false,
                discoveredAtEpochMs = nowEpochMs,
                updatedAtEpochMs = nowEpochMs
            )
            val selectedIds = selectedModelIdsForConfig(config)
            val isSelected = selectedIds.isEmpty() || m.id in selectedIds
            val ep = ModelEndpointInfo(
                id = "${config.id}::${m.id}",
                canonicalModelId = norm.canonicalId,
                providerId = config.id,
                providerName = config.displayName,
                providerKind = config.kind.name,
                baseUrl = config.baseUrl,
                remoteModelId = m.id,
                enabled = config.enabled && isSelected,
                isManual = m.id in config.modelIds,
                isAvailable = true,
                privacyTier = PrivacyTier.CLOUD_STANDARD,
                technical = TechnicalMetadata(
                    supportsStreaming = true,
                    supportsTools = m.supportsTools && config.toolsEnabled,
                    supportsFunctionCalling = m.supportsTools && config.toolsEnabled,
                    supportsVision = m.supportsVision && config.visionEnabled,
                    supportsStructuredOutput = true,
                    supportsReasoning = true,
                    supportedReasoningEfforts = m.supportedReasoningEfforts,
                    contextWindowTokens = m.contextWindowTokens ?: ModelCapabilities.estimateContextWindow(m.id),
                    inputModalities = buildList {
                        add(Modality.TEXT)
                        if (m.supportsVision && config.visionEnabled) add(Modality.IMAGE)
                    }
                ),
                lastSyncedAtEpochMs = nowEpochMs
            )
            id to ep
        }
    }

    private fun discoverOpenAiCompatible(
        config: ProviderConfig,
        nowEpochMs: Long
    ): List<Pair<ModelIdentity, ModelEndpointInfo>> {
        val manualItems = buildFromConfiguredIds(config, nowEpochMs, available = true)
            .associateBy { it.second.remoteModelId }

        val url = config.baseUrl.trimEnd('/') + "/models"
        val reqBuilder = Request.Builder().url(url).get()
        credentials.get(config.credentialKey)?.trim()?.takeIf { it.isNotEmpty() }?.let { key ->
            reqBuilder.header("Authorization", "Bearer $key")
        }
        config.customHeaders.forEach { (k, v) -> reqBuilder.header(k, v) }

        val activeClient = if (isLocalhostUrl(config.baseUrl)) localhostClient else client
        val parsedRemote = runCatching {
            activeClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    if (manualItems.isNotEmpty()) return@runCatching emptyList()
                    error("HTTP ${resp.code}")
                }
                val body = resp.body?.string().orEmpty()
                parseOpenAiModelsPayload(body, config, nowEpochMs)
            }
        }

        val remoteList = parsedRemote.getOrElse { ex ->
            if (manualItems.isNotEmpty()) return manualItems.values.toList()
            throw ex
        }

        if (remoteList.isEmpty()) return manualItems.values.toList()

        val combined = linkedMapOf<String, Pair<ModelIdentity, ModelEndpointInfo>>()
        val selectedIds = selectedModelIdsForConfig(config)
        remoteList.forEach { (id, ep) ->
            val isSelected = selectedIds.isEmpty() || ep.remoteModelId in selectedIds
            combined[ep.remoteModelId] = id to ep.copy(enabled = config.enabled && isSelected)
        }
        manualItems.forEach { (remoteId, pair) ->
            if (!combined.containsKey(remoteId)) {
                combined[remoteId] = pair
            } else {
                val existing = combined.getValue(remoteId)
                combined[remoteId] = existing.first to existing.second.copy(
                    isManual = true,
                    enabled = config.enabled && (selectedIds.isEmpty() || remoteId in selectedIds)
                )
            }
        }
        return combined.values.toList()
    }

    internal fun parseOpenAiModelsPayload(
        body: String,
        config: ProviderConfig,
        nowEpochMs: Long
    ): List<Pair<ModelIdentity, ModelEndpointInfo>> {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return emptyList()
        val data = root["data"] as? JsonArray ?: return emptyList()
        val privacyTier = inferPrivacyTier(config.baseUrl)
        val hasApiKey = !credentials.get(config.credentialKey)?.trim().isNullOrEmpty()
        val lowerBaseUrl = config.baseUrl.lowercase()
        val isKiloGateway = lowerBaseUrl.contains("ai-gateway.kilo.ai")
        val isOpenCode = lowerBaseUrl.contains("opencode.ai")
        val isPollinations = lowerBaseUrl.contains("text.pollinations.ai") || lowerBaseUrl.contains("pollinations.ai")
        val unkeyedPublicGateway = !hasApiKey && (isKiloGateway || isOpenCode)

        return data.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val rawId = obj["id"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val displayName = obj["name"]?.jsonPrimitive?.contentOrNull
            val norm = ModelCanonicalizer.normalize(rawId, isLocal = false, explicitDisplayName = displayName)

            val limitObj = obj["limit"] as? JsonObject
            val contextLen = obj["context_length"]?.jsonPrimitive?.intOrNull
                ?: obj["context_window"]?.jsonPrimitive?.intOrNull
                ?: limitObj?.get("context")?.jsonPrimitive?.intOrNull
                ?: obj["top_provider"]?.jsonObject?.get("context_length")?.jsonPrimitive?.intOrNull
                ?: ModelCapabilities.estimateContextWindow(rawId)
            val maxOut = obj["top_provider"]?.jsonObject?.get("max_completion_tokens")?.jsonPrimitive?.intOrNull
                ?: limitObj?.get("output")?.jsonPrimitive?.intOrNull
                ?: obj["max_output_tokens"]?.jsonPrimitive?.intOrNull

            val pricingObj = obj["pricing"] as? JsonObject
            val inputPerToken = pricingObj?.get("prompt")?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()
                ?: pricingObj?.get("prompt")?.jsonPrimitive?.doubleOrNull
            val outputPerToken = pricingObj?.get("completion")?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()
                ?: pricingObj?.get("completion")?.jsonPrimitive?.doubleOrNull
            // OpenCode Zen / Console uses `cost.text.input.price` & `cost.text.output.price` directly in $/1M tokens
            val costTextObj = (obj["cost"] as? JsonObject)?.get("text") as? JsonObject
            val costInPer1M = (costTextObj?.get("input") as? JsonObject)?.get("price")?.jsonPrimitive?.doubleOrNull
            val costOutPer1M = (costTextObj?.get("output") as? JsonObject)?.get("price")?.jsonPrimitive?.doubleOrNull
            val inPer1M = inputPerToken?.let { (it * 1_000_000.0).coerceAtLeast(0.0) } ?: costInPer1M?.coerceAtLeast(0.0)
            val outPer1M = outputPerToken?.let { (it * 1_000_000.0).coerceAtLeast(0.0) } ?: costOutPer1M?.coerceAtLeast(0.0)

            val supportedParams = (obj["supported_parameters"] as? JsonArray)
                ?.mapNotNull { it.jsonPrimitive.contentOrNull?.lowercase() }
                ?.toSet()
                .orEmpty()
            val capsObj = obj["capabilities"] as? JsonObject
            val capToolsSupported = (capsObj?.get("tools") as? JsonObject)?.get("supported")?.jsonPrimitive?.booleanOrNull
            val capReasoningSupported = (capsObj?.get("reasoning") as? JsonObject)?.get("supported")?.jsonPrimitive?.booleanOrNull
            val capStructuredSupported = capsObj?.get("structured_output")?.jsonPrimitive?.booleanOrNull

            val archObj = obj["architecture"] as? JsonObject
            val modsObj = obj["modalities"] as? JsonObject
            val inputModRaw = (archObj?.get("input_modalities") as? JsonArray)
                ?.mapNotNull { it.jsonPrimitive.contentOrNull?.lowercase() }
                ?.toSet()
                ?: (modsObj?.get("input") as? JsonArray)
                    ?.mapNotNull { it.jsonPrimitive.contentOrNull?.lowercase() }
                    ?.toSet()
                ?: archObj?.get("modality")?.jsonPrimitive?.contentOrNull?.lowercase()
                    ?.substringBefore("->")?.split("+", ",")?.map { it.trim() }?.toSet()
                ?: emptySet()

            val supportsVision = if (inputModRaw.isNotEmpty()) {
                inputModRaw.any { it == "image" || it.startsWith("image/") } && config.visionEnabled
            } else {
                ModelCapabilities.estimateCatalogVision(rawId, config.visionEnabled)
            }
            val supportsAudio = inputModRaw.any { it == "audio" || it.startsWith("audio/") } ||
                rawId.contains("audio", ignoreCase = true)
            val isNonChat = rawId.contains("embedding", ignoreCase = true) ||
                rawId.contains("whisper", ignoreCase = true) ||
                rawId.contains("tts", ignoreCase = true) ||
                rawId.contains("moderation", ignoreCase = true) ||
                rawId.contains("rerank", ignoreCase = true)
            val supportsTools = when {
                !config.toolsEnabled || isNonChat -> false
                capToolsSupported != null -> capToolsSupported
                supportedParams.isNotEmpty() -> ("tools" in supportedParams || "tool_choice" in supportedParams)
                else -> ModelCapabilities.estimateTools(rawId, toolsEnabled = config.toolsEnabled)
            }
            val supportsStructured = capStructuredSupported
                ?: ("response_format" in supportedParams || "structured_outputs" in supportedParams)
            val supportsReasoning = capReasoningSupported
                ?: ("reasoning" in supportedParams ||
                    "include_reasoning" in supportedParams ||
                    rawId.contains("r1", ignoreCase = true) ||
                    Regex("""(?i)\b(o1|o3|o4|thinking|reasoner)\b""").containsMatchIn(rawId))
            val supportedEfforts = ModelCapabilities.extractSupportedEffortsFromJson(
                obj = obj,
                rawId = rawId,
                hasExplicitParamSchema = obj.containsKey("supported_parameters"),
                supportedParams = supportedParams,
                baseUrl = config.baseUrl
            )

            val identity = ModelIdentity(
                canonicalId = norm.canonicalId,
                displayName = norm.displayName,
                family = norm.family,
                version = norm.version,
                aliases = norm.aliases,
                isLocal = false,
                discoveredAtEpochMs = nowEpochMs,
                updatedAtEpochMs = nowEpochMs
            )
            val isExplicitlyZeroCostOrManual = (inPer1M == 0.0 && outPer1M == 0.0) ||
                rawId in config.modelIds ||
                rawId == config.defaultModelId
            val isKnownFreeGatewayModel = isPollinations ||
                (isKiloGateway && (rawId.startsWith("kilo-auto/", ignoreCase = true) || rawId.contains("/free", ignoreCase = true) || inPer1M == 0.0))
            // OpenCode Zen restricts unkeyed free-tier usage to the official OpenCode app (`FreeUsageLimitError`),
            // so only mark it available for Auto-Routing when an OpenCode API key is configured.
            val isModelAvailable = when {
                isOpenCode && !hasApiKey -> false
                isKnownFreeGatewayModel -> true
                unkeyedPublicGateway -> isExplicitlyZeroCostOrManual
                else -> true
            }

            val endpoint = ModelEndpointInfo(
                id = "${config.id}::$rawId",
                canonicalModelId = norm.canonicalId,
                providerId = config.id,
                providerName = config.displayName,
                providerKind = config.kind.name,
                baseUrl = config.baseUrl,
                remoteModelId = rawId,
                enabled = config.enabled,
                isManual = rawId in config.modelIds,
                isAvailable = isModelAvailable,
                privacyTier = privacyTier,
                pricingInputPer1M = inPer1M,
                pricingOutputPer1M = outPer1M,
                technical = TechnicalMetadata(
                    supportsStreaming = true,
                    supportsTools = supportsTools,
                    supportsFunctionCalling = supportsTools,
                    supportsVision = supportsVision,
                    supportsAudio = supportsAudio,
                    supportsStructuredOutput = supportsStructured,
                    supportsReasoning = supportsReasoning,
                    supportedReasoningEfforts = supportedEfforts,
                    contextWindowTokens = contextLen,
                    maxOutputTokens = maxOut,
                    inputModalities = buildList {
                        add(Modality.TEXT)
                        if (supportsVision) add(Modality.IMAGE)
                        if (supportsAudio) add(Modality.AUDIO)
                    }
                ),
                lastSyncedAtEpochMs = nowEpochMs
            )
            identity to endpoint
        }.filter { (_, endpoint) ->
            val id = endpoint.remoteModelId.lowercase()
            when {
                isPollinations -> {
                    !id.contains("embedding") && !id.contains("whisper") && !id.contains("tts") && !id.contains("moderation")
                }
                isKiloGateway && !hasApiKey -> {
                    // Keep models visible for transparency but availability is controlled above;
                    // drop obvious non-chat noise only.
                    !id.contains("embedding") && !id.contains("whisper") && !id.contains("tts")
                }
                else -> true
            }
        }
    }

    private fun buildFromConfiguredIds(
        config: ProviderConfig,
        nowEpochMs: Long,
        available: Boolean
    ): List<Pair<ModelIdentity, ModelEndpointInfo>> {
        val ids = (config.modelIds + listOfNotNull(config.defaultModelId))
            .map { it.trim() }
            .filter { it.isNotBlank() && !it.equals("auto", ignoreCase = true) }
            .distinct()
        val privacyTier = inferPrivacyTier(config.baseUrl)
        return ids.map { modelId ->
            val norm = ModelCanonicalizer.normalize(modelId)
            val supportsVision = ModelCapabilities.estimateCatalogVision(modelId, config.visionEnabled)
            val isNonChat = modelId.contains("embedding", ignoreCase = true) ||
                modelId.contains("whisper", ignoreCase = true) ||
                modelId.contains("tts", ignoreCase = true) ||
                modelId.contains("moderation", ignoreCase = true) ||
                modelId.contains("rerank", ignoreCase = true)
            val supportsTools = !isNonChat && config.toolsEnabled &&
                ModelCapabilities.estimateTools(modelId, toolsEnabled = config.toolsEnabled)
            val isReasoning = Regex("""(?i)(r1|o1|o3|o4|thinking|reasoner|claude-4|claude-3\.7|gemini-2\.5|gemini-3)""").containsMatchIn(modelId)
            val identity = ModelIdentity(
                canonicalId = norm.canonicalId,
                displayName = norm.displayName,
                family = norm.family,
                version = norm.version,
                aliases = norm.aliases,
                isLocal = false,
                discoveredAtEpochMs = nowEpochMs,
                updatedAtEpochMs = nowEpochMs
            )
            val endpoint = ModelEndpointInfo(
                id = "${config.id}::$modelId",
                canonicalModelId = norm.canonicalId,
                providerId = config.id,
                providerName = config.displayName,
                providerKind = config.kind.name,
                baseUrl = config.baseUrl,
                remoteModelId = modelId,
                enabled = config.enabled,
                isManual = true,
                isAvailable = available,
                privacyTier = privacyTier,
                technical = TechnicalMetadata(
                    supportsStreaming = true,
                    supportsTools = supportsTools,
                    supportsFunctionCalling = supportsTools,
                    supportsVision = supportsVision,
                    supportsReasoning = isReasoning,
                    supportedReasoningEfforts = ModelCapabilities.estimateSupportedEffortsForModel(
                        config.kind,
                        config.baseUrl,
                        modelId
                    ),
                    contextWindowTokens = ModelCapabilities.estimateContextWindow(modelId),
                    inputModalities = buildList {
                        add(Modality.TEXT)
                        if (supportsVision) add(Modality.IMAGE)
                    }
                ),
                lastSyncedAtEpochMs = nowEpochMs
            )
            identity to endpoint
        }
    }

    private fun inferPrivacyTier(baseUrl: String): PrivacyTier {
        val lower = baseUrl.lowercase()
        return when {
            isLocalhostUrl(lower) || lower.contains("192.168.") || lower.contains("10.0.") ->
                PrivacyTier.PRIVATE_SELF_HOSTED
            lower.contains("venice") || lower.contains("chutes") -> PrivacyTier.CLOUD_ZERO_RETENTION
            else -> PrivacyTier.CLOUD_STANDARD
        }
    }
}
