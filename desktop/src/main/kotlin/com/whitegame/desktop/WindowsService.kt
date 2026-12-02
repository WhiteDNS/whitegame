package com.whitegame.desktop

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.platform.win32.Advapi32
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.ShellAPI
import com.sun.jna.platform.win32.Shell32
import com.sun.jna.platform.win32.W32ServiceManager
import com.sun.jna.platform.win32.WinBase
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinNT
import com.sun.jna.platform.win32.Winsvc
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import com.sun.jna.win32.StdCallLibrary
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * "WhiteGame Network": the same WhiteGame.exe run by Windows as a SYSTEM service. Installed once
 * with one administrator approval, it starts and stops tunnels for the app over a local named
 * pipe, so connecting never asks for approval again. It builds every config itself from the
 * profile text; the app never hands it a ready engine config, file path or executable.
 */
internal object WindowsService {
    const val NAME = "WhiteGameNetwork"
    const val DISPLAY_NAME = "WhiteGame Network"
    const val PIPE = "\\\\.\\pipe\\WhiteGameNetwork"
    const val MAX_MESSAGE = 512 * 1024

    val installDirectory: Path get() = Path.of(System.getenv("ProgramFiles") ?: "C:/Program Files", "WhiteGame")
    val dataDirectory: Path get() = Path.of(System.getenv("ProgramData") ?: "C:/ProgramData", "WhiteGame")

    /** This build's identity: the SHA-256 of the app jar, so a service left over from another build is noticed. */
    val build: String by lazy {
        runCatching {
            val jar = Path.of(WindowsService::class.java.protectionDomain.codeSource.location.toURI())
            MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(jar)).joinToString("") { "%02x".format(it) }
        }.getOrDefault("development")
    }

    /** The running service's process ID, or null when it is not installed or not running. */
    fun runningProcessId(): Long? = runCatching {
        W32ServiceManager().use { manager ->
            manager.open(Winsvc.SC_MANAGER_CONNECT)
            manager.openService(NAME, Winsvc.SERVICE_QUERY_STATUS).use { service ->
                val status = service.queryStatus()
                status.dwProcessId.toLong().takeIf { status.dwCurrentState == Winsvc.SERVICE_RUNNING && it > 0 }
            }
        }
    }.getOrNull()

    fun installed(): Boolean = runCatching {
        W32ServiceManager().use { manager ->
            manager.open(Winsvc.SC_MANAGER_CONNECT)
            manager.openService(NAME, Winsvc.SERVICE_QUERY_STATUS).use { true }
        }
    }.getOrDefault(false)
}

// ---------------------------------------------------------------- the service

internal object WindowsServiceHost {
    private const val SERVICE_WIN32_OWN_PROCESS = 0x10
    private const val ACCEPT_STOP_AND_SHUTDOWN = 0x1 or 0x4
    private const val CONTROL_STOP = 1
    private const val CONTROL_SHUTDOWN = 5

    private val stopped = CountDownLatch(1)
    private var handle: Winsvc.SERVICE_STATUS_HANDLE? = null

    // Kept in fields: native code calls these after this method returns, so they must not be collected.
    private val control = Winsvc.HandlerEx { code, _, _, _ ->
        if (code == CONTROL_STOP || code == CONTROL_SHUTDOWN) {
            report(Winsvc.SERVICE_STOP_PENDING)
            stopped.countDown()
        }
        0
    }
    private val serviceMain = Winsvc.SERVICE_MAIN_FUNCTION { _, _ ->
        handle = Advapi32.INSTANCE.RegisterServiceCtrlHandlerEx(WindowsService.NAME, control, null)
        report(Winsvc.SERVICE_START_PENDING)
        try {
            val tunnels = WindowsTunnels(Files.createDirectories(WindowsService.dataDirectory))
            val server = NetworkPipeServer(tunnels)
            Thread(server::serve, "whitegame-pipe").apply { isDaemon = true; start() }
            report(Winsvc.SERVICE_RUNNING)
            stopped.await()
            server.close()
            // Restores the network before Windows marks the service stopped.
            runCatching { tunnels.close() }.onFailure { log("Restoring the network on stop failed: ${it.message}") }
        } catch (e: Exception) {
            log("Service failed: ${e.message}")
        }
        report(Winsvc.SERVICE_STOPPED)
    }

