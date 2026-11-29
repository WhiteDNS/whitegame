package com.whitegame.app.connection

import com.whitegame.app.i18n.tr
import kotlin.math.abs

/**
 * The game whose servers the live ping measures. The app cannot see which match server a game
 * joined, so it samples the game's catalog endpoints through the tunnel instead.
 */
data class PingTarget(val name: String, val hosts: List<String>) {
    companion object {
        /** Used until a game is picked: the tunnel's own path to a nearby anycast edge. */
        val DEFAULT = PingTarget("Cloudflare", listOf("1.1.1.1"))
    }
}

data class PingStats(val ms: Long, val jitterMs: Long, val lossPct: Int) {
    /** One line for the notification and window title, e.g. "42 ms · ±3 ms · 0% loss". */
    fun summary(): String = tr("%s ms · ±%s ms · %s%% loss", ms, jitterMs, lossPct)
}

/** Rolling window of the latest samples; a null sample is a probe that got no answer. */
class PingWindow(private val size: Int = 15) {
    private val samples = ArrayDeque<Long?>()

    @Synchronized
    fun add(ms: Long?) {
        samples.addLast(ms)
        while (samples.size > size) samples.removeFirst()
    }

    @Synchronized
    fun clear() = samples.clear()

    @Synchronized
    fun stats(): PingStats? {
        val answered = samples.filterNotNull()
        if (answered.isEmpty()) return null
        val jitter = answered.zipWithNext { a, b -> abs(a - b) }.takeIf { it.isNotEmpty() }?.average() ?: 0.0
        val loss = (samples.size - answered.size) * 100 / samples.size
        // The latest answer is the live number; jitter and loss describe the recent window.
        return PingStats(answered.last(), Math.round(jitter), loss)
    }
}
