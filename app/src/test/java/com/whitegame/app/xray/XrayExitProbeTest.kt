package com.whitegame.app.xray

import com.whitegame.app.network.PublicIp
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class XrayExitProbeTest {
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
