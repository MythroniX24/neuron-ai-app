package com.neuron.ai.data.intelligence

import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.intelligence.CapabilityCategory
import com.neuron.ai.core.intelligence.EvidenceSource
import com.neuron.ai.core.intelligence.ExternalBenchmarkRecord
import com.neuron.ai.core.log.Logger
import com.neuron.ai.core.security.SecureCredentialStore
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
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
 * Automated, multi-source public benchmark & model-metadata collector (§5).
 *
 * Fetches ALL sources concurrently in ~1-2s, caches raw feed tables in memory (6h TTL)
 * so newly added/enabled/imported models are enriched automatically in <10ms:
 * 1. OpenRouter `/api/v1/models`: 350+ models' real vision/audio/tools/reasoning/structured_outputs/context/pricing
 * 2. LiveBench Official GitHub (`LiveBench/livebench.github.io`): Claude, Gemini, GPT, DeepSeek, GLM, Qwen scores
 * 3. Hugging Face Open LLM Leaderboard v2 (`datasets-server.huggingface.co`, 3 parallel pages)
 * 4. Artificial Analysis v2 (optional API key in [SecureCredentialStore])
 */
interface BenchmarkSourceAdapter {
    val sourceId: String
    val displayName: String
    suspend fun collect(
        knownModels: List<Pair<String, List<String>>>,
        nowEpochMs: Long
    ): SourceCollectionOutcome
}

data class SourceCollectionOutcome(
    val sourceId: String,
    val records: List<ExternalBenchmarkRecord> = emptyList(),
    val metadataUpdates: List<EndpointMetadataPatch> = emptyList(),
    val error: String? = null
)

data class EndpointMetadataPatch(
    val canonicalModelId: String,
    val contextWindowTokens: Int? = null,
    val maxOutputTokens: Int? = null,
    val pricingInputPer1M: Double? = null,
    val pricingOutputPer1M: Double? = null,
    val supportsVision: Boolean? = null,
    val supportsAudio: Boolean? = null,
    val supportsTools: Boolean? = null,
    val supportsReasoning: Boolean? = null,
    val supportsStructuredOutput: Boolean? = null
)

