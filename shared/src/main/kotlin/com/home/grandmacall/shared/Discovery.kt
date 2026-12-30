package com.home.grandmacall.shared

import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * UDP "where are you?" packets, authenticated with a key both phones derived at pairing.
 * The receiver stays silent for anything it cannot verify, so strangers learn nothing.
 * Finding an address never proves identity. TLS does that afterwards.
 */
object DiscoveryPacket {
    private const val MAGIC = 0x47434431 // "GCD1"
    private const val PROBE = 1
    private const val REPLY = 2
    private const val MAC_BYTES = 32
    const val PROBE_BYTES = 4 + 1 + 16 + 2 + MAC_BYTES
    const val REPLY_BYTES = PROBE_BYTES

    fun probe(key: Blob, nonce: UUID): ByteArray = build(key, PROBE, nonce, 0)
    fun reply(key: Blob, nonce: UUID, tcpPort: Int): ByteArray = build(key, REPLY, nonce, tcpPort)

    /** Returns the nonce of a genuine probe, or null. */
    fun openProbe(key: Blob, data: ByteArray, length: Int): UUID? = open(key, PROBE, data, length)?.first

    /** Returns the receiver's TCP port if this is a genuine reply to [nonce], or null. */
    fun openReply(key: Blob, nonce: UUID, data: ByteArray, length: Int): Int? {
        val (seen, port) = open(key, REPLY, data, length) ?: return null
        return port.takeIf { seen == nonce && it in 1..65_535 }
    }

    private fun build(key: Blob, type: Int, nonce: UUID, port: Int): ByteArray {
        val head = ByteBuffer.allocate(PROBE_BYTES - MAC_BYTES)
            .putInt(MAGIC).put(type.toByte())
            .putLong(nonce.mostSignificantBits).putLong(nonce.leastSignificantBits)
            .putShort(port.toShort())
            .array()
        return head + hmac(key.toByteArray(), head)
    }

    private fun open(key: Blob, type: Int, data: ByteArray, length: Int): Pair<UUID, Int>? {
        if (length != PROBE_BYTES || data.size < length) return null
        val head = data.copyOfRange(0, length - MAC_BYTES)
        val buffer = ByteBuffer.wrap(head)
        if (buffer.int != MAGIC || buffer.get().toInt() != type) return null
        val mac = Blob(data.copyOfRange(length - MAC_BYTES, length))
        if (Blob(hmac(key.toByteArray(), head)) != mac) return null
        return UUID(buffer.long, buffer.long) to (buffer.short.toInt() and 0xffff)
    }
}

/** IPv4 subnet arithmetic. */
data class Subnet(val address: InetAddress, val prefix: Int) {
    private val bits = toInt(address)
    private val mask = if (prefix <= 0) 0 else (-1 shl (32 - prefix))

    fun contains(other: InetAddress): Boolean =
        other.address.size == 4 && (toInt(other) and mask) == (bits and mask)

    fun broadcast(): InetAddress = fromInt(bits or mask.inv())

    /** Every other address on the network. Very large networks are limited to our own /24. */
    fun hosts(): List<InetAddress> {
        val m = if (prefix in 22..30) mask else (-1 shl 8)
        val first = (bits and m) + 1
        val last = (bits or m.inv()) - 1
        return (first..last).filter { it != bits }.map(::fromInt)
    }

    companion object {
        private fun toInt(address: InetAddress): Int {
            require(address.address.size == 4) { "IPv4 only" }
            return ByteBuffer.wrap(address.address).int
        }

        private fun fromInt(value: Int): InetAddress =
            InetAddress.getByAddress(ByteBuffer.allocate(4).putInt(value).array())
    }
}

/** Receiver side: answers genuine probes. Blocks in receive(), so it costs nothing while idle. */
class DiscoveryResponder(
    private val socket: DatagramSocket,
    private val key: () -> Blob?,
    private val tcpPort: () -> Int,
    private val allowAddress: (InetAddress) -> Boolean,
) {
    fun start() {
        Thread({ loop() }, "discovery-responder").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() = socket.close()

    private fun loop() {
        val buffer = ByteArray(256)
        while (!socket.isClosed) {
            try {
                val packet = DatagramPacket(buffer, buffer.size)
                socket.receive(packet)
                if (!allowAddress(packet.address)) continue
                val secret = key() ?: continue
                val nonce = DiscoveryPacket.openProbe(secret, buffer, packet.length) ?: continue
                val reply = DiscoveryPacket.reply(secret, nonce, tcpPort())
                socket.send(DatagramPacket(reply, reply.size, packet.socketAddress))
            } catch (e: IOException) {
                if (socket.isClosed) return
                Thread.sleep(200)
            }
        }
    }
}

/**
 * Sender side. Each round sends one broadcast, then one packet to every address on the subnet.
 * The direct packets matter: a sleeping phone's Wi-Fi chip normally drops broadcasts, and some
 * access points do not forward them, but packets addressed to the phone still arrive.
 */
object UdpFinder {
    suspend fun search(
        openSocket: () -> DatagramSocket,
        key: Blob,
        broadcast: List<InetAddress>,
        sweep: List<InetAddress>,
        port: Int = Wire.PORT,
        roundPauseMs: Long = 2_500,
        onFound: (InetSocketAddress) -> Unit,
    ): Unit = withContext(Dispatchers.IO) {
        val nonce = UUID.randomUUID()
        val socket = openSocket()
        try {
            coroutineScope {
                socket.soTimeout = 100
                launch {
                    val buffer = ByteArray(256)
                    while (isActive) {
                        try {
                            val packet = DatagramPacket(buffer, buffer.size)
                            socket.receive(packet)
                            val tcpPort = DiscoveryPacket.openReply(key, nonce, buffer, packet.length) ?: continue
                            onFound(InetSocketAddress(packet.address, tcpPort))
                        } catch (e: SocketTimeoutException) {
                            // Look again; this is also where cancellation is noticed.
                        } catch (e: IOException) {
                            delay(100)
                        }
                    }
                }
                val probe = DiscoveryPacket.probe(key, nonce)
                while (true) {
                    broadcast.forEach { sendQuietly(socket, probe, it, port) }
                    delay(120)
                    sweep.forEachIndexed { index, host ->
                        sendQuietly(socket, probe, host, port)
                        if (index % 16 == 15) delay(4)
                    }
                    delay(roundPauseMs)
                }
            }
        } finally {
            socket.close()
        }
    }

    private suspend fun sendQuietly(socket: DatagramSocket, data: ByteArray, host: InetAddress, port: Int) {
        currentCoroutineContext().ensureActive()
        try {
            socket.send(DatagramPacket(data, data.size, host, port))
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            // One unreachable address must not end the search.
        }
    }
}

/** Remembers which addresses are being tried so each is dialled once at a time. */
internal class AddressBook {
    private val busy = ConcurrentHashMap.newKeySet<InetSocketAddress>()
    fun claim(address: InetSocketAddress) = busy.add(address)
    fun release(address: InetSocketAddress) = busy.remove(address)
}
