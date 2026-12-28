package com.neuron.ai.data.intelligence

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.ComponentCallbacks2
import android.content.Context
import android.util.LruCache
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.log.Logger
import com.neuron.ai.core.intelligence.RoutingPreferenceConfig
import com.neuron.ai.core.intelligence.SemanticAnchorSpec
import com.neuron.ai.core.intelligence.SemanticDiagnosticReport
import com.neuron.ai.core.intelligence.SemanticEngineState
import com.neuron.ai.core.intelligence.SemanticModelDiskInfo
import com.neuron.ai.core.intelligence.SemanticPrototypeBank
import com.neuron.ai.core.intelligence.SemanticRouterClassification
import com.neuron.ai.core.intelligence.SemanticRouterEngine
import com.neuron.ai.core.intelligence.SemanticRouterModelId
import com.neuron.ai.core.intelligence.SemanticRouterStatus
import com.neuron.ai.core.intelligence.SemanticVectorMath
import com.neuron.ai.core.intelligence.UserOverrideCentroid
import com.neuron.ai.core.settings.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.nio.LongBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Production Android ONNX Runtime semantic routing & embedding engine.
 *
 * Powers:
 * 1. Multilingual (Hindi / Hinglish / English / Code) zero-token prompt classification (< 15 ms).
 * 2. Context-aware vector blending with recent conversation turns & active errors.
 * 3. Hybrid semantic passage ranking reused by `ContextReconstructionEngine` & memory recall.
 * 4. Personal override centroid learning (on-device private adaptation).
 *
 * Falls back transparently to [com.neuron.ai.core.intelligence.PureSubwordHashEmbedder]
 * until ONNX weights are downloaded or when `FAST_SUBWORD_ONLY` is selected.
 */
