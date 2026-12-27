package com.neuron.ai.data.device

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import kotlin.coroutines.resume

data class DiscoveredAdbEndpoints(
    val scanning: Boolean = false,
    val pairHostPort: String? = null,
    val connectHostPort: String? = null,
    val lastUpdatedMs: Long = 0L,
    val error: String? = null
)

/**
 * Native Android mDNS scanner (`NsdManager`) for Android 11+ Wireless Debugging
 * pairing (`_adb-tls-pairing._tcp`) and connection (`_adb-tls-connect._tcp`) services.
 */
class AdbMdnsDiscovery(context: Context) {

    private val appContext = context.applicationContext
    private val nsdManager: NsdManager? =
        runCatching { appContext.getSystemService(Context.NSD_SERVICE) as? NsdManager }.getOrNull()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _endpoints = MutableStateFlow(DiscoveredAdbEndpoints())
    val endpoints: StateFlow<DiscoveredAdbEndpoints> = _endpoints.asStateFlow()

    private var resolveQueue = Channel<Pair<Boolean, NsdServiceInfo>>(Channel.UNLIMITED)
    private var resolverJob: Job? = null
    private var pairListener: NsdManager.DiscoveryListener? = null
    private var connectListener: NsdManager.DiscoveryListener? = null

    @Synchronized
    fun start() {
        val manager = nsdManager ?: run {
            _endpoints.update { it.copy(scanning = false, error = "NsdManager unavailable on this device.") }
            return
        }
        if (resolverJob?.isActive == true && pairListener != null) return
        stopInternal()

        resolveQueue = Channel(Channel.UNLIMITED)
        resolverJob = scope.launch {
            for ((isPairing, info) in resolveQueue) {
                val resolved = withTimeoutOrNull(4_000L) { resolveSequentially(manager, info) }
                if (resolved != null) {
                    val endpoint = formatHostPort(resolved)
                    if (endpoint != null) {
                        _endpoints.update { current ->
                            if (isPairing) {
                                current.copy(
                                    pairHostPort = endpoint,
                                    lastUpdatedMs = System.currentTimeMillis(),
                                    error = null
                                )
                            } else {
                                current.copy(
                                    connectHostPort = endpoint,
                                    lastUpdatedMs = System.currentTimeMillis(),
                                    error = null
                                )
                            }
                        }
                    }
                }
            }
        }

        _endpoints.update { it.copy(scanning = true, error = null) }
        pairListener = startServiceDiscovery(manager, PAIRING_SERVICE, isPairing = true)
        connectListener = startServiceDiscovery(manager, CONNECT_SERVICE, isPairing = false)
    }

    @Synchronized
    fun stop() {
        stopInternal()
        _endpoints.update { it.copy(scanning = false) }
    }

    private fun stopInternal() {
        pairListener?.let { listener ->
            runCatching { nsdManager?.stopServiceDiscovery(listener) }
        }
        connectListener?.let { listener ->
            runCatching { nsdManager?.stopServiceDiscovery(listener) }
        }
        pairListener = null
        connectListener = null
        resolverJob?.cancel()
        resolverJob = null
        resolveQueue.close()
    }

    private fun startServiceDiscovery(
        manager: NsdManager,
        serviceType: String,
        isPairing: Boolean
    ): NsdManager.DiscoveryListener? {
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {}

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                resolveQueue.trySend(isPairing to serviceInfo)
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                if (isPairing) {
                    _endpoints.update { it.copy(pairHostPort = null) }
                }
            }

            override fun onDiscoveryStopped(serviceType: String) {}

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                synchronized(this@AdbMdnsDiscovery) {
                    if (isPairing) pairListener = null else connectListener = null
                }
                runCatching { manager.stopServiceDiscovery(this) }
                _endpoints.update { it.copy(error = "mDNS discovery error ($errorCode) on $serviceType") }
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }
        return runCatching {
            manager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
            listener
        }.getOrElse { err ->
            _endpoints.update { it.copy(error = err.message ?: "mDNS failed to start") }
            null
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun resolveSequentially(
        manager: NsdManager,
        serviceInfo: NsdServiceInfo
    ): NsdServiceInfo? = suspendCancellableCoroutine { cont ->
        runCatching {
            manager.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                override fun onResolveFailed(si: NsdServiceInfo, errorCode: Int) {
                    if (cont.isActive) cont.resume(null)
                }

                override fun onServiceResolved(si: NsdServiceInfo) {
                    if (cont.isActive) cont.resume(si)
                }
            })
        }.onFailure {
            if (cont.isActive) cont.resume(null)
        }
    }

    @Suppress("DEPRECATION")
    private fun formatHostPort(info: NsdServiceInfo): String? {
        val port = info.port
        if (port <= 0) return null
        val hostAddr = (info.host as? Inet4Address)?.hostAddress
            ?: info.host?.hostAddress
            ?.substringBefore('%')
            ?.trimStart('/')
            ?.takeIf { it.isNotBlank() && !it.startsWith("fe80", ignoreCase = true) }
            ?: "127.0.0.1"
        return if (hostAddr.contains(':')) "[$hostAddr]:$port" else "$hostAddr:$port"
    }

    companion object {
        const val PAIRING_SERVICE = "_adb-tls-pairing._tcp."
        const val CONNECT_SERVICE = "_adb-tls-connect._tcp."
    }
}
