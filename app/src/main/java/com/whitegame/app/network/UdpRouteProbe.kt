package com.whitegame.app.network

import java.io.IOException
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.nio.ByteBuffer
import java.security.SecureRandom
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** An on-demand STUN Binding probe to an explicitly selected IP address. */
object UdpRouteProbe {
    private const val COOKIE = 0x2112a442
    private const val HEADER_SIZE = 20
    private val random = SecureRandom()
    private val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

    data class Result(val samples: List<Long?>, val seenAddresses: Set<String>) {
        val firstMs get() = samples.firstOrNull()
        val stats = ProbeStats.from(samples)
        val lossPercent get() = 100.0 * (stats.attempts - stats.successful) / stats.attempts
        private val warm = samples.drop(1).filterNotNull().sorted()
        val medianMs = warm.takeIf { it.isNotEmpty() }?.let { (it[(it.size - 1) / 2] + it[it.size / 2]) / 2 }
        val p95Ms = warm.takeIf { it.isNotEmpty() }?.let { it[(it.size * 95 + 99) / 100 - 1] }
        val jitterMs = ProbeStats.from(samples.drop(1)).jitterMs

        fun report(platform: String, route: String, target: InetSocketAddress): String = JSONObject()
            .put("platform", platform).put("route", route)
            .put("ipVersion", if (target.address.address.size == 4) 4 else 6)
            .put("port", target.port).put("attempts", stats.attempts).put("replies", stats.successful)
            .put("firstMs", firstMs ?: JSONObject.NULL).put("medianMs", medianMs ?: JSONObject.NULL)
            .put("p95Ms", p95Ms ?: JSONObject.NULL).put("jitterMs", jitterMs ?: JSONObject.NULL)
            .put("lossPercent", lossPercent).toString(2)
    }

    fun endpoint(text: String): InetSocketAddress? = runCatching {
        val uri = URI("udp://${text.trim()}")
        require(uri.rawPath.isEmpty() && uri.rawQuery == null && uri.rawFragment == null && uri.rawUserInfo == null)
        val host = uri.host.removeSurrounding("[", "]")
        require(uri.port in 1..65535 && '%' !in host)
        val address = if (':' in host) InetAddress.getByName(host) else {
            val octets = host.split('.').map { it.toInt() }
            require(octets.size == 4 && octets.all { it in 0..255 })
            InetAddress.getByAddress(octets.map(Int::toByte).toByteArray())
        }
        require(!address.isAnyLocalAddress && !address.isMulticastAddress)
        InetSocketAddress(address, uri.port)
    }.getOrNull()

    suspend fun measure(
        target: InetSocketAddress,
        proxyPort: Int? = null,
        bindSocket: ((DatagramSocket) -> Unit)? = null,
        proxyAuth: Pair<String, String>? = null
    ): Result = withContext(Dispatchers.IO) {
        require(!target.isUnresolved)
        require(proxyAuth == null || proxyPort != null)
        Socket().use { control ->
            DatagramSocket(null).use { socket ->
                val header = if (proxyPort != null) {
                    socket.bind(InetSocketAddress(loopback, 0))
                    socket.connect(associate(control, proxyPort, socket.localPort, proxyAuth))
                    socksHeader(target)
                } else {
                    bindSocket?.invoke(socket)
                    socket.connect(target)
                    byteArrayOf()
                }
                val addresses = linkedSetOf<String>()
                val samples = List(8) {
                    ensureActive()
                    val transaction = ByteArray(12).also(random::nextBytes)
                    val request = header + ByteBuffer.allocate(HEADER_SIZE).putShort(1).putShort(0)
                        .putInt(COOKIE).put(transaction).array()
                    val started = System.nanoTime()
                    val deadline = started + 750_000_000
                    val response = try {
                        socket.send(DatagramPacket(request, request.size))
                        reply(socket, header, transaction, deadline)
                    } catch (_: IOException) { null }
                    val elapsed = response?.let { (it.first - started).div(1_000_000).coerceAtLeast(1) }
                    response?.second?.let(addresses::add)
                    delay(25)
                    elapsed
                }
                Result(samples, addresses)
            }
        }
    }

