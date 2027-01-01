package com.neuron.ai.data.studio3d

import android.annotation.SuppressLint
import android.content.ComponentCallbacks2
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.neuron.ai.core.conversation.Attachment
import com.neuron.ai.core.coroutines.DispatcherProvider
import com.neuron.ai.core.log.Logger
import com.neuron.ai.core.studio3d.PresentationCheck
import com.neuron.ai.core.studio3d.SpatialQualitySnapshot
import com.neuron.ai.core.studio3d.Studio3DAssetPayload
import com.neuron.ai.core.studio3d.Studio3DPresentationGate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Offscreen headless Chromium WebView + WebGL2 + WASM 3D Studio runtime.
 *
 * - Runs completely headless without cluttering the app UI.
 * - Serves bundled `assets/studio3d/` offline over `https://studio3d.neuron.local/`
 *   so ES modules, WebAssembly (`manifold.wasm`, `assimpjs.wasm`), and `JoltPhysics`
 *   load identically on every Android device with zero network dependency.
 * - Enforces Main-Looper discipline for all WebView calls and serializes heavy
 *   commands cleanly through an async promise bridge.
 */
class Studio3DEngineManager(
    private val context: Context,
    private val dispatchers: DispatcherProvider,
    private val logger: Logger
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val commandMutex = Mutex()
    private val pendingResults = ConcurrentHashMap<String, CompletableDeferred<String>>()

    @Volatile private var webView: WebView? = null
    @Volatile private var readySignal: CompletableDeferred<Boolean>? = null
    private val activeCommands = AtomicInteger(0)
    @Volatile private var lastUsedAtMs: Long = System.currentTimeMillis()

    private val recordedAssets = mutableListOf<Studio3DAssetPayload>()
    val presentationGate = Studio3DPresentationGate()
    @Volatile private var activeStagedGlbPath: String? = null
    @Volatile private var sceneHydratedInWebView: Boolean = false
    @Volatile var activePolyTarget: String = "high_poly"
    @Volatile var isGlbDirty: Boolean = false
    @Volatile var lastSceneName: String = "model_3d"

    suspend fun preWarm(): Boolean = commandMutex.withLock {
        runCatching { ensureReady() }.getOrDefault(false)
    }

    fun markSceneBuilt(sceneName: String, polyTarget: String? = null, glbExported: Boolean = true) {
        lastSceneName = sceneName
        if (!polyTarget.isNullOrBlank()) activePolyTarget = polyTarget
        isGlbDirty = !glbExported
    }

    suspend fun saveCompanionTextFile(
        workspaceRoot: File,
        baseName: String,
        extension: String,
        text: String
    ): File = withContext(dispatchers.io) {
        val safeBase = baseName.replace(Regex("[^A-Za-z0-9._-]"), "_").take(64).ifBlank { "scene" }
        val cleanExt = extension.lowercase().removePrefix(".")
        val targetDir = File(workspaceRoot, "studio3d").apply { mkdirs() }
        val file = File(targetDir, "${safeBase}.${cleanExt}")
        file.writeText(text, Charsets.UTF_8)
        file
    }

    fun setActiveStagedGlb(path: String?) {
        activeStagedGlbPath = path?.takeIf { it.isNotBlank() }
        if (activeStagedGlbPath != null) sceneHydratedInWebView = true
    }

    fun hasStagedScene(): Boolean =
        sceneHydratedInWebView || !activeStagedGlbPath.isNullOrBlank() && File(activeStagedGlbPath!!).let { it.exists() && it.length() > 0L }

    fun recordBuildSpatial(spatial: JsonObject?) {
        presentationGate.onSceneBuilt(SpatialQualitySnapshot.fromJson(spatial))
    }

    fun recordImportSpatial(spatial: JsonObject?) {
        presentationGate.onModelImported(SpatialQualitySnapshot.fromJson(spatial))
    }

    fun recordAnimationUpdate() {
        presentationGate.onSceneAnimated()
    }

    fun recordEnvironmentChange() {
        presentationGate.onEnvironmentChanged()
    }

    fun recordInspectSpatial(stage: String, spatial: JsonObject?) {
        val snap = SpatialQualitySnapshot.fromJson(spatial)
        if (stage == "render") presentationGate.onStage2Inspected(snap)
        else presentationGate.onStage1Inspected(snap)
    }

    fun validateForPresentation(isVideo: Boolean = false): PresentationCheck =
        presentationGate.checkCanPresent(isVideo)

    @Synchronized
    fun recordAsset(asset: Studio3DAssetPayload) {
        recordedAssets.removeAll {
            it.assetId == asset.assetId ||
                (it.filePath.isNotBlank() && it.filePath == asset.filePath) ||
                it.title.equals(asset.title, ignoreCase = true)
        }
        recordedAssets.add(asset)
    }

    @Synchronized
    fun findAssetForPresentation(query: String?): Studio3DAssetPayload? {
        val q = query?.trim()?.takeIf { it.isNotBlank() } ?: return recordedAssets.lastOrNull()
        return recordedAssets.lastOrNull {
            it.assetId == q || it.filePath == q || it.modelGlbPath == q ||
                it.title.equals(q, ignoreCase = true) ||
                it.filePath.endsWith("/$q", ignoreCase = true)
        } ?: recordedAssets.lastOrNull()
    }

    private val attachmentsRoot: File
        get() = File(context.filesDir, "attachments").apply { mkdirs() }

    private val studioOutputDir: File
        get() = File(context.filesDir, "workspace/studio3d").apply { mkdirs() }

    fun studioOutputDirectory(): File = studioOutputDir

    /**
     * Dispatches a structured command to `window.Neuron3DStudio.dispatch(command, payloadJson)`
     * and returns the parsed JSON result envelope `{ ok, result?, error? }`.
     */
    suspend fun executeCommand(
        command: String,
        payloadJson: String = "{}",
        timeoutMs: Long = 60_000L
    ): JsonObject = commandMutex.withLock {
        activeCommands.incrementAndGet()
        lastUsedAtMs = System.currentTimeMillis()
        try {
            val ready = ensureReady()
            if (!ready) {
                throw IllegalStateException("3D Studio WebGL2 engine failed to initialize in WebView.")
            }

            // Auto-rehydrate from the last staged GLB if WebView memory was reclaimed / restarted (P0-2)
            val needsScene = command in SCENE_DEPENDENT_COMMANDS
            val stagedPath = activeStagedGlbPath
            if (needsScene && !sceneHydratedInWebView && !stagedPath.isNullOrBlank()) {
                val stagedFile = File(stagedPath)
                if (stagedFile.exists() && stagedFile.length() > 0L) {
                    val b64 = withContext(dispatchers.io) {
                        Base64.encodeToString(stagedFile.readBytes(), Base64.NO_WRAP)
                    }
                    val rehydratePayload = buildString {
                        append("""{"fileName":""")
                        append(JSONStringLiteral(stagedFile.name))
                        append(""","dataBase64":""")
                        append(JSONStringLiteral(b64))
                        append(""","clearFirst":true}""")
                    }
                    val rehydrateRes = runCatching {
                        dispatchRawCommand("import_model", rehydratePayload, 45_000L)
                    }.getOrNull()
                    if ((rehydrateRes?.get("ok") as? JsonPrimitive)?.booleanOrNull == true) {
                        sceneHydratedInWebView = true
                        logger.d("Studio3D", "Rehydrated 3D scene from staged GLB: ${stagedFile.name}")
                    }
                }
            }

            val result = dispatchRawCommand(command, payloadJson, timeoutMs)
            val ok = (result["ok"] as? JsonPrimitive)?.booleanOrNull == true
            if (ok && command in SCENE_CREATING_COMMANDS) {
                sceneHydratedInWebView = true
            }
            return result
        } finally {
            lastUsedAtMs = System.currentTimeMillis()
            activeCommands.decrementAndGet()
        }
    }

    private suspend fun dispatchRawCommand(
        command: String,
        payloadJson: String,
        timeoutMs: Long
    ): JsonObject {
        val reqId = "req-" + UUID.randomUUID().toString().replace("-", "").take(12)
        val deferred = CompletableDeferred<String>()
        pendingResults[reqId] = deferred

        val cmdLit = JSONStringLiteral(command)
        val payloadLit = JSONStringLiteral(payloadJson)
        val reqLit = JSONStringLiteral(reqId)
        val js = "window.NeuronRunAsync($reqLit, $cmdLit, $payloadLit);"

        onMainThread {
            val wv = webView
            if (wv == null) {
                pendingResults.remove(reqId)?.complete(
                    """{"ok":false,"error":"Studio3D WebView was disposed."}"""
                )
            } else {
                runCatching { wv.onResume() }
                wv.evaluateJavascript(js, null)
            }
        }

        val rawResponse = try {
            withTimeoutOrNull(timeoutMs) { deferred.await() }
        } finally {
            pendingResults.remove(reqId)
        } ?: """{"ok":false,"error":"Studio3D command '$command' timed out after ${timeoutMs / 1000}s."}"""

        return runCatching {
            json.parseToJsonElement(rawResponse).jsonObject
        }.getOrElse { err ->
            throw IllegalStateException("Malformed Studio3D bridge JSON: ${err.message}")
        }
    }

    /**
     * Persists a rendered vision snapshot (Stage 1 wireframe/clay/pose strip or Stage 2 PBR/pathtraced render)
     * as an [Attachment] inside `filesDir/attachments/` so ANY vision-capable LLM adapter
     * automatically resolves it via [com.neuron.ai.data.attachment.AttachmentStore.readBytesById].
     */
    suspend fun saveVisionAttachment(pngBase64: String, label: String): Pair<Attachment, File> =
        withContext(dispatchers.io) {
            val bytes = Base64.decode(pngBase64, Base64.DEFAULT)
            val attId = "att-" + UUID.randomUUID().toString().take(8)
            val safeLabel = label.replace(Regex("[^A-Za-z0-9._-]"), "_").take(36).ifBlank { "studio3d" }
            val file = File(attachmentsRoot, "${attId}_${safeLabel}.png")
            file.writeBytes(bytes)
            val attachment = Attachment(
                id = attId,
                displayName = "$safeLabel.png",
                mimeType = "image/png",
                sizeBytes = file.length(),
                localPath = file.relativeTo(context.filesDir).path,
                kind = Attachment.Kind.IMAGE
            )
            attachment to file
        }

    /**
     * Saves exported 3D binaries (.glb, .obj, .stl, .usdz, .mp4, .png, etc.) under
     * active workspace (`studio3d/` subfolder) and returns both relative path & File.
     */
    suspend fun saveOutputFile(
        workspaceRoot: File,
        baseName: String,
        extension: String,
        bytesBase64: String
    ): File = withContext(dispatchers.io) {
        val bytes = Base64.decode(bytesBase64, Base64.DEFAULT)
        val safeBase = baseName.replace(Regex("[^A-Za-z0-9._-]"), "_").take(64).ifBlank { "scene" }
        val cleanExt = extension.lowercase().removePrefix(".")
        val targetDir = File(workspaceRoot, "studio3d").apply { mkdirs() }
        val file = File(targetDir, "${safeBase}.${cleanExt}")
        file.writeBytes(bytes)
        pruneStagingFiles(targetDir, protectedPath = file.absolutePath)
        file
    }

    private fun pruneStagingFiles(targetDir: File, protectedPath: String, maxKeep: Int = 8) {
        val candidates = targetDir.listFiles()
            ?.filter { it.isFile && (it.extension.equals("png", true) || it.extension.equals("glb", true)) }
            ?.sortedByDescending { it.lastModified() }
            ?: return
        if (candidates.size <= maxKeep) return
        candidates.drop(maxKeep).forEach { stale ->
            if (stale.absolutePath != protectedPath && stale.absolutePath != activeStagedGlbPath) {
                runCatching { stale.delete() }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun ensureReady(): Boolean {
        val existingReady = readySignal
        if (webView != null && existingReady != null && existingReady.isCompleted) {
            return existingReady.await()
        }

        val signal = CompletableDeferred<Boolean>()
        readySignal = signal

        onMainThread {
            if (webView != null) {
                webView?.evaluateJavascript("Boolean(window.__NEURON_STUDIO_READY__)") { raw ->
                    if (raw?.trim() == "true") signal.complete(true)
                }
                return@onMainThread
            }
            try {
                sceneHydratedInWebView = false
                val wv = WebView(context.applicationContext).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    addJavascriptInterface(NativeJsReceiver(), "NeuronNativeBridge")
                    webChromeClient = object : WebChromeClient() {
                        override fun onConsoleMessage(cm: ConsoleMessage?): Boolean {
                            if (cm?.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                                logger.w("Studio3D", "WebView console error: ${cm.message()} (${cm.sourceId()}:${cm.lineNumber()})")
                            }
                            return true
                        }
                    }
                    webViewClient = createLocalAssetClient(signal)
                    layout(0, 0, 1024, 768)
                }
                webView = wv
                wv.loadUrl(STUDIO_ENTRY_URL)
            } catch (t: Throwable) {
                logger.e("Studio3D", "Failed creating headless WebView", t)
                signal.complete(false)
            }
        }

        return withTimeoutOrNull(18_000L) { signal.await() } ?: false
    }

    private fun createLocalAssetClient(signal: CompletableDeferred<Boolean>): WebViewClient =
        object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val uri = request?.url ?: return null
                if (uri.host != STUDIO_HOST) return null
                val rawPath = (uri.path ?: "/index.html").trimStart('/')
                val assetRelPath = "studio3d/${rawPath.ifBlank { "index.html" }}"
                return runCatching {
                    val stream = context.assets.open(assetRelPath)
                    val mime = mimeForAsset(assetRelPath)
                    val headers = mapOf(
                        "Access-Control-Allow-Origin" to "*",
                        "Cache-Control" to "no-cache"
                    )
                    WebResourceResponse(mime, "UTF-8", 200, "OK", headers, stream)
                }.getOrElse {
                    WebResourceResponse(
                        "text/plain",
                        "UTF-8",
                        404,
                        "Not Found",
                        mapOf("Access-Control-Allow-Origin" to "*"),
                        ByteArrayInputStream("Asset not found: $assetRelPath".toByteArray())
                    )
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                // Poll briefly until ES modules finish booting window.__NEURON_STUDIO_READY__
                fun checkReady(attempt: Int) {
                    view?.evaluateJavascript("Boolean(window.__NEURON_STUDIO_READY__)") { raw ->
                        if (raw?.trim() == "true") {
                            signal.complete(true)
                        } else if (attempt < 40) {
                            mainHandler.postDelayed({ checkReady(attempt + 1) }, 100L)
                        } else {
                            signal.complete(false)
                        }
                    } ?: signal.complete(false)
                }
                checkReady(0)
            }
        }

    private inner class NativeJsReceiver {
        @JavascriptInterface
        fun onAsyncResult(requestId: String, resultJson: String) {
            pendingResults.remove(requestId)?.complete(resultJson)
        }
    }

    private suspend fun <T> onMainThread(block: () -> T): T =
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            withContext(Dispatchers.Main.immediate) { block() }
        }

    fun trimMemory(level: Int) {
        if (webView == null) return
        val idleMs = System.currentTimeMillis() - lastUsedAtMs
        val isBusy = activeCommands.get() > 0
        if (!isBusy && (
                level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE ||
                    level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                    (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND && idleMs > 120_000L)
                )
        ) {
            dispose()
            return
        }
        mainHandler.post {
            val active = webView ?: return@post
            runCatching {
                active.evaluateJavascript("window.Neuron3DStudio?.dispatch('trim_gpu','{}')", null)
                if (!isBusy) active.onPause()
            }
        }
    }

    fun dispose() {
        mainHandler.post {
            sceneHydratedInWebView = false
            runCatching {
                webView?.onPause()
                webView?.destroy()
            }
            webView = null
            readySignal = null
        }
    }

    companion object {
        private val SCENE_DEPENDENT_COMMANDS = setOf(
            "export_model", "inspect_stage1", "inspect_pose_strip", "render_stage2",
            "patch_parts", "set_environment", "set_water", "set_camera",
            "physics_and_animate", "render_video", "auto_fix"
        )
        private val SCENE_CREATING_COMMANDS = setOf(
            "run_script", "scene_ops", "import_model", "patch_parts"
        )
        const val STUDIO_HOST = "studio3d.neuron.local"
        const val STUDIO_ENTRY_URL = "https://$STUDIO_HOST/index.html"
        const val VIEWER_ENTRY_URL = "https://$STUDIO_HOST/viewer.html"

        fun localAssetUrl(filePath: String): String =
            "https://$STUDIO_HOST/local_asset?path=${Uri.encode(filePath)}"

        fun createViewerAssetClient(context: Context): WebViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val uri = request?.url ?: return null
                if (uri.host != STUDIO_HOST) return null
                val rawPath = (uri.path ?: "/viewer.html").trimStart('/')
                if (rawPath == "local_asset") {
                    val requestedPath = uri.getQueryParameter("path").orEmpty()
                    val candidate = runCatching { File(requestedPath).canonicalFile }.getOrNull()
                    val allowedRoots = listOfNotNull(
                        runCatching { context.filesDir.canonicalFile }.getOrNull(),
                        runCatching { context.cacheDir.canonicalFile }.getOrNull(),
                        runCatching { context.getExternalFilesDir(null)?.canonicalFile }.getOrNull(),
                        runCatching { Environment.getExternalStorageDirectory()?.canonicalFile }.getOrNull()
                    )
                    val isAllowed = candidate != null &&
                        candidate.isFile &&
                        allowedRoots.any { root ->
                            val rp = root.path.trimEnd('/')
                            val cp = candidate.path
                            cp == rp || cp.startsWith("$rp/")
                        }
                    return if (isAllowed && candidate != null) {
                        runCatching {
                            WebResourceResponse(
                                mimeForAsset(candidate.name),
                                null,
                                200,
                                "OK",
                                mapOf(
                                    "Access-Control-Allow-Origin" to "*",
                                    "Cache-Control" to "no-store"
                                ),
                                FileInputStream(candidate)
                            )
                        }.getOrElse {
                            WebResourceResponse("text/plain", "UTF-8", 500, "Error", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                        }
                    } else {
                        WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                    }
                }
                val assetRelPath = "studio3d/${rawPath.ifBlank { "viewer.html" }}"
                return runCatching {
                    val stream = context.assets.open(assetRelPath)
                    WebResourceResponse(
                        mimeForAsset(assetRelPath),
                        "UTF-8",
                        200,
                        "OK",
                        mapOf("Access-Control-Allow-Origin" to "*"),
                        stream
                    )
                }.getOrElse {
                    WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                }
            }
        }

        private fun mimeForAsset(path: String): String = when {
            path.endsWith(".html", ignoreCase = true) -> "text/html"
            path.endsWith(".js", ignoreCase = true) || path.endsWith(".mjs", ignoreCase = true) -> "application/javascript"
            path.endsWith(".css", ignoreCase = true) -> "text/css"
            path.endsWith(".wasm", ignoreCase = true) -> "application/wasm"
            path.endsWith(".json", ignoreCase = true) -> "application/json"
            path.endsWith(".png", ignoreCase = true) -> "image/png"
            path.endsWith(".glb", ignoreCase = true) -> "model/gltf-binary"
            path.endsWith(".gltf", ignoreCase = true) -> "model/gltf+json"
            else -> "application/octet-stream"
        }

        private fun JSONStringLiteral(text: String): String =
            org.json.JSONObject.quote(text)
    }
}
