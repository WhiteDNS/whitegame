package com.whitegame.desktop

import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.ptr.IntByReference
import com.sun.jna.win32.StdCallLibrary
import com.whitegame.app.i18n.tr
import org.json.JSONObject
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** WinINet belongs to the signed-in user, so only the desktop app changes its settings. */
internal class WindowsProxyNetwork(
    private val backend: DesktopNetwork,
    directory: Path
) : DesktopNetwork by backend {
    private val proxy = WindowsSystemProxy(directory.resolve("system-proxy.json"))

    @Synchronized
    override fun connect(name: String, text: String, killSwitch: Boolean, autoReconnect: Boolean, preferredDns: List<String>,
        share: String?, fragment: Boolean, mode: WindowsConnectionMode) {
        backend.connect(name, text, killSwitch, autoReconnect, preferredDns, share, fragment, mode)
        try {
            proxy.restoreUnless(null)
            if (mode.setsSystemProxy) {
                val status = backend.status()
                val port = checkNotNull(status.proxyPort.takeIf { status.connected }) { tr("The Xray proxy did not start.") }
                proxy.enable(port)
            }
        } catch (e: Exception) {
            runCatching(::disconnect).onFailure(e::addSuppressed)
            throw e
        }
    }

    @Synchronized
    override fun status(): WindowsTunnelStatus {
        val status = backend.status()
        if (status.phase == "unavailable") return status
        return runCatching {
            val port = status.proxyPort.takeIf { status.mode.setsSystemProxy && status.phase in setOf("starting", "running") }
            val applied = proxy.restoreUnless(port)
            status.copy(systemProxyApplied = applied ?: false.takeIf { port != null })
        }.getOrElse {
            status.copy(connected = false, phase = "recovery",
                detail = tr("Windows could not restore the previous proxy settings. Use Disconnect to retry."))
        }
    }

    @Synchronized
    override fun disconnect() {
        try { proxy.restoreUnless(null) }
        finally { backend.disconnect() }
    }

    @Synchronized
    override fun close() {
        try { proxy.restoreUnless(null) }
        finally { backend.close() }
    }
}

internal class WindowsSystemProxy(
    private val journal: Path,
    private val read: () -> ProxySettings = WinInetProxy::read,
    private val write: (ProxySettings) -> Unit = WinInetProxy::write
) {
    fun enable(port: Int) {
        val previous = read()
        val installed = previous.copy(flags = 3, server = "127.0.0.1:$port", bypass = "<local>;localhost;127.0.0.1;[::1]")
        Files.createDirectories(journal.parent)
        val pending = journal.resolveSibling(journal.fileName.toString() + ".tmp")
        Files.writeString(pending, JSONObject().put("port", port).put("previous", previous.toJson())
            .put("installed", installed.toJson()).toString())
        Files.move(pending, journal, StandardCopyOption.ATOMIC_MOVE)
        apply(installed)
    }

    fun restoreUnless(activePort: Int?): Boolean? {
        if (!Files.exists(journal)) return null
        val saved = JSONObject(Files.readString(journal))
        val installed = ProxySettings(saved.getJSONObject("installed"))
        val current = read()
        if (activePort == saved.getInt("port")) return current.matches(installed)
        if (current.server == installed.server) {
            val previous = ProxySettings(saved.getJSONObject("previous"))
            // Restore WhiteGame's values while preserving any newer changes to the options.
            apply(current.copy(
                server = previous.server,
                flags = if ((current.flags and 15) == installed.flags && current.pac == installed.pac) previous.flags else current.flags,
                bypass = if (current.bypass == installed.bypass) previous.bypass else current.bypass
            ))
        }
        Files.delete(journal)
        return null
    }

    private fun apply(settings: ProxySettings) {
        write(settings)
        check(read().matches(settings)) { tr("Windows did not confirm the proxy settings.") }
    }
}

internal data class ProxySettings(val flags: Int, val server: String, val bypass: String, val pac: String) {
    constructor(json: JSONObject) : this(json.getInt("flags"), json.getString("server"), json.getString("bypass"), json.getString("pac"))

    fun toJson(): JSONObject = JSONObject().put("flags", flags).put("server", server).put("bypass", bypass).put("pac", pac)

    fun matches(other: ProxySettings): Boolean = (flags and 15) == (other.flags and 15) &&
        server == other.server && bypass == other.bypass && pac == other.pac
}

internal object WinInetProxy {
    interface Api : StdCallLibrary {
        fun InternetQueryOptionW(handle: Pointer?, option: Int, buffer: Pointer?, length: IntByReference): Boolean
        fun InternetSetOptionW(handle: Pointer?, option: Int, buffer: Pointer?, length: Int): Boolean
    }

    @Structure.FieldOrder("sizeBytes", "connection", "count", "optionError", "options")
    class OptionList : Structure() {
        @JvmField var sizeBytes = 0
        @JvmField var connection: Pointer? = null
        @JvmField var count = 4
        @JvmField var optionError = 0
        @JvmField var options: Pointer? = null
    }

    private val api by lazy { Native.load("wininet", Api::class.java) }
    private const val PER_CONNECTION = 75
    private const val FLAGS = 1
    private const val FLAGS_UI = 10
    // INTERNET_PER_CONN_OPTION pairs a DWORD with a union whose largest fields are FILETIME and a pointer.
    private val valueOffset = Native.POINTER_SIZE.toLong()
    private val optionSize = valueOffset + 8

    private fun options(flagsOption: Int, block: (OptionList, Memory) -> Unit) {
        Memory(optionSize * 4).use { buffer ->
            buffer.clear()
            listOf(2, 3, 4, flagsOption).forEachIndexed { i, option -> buffer.setInt(i * optionSize, option) }
            val list = OptionList().apply {
                sizeBytes = size()
                options = buffer
                write()
            }
            block(list, buffer)
        }
    }

    fun read(): ProxySettings {
        fun query(flagsOption: Int): ProxySettings? {
            var result: ProxySettings? = null
            options(flagsOption) { list, buffer ->
                val ok = api.InternetQueryOptionW(null, PER_CONNECTION, list.pointer, IntByReference(list.sizeBytes))
                val values = (0..2).map { buffer.getPointer(it * optionSize + valueOffset) }
                try {
                    if (ok) result = ProxySettings(buffer.getInt(3 * optionSize + valueOffset),
                        values[0]?.getWideString(0).orEmpty(), values[1]?.getWideString(0).orEmpty(),
                        values[2]?.getWideString(0).orEmpty())
                } finally {
                    values.filterNotNull().forEach { Kernel32.INSTANCE.GlobalFree(it) }
                }
            }
            return result
        }
        return query(FLAGS_UI) ?: checkNotNull(query(FLAGS)) { tr("Windows proxy settings could not be read.") }
    }

    fun write(settings: ProxySettings) {
        options(FLAGS) { list, buffer ->
            val strings = listOf(settings.server, settings.bypass, settings.pac).map { value ->
                Memory((value.length + 1L) * Native.WCHAR_SIZE).apply { setWideString(0, value) }
            }
            try {
                strings.forEachIndexed { i, value -> buffer.setPointer(i * optionSize + valueOffset, value) }
                buffer.setInt(3 * optionSize + valueOffset, settings.flags)
                check(api.InternetSetOptionW(null, PER_CONNECTION, list.pointer, list.sizeBytes)) {
                    tr("Windows proxy settings could not be changed.")
                }
            } finally {
                strings.forEach(Memory::close)
            }
        }
        api.InternetSetOptionW(null, 95, null, 0)
        api.InternetSetOptionW(null, 37, null, 0)
    }
}
