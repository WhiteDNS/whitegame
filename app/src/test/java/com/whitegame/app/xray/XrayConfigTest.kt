package com.whitegame.app.xray

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONArray
import org.json.JSONObject
import com.whitegame.app.connection.ConfigException
import java.net.URLEncoder
import java.util.Base64

class XrayConfigTest {
    private val link = "vless://00000000-0000-0000-0000-000000000001@example.com:443?security=tls&type=ws&path=%2Fgame&host=edge.example.com#Game"
    private val pin = "ab".repeat(32)

    @Test fun shareLinkPreservesTransportAndTls() {
        val parsed = XrayConfig.parse(link)
        assertEquals("example.com", parsed.host)
        assertEquals(443, parsed.port)
        val stream = parsed.outbound.getJSONObject("streamSettings")
        assertEquals("ws", stream.getString("network"))
        assertEquals("tls", stream.getString("security"))
        assertEquals("/game", stream.getJSONObject("wsSettings").getString("path"))
    }
    @Test fun comparisonBuildsSeparateLoopbackInbounds() {
        val config = JSONObject(XrayConfig.socksConfig(listOf(18080 to XrayConfig.parse(link), 18081 to XrayConfig.parse(link))))
        val inbounds = config.getJSONArray("inbounds")
        assertEquals(2, inbounds.length())
        assertEquals("127.0.0.1", inbounds.getJSONObject(0).getString("listen"))
        assertEquals(18081, inbounds.getJSONObject(1).getInt("port"))
        assertEquals(2, config.getJSONObject("routing").getJSONArray("rules").length())
    }

    @Test fun configSpeedListenerOnlyRoutesTheCloudflareHost() {
        val config = JSONObject(XrayConfig.speedSocksConfig(18080, XrayConfig.parse(link)))
        val inbound = config.getJSONArray("inbounds").getJSONObject(0)
        assertEquals("127.0.0.1", inbound.getString("listen"))
        assertFalse(inbound.getJSONObject("settings").getBoolean("udp"))
        val outbounds = config.getJSONArray("outbounds")
        assertEquals("blackhole", outbounds.getJSONObject(0).getString("protocol"))
        assertEquals("vless", outbounds.getJSONObject(1).getString("protocol"))
        val rules = config.getJSONObject("routing").getJSONArray("rules")
        assertEquals(1, rules.length())
        val allowed = rules.getJSONObject(0)
        assertEquals("full:speed.cloudflare.com", allowed.getJSONArray("domain").getString(0))
        assertEquals("tcp", allowed.getString("network"))
        assertEquals(443, allowed.getInt("port"))
        assertEquals(outbounds.getJSONObject(1).getString("tag"), allowed.getString("outboundTag"))
    }
    @Test fun jsonOutboundCanBeTested() {
        val parsed = XrayConfig.parse(link)
        val restored = XrayConfig.parse(parsed.outbound.toString())
        assertEquals(parsed.host, restored.host)
        assertEquals("vless", JSONObject(XrayConfig.delayConfig(restored)).getJSONArray("outbounds").getJSONObject(0).getString("protocol"))
    }

    @Test fun vmessUrisSupportOmittedQueriesAndPreserveTheExplicitCipher() {
        val uri = "vmess://00000000-0000-0000-0000-000000000001@example.com:443"
        assertEquals("vmess", XrayConfig.parse("$uri#VMess").protocol)
        val cipher = XrayConfig.parse("$uri?encryption=chacha20-poly1305#VMess").outbound.getJSONObject("settings")
        assertEquals("chacha20-poly1305", cipher.getString("security"))
    }

    @Test fun parsedIpv6LinksNeverReplaceAnInvalidExplicitPortWithTheDefault() {
        val uri = "trojan://fixture@[2001:db8::1]"
        assertEquals("[2001:db8::1]:443", XrayConfig.parse(uri).endpoint)
        for (suffix in listOf(":wrong", ":", "extra", ":65536")) {
            assertThrows(ConfigException::class.java) { XrayConfig.parse(uri + suffix) }
        }
    }

