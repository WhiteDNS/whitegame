package com.whitegame.app.network

import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL

/**
 * This device's public IP as Cloudflare sees it, for DNS services that only answer registered
 * ("access") IPs. Through a connected tunnel it is the tunnel's exit address instead.
 */
object PublicIp {
    private const val TRACE = "https://1.1.1.1/cdn-cgi/trace"

    /** The address and the country (ISO 3166 code, from Cloudflare's own lookup) the internet sees. */
    data class Exit(val ip: String, val country: String?)

    /** Blocking; call off the main thread. */
    fun lookup(timeoutMs: Int = 5000): String = exit(timeoutMs).ip

    /** Blocking; call off the main thread. */
    fun exit(timeoutMs: Int = 5000, proxy: Proxy? = null): Exit {
        val url = URL(TRACE)
        val connection = (if (proxy == null) url.openConnection() else url.openConnection(proxy)) as HttpURLConnection
        try {
            connection.connectTimeout = timeoutMs
            connection.readTimeout = timeoutMs
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val ip = parse(body) ?: throw IllegalStateException("Cloudflare did not report an IP address")
            return Exit(ip, country(body))
        } finally {
            connection.disconnect()
        }
    }

    internal fun parse(trace: String): String? = field(trace, "ip")

    /** Two-letter country code; "XX" and Tor's "T1" are not countries. */
    internal fun country(trace: String): String? =
        field(trace, "loc")?.uppercase()?.takeIf { it.matches(Regex("[A-Z]{2}")) && it != "XX" && it != "T1" }

    private fun field(trace: String, name: String): String? =
        trace.lineSequence().firstOrNull { it.startsWith("$name=") }?.substringAfter('=')?.trim()?.takeIf { it.isNotEmpty() }
}
