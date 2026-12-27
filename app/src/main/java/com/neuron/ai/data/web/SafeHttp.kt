package com.neuron.ai.data.web

import com.neuron.ai.core.security.SafeUrlGuard
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * Shared OkHttp SSRF-safe GET helper with manual redirect validation (capped at [MAX_REDIRECTS])
 * and public-IP DNS verification so redirects or DNS rebinding cannot pivot to localhost/private nets.
 */
internal object SafeHttp {

    const val MAX_REDIRECTS = 3

    sealed class HopOutcome<out T> {
        data class Responded<T>(val value: T) : HopOutcome<T>()
        data class HttpError(val code: Int, val finalUrl: String) : HopOutcome<Nothing>()
        data class Blocked(val reason: String) : HopOutcome<Nothing>()
        data class NetworkError(val message: String) : HopOutcome<Nothing>()
    }

    object PublicDns : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            if (SafeUrlGuard.isBlockedHostname(hostname)) {
                throw SecurityException("Blocked internal host: $hostname")
            }
            val addrs = Dns.SYSTEM.lookup(hostname)
            if (addrs.isEmpty() || addrs.any { !SafeUrlGuard.isPublicIpAddress(it) }) {
                throw SecurityException("Blocked non-public address for host: $hostname")
            }
            return addrs
        }
    }

    fun newClient(
        base: OkHttpClient?,
        connectTimeoutSec: Long,
        readTimeoutSec: Long,
        enforcePublicNetwork: Boolean
    ): OkHttpClient = (base ?: OkHttpClient()).newBuilder()
        .connectTimeout(connectTimeoutSec, TimeUnit.SECONDS)
        .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .apply {
            if (enforcePublicNetwork) dns(PublicDns)
        }
        .build()

    fun <T> executeGet(
        client: OkHttpClient,
        rawUrl: String,
        enforcePublicNetwork: Boolean,
        maxRedirects: Int = MAX_REDIRECTS,
        configureRequest: Request.Builder.(HttpUrl) -> Unit = {},
        handleSuccess: (Response) -> HopOutcome<T>
    ): HopOutcome<T> {
        var currentUrl = rawUrl.trim().toHttpUrlOrNull()
            ?: return HopOutcome.Blocked("Invalid URL: $rawUrl")
        if (currentUrl.scheme != "http" && currentUrl.scheme != "https") {
            return HopOutcome.Blocked("Unsupported URL scheme: ${currentUrl.scheme}")
        }

        return try {
            for (hop in 0..maxRedirects) {
                if (enforcePublicNetwork) {
                    val reason = SafeUrlGuard.validatePublicHttpUrl(currentUrl.toString())
                    if (reason != null) {
                        return HopOutcome.Blocked(reason)
                    }
                }
                val request = Request.Builder()
                    .url(currentUrl)
                    .get()
                    .apply { configureRequest(currentUrl) }
                    .build()

                var nextUrl: HttpUrl? = null
                var outcome: HopOutcome<T>? = null
                client.newCall(request).execute().use { response ->
                    val code = response.code
                    val finalUrl = response.request.url.toString()
                    if (code in 300..399) {
                        val location = response.header("Location")?.trim()?.takeIf { it.isNotEmpty() }
                        if (location == null) {
                            outcome = HopOutcome.NetworkError("Redirect $code without Location at $finalUrl")
                            return@use
                        }
                        if (hop >= maxRedirects) {
                            outcome = HopOutcome.Blocked("Exceeded max $maxRedirects redirects at $finalUrl")
                            return@use
                        }
                        val resolved = currentUrl.resolve(location)
                        if (resolved == null || (resolved.scheme != "http" && resolved.scheme != "https")) {
                            outcome = HopOutcome.Blocked("Blocked redirect target from $finalUrl")
                            return@use
                        }
                        nextUrl = resolved
                        return@use
                    }
                    outcome = if (!response.isSuccessful) {
                        HopOutcome.HttpError(code, finalUrl)
                    } else {
                        handleSuccess(response)
                    }
                }
                outcome?.let { return it }
                currentUrl = nextUrl ?: return HopOutcome.Blocked("Invalid redirect target")
            }
            HopOutcome.Blocked("Exceeded max $maxRedirects redirects")
        } catch (se: SecurityException) {
            HopOutcome.Blocked(se.message ?: "Blocked non-public URL")
        } catch (ioe: IOException) {
            HopOutcome.NetworkError(ioe.message ?: ioe::class.simpleName ?: "Network I/O error")
        }
    }
}