    /** Blocks until Windows stops the service. */
    fun run() {
        val entry = Winsvc.SERVICE_TABLE_ENTRY()
        @Suppress("UNCHECKED_CAST")
        val table = entry.toArray(2) as Array<Winsvc.SERVICE_TABLE_ENTRY>
        table[0].lpServiceName = WindowsService.NAME
        table[0].lpServiceProc = serviceMain
        table.forEach { it.write() }
        if (!Advapi32.INSTANCE.StartServiceCtrlDispatcher(table)) {
            log("WhiteGame.exe --service must be started by Windows (error ${Kernel32.INSTANCE.GetLastError()}).")
        }
    }

    private fun report(state: Int) {
        val target = handle ?: return
        val status = Winsvc.SERVICE_STATUS().apply {
            dwServiceType = SERVICE_WIN32_OWN_PROCESS
            dwCurrentState = state
            dwControlsAccepted = if (state == Winsvc.SERVICE_RUNNING) ACCEPT_STOP_AND_SHUTDOWN else 0
            dwWaitHint = 40_000
        }
        Advapi32.INSTANCE.SetServiceStatus(target, status)
    }

    fun log(message: String) {
        runCatching {
            Files.createDirectories(WindowsService.dataDirectory)
            Files.writeString(WindowsService.dataDirectory.resolve("service.log"), "${Instant.now()} $message\n",
                StandardOpenOption.CREATE, StandardOpenOption.APPEND)
        }
    }
}

/** Serves one JSON request and one JSON reply per pipe connection. */
internal class NetworkPipeServer(private val backend: WindowsTunnels) : AutoCloseable {
    @Volatile private var open = true

    private interface Sddl : StdCallLibrary {
        fun ConvertStringSecurityDescriptorToSecurityDescriptorW(sddl: WString, revision: Int, descriptor: PointerByReference, size: IntByReference?): Boolean
    }

    private fun securityAttributes(): WinBase.SECURITY_ATTRIBUTES {
        val descriptor = PointerByReference()
        // SYSTEM and administrators: full access; signed-in users: read and write. Network logons get nothing.
        check(Native.load("advapi32", Sddl::class.java).ConvertStringSecurityDescriptorToSecurityDescriptorW(
            WString("D:P(A;;GA;;;SY)(A;;GA;;;BA)(A;;GRGW;;;IU)"), 1, descriptor, null
        )) { "Could not build the pipe security descriptor." }
        return WinBase.SECURITY_ATTRIBUTES().apply {
            dwLength = WinDef.DWORD(size().toLong())
            lpSecurityDescriptor = descriptor.value
            bInheritHandle = false
        }
    }

    fun serve() {
        val kernel = Kernel32.INSTANCE
        val attributes = securityAttributes()
        var first = true
        while (open) {
            // The first instance claims the name, so another program cannot have taken it before us.
            val mode = PIPE_ACCESS_DUPLEX or if (first) FILE_FLAG_FIRST_PIPE_INSTANCE else 0
            val pipe = kernel.CreateNamedPipe(WindowsService.PIPE, mode, PIPE_REJECT_REMOTE_CLIENTS, 255, 65536, 65536, 0, attributes)
            if (pipe == null || pipe == WinBase.INVALID_HANDLE_VALUE) {
                WindowsServiceHost.log("Could not create the control pipe (error ${kernel.GetLastError()}).")
                Thread.sleep(2000)
                continue
            }
            first = false
            val connected = kernel.ConnectNamedPipe(pipe, null) || kernel.GetLastError() == ERROR_PIPE_CONNECTED
            if (!open || !connected) {
                kernel.CloseHandle(pipe)
                continue
            }
            Thread({ serveClient(pipe) }, "whitegame-request").apply { isDaemon = true; start() }
        }
    }

    private fun serveClient(pipe: WinNT.HANDLE) {
        val kernel = Kernel32.INSTANCE
        try {
            val request = PipeIo.readLine(pipe)
            val reply = runCatching { JSONObject(handle(JSONObject(request))).put("ok", true) }
                .getOrElse { JSONObject().put("ok", false).put("error", it.message ?: "The network service could not complete the request.") }
            PipeIo.writeLine(pipe, reply.toString())
            kernel.FlushFileBuffers(pipe)
        } catch (e: Exception) {
            WindowsServiceHost.log("Request failed: ${e.message}")
        } finally {
            kernel.DisconnectNamedPipe(pipe)
            kernel.CloseHandle(pipe)
        }
    }

