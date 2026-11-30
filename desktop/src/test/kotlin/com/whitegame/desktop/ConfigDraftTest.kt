package com.whitegame.desktop

import com.whitegame.app.connection.Keys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigDraftTest {
    @Test
    fun editsFlowBetweenModesAndInvalidTextStaysInTheEditor() {
        val privateKey = Keys.encode(ByteArray(32) { 1 })
        val peerKey = Keys.encode(ByteArray(32) { 2 })
        val source = """
            [Interface]
            PrivateKey = $privateKey
            Address = 10.0.0.2/32
            # Keep this comment

            [Peer]
            PublicKey = $peerKey
            Endpoint = original.example:51820
        """.trimIndent()
        val draft = ConfigDraft(source, openFields = true)
        assertTrue(draft.fieldsMode)

        draft.values[1]["Endpoint"] = "updated.example:1234"
        assertNull(draft.showText())
        assertTrue(draft.raw.contains("Endpoint = updated.example:1234"))
        assertTrue(draft.raw.contains("# Keep this comment"))

        draft.raw = draft.raw.replace("Address = 10.0.0.2/32", "Address = 10.0.0.2/42")
        val invalid = draft.raw
        assertNotNull(draft.showFields())
        assertEquals(invalid, draft.text())

        draft.raw = draft.raw.replace("/42", "/24")
        assertNull(draft.showFields())
        assertEquals("10.0.0.2/24", draft.values[0]["Address"])
    }
}
