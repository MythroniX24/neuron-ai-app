package com.neuron.ai.data.local

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.provider.OpenableColumns
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.log.Logger
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Owns on-device models: a workspace-isolated models directory, GGUF-validated
 * imports, enable ticks, the single-active load orchestration (unload previous
 * → load new → on failure keep consistent), storage summary and delete.
 * Persistence is a JSON manifest in app-private storage.
 */
class LocalModelRepository(
    private val context: Context?,
    private val dispatchers: DispatcherProvider,
    private val logger: Logger?,
    /** Milestone 7: thermal/battery watcher; null = no thermal protection. */
    private val healthMonitor: DeviceHealthMonitor? = null,
    filesDirOverride: File? = null,
    deferInitialLoad: Boolean = false
) {

    private val filesDir: File = filesDirOverride
        ?: requireNotNull(context) { "context or filesDir is required" }.filesDir

    /** Workspace-isolated models directory — nothing outside it is touched. */
    val modelsDir: File by lazy { File(filesDir, "local-models").apply { mkdirs() } }

    private val manifestFile = File(filesDir, "local-models.json")
    /** One-time marker for enabling pre-existing models in the chat switcher. */
    private val chatEnabledMigrationFile = File(filesDir, "local-models-chat-enabled-v2")
    /** Performance prefs (GPU on/off, CPU threads) — tiny JSON, defaults below. */
    private val perfPrefsFile = File(filesDir, "local-perf.json")
    private val manifestLock = Any()
    private val manifestGate = kotlinx.coroutines.CompletableDeferred<Unit>()
    @Volatile
    private var manifestInitialized = false

    /** Test-only constructor: no Android [Context] needed for import/storage paths. */
    constructor(
        filesDir: File,
        dispatchers: DispatcherProvider,
        logger: Logger?,
        healthMonitor: DeviceHealthMonitor? = null
    ) : this(null, dispatchers, logger, healthMonitor, filesDir, deferInitialLoad = false)
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    private val _models = MutableStateFlow<List<LocalModelRecord>>(emptyList())
    val models: StateFlow<List<LocalModelRecord>> = _models.asStateFlow()

    private val _loadState = MutableStateFlow<LocalLoadState>(LocalLoadState.Idle)
    val loadState: StateFlow<LocalLoadState> = _loadState.asStateFlow()

    /** Serializes load/unload/benchmark — never two engines racing. */
    private val engineMutex = Mutex()

    // ---- Per-model routing rules (milestone 9) -----------------------------
    // Declared BEFORE the init block on purpose: Kotlin runs initializers in
    // declaration order, so loading the rules inside init{} would touch
    // uninitialized fields.

    private val routingRulesFile = File(filesDir, "local-routing-rules.json")

    private val _routingRules = MutableStateFlow<List<ModelRoutingRule>>(emptyList())

    /**
     * User-defined "use this model for these kinds of turn" rules, in priority
     * order. Empty by default — with no rules the milestone-6 capability
     * fallback applies unchanged.
     */
    var routingRules: List<ModelRoutingRule>
        get() = _routingRules.value
        private set(value) {
            _routingRules.value = value
            try {
                routingRulesFile.writeText(json.encodeToString(value))
            } catch (t: Throwable) {
                logger?.w("LocalModels", "Routing rules persist failed", t)
            }
        }

    private fun loadRoutingRules() {
        _routingRules.value = try {
            if (routingRulesFile.exists()) {
                json.decodeFromString<List<ModelRoutingRule>>(routingRulesFile.readText())
            } else {
                emptyList()
            }
        } catch (t: Throwable) {
            logger?.w("LocalModels", "Routing rules unreadable — ignoring", t)
            emptyList()
        }
    }

    init {
        if (!deferInitialLoad) {
            loadManifestSyncIfNeeded()
        }
    }

    /** Ensures manifest & routing rules are loaded from disk off the main thread. */
    suspend fun ensureManifestLoaded() {
        if (manifestGate.isCompleted) return
        withContext(dispatchers.io) { loadManifestSyncIfNeeded() }
    }

    private fun loadManifestSyncIfNeeded() {
        synchronized(manifestLock) {
            if (!manifestInitialized) {
                modelsDir
                loadManifest()
                loadRoutingRules()
                manifestInitialized = true
                manifestGate.complete(Unit)
            }
        }
    }

    // ---- Manifest ----------------------------------------------------------

    private fun loadManifest() {
        var loaded = try {
            if (manifestFile.exists()) {
                json.decodeFromString<List<LocalModelRecord>>(manifestFile.readText())
            } else {
                emptyList()
            }
        } catch (t: Throwable) {
            logger?.w("LocalModels", "Manifest unreadable — starting empty", t)
            emptyList()
        }
        // Older builds registered downloads with enabledForChat=false, so a
        // successfully downloaded model never appeared in the chat switcher.
        // Migrate once: if NOTHING was explicitly enabled, turn the existing
        // models on. A user with at least one enabled model keeps their choices.
        var migrated = false
        if (!chatEnabledMigrationFile.exists()) {
            if (loaded.isNotEmpty() && loaded.none { it.enabledForChat }) {
                loaded = loaded.map { it.copy(enabledForChat = true) }
                migrated = true
            }
            runCatching { chatEnabledMigrationFile.writeText("1") }
        }
        _models.value = loaded
        if (migrated) persist()
    }

    private fun persist() {
        try {
            val payload = json.encodeToString<List<LocalModelRecord>>(_models.value)
            val tmp = File(manifestFile.parentFile, "${manifestFile.name}.tmp")
            tmp.writeText(payload)
            if (!tmp.renameTo(manifestFile)) {
                manifestFile.writeText(payload)
                tmp.delete()
            }
        } catch (t: Throwable) {
            logger?.w("LocalModels", "Manifest persist failed", t)
        }
    }

    /**
     * Adopts GGUF files that sit in the models directory but are missing from
     * the manifest, and returns how many were adopted.
     *
     * The download flow renames the finished `.part` into the models directory
     * BEFORE it registers the record, so any failure between those two steps
     * (a validation bug, a crash, the process being killed) leaves a
     * gigabyte-scale file on disk that the UI cannot see — and the only way
     * out was to download it all again. This makes the directory the source
     * of truth on startup.
     *
     * Vision projectors (`*-mmproj*.gguf`) are deliberately skipped: they are
     * companions of a model, not models.
     */
    suspend fun adoptOrphanedFiles(): Int = withContext(dispatchers.io) {
        loadManifestSyncIfNeeded()
        val known = _models.value.mapNotNullTo(mutableSetOf()) { it.fileName }
        val orphans = (modelsDir.listFiles() ?: return@withContext 0)
            .filter { candidate ->
                candidate.isFile &&
                    candidate.name.endsWith(".gguf", ignoreCase = true) &&
                    candidate.name !in known &&
                    !VisionProjector.isProjectorFile(candidate.name)
            }
        var adopted = 0
        for (orphan in orphans) {
            val display = HfHubClient.quantOf(orphan.name)?.let { quant ->
                "${orphan.nameWithoutExtension} ($quant)"
            } ?: orphan.nameWithoutExtension
            registerExistingFile(
                orphan,
                displayName = display,
                source = LocalModelRecord.SOURCE_DOWNLOAD
            ).onSuccess { adopted++ }
                .onFailure { t ->
                    logger?.w("LocalModels", "Orphan ${orphan.name} not adopted: ${t.message}")
                }
        }
        if (adopted > 0) logger?.d("LocalModels", "Adopted $adopted orphaned model file(s)")
        adopted
    }

    // ---- Import ------------------------------------------------------------

    /**
     * Imports a user-picked GGUF (or mmproj projector) straight into the
     * isolated models directory.
     *
     * The display name is recovered from the provider's [OpenableColumns.DISPLAY_NAME]
     * instead of being derived from a throwaway cache file, so an imported
     * model keeps its real name and quantization label. The bytes are streamed
     * once, directly into the models directory — no cache-dir staging and no
     * second copy. Projector files are copied as companions and are NOT
     * registered as models (see [VisionProjector.isProjectorFile]).
     */
    suspend fun importFromUri(uri: android.net.Uri, resolver: android.content.ContentResolver): Result<LocalModelRecord> =
        withContext(dispatchers.io) {
            loadManifestSyncIfNeeded()
            // Best-effort: persistable permissions only exist for documents the
            // picker granted them for (OpenDocument). A failure here is harmless
            // because we copy the bytes immediately instead of reopening later.
            runCatching {
                resolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            val displayName = queryDisplayName(uri, resolver)
                ?: uri.lastPathSegment?.substringAfterLast('/')
                ?: "imported-model"
            val isProjector = VisionProjector.isProjectorFile(displayName)
            val safeName = displayName
                .replace(Regex("[^A-Za-z0-9._-]"), "_")
                .take(80)
                .ifBlank { "model" }
            val safeBase = safeName.removeSuffix(".gguf").ifBlank { "model" }
            var dest: File? = null
            try {
                dest = File(modelsDir, "$safeBase-${UUID.randomUUID().toString().take(8)}.gguf")
                resolver.openInputStream(uri)?.use { input ->
                    dest!!.outputStream().use { output -> input.copyTo(output) }
                } ?: run {
                    dest?.delete()
                    return@withContext Result.failure(
                        IOException("Could not read the picked file")
                    )
                }

                if (!GgufReader.looksLikeGguf(dest!!)) {
                    dest?.delete()
                    return@withContext Result.failure(
                        GgufReader.InvalidGgufException(
                            "This file is not a GGUF model (missing GGUF magic). Import cancelled."
                        )
                    )
                }
                val info = try {
                    GgufReader.parse(dest!!)
                } catch (t: Throwable) {
                    dest?.delete()
                    return@withContext Result.failure(
                        IllegalArgumentException("Corrupt or unsupported GGUF: ${t.message}")
                    )
                }

                val record = LocalModelRecord(
                    id = "local-" + UUID.randomUUID().toString().take(8),
                    displayName = displayName.take(60),
                    fileName = dest!!.name,
                    sizeBytes = dest!!.length(),
                    quantization = info.quantization
                        ?: HfHubClient.quantOf(displayName)
                        ?: HfHubClient.quantOf(dest!!.name),
                    architecture = info.architecture,
                    contextLength = info.contextLength,
                    blockCount = info.blockCount,
                    source = LocalModelRecord.SOURCE_IMPORT,
                    importedAtEpochMs = System.currentTimeMillis(),
                    supportsTools = info.declaresToolCalling,
                    // A freshly imported model is immediately usable in chat;
                    // the Settings checkbox can still disable it later.
                    enabledForChat = true
                )
                // Projectors are companions, not models — register them on disk
                // only, so they never show up as loadable models.
                if (!isProjector) {
                    _models.value = _models.value + record
                    persist()
                }
                Result.success(record)
            } catch (t: Throwable) {
                dest?.delete()
                logger?.w("LocalModels", "Import failed", t)
                Result.failure(t)
            }
        }

    /** Queries the provider's human-friendly name for [uri], or null. */
    private fun queryDisplayName(
        uri: android.net.Uri,
        resolver: android.content.ContentResolver
    ): String? = runCatching {
        resolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) cursor.getString(index) else null
            } else {
                null
            }
        }
    }.getOrNull()

    /** Import from a plain file (also used by tests and the download manager later). */
    suspend fun importFile(sourceFile: File, displayName: String): Result<LocalModelRecord> =
        withContext(dispatchers.io) {
            loadManifestSyncIfNeeded()
            // Format check FIRST — not just the extension.
            if (!GgufReader.looksLikeGguf(sourceFile)) {
                return@withContext Result.failure(
                    GgufReader.InvalidGgufException(
                        "This file is not a GGUF model (missing GGUF magic). Import cancelled."
                    )
                )
            }
            val info = try {
                GgufReader.parse(sourceFile)
            } catch (t: Throwable) {
                return@withContext Result.failure(
                    IllegalArgumentException("Corrupt or unsupported GGUF: ${t.message}")
                )
            }

            // Path-safety: the stored name is flattened — no traversal.
            val safeName = displayName.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)
            val dest = File(modelsDir, "$safeName-${UUID.randomUUID().toString().take(8)}.gguf")

            try {
                sourceFile.copyTo(dest, overwrite = false)
                val record = LocalModelRecord(
                    id = "local-" + UUID.randomUUID().toString().take(8),
                    displayName = displayName.take(60),
                    fileName = dest.name,
                    sizeBytes = dest.length(),
                    // The GGUF's own quantization string wins; otherwise fall
                    // back to the file name, which is what every Hub quant
                    // release actually uses (general.file_type is ambiguous —
                    // see GgufReader).
                    quantization = info.quantization ?: HfHubClient.quantOf(displayName)
                        ?: HfHubClient.quantOf(dest.name),
                    architecture = info.architecture,
                    contextLength = info.contextLength,
                    blockCount = info.blockCount,
                    source = LocalModelRecord.SOURCE_IMPORT,
                    importedAtEpochMs = System.currentTimeMillis(),
                    supportsTools = info.declaresToolCalling,
                    enabledForChat = true
                )
                // Projectors are companions, not models — copy them on disk
                // but never register them as loadable models.
                if (!VisionProjector.isProjectorFile(displayName)) {
                    _models.value = _models.value + record
                    persist()
                }
                Result.success(record)
            } catch (t: Throwable) {
                dest.delete()
                Result.failure(t)
            }
        }

    /**
     * Registers a file ALREADY inside the models directory (download-manager
     * path) — validates and registers WITHOUT re-copying GB-sized files.
     */
    suspend fun registerExistingFile(file: File, displayName: String, source: String): Result<LocalModelRecord> =
        withContext(dispatchers.io) {
            loadManifestSyncIfNeeded()
            if (!GgufReader.looksLikeGguf(file)) {
                return@withContext Result.failure(
                    GgufReader.InvalidGgufException("Downloaded file is not a valid GGUF model")
                )
            }
            val info = try {
                GgufReader.parse(file)
            } catch (t: Throwable) {
                return@withContext Result.failure(
                    IllegalArgumentException("Corrupt or unsupported GGUF: ${t.message}")
                )
            }
            val record = LocalModelRecord(
                id = "local-" + UUID.randomUUID().toString().take(8),
                displayName = displayName.take(60),
                fileName = file.name,
                sizeBytes = file.length(),
                quantization = info.quantization ?: HfHubClient.quantOf(file.name),
                architecture = info.architecture,
                contextLength = info.contextLength,
                blockCount = info.blockCount,
                source = source,
                importedAtEpochMs = System.currentTimeMillis(),
                supportsTools = info.declaresToolCalling,
                // Download completion must make the model selectable without
                // a second trip to Settings to find the Chat tick.
                enabledForChat = true
            )
            _models.value = _models.value + record
            persist()
            Result.success(record)
        }

    // ---- Enable ticks ------------------------------------------------------

    /**
     * Per-model generation overrides. Null means "use the global default".
     * Context changes apply at the NEXT load; output length at the next turn.
     */
    suspend fun updateGenerationOptions(
        modelId: String,
        maxOutputTokens: Int?,
        contextLimit: Int?
    ) = withContext(dispatchers.io) {
        loadManifestSyncIfNeeded()
        _models.value = _models.value.map {
            if (it.id == modelId) {
                it.copy(
                    maxOutputTokens = maxOutputTokens?.coerceIn(64, 4096),
                    contextLimit = contextLimit?.coerceIn(
                        LocalModelRouter.MIN_CONTEXT_TOKENS,
                        LocalModelRouter.MAX_CONTEXT_TOKENS
                    )
                )
            } else it
        }
        persist()
    }

    /**
     * Per-model behavior: extra system instructions and a reply-length style.
     * These are prompt-side settings (the engine exposes no sampler knobs), so
     * they apply on the very next turn without reloading the model.
     */
    suspend fun updateBehaviorOptions(
        modelId: String,
        customInstructions: String,
        replyStyle: String
    ) = withContext(dispatchers.io) {
        loadManifestSyncIfNeeded()
        val style = LocalReplyStyle.fromNameOrDefault(replyStyle).name
        val clean = customInstructions.trim().take(LocalPromptOptions.MAX_INSTRUCTIONS_CHARS)
        _models.value = _models.value.map {
            if (it.id == modelId) {
                it.copy(customInstructions = clean, replyStyle = style)
            } else it
        }
        persist()
    }

    /** Ticking/unticking reflects in the header switcher immediately. */
    suspend fun setEnabledForChat(modelId: String, enabled: Boolean) = withContext(dispatchers.io) {
        loadManifestSyncIfNeeded()
        _models.value = _models.value.map {
            if (it.id == modelId) it.copy(enabledForChat = enabled) else it
        }
        persist()
        // Unticking the ACTIVE model: fall back to unloaded — the chat falls
        // back to its default cloud model on the next resolveSelection().
        if (!enabled) {
            val active = _loadState.value
            if (active is LocalLoadState.Ready && active.modelId == modelId) {
                unload()
            }
        }
        Unit
    }

    // ---- Performance prefs (milestone 5) -----------------------------------

    /**
     * GPU (Vulkan) offload preference. Defaults ON — with the CPU retry below
     * it degrades gracefully on devices where the GPU path fails, and every
     * load is validated so a driver crash never leaves a half-loaded model.
     * Backed by a 1-line pref file, not the model manifest.
     */
    var useGpu: Boolean
        get() = perfPref("gpu")?.toBooleanStrictOrNull() ?: true
        set(value) = writePerfPref("gpu", value.toString())

    /**
     * User-selected CPU thread count for generation. 0 = Auto (device-sized
     * default, see [defaultThreads]). Coerced to a sane 1..16 on write.
     */
    var userThreads: Int
        get() = perfPref("threads")?.toIntOrNull() ?: 0
        set(value) = writePerfPref("threads", value.coerceIn(0, 16).toString())

    private fun perfPref(key: String): String? = try {
        if (perfPrefsFile.exists()) {
            // Tiny "key=value" lines — no serialization ceremony for 2 prefs.
            perfPrefsFile.readLines()
                .firstOrNull { it.startsWith("$key=") }
                ?.substringAfter('=')
        } else null
    } catch (_: Throwable) {
        null
    }

    private fun writePerfPref(key: String, value: String) {
        try {
            val others = if (perfPrefsFile.exists()) {
                perfPrefsFile.readLines().filterNot { it.startsWith("$key=") || it.isBlank() }
            } else emptyList()
            perfPrefsFile.writeText((others + "$key=$value").joinToString("\n"))
        } catch (t: Throwable) {
            logger?.w("LocalModels", "Perf pref write failed", t)
        }
    }

    /** Threads actually used: user choice when set, device default otherwise. */
    private fun resolvedThreads(): Int =
        if (userThreads in 1..16) userThreads else defaultThreads()

    // ---- Vision projector (milestone 9) ------------------------------------

    /**
     * The mmproj file belonging to [record], or null when it has none. Pure
     * matching (VisionProjector) against the models directory — a projector is
     * only "present" when it really was imported next to the model.
     */
    fun visionProjectorFor(record: LocalModelRecord): File? {
        val names = try {
            modelsDir.listFiles()?.map { it.name }.orEmpty()
        } catch (_: Throwable) {
            emptyList()
        }
        val match = VisionProjector.findProjectorFor(record.fileName, names) ?: return null
        return File(modelsDir, match).takeIf { it.exists() && it.length() > 0L }
    }

    /** true when [record] can genuinely read an image (tower + projector). */
    fun hasVisionProjector(record: LocalModelRecord): Boolean {
        if (!LocalModelRouter.architectureSupportsVision(record.architecture)) return false
        return visionProjectorFor(record) != null
    }

    // ---- Per-model routing rules (milestone 9) -----------------------------

    /** Turns one routing axis on/off for [modelId]; order is kept stable. */
    fun setRoutingRule(modelId: String, kind: LocalTurnKind, enabled: Boolean) {
        val current = LocalRoutingRules.ruleFor(routingRules, modelId).with(kind, enabled)
        val others = routingRules.filterNot { it.modelId == modelId }
        val updated = if (current.text || current.tools || current.vision) {
            others + current
        } else {
            // Fully off: drop the rule instead of storing a dead one.
            others
        }
        routingRules = updated
    }

    /** The rule for [modelId] as the UI should show it (defaults to inert). */
    fun routingRuleFor(modelId: String): ModelRoutingRule =
        LocalRoutingRules.ruleFor(routingRules, modelId)

    /**
     * Routes one turn to a local model by the user's rules, falling back to a
     * capability-based pick. null = nothing on-device can serve this turn.
     */
    fun pickRoutedModel(kind: LocalTurnKind): LocalModelRecord? =
        LocalRoutingRules.pick(kind, routingRules, _models.value) { hasVisionProjector(it) }

    // ---- Thermal / battery throttle (milestone 7) --------------------------

    /** Live device-health snapshot (nominal-ish defaults when unsupported). */
    fun thermalState(): DeviceThermalState =
        healthMonitor?.state?.value ?: DeviceThermalState()

    /**
     * The load the NEXT generation will actually run: user prefs filtered
     * through [LocalThrottlePolicy] so a hot or low-battery device silently
     * gets fewer threads / no GPU instead of melting down mid-answer.
     */
    fun throttleDecision(): ThrottleDecision =
        LocalThrottlePolicy.decide(
            state = thermalState(),
            wantsGpu = useGpu && LocalEngineLoader.gpuAvailable,
            requestedThreads = resolvedThreads()
        )

    /** Token ceiling for the next turn (thermal-aware). */
    fun maxOutputTokens(): Int = throttleDecision().maxOutputTokens

    /** One-line throttle reason for the UI; null when running unthrottled. */
    fun throttleNotice(): String? = throttleDecision().reason

    /**
     * Deliberately NO auto-reload on a throttle change: context/thread/GPU
     * params are fixed at load time, and reloading mid-generation would abort
     * an answer the user is reading. The throttle therefore applies at the
     * NEXT load — which the Settings UI states out loud ("Next answer: 2
     * threads"), and the chat timeline repeats per turn.
     */

    // ---- Load orchestration ------------------------------------------------

    /**
     * Loads [modelId] as THE active model: the previous one is fully unloaded
     * first (single-active constraint). When GPU offload is enabled but the
     * load fails (driver, shader or GPU OOM), it retries ONCE on CPU so the
     * user keeps a working model instead of a hard failure. On total failure
     * the state is consistent — unloaded with the reason surfaced.
     */
    suspend fun ensureLoaded(modelId: String): Result<Unit> = withContext(dispatchers.io) {
        loadManifestSyncIfNeeded()
        engineMutex.withLock {
            val record = _models.value.firstOrNull { it.id == modelId }
                ?: return@withLock Result.failure(IllegalArgumentException("Unknown local model"))
            val active = _loadState.value
            if (active is LocalLoadState.Ready && active.modelId == modelId) {
                return@withLock Result.success(Unit)
            }

            _loadState.value = LocalLoadState.Loading(modelId, record.displayName)
            val result = try {
                loadEngine(record)
            } catch (t: Throwable) {
                // A JVM-level failure while loading (an OutOfMemoryError from
                // the multi-GB mapping, a link error on a broken install) must
                // surface as a stated failure — that is the difference between
                // "the app closed" and an error the user can read.
                logger?.w("LocalModels", "Load threw", t)
                LocalEngineLoader.LoadResult.Failure(
                    "Could not load \"${record.displayName}\": " +
                        (t.message ?: t.javaClass.simpleName)
                )
            }
            _loadState.value = when (result) {
                is LocalEngineLoader.LoadResult.Success -> LocalLoadState.Ready(modelId)
                is LocalEngineLoader.LoadResult.Failure -> {
                    logger?.w("LocalModels", "Load failed: ${result.reason}")
                    // Include the llama.cpp log so Settings → Debug console can show
                    // exactly what ggml said (e.g. "Unsupported device" on PowerVR).
                    val log = runCatching { LocalEngineLoader.diagnostics(modelPath = File(modelsDir, record.fileName).absolutePath).logText }
                        .getOrNull()
                        ?.trimEnd()
                        ?: ""
                    val reason = if (log.isNotBlank()) "${result.reason}\n\nllama.cpp log:\n${log}" else result.reason
                    LocalLoadState.Failed(modelId, reason)
                }
            }
            if (result is LocalEngineLoader.LoadResult.Success) Result.success(Unit)
            else Result.failure(IllegalStateException((result as LocalEngineLoader.LoadResult.Failure).reason))
        }
    }

    /**
     * One load attempt with the CURRENT performance prefs (GPU offload when
     * enabled AND the device probe passes), plus a single CPU retry when the
     * GPU path was requested and failed. Never leaves a half-loaded engine.
     */
    private fun loadEngine(record: LocalModelRecord): LocalEngineLoader.LoadResult {
        // Mmapping a multi-GB GGUF takes real time, and the user will very
        // often switch apps mid-load. Without this the process can be killed
        // and the whole load restarts from zero when they come back.
        context?.let { ModelTransferService.ensureRunning(it) }
        ModelTransferService.setLoading(record.displayName, true)
        return try {
            loadEngineInternal(record)
        } finally {
            ModelTransferService.setLoading(record.displayName, false)
        }
    }

    private fun loadEngineInternal(record: LocalModelRecord): LocalEngineLoader.LoadResult {
        val path = File(modelsDir, record.fileName).absolutePath
        // Milestone 6: the GGUF's declared context, capped to what a phone can
        // hold. Milestone 7: threads + GPU filtered through the throttle policy.
        val contextTokens = LocalModelRouter.effectiveContextTokens(
            record.contextLimit?.toLong() ?: record.contextLength
        )
        // Refuse a load the device cannot hold BEFORE anything is allocated.
        // Being killed by the low-memory killer mid-load is exactly what the
        // user experiences as "the app crashes when I load a model": nothing
        // is thrown, nothing is shown, the process is just gone. The numbers
        // match the guidance the recommended-models list already shows.
        val requiredFree = LoadMemoryBudget.requiredFreeBytes(
            modelFileBytes = File(modelsDir, record.fileName).length(),
            contextTokens = contextTokens,
            layerCount = record.blockCount
        )
        val (_, availBytes) = deviceMemory()
        if (!LoadMemoryBudget.fits(requiredFree, availBytes)) {
            logger?.w(
                "LocalModels",
                "Load refused: needs ${requiredFree / (1024 * 1024)} MB free, has " +
                    "${availBytes / (1024 * 1024)} MB"
            )
            return LocalEngineLoader.LoadResult.Failure(
                LoadMemoryBudget.describeShortfall(requiredFree, availBytes)
            )
        }
        val throttle = throttleDecision()
        val wantGpu = throttle.allowGpu
        // Milestone 9: attach the projector when one was imported beside the
        // model — the only way the model can actually read an image.
        val mmproj = visionProjectorFor(record)?.absolutePath
        var result = LocalEngineLoader.load(
            path = path,
            contextTokens = contextTokens,
            threads = throttle.threads,
            useGpu = wantGpu,
            mmprojPath = mmproj
        )
        if (result is LocalEngineLoader.LoadResult.Failure && wantGpu) {
            logger?.w("LocalModels", "GPU load failed — retrying on CPU: ${result.reason}")
            LocalEngineLoader.unload()
            result = LocalEngineLoader.load(
                path = path,
                contextTokens = contextTokens,
                threads = throttle.threads,
                useGpu = false,
                mmprojPath = mmproj
            )
        }
        // A projector that refuses to load must not take the whole model down:
        // reload text-only so the user keeps a working model.
        if (result is LocalEngineLoader.LoadResult.Failure && mmproj != null) {
            logger?.w("LocalModels", "Projector failed — reloading text-only: ${result.reason}")
            LocalEngineLoader.unload()
            result = LocalEngineLoader.load(
                path = path,
                contextTokens = contextTokens,
                threads = throttle.threads,
                useGpu = wantGpu,
                mmprojPath = null
            )
        }
        return result
    }

    suspend fun unload() = withContext(dispatchers.io) {
        engineMutex.withLock {
            LocalEngineLoader.unload()
            _loadState.value = LocalLoadState.Idle
        }
    }

    /** Benchmark: tokens/sec on this device; loads + unloads around the run. */
    suspend fun benchmark(modelId: String): Result<Double> = withContext(dispatchers.io) {
        engineMutex.withLock {
            val record = _models.value.firstOrNull { it.id == modelId }
                ?: return@withLock Result.failure(IllegalArgumentException("Unknown local model"))
            val previous = _loadState.value
            _loadState.value = LocalLoadState.Loading(modelId, record.displayName)
            val throttle = throttleDecision()
            val result = LocalEngineLoader.benchmarkTokensPerSec(
                path = File(modelsDir, record.fileName).absolutePath,
                contextTokens = LocalModelRouter.effectiveContextTokens(
                    record.contextLimit?.toLong() ?: record.contextLength
                ),
                threads = throttle.threads,
                prompt = "Explain in two short sentences why the sky looks blue.",
                // A short answer is enough to measure decode speed and keeps
                // the benchmark from running for minutes on a slow phone.
                maxTokens = 64,
                // Benchmark measures the config the user will actually run.
                useGpu = throttle.allowGpu
            )
            // Restore whatever was active before the benchmark (its OWN file).
            _loadState.value = previous
            if (previous is LocalLoadState.Ready) {
                val activeRecord = _models.value.firstOrNull { it.id == previous.modelId }
                if (activeRecord != null) {
                    val restored = loadEngine(activeRecord)
                    _loadState.value = when (restored) {
                        is LocalEngineLoader.LoadResult.Success -> previous
                        is LocalEngineLoader.LoadResult.Failure ->
                            LocalLoadState.Failed(previous.modelId, restored.reason)
                    }
                }
            }
            result
        }
    }

    // ---- Storage -----------------------------------------------------------

    /** Total bytes used by local model files on disk. */
    fun storageUsedBytes(): Long = _models.value.sumOf { record ->
        File(modelsDir, record.fileName).takeIf { it.exists() }?.length() ?: 0L
    }

    suspend fun delete(modelId: String) = withContext(dispatchers.io) {
        loadManifestSyncIfNeeded()
        engineMutex.withLock {
            val record = _models.value.firstOrNull { it.id == modelId }
            if (record != null) {
                val active = _loadState.value
                if ((active is LocalLoadState.Ready && active.modelId == modelId) ||
                    (active is LocalLoadState.Loading && active.modelId == modelId)
                ) {
                    LocalEngineLoader.cancelGeneration()
                    LocalEngineLoader.unload()
                    _loadState.value = LocalLoadState.Idle
                }
                File(modelsDir, record.fileName).delete()
                _models.value = _models.value.filterNot { it.id == modelId }
                persist()
            }
        }
        Unit
    }

    // ---- Device fit --------------------------------------------------------

    /** (totalRamBytes, freeRamBytes) for the "fits your device" indicator. */
    fun deviceMemory(): Pair<Long, Long> {
        val am = context?.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return 4L * 1024 * 1024 * 1024 to 2L * 1024 * 1024 * 1024
        val memoryInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memoryInfo)
        return memoryInfo.totalMem to memoryInfo.availMem
    }

    private fun defaultThreads(): Int {
        // Milestone 8: thread the BIG cores, not every core. A phone SoC
        // mixes 2-4 fast cores with a much slower efficiency cluster; running
        // inference on the little ones costs 2-4x per clock and starves the
        // big cores. Falls back to the old conservative cap when topology
        // can't be read.
        val total = Runtime.getRuntime().availableProcessors()
        return try {
            val bigCores = CpuTopology.bigCoreCount(CpuTopology.readPeakFrequencies(total))
            CpuTopology.resolveThreads(bigCores = bigCores, totalCores = total)
        } catch (_: Throwable) {
            total.coerceIn(2, 6)
        }
    }

    /** Test hook: replace the manifest contents (never used in prod paths). */
    fun replaceAllForTest(records: List<LocalModelRecord>) {
        _models.value = records
        persist()
    }
}