    private fun handle(request: JSONObject): Map<String, Any?> = when (request.optString("op")) {
        "hello" -> mapOf("build" to WindowsService.build)
        "status" -> backend.status().toJson().toMap()
        "connect" -> {
            val name = request.optString("name").trim()
            require(name.length in 1..80 && name.none(Char::isISOControl)) { "Invalid tunnel name." }
            val profile = request.optString("profile")
            require(profile.isNotBlank() && profile.length <= WindowsService.MAX_MESSAGE / 2) { "Invalid tunnel profile." }
            backend.connect(name, profile, request.optBoolean("killSwitch"), request.optBoolean("reconnect", true),
                strings(request.optJSONArray("dns")), request.optString("share").ifBlank { null }, request.optBoolean("fragment"),
                WindowsConnectionMode.valueOf(request.optString("mode", WindowsConnectionMode.TUN.name)))
            emptyMap()
        }
        "disconnect" -> { backend.disconnect(); emptyMap() }
        "applyDns" -> { backend.applyDns(strings(request.optJSONArray("servers"))); emptyMap() }
        "restoreDns" -> { backend.restoreDns(); emptyMap() }
        else -> throw IllegalArgumentException("Unknown request.")
    }

    private fun strings(array: JSONArray?): List<String> {
        val values = (0 until (array?.length() ?: 0)).map { array!!.optString(it) }
        require(values.size <= 8 && values.all { it.length <= 64 }) { "Too many DNS servers." }
        return values
    }

    override fun close() {
        open = false
        // Wakes the listener blocked in ConnectNamedPipe.
        runCatching { Kernel32.INSTANCE.CallNamedPipe(WindowsService.PIPE, ByteArray(1), 1, ByteArray(1), 1, IntByReference(), 200) }
    }

    private companion object {
        const val PIPE_ACCESS_DUPLEX = 0x3
        const val FILE_FLAG_FIRST_PIPE_INSTANCE = 0x00080000
        const val PIPE_REJECT_REMOTE_CLIENTS = 0x8
        const val ERROR_PIPE_CONNECTED = 535
    }
}

internal object PipeIo {
    fun readLine(pipe: WinNT.HANDLE): String {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        val read = IntByReference()
        while (out.size() <= WindowsService.MAX_MESSAGE) {
            if (!Kernel32.INSTANCE.ReadFile(pipe, buffer, buffer.size, read, null) || read.value <= 0) break
            out.write(buffer, 0, read.value)
            if (buffer[read.value - 1] == '\n'.code.toByte()) break
        }
        check(out.size() <= WindowsService.MAX_MESSAGE) { "The message is too large." }
        return out.toString(Charsets.UTF_8).trimEnd('\n')
    }

    fun writeLine(pipe: WinNT.HANDLE, text: String) {
        val bytes = (text + "\n").toByteArray(Charsets.UTF_8)
        val written = IntByReference()
        var offset = 0
        while (offset < bytes.size) {
            val chunk = bytes.copyOfRange(offset, bytes.size)
            check(Kernel32.INSTANCE.WriteFile(pipe, chunk, chunk.size, written, null) && written.value > 0) { "The pipe closed." }
            offset += written.value
        }
    }
}

internal fun WindowsTunnelStatus.toJson(): JSONObject = JSONObject()
    .put("connected", connected).put("name", name).put("detail", detail)
    .put("rx", rxBytes).put("tx", txBytes).put("handshake", lastHandshakeSeconds)
    .put("phase", phase).put("share", share).put("awaitingHandshake", awaitingHandshake).put("engine", engine)
    .put("dns", JSONArray(dnsServers)).put("systemDnsSession", systemDnsSession)
    .put("mode", mode.name).put("proxyPort", proxyPort)
    .put("cloudflareIpv4OnTunnel", cloudflareIpv4OnTunnel)

