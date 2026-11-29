package com.whitegame.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import com.whitegame.app.connection.ConfigException
import com.whitegame.app.xray.XrayConfig

/**
 * The tunnel editor's draft. WireGuard fields and raw text share it, so switching modes keeps
 * every pending edit; invalid text stays in the text view instead of being lost.
 */
internal class ConfigDraft(text: String, openFields: Boolean) {
    var raw by mutableStateOf(text)
    private var document by mutableStateOf(if (openFields) runCatching { WireGuardEditDocument.parse(text) }.getOrNull() else null)
    val values = mutableStateListOf<SnapshotStateMap<String, String>>().apply { document?.let { addAll(valuesOf(it)) } }

    val fieldsMode: Boolean get() = document != null
    val sections: List<WireGuardEditDocument.Section> get() = document?.sections.orEmpty()

    /** Switches to the field editor; returns why it cannot, or null. */
    fun showFields(): String? {
        if (document != null) return null
        if (XrayConfig.looksLikeXray(raw)) return "Edit Xray share links or JSON outbounds in Config text."
        val parsed = try {
            WireGuardEditDocument.parse(raw)
        } catch (e: ConfigException) {
            return e.message ?: "Enter a valid WireGuard config first."
        } catch (e: IllegalArgumentException) {
            return "Enter a valid WireGuard config first."
        }
        values.clear()
        values.addAll(valuesOf(parsed))
        document = parsed
        return null
    }

    /** Switches to raw text with the fields applied; returns why it cannot, or null. */
    fun showText(): String? {
        val current = document ?: return null
        raw = try {
            current.render(values)
        } catch (e: ConfigException) {
            return e.message ?: "Could not display the draft as text."
        }
        document = null
        values.clear()
        return null
    }

    /** @throws ConfigException when a field cannot be written back. */
    fun text(): String = document?.render(values) ?: raw

    fun hasDraft(): Boolean = document != null || raw.isNotBlank()

    fun replace(text: String) {
        document = null
        values.clear()
        raw = text
    }

    private fun valuesOf(parsed: WireGuardEditDocument) = parsed.sections.map { section ->
        mutableStateMapOf<String, String>().apply { section.fields.forEach { put(it.key, it.value) } }
    }
}
