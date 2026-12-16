package com.neuron.ai.core.intelligence

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

@Serializable
enum class SemanticRouterTokenizerType {
    NONE,
    UNIGRAM,
    WORDPIECE
}

/**
 * Supported lightweight on-device semantic routing & embedding models.
 * Every HuggingFace URL points to real quantized ONNX weights and tokenizer JSON verified for Android ONNX Runtime.
 */
@Serializable
enum class SemanticRouterModelId(
    val id: String,
    val displayName: String,
    val shortBadge: String,
    val description: String,
    val repoId: String,
    val onnxUrl: String,
    val tokenizerUrl: String,
    val approxSizeBytes: Long,
    val embeddingDim: Int,
    val maxSeqLen: Int,
    val tokenizerType: SemanticRouterTokenizerType,
    val queryPrefix: String,
    val passagePrefix: String
) {
    MULTILINGUAL_E5_SMALL(
        id = "multilingual-e5-small",
        displayName = "Multilingual E5-Small",
        shortBadge = "Hinglish + 100 langs",
        description = "INT8 ONNX semantic classifier & embedder. Understands Hindi, Hinglish, English, code & negation accurately.",
        repoId = "Xenova/multilingual-e5-small",
        onnxUrl = "https://huggingface.co/Xenova/multilingual-e5-small/resolve/main/onnx/model_quantized.onnx",
        tokenizerUrl = "https://huggingface.co/Xenova/multilingual-e5-small/resolve/main/tokenizer.json",
        approxSizeBytes = 118_300_000L,
        embeddingDim = 384,
        maxSeqLen = 128,
        tokenizerType = SemanticRouterTokenizerType.UNIGRAM,
        queryPrefix = "query: ",
        passagePrefix = "passage: "
    ),
    ALL_MINILM_L6_V2(
        id = "all-MiniLM-L6-v2",
        displayName = "All-MiniLM-L6-v2",
        shortBadge = "Balanced 22 MB",
        description = "Fast INT8 MiniLM transformer for English, technical queries, and low-latency prompt routing.",
        repoId = "Xenova/all-MiniLM-L6-v2",
        onnxUrl = "https://huggingface.co/Xenova/all-MiniLM-L6-v2/resolve/main/onnx/model_quantized.onnx",
        tokenizerUrl = "https://huggingface.co/Xenova/all-MiniLM-L6-v2/resolve/main/tokenizer.json",
        approxSizeBytes = 23_000_000L,
        embeddingDim = 384,
        maxSeqLen = 128,
        tokenizerType = SemanticRouterTokenizerType.WORDPIECE,
        queryPrefix = "",
        passagePrefix = ""
    ),
    BGE_MICRO_V2(
        id = "bge-micro-v2",
        displayName = "BGE-Micro-v2",
        shortBadge = "Ultra-Light 17 MB",
        description = "Tiny INT8 semantic model optimized for low-RAM devices and ultra-fast routing.",
        repoId = "TaylorAI/bge-micro-v2",
        onnxUrl = "https://huggingface.co/TaylorAI/bge-micro-v2/resolve/main/onnx/model_quantized.onnx",
        tokenizerUrl = "https://huggingface.co/TaylorAI/bge-micro-v2/resolve/main/tokenizer.json",
        approxSizeBytes = 17_400_000L,
        embeddingDim = 384,
        maxSeqLen = 128,
        tokenizerType = SemanticRouterTokenizerType.WORDPIECE,
        queryPrefix = "",
        passagePrefix = ""
    ),
    FAST_SUBWORD_ONLY(
        id = "fast-subword-only",
        displayName = "Built-in Subword Router",
        shortBadge = "0 MB · Instant",
        description = "Zero-download pure-Kotlin hashed n-gram & prototype vector matcher (<1 ms).",
        repoId = "",
        onnxUrl = "",
        tokenizerUrl = "",
        approxSizeBytes = 0L,
        embeddingDim = 128,
        maxSeqLen = 128,
        tokenizerType = SemanticRouterTokenizerType.NONE,
        queryPrefix = "",
        passagePrefix = ""
    );

    val isDownloadableOnnx: Boolean get() = onnxUrl.isNotBlank() && tokenizerUrl.isNotBlank()
}

enum class SemanticEngineState {
    READY_ONNX,
    DOWNLOADING,
    DOWNLOADED_IDLE,
    FALLBACK_SUBWORD,
    ERROR
}

