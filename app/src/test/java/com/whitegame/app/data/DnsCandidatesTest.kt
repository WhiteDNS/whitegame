package com.whitegame.app.data

import com.whitegame.app.model.DnsItem
import org.junit.Assert.*
import org.junit.Test

class DnsCandidatesTest {
    @Test fun resolverRankingPrefersRepliesAndConsistency() {
        val base = DnsData.fallback().first()
        val fast = base.copy(ip = "192.0.2.1", pingMs = 10, lossPct = 20, jitterMs = 2)
        val variable = base.copy(ip = "192.0.2.2", pingMs = 20, lossPct = 0, jitterMs = 20)
        val consistent = base.copy(ip = "192.0.2.3", pingMs = 100, lossPct = 0, jitterMs = 3)
        assertEquals(listOf(consistent, variable, fast), DnsData.rankResolvers(listOf(fast, variable, consistent)))
    }
    @Test fun boundedQuickScanIncludesEveryRequestedResolverAndKeepsOtherEntries() {
        val local = (1..35).map { DnsItem(it, "10.0.0.$it", "Local", "") }
        val public = DnsData.preferredScanIps.mapIndexed { i, ip -> DnsItem(i + 36, ip, "Public", "") }
        val candidates = DnsData.scanCandidates(local + public + public)
        assertEquals(30, candidates.size)
        assertTrue(candidates.map { it.ip }.containsAll(DnsData.preferredScanIps))
        assertEquals(30, candidates.map { it.ip }.distinct().size)
        assertTrue(candidates.any { it.ip == "10.0.0.1" })
    }
}
