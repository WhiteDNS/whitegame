package com.whitegame.app.network

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketException
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UdpRouteProbeTest {
    private val cookie = 0x2112a442

    @Test fun acceptsOnlyNumericUnicastEndpoints() {
        assertEquals(3478, UdpRouteProbe.endpoint("192.0.2.1:3478")?.port)
        assertEquals(16, UdpRouteProbe.endpoint("[2001:db8::1]:3478")?.address?.address?.size)
        listOf("localhost:3478", "0.0.0.0:3478", "224.0.0.1:3478", "127.0.0.1:0", "127.0.0.1:3478#tag")
            .forEach { assertNull(it, UdpRouteProbe.endpoint(it)) }
    }

    @Test fun validatesTheStunTransactionAndDecodesBothAddressFamilies() {
        val transaction = ByteArray(12) { it.toByte() }
        listOf("192.0.2.1", "2001:db8::1").forEach { text ->
            val address = InetAddress.getByName(text)
            val response = response(transaction, address)
            assertEquals(address.hostAddress, UdpRouteProbe.parseReply(response, transaction))
            assertNull(UdpRouteProbe.parseReply(response, ByteArray(12)))
            assertNull(UdpRouteProbe.parseReply(response.copyOf(response.size - 1), transaction))
        }
    }

    @Test fun staleDatagramsAreIgnoredAndLossIsCounted() = runBlocking {
        val local = InetAddress.getByName("127.0.0.1")
        DatagramSocket(0, local).use { server ->
            server.soTimeout = 4_000
            val executor = Executors.newSingleThreadExecutor()
            try {
                val peer = executor.submit {
                    var first: ByteArray? = null
                    repeat(8) { index ->
                        val request = DatagramPacket(ByteArray(64), 64)
                        server.receive(request)
                        val transaction = request.data.copyOfRange(8, 20)
                        if (index == 0) first = transaction
                        val payload = response(if (index == 3) first!! else transaction, local)
                        server.send(DatagramPacket(payload, payload.size, request.socketAddress))
                    }
                }
                val result = UdpRouteProbe.measure(InetSocketAddress(local, server.localPort), bindSocket = { socket ->
                    assertFalse(socket.isConnected)
                    socket.bind(InetSocketAddress(local, 0))
                })
                peer.get(4, TimeUnit.SECONDS)
                assertNull(result.samples[3])
                assertEquals(7, result.stats.successful)
                assertEquals(12.5, result.lossPercent, 0.0)
                assertEquals(setOf(local.hostAddress), result.seenAddresses)
                val report = result.report("Android", "whitegame-app", InetSocketAddress(local, server.localPort))
                assertFalse(report.contains(requireNotNull(local.hostAddress)))
            } finally {
                executor.shutdownNow()
            }
        }
    }

    @Test fun unsuccessfulNetworkBindingIsNotRetriedOnTheDefaultRoute() = runBlocking {
        val target = InetSocketAddress(InetAddress.getLoopbackAddress(), 3478)
        val failure = runCatching {
            UdpRouteProbe.measure(target, bindSocket = { throw SocketException("network disconnected") })
        }.exceptionOrNull()
        assertTrue(failure is SocketException)
    }

    @Test fun udpAssociateAuthenticatesAndKeepsTheRequestedDestination() = runBlocking {
        val local = InetAddress.getByName("127.0.0.1")
        val target = InetSocketAddress(InetAddress.getByName("192.0.2.1"), 3478)
        val header = byteArrayOf(0, 0, 0, 1, 192.toByte(), 0, 2, 1, 13, 150.toByte())
        ServerSocket(0, 1, local).use { server ->
            DatagramSocket(0, local).use { relay ->
                server.soTimeout = 4_000
                relay.soTimeout = 4_000
                val executor = Executors.newSingleThreadExecutor()
                try {
                    val peer = executor.submit {
                        server.accept().use { control ->
                            control.soTimeout = 4_000
                            val input = DataInputStream(control.getInputStream())
                            val output = control.getOutputStream()
                            assertEquals(listOf<Byte>(5, 1, 2), ByteArray(3).also(input::readFully).toList())
                            output.write(byteArrayOf(5, 2))
                            val auth = byteArrayOf(1, 4) + "test".toByteArray() + byteArrayOf(6) + "secret".toByteArray()
                            assertEquals(auth.toList(), ByteArray(auth.size).also(input::readFully).toList())
                            output.write(byteArrayOf(1, 0))
                            val associate = ByteArray(10).also(input::readFully)
                            assertEquals(3, associate[1].toInt())
                            output.write(ByteBuffer.allocate(10).put(byteArrayOf(5, 0, 0, 1))
                                .put(local.address).putShort(relay.localPort.toShort()).array())
                            repeat(8) {
                                val request = DatagramPacket(ByteArray(64), 64)
                                relay.receive(request)
                                assertEquals(header.toList(), request.data.copyOf(header.size).toList())
                                val reply = header + response(request.data.copyOfRange(18, 30), local)
                                relay.send(DatagramPacket(reply, reply.size, request.socketAddress))
                            }
                        }
                    }
                    val result = UdpRouteProbe.measure(target, proxyPort = server.localPort, proxyAuth = "test" to "secret")
                    peer.get(4, TimeUnit.SECONDS)
                    assertEquals(8, result.stats.successful)
                } finally {
                    executor.shutdownNow()
                }
            }
        }
    }

    private fun response(transaction: ByteArray, address: InetAddress): ByteArray {
        val ip = address.address
        val mask = ByteBuffer.allocate(16).putInt(cookie).put(transaction).array()
        val masked = ip.indices.map { (ip[it].toInt() xor mask[it].toInt()).toByte() }.toByteArray()
        return ByteBuffer.allocate(28 + ip.size).putShort(0x0101).putShort((8 + ip.size).toShort())
            .putInt(cookie).put(transaction).putShort(0x0020).putShort((4 + ip.size).toShort())
            .putShort(if (ip.size == 4) 1 else 2).putShort((3478 xor (cookie shr 16)).toShort()).put(masked).array()
    }
}
