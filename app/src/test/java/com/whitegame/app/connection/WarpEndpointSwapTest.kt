package com.whitegame.app.connection

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class WarpEndpointSwapTest {
    @Test fun scannedEndpointKeepsReservedAndBuildsEngineConfig() {
        val serverKey = "AgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgI="
        val response = JSONObject("""{"config":{"client_id":"MYSE","interface":{"addresses":{"v4":"172.16.0.2"}},
            "peers":[{"public_key":"$serverKey","endpoint":{"host":"engage.cloudflareclient.com:2408","ports":[2408]}}]}}""")
        val config = AwgConfig.parse(WarpProvisioning.fromResponse("AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=", response).confText)
        // What "Use best" saves after an endpoint scan.
        val scanned = AwgConfig.parse(config.copy(peers = listOf(config.peers.single().copy(endpoint = "[2606:4700:d0::1]:500"))).toConfText())
        assertEquals(listOf(49, 132, 132), scanned.peers.single().reserved)
        // What the service hands the engine once the Reserved relay stands in for the endpoint.
        val engine = scanned.copy(peers = scanned.peers.map { it.copy(endpoint = "127.0.0.1:5555", reserved = emptyList()) })
            .toUapi { InetAddress.getByName(it) }
        assertTrue(engine.contains("endpoint=127.0.0.1:5555"))
    }
}
