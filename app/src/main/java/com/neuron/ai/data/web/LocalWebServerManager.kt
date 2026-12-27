package com.neuron.ai.data.web

import com.neuron.ai.core.coroutines.DispatcherProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

data class RunningLocalServer(
    val port: Int,
    val rootDir: File,
    val spaFallback: Boolean,
    val startedAtMs: Long,
    internal val socket: ServerSocket,
    internal val job: Job
) {
    val url: String get() = "http://127.0.0.1:$port"
}

/**
 * In-process embedded HTTP/1.1 static & SPA server listening on `127.0.0.1`
 * so the agent can deploy websites built in the workspace and immediately
 * open/interact/verify them inside Neuron's Chromium Live Browser.
 */
class LocalWebServerManager(
    private val dispatchers: DispatcherProvider
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)
    private val servers = ConcurrentHashMap<Int, RunningLocalServer>()

    @Synchronized
    fun startServer(
        rootDir: File,
        requestedPort: Int = 0,
        spaFallback: Boolean = true
    ): Result<RunningLocalServer> = runCatching {
        require(rootDir.exists() && rootDir.isDirectory) {
            "Serve directory does not exist: ${rootDir.absolutePath}"
        }
        val canonicalRoot = rootDir.canonicalFile

        // Stop any existing server on requested port (or already serving same root)
        if (requestedPort > 0) {
            servers.remove(requestedPort)?.let { stopEntry(it) }
        } else {
            servers.values.filter { it.rootDir.canonicalFile == canonicalRoot }.forEach {
                servers.remove(it.port)
                stopEntry(it)
            }
        }

        val bindPort = requestedPort.takeIf { it in 1024..65535 } ?: 0
        val serverSocket = ServerSocket(bindPort, 50, InetAddress.getByName("127.0.0.1"))
        val actualPort = serverSocket.localPort

        val acceptJob = scope.launch {
            while (isActive && !serverSocket.isClosed) {
                val client = runCatching { serverSocket.accept() }.getOrNull() ?: break
                launch { handleClient(client, canonicalRoot, spaFallback) }
            }
        }

        val entry = RunningLocalServer(
            port = actualPort,
            rootDir = canonicalRoot,
            spaFallback = spaFallback,
            startedAtMs = System.currentTimeMillis(),
            socket = serverSocket,
            job = acceptJob
        )
        servers[actualPort] = entry
        entry
    }

    @Synchronized
    fun stopServer(port: Int): Boolean {
        val existing = servers.remove(port) ?: return false
        stopEntry(existing)
        return true
    }

    fun listServers(): List<RunningLocalServer> =
        servers.values.filter { !it.socket.isClosed }.sortedBy { it.port }

    @Synchronized
    fun stopAll() {
        servers.values.toList().forEach { stopEntry(it) }
        servers.clear()
    }

    private fun stopEntry(entry: RunningLocalServer) {
        runCatching { entry.socket.close() }
        entry.job.cancel()
    }

    private fun handleClient(client: Socket, canonicalRoot: File, spaFallback: Boolean) {
        client.use { sock ->
            runCatching {
                sock.soTimeout = 10_000
                val input = BufferedInputStream(sock.getInputStream())
                val output = BufferedOutputStream(sock.getOutputStream())
                val requestLine = readLineAscii(input) ?: return
                val parts = requestLine.split(' ')
                val method = parts.getOrNull(0)?.uppercase() ?: return
                val rawTarget = parts.getOrNull(1) ?: "/"

                // Drain headers
                while (true) {
                    val line = readLineAscii(input) ?: break
                    if (line.isEmpty()) break
                }

                if (method == "OPTIONS") {
                    writeBytesResponse(output, 204, "No Content", "text/plain", ByteArray(0))
                    return
                }
                if (method != "GET" && method != "HEAD") {
                    writeBytesResponse(
                        output,
                        405,
                        "Method Not Allowed",
                        "text/plain",
                        "Method Not Allowed".toByteArray()
                    )
                    return
                }

                val canonicalRootPath = canonicalRoot.toPath()
                val pathOnly = rawTarget.substringBefore('?').substringBefore('#')
                val decoded = runCatching { URLDecoder.decode(pathOnly, "UTF-8") }.getOrDefault(pathOnly)
                val cleanRel = decoded.trimStart('/')
                var targetFile = if (cleanRel.isBlank()) {
                    File(canonicalRoot, "index.html").canonicalFile
                } else {
                    File(canonicalRoot, cleanRel).canonicalFile
                }

                if (!targetFile.toPath().startsWith(canonicalRootPath)) {
                    writeBytesResponse(output, 403, "Forbidden", "text/plain", "Forbidden".toByteArray())
                    return
                }

                if (targetFile.isDirectory) {
                    targetFile = File(targetFile, "index.html").canonicalFile
                    if (!targetFile.toPath().startsWith(canonicalRootPath)) {
                        writeBytesResponse(output, 403, "Forbidden", "text/plain", "Forbidden".toByteArray())
                        return
                    }
                }

                if (!targetFile.exists() || !targetFile.isFile) {
                    val indexFile = File(canonicalRoot, "index.html").canonicalFile
                    if (spaFallback && indexFile.toPath().startsWith(canonicalRootPath) &&
                        indexFile.exists() && indexFile.isFile
                    ) {
                        targetFile = indexFile
                    } else {
                        val listing = if (cleanRel.isBlank() && canonicalRoot.exists()) {
                            buildDirectoryListing(canonicalRoot)
                        } else null
                        if (listing != null) {
                            writeBytesResponse(
                                output,
                                200,
                                "OK",
                                "text/html; charset=utf-8",
                                if (method == "HEAD") ByteArray(0) else listing.toByteArray(Charsets.UTF_8)
                            )
                        } else {
                            writeBytesResponse(
                                output,
                                404,
                                "Not Found",
                                "text/plain; charset=utf-8",
                                if (method == "HEAD") ByteArray(0) else "404 Not Found: $cleanRel".toByteArray(Charsets.UTF_8)
                            )
                        }
                        return
                    }
                }

                val mime = mimeTypeFor(targetFile.name)
                if (method == "HEAD") {
                    writeHeaders(output, 200, "OK", mime, targetFile.length())
                    output.flush()
                } else {
                    writeFileResponse(output, 200, "OK", mime, targetFile)
                }
            }
        }
    }

    private fun readLineAscii(input: BufferedInputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
            if (sb.length > 8192) break
        }
        return sb.toString()
    }

    private fun writeHeaders(
        out: BufferedOutputStream,
        status: Int,
        reason: String,
        contentType: String,
        contentLength: Long
    ) {
        val headers = buildString {
            append("HTTP/1.1 $status $reason\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: $contentLength\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Allow-Methods: GET, HEAD, OPTIONS\r\n")
            append("Cache-Control: no-store, no-cache, must-revalidate\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(Charsets.US_ASCII)
        out.write(headers)
    }

    private fun writeBytesResponse(
        out: BufferedOutputStream,
        status: Int,
        reason: String,
        contentType: String,
        body: ByteArray
    ) {
        writeHeaders(out, status, reason, contentType, body.size.toLong())
        if (body.isNotEmpty()) out.write(body)
        out.flush()
    }

    private fun writeFileResponse(
        out: BufferedOutputStream,
        status: Int,
        reason: String,
        contentType: String,
        file: File
    ) {
        writeHeaders(out, status, reason, contentType, file.length())
        val buf = ByteArray(32 * 1024)
        FileInputStream(file).use { input ->
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                out.write(buf, 0, read)
            }
        }
        out.flush()
    }

    private fun escapeHtml(text: String): String = buildString(text.length) {
        for (ch in text) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(ch)
            }
        }
    }

    private fun buildDirectoryListing(root: File): String {
        val items = root.listFiles()?.sortedBy { it.name.lowercase() }.orEmpty()
        val listHtml = items.joinToString("\n") { f ->
            val slash = if (f.isDirectory) "/" else ""
            val encodedHref = URLEncoder.encode(f.name, "UTF-8").replace("+", "%20") + slash
            val escapedLabel = escapeHtml(f.name + slash)
            "<li><a href=\"$encodedHref\">$escapedLabel</a></li>"
        }
        val titleEscaped = escapeHtml(root.name)
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>$titleEscaped</title></head><body><h2>Index of /</h2><ul>$listHtml</ul></body></html>"
    }

    private fun mimeTypeFor(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase()) {
        "html", "htm" -> "text/html; charset=utf-8"
        "css" -> "text/css; charset=utf-8"
        "js", "mjs", "cjs" -> "application/javascript; charset=utf-8"
        "json" -> "application/json; charset=utf-8"
        "svg" -> "image/svg+xml"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "ico" -> "image/x-icon"
        "wasm" -> "application/wasm"
        "woff2" -> "font/woff2"
        "woff" -> "font/woff"
        "ttf" -> "font/ttf"
        "xml" -> "application/xml; charset=utf-8"
        "txt", "md", "log" -> "text/plain; charset=utf-8"
        else -> "application/octet-stream"
    }
}