class OnnxSemanticRouterEngine(
    private val context: Context,
    private val httpClient: OkHttpClient,
    private val settingsRepository: SettingsRepository,
    private val dispatchers: DispatcherProvider,
    private val logger: Logger
) : SemanticRouterEngine {

    @Serializable
    private data class CachedAnchorTable(
        val modelId: String,
        val dim: Int,
        val version: Int,
        val vectors: Map<String, List<Float>>
    )

    @Serializable
    private data class StoredOverrideDto(
        val modelKey: String,
        val vector: List<Float>,
        val sampleCount: Int,
        val updatedAtEpochMs: Long
    )

    private data class LoadedOnnxBundle(
        val modelId: SemanticRouterModelId,
        val session: OrtSession,
        val tokenizer: HfTokenizer,
        val anchors: List<Pair<SemanticAnchorSpec, FloatArray>>
    )

    private val engineScope = CoroutineScope(SupervisorJob() + dispatchers.io)
    private val json = Json { ignoreUnknownKeys = true }
    private val loadMutex = Mutex()
    private val inferMutex = Mutex()

    private val rootDir: File by lazy {
        File(context.filesDir, "semantic_router").apply { mkdirs() }
    }
    private val overridesFile: File by lazy { File(rootDir, "user_overrides.json") }

    private val embeddingCache = LruCache<String, FloatArray>(192)
    private val subwordAnchors: List<Pair<SemanticAnchorSpec, FloatArray>> by lazy {
        SemanticPrototypeBank.ANCHORS.map {
            it to com.neuron.ai.core.intelligence.PureSubwordHashEmbedder.embed(it.text)
        }
    }
    private val overrides = ConcurrentHashMap<String, UserOverrideCentroid>()

    @Volatile
    private var loadedBundle: LoadedOnnxBundle? = null
    @Volatile
    private var lastLoadErrorDetail: String? = null
    private var ortEnv: OrtEnvironment? = null

    private val _status = MutableStateFlow(
        SemanticRouterStatus(
            state = SemanticEngineState.FALLBACK_SUBWORD,
            selectedModel = SemanticRouterModelId.MULTILINGUAL_E5_SMALL,
            downloadedModels = scanDownloadedModels(),
            anchorCount = SemanticPrototypeBank.ANCHORS.size,
            lastEngineSource = "subword-hash"
        )
    )
    override val status: StateFlow<SemanticRouterStatus> = _status.asStateFlow()

    init {
        engineScope.launch {
            loadPersistedOverrides()
            val pref = runCatching { settingsRepository.routingPreference.first() }.getOrNull()
                ?: RoutingPreferenceConfig()
            refreshDownloadedState(pref.semanticRouterModelId)
        }
    }

    private fun modelDir(modelId: SemanticRouterModelId): File =
        File(rootDir, modelId.id).apply { mkdirs() }

    private fun onnxFile(modelId: SemanticRouterModelId): File =
        File(modelDir(modelId), "model_quantized.onnx")

    private fun tokenizerFile(modelId: SemanticRouterModelId): File =
        File(modelDir(modelId), "tokenizer.json")

    private fun anchorsCacheFile(modelId: SemanticRouterModelId): File =
        File(modelDir(modelId), "anchors_v4.json")

    private fun isModelDownloaded(modelId: SemanticRouterModelId): Boolean {
        if (!modelId.isDownloadableOnnx) return true
        val onnx = onnxFile(modelId)
        val tok = tokenizerFile(modelId)
        return onnx.exists() && onnx.length() > 1_000_000L && tok.exists() && tok.length() > 10_000L
    }

    private fun scanDownloadedModels(): Set<SemanticRouterModelId> =
        SemanticRouterModelId.entries.filter { it.isDownloadableOnnx && isModelDownloaded(it) }.toSet()

    private fun refreshDownloadedState(selected: SemanticRouterModelId) {
        val downloaded = scanDownloadedModels()
        val bundle = loadedBundle
        val newState = when {
            bundle != null && bundle.modelId == selected -> SemanticEngineState.READY_ONNX
            selected.isDownloadableOnnx && selected in downloaded -> SemanticEngineState.DOWNLOADED_IDLE
            else -> SemanticEngineState.FALLBACK_SUBWORD
        }
        _status.value = _status.value.copy(
            state = newState,
            selectedModel = selected,
            downloadedModels = downloaded,
            overrideCount = overrides.size,
            lastEngineSource = if (newState == SemanticEngineState.READY_ONNX) "onnx:${selected.id}" else "subword-hash"
        )
    }

    override suspend fun warmUp(): Boolean = withContext(dispatchers.io) {
        val pref = runCatching { settingsRepository.routingPreference.first() }.getOrNull()
            ?: RoutingPreferenceConfig()
        if (!pref.semanticRouterEnabled || !pref.semanticRouterModelId.isDownloadableOnnx) {
            refreshDownloadedState(pref.semanticRouterModelId)
            return@withContext false
        }
        ensureBundleLoaded(pref.semanticRouterModelId) != null
    }

    private suspend fun ensureBundleLoaded(modelId: SemanticRouterModelId): LoadedOnnxBundle? {
        if (!modelId.isDownloadableOnnx || !isModelDownloaded(modelId)) {
            return null
        }
        loadedBundle?.let { existing ->
            if (existing.modelId == modelId) return existing
        }
        return loadMutex.withLock {
            loadedBundle?.let { existing ->
                if (existing.modelId == modelId) return@withLock existing
            }
            val started = System.currentTimeMillis()
            val env = ortEnv ?: OrtEnvironment.getEnvironment().also { ortEnv = it }
            runCatching {
                inferMutex.withLock {
                    loadedBundle?.let { old ->
                        runCatching { old.session.close() }
                        loadedBundle = null
                    }
                }

                val opts = OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(2)
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                }
                val session = env.createSession(onnxFile(modelId).absolutePath, opts)
                val tokenizer = HfTokenizer.loadFromFile(tokenizerFile(modelId), modelId.tokenizerType)
                val anchors = loadOrBuildAnchors(modelId, session, tokenizer, env)

                val bundle = LoadedOnnxBundle(modelId, session, tokenizer, anchors)
                loadedBundle = bundle
                lastLoadErrorDetail = null
                embeddingCache.evictAll()

                _status.value = _status.value.copy(
                    state = SemanticEngineState.READY_ONNX,
                    selectedModel = modelId,
                    downloadedModels = scanDownloadedModels(),
                    anchorCount = anchors.size,
                    lastLatencyMs = System.currentTimeMillis() - started,
                    lastEngineSource = "onnx:${modelId.id}",
                    errorMessage = null
                )
                bundle
            }.onFailure { err ->
                val detail = "${err::class.simpleName}: ${err.message ?: "unknown"}".take(220)
                lastLoadErrorDetail = detail
                logger.w("OnnxSemanticRouter", "Failed to load ${modelId.id}: $detail", err)
                _status.value = _status.value.copy(
                    state = SemanticEngineState.ERROR,
                    selectedModel = modelId,
                    downloadedModels = scanDownloadedModels(),
                    errorMessage = detail
                )
            }.getOrNull()
        }
    }

    private suspend fun loadOrBuildAnchors(
        modelId: SemanticRouterModelId,
        session: OrtSession,
        tokenizer: HfTokenizer,
        env: OrtEnvironment
    ): List<Pair<SemanticAnchorSpec, FloatArray>> {
        val cacheFile = anchorsCacheFile(modelId)
        val anchorVersion = SemanticPrototypeBank.schemaDigest()
        if (cacheFile.exists()) {
            val cached = runCatching {
                json.decodeFromString<CachedAnchorTable>(cacheFile.readText())
            }.getOrNull()
            if (cached != null && cached.modelId == modelId.id && cached.version == anchorVersion) {
                val matched = SemanticPrototypeBank.ANCHORS.mapNotNull { spec ->
                    val vec = cached.vectors[spec.id]?.toFloatArray() ?: return@mapNotNull null
                    spec to vec
                }
                if (matched.size == SemanticPrototypeBank.ANCHORS.size) {
                    return matched
                }
            }
        }

        val computed = inferMutex.withLock {
            SemanticPrototypeBank.ANCHORS.map { spec ->
                val vec = runOnnxEmbeddingLocked(
                    session = session,
                    tokenizer = tokenizer,
                    env = env,
                    modelId = modelId,
                    text = "${modelId.passagePrefix}${spec.text}"
                )
                spec to vec
            }
        }
        runCatching {
            val dto = CachedAnchorTable(
                modelId = modelId.id,
                dim = modelId.embeddingDim,
                version = anchorVersion,
                vectors = computed.associate { (spec, vec) -> spec.id to vec.toList() }
            )
            cacheFile.writeText(json.encodeToString(dto))
        }
        return computed
    }

    override suspend fun embed(text: String, isPassage: Boolean): FloatArray? = withContext(dispatchers.io) {
        val clean = text.trim()
        if (clean.isEmpty()) return@withContext null
        val pref = runCatching { settingsRepository.routingPreference.first() }.getOrNull()
            ?: RoutingPreferenceConfig()
        val modelId = pref.semanticRouterModelId

        val bundle = if (pref.semanticRouterEnabled && modelId.isDownloadableOnnx && isModelDownloaded(modelId)) {
            ensureBundleLoaded(modelId)
        } else null

        if (bundle == null) {
            return@withContext com.neuron.ai.core.intelligence.PureSubwordHashEmbedder.embed(clean)
        }

        val prefixed = if (isPassage) "${modelId.passagePrefix}$clean" else "${modelId.queryPrefix}$clean"
        val cacheKey = "${modelId.id}|$prefixed"
        embeddingCache.get(cacheKey)?.let { return@withContext it }

        val env = ortEnv ?: return@withContext com.neuron.ai.core.intelligence.PureSubwordHashEmbedder.embed(clean)
        val vec = inferMutex.withLock {
            val activeBundle = loadedBundle?.takeIf { it.modelId == modelId } ?: return@withLock null
            runOnnxEmbeddingLocked(activeBundle.session, activeBundle.tokenizer, env, modelId, prefixed)
        } ?: return@withContext com.neuron.ai.core.intelligence.PureSubwordHashEmbedder.embed(clean)
        embeddingCache.put(cacheKey, vec)
        vec
    }

    private fun runOnnxEmbeddingLocked(
        session: OrtSession,
        tokenizer: HfTokenizer,
        env: OrtEnvironment,
        modelId: SemanticRouterModelId,
        text: String
    ): FloatArray {
        val encoded = tokenizer.encode(text, modelId.maxSeqLen)
        val shape = longArrayOf(1L, encoded.seqLen.toLong())
        val inputNames = session.inputNames
        val tensors = HashMap<String, OnnxTensor>(3)
        try {
            if ("input_ids" in inputNames) {
                tensors["input_ids"] = OnnxTensor.createTensor(env, LongBuffer.wrap(encoded.inputIds), shape)
            }
            if ("attention_mask" in inputNames) {
                tensors["attention_mask"] = OnnxTensor.createTensor(env, LongBuffer.wrap(encoded.attentionMask), shape)
            }
            if ("token_type_ids" in inputNames) {
                tensors["token_type_ids"] = OnnxTensor.createTensor(env, LongBuffer.wrap(encoded.tokenTypeIds), shape)
            }

            session.run(tensors).use { res ->
                val raw = res[0].value
                return extractMeanPooledEmbedding(raw, encoded.attentionMask)
            }
        } finally {
            tensors.values.forEach { runCatching { it.close() } }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun extractMeanPooledEmbedding(raw: Any?, attentionMask: LongArray): FloatArray {
        return when (raw) {
            is Array<*> -> {
                val first = raw.firstOrNull()
                if (first is FloatArray) {
                    // 2D sentence_embedding [1, dim]
                    SemanticVectorMath.l2Normalize(first.copyOf())
                } else if (first is Array<*>) {
                    // 3D last_hidden_state [1, seqLen, dim]
                    val seqMatrix = first as Array<FloatArray>
                    val seqLen = minOf(seqMatrix.size, attentionMask.size)
                    if (seqLen == 0) return FloatArray(0)
                    val dim = seqMatrix[0].size
                    val sum = DoubleArray(dim)
                    var maskSum = 0.0
                    for (t in 0 until seqLen) {
                        val m = attentionMask[t].toDouble()
                        if (m <= 0.0) continue
                        maskSum += m
                        val row = seqMatrix[t]
                        for (d in 0 until dim) {
                            sum[d] += row[d] * m
                        }
                    }
                    val denom = maskSum.coerceAtLeast(1.0)
                    val out = FloatArray(dim)
                    for (d in 0 until dim) out[d] = (sum[d] / denom).toFloat()
                    SemanticVectorMath.l2Normalize(out)
                } else FloatArray(0)
            }
            else -> FloatArray(0)
        }
    }

    override suspend fun classify(
        prompt: String,
        conversationContext: String?,
        preference: RoutingPreferenceConfig
    ): SemanticRouterClassification? = withContext(dispatchers.io) {
        if (!preference.semanticRouterEnabled) return@withContext null
        val startedNs = System.nanoTime()

        val modelId = preference.semanticRouterModelId
        val bundle = if (modelId.isDownloadableOnnx && isModelDownloaded(modelId)) {
            ensureBundleLoaded(modelId)
        } else null

        val isShortFollowUp = SemanticPrototypeBank.isAnaphoricFollowUp(prompt)
        val ctxWeight = when {
            !preference.contextAwareRoutingEnabled || conversationContext.isNullOrBlank() -> 0.0
            isShortFollowUp -> 0.34
            else -> 0.06
        }

        val (finalEmbedding, anchors, baseSource) = if (bundle != null) {
            val pVec = embedInternalCached(bundle, prompt.take(600), isPassage = false)
            val blended = if (ctxWeight > 0.0 && !conversationContext.isNullOrBlank()) {
                val cVec = embedInternalCached(bundle, conversationContext.take(700), isPassage = false)
                SemanticVectorMath.blendNormalized(pVec, cVec, 1.0 - ctxWeight, ctxWeight)
            } else {
                pVec
            }
            Triple(blended, bundle.anchors, "onnx:${bundle.modelId.id}")
        } else {
            val pVec = com.neuron.ai.core.intelligence.PureSubwordHashEmbedder.embed(prompt)
            val blended = if (ctxWeight > 0.0 && !conversationContext.isNullOrBlank()) {
                val cVec = com.neuron.ai.core.intelligence.PureSubwordHashEmbedder.embed(conversationContext)
                SemanticVectorMath.blendNormalized(pVec, cVec, 1.0 - ctxWeight, ctxWeight)
            } else {
                pVec
            }
            Triple(blended, subwordAnchors, "subword-hash")
        }

        val elapsedMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(0L)
        val fullSource = if (ctxWeight > 0.0) "$baseSource+context" else baseSource
        val classification = SemanticPrototypeBank.classifyFromEmbedding(
            embedding = finalEmbedding,
            rawPrompt = prompt,
            anchors = anchors,
            contextWeightUsed = ctxWeight,
            engineSource = fullSource,
            latencyMs = elapsedMs
        )

        _status.value = _status.value.copy(
            selectedModel = modelId,
            lastLatencyMs = elapsedMs,
            lastEngineSource = fullSource
        )
        classification
    }

    private suspend fun embedInternalCached(
        bundle: LoadedOnnxBundle,
        text: String,
        isPassage: Boolean
    ): FloatArray {
        val prefixed = if (isPassage) "${bundle.modelId.passagePrefix}$text" else "${bundle.modelId.queryPrefix}$text"
        val cacheKey = "${bundle.modelId.id}|$prefixed"
        embeddingCache.get(cacheKey)?.let { return it }
        val env = ortEnv ?: OrtEnvironment.getEnvironment().also { ortEnv = it }
        val vec = inferMutex.withLock {
            val activeBundle = loadedBundle?.takeIf { it === bundle }
                ?: return@withLock com.neuron.ai.core.intelligence.PureSubwordHashEmbedder.embed(text)
            runOnnxEmbeddingLocked(activeBundle.session, activeBundle.tokenizer, env, activeBundle.modelId, prefixed)
        }
        embeddingCache.put(cacheKey, vec)
        return vec
    }

    override suspend fun rankPassages(
        query: String,
        candidates: List<Pair<String, String>>
    ): Map<String, Double> = withContext(dispatchers.io) {
        if (query.isBlank() || candidates.isEmpty()) return@withContext emptyMap()
        val pref = runCatching { settingsRepository.routingPreference.first() }.getOrNull()
            ?: RoutingPreferenceConfig()
        val modelId = pref.semanticRouterModelId
        val bundle = if (pref.semanticMemorySearchEnabled && modelId.isDownloadableOnnx && isModelDownloaded(modelId)) {
            ensureBundleLoaded(modelId)
        } else null

        if (bundle == null) {
            val qVec = com.neuron.ai.core.intelligence.PureSubwordHashEmbedder.embed(query)
            return@withContext candidates.associate { (id, text) ->
                val pVec = com.neuron.ai.core.intelligence.PureSubwordHashEmbedder.embed(text.take(700))
                id to SemanticVectorMath.cosine(qVec, pVec).coerceIn(0.0, 1.0)
            }
        }

        val qVec = embedInternalCached(bundle, query.take(400), isPassage = false)
        // Rank top slice cleanly without stalling UI
        candidates.take(48).associate { (id, text) ->
            val pVec = embedInternalCached(bundle, text.take(500), isPassage = true)
            id to SemanticVectorMath.cosine(qVec, pVec).coerceIn(0.0, 1.0)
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
                if (centroid.embedding.size != promptEmbedding.size) continue
                val sim = SemanticVectorMath.cosine(promptEmbedding, centroid.embedding)
                if (sim >= 0.58) {
                    val scale = (centroid.sampleCount.coerceAtMost(6) / 3.0).coerceAtLeast(0.6)
                    val bonus = ((sim - 0.58) * 24.0 * scale).coerceIn(0.0, 12.0)
                    put(key, bonus)
                }
            }
        }
    }

    override fun recordUserOverride(prompt: String, preferredModelKey: String, conversationContext: String?) {
        engineScope.launch {
            val combinedText = if (!conversationContext.isNullOrBlank() && SemanticPrototypeBank.isAnaphoricFollowUp(prompt)) {
                "${conversationContext.take(250)}\n$prompt"
            } else {
                prompt.take(500)
            }
            val vec = embed(combinedText, isPassage = false) ?: return@launch
            overrides.compute(preferredModelKey) { _, existing ->
                if (existing == null || existing.embedding.size != vec.size) {
                    UserOverrideCentroid(preferredModelKey, vec, 1, System.currentTimeMillis())
                } else {
                    val n = existing.sampleCount + 1
                    val updated = SemanticVectorMath.blendNormalized(existing.embedding, vec, (n - 1.0) / n, 1.0 / n)
                    existing.copy(embedding = updated, sampleCount = n, updatedAtEpochMs = System.currentTimeMillis())
                }
            }
            persistOverrides()
            _status.value = _status.value.copy(overrideCount = overrides.size)
        }
    }

    override fun clearLearnedOverrides() {
        overrides.clear()
        runCatching { overridesFile.delete() }
        _status.value = _status.value.copy(overrideCount = 0)
    }

    override suspend fun downloadModel(modelId: SemanticRouterModelId): Result<Unit> = withContext(dispatchers.io) {
        if (!modelId.isDownloadableOnnx) {
            return@withContext Result.success(Unit)
        }
        val dlClient = httpClient.newBuilder()
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(180, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()

        runCatching {
            _status.value = _status.value.copy(
                state = SemanticEngineState.DOWNLOADING,
                selectedModel = modelId,
                downloadedBytes = 0L,
                totalBytes = modelId.approxSizeBytes,
                downloadStage = "Downloading tokenizer.json…",
                errorMessage = null
            )
            downloadSingleFile(dlClient, modelId.tokenizerUrl, tokenizerFile(modelId)) { _, _ -> }

            _status.value = _status.value.copy(
                downloadStage = "Downloading ${modelId.displayName} INT8 ONNX…"
            )
            downloadSingleFile(dlClient, modelId.onnxUrl, onnxFile(modelId)) { read, total ->
                val expectedTotal = if (total > 0L) total else modelId.approxSizeBytes
                _status.value = _status.value.copy(
                    state = SemanticEngineState.DOWNLOADING,
                    selectedModel = modelId,
                    downloadedBytes = read,
                    totalBytes = expectedTotal
                )
            }

            _status.value = _status.value.copy(
                downloadStage = "Warming ONNX session & building anchor cache…"
            )
            val currentPref = runCatching { settingsRepository.routingPreference.first() }.getOrNull()
                ?: RoutingPreferenceConfig()
            settingsRepository.setRoutingPreference(
                currentPref.copy(semanticRouterEnabled = true, semanticRouterModelId = modelId)
            )
            val bundle = ensureBundleLoaded(modelId)
                ?: error("Downloaded weights failed ONNX verification")
            if (bundle.anchors.isEmpty()) error("Failed to compute semantic anchors")
            Unit
        }.onFailure { err ->
            logger.w("OnnxSemanticRouter", "Download failed for ${modelId.id}: ${err.message}", err)
            _status.value = _status.value.copy(
                state = SemanticEngineState.ERROR,
                selectedModel = modelId,
                downloadedModels = scanDownloadedModels(),
                downloadStage = "",
                errorMessage = err.message ?: "Download failed"
            )
        }
    }

    private fun downloadSingleFile(
        client: OkHttpClient,
        url: String,
        target: File,
        onProgress: (Long, Long) -> Unit
    ) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        val req = Request.Builder().url(url).get().build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                error("HTTP ${resp.code} downloading ${target.name}")
            }
            val body = resp.body ?: error("Empty response downloading ${target.name}")
            val total = body.contentLength()
            body.byteStream().use { input ->
                tmp.outputStream().use { output ->
                    val buf = ByteArray(32 * 1024)
                    var readTotal = 0L
                    var lastEmit = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        readTotal += n
                        val now = System.currentTimeMillis()
                        if (now - lastEmit >= 120L) {
                            onProgress(readTotal, total)
                            lastEmit = now
                        }
                    }
                    output.flush()
                    onProgress(readTotal, total)
                }
            }
        }
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }

    override suspend fun deleteModel(modelId: SemanticRouterModelId) = withContext(dispatchers.io) {
        loadMutex.withLock {
            inferMutex.withLock {
                if (loadedBundle?.modelId == modelId) {
                    runCatching { loadedBundle?.session?.close() }
                    loadedBundle = null
                    embeddingCache.evictAll()
                }
            }
            runCatching { modelDir(modelId).deleteRecursively() }
            refreshDownloadedState(_status.value.selectedModel)
        }
    }

    fun trimMemory(level: Int) {
        embeddingCache.evictAll()
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
            level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE
        ) {
            engineScope.launch {
                close()
                refreshDownloadedState(_status.value.selectedModel)
            }
        }
    }

    suspend fun close() = withContext(dispatchers.io) {
        loadMutex.withLock {
            inferMutex.withLock {
                loadedBundle?.let { old ->
                    runCatching { old.session.close() }
                    loadedBundle = null
                }
                embeddingCache.evictAll()
            }
        }
    }

    override suspend fun inspectDiagnostics(): SemanticDiagnosticReport = withContext(dispatchers.io) {
        val loaded = loadedBundle
        val disk = SemanticRouterModelId.entries.filter { it.isDownloadableOnnx }.map { id ->
            val onnx = onnxFile(id)
            val tok = tokenizerFile(id)
            val anch = anchorsCacheFile(id)
            SemanticModelDiskInfo(
                modelId = id,
                onnxExists = onnx.exists(),
                onnxBytes = if (onnx.exists()) onnx.length() else 0L,
                tokenizerExists = tok.exists(),
                tokenizerBytes = if (tok.exists()) tok.length() else 0L,
                anchorsCacheExists = anch.exists(),
                isCurrentlyLoaded = loaded?.modelId == id
            )
        }
        SemanticDiagnosticReport(
            status = _status.value,
            diskModels = disk,
            vocabSizeLoaded = loaded?.tokenizer?.vocabSize,
            embeddingCacheSize = embeddingCache.size(),
            lastLoadError = lastLoadErrorDetail ?: _status.value.errorMessage
        )
    }

    private fun loadPersistedOverrides() {
        if (!overridesFile.exists()) return
        runCatching {
            val list = json.decodeFromString<List<StoredOverrideDto>>(overridesFile.readText())
            list.forEach { dto ->
                overrides[dto.modelKey] = UserOverrideCentroid(
                    modelKey = dto.modelKey,
                    embedding = dto.vector.toFloatArray(),
                    sampleCount = dto.sampleCount,
                    updatedAtEpochMs = dto.updatedAtEpochMs
                )
            }
        }
    }

    private fun persistOverrides() {
        runCatching {
            val list = overrides.values.map {
                StoredOverrideDto(
                    modelKey = it.modelKey,
                    vector = it.embedding.toList(),
                    sampleCount = it.sampleCount,
                    updatedAtEpochMs = it.updatedAtEpochMs
                )
            }
            overridesFile.writeText(json.encodeToString(list))
        }
    }
}
