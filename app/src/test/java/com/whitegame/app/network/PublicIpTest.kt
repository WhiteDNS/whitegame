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
}
