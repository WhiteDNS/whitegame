package com.whitegame.app.network

import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL

/**
 * This device's public IP as Cloudflare sees it, for DNS services that only answer registered
 * ("access") IPs. Through a connected tunnel it is the tunnel's exit address instead.
 */
object PublicIp {
    const val IPV4 = "1.1.1.1"
    const val IPV6 = "2606:4700:4700::1111"

    /** The address and the country (ISO 3166 code, from Cloudflare's own lookup) the internet sees. */
    data class Exit(val ip: String, val country: String?)

    /** Blocking; call off the main thread. */
    fun lookup(timeoutMs: Int = 5000): String = exit(timeoutMs).ip

    /** Blocking; call off the main thread. */
    fun exit(timeoutMs: Int = 5000, proxy: Proxy? = null, host: String = IPV4,
             open: ((URL) -> java.net.URLConnection)? = null): Exit {
        val url = URL(traceUrl(host))
        val connection = (open?.invoke(url) ?: if (proxy == null) url.openConnection() else url.openConnection(proxy)) as HttpURLConnection
        try {
            connection.connectTimeout = timeoutMs
            connection.readTimeout = timeoutMs
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            return parseExit(body) ?: throw IllegalStateException("Cloudflare did not report an IP address")
        } finally {
            connection.disconnect()
        }
    }

    internal fun traceUrl(host: String = IPV4): String = URL("https", host, "/cdn-cgi/trace").toExternalForm()

    internal fun parseExit(trace: String): Exit? = parse(trace)?.let { Exit(it, country(trace)) }

    internal fun parse(trace: String): String? = field(trace, "ip")

    /** Two-letter country code; "XX" and Tor's "T1" are not countries. */
    internal fun country(trace: String): String? =
        field(trace, "loc")?.uppercase()?.takeIf { it.matches(Regex("[A-Z]{2}")) && it != "XX" && it != "T1" }

    private fun field(trace: String, name: String): String? =
        trace.lineSequence().firstOrNull { it.startsWith("$name=") }?.substringAfter('=')?.trim()?.takeIf { it.isNotEmpty() }
}
