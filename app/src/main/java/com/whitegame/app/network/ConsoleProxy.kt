package com.whitegame.app.network

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Console SharePoint on Android: an HTTP proxy that consoles on the same Wi-Fi or hotspot point
 * at, so their store, login and party traffic leaves through this app — and so through the
 * tunnel. It carries TCP only (CONNECT and plain HTTP); consoles' UDP game traffic cannot use it.
 *
 * Only clients on private, link-local or loopback addresses are served, so it is never an open
 * proxy even if the phone has a public address. Outbound sockets are plain app sockets, which the
 * VPN routes into the tunnel.
 */
class ConsoleProxy(
    private val port: Int = DEFAULT_PORT,
    private val maxClients: Int = 64,
    private val allowed: (InetAddress) -> Boolean = ::isLocalClient,
    private val connect: (String, Int) -> Socket = ::connectOutside
) : AutoCloseable {
    private var server: ServerSocket? = null
    private var pool: ExecutorService? = null
    private val sockets: MutableSet<Socket> = java.util.Collections.synchronizedSet(HashSet())
    private val clients = ConcurrentHashMap<InetAddress, AtomicInteger>()

    /** Devices with at least one open connection through the proxy. */
    val activeClients: Int get() = clients.count { it.value.get() > 0 }

    /** Binds every interface and returns the port; call [close] to stop. */
    @Synchronized
    fun start(): Int {
        server?.let { return it.localPort }
        val socket = ServerSocket()
        socket.reuseAddress = true
        socket.bind(InetSocketAddress(port))
        val workers = Executors.newCachedThreadPool { r -> Thread(r, "console-proxy").apply { isDaemon = true } }
        server = socket
        pool = workers
        workers.execute {
            while (!socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                if (!allowed(client.inetAddress) || sockets.size >= maxClients * 2) {
                    runCatching { client.close() }
                    continue
                }
                workers.execute { serve(client) }
            }
        }
        return socket.localPort
    }

    @Synchronized
    override fun close() {
        runCatching { server?.close() }
        synchronized(sockets) { sockets.toList() }.forEach { runCatching { it.close() } }
        sockets.clear()
        clients.clear()
        pool?.shutdownNow()
        server = null
        pool = null
    }

    private fun serve(client: Socket) {
        val counter = clients.getOrPut(client.inetAddress) { AtomicInteger() }
        counter.incrementAndGet()
        sockets += client
        var upstream: Socket? = null
        try {
            client.soTimeout = 15_000
            val input = client.getInputStream()
            val head = readHead(input) ?: return
            val lines = head.split("\r\n")
            val parts = lines.first().split(' ')
            if (parts.size != 3 || !parts[2].startsWith("HTTP/1.")) return reply(client, "400 Bad Request")
            val (method, target, version) = parts
            if (method.equals("CONNECT", ignoreCase = true)) {
                val (host, port) = hostPort(target, 443) ?: return reply(client, "400 Bad Request")
                if (port == 25) return reply(client, "403 Forbidden")
                upstream = open(host, port) ?: return reply(client, refusal(host, port))
                sockets += upstream
                client.getOutputStream().apply { write("HTTP/1.1 200 Connection established$CRLF$CRLF".toByteArray()); flush() }
            } else {
                val uri = runCatching { URI(target) }.getOrNull()
                if (uri?.scheme?.lowercase() != "http" || uri.host.isNullOrBlank()) return reply(client, "400 Bad Request")
                val port = if (uri.port > 0) uri.port else 80
                if (port == 25) return reply(client, "403 Forbidden")
                upstream = open(uri.host, port) ?: return reply(client, refusal(uri.host, port))
                sockets += upstream
                val path = (uri.rawPath?.ifEmpty { "/" } ?: "/") + (uri.rawQuery?.let { "?$it" } ?: "")
                // One request per connection: keep-alive could carry the next request to another host.
                val headers = lines.drop(1).filter { line ->
                    val name = line.substringBefore(':').trim().lowercase()
                    line.isNotEmpty() && name != "proxy-connection" && name != "connection" && name != "keep-alive"
                }
                val request = "$method $path $version\r\n" + headers.joinToString("") { "$it\r\n" } + "Connection: close$CRLF$CRLF"
                upstream.getOutputStream().apply { write(request.toByteArray(Charsets.ISO_8859_1)); flush() }
            }
            client.soTimeout = 0
            pipe(upstream, client)
        } catch (_: Exception) {
            // A dropped console or server just ends this connection.
        } finally {
            upstream?.let { sockets -= it; runCatching { it.close() } }
            sockets -= client
            runCatching { client.close() }
            counter.decrementAndGet()
        }
    }

    private fun open(host: String, port: Int): Socket? = runCatching { connect(host, port) }.getOrNull()

    private fun refusal(host: String, port: Int): String =
        if (runCatching { InetAddress.getAllByName(host).all(::isThisDevice) }.getOrDefault(false)) "403 Forbidden" else "502 Bad Gateway"

    /** Copies both directions until either side closes. */
    private fun pipe(upstream: Socket, client: Socket) {
        val back = Thread({ copy(upstream.getInputStream(), client.getOutputStream()); runCatching { client.shutdownOutput() } }, "console-proxy-down")
        back.isDaemon = true
        back.start()
        copy(client.getInputStream(), upstream.getOutputStream())
        runCatching { upstream.shutdownOutput() }
        back.join(60_000)
    }

    private fun copy(from: InputStream, to: OutputStream) {
        val buffer = ByteArray(16 * 1024)
        try {
            while (true) {
                val n = from.read(buffer)
                if (n < 0) break
                to.write(buffer, 0, n)
                to.flush()
            }
        } catch (_: Exception) {
        }
    }

    private fun reply(client: Socket, status: String) {
        runCatching {
            client.getOutputStream().apply {
                write("HTTP/1.1 $status\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                flush()
            }
        }
    }

    companion object {
        const val DEFAULT_PORT = 8899
        private const val CRLF = "\r\n"
        private const val MAX_HEAD = 16 * 1024

        /** Reads up to the blank line ending the request head, one byte at a time so no body is consumed. */
        internal fun readHead(input: InputStream): String? {
            val out = ByteArrayOutputStream()
            var tail = 0
            while (out.size() < MAX_HEAD) {
                val b = input.read()
                if (b < 0) return null
                out.write(b)
                tail = (tail shl 8 or b) and 0xFFFFFFFF.toInt()
                if (tail == 0x0D0A0D0A) return out.toString(Charsets.ISO_8859_1.name()).removeSuffix("\r\n\r\n")
            }
            return null
        }

        internal fun hostPort(target: String, defaultPort: Int): Pair<String, Int>? {
            val text = target.trim()
            val host: String
            val port: String?
            if (text.startsWith("[")) {
                host = text.substringAfter('[').substringBefore(']')
                port = text.substringAfter("]:", "").ifEmpty { null }
            } else {
                host = text.substringBeforeLast(':')
                port = if (':' in text) text.substringAfterLast(':') else null
            }
            val number = port?.toIntOrNull() ?: if (port == null) defaultPort else return null
            if (host.isBlank() || number !in 1..65535) return null
            return host to number
        }

        /**
         * Opens [host]:[port] for a LAN client, never to this device itself: loopback, wildcard,
         * link-local or one of its own addresses would hand the LAN services that listen only locally.
         */
        fun connectOutside(host: String, port: Int): Socket {
            val target = InetAddress.getAllByName(host).firstOrNull { !isThisDevice(it) }
                ?: throw SecurityException("The proxy does not reach this device's own services")
            return Socket().apply { connect(InetSocketAddress(target, port), 10_000) }
        }

        internal fun isThisDevice(address: InetAddress): Boolean =
            address.isLoopbackAddress || address.isAnyLocalAddress || address.isLinkLocalAddress ||
                runCatching { java.net.NetworkInterface.getByInetAddress(address) != null }.getOrDefault(true)

        fun isLocalClient(address: InetAddress): Boolean =
            address.isLoopbackAddress || address.isSiteLocalAddress || address.isLinkLocalAddress ||
                (address is Inet6Address && (address.address[0].toInt() and 0xFE) == 0xFC)
    }
}
