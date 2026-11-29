package com.whitegame.app.network

import java.net.HttpURLConnection
import java.net.URL

/**
 * This device's public IP as Cloudflare sees it, for DNS services that only answer registered
 * ("access") IPs. Through a connected tunnel it is the tunnel's exit address instead.
 */
object PublicIp {
    private const val TRACE = "https://1.1.1.1/cdn-cgi/trace"

    /** Blocking; call off the main thread. */
    fun lookup(timeoutMs: Int = 5000): String {
        val connection = URL(TRACE).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = timeoutMs
            connection.readTimeout = timeoutMs
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            return parse(body) ?: throw IllegalStateException("Cloudflare did not report an IP address")
        } finally {
            connection.disconnect()
        }
    }

    internal fun parse(trace: String): String? =
        trace.lineSequence().firstOrNull { it.startsWith("ip=") }?.substringAfter("ip=")?.trim()?.takeIf { it.isNotEmpty() }
}
