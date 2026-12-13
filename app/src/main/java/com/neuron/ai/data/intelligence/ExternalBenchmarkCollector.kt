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
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Pluggable external benchmark collector (§5).
 *
 * Queries only official public JSON APIs / documented open datasets cleanly:
 * - Hugging Face Open LLM Leaderboard v2 public Datasets Server API
 * - OpenRouter public `/api/v1/models` metadata & pricing API (metadata only, no invented scores)
 * - Optional Artificial Analysis API v2 (only when user supplies API key in [SecureCredentialStore])
 *
 * Preserves raw scores, versions, and provenance; marks stale/conflicting evidence; NEVER
 * overwrites verified internal lab benchmark results.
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
    val pricingInputPer1M: Double? = null,
    val pricingOutputPer1M: Double? = null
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
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    private val adapters: MutableList<BenchmarkSourceAdapter> = mutableListOf(
        OpenRouterPublicMetadataAdapter(),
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
        val sourceErrors: Map<String, String>,
        val durationMs: Long
    )

    suspend fun collectAll(): CollectionSummary = withContext(dispatchers.io) {
        val started = System.currentTimeMillis()
        val snapshot = intelligenceRepository.modelsSnapshot.value
        val known = snapshot.map { it.identity.canonicalId to it.identity.aliases }.distinctBy { it.first }
        if (known.isEmpty()) {
            return@withContext CollectionSummary(0, 0, emptyMap(), 0L)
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

        val allRecords = mutableListOf<ExternalBenchmarkRecord>()
        val allPatches = mutableListOf<EndpointMetadataPatch>()
        val errors = linkedMapOf<String, String>()

        for (outcome in outcomes) {
            if (outcome.error != null) {
                errors[outcome.sourceId] = outcome.error
                logger.w("ExtBench", "${outcome.sourceId}: ${outcome.error}")
            }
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
            sourceErrors = errors,
            durationMs = System.currentTimeMillis() - started
        )
    }

    internal fun flagConflictsAndStaleness(
        records: List<ExternalBenchmarkRecord>,
        nowEpochMs: Long
    ): List<ExternalBenchmarkRecord> {
        val staleCutoffMs = 90L * 86_400_000L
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

    /** Official OpenRouter public models API: context window + pricing only (no fake scores). */
    private inner class OpenRouterPublicMetadataAdapter : BenchmarkSourceAdapter {
        override val sourceId = EvidenceSource.EXTERNAL_OPENROUTER_METADATA.name
        override val displayName = "OpenRouter Public Catalog"

        override suspend fun collect(
            knownModels: List<Pair<String, List<String>>>,
            nowEpochMs: Long
        ): SourceCollectionOutcome {
            val req = Request.Builder().url("https://openrouter.ai/api/v1/models").get().build()
            val body = client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                resp.body?.string().orEmpty()
            }
            val root = json.parseToJsonElement(body).jsonObject
            val data = root["data"] as? JsonArray ?: return SourceCollectionOutcome(sourceId)
            val patches = mutableListOf<EndpointMetadataPatch>()

            for (el in data) {
                val obj = el as? JsonObject ?: continue
                val remoteId = obj["id"]?.jsonPrimitive?.contentOrNull ?: continue
                val matched = knownModels.firstOrNull { (cid, aliases) ->
                    ModelCanonicalizer.matchesExternalName(cid, aliases, remoteId)
                } ?: continue

                val ctx = obj["context_length"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
                val pricing = obj["pricing"] as? JsonObject
                val pIn = pricing?.get("prompt")?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()?.let { it * 1_000_000.0 }
                val pOut = pricing?.get("completion")?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()?.let { it * 1_000_000.0 }
                if (ctx != null || pIn != null || pOut != null) {
                    patches += EndpointMetadataPatch(
                        canonicalModelId = matched.first,
                        contextWindowTokens = ctx,
                        pricingInputPer1M = pIn,
                        pricingOutputPer1M = pOut
                    )
                }
            }
            return SourceCollectionOutcome(sourceId = sourceId, metadataUpdates = patches)
        }
    }

    /** Official Hugging Face Open LLM Leaderboard Datasets Server JSON API. */
    private inner class HuggingFaceLeaderboardAdapter : BenchmarkSourceAdapter {
        override val sourceId = EvidenceSource.EXTERNAL_HUGGINGFACE.name
        override val displayName = "Hugging Face Open LLM Leaderboard"

        override suspend fun collect(
            knownModels: List<Pair<String, List<String>>>,
            nowEpochMs: Long
        ): SourceCollectionOutcome {
            val url = "https://datasets-server.huggingface.co/rows" +
                "?dataset=open-llm-leaderboard%2Fcontents&config=default&split=train&offset=0&length=100"
            val req = Request.Builder().url(url).get().build()
            val body = client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                resp.body?.string().orEmpty()
            }
            val root = json.parseToJsonElement(body).jsonObject
            val rows = root["rows"] as? JsonArray ?: return SourceCollectionOutcome(sourceId)
            val records = mutableListOf<ExternalBenchmarkRecord>()

            for (rowEl in rows) {
                val row = (rowEl as? JsonObject)?.get("row") as? JsonObject ?: continue
                val modelName = row["fullname"]?.jsonPrimitive?.contentOrNull
                    ?: row["Model"]?.jsonPrimitive?.contentOrNull ?: continue
                val matched = knownModels.firstOrNull { (cid, aliases) ->
                    ModelCanonicalizer.matchesExternalName(cid, aliases, modelName)
                } ?: continue

                fun addMetric(key: String, benchName: String, cat: CapabilityCategory) {
                    val v = row[key]?.jsonPrimitive?.doubleOrNull ?: return
                    val normalized = if (v <= 1.0) v * 100.0 else v
                    records += ExternalBenchmarkRecord(
                        id = "${sourceId}:${matched.first}:${cat.name}",
                        canonicalModelId = matched.first,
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

                addMetric("IFEval Raw", "IFEval", CapabilityCategory.INSTRUCTION_FOLLOWING)
                addMetric("BBH Raw", "BBH", CapabilityCategory.LOGICAL_REASONING)
                addMetric("MATH Lvl 5 Raw", "MATH-Lvl5", CapabilityCategory.MATHEMATICS)
                addMetric("GPQA Raw", "GPQA", CapabilityCategory.SCIENTIFIC_REASONING)
                addMetric("MMLU-PRO Raw", "MMLU-Pro", CapabilityCategory.GENERAL_INTELLIGENCE)
            }
            return SourceCollectionOutcome(sourceId = sourceId, records = records)
        }
    }

    /** Optional Artificial Analysis API adapter — runs ONLY if user supplied a credential. */
    private inner class ArtificialAnalysisOptionalAdapter : BenchmarkSourceAdapter {
        override val sourceId = EvidenceSource.EXTERNAL_ARTIFICIAL_ANALYSIS.name
        override val displayName = "Artificial Analysis"

        override suspend fun collect(
            knownModels: List<Pair<String, List<String>>>,
            nowEpochMs: Long
        ): SourceCollectionOutcome {
            val apiKey = credentials.get(CRED_ARTIFICIAL_ANALYSIS_KEY)?.trim()?.takeIf { it.isNotEmpty() }
                ?: return SourceCollectionOutcome(sourceId = sourceId) // Not configured — skip without error

            val req = Request.Builder()
                .url("https://artificialanalysis.ai/api/v2/data/llms/models")
                .header("x-api-key", apiKey)
                .get()
                .build()
            val body = client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                resp.body?.string().orEmpty()
            }
            val root = json.parseToJsonElement(body).jsonObject
            val data = root["data"] as? JsonArray ?: return SourceCollectionOutcome(sourceId)
            val records = mutableListOf<ExternalBenchmarkRecord>()

            for (el in data) {
                val obj = el as? JsonObject ?: continue
                val slug = obj["slug"]?.jsonPrimitive?.contentOrNull
                    ?: obj["name"]?.jsonPrimitive?.contentOrNull ?: continue
                val matched = knownModels.firstOrNull { (cid, aliases) ->
                    ModelCanonicalizer.matchesExternalName(cid, aliases, slug)
                } ?: continue
                val evals = obj["evaluations"] as? JsonObject ?: continue

                fun addAa(field: String, bench: String, cat: CapabilityCategory) {
                    val v = evals[field]?.jsonPrimitive?.doubleOrNull ?: return
                    val norm = if (v <= 1.0) v * 100.0 else v
                    records += ExternalBenchmarkRecord(
                        id = "${sourceId}:${matched.first}:${cat.name}",
                        canonicalModelId = matched.first,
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

                addAa("artificial_analysis_intelligence_index", "AA Intelligence Index", CapabilityCategory.GENERAL_INTELLIGENCE)
                addAa("artificial_analysis_coding_index", "AA Coding Index", CapabilityCategory.CODING)
                addAa("artificial_analysis_math_index", "AA Math Index", CapabilityCategory.MATHEMATICS)
            }
            return SourceCollectionOutcome(sourceId = sourceId, records = records)
        }
    }

    companion object {
        const val CRED_ARTIFICIAL_ANALYSIS_KEY = "artificial_analysis_api_key"
    }
}