data class SemanticRouterStatus(
    val state: SemanticEngineState = SemanticEngineState.FALLBACK_SUBWORD,
    val selectedModel: SemanticRouterModelId = SemanticRouterModelId.MULTILINGUAL_E5_SMALL,
    val downloadedModels: Set<SemanticRouterModelId> = emptySet(),
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val downloadStage: String = "",
    val anchorCount: Int = 0,
    val overrideCount: Int = 0,
    val lastLatencyMs: Long = 0L,
    val lastEngineSource: String = "subword-hash",
    val errorMessage: String? = null
) {
    val progressFraction: Float
        get() = if (totalBytes > 0L) (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

data class SemanticRouterClassification(
    val category: TaskCategory,
    val complexity: TaskComplexity,
    val complexityScore: Double,
    val reasoningNeed: Double,
    val codingNeed: Double,
    val agenticNeed: Double,
    val confidence: Double,
    val contextWeightUsed: Double,
    val matchedAnchorPreview: String,
    val engineSource: String,
    val latencyMs: Long,
    val promptEmbedding: FloatArray? = null
)

data class UserOverrideCentroid(
    val modelKey: String,
    val embedding: FloatArray,
    val sampleCount: Int,
    val updatedAtEpochMs: Long
)

data class SemanticModelDiskInfo(
    val modelId: SemanticRouterModelId,
    val onnxExists: Boolean,
    val onnxBytes: Long,
    val tokenizerExists: Boolean,
    val tokenizerBytes: Long,
    val anchorsCacheExists: Boolean,
    val isCurrentlyLoaded: Boolean
)

data class SemanticDiagnosticReport(
    val status: SemanticRouterStatus,
    val diskModels: List<SemanticModelDiskInfo>,
    val vocabSizeLoaded: Int?,
    val embeddingCacheSize: Int,
    val lastLoadError: String?
)

/**
 * Pure abstraction implemented by `OnnxSemanticRouterEngine` on Android
 * and `PureSubwordSemanticRouterEngine` in JVM tests / fallback mode.
 */
interface SemanticRouterEngine {
    val status: StateFlow<SemanticRouterStatus>

    suspend fun warmUp(): Boolean

    suspend fun embed(text: String, isPassage: Boolean = false): FloatArray?

    suspend fun classify(
        prompt: String,
        conversationContext: String? = null,
        preference: RoutingPreferenceConfig = RoutingPreferenceConfig()
    ): SemanticRouterClassification?

    /**
     * Computes semantic cosine similarity `[0.0 .. 1.0]` between [query] and each
     * `(id, content)` passage for context reconstruction & memory search.
     */
    suspend fun rankPassages(
        query: String,
        candidates: List<Pair<String, String>>
    ): Map<String, Double>

    /**
     * Computes additive candidate score adjustments `[-6.0 .. +14.0]` from
     * locally learned user model overrides for similar prompt embeddings.
     */
    suspend fun overrideScoreAdjustments(
        promptEmbedding: FloatArray?,
        candidateKeys: List<String>
    ): Map<String, Double>

    fun recordUserOverride(prompt: String, preferredModelKey: String, conversationContext: String? = null)

    fun clearLearnedOverrides()

    suspend fun downloadModel(modelId: SemanticRouterModelId): Result<Unit>

    suspend fun deleteModel(modelId: SemanticRouterModelId)

    suspend fun inspectDiagnostics(): SemanticDiagnosticReport = SemanticDiagnosticReport(
        status = status.value,
        diskModels = emptyList(),
        vocabSizeLoaded = null,
        embeddingCacheSize = 0,
        lastLoadError = status.value.errorMessage
    )
}

/**
 * Lightweight pure-Kotlin implementation used in unit tests and as zero-overhead
 * fallback whenever ONNX weights are not yet downloaded.
 */
class PureSubwordSemanticRouterEngine : SemanticRouterEngine {
    private val _status = MutableStateFlow(
        SemanticRouterStatus(
            state = SemanticEngineState.FALLBACK_SUBWORD,
            selectedModel = SemanticRouterModelId.FAST_SUBWORD_ONLY,
            anchorCount = SemanticPrototypeBank.ANCHORS.size,
            lastEngineSource = "subword-hash"
        )
    )
    override val status: StateFlow<SemanticRouterStatus> = _status

    private val overrides = java.util.concurrent.ConcurrentHashMap<String, UserOverrideCentroid>()
    private val anchorVectors: List<Pair<SemanticAnchorSpec, FloatArray>> by lazy {
        SemanticPrototypeBank.ANCHORS.map { it to PureSubwordHashEmbedder.embed(it.text) }
    }

    override suspend fun warmUp(): Boolean = true

    override suspend fun embed(text: String, isPassage: Boolean): FloatArray =
        PureSubwordHashEmbedder.embed(text)

    override suspend fun classify(
        prompt: String,
        conversationContext: String?,
        preference: RoutingPreferenceConfig
    ): SemanticRouterClassification? {
        val startedNs = System.nanoTime()
        val promptVec = PureSubwordHashEmbedder.embed(prompt)
        val isShortFollowUp = SemanticPrototypeBank.isAnaphoricFollowUp(prompt)
        val ctxWeight = when {
            !preference.contextAwareRoutingEnabled || conversationContext.isNullOrBlank() -> 0.0
            isShortFollowUp -> 0.48
            else -> 0.22
        }
        val blended = if (ctxWeight > 0.0 && !conversationContext.isNullOrBlank()) {
            val ctxVec = PureSubwordHashEmbedder.embed(conversationContext)
            SemanticVectorMath.blendNormalized(promptVec, ctxVec, 1.0 - ctxWeight, ctxWeight)
        } else {
            promptVec
        }
        val elapsedMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(0L)
        val result = SemanticPrototypeBank.classifyFromEmbedding(
            embedding = blended,
            rawPrompt = prompt,
            anchors = anchorVectors,
            contextWeightUsed = ctxWeight,
            engineSource = if (ctxWeight > 0.0) "subword+context" else "subword-hash",
            latencyMs = elapsedMs
        )
        _status.value = _status.value.copy(
            lastLatencyMs = elapsedMs,
            lastEngineSource = result.engineSource
        )
        return result
    }

    override suspend fun rankPassages(
        query: String,
        candidates: List<Pair<String, String>>
    ): Map<String, Double> {
        if (query.isBlank() || candidates.isEmpty()) return emptyMap()
        val qVec = PureSubwordHashEmbedder.embed(query)
        return candidates.associate { (id, content) ->
            val sim = SemanticVectorMath.cosine(qVec, PureSubwordHashEmbedder.embed(content.take(800)))
            id to sim.coerceIn(0.0, 1.0)
        }
    }

    override suspend fun overrideScoreAdjustments(
        promptEmbedding: FloatArray?,
        candidateKeys: List<String>
    ): Map<String, Double> {
        if (promptEmbedding == null || overrides.isEmpty()) return emptyMap()
        return buildMap {
            for (key in candidateKeys) {
                val centroid = overrides[key] ?: continue
                val sim = SemanticVectorMath.cosine(promptEmbedding, centroid.embedding)
                if (sim >= 0.45) {
                    val weight = (sim - 0.45) * 20.0 * (centroid.sampleCount.coerceAtMost(5) / 3.0).coerceAtLeast(0.6)
                    put(key, weight.coerceIn(0.0, 12.0))
                }
            }
        }
    }

    override fun recordUserOverride(prompt: String, preferredModelKey: String, conversationContext: String?) {
        val vec = PureSubwordHashEmbedder.embed(
            if (!conversationContext.isNullOrBlank() && SemanticPrototypeBank.isAnaphoricFollowUp(prompt)) {
                "$conversationContext\n$prompt"
            } else prompt
        )
        overrides.compute(preferredModelKey) { _, existing ->
            if (existing == null) {
                UserOverrideCentroid(preferredModelKey, vec, 1, System.currentTimeMillis())
            } else {
                val n = existing.sampleCount + 1
                val updated = SemanticVectorMath.blendNormalized(existing.embedding, vec, (n - 1.0) / n, 1.0 / n)
                existing.copy(embedding = updated, sampleCount = n, updatedAtEpochMs = System.currentTimeMillis())
            }
        }
        _status.value = _status.value.copy(overrideCount = overrides.size)
    }

    override fun clearLearnedOverrides() {
        overrides.clear()
        _status.value = _status.value.copy(overrideCount = 0)
    }

    override suspend fun downloadModel(modelId: SemanticRouterModelId): Result<Unit> =
        Result.failure(UnsupportedOperationException("On-device download requires Android OnnxSemanticRouterEngine"))

    override suspend fun deleteModel(modelId: SemanticRouterModelId) = Unit
}
