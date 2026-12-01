package com.whitegame.app.network

/**
 * Some networks answer every DNS query on port 53 themselves, whatever server the device asks,
 * so no DNS setting can take effect there. Unrelated public resolvers normally reach Akamai's
 * whoami name from different addresses; when they all report the same one, something on the
 * path answered for them.
 */
object DnsInterception {
    private val probes = listOf("8.8.8.8", "9.9.9.9", "1.1.1.1")
    private const val WHOAMI = "whoami.akamai.net"

    data class Result(val intercepted: Boolean, val answeredBy: String?)

    /** Blocking; call off the main thread. Null when too few resolvers answered to tell. */
    fun detect(lookup: (server: String) -> String? = { server ->
        DnsClient.query(server, WHOAMI, timeoutMs = 3000)?.ips?.firstOrNull()
    }): Result? {
        val seen = probes.mapNotNull(lookup)
        if (seen.size < 2) return null
        val intercepted = seen.toSet().size == 1
        return Result(intercepted, seen.first().takeIf { intercepted })
    }
}
