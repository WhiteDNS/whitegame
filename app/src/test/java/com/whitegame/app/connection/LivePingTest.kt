package com.whitegame.app.connection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class LivePingTest {
    @Test
    fun windowReportsLatestPingJitterAndLossOverRecentSamples() {
        val window = PingWindow(size = 4)
        assertNull(window.stats())
        listOf(40L, null, 50L, 44L, 46L).forEach(window::add)
        // Oldest sample (40) fell out; window is null, 50, 44, 46.
        assertEquals(PingStats(ms = 46, jitterMs = 4, lossPct = 25), window.stats())
        window.clear()
        assertNull(window.stats())
    }

    @Test
    fun relayReplacesTheSinglePeerEndpointOnly() {
        val config = AwgConfig.parse(
            """
            [Interface]
            PrivateKey = yAnz5TF+lXXJte14tji3zlMNq+hd2rYUIgJBgB3fBmk=
            Address = 10.7.0.2/32

            [Peer]
            PublicKey = xTIBA5rboUvnH4htodjb6e697QjLERt1NAB4mZqp8Dg=
            Endpoint = vpn.example.com:51820
            AllowedIPs = 0.0.0.0/0
            """.trimIndent()
        )
        val relayed = RelayPath.apply(config, " relay.example.com:443 ")
        assertEquals("relay.example.com:443", relayed.peers.single().endpoint)
        assertEquals(config.peers.single().publicKey, relayed.peers.single().publicKey)
        assertEquals("[2001:db8::1]:51820", RelayPath.normalize("[2001:db8::1]:51820"))
        assertThrows(ConfigException::class.java) { RelayPath.normalize("relay.example.com") }
        assertThrows(ConfigException::class.java) { RelayPath.apply(config.copy(peers = config.peers + config.peers), "r:1") }
    }

    @Test
    fun preferredPathIsTheFasterMeasuredOneElseTheRelay() {
        assertEquals(RelayPath.RELAY, RelayPath.preferred(null, null))
        assertEquals(RelayPath.DIRECT, RelayPath.preferred(30, 45))
        assertEquals(RelayPath.RELAY, RelayPath.preferred(60, 45))
        assertEquals(RelayPath.DIRECT, RelayPath.preferred(30, null))
        assertEquals(RelayPath.DIRECT, RelayPath.other(RelayPath.RELAY))
    }
}
