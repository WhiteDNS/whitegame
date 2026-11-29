package com.whitegame.app.connection

import org.junit.Assert.assertEquals
import org.junit.Test

class TunnelIdTest {
    @Test
    fun bulkImportIdsNeverCollide() {
        // A subscription import saves many tunnels within the same millisecond.
        val ids = List(10_000) { TunnelStore.newId() }
        assertEquals(ids.size, ids.toSet().size)
    }
}
