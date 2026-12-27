package com.neuron.ai.core.security

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI

/**
 * Pure JVM SSRF guard for validating public HTTP(S) URLs and resolved IP addresses.
 * Blocks loopback, link-local / cloud metadata (169.254.0.0/16), RFC1918 site-local,
 * CGNAT (100.64.0.0/10), unique-local IPv6 (fc00::/7), multicast, and internal hostnames.
 */
object SafeUrlGuard {

    private val BLOCKED_HOSTNAMES = setOf(
        "localhost",
        "localhost.localdomain",
        "ip6-localhost",
        "ip6-loopback",
        "metadata.google.internal",
        "metadata"
    )

    fun validatePublicHttpUrl(rawUrl: String): String? {
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull()
            ?: return "Invalid URL."
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") {
            return "Blocked unsupported URL scheme '${uri.scheme ?: "none"}'."
        }
        val host = uri.host?.trim()?.trimStart('[')?.trimEnd(']')?.lowercase()
            ?.takeIf { it.isNotBlank() }
            ?: return "Missing URL host."
        if (isBlockedHostname(host)) {
            return "Blocked private/internal hostname '$host'."
        }
        val resolved = runCatching { InetAddress.getAllByName(host) }.getOrNull()
            ?: return null // Let HTTP client surface DNS failure cleanly as transient
        if (resolved.any { !isPublicIpAddress(it) }) {
            return "Blocked non-public IP address for host '$host'."
        }
        return null
    }

    fun isPublicHttpUrl(rawUrl: String): Boolean = validatePublicHttpUrl(rawUrl) == null

    fun isBlockedHostname(host: String): Boolean {
        val h = host.trim().trimEnd('.').lowercase()
        if (h in BLOCKED_HOSTNAMES) return true
        return h.endsWith(".localhost") ||
            h.endsWith(".local") ||
            h.endsWith(".internal") ||
            h.endsWith(".arpa")
    }

    fun isPublicIpAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress ||
            address.isLoopbackAddress ||
            address.isLinkLocalAddress ||
            address.isSiteLocalAddress ||
            address.isMulticastAddress
        ) {
            return false
        }
        val bytes = address.address
        return when (address) {
            is Inet4Address -> isPublicIpv4Bytes(bytes)
            is Inet6Address -> {
                if (bytes.size != 16) return false
                // Unwrap IPv4-mapped IPv6 (::ffff:0:0/96) in case JVM kept Inet6Address
                val isV4Mapped = (0..9).all { bytes[it].toInt() == 0 } &&
                    bytes[10] == 0xff.toByte() &&
                    bytes[11] == 0xff.toByte()
                if (isV4Mapped) {
                    return isPublicIpv4Bytes(bytes.copyOfRange(12, 16))
                }
                val first = bytes[0].toInt() and 0xFF
                val second = bytes[1].toInt() and 0xFF
                // Unique Local IPv6 (fc00::/7)
                if ((first and 0xFE) == 0xFC) return false
                // Site-local deprecated fec0::/10 or link-local fe80::/10
                if (first == 0xFE && (second and 0xC0) in listOf(0x80, 0xC0)) return false
                // Teredo / documentation / unspecified ::/128
                if (bytes.all { it.toInt() == 0 }) return false
                if (first == 0x20 && second == 0x01 &&
                    (bytes[2].toInt() and 0xFF) == 0x0D && (bytes[3].toInt() and 0xFF) == 0xB8
                ) {
                    return false
                }
                true
            }
            else -> false
        }
    }

    private fun isPublicIpv4Bytes(b: ByteArray): Boolean {
        if (b.size != 4) return false
        val a = b[0].toInt() and 0xFF
        val c = b[1].toInt() and 0xFF
        return when {
            a == 0 -> false // 0.0.0.0/8 "this network"
            a == 10 -> false // 10.0.0.0/8
            a == 127 -> false // 127.0.0.0/8 loopback
            a == 169 && c == 254 -> false // 169.254.0.0/16 link-local / metadata
            a == 172 && c in 16..31 -> false // 172.16.0.0/12
            a == 192 && c == 168 -> false // 192.168.0.0/16
            a == 100 && c in 64..127 -> false // 100.64.0.0/10 CGNAT
            a == 192 && c == 0 && (b[2].toInt() and 0xFF) == 0 -> false // 192.0.0.0/24
            a == 192 && c == 0 && (b[2].toInt() and 0xFF) == 2 -> false // TEST-NET-1
            a == 198 && c in 18..19 -> false // 198.18.0.0/15 benchmarking
            a == 198 && c == 51 && (b[2].toInt() and 0xFF) == 100 -> false // TEST-NET-2
            a == 203 && c == 0 && (b[2].toInt() and 0xFF) == 113 -> false // TEST-NET-3
            a >= 224 -> false // multicast & reserved 224.0.0.0+
            else -> true
        }
    }
}
