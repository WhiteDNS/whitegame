package com.whitegame.app.xray

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class XraySessionTest {
    @Test fun anEventFromThePreviousAttemptCannotReplaceTheCurrentSession() {
        assertFalse(acceptsXrayEvent("new", "old", recovering = false))
        assertFalse(acceptsXrayEvent("new", null, recovering = true))
        assertTrue(acceptsXrayEvent("new", "new", recovering = false))
    }

    @Test fun onlyStartupRecoveryCanAdoptAnUnknownRunningSession() {
        assertTrue(acceptsXrayEvent(null, "running", recovering = true))
        assertFalse(acceptsXrayEvent(null, "stopped", recovering = false))
        assertFalse(acceptsXrayEvent(null, null, recovering = true))
    }
}
