package com.whitegame.app.connection

import org.junit.Assert.assertEquals
import org.junit.Test

class SystemDnsTest {
    @Test
    fun displaysReplyFromActualResolverAndDoesNotClaimAnUnansweredSelection() {
        val selected = TunnelBus.Event.SystemDns("127.0.0.2, 1.1.1.1")
        assertEquals("Waiting for a DNS reply", selected.label)
        assertEquals("No DNS reply", selected.copy(error = "No server answered").label)
        assertEquals("1.1.1.1", selected.copy(responding = "1.1.1.1").label)
        assertEquals("Android default", TunnelBus.Event.SystemDns(null).label)
    }
}
