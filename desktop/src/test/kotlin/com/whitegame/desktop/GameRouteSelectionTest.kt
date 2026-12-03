package com.whitegame.desktop

import com.whitegame.app.network.ProbeStats
import com.whitegame.app.network.UdpRouteProbe
import com.whitegame.app.xray.XrayConfig
import java.net.InetAddress
import java.net.InetSocketAddress
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GameRouteSelectionTest {
    private val goodHttps = ProbeStats.from(listOf(30, 31, 32))

    private fun route(id: String?, samples: List<Long?>, https: ProbeStats = goodHttps) =
        GameRouteTest(id ?: "current", https, profileId = id, udp = UdpRouteProbe.Result(samples, emptySet()))

    @Test fun selectsTheStableRouteOverFasterLossyAndHttpsOnlyRoutes() {
        val quickWithLoss = route("quick", listOf(7, 8, 8, 9, 7, 8, null, null))
        val stable = route("stable", listOf(31, 31, 32, 30, 31, 30, 31, 34))
        val spikes = route("spikes", listOf(25, 15, 10, 60, 15, 20, 15, 70))
        val httpsOnly = route("https-only", List(8) { null })
        val blockedHttps = route("blocked-https", List(8) { 3 }, ProbeStats.from(listOf(null, null, 15)))
        val report = GameTest("example.com", 1, listOf(quickWithLoss, httpsOnly, spikes, stable, blockedHttps))
        assertEquals(listOf("stable", "spikes", "quick"), report.gameRoutes().map { it.profileId })
    }

    @Test fun retainsTheCurrentRouteWhenTwoPathsMeasureTheSame() {
        val samples = List(8) { 12L }
        val report = GameTest("example.com", 1, listOf(route("proxy", samples), route(null, samples)))
        assertEquals(2, report.gameRoutes().size)
        assertEquals(null, report.gameRoutes().first().profileId)
    }

    @Test fun xrayComparisonScopeAllowsOnlyThePublisherAndTheUdpProbe() {
        val sample = XrayConfig.parse("vless://00000000-0000-0000-0000-000000000001@example.com:443")
        val endpoint = InetSocketAddress(InetAddress.getByName("192.0.2.3"), 3478)
        val config = JSONObject(DesktopProbes.gameSocksConfig(listOf(10080 to sample), listOf("example.net"), endpoint))
        val rules = config.getJSONObject("routing").getJSONArray("rules")
        assertEquals("blackhole", config.getJSONArray("outbounds").getJSONObject(0).getString("protocol"))
        assertTrue(config.getJSONArray("inbounds").getJSONObject(0).getJSONObject("settings").getBoolean("udp"))
        assertEquals(2, rules.length())
        assertEquals("tcp", rules.getJSONObject(0).getString("network"))
        assertEquals("full:example.net", rules.getJSONObject(0).getJSONArray("domain").getString(0))
        assertEquals(443, rules.getJSONObject(0).getInt("port"))
        val udp = rules.getJSONObject(1)
        assertEquals("udp", udp.getString("network"))
        assertEquals("192.0.2.3", udp.getJSONArray("ip").getString(0))
        assertEquals(3478, udp.getInt("port"))
        assertEquals("in0", udp.getJSONArray("inboundTag").getString(0))
        assertEquals("proxy0", udp.getString("outboundTag"))
    }
}
