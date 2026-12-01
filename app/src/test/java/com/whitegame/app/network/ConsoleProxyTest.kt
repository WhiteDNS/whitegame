package com.whitegame.app.network

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

class ConsoleProxyTest {
    private lateinit var origin: ServerSocket
    private val seen = mutableListOf<String>()
    private lateinit var proxy: ConsoleProxy
    private var port = 0

    @Before
    fun setUp() {
        // The "internet": answers each connection with what it received in its first read.
        origin = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) {
            while (!origin.isClosed) {
                val s = runCatching { origin.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    s.use {
                        val buf = ByteArray(4096)
                        val n = it.getInputStream().read(buf)
                        val got = String(buf, 0, n.coerceAtLeast(0), Charsets.ISO_8859_1)
                        synchronized(seen) { seen += got }
                        it.getOutputStream().write("echo:$got".toByteArray(Charsets.ISO_8859_1))
                    }
                }
            }
        }
        // Every upstream host resolves to the local origin, so no real network is used.
        proxy = ConsoleProxy(port = 0, connect = { _, _ -> Socket().apply { connect(InetSocketAddress(InetAddress.getLoopbackAddress(), origin.localPort), 2000) } })
        port = proxy.start()
    }

    @After
    fun tearDown() {
        proxy.close()
        origin.close()
    }

    private fun exchange(request: String, then: String? = null): String = Socket(InetAddress.getLoopbackAddress(), port).use { s ->
        s.soTimeout = 3000
        s.getOutputStream().write(request.toByteArray(Charsets.ISO_8859_1))
        then?.let { s.getOutputStream().write(it.toByteArray(Charsets.ISO_8859_1)) }
        s.shutdownOutput()
        s.getInputStream().readBytes().toString(Charsets.ISO_8859_1)
    }

    @Test
    fun connectTunnelsBytesAfterTheEstablishedReply() {
        val reply = exchange("CONNECT store.playstation.com:443 HTTP/1.1\r\nHost: store.playstation.com:443\r\n\r\n", "tls-hello")
        assertTrue(reply, reply.startsWith("HTTP/1.1 200 Connection established\r\n\r\n"))
        assertTrue(reply, reply.endsWith("echo:tls-hello"))
    }

    @Test
    fun plainHttpIsRewrittenToOriginFormAndClosesAfterOneRequest() {
        val reply = exchange("GET http://example.com/a?b=1 HTTP/1.1\r\nHost: example.com\r\nProxy-Connection: keep-alive\r\n\r\n")
        val forwarded = synchronized(seen) { seen.single() }
        assertTrue(forwarded, forwarded.startsWith("GET /a?b=1 HTTP/1.1\r\n"))
        assertTrue(forwarded.contains("Host: example.com\r\n"))
        assertFalse(forwarded.contains("Proxy-Connection"))
        assertTrue(forwarded.endsWith("Connection: close\r\n\r\n"))
        assertTrue(reply.startsWith("echo:GET /a?b=1"))
    }

    @Test
    fun refusesMailPortAndMalformedRequests() {
        assertTrue(exchange("CONNECT mail.example.com:25 HTTP/1.1\r\n\r\n").startsWith("HTTP/1.1 403"))
        assertTrue(exchange("NONSENSE\r\n\r\n").startsWith("HTTP/1.1 400"))
        assertTrue(exchange("GET ftp://example.com/ HTTP/1.1\r\n\r\n").startsWith("HTTP/1.1 400"))
    }

    @Test
    fun onlyLocalNetworkClientsAreServed() {
        fun ip(text: String) = InetAddress.getByName(text)
        assertTrue(ConsoleProxy.isLocalClient(ip("192.168.1.20")))
        assertTrue(ConsoleProxy.isLocalClient(ip("10.0.0.5")))
        assertTrue(ConsoleProxy.isLocalClient(ip("fd00::5")))
        assertTrue(ConsoleProxy.isLocalClient(ip("fe80::1")))
        assertFalse(ConsoleProxy.isLocalClient(ip("8.8.8.8")))
        assertFalse(ConsoleProxy.isLocalClient(ip("2001:db8::1")))
        assertEquals("example.com" to 443, ConsoleProxy.hostPort("example.com", 443))
        assertEquals("2001:db8::1" to 8443, ConsoleProxy.hostPort("[2001:db8::1]:8443", 443))
    }

    @Test
    fun lanClientsCannotReachThisDevicesOwnServices() {
        for (local in listOf("127.0.0.1", "::1", "0.0.0.0", "169.254.169.254")) {
            assertTrue(local, ConsoleProxy.isThisDevice(InetAddress.getByName(local)))
            assertThrows(SecurityException::class.java) { ConsoleProxy.connectOutside(local, 80) }
        }
        assertFalse(ConsoleProxy.isThisDevice(InetAddress.getByName("192.0.2.10")))
    }
}
