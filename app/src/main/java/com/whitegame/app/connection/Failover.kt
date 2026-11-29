package com.whitegame.app.connection

/**
 * Picks what to switch to the moment a connection times out or its path dies: each saved
 * option is tried at most once per run, fastest last-measured latency first. Options never
 * measured keep their saved order behind the measured ones.
 */
object Failover {
    fun <T> next(candidates: List<T>, tried: Set<T>, latencyMs: (T) -> Long?): T? =
        candidates.filter { it !in tried }
            .sortedWith(compareBy(nullsLast()) { latencyMs(it) })
            .firstOrNull()

    /** Live tuning in competitive mode: give up on a silent path and a slow handshake sooner. */
    fun deadPathMs(competitive: Boolean) = if (competitive) 15_000L else 45_000L
    fun connectTimeoutMs(competitive: Boolean, xray: Boolean) = when {
        competitive -> if (xray) 15_000L else 10_000L
        else -> if (xray) 30_000L else 20_000L
    }

    /** Competitive mode keeps NAT mappings warm on mobile networks without flooding the link. */
    const val COMPETITIVE_KEEPALIVE = 15
}
