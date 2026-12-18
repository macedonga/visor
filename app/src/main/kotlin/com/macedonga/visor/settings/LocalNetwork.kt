package com.macedonga.visor.settings

import android.net.Uri
import java.net.Inet6Address
import java.net.InetAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull

/** An address on the home network: private ranges, link-local, .local and the like, a bare host name. */
internal fun isLocalAddress(url: String): Boolean {
    val host = hostOf(url) ?: return false
    if (host == "localhost" || host.startsWith("127.")) return false
    // Uri keeps an IPv6 literal's brackets.
    if (':' in host) {
        val v6 = host.trim('[', ']')
        return v6.startsWith("fe80") || v6.startsWith("fc") || v6.startsWith("fd")
    }
    val v4 = host.split('.').mapNotNull { it.toIntOrNull() }.takeIf { it.size == 4 }
    if (v4 != null) {
        return v4[0] == 10 || (v4[0] == 192 && v4[1] == 168) || (v4[0] == 172 && v4[1] in 16..31) || (v4[0] == 169 && v4[1] == 254)
    }
    return '.' !in host || listOf(".local", ".lan", ".home", ".home.arpa", ".internal").any { host.endsWith(it) }
}

/** [isLocalAddress], or an ordinary domain name that resolves to a home-network address (#184). */
internal suspend fun reachesLocalNetwork(url: String): Boolean {
    if (isLocalAddress(url)) return true
    val host = hostOf(url) ?: return false
    val addresses = withTimeoutOrNull(RESOLVE_MS) {
        runInterruptible(Dispatchers.IO) { runCatching { InetAddress.getAllByName(host).toList() }.getOrNull() }
    }
    return addresses.orEmpty().any {
        it.isSiteLocalAddress || it.isLinkLocalAddress || (it is Inet6Address && it.address[0].toInt() and 0xfe == 0xfc)
    }
}

private fun hostOf(url: String): String? = runCatching { Uri.parse(url.trim()).host }.getOrNull()?.lowercase()?.takeIf { it.isNotEmpty() }

private const val RESOLVE_MS = 3_000L
