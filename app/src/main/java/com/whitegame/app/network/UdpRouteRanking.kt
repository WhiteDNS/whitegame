package com.whitegame.app.network

import java.net.InetSocketAddress
import kotlin.math.abs

internal data class UdpRouteResult(val name: String, val rounds: List<UdpRouteProbe.Result>) {
    private val samples = rounds.flatMap { it.samples }
    private val replies = samples.filterNotNull().sorted()
    private val changes = rounds.flatMap { round ->
        round.samples.zipWithNext().mapNotNull { (a, b) -> if (a != null && b != null) abs(a - b) else null }
    }

    val attempts = samples.size
    val successful = replies.size
    val loss = samples.takeIf { it.isNotEmpty() }?.let { 100.0 * (attempts - successful) / attempts }
    val median = replies.takeIf { it.isNotEmpty() }?.let { (it[(it.size - 1) / 2] + it[it.size / 2]) / 2 }
    val jitter = changes.takeIf { it.isNotEmpty() }?.average()?.toLong()
    val canRecommend = rounds.size == UdpRouteRanking.ROUNDS && successful >= 2
}

internal class UdpRouteRanking(val target: InetSocketAddress, routes: List<UdpRouteResult>) {
    val ranked = routes.sortedWith(
        compareByDescending<UdpRouteResult> { it.canRecommend }
            .thenBy { it.loss ?: Double.MAX_VALUE }
            .thenBy { it.median ?: Long.MAX_VALUE }
            .thenBy { it.jitter ?: Long.MAX_VALUE }
    )
    val recommended = ranked.firstOrNull()?.takeIf { it.canRecommend }

    companion object {
        const val ROUNDS = 2
    }
}
