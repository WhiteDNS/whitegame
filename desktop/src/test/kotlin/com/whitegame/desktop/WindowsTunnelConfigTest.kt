package com.whitegame.desktop

import com.whitegame.app.connection.AwgConfig
import com.whitegame.app.connection.ConfigException
import com.whitegame.app.connection.WireGuardProbe
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class WindowsTunnelConfigTest {
    @Test
    fun wireGuardUsesNativeFirewallOnlyWhenRequested() {
        val original = config.peers.single()
        val routed = windowsWireGuardConfig(config, killSwitch = false)

        assertEquals(
            listOf("0.0.0.0/1", "128.0.0.0/1", "::/1", "8000::/1", "192.168.10.0/24"),
            routed.peers.single().allowedIps
        )
        assertEquals(original, routed.peers.single().copy(allowedIps = original.allowedIps))
        assertEquals(config, windowsWireGuardConfig(config, killSwitch = true))
        assertThrows(ConfigException::class.java) {
            windowsWireGuardConfig(
                config.copy(peers = listOf(original.copy(allowedIps = listOf("192.168.10.0/24")))),
                killSwitch = true
            )
        }
    }

    @Test
    fun xrayServerNameBecomesAnAddressButStaysTheTlsNameAndHost() {
        val link = "vless://00000000-0000-0000-0000-000000000001@vpn.example.com:443?security=tls&type=ws&path=%2F#x"
        val profile = com.whitegame.app.xray.XrayConfig.parse(link)
        profile.outbound.getJSONObject("streamSettings").getJSONObject("tlsSettings").remove("serverName")
        val resolved = withServerAddress(profile, "192.0.2.9").outbound
        val server = resolved.getJSONObject("settings")
        val address = server.optJSONArray("vnext")?.getJSONObject(0)?.getString("address") ?: server.getString("address")
        assertEquals("192.0.2.9", address)
        val stream = resolved.getJSONObject("streamSettings")
        assertEquals("vpn.example.com", stream.getJSONObject("tlsSettings").getString("serverName"))
        assertEquals("vpn.example.com", stream.getJSONObject("wsSettings").getString("host"))
    }

    @Test
    fun xrayServerAddressResolutionPreservesInheritedAndLegacyHttpHosts() {
        val link = "vless://00000000-0000-0000-0000-000000000001@vpn.example.com:443?security=tls&sni=edge.example.com&type=ws#x"
        val parsed = com.whitegame.app.xray.XrayConfig.parse(link)
        val automatic = withServerAddress(parsed, "192.0.2.9").outbound.getJSONObject("streamSettings")
        assertEquals("edge.example.com", automatic.getJSONObject("tlsSettings").getString("serverName"))
        assertEquals("", automatic.getJSONObject("wsSettings").optString("host"))

        val stream = parsed.outbound.getJSONObject("streamSettings")
        stream.put("method", "websocket").put("network", "tcp")
        stream.getJSONObject("tlsSettings").remove("serverName")
        stream.getJSONObject("wsSettings").put("headers", JSONObject().put("hOsT", "legacy.example.com"))
        val legacy = withServerAddress(parsed, "192.0.2.9").outbound.getJSONObject("streamSettings")
        assertEquals("", legacy.getJSONObject("wsSettings").optString("host"))
        assertEquals("legacy.example.com", legacy.getJSONObject("wsSettings").getJSONObject("headers").getString("hOsT"))
    }

    @Test
    fun warpTunKeepsReservedBytesAndUsesConfiguredWindowsControls() {
        val warp = config.copy(peers = config.peers.map { it.copy(reserved = listOf(49, 132, 132)) })
        val profile = WireGuardProbe.forSpeedTest(warp)
        val dns = listOf("9.9.9.9")
        val root = JSONObject(windowsXrayConfig(profile, "WGfixture", dns, warp.allowedIps,
            killSwitch = true, wireGuard = true))
        val tun = root.getJSONArray("inbounds").getJSONObject(0).getJSONObject("settings")

        assertEquals("WGfixture", tun.getString("name"))
        assertEquals("auto", tun.getString("autoOutboundsInterface"))
        assertEquals(dns, tun.getJSONArray("dns").toList())
        assertEquals(warp.allowedIps, tun.getJSONArray("autoSystemRoutingTable").toList())
        assertEquals(listOf("all"), tun.getJSONArray("autoSystemWfpBlockLeak").toList())
        // Only Xray's own DNS goes direct, so the endpoint name resolves outside the tunnel it opens.
        val rules = root.getJSONObject("routing").getJSONArray("rules")
        assertEquals(1, rules.length())
        assertEquals(listOf("dns-internal"), rules.getJSONObject(0).getJSONArray("inboundTag").toList())
        assertEquals("direct", rules.getJSONObject(0).getString("outboundTag"))
        assertEquals("dns-internal", root.getJSONObject("dns").getString("tag"))
        val outbound = root.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("wireguard", outbound.getString("protocol"))
        // Pinned to the physical adapter; without it the WireGuard UDP loops into the tunnel.
        assertEquals(PHYSICAL_INTERFACE, outbound.getJSONObject("streamSettings").getJSONObject("sockopt").getString("interface"))
        assertEquals("127.0.0.1:2408", resolvedEndpoint("localhost:2408").replace("[::1]", "127.0.0.1"))
        assertEquals("192.0.2.7:51820", resolvedEndpoint("192.0.2.7:51820"))
        assertEquals("[2001:db8:0:0:0:0:0:1]:443", resolvedEndpoint("[2001:db8::1]:443"))
        assertEquals(listOf(49, 132, 132), outbound.getJSONObject("settings").getJSONArray("reserved").toList())
    }

    @Test
    fun wireGuardIsConnectedOnlyAfterTheFirstHandshake() {
        val directory = java.nio.file.Files.createTempDirectory("wg-status")
        val session = java.nio.file.Files.createDirectories(directory.resolve("windows-network/tunnel"))
        fun status(kind: String, handshake: Long?): WindowsTunnelStatus {
            java.nio.file.Files.writeString(session.resolve("session.json"), JSONObject().put("kind", kind).put("name", "Fixture").toString())
            val state = JSONObject().put("phase", "running").put("detail", "Tunnel running")
            if (handshake != null) state.put("handshake", handshake)
            java.nio.file.Files.writeString(session.resolve("status.json"), state.toString())
            return WindowsTunnels(directory).status()
        }
        val waiting = status("wireguard", null)
        assertFalse(waiting.connected)
        assertEquals(true, waiting.awaitingHandshake)
        assertEquals(true, status("amnezia", 3).connected)
        // Xray reports no handshakes; its running state is already end to end.
        assertEquals(true, status("xray", null).connected)
        directory.toFile().deleteRecursively()
    }

    @Test
    fun serviceStatusSurvivesThePipe() {
        val full = WindowsTunnelStatus(true, "Xray", "Xray tunnel running", 10, 20, 3, "running", "on", false, "xray",
            mode = WindowsConnectionMode.TUN_AND_PROXY, proxyPort = 12345, cloudflareIpv4OnTunnel = false)
        assertEquals(full, windowsTunnelStatus(JSONObject(full.toJson().toString())))
        val empty = WindowsTunnelStatus(false, null, "Disconnected", phase = "stopped")
        assertEquals(empty, windowsTunnelStatus(JSONObject(empty.toJson().toString())))
        assertEquals(WindowsConnectionMode.TUN, windowsTunnelStatus(JSONObject()).mode)
    }

    @Test
    fun proxyModesUseOnlyTheRequestedInbounds() {
        val profile = com.whitegame.app.xray.XrayConfig.parse(
            "vless://00000000-0000-0000-0000-000000000001@vpn.example.com:443?security=tls&type=ws&path=%2F#x"
        )
        for (mode in WindowsConnectionMode.entries) {
            val root = JSONObject(windowsXrayConfig(profile, "WGfixture", listOf("1.1.1.1"), listOf("0.0.0.0/0"),
                false, false, mode = mode, proxyPort = 12345))
            val inbounds = (0 until root.getJSONArray("inbounds").length()).map(root.getJSONArray("inbounds")::getJSONObject)
            assertEquals(mode.usesTun, inbounds.any { it.getString("protocol") == "tun" })
            val proxy = inbounds.firstOrNull { it.getString("protocol") == "socks" }
            assertEquals(mode != WindowsConnectionMode.TUN, proxy != null)
            if (proxy != null) {
                assertEquals("127.0.0.1", proxy.getString("listen"))
                assertEquals(12345, proxy.getInt("port"))
                assertEquals(true, proxy.getJSONObject("settings").getBoolean("udp"))
            }
        }
    }

    private val config = AwgConfig.parse("""
        [Interface]
        PrivateKey = yAnz5TF+lXXJte14tji3zlMNq+hd2rYUIgJBgB3fBmk=
        Address = 10.7.0.2/32, 2001:db8::2/128

        [Peer]
        PublicKey = xTIBA5rboUvnH4htodjb6e697QjLERt1NAB4mZqp8Dg=
        AllowedIPs = 0.0.0.0/0, ::/0, 192.168.10.0/24
        Endpoint = wg.example.com:51820
        PersistentKeepalive = 25
    """.trimIndent())
}
