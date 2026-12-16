package com.whitegame.app.network

import java.net.InetSocketAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UdpRouteRankingTest {
    private val target = InetSocketAddress("192.0.2.1", 3478)

    @Test fun ranksByLossThenMedianThenJitterAndSkipsSparseResults() {
        val sparse = route("Sparse", listOf(10, null), listOf(null, null))
        val lossy = route("Lossy", listOf(10, 10), listOf(10, null))
        val slow = route("Slow", listOf(90, 90), listOf(90, 90))
        val variable = route("Variable", listOf(20, 80), listOf(20, 80))
        val steady = route("Steady", listOf(48, 52), listOf(48, 52))

        val result = UdpRouteRanking(target, listOf(sparse, lossy, slow, variable, steady))
        assertEquals(listOf(steady, variable, slow, lossy, sparse), result.ranked)
        assertEquals(steady, result.recommended)
        assertEquals(4L, steady.jitter)
        assertNull(UdpRouteRanking(target, listOf(sparse)).recommended)
    }

    private fun route(name: String, vararg rounds: List<Long?>) =
        UdpRouteResult(name, rounds.map { UdpRouteProbe.Result(it, emptySet()) })
}
