package com.whitegame.app.xray

import com.whitegame.app.network.PublicIp
import java.net.InetSocketAddress
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class XrayExitProbeTest {
    @Test fun isolatedComparisonOnlyForwardsUdpToTheChosenDestination() {
        val parsed = XrayConfig.parse("vless://00000000-0000-0000-0000-000000000001@example.com:443")
        val target = InetSocketAddress("192.0.2.1", 3478)
        val config = JSONObject(XrayConfig.isolatedUdpConfig(parsed, target, 23456, "test-password", fragment = false))
        assertEquals(1, config.getJSONArray("inbounds").length())
        assertEquals("socks", config.getJSONArray("inbounds").getJSONObject(0).getString("protocol"))
        val rules = config.getJSONObject("routing").getJSONArray("rules")
        assertEquals("192.0.2.1", rules.getJSONObject(1).getJSONArray("ip").getString(0))
        assertEquals("udp", rules.getJSONObject(1).getString("network"))
        assertEquals(3478, rules.getJSONObject(1).getInt("port"))
        assertEquals("proxy", rules.getJSONObject(1).getString("outboundTag"))
        assertEquals("block", rules.getJSONObject(2).getString("outboundTag"))
    }

    @Test fun udpProbeOnlyRoutesAuthenticatedUdpThroughTheActiveOutbound() {
        val parsed = XrayConfig.parse("vless://00000000-0000-0000-0000-000000000001@example.com:443")
        val root = JSONObject(XrayConfig.withUdpProbe(XrayConfig.tunConfig(parsed, emptyList()), 23456, "session-password"))
        val listener = root.getJSONArray("inbounds").getJSONObject(1)
        assertEquals("socks", listener.getString("protocol"))
        assertEquals("127.0.0.1", listener.getString("listen"))
        val settings = listener.getJSONObject("settings")
        assertEquals("password", settings.getString("auth"))
        assertEquals(true, settings.getBoolean("udp"))
        assertEquals("session-password", settings.getJSONArray("accounts").getJSONObject(0).getString("pass"))

        val rules = root.getJSONObject("routing").getJSONArray("rules")
        assertEquals("block", rules.getJSONObject(0).getString("outboundTag"))
        assertEquals("10.0.0.0/8", rules.getJSONObject(0).getJSONArray("ip").getString(0))
        val allow = rules.getJSONObject(1)
        assertEquals(listener.getString("tag"), allow.getJSONArray("inboundTag").getString(0))
        assertEquals(XrayConfig.UDP_PROBE_USER, allow.getJSONArray("user").getString(0))
        assertEquals("udp", allow.getString("network"))
        assertEquals("proxy", allow.getString("outboundTag"))
        assertEquals("block", rules.getJSONObject(2).getString("outboundTag"))
        assertEquals("direct", rules.getJSONObject(3).getString("outboundTag"))
    }

    @Test fun probeAuthenticatesAndCannotSelectTheDirectRoute() {
        val parsed = XrayConfig.parse("vless://00000000-0000-0000-0000-000000000001@example.com:443")
        val root = JSONObject(XrayExitProbe(23456, "per-session-password").attach(XrayConfig.tunConfig(parsed, emptyList())))
        val listener = root.getJSONArray("inbounds").getJSONObject(1)
        assertEquals("127.0.0.1", listener.getString("listen"))
        assertEquals("per-session-password", listener.getJSONObject("settings").getJSONArray("accounts")
            .getJSONObject(0).getString("pass"))
        val rules = root.getJSONObject("routing").getJSONArray("rules")
        val permitted = rules.getJSONObject(0)
        assertEquals(listener.getString("tag"), permitted.getJSONArray("inboundTag").getString(0))
        assertEquals(PublicIp.IPV4, permitted.getJSONArray("ip").getString(0))
        assertEquals(443, permitted.getInt("port"))
        assertEquals("proxy", permitted.getString("outboundTag"))
        assertEquals("block", rules.getJSONObject(1).getString("outboundTag"))
        assertEquals("direct", rules.getJSONObject(2).getString("outboundTag"))
    }
}