internal fun windowsTunnelStatus(json: JSONObject): WindowsTunnelStatus = WindowsTunnelStatus(
    json.optBoolean("connected"),
    json.optString("name").ifBlank { null },
    json.optString("detail", "Disconnected"),
    json.optLong("rx", -1).takeIf { json.has("rx") && it >= 0 },
    json.optLong("tx", -1).takeIf { json.has("tx") && it >= 0 },
    json.optLong("handshake", -1).takeIf { json.has("handshake") && it >= 0 },
    json.optString("phase").ifBlank { null },
    json.optString("share").ifBlank { null },
    json.optBoolean("awaitingHandshake"),
    json.optString("engine").ifBlank { null },
    readDnsAddresses(json.optJSONArray("dns")),
    json.optBoolean("systemDnsSession"),
    WindowsConnectionMode.entries.firstOrNull { it.name == json.optString("mode") } ?: WindowsConnectionMode.TUN,
    json.optInt("proxyPort").takeIf { it in 1..65535 },
    json.opt("cloudflareIpv4OnTunnel") as? Boolean
)

// ---------------------------------------------------------------- the app's side

/** The app's network on Windows: every privileged change goes through the installed service. */
internal class WindowsServiceNetwork : DesktopNetwork {
    override fun connect(name: String, text: String, killSwitch: Boolean, autoReconnect: Boolean, preferredDns: List<String>,
        share: String?, fragment: Boolean, mode: WindowsConnectionMode) {
        ensureService()
        call(JSONObject().put("op", "connect").put("name", name).put("profile", text).put("killSwitch", killSwitch)
            .put("reconnect", autoReconnect).put("fragment", fragment).put("dns", JSONArray(preferredDns))
            .put("share", share).put("mode", mode.name))
    }

    override fun disconnect() {
        if (WindowsService.runningProcessId() != null) call(JSONObject().put("op", "disconnect"))
    }

    override fun status(): WindowsTunnelStatus = runCatching {
        windowsTunnelStatus(call(JSONObject().put("op", "status"), quiet = true))
    }.getOrElse {
        val phase = if (WindowsService.runningProcessId() == null) "stopped" else "unavailable"
        WindowsTunnelStatus(false, null, "Disconnected", phase = phase)
    }

    override fun applyDns(addresses: List<String>) {
        ensureService()
        call(JSONObject().put("op", "applyDns").put("servers", JSONArray(addresses)))
    }

    override fun restoreDns() {
        if (WindowsService.runningProcessId() != null) call(JSONObject().put("op", "restoreDns"))
    }

    override fun shareAdapters(): List<DesktopField> = windowsShareAdapters()

    override fun close() {
        if (WindowsService.runningProcessId() == null) return
        try {
            disconnect()
        } finally {
            restoreDns()
        }
    }

    /** Installs or updates the service when it is missing, stopped or from another build: one approval. */
    private fun ensureService() {
        val current = runCatching { call(JSONObject().put("op", "hello"), quiet = true).optString("build") }.getOrNull()
        if (current == WindowsService.build) return
        WindowsServiceSetup.install()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (System.nanoTime() < deadline) {
            if (runCatching { call(JSONObject().put("op", "hello"), quiet = true).optString("build") }.getOrNull() == WindowsService.build) return
            Thread.sleep(500)
        }
        error("The WhiteGame network service did not start. Restart the PC and try again.")
    }

    private fun call(request: JSONObject, quiet: Boolean = false): JSONObject {
        val kernel = Kernel32.INSTANCE
        val expected = WindowsService.runningProcessId() ?: throw IOException("The WhiteGame network service is not running.")
        if (!kernel.WaitNamedPipe(WindowsService.PIPE, 5000)) throw IOException("The WhiteGame network service is busy.")
        val pipe = kernel.CreateFile(WindowsService.PIPE, WinNT.GENERIC_READ or WinNT.GENERIC_WRITE, 0, null, WinNT.OPEN_EXISTING, 0, null)
        if (pipe == null || pipe == WinBase.INVALID_HANDLE_VALUE) throw IOException("Could not reach the WhiteGame network service.")
        try {
            // Only the real service may receive a profile with its keys, not a program that took the pipe name.
            val server = WinDef.ULONGByReference()
            check(kernel.GetNamedPipeServerProcessId(pipe, server) && server.value.toLong() == expected) {
                "Another program is answering for the WhiteGame network service."
            }
            PipeIo.writeLine(pipe, request.toString())
            val reply = JSONObject(PipeIo.readLine(pipe))
            if (!reply.optBoolean("ok")) {
                val message = reply.optString("error", "The network service could not complete the request.")
                if (quiet) throw IOException(message) else error(message)
            }
            return reply
        } finally {
            kernel.CloseHandle(pipe)
        }
    }
}

