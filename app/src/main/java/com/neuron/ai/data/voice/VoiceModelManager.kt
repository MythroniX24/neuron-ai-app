package com.neuron.ai.data.voice

import android.content.Context
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.log.Logger
import com.neuron.ai.core.voice.VoiceModelArchitecture
import com.neuron.ai.core.voice.VoiceModelCategory
import com.neuron.ai.core.voice.VoiceModelDefinition
import com.neuron.ai.core.voice.VoiceModelStatus
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream

/**
 * Resolved files inside an extracted Sherpa-ONNX model directory.
 */
data class ResolvedVoiceModelFiles(
    val definition: VoiceModelDefinition,
    val rootDir: File,
    val tokensFile: File,
    val mainModel: File?,
    val encoderModel: File?,
    val decoderModel: File?,
    val preprocessorModel: File?,
    val uncachedDecoderModel: File?,
    val cachedDecoderModel: File?,
    val mergedDecoderModel: File?,
    val voicesFile: File?,
    val espeakDataDir: File?,
    val lexiconFile: File?
)

class VoiceModelManager(
    context: Context,
    private val dispatchers: DispatcherProvider,
    private val logger: Logger? = null,
    httpClient: OkHttpClient? = null
) {
    private val client: OkHttpClient = (httpClient ?: OkHttpClient()).newBuilder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)
    val modelsDir = File(context.filesDir, "voice_models")

    private val _statusMap = MutableStateFlow<Map<String, VoiceModelStatus>>(emptyMap())
    val statusMap: StateFlow<Map<String, VoiceModelStatus>> = _statusMap.asStateFlow()

    private val downloadJobs = ConcurrentHashMap<String, Job>()

    init {
        scope.launch {
            modelsDir.mkdirs()
            refreshStatuses()
        }
    }

    fun getModelDir(definition: VoiceModelDefinition): File =
        File(modelsDir, definition.id)

    fun getLegacySingleFile(definition: VoiceModelDefinition): File =
        File(modelsDir, definition.fileName)

    fun isModelDownloaded(definition: VoiceModelDefinition): Boolean {
        return resolveModelFiles(definition.id) != null
    }

    fun isModelDownloaded(modelId: String): Boolean {
        if (modelId.isBlank()) return false
        return resolveModelFiles(modelId) != null
    }

    fun modelDiskUsageBytes(modelId: String): Long {
        if (modelId.isBlank()) return 0L
        val dir = File(modelsDir, modelId)
        if (!dir.exists()) return 0L
        if (dir.isFile) return dir.length()
        if (!dir.isDirectory) return 0L
        return runCatching {
            dir.walkTopDown()
                .onEnter { it.canRead() }
                .filter { it.isFile }
                .sumOf { it.length() }
        }.getOrDefault(0L)
    }

    fun resolveModelFiles(modelId: String): ResolvedVoiceModelFiles? {
        val def = VoiceModelDefinition.PRESET_MODELS.firstOrNull { it.id == modelId } ?: return null
        val rootDir = getModelDir(def)
        if (!rootDir.exists() || !rootDir.isDirectory) return null

        val allFiles = runCatching {
            rootDir.walkTopDown()
                .onEnter { it.canRead() }
                .filter { it.isFile }
                .toList()
        }.getOrDefault(emptyList())
        if (allFiles.isEmpty()) return null

        val tokensFile = allFiles.firstOrNull {
            it.name.equals("tokens.txt", ignoreCase = true) || it.name.endsWith("-tokens.txt", ignoreCase = true)
        } ?: return null

        val onnxFiles = allFiles.filter { it.extension.equals("onnx", ignoreCase = true) }
        if (onnxFiles.isEmpty()) return null

        val voicesFile = allFiles.firstOrNull { it.name.equals("voices.bin", ignoreCase = true) }
        val lexiconFile = allFiles.firstOrNull { it.name.contains("lexicon", ignoreCase = true) && it.extension == "txt" }
        val espeakDir = rootDir.walkTopDown().firstOrNull { it.isDirectory && it.name == "espeak-ng-data" }

        fun findOnnx(vararg keywords: String): File? {
            val matches = onnxFiles.filter { f ->
                val lower = f.name.lowercase()
                keywords.all { lower.contains(it) }
            }
            return matches.firstOrNull { it.name.contains("int8", ignoreCase = true) }
                ?: matches.firstOrNull()
        }

        val resolved = when (def.architecture) {
            VoiceModelArchitecture.WHISPER -> {
                val enc = findOnnx("encoder") ?: return null
                val dec = findOnnx("decoder") ?: return null
                ResolvedVoiceModelFiles(
                    definition = def,
                    rootDir = rootDir,
                    tokensFile = tokensFile,
                    mainModel = null,
                    encoderModel = enc,
                    decoderModel = dec,
                    preprocessorModel = null,
                    uncachedDecoderModel = null,
                    cachedDecoderModel = null,
                    mergedDecoderModel = null,
                    voicesFile = null,
                    espeakDataDir = null,
                    lexiconFile = null
                )
            }
            VoiceModelArchitecture.SENSE_VOICE -> {
                val main = findOnnx("model") ?: onnxFiles.firstOrNull() ?: return null
                ResolvedVoiceModelFiles(
                    definition = def,
                    rootDir = rootDir,
                    tokensFile = tokensFile,
                    mainModel = main,
                    encoderModel = null,
                    decoderModel = null,
                    preprocessorModel = null,
                    uncachedDecoderModel = null,
                    cachedDecoderModel = null,
                    mergedDecoderModel = null,
                    voicesFile = null,
                    espeakDataDir = null,
                    lexiconFile = null
                )
            }
            VoiceModelArchitecture.MOONSHINE -> {
                val enc = findOnnx("encode") ?: findOnnx("encoder") ?: return null
                val merged = findOnnx("merged")
                val prep = findOnnx("preprocess")
                val uncached = findOnnx("uncached")
                val cached = onnxFiles.firstOrNull {
                    it.name.contains("cached", ignoreCase = true) && !it.name.contains("uncached", ignoreCase = true)
                }
                if (merged == null && (prep == null || uncached == null || cached == null)) {
                    return null
                }
                ResolvedVoiceModelFiles(
                    definition = def,
                    rootDir = rootDir,
                    tokensFile = tokensFile,
                    mainModel = null,
                    encoderModel = enc,
                    decoderModel = null,
                    preprocessorModel = prep,
                    uncachedDecoderModel = uncached,
                    cachedDecoderModel = cached,
                    mergedDecoderModel = merged,
                    voicesFile = null,
                    espeakDataDir = null,
                    lexiconFile = null
                )
            }
            VoiceModelArchitecture.KOKORO -> {
                val main = findOnnx("model") ?: onnxFiles.firstOrNull() ?: return null
                val voices = voicesFile ?: return null
                ResolvedVoiceModelFiles(
                    definition = def,
                    rootDir = rootDir,
                    tokensFile = tokensFile,
                    mainModel = main,
                    encoderModel = null,
                    decoderModel = null,
                    preprocessorModel = null,
                    uncachedDecoderModel = null,
                    cachedDecoderModel = null,
                    mergedDecoderModel = null,
                    voicesFile = voices,
                    espeakDataDir = espeakDir,
                    lexiconFile = lexiconFile
                )
            }
            VoiceModelArchitecture.PIPER_VITS -> {
                val main = onnxFiles.firstOrNull() ?: return null
                ResolvedVoiceModelFiles(
                    definition = def,
                    rootDir = rootDir,
                    tokensFile = tokensFile,
                    mainModel = main,
                    encoderModel = null,
                    decoderModel = null,
                    preprocessorModel = null,
                    uncachedDecoderModel = null,
                    cachedDecoderModel = null,
                    mergedDecoderModel = null,
                    voicesFile = null,
                    espeakDataDir = espeakDir,
                    lexiconFile = lexiconFile
                )
            }
        }
        return resolved
    }

    fun refreshStatuses() {
        val current = mutableMapOf<String, VoiceModelStatus>()
        VoiceModelDefinition.PRESET_MODELS.forEach { def ->
            current[def.id] = when {
                isModelDownloaded(def) -> VoiceModelStatus.Downloaded
                downloadJobs.containsKey(def.id) -> _statusMap.value[def.id] ?: VoiceModelStatus.NotDownloaded
                else -> VoiceModelStatus.NotDownloaded
            }
        }
        _statusMap.value = current
    }

    fun downloadModel(definition: VoiceModelDefinition, onComplete: ((Boolean) -> Unit)? = null) {
        if (downloadJobs.containsKey(definition.id)) return

        modelsDir.mkdirs()
        val targetDir = getModelDir(definition)
        val stagingDir = File(modelsDir, "${definition.id}.staging")
        val tempArchive = File(modelsDir, "${definition.id}.tar.bz2.tmp")

        lateinit var launchedJob: Job
        launchedJob = scope.launch {
            _statusMap.update {
                it + (definition.id to VoiceModelStatus.Downloading(0, 0, definition.sizeBytes, "Connecting"))
            }
            var success = false
            try {
                // Clean up obsolete legacy single-file weight files from older versions
                getLegacySingleFile(definition).takeIf { it.exists() }?.delete()

                val urlsToTry = listOfNotNull(definition.downloadUrl, definition.fallbackUrl).distinct()
                var lastException: Exception? = null

                for (url in urlsToTry) {
                    try {
                        val request = Request.Builder()
                            .url(url)
                            .header("User-Agent", "NeuronAI-Android/1.2.7")
                            .header("Accept", "*/*")
                            .build()

                        client.newCall(request).execute().use { response ->
                            if (!response.isSuccessful) {
                                throw IOException("HTTP ${response.code} downloading ${definition.name}")
                            }
                            val body = response.body ?: throw IOException("Empty response body from $url")
                            val totalBytes = if (body.contentLength() > 0) body.contentLength() else definition.sizeBytes

                            tempArchive.parentFile?.mkdirs()
                            body.byteStream().use { input ->
                                FileOutputStream(tempArchive).use { output ->
                                    val buffer = ByteArray(64 * 1024)
                                    var bytesRead: Int
                                    var downloaded = 0L
                                    var lastPercent = -1

                                    while (input.read(buffer).also { bytesRead = it } != -1) {
                                        if (!launchedJob.isActive) throw CancellationException("Cancelled")
                                        output.write(buffer, 0, bytesRead)
                                        downloaded += bytesRead
                                        val percent = ((downloaded.toDouble() / totalBytes) * 100).toInt().coerceIn(0, 100)
                                        if (percent != lastPercent) {
                                            lastPercent = percent
                                            _statusMap.update {
                                                it + (
                                                    definition.id to VoiceModelStatus.Downloading(
                                                        progressPercent = percent,
                                                        downloadedBytes = downloaded,
                                                        totalBytes = totalBytes,
                                                        phaseLabel = "Downloading"
                                                    )
                                                )
                                            }
                                        }
                                    }
                                    output.flush()
                                }
                            }

                            _statusMap.update {
                                it + (
                                    definition.id to VoiceModelStatus.Downloading(
                                        progressPercent = 100,
                                        downloadedBytes = tempArchive.length(),
                                        totalBytes = tempArchive.length().coerceAtLeast(1L),
                                        phaseLabel = "Extracting neural weights…"
                                    )
                                )
                            }

                            if (stagingDir.exists()) stagingDir.deleteRecursively()
                            stagingDir.mkdirs()

                            extractTarBz2Safely(tempArchive, stagingDir)
                            flattenSingleRootDirectory(stagingDir)

                            if (targetDir.exists()) targetDir.deleteRecursively()
                            if (!stagingDir.renameTo(targetDir)) {
                                stagingDir.copyRecursively(targetDir, overwrite = true)
                                stagingDir.deleteRecursively()
                            }

                            tempArchive.delete()

                            if (resolveModelFiles(definition.id) == null) {
                                throw IOException("Downloaded archive for ${definition.name} is missing ONNX/tokens files")
                            }

                            success = true
                            _statusMap.update { it + (definition.id to VoiceModelStatus.Downloaded) }
                            logger?.d("VoiceModelManager", "Installed voice model archive: ${definition.name}")
                            return@launch
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        lastException = e
                        logger?.w("VoiceModelManager", "Failed mirror $url for ${definition.name}: ${e.message}", e)
                    }
                }

                throw lastException ?: IOException("Failed to download ${definition.name}")
            } catch (e: CancellationException) {
                tempArchive.delete()
                stagingDir.deleteRecursively()
                _statusMap.update { it + (definition.id to VoiceModelStatus.NotDownloaded) }
            } catch (e: Exception) {
                logger?.w("VoiceModelManager", "Download failed for ${definition.name}: ${e.message}", e)
                tempArchive.delete()
                stagingDir.deleteRecursively()
                _statusMap.update { it + (definition.id to VoiceModelStatus.Error(e.message ?: "Download failed")) }
            } finally {
                downloadJobs.remove(definition.id, launchedJob)
                onComplete?.invoke(success)
            }
        }
        downloadJobs[definition.id] = launchedJob
    }

    fun cancelDownload(definition: VoiceModelDefinition) {
        downloadJobs.remove(definition.id)?.cancel()
        File(modelsDir, "${definition.id}.tar.bz2.tmp").delete()
        File(modelsDir, "${definition.id}.staging").deleteRecursively()
        _statusMap.update {
            it + (definition.id to if (isModelDownloaded(definition)) VoiceModelStatus.Downloaded else VoiceModelStatus.NotDownloaded)
        }
    }

    fun deleteModel(definition: VoiceModelDefinition) {
        downloadJobs.remove(definition.id)?.cancel()
        File(modelsDir, "${definition.id}.tar.bz2.tmp").delete()
        File(modelsDir, "${definition.id}.staging").deleteRecursively()
        getLegacySingleFile(definition).takeIf { it.exists() }?.delete()
        getModelDir(definition).takeIf { it.exists() }?.deleteRecursively()
        _statusMap.update { it + (definition.id to VoiceModelStatus.NotDownloaded) }
    }

    private fun extractTarBz2Safely(archive: File, destDir: File) {
        val canonicalRoot = destDir.canonicalFile
        FileInputStream(archive).use { fis ->
            BufferedInputStream(fis, 64 * 1024).use { bis ->
                BZip2CompressorInputStream(bis).use { bzIn ->
                    TarArchiveInputStream(bzIn).use { tarIn ->
                        var entry = tarIn.nextEntry
                        val buffer = ByteArray(64 * 1024)
                        while (entry != null) {
                            val rawName = entry.name.trimStart('/', '\\')
                            if (rawName.isNotEmpty() && !entry.isSymbolicLink && !entry.isLink) {
                                val outFile = File(canonicalRoot, rawName).canonicalFile
                                val rootPath = canonicalRoot.path
                                if (outFile.path != rootPath && !outFile.path.startsWith("$rootPath${File.separator}")) {
                                    throw SecurityException("Blocked unsafe tar entry path: ${entry.name}")
                                }
                                if (entry.isDirectory) {
                                    outFile.mkdirs()
                                } else {
                                    outFile.parentFile?.mkdirs()
                                    FileOutputStream(outFile).use { fos ->
                                        while (true) {
                                            val count = tarIn.read(buffer)
                                            if (count <= 0) break
                                            fos.write(buffer, 0, count)
                                        }
                                    }
                                }
                            }
                            entry = tarIn.nextEntry
                        }
                    }
                }
            }
        }
    }

    /**
     * Most sherpa-onnx `.tar.bz2` archives wrap their files in a single versioned directory.
     * Promote those children one level up so paths are clean and predictable.
     */
    private fun flattenSingleRootDirectory(dir: File) {
        val children = dir.listFiles()?.toList().orEmpty()
        if (children.size == 1 && children[0].isDirectory) {
            val nestedRoot = children[0]
            nestedRoot.listFiles()?.forEach { child ->
                val dest = File(dir, child.name)
                if (!child.renameTo(dest)) {
                    if (child.isDirectory) {
                        child.copyRecursively(dest, overwrite = true)
                        child.deleteRecursively()
                    } else {
                        child.copyTo(dest, overwrite = true)
                        child.delete()
                    }
                }
            }
            nestedRoot.deleteRecursively()
        }
    }
}
