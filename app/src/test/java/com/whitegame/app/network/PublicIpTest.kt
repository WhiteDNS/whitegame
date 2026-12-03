package com.whitegame.app.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PublicIpTest {
    @Test
    fun readsTheIpLineFromCloudflareTrace() {
        assertEquals("203.0.113.7", PublicIp.parse("fl=1f1\nh=1.1.1.1\nip=203.0.113.7\nts=1.2\n"))
        assertEquals("2001:db8::7", PublicIp.parse("ip=2001:db8::7"))
        assertNull(PublicIp.parse("h=1.1.1.1\nip=\n"))
    }

    @Test
    fun readsTheExitCountry() {
        assertEquals("TH", PublicIp.country("ip=104.28.214.151\nloc=TH\nwarp=on\n"))
        assertEquals("DE", PublicIp.country("loc=de"))
        assertNull(PublicIp.country("loc=XX"))
        assertNull(PublicIp.country("loc=T1"))
        assertNull(PublicIp.country("ip=203.0.113.7\n"))
    }

    @Test
    fun traceRequiresAnIpAndSupportsIpv6Routes() {
        assertNull(PublicIp.parseExit("loc=DE"))
        assertEquals(PublicIp.Exit("203.0.113.7", "DE"), PublicIp.parseExit("ip=203.0.113.7\nloc=DE"))
        assertEquals("https://[2606:4700:4700::1111]/cdn-cgi/trace", PublicIp.traceUrl(PublicIp.IPV6))
    }
}