    @Test fun unknownSecurityAndRemovedTransportsAreRejectedAtImport() {
        val cases = listOf(
            link.replace("security=tls", "security=xtls"),
            link.replace("type=ws", "type=h2"),
            XrayConfig.parse(link).outbound.apply {
                getJSONObject("streamSettings").put("network", "http")
            }.toString()
        )
        for (input in cases) assertThrows(ConfigException::class.java) { XrayConfig.parse(input) }
    }

    @Test fun picksAProxyAfterTheCoresDirectAndBlockAliases() {
        val root = JSONObject().put("outbounds", JSONArray()
            .put(JSONObject().put("protocol", "direct"))
            .put(JSONObject().put("protocol", "block"))
            .put(XrayConfig.parse(link).outbound))
        assertEquals("vless", XrayConfig.parse(root.toString()).protocol)
    }

    @Test fun usesRemoteHostForImplicitTlsNameAndPreservesEch() {
        val stream = XrayConfig.parse(link.replace("#Game", "&ech=fixture%2B%2F%3D#Game")).outbound.getJSONObject("streamSettings")
        assertEquals("edge.example.com", stream.getJSONObject("wsSettings").getString("host"))
        val tls = stream.getJSONObject("tlsSettings")
        assertEquals("example.com", tls.getString("serverName"))
        assertEquals("fixture+/=", tls.getString("echConfigList"))
    }

    @Test fun xhttpAndKcpKeepTheirTransportParameters() {
        val base = "vless://00000000-0000-0000-0000-000000000001@example.com:443"
        val extra = """{"xmux":{"maxConcurrency":12}}"""
        val xhttp = XrayConfig.parse("$base?type=xhttp&extra=${URLEncoder.encode(extra, "UTF-8")}").outbound
            .getJSONObject("streamSettings")
        val retained = xhttp.getJSONObject("xhttpSettings").getJSONObject("extra")
        assertEquals(12, retained.getJSONObject("xmux").getInt("maxConcurrency"))
        assertThrows(ConfigException::class.java) { XrayConfig.parse("$base?type=xhttp&extra=%5B%5D") }
        assertThrows(ConfigException::class.java) { XrayConfig.parse("$base?type=kcp&fm=%5B%5D") }

        val kcp = XrayConfig.parse("$base?type=mkcp&mtu=1350&tti=40&seed=fixture-seed&headerType=wireguard").outbound
            .getJSONObject("streamSettings")
        assertEquals(1350, kcp.getJSONObject("kcpSettings").getInt("mtu"))
        assertEquals(40, kcp.getJSONObject("kcpSettings").getInt("tti"))
        val legacyMasks = kcp.getJSONObject("finalmask").getJSONArray("udp")
        assertEquals("mkcp-legacy", legacyMasks.getJSONObject(0).getString("type"))
        assertEquals("fixture-seed", legacyMasks.getJSONObject(0).getJSONObject("settings").getString("value"))
        assertEquals("wireguard", legacyMasks.getJSONObject(1).getJSONObject("settings").getString("header"))

        val fm = """{"udp":[{"type":"mkcp-legacy","settings":{"value":"explicit-mask"}}]}"""
        val custom = XrayConfig.parse("$base?type=kcp&seed=fixture-seed&fm=${URLEncoder.encode(fm, "UTF-8")}").outbound
            .getJSONObject("streamSettings").getJSONObject("finalmask")
        assertTrue(custom.similar(JSONObject(fm)))
    }

    @Test fun legacyTlsFlagsLeaveCertificateVerificationEnabled() {
        val vmessJson = """{"add":"example.com","port":443,"id":"00000000-0000-0000-0000-000000000001","tls":"tls","allowInsecure":true}"""
        val vmess = "vmess://" + Base64.getEncoder().encodeToString(vmessJson.toByteArray())
        val links = listOf(
            link.replace("#Game", "&allowInsecure=1#Game"),
            "trojan://password@example.com:443?allow_insecure=true",
            "hy2://password@example.com:443?insecure=1",
            vmess
        )
        for (uri in links) {
            val tls = tlsSettings(XrayConfig.parse(uri).outbound)
            assertFalse(tls.has("allowInsecure"))
            assertFalse(tls.has("pinnedPeerCertSha256"))
            assertFalse(tls.has("verifyPeerCertByName"))
        }
    }