class ExternalBenchmarkCollector(
    private val intelligenceRepository: ModelIntelligenceRepository,
    private val credentials: SecureCredentialStore,
    private val dispatchers: DispatcherProvider,
    private val logger: Logger,
    httpClient: OkHttpClient? = null,
    private val json: Json = Json { ignoreUnknownKeys = true }
) {

    private val client: OkHttpClient = (httpClient ?: OkHttpClient()).newBuilder()
        .connectionPool(ConnectionPool(8, 2, TimeUnit.MINUTES))
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(14, TimeUnit.SECONDS)
        .build()

    private val fetchMutex = Mutex()
    @Volatile private var lastRefreshEpochMs: Long = 0L

    @Volatile private var cachedOpenRouterData: List<JsonObject> = emptyList()
    @Volatile private var cachedLiveBenchCsv: String? = null
    @Volatile private var cachedLiveBenchVersion: String = "2026_06_25"
    @Volatile private var cachedLiveBenchCategories: Map<CapabilityCategory, List<String>> = defaultLiveBenchCategories()
    @Volatile private var cachedHfRows: List<JsonObject> = emptyList()

    private val adapters: MutableList<BenchmarkSourceAdapter> = mutableListOf(
        OpenRouterPublicMetadataAdapter(),
        LiveBenchLeaderboardAdapter(),
        HuggingFaceLeaderboardAdapter(),
        ArtificialAnalysisOptionalAdapter()
    )

    fun registerAdapter(adapter: BenchmarkSourceAdapter) {
        if (adapters.none { it.sourceId == adapter.sourceId }) {
            adapters += adapter
        }
    }

    data class CollectionSummary(
        val collectedRecords: Int,
        val metadataPatchesApplied: Int,
        val sourceCounts: Map<String, Int> = emptyMap(),
        val sourceErrors: Map<String, String> = emptyMap(),
        val durationMs: Long = 0L
    )

    suspend fun ensureAutoEnriched(): CollectionSummary =
        collectAll(forceRefresh = (System.currentTimeMillis() - lastRefreshEpochMs) > FEED_TTL_MS || cachedOpenRouterData.isEmpty())

    suspend fun collectAll(forceRefresh: Boolean = true): CollectionSummary = withContext(dispatchers.io) {
        fetchMutex.withLock {
            val started = System.currentTimeMillis()
            val snapshot = intelligenceRepository.modelsSnapshot.value
            val known = snapshot.map { it.identity.canonicalId to it.identity.aliases }.distinctBy { it.first }
            if (known.isEmpty()) {
                return@withLock CollectionSummary(0, 0, durationMs = 0L)
            }

            if (forceRefresh) {
                lastRefreshEpochMs = 0L
            }

            val outcomes = coroutineScope {
                adapters.map { adapter ->
                    async {
                        runCatching { adapter.collect(known, started) }
                            .getOrElse { err ->
                                SourceCollectionOutcome(
                                    sourceId = adapter.sourceId,
                                    error = err.message ?: "Adapter failed"
                                )
                            }
                    }
                }.awaitAll()
            }

            lastRefreshEpochMs = started

            val allRecords = mutableListOf<ExternalBenchmarkRecord>()
            val allPatches = mutableListOf<EndpointMetadataPatch>()
            val sourceCounts = linkedMapOf<String, Int>()
            val errors = linkedMapOf<String, String>()

            for (outcome in outcomes) {
                if (outcome.error != null) {
                    errors[outcome.sourceId] = outcome.error
                    logger.w("ExtBench", "${outcome.sourceId}: ${outcome.error}")
                }
                sourceCounts[outcome.sourceId] = outcome.records.size + outcome.metadataUpdates.size
                allRecords += outcome.records
                allPatches += outcome.metadataUpdates
            }

            val flagged = flagConflictsAndStaleness(allRecords, started)
            if (flagged.isNotEmpty() || allPatches.isNotEmpty()) {
                intelligenceRepository.ingestExternalBenchmarks(flagged, allPatches, started)
            }

            CollectionSummary(
                collectedRecords = flagged.size,
                metadataPatchesApplied = allPatches.size,
                sourceCounts = sourceCounts,
                sourceErrors = errors,
                durationMs = System.currentTimeMillis() - started
            )
        }
    }

    internal fun flagConflictsAndStaleness(
        records: List<ExternalBenchmarkRecord>,
        nowEpochMs: Long
    ): List<ExternalBenchmarkRecord> {
        val staleCutoffMs = 120L * 86_400_000L
        val byModelCat = records.groupBy { it.canonicalModelId to it.category }
        return records.map { rec ->
            val group = byModelCat[rec.canonicalModelId to rec.category].orEmpty()
            val maxDiff = if (group.size >= 2) {
                group.maxOf { it.normalizedScore } - group.minOf { it.normalizedScore }
            } else 0.0
            val isStale = rec.publishedAtEpochMs != null && (nowEpochMs - rec.publishedAtEpochMs > staleCutoffMs)
            rec.copy(
                isStale = isStale,
                hasConflict = maxDiff >= 15.0
            )
        }
    }

    /** 1. OpenRouter Public Catalog: context, pricing, Vision/Audio/Tools/Reasoning/Structured flags. */
    private inner class OpenRouterPublicMetadataAdapter : BenchmarkSourceAdapter {
        override val sourceId = EvidenceSource.EXTERNAL_OPENROUTER_METADATA.name
        override val displayName = "OpenRouter Public Catalog"

        override suspend fun collect(
            knownModels: List<Pair<String, List<String>>>,
            nowEpochMs: Long
        ): SourceCollectionOutcome {
            val dataList = if (cachedOpenRouterData.isNotEmpty() && (nowEpochMs - lastRefreshEpochMs) < FEED_TTL_MS) {
                cachedOpenRouterData
            } else {
                val req = Request.Builder().url("https://openrouter.ai/api/v1/models").get().build()
                val body = client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    resp.body?.string().orEmpty()
                }
                val arr = json.parseToJsonElement(body).jsonObject["data"] as? JsonArray
                arr?.mapNotNull { it as? JsonObject }.orEmpty().also { cachedOpenRouterData = it }
            }

            val patches = mutableListOf<EndpointMetadataPatch>()
            for (obj in dataList) {
                val remoteId = obj["id"]?.jsonPrimitive?.contentOrNull ?: continue
                val matched = knownModels.firstOrNull { (cid, aliases) ->
                    ModelCanonicalizer.matchesExternalName(cid, aliases, remoteId)
                } ?: continue

                val ctx = obj["context_length"]?.jsonPrimitive?.intOrNull
                    ?: obj["top_provider"]?.jsonObject?.get("context_length")?.jsonPrimitive?.intOrNull
                val maxOut = obj["top_provider"]?.jsonObject?.get("max_completion_tokens")?.jsonPrimitive?.intOrNull
                val pricing = obj["pricing"] as? JsonObject
                val pIn = pricing?.get("prompt")?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()?.let { (it * 1_000_000.0).coerceAtLeast(0.0) }
                val pOut = pricing?.get("completion")?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()?.let { (it * 1_000_000.0).coerceAtLeast(0.0) }

                val arch = obj["architecture"] as? JsonObject
                val inputMods = (arch?.get("input_modalities") as? JsonArray)
                    ?.mapNotNull { it.jsonPrimitive.contentOrNull?.lowercase() }
                    ?.toSet()
                    ?: arch?.get("modality")?.jsonPrimitive?.contentOrNull?.lowercase()
                        ?.substringBefore("->")?.split("+", ",")?.map { it.trim() }?.toSet()
                    ?: emptySet()
                val supported = (obj["supported_parameters"] as? JsonArray)
                    ?.mapNotNull { it.jsonPrimitive.contentOrNull?.lowercase() }
                    ?.toSet()
                    .orEmpty()

                patches += EndpointMetadataPatch(
                    canonicalModelId = matched.first,
                    contextWindowTokens = ctx,
                    maxOutputTokens = maxOut,
                    pricingInputPer1M = pIn,
                    pricingOutputPer1M = pOut,
                    supportsVision = if (inputMods.isNotEmpty()) ("image" in inputMods) else null,
                    supportsAudio = if (inputMods.isNotEmpty()) ("audio" in inputMods) else null,
                    supportsTools = if (supported.isNotEmpty()) ("tools" in supported || "tool_choice" in supported) else null,
                    supportsReasoning = if (supported.isNotEmpty()) ("reasoning" in supported || "include_reasoning" in supported) else null,
                    supportsStructuredOutput = if (supported.isNotEmpty()) ("structured_outputs" in supported || "response_format" in supported) else null
                )
            }
            return SourceCollectionOutcome(sourceId = sourceId, metadataUpdates = patches)
        }
    }

    /** 2. LiveBench Official GitHub CSV + Category JSON (covers Claude, Gemini, GPT, DeepSeek, Qwen, Grok, GLM). */
    private inner class LiveBenchLeaderboardAdapter : BenchmarkSourceAdapter {
        override val sourceId = EvidenceSource.EXTERNAL_LIVEBENCH.name
        override val displayName = "LiveBench Public Leaderboard"

        override suspend fun collect(
            knownModels: List<Pair<String, List<String>>>,
            nowEpochMs: Long
        ): SourceCollectionOutcome {
            val csvText = cachedLiveBenchCsv?.takeIf { (nowEpochMs - lastRefreshEpochMs) < FEED_TTL_MS }
                ?: fetchLatestLiveBenchCsv().also { cachedLiveBenchCsv = it }

            val lines = csvText.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
            if (lines.size < 2) return SourceCollectionOutcome(sourceId)

            val headers = lines.first().split(",").map { it.trim() }
            val headerIdx = headers.withIndex().associate { (i, h) -> h to i }
            val catTasks = cachedLiveBenchCategories
            val records = mutableListOf<ExternalBenchmarkRecord>()

            for (rowLine in lines.drop(1)) {
                val cols = rowLine.split(",")
                val modelName = cols.firstOrNull()?.trim()?.takeIf { it.isNotBlank() } ?: continue
                val matched = knownModels.filter { (cid, aliases) ->
                    ModelCanonicalizer.matchesExternalName(cid, aliases, modelName)
                }
                if (matched.isEmpty()) continue

                val categoryScores = LinkedHashMap<CapabilityCategory, Double>()
                for ((cat, taskCols) in catTasks) {
                    val vals = taskCols.mapNotNull { colName ->
                        val idx = headerIdx[colName] ?: return@mapNotNull null
                        cols.getOrNull(idx)?.trim()?.toDoubleOrNull()
                    }
                    if (vals.isNotEmpty()) {
                        categoryScores[cat] = vals.average().coerceIn(0.0, 100.0)
                    }
                }
                if (categoryScores.isNotEmpty()) {
                    categoryScores[CapabilityCategory.GENERAL_INTELLIGENCE] =
                        categoryScores.values.average().coerceIn(0.0, 100.0)
                }

                for (match in matched) {
                    for ((cat, score) in categoryScores) {
                        records += ExternalBenchmarkRecord(
                            id = "${sourceId}:${match.first}:${cat.name}",
                            canonicalModelId = match.first,
                            externalModelRef = modelName,
                            sourceName = sourceId,
                            benchmarkName = "LiveBench",
                            category = cat,
                            rawScore = score,
                            rawScale = "0-100",
                            normalizedScore = score,
                            benchmarkVersion = cachedLiveBenchVersion,
                            fetchedAtEpochMs = nowEpochMs
                        )
                    }
                }
            }
            return SourceCollectionOutcome(sourceId = sourceId, records = records)
        }

        private suspend fun fetchLatestLiveBenchCsv(): String {
            var tableFile = "table_2026_06_25.csv"
            var catFile = "categories_2026_06_25.json"

            runCatching {
                val listReq = Request.Builder()
                    .url("https://api.github.com/repos/LiveBench/livebench.github.io/contents/public")
                    .get().build()
                client.newCall(listReq).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val arr = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonArray
                        val names = arr.mapNotNull { (it as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull }
                        names.filter { it.startsWith("table_") && it.endsWith(".csv") }.maxOrNull()?.let { latest ->
                            tableFile = latest
                            cachedLiveBenchVersion = latest.removePrefix("table_").removeSuffix(".csv")
                        }
                        names.filter { it.startsWith("categories_") && it.endsWith(".json") }.maxOrNull()?.let { latestCat ->
                            catFile = latestCat
                        }
                    }
                }
            }

            return coroutineScope {
                val csvDef = async {
                    val req = Request.Builder()
                        .url("https://raw.githubusercontent.com/LiveBench/livebench.github.io/main/public/$tableFile")
                        .get().build()
                    client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) error("HTTP ${resp.code}")
                        resp.body?.string().orEmpty()
                    }
                }
                val catDef = async {
                    runCatching {
                        val req = Request.Builder()
                            .url("https://raw.githubusercontent.com/LiveBench/livebench.github.io/main/public/$catFile")
                            .get().build()
                        client.newCall(req).execute().use { resp ->
                            if (resp.isSuccessful) {
                                parseLiveBenchCategories(resp.body?.string().orEmpty())
                            } else null
                        }
                    }.getOrNull()
                }
                catDef.await()?.let { if (it.isNotEmpty()) cachedLiveBenchCategories = it }
                csvDef.await()
            }
        }

        private fun parseLiveBenchCategories(raw: String): Map<CapabilityCategory, List<String>> {
            val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return defaultLiveBenchCategories()
            val out = LinkedHashMap<CapabilityCategory, List<String>>()
            for ((k, v) in obj) {
                val cols = (v as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
                if (cols.isEmpty()) continue
                val cat = when (k.lowercase()) {
                    "reasoning" -> CapabilityCategory.LOGICAL_REASONING
                    "coding" -> CapabilityCategory.CODING
                    "agentic coding" -> CapabilityCategory.AGENTIC
                    "mathematics" -> CapabilityCategory.MATHEMATICS
                    "data analysis" -> CapabilityCategory.DATA_ANALYSIS
                    "language" -> CapabilityCategory.MULTILINGUAL
                    "if" -> CapabilityCategory.INSTRUCTION_FOLLOWING
                    else -> continue
                }
                out[cat] = cols
            }
            return out
        }
    }

    /** 3. Hugging Face Open LLM Leaderboard v2: 3 parallel pages (top 300 rows). */
    private inner class HuggingFaceLeaderboardAdapter : BenchmarkSourceAdapter {
        override val sourceId = EvidenceSource.EXTERNAL_HUGGINGFACE.name
        override val displayName = "Hugging Face Open LLM Leaderboard"

        override suspend fun collect(
            knownModels: List<Pair<String, List<String>>>,
            nowEpochMs: Long
        ): SourceCollectionOutcome {
            val rowsList = if (cachedHfRows.isNotEmpty() && (nowEpochMs - lastRefreshEpochMs) < FEED_TTL_MS) {
                cachedHfRows
            } else {
                coroutineScope {
                    listOf(0, 100, 200).map { offset ->
                        async {
                            runCatching {
                                val url = "https://datasets-server.huggingface.co/rows" +
                                    "?dataset=open-llm-leaderboard%2Fcontents&config=default&split=train&offset=$offset&length=100"
                                val req = Request.Builder().url(url).get().build()
                                client.newCall(req).execute().use { resp ->
                                    if (!resp.isSuccessful) emptyList()
                                    else {
                                        val arr = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject["rows"] as? JsonArray
                                        arr?.mapNotNull { (it as? JsonObject)?.get("row") as? JsonObject }.orEmpty()
                                    }
                                }
                            }.getOrDefault(emptyList())
                        }
                    }.awaitAll().flatten()
                }.also { if (it.isNotEmpty()) cachedHfRows = it }
            }

            if (rowsList.isEmpty()) return SourceCollectionOutcome(sourceId, error = "No rows returned from Hugging Face")
            val records = mutableListOf<ExternalBenchmarkRecord>()

            for (row in rowsList) {
                val modelName = row["fullname"]?.jsonPrimitive?.contentOrNull
                    ?: row["Model"]?.jsonPrimitive?.contentOrNull ?: continue
                val matched = knownModels.filter { (cid, aliases) ->
                    ModelCanonicalizer.matchesExternalName(cid, aliases, modelName)
                }
                if (matched.isEmpty()) continue

                fun addMetric(key: String, benchName: String, cat: CapabilityCategory) {
                    val v = row[key]?.jsonPrimitive?.doubleOrNull ?: return
                    val normalized = if (v <= 1.0) v * 100.0 else v
                    for (m in matched) {
                        records += ExternalBenchmarkRecord(
                            id = "${sourceId}:${m.first}:${cat.name}",
                            canonicalModelId = m.first,
                            externalModelRef = modelName,
                            sourceName = sourceId,
                            benchmarkName = benchName,
                            category = cat,
                            rawScore = v,
                            rawScale = "0-100",
                            normalizedScore = normalized.coerceIn(0.0, 100.0),
                            benchmarkVersion = "open-llm-v2",
                            fetchedAtEpochMs = nowEpochMs
                        )
                    }
                }

                addMetric("IFEval Raw", "IFEval", CapabilityCategory.INSTRUCTION_FOLLOWING)
                addMetric("BBH Raw", "BBH", CapabilityCategory.LOGICAL_REASONING)
                addMetric("MATH Lvl 5 Raw", "MATH-Lvl5", CapabilityCategory.MATHEMATICS)
                addMetric("GPQA Raw", "GPQA", CapabilityCategory.SCIENTIFIC_REASONING)
                addMetric("MMLU-PRO Raw", "MMLU-Pro", CapabilityCategory.GENERAL_INTELLIGENCE)
                addMetric("MUSR Raw", "MuSR", CapabilityCategory.LONG_CONTEXT)
            }
            return SourceCollectionOutcome(sourceId = sourceId, records = records)
        }
    }

    /** 4. Optional Artificial Analysis API v2 (active ONLY if user supplied key). */
    private inner class ArtificialAnalysisOptionalAdapter : BenchmarkSourceAdapter {
        override val sourceId = EvidenceSource.EXTERNAL_ARTIFICIAL_ANALYSIS.name
        override val displayName = "Artificial Analysis"

        override suspend fun collect(
            knownModels: List<Pair<String, List<String>>>,
            nowEpochMs: Long
        ): SourceCollectionOutcome {
            val apiKey = credentials.get(CRED_ARTIFICIAL_ANALYSIS_KEY)?.trim()?.takeIf { it.isNotEmpty() }
                ?: return SourceCollectionOutcome(sourceId = sourceId)

            val req = Request.Builder()
                .url("https://artificialanalysis.ai/api/v2/data/llms/models")
                .header("x-api-key", apiKey)
                .get()
                .build()
            val body = client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                resp.body?.string().orEmpty()
            }
            val data = json.parseToJsonElement(body).jsonObject["data"] as? JsonArray
                ?: return SourceCollectionOutcome(sourceId)
            val records = mutableListOf<ExternalBenchmarkRecord>()

            for (el in data) {
                val obj = el as? JsonObject ?: continue
                val slug = obj["slug"]?.jsonPrimitive?.contentOrNull
                    ?: obj["name"]?.jsonPrimitive?.contentOrNull ?: continue
                val matched = knownModels.filter { (cid, aliases) ->
                    ModelCanonicalizer.matchesExternalName(cid, aliases, slug)
                }
                if (matched.isEmpty()) continue
                val evals = obj["evaluations"] as? JsonObject ?: continue

                fun addAa(field: String, bench: String, cat: CapabilityCategory) {
                    val v = evals[field]?.jsonPrimitive?.doubleOrNull ?: return
                    val norm = if (v <= 1.0) v * 100.0 else v
                    for (m in matched) {
                        records += ExternalBenchmarkRecord(
                            id = "${sourceId}:${m.first}:${cat.name}",
                            canonicalModelId = m.first,
                            externalModelRef = slug,
                            sourceName = sourceId,
                            benchmarkName = bench,
                            category = cat,
                            rawScore = v,
                            rawScale = "index-100",
                            normalizedScore = norm.coerceIn(0.0, 100.0),
                            benchmarkVersion = "aa-v2",
                            fetchedAtEpochMs = nowEpochMs
                        )
                    }
                }

                addAa("artificial_analysis_intelligence_index", "AA Intelligence", CapabilityCategory.GENERAL_INTELLIGENCE)
                addAa("artificial_analysis_coding_index", "AA Coding", CapabilityCategory.CODING)
                addAa("artificial_analysis_math_index", "AA Math", CapabilityCategory.MATHEMATICS)
            }
            return SourceCollectionOutcome(sourceId = sourceId, records = records)
        }
    }

    private fun defaultLiveBenchCategories(): Map<CapabilityCategory, List<String>> = mapOf(
        CapabilityCategory.LOGICAL_REASONING to listOf("theory_of_mind", "zebra_puzzle", "spatial", "logic_with_navigation"),
        CapabilityCategory.CODING to listOf("code_generation", "code_completion"),
        CapabilityCategory.AGENTIC to listOf("javascript", "typescript", "python"),
        CapabilityCategory.MATHEMATICS to listOf("AMPS_Hard", "integrals_with_game", "math_comp", "olympiad"),
        CapabilityCategory.DATA_ANALYSIS to listOf("consecutive_events", "tablejoin", "tablereformat"),
        CapabilityCategory.MULTILINGUAL to listOf("connections", "plot_unscrambling", "typos"),
        CapabilityCategory.INSTRUCTION_FOLLOWING to listOf("paraphrase", "simplify", "story_generation", "summarize")
    )

    companion object {
        const val CRED_ARTIFICIAL_ANALYSIS_KEY = "artificial_analysis_api_key"
        private const val FEED_TTL_MS = 6L * 3_600_000L
    }
}