/** One-time installation, update and removal; each runs WhiteGame.exe elevated, so Windows names WhiteGame. */
internal object WindowsServiceSetup {
    private const val SEE_MASK_NOCLOSEPROCESS = 0x40
    private const val SERVICE_WIN32_OWN_PROCESS = 0x10
    private const val SERVICE_AUTO_START = 2
    private const val SERVICE_ERROR_NORMAL = 1
    private const val SERVICE_NO_CHANGE = -1
    private const val ERROR_CANCELLED = 1223

    fun install() = runElevated("--install-service")

    fun remove() = runElevated("--uninstall-service")

    private fun launcher(): Path = System.getProperty("jpackage.app-path")?.let(Path::of)
        ?: error("Start WhiteGame from its folder (WhiteGame.exe) to install the network service.")

    private fun runElevated(argument: String) {
        val info = ShellAPI.SHELLEXECUTEINFO().apply {
            cbSize = size()
            fMask = SEE_MASK_NOCLOSEPROCESS
            lpVerb = "runas"
            lpFile = launcher().toString()
            lpParameters = argument
            nShow = 0
        }
        if (!Shell32.INSTANCE.ShellExecuteEx(info)) {
            val error = Kernel32.INSTANCE.GetLastError()
            error(if (error == ERROR_CANCELLED) "Windows administrator approval was declined." else "Windows could not start the installer (error $error).")
        }
        val process = info.hProcess ?: error("Windows did not start the installer.")
        try {
            check(Kernel32.INSTANCE.WaitForSingleObject(process, 180_000) == 0) { "The network service installer did not finish." }
            val code = IntByReference()
            Kernel32.INSTANCE.GetExitCodeProcess(process, code)
            check(code.value == 0) {
                WindowsService.dataDirectory.resolve("setup.log").let { log ->
                    runCatching { Files.readAllLines(log).lastOrNull() }.getOrNull() ?: "The network service could not be installed."
                }
            }
        } finally {
            Kernel32.INSTANCE.CloseHandle(process)
        }
    }

    /** Runs in the elevated copy started by [install]; returns the process exit code. */
    fun installElevated(): Int = elevated {
        val source = launcher().parent
        val target = WindowsService.installDirectory
        // A packaged WhiteGame folder, never some larger folder that happens to hold the launcher.
        check(Files.isDirectory(source.resolve("app")) && Files.isDirectory(source.resolve("runtime"))) {
            "Run WhiteGame.exe from its own extracted folder."
        }
        stopService()
        if (source.toRealPath() != target.toAbsolutePath().normalize().let { if (Files.exists(it)) it.toRealPath() else it }) {
            // Program Files is writable only by administrators, so the SYSTEM service never runs files a user can swap.
            val code = command("robocopy.exe", source.toString(), target.toString(), "/MIR", "/R:3", "/W:1", "/NFL", "/NDL", "/NJH", "/NJS", "/NP")
            check(code < 8) { "Copying WhiteGame to Program Files failed (robocopy $code)." }
        }
        val data = Files.createDirectories(WindowsService.dataDirectory)
        // Tunnel sessions live here: SYSTEM and administrators may change them, users may only read.
        command("icacls.exe", data.toString(), "/inheritance:r", "/grant:r", "*S-1-5-18:(OI)(CI)F", "*S-1-5-32-544:(OI)(CI)F", "*S-1-5-32-545:(OI)(CI)RX")
        // Through the service API, not sc.exe: the quoted binary path does not survive command-line quoting.
        registerService("\"" + target.resolve("WhiteGame.exe") + "\" --service")
        command("sc.exe", "description", WindowsService.NAME, "Starts and stops WhiteGame tunnels without an administrator prompt each time.")
        command("sc.exe", "failure", WindowsService.NAME, "reset=", "86400", "actions=", "restart/5000/restart/5000//")
        check(command("sc.exe", "start", WindowsService.NAME) == 0) { "Starting the network service failed." }
    }

    fun uninstallElevated(): Int = elevated {
        stopService()
        if (WindowsService.installed()) check(command("sc.exe", "delete", WindowsService.NAME) == 0) { "Removing the network service failed." }
        WindowsService.installDirectory.toFile().takeIf { it.exists() }?.deleteRecursively()
    }

