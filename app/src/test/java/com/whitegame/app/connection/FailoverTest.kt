package com.whitegame.app.connection

import com.whitegame.app.log.EventLog
import com.whitegame.app.log.LogLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FailoverTest {
    private val latency = mapOf("a" to 80L, "b" to 35L, "c" to null, "d" to 120L)

    @Test fun fastestUntriedComesFirstAndUnmeasuredLast() {
        val tried = mutableSetOf<String>()
        val order = mutableListOf<String>()
        while (true) {
            val pick = Failover.next(listOf("a", "b", "c", "d"), tried) { latency[it] } ?: break
            order += pick
            tried += pick
        }
        assertEquals(listOf("b", "a", "d", "c"), order)
    }

    @Test fun nothingLeftAfterEveryOptionWasTried() {
        assertNull(Failover.next(listOf("a", "b"), setOf("a", "b")) { latency[it] })
    }

    @Test fun logKeepsNewestFirstAndCollapsesRepeats() {
        EventLog.clear()
        EventLog.add(LogLevel.INFO, "Connected", at = 1)
        EventLog.add(LogLevel.INFO, "Connected", at = 2)
        EventLog.add(LogLevel.WARN, "Switched", at = 3)
        assertEquals(listOf("Switched", "Connected"), EventLog.entries.value.map { it.text })
        EventLog.clear()
    }
}