    @Test fun tlsShareLinksUseConfiguredCertificateVerification() {
        val vless = link.replace("#Game", "&sni=edge.example.com&allowInsecure=1&pcs=$pin&vcn=cert.example.com%2Cbackup.example.com#Game")
        val tls = tlsSettings(XrayConfig.parse(vless).outbound)
        assertEquals(pin, tls.getString("pinnedPeerCertSha256"))
        assertEquals("cert.example.com,backup.example.com", tls.getString("verifyPeerCertByName"))
        assertEquals("edge.example.com", tls.getString("serverName"))
        assertFalse(tls.has("allowInsecure"))

        val hysteria = XrayConfig.parse("hysteria2://password@example.com:443?insecure=1&pinSHA256=$pin")
        assertEquals(pin, tlsSettings(hysteria.outbound).getString("pinnedPeerCertSha256"))
    }

    @Test fun importedJsonDropsLegacyFlagAndRetainsTlsSettingsForAllCoreConfigs() {
        val outbound = XrayConfig.parse(link).outbound
        tlsSettings(outbound).put("AllowInsecure", true).put("pinnedPeerCertSha256", pin)
        val fullConfig = JSONObject().put("outbounds", JSONArray().put(outbound))
        for (json in listOf(outbound.toString(), fullConfig.toString())) {
            val parsed = XrayConfig.parse(json)
            val configs = listOf(
                XrayConfig.delayConfig(parsed),
                XrayConfig.socksConfig(listOf(18080 to parsed)),
                XrayConfig.tunConfig(parsed, listOf("1.1.1.1"))
            )
            for (config in configs) {
                val tls = tlsSettings(JSONObject(config).getJSONArray("outbounds").getJSONObject(0))
                assertFalse(tls.has("AllowInsecure"))
                assertEquals(pin, tls.getString("pinnedPeerCertSha256"))
            }
        }
    }

    private fun tlsSettings(outbound: JSONObject): JSONObject =
        outbound.getJSONObject("streamSettings").getJSONObject("tlsSettings")
    @Test fun tlsFragmentSplitsTheClientHelloOfTlsConfigsOnly() {
        val ws = XrayConfig.parse("vless://b1a12105-efa5-4e68-8b13-ea91833723d8@vpn.example.com:443?security=tls&sni=cdn.example.com&type=ws&host=cdn.example.com&path=%2F#ws")
        val root = JSONObject(XrayConfig.tunConfig(ws, listOf("1.1.1.1"), fragment = true))
        val outbounds = root.getJSONArray("outbounds")
        val proxy = outbounds.getJSONObject(0)
        assertEquals("fragment", proxy.getJSONObject("streamSettings").getJSONObject("sockopt").getString("dialerProxy"))
        val fragment = (0 until outbounds.length()).map(outbounds::getJSONObject).single { it.optString("tag") == "fragment" }
        assertEquals("freedom", fragment.getString("protocol"))
        assertEquals("tlshello", fragment.getJSONObject("settings").getJSONObject("fragment").getString("packets"))

        // Off by default, and never for configs without plain TLS.
        assertFalse(XrayConfig.tunConfig(ws, listOf("1.1.1.1")).contains("dialerProxy"))
        val plain = XrayConfig.parse("vless://b1a12105-efa5-4e68-8b13-ea91833723d8@vpn.example.com:80?security=none&type=tcp#plain")
        assertFalse(XrayConfig.tunConfig(plain, listOf("1.1.1.1"), fragment = true).contains("\"fragment\""))
        val reality = XrayConfig.parse("vless://b1a12105-efa5-4e68-8b13-ea91833723d8@vpn.example.com:443?security=reality&sni=www.example.com&pbk=Z84J2IelR9ch3k8VtlVhhs5ycBUlXA7wHBWcBrjqnAw&sid=6ba85179&type=tcp#reality")
        assertFalse(XrayConfig.tunConfig(reality, listOf("1.1.1.1"), fragment = true).contains("dialerProxy"))
    }
}