    private interface ServiceConfig : StdCallLibrary {
        fun ChangeServiceConfigW(service: Winsvc.SC_HANDLE, type: Int, start: Int, errorControl: Int, binary: WString?,
            group: WString?, tag: Pointer?, dependencies: WString?, account: WString?, password: WString?, display: WString?): Boolean
    }

    private fun registerService(binary: String) {
        val api = Advapi32.INSTANCE
        val manager = api.OpenSCManager(null, null, Winsvc.SC_MANAGER_ALL_ACCESS)
            ?: error("Windows would not open the service manager (error ${Kernel32.INSTANCE.GetLastError()}).")
        try {
            val existing = api.OpenService(manager, WindowsService.NAME, Winsvc.SERVICE_ALL_ACCESS)
            val service = existing ?: api.CreateService(manager, WindowsService.NAME, WindowsService.DISPLAY_NAME,
                Winsvc.SERVICE_ALL_ACCESS, SERVICE_WIN32_OWN_PROCESS, SERVICE_AUTO_START, SERVICE_ERROR_NORMAL,
                binary, null, null, null, null, null)
                ?: error("Creating the network service failed (error ${Kernel32.INSTANCE.GetLastError()}).")
            try {
                if (existing != null) check(Native.load("advapi32", ServiceConfig::class.java).ChangeServiceConfigW(
                    service, SERVICE_NO_CHANGE, SERVICE_AUTO_START, SERVICE_NO_CHANGE, WString(binary),
                    null, null, null, null, null, WString(WindowsService.DISPLAY_NAME)
                )) { "Updating the network service failed (error ${Kernel32.INSTANCE.GetLastError()})." }
            } finally {
                api.CloseServiceHandle(service)
            }
        } finally {
            api.CloseServiceHandle(manager)
        }
    }

    private fun stopService() {
        if (!WindowsService.installed()) return
        command("sc.exe", "stop", WindowsService.NAME)
        // The service restores the network before it reports stopped.
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45)
        while (WindowsService.runningProcessId() != null && System.nanoTime() < deadline) Thread.sleep(300)
        Thread.sleep(500)
    }

    private fun elevated(block: () -> Unit): Int = try {
        block()
        0
    } catch (e: Exception) {
        runCatching {
            Files.createDirectories(WindowsService.dataDirectory)
            Files.writeString(WindowsService.dataDirectory.resolve("setup.log"), (e.message ?: "Setup failed.") + "\n")
        }
        1
    }

    private fun command(vararg args: String): Int {
        val process = ProcessBuilder(*args).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
        check(process.waitFor(120, TimeUnit.SECONDS)) { "${args.first()} did not finish." }
        return process.exitValue()
    }
}

/** Adapters a console can reach this PC through; WhiteGame's tunnels and the internet adapter are left out. */
internal fun windowsShareAdapters(): List<DesktopField> {
    val shell = Path.of(System.getenv("SystemRoot") ?: "C:/Windows", "System32", "WindowsPowerShell", "v1.0", "powershell.exe")
    val script = """
        [Console]::OutputEncoding = [Text.UTF8Encoding]::new(${'$'}false)
        ${'$'}internet = @(Get-NetRoute -DestinationPrefix '0.0.0.0/0' -ErrorAction SilentlyContinue).ifIndex
        Get-NetAdapter | Where-Object { ${'$'}_.Name -cnotmatch '^WG[0-9a-f]{10}${'$'}' -and ${'$'}_.ifIndex -notin ${'$'}internet -and ${'$'}_.Status -ne 'Not Present' } |
            ForEach-Object { ${'$'}_.Name + [char]9 + ${'$'}_.InterfaceDescription + ' · ' + ${'$'}_.Status }
    """.trimIndent()
    val process = ProcessBuilder(shell.toString(), "-NoProfile", "-NonInteractive", "-Command", script)
        .redirectError(ProcessBuilder.Redirect.DISCARD).start()
    val output = process.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    process.waitFor(10, TimeUnit.SECONDS)
    return output.lines().mapNotNull { line ->
        val name = line.substringBefore('\t').trim()
        name.takeIf { it.isNotEmpty() }?.let { DesktopField(it, line.substringAfter('\t', "").trim()) }
    }
}