    private fun reply(socket: DatagramSocket, header: ByteArray, transaction: ByteArray, deadline: Long): Pair<Long, String>? {
        val packet = DatagramPacket(ByteArray(2048), 2048)
        while (true) {
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0) return null
            socket.soTimeout = ((remaining + 999_999) / 1_000_000).toInt()
            packet.length = packet.data.size
            try { socket.receive(packet) } catch (_: SocketTimeoutException) { return null }
            val ended = System.nanoTime()
            if (packet.length <= header.size || !packet.data.copyOf(header.size).contentEquals(header)) continue
            parseReply(packet.data.copyOfRange(header.size, packet.length), transaction)?.let { return ended to it }
        }
    }

    internal fun parseReply(bytes: ByteArray, transaction: ByteArray): String? {
        if (bytes.size < HEADER_SIZE || bytes.size % 4 != 0 || transaction.size != 12) return null
        val message = ByteBuffer.wrap(bytes)
        if (message.short.toInt() != 0x0101 || message.short.toInt() != bytes.size - HEADER_SIZE ||
            message.int != COOKIE || !ByteArray(12).also(message::get).contentEquals(transaction)) return null
        while (message.remaining() >= 4) {
            val type = message.short.toInt() and 0xffff
            val size = message.short.toInt() and 0xffff
            val padded = (size + 3) and -4
            if (message.remaining() < padded) return null
            val next = message.position() + padded
            if (type == 0x0020 && (size == 8 || size == 20)) {
                val family = message.short.toInt()
                val address = when {
                    family == 1 && size == 8 -> ByteArray(4)
                    family == 2 && size == 20 -> ByteArray(16)
                    else -> return null
                }
                message.short // the mapped port is not used
                message.get(address)
                val mask = ByteBuffer.allocate(16).putInt(COOKIE).put(transaction).array()
                address.indices.forEach { address[it] = (address[it].toInt() xor mask[it].toInt()).toByte() }
                return InetAddress.getByAddress(address).hostAddress
            }
            message.position(next)
        }
        return null
    }

    private fun socksHeader(target: InetSocketAddress): ByteArray {
        val address = target.address.address
        val family = if (address.size == 4) 1 else 4
        return ByteBuffer.allocate(6 + address.size).put(0).put(0).put(0).put(family.toByte())
            .put(address).putShort(target.port.toShort()).array()
    }

    private fun associate(
        control: Socket, port: Int, localPort: Int, auth: Pair<String, String>?
    ): InetSocketAddress {
        control.connect(InetSocketAddress(loopback, port), 1000)
        control.soTimeout = 1000
        val input = control.getInputStream()
        val out = control.getOutputStream()
        val method: Byte = if (auth == null) 0 else 2
        out.write(byteArrayOf(5, 1, method))
        if (!input.exact(2).contentEquals(byteArrayOf(5, method))) throw IOException()
        if (auth != null) {
            val (user, password) = auth
            val userBytes = user.toByteArray()
            val passwordBytes = password.toByteArray()
            require(userBytes.size in 1..255 && passwordBytes.size in 1..255)
            out.write(byteArrayOf(1, userBytes.size.toByte()) + userBytes +
                byteArrayOf(passwordBytes.size.toByte()) + passwordBytes)
            if (!input.exact(2).contentEquals(byteArrayOf(1, 0))) throw IOException()
        }
        val endpoint = socksHeader(InetSocketAddress(loopback, localPort))
        out.write(byteArrayOf(5, 3, 0) + endpoint.copyOfRange(3, endpoint.size))
        if (!input.exact(4).contentEquals(byteArrayOf(5, 0, 0, 1))) throw IOException()
        val address = InetAddress.getByAddress(input.exact(4))
        val relayPort = ByteBuffer.wrap(input.exact(2)).short.toInt() and 0xffff
        if (relayPort == 0 || (!address.isAnyLocalAddress && !address.isLoopbackAddress)) throw IOException()
        return InetSocketAddress(if (address.isAnyLocalAddress) loopback else address, relayPort)
    }

    private fun InputStream.exact(size: Int): ByteArray {
        val bytes = ByteArray(size)
        var offset = 0
        while (offset < size) {
            val read = read(bytes, offset, size - offset)
            if (read < 0) throw IOException()
            offset += read
        }
        return bytes
    }
}
