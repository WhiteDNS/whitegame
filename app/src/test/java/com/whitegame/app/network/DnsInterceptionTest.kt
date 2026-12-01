package com.whitegame.app.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DnsInterceptionTest {
    @Test
    fun sameAnswerFromUnrelatedResolversMeansInterception() {
        val result = DnsInterception.detect { "172.68.240.182" }
        assertEquals(DnsInterception.Result(true, "172.68.240.182"), result)
    }

    @Test
    fun differentAnswersMeanEachResolverWasReached() {
        val egress = mapOf("8.8.8.8" to "74.125.18.1", "9.9.9.9" to "149.112.121.10", "1.1.1.1" to "172.68.240.182")
        assertEquals(DnsInterception.Result(false, null), DnsInterception.detect { egress[it] })
    }

    @Test
    fun tooFewAnswersCannotTell() {
        assertNull(DnsInterception.detect { if (it == "8.8.8.8") "74.125.18.1" else null })
        assertNull(DnsInterception.detect { null })
    }
}
