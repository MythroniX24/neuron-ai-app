package com.neuron.ai.data.local

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.log.Logger
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Download manager for local models from the HF Hub: background streaming
 * download with progress, PAUSE/RESUME/CANCEL (HTTP Range — resumes where it
 * left off, never from zero), a Wi-Fi-only gate (model files are GB-sized),
 * sha256 integrity verification against the Hub's LFS hash, and survival of
 * app restarts (partial file + metadata file are kept; [restore] re-arms
 * them). Completed downloads register in [LocalModelRepository].
 */
class ModelDownloadManager(
    private val context: Context,
    private val repository: LocalModelRepository,
    private val dispatchers: DispatcherProvider,
    private val logger: Logger? = null,
    /** Used to build resolve URLs (path-safe encoding of repo id/file name). */
    private val hub: HfHubClient = HfHubClient(),
    httpClient: OkHttpClient? = null
) {

    private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)
    private val http: OkHttpClient by lazy {
        httpClient ?: OkHttpClient.Builder().build()
    }
    @Volatile
    private var restored = false

    /** One tracked download. */
    data class Download(
        val downloadId: String,
        val repoId: String,
        val fileName: String,
        val displayName: String,
        val totalBytes: Long,
        val downloadedBytes: Long,
        val sha256: String?,
        val state: State,
        val error: String? = null
    ) {
        enum class State { DOWNLOADING, PAUSED, WAITING_FOR_WIFI, COMPLETED, FAILED }
    }

    private val _downloads = MutableStateFlow<List<Download>>(emptyList())
    val downloads: StateFlow<List<Download>> = _downloads.asStateFlow()

    /** Wi-Fi-only preference (persisted; defaults ON — files are GB-sized). */
    private val wifiOnlyFile = File(context.filesDir, "local-models-wifi-only.txt")

    var wifiOnly: Boolean
        get() = runCatching {
            if (!wifiOnlyFile.exists()) true else wifiOnlyFile.readText().trim() == "true"
        }.getOrDefault(true)
        set(value) {
            runCatching { wifiOnlyFile.writeText(value.toString()) }
        }

    /** Active coroutine jobs, keyed by downloadId (pause/cancel handles). */
    private val jobs = java.util.concurrent.ConcurrentHashMap<String, Job>()
    /** Active HTTP calls, keyed by downloadId so pause/cancel aborts network IO immediately. */
    private val activeCalls = java.util.concurrent.ConcurrentHashMap<String, Call>()
    private val persistJson = Json { ignoreUnknownKeys = true }

    @Serializable
    private data class PersistedDownloadState(
        val repoId: String,
        val fileName: String,
        val displayName: String,
        val totalBytes: Long,
        val sha256: String? = null,
        val state: String
    )
    /** Set when the user PAUSED — distinguishes pause from process death. */
    private val pausedIds: MutableSet<String> =
        java.util.Collections.synchronizedSet(mutableSetOf<String>())
    /** Set while a download is BLOCKED on Wi-Fi-only (auto-resumes later). */
    private val wifiBlockedIds: MutableSet<String> =
        java.util.Collections.synchronizedSet(mutableSetOf<String>())

    private fun stateFile(id: String) = File(repository.modelsDir, "$id.download.json")
    private fun partialFile(id: String) = File(repository.modelsDir, "$id.download.part")

    // ---- Public actions ---------------------------------------------------

    /** Starts (or resumes) a download for one GGUF variant. */
    fun start(repoId: String, variant: HfHubClient.SearchResult.Variant, displayName: String) {
        val id = stableId(repoId, variant.fileName)
        val existing = _downloads.value.firstOrNull { it.downloadId == id }
        if (existing != null && existing.state == Download.State.DOWNLOADING) return

        val entry = Download(
            downloadId = id,
            repoId = repoId,
            fileName = variant.fileName,
            displayName = displayName,
            totalBytes = variant.sizeBytes,
            downloadedBytes = partialFile(id).length().coerceAtMost(variant.sizeBytes),
            sha256 = variant.sha256,
            state = Download.State.DOWNLOADING
        )
        _downloads.value = _downloads.value.filterNot { it.downloadId == id } + entry
        pausedIds.remove(id)
        wifiBlockedIds.remove(id)
        persistState(entry)
        jobs[id] = scope.launch { runDownload(entry) }
        // Keep the process alive for the transfer; see ModelTransferService.
        ModelTransferService.ensureRunning(context)
    }

    /** Pauses: stops the transfer but keeps the partial bytes for resume. */
    fun pause(downloadId: String) {
        pausedIds.add(downloadId)
        wifiBlockedIds.remove(downloadId)
        activeCalls.remove(downloadId)?.cancel()
        jobs.remove(downloadId)?.cancel()
        update(downloadId) { it.copy(state = Download.State.PAUSED) }
    }

    /** Resumes a paused download from where it stopped. */
    fun resume(downloadId: String) {
        val entry = _downloads.value.firstOrNull { it.downloadId == downloadId } ?: return
        if (entry.state != Download.State.PAUSED &&
            entry.state != Download.State.WAITING_FOR_WIFI
        ) return
        pausedIds.remove(downloadId)
        wifiBlockedIds.remove(downloadId)
        val revived = entry.copy(state = Download.State.DOWNLOADING, error = null)
        update(downloadId) { revived }
        jobs[downloadId] = scope.launch { runDownload(revived) }
        ModelTransferService.ensureRunning(context)
    }

    /** Cancels and DELETES partial bytes. */
    fun cancel(downloadId: String) {
        pausedIds.remove(downloadId)
        wifiBlockedIds.remove(downloadId)
        activeCalls.remove(downloadId)?.cancel()
        jobs.remove(downloadId)?.cancel()
        partialFile(downloadId).delete()
        stateFile(downloadId).delete()
        _downloads.update { list -> list.filterNot { it.downloadId == downloadId } }
    }

    /**
     * Restart survival: re-arms persisted downloads. Ones that were actively
     * transferring resume AUTOMATICALLY (the doc always claimed this — the
     * code used to leave everything PAUSED, so a download interrupted by a
     * process death never picked up on its own); explicitly paused ones stay
     * paused. The .part file length is the authoritative byte count.
     * Called once at app start.
     */
    suspend fun restoreAsync() = withContext(dispatchers.io) {
        restore()
    }

    fun restore() {
        if (restored) return
        restored = true
        val files = repository.modelsDir
            .listFiles { f -> f.name.endsWith(".download.json") } ?: return
        files.forEach { stateJson ->
            val id = stateJson.name.removeSuffix(".download.json")
            runCatching {
                val raw = stateJson.readText().trim()
                val restoredMeta: PersistedDownloadState = if (raw.startsWith("{")) {
                    persistJson.decodeFromString<PersistedDownloadState>(raw)
                } else {
                    val parts = raw.split("|")
                    PersistedDownloadState(
                        repoId = parts[0],
                        fileName = parts[1],
                        displayName = parts[2],
                        totalBytes = parts[3].toLong(),
                        sha256 = parts.getOrNull(4)?.takeIf { it != "-" },
                        state = parts.getOrNull(5) ?: Download.State.PAUSED.name
                    )
                }
                val wasInFlight = restoredMeta.state in IN_FLIGHT_STATES
                val entry = Download(
                    downloadId = id,
                    repoId = restoredMeta.repoId,
                    fileName = restoredMeta.fileName,
                    displayName = restoredMeta.displayName,
                    totalBytes = restoredMeta.totalBytes,
                    downloadedBytes = partialFile(id).length(),
                    sha256 = restoredMeta.sha256,
                    state = if (wasInFlight) {
                        Download.State.DOWNLOADING
                    } else {
                        Download.State.PAUSED
                    }
                )
                _downloads.value = _downloads.value.filterNot {
                    it.downloadId == entry.downloadId
                } + entry
                if (wasInFlight) {
                    jobs[id] = scope.launch { runDownload(entry) }
                }
            }.onFailure { t ->
                logger?.w("Download", "State restore failed for $id", t)
                stateJson.delete()
            }
        }
        if (jobs.isNotEmpty()) ModelTransferService.ensureRunning(context)
        watchNetwork()
    }

    // ---- Core transfer ------------------------------------------------------

    private suspend fun runDownload(entry: Download) = withContext(dispatchers.io) {
        val partFile = partialFile(entry.downloadId)
        try {
            // Split GGUF files (-00001-of-00003) cannot run: every shard would
            // have to land first. Reject up front instead of downloading a
            // model that can never load.
            if (HfHubClient.isShardFile(entry.fileName)) {
                throw IOException("Split (multi-shard) GGUF files are not supported yet — pick a single-file quantization")
            }
            if (wifiOnly && !isUnmetered()) {
                // Not an error: the download WAITS and resumes by itself the
                // moment an unmetered network appears. Treating it as FAILED
                // (the old behaviour) is why downloads "never worked" on
                // mobile data with Wi-Fi-only on.
                waitForWifi(entry)
                return@withContext
            }
            watchNetwork()

            val url = hub.downloadUrl(entry.repoId, entry.fileName)
            val already = partFile.length()
            val builder = Request.Builder().url(url)
            if (already > 0) builder.header("Range", "bytes=$already-")
            val call = http.newCall(builder.build())
            activeCalls[entry.downloadId] = call
            try {
                call.execute().use { resp ->
                if (!resp.isSuccessful) throw IOException(describeHttpFailure(resp.code, entry))
                val resumed = already > 0 && resp.code == 206
                if (already > 0 && !resumed) {
                    if (resp.code != 200) throw IOException(describeHttpFailure(resp.code, entry))
                    // Server ignored Range — restart the file cleanly.
                    partFile.delete()
                }

                val input = resp.body?.byteStream() ?: throw IOException("Empty response body")
                input.use { stream ->
                    java.io.FileOutputStream(partFile, resumed).use { output ->
                        val buffer = ByteArray(256 * 1024)
                        var total = if (resumed) already else 0L
                        while (true) {
                            // Pause = cooperative stop; partial bytes stay on disk.
                            if (pausedIds.contains(entry.downloadId)) {
                                update(entry.downloadId) {
                                    it.copy(downloadedBytes = total, state = Download.State.PAUSED)
                                }
                                return@withContext
                            }
                            val n = stream.read(buffer)
                            if (n < 0) break
                            output.write(buffer, 0, n)
                            total += n
                            update(entry.downloadId) {
                                it.copy(downloadedBytes = total)
                            }
                        }
                    }
                }
                }
            } finally {
                activeCalls.remove(entry.downloadId, call)
            }
            // Integrity verification reads the WHOLE file — correct for fresh
            // AND resumed downloads (no incremental hash across sessions).
            verifyAndRegister(entry, partFile)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            // Network dropped mid-transfer (e.g. Wi-Fi → mobile data): wait for
            // an unmetered network instead of surfacing a hard failure, the
            // partial bytes stay on disk and the transfer continues later.
            if (t is IOException && wifiOnly && !isUnmetered()) {
                waitForWifi(entry)
                return@withContext
            }
            logger?.w("Download", "Download failed: ${t.message}")
            update(entry.downloadId) {
                it.copy(
                    state = when {
                        pausedIds.contains(it.downloadId) -> Download.State.PAUSED
                        wifiBlockedIds.contains(it.downloadId) -> Download.State.WAITING_FOR_WIFI
                        else -> Download.State.FAILED
                    },
                    error = t.message ?: "Download failed"
                )
            }
        } finally {
            jobs.remove(entry.downloadId)
        }
    }

    /**
     * Puts [entry] into WAITING_FOR_WIFI and arranges for it to resume itself
     * on the next unmetered network (see [watchNetwork]).
     */
    private fun waitForWifi(entry: Download) {
        wifiBlockedIds.add(entry.downloadId)
        jobs.remove(entry.downloadId)
        update(entry.downloadId) {
            it.copy(
                state = Download.State.WAITING_FOR_WIFI,
                error = "Waiting for Wi-Fi (Wi-Fi-only is ON) — will resume automatically"
            )
        }
        watchNetwork()
    }

    /**
     * One-shot-registered network watcher: as soon as the device is on an
     * unmetered network again, every Wi-Fi-blocked download restarts from its
     * partial bytes. Registered lazily (first download / restore), never
     * twice for the same manager instance.
     */
    @Volatile
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private fun watchNetwork() {
        if (networkCallbackRegistered) return
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return
        networkCallbackRegistered = true
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) {
                if (!isUnmetered()) return
                val blocked = wifiBlockedIds.toList()
                blocked.forEach { id ->
                    wifiBlockedIds.remove(id)
                    resume(id)
                }
            }
        }
        networkCallback = callback
        runCatching {
            cm.registerDefaultNetworkCallback(callback)
        }.onFailure {
            networkCallbackRegistered = false
            networkCallback = null
        }
    }

    fun shutdown() {
        activeCalls.keys.toList().forEach { activeCalls.remove(it)?.cancel() }
        jobs.keys.toList().forEach { jobs.remove(it)?.cancel() }
        val cb = networkCallback ?: return
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        runCatching { cm?.unregisterNetworkCallback(cb) }
        networkCallback = null
        networkCallbackRegistered = false
    }

    private var networkCallbackRegistered = false

    /** sha256 verification against the Hub LFS hash, then registration. */
    private suspend fun verifyAndRegister(entry: Download, partFile: File) {
        val digest = MessageDigest.getInstance("SHA-256")
        partFile.inputStream().use { input ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (entry.sha256 != null && !actual.equals(entry.sha256, ignoreCase = true)) {
            partFile.delete()
            stateFile(entry.downloadId).delete()
            update(entry.downloadId) {
                it.copy(
                    state = Download.State.FAILED,
                    error = "Integrity check failed (checksum mismatch) — download deleted"
                )
            }
            return
        }

        val modelsRoot = repository.modelsDir.canonicalFile
        val safeLeafName = File(entry.fileName).name
        val finalFile = File(modelsRoot, safeLeafName).canonicalFile
        if (!finalFile.path.startsWith(modelsRoot.path + File.separator)) {
            update(entry.downloadId) {
                it.copy(state = Download.State.FAILED, error = "Invalid model filename")
            }
            return
        }
        if (finalFile.exists()) finalFile.delete()
        if (!partFile.renameTo(finalFile)) {
            update(entry.downloadId) {
                it.copy(state = Download.State.FAILED, error = "Could not move the finished file")
            }
            return
        }
        stateFile(entry.downloadId).delete()

        val importResult = repository.registerExistingFile(
            finalFile,
            displayName = entry.displayName,
            source = LocalModelRecord.SOURCE_DOWNLOAD
        )
        importResult.fold(
            onSuccess = { record ->
                update(entry.downloadId) {
                    it.copy(state = Download.State.COMPLETED, downloadedBytes = it.totalBytes)
                }
                logger?.d("Download", "Registered ${record.displayName}")
            },
            onFailure = { t ->
                update(entry.downloadId) {
                    it.copy(state = Download.State.FAILED, error = t.message ?: "Import failed")
                }
            }
        )
    }

    // ---- Helpers -----------------------------------------------------------

    private fun update(id: String, transform: (Download) -> Download) {
        var stateChanged: Download? = null
        _downloads.update { list ->
            list.map {
                if (it.downloadId != id) return@map it
                val next = transform(it)
                if (next.state != it.state) stateChanged = next
                next
            }
        }
        // This runs on every progress tick, so only the STATE is worth writing
        // to disk — byte counts are already recoverable from the .part file.
        stateChanged?.let { persistState(it) }
    }

    /** Metadata only — byte counts live in the .part file itself. */
    private fun persistState(entry: Download) {
        runCatching {
            val target = stateFile(entry.downloadId)
            val tmp = File(target.parentFile, "${target.name}.tmp")
            val payload = persistJson.encodeToString(
                PersistedDownloadState(
                    repoId = entry.repoId,
                    fileName = entry.fileName,
                    displayName = entry.displayName,
                    totalBytes = entry.totalBytes,
                    sha256 = entry.sha256,
                    state = entry.state.name
                )
            )
            tmp.writeText(payload)
            if (!tmp.renameTo(target)) {
                target.writeText(payload)
                tmp.delete()
            }
        }
    }

    private fun stableId(repoId: String, fileName: String): String =
        stableIdOf(repoId, fileName)

    /** true when the current network is usable AND unmetered (Wi-Fi). */
    fun isUnmetered(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    companion object {
        /**
         * States that mean "this transfer was running when we last wrote it
         * down". Restoring one of these means the process died mid-transfer, so
         * it is safe (and expected) to pick the transfer back up.
         */
        private val IN_FLIGHT_STATES = setOf(
            Download.State.DOWNLOADING.name,
            Download.State.WAITING_FOR_WIFI.name
        )

        /** Deterministic per-(repo,file) id — resume works across restarts. */
        fun stableIdOf(repoId: String, fileName: String): String =
            "dl-" + (repoId + "/" + fileName).fold(0) { acc, c ->
                (acc * 31 + c.code) and 0x7FFFFFFF
            }.toString(16)

        /**
         * Maps a Hub HTTP status onto the ACTION the user can take. Pure and
         * static so it is unit-tested: 401/403 is a gated repo (needs a HF
         * login + accepted licence), 404 a renamed file, 429 a rate limit.
         */
        fun describeHttpFailure(code: Int, entry: Download? = null): String = when (code) {
            401, 403 -> if (entry != null && entry.repoId.startsWith("google/")) {
                "Google's repos require a Hugging Face account: open ${entry.repoId} in a browser, " +
                    "accept the Gemma licence, then download again."
            } else {
                "This model is gated on Hugging Face — sign in on the web, accept its licence, then retry."
            }
            404 -> "That file no longer exists in the repo (renamed upstream). Pick another quantization."
            429 -> "Hugging Face is rate-limiting this app. Wait a minute and retry."
            in 500..599 -> "Hugging Face server error (HTTP $code). Try again shortly."
            else -> "Download failed (HTTP $code from the model hub)."
        }

        /** Hex sha256 of [bytes] — matches the Hub's LFS oid format. */
        fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it) }
    }
}
