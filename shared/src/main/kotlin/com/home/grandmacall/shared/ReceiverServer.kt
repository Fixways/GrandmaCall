package com.home.grandmacall.shared

import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.GeneralSecurityException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLSocket

/** Accepts connections from the paired phone. Knows nothing about Android. */
class ReceiverServer(
    private val identity: DeviceIdentity,
    private val deviceName: String,
    private val desk: CallDesk,
    private val peer: () -> PairedPeer?,
    private val pairing: () -> PairingSession?,
    private val events: Events,
    private val clock: MonotonicClock,
    private val allowAddress: (InetAddress) -> Boolean,
) {
    interface Events {
        /** Called the moment anything connects, so the phone can be kept awake to answer. */
        fun connectionOpened()

        /** The paired phone proved its identity. */
        fun peerVerified(address: InetAddress)
        fun paired(peer: PairedPeer)
        fun refused(address: InetAddress, reason: String)

        /** The listening socket died for a reason other than [stop]. */
        fun listenerFailed(error: IOException)
    }

    private val tls = PinnedTls(identity) { it == identity.fingerprint || it == peer()?.fingerprint || pairing()?.open == true }
    private val sessions = ConcurrentHashMap.newKeySet<Session>()
    private val perAddress = ConcurrentHashMap<InetAddress, AtomicInteger>()
    private val announcer = Executors.newSingleThreadExecutor { Thread(it, "announcer").apply { isDaemon = true } }
    private val workers = ThreadPoolExecutor(0, MAX_CONNECTIONS, 20, TimeUnit.SECONDS, SynchronousQueue()) {
        Thread(it, "caller-connection").apply { isDaemon = true }
    }

    @Volatile private var server: ServerSocket? = null
    @Volatile private var stopped = false

    val port: Int get() = server?.localPort ?: 0

    fun start(socket: ServerSocket) {
        server = socket
        Thread({ acceptLoop(socket) }, "call-listener").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        stopped = true
        server?.closeQuietly()
        sessions.forEach { it.close() }
        workers.shutdown()
        announcer.shutdown()
    }

    /** Drops every live connection, for example right after unpairing. */
    fun disconnectAll() = sessions.forEach { it.close() }

    /** Pushes a state change to whoever is waiting for these calls. Safe on the main thread. */
    fun announce(callIds: Collection<UUID>, state: RingState) {
        try {
            announcer.execute {
                for (id in callIds) sessions.filter { it.waitingFor == id }.forEach { it.push(Message.CallState(id, state)) }
            }
        } catch (e: RejectedExecutionException) {
            // Stopping. The sender will ask again when it reconnects.
        }
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (!stopped) {
            val raw = try {
                socket.accept()
            } catch (e: IOException) {
                if (!stopped) events.listenerFailed(e)
                return
            }
            if (stopped) raw.closeQuietly() else admit(raw)
        }
    }

    private fun admit(raw: Socket) {
        val address = raw.inetAddress
        if (!allowAddress(address)) {
            raw.closeQuietly()
            events.refused(address, "not on this Wi-Fi network")
            return
        }
        val count = perAddress.getOrPut(address) { AtomicInteger() }
        if (count.incrementAndGet() > MAX_PER_ADDRESS) {
            count.decrementAndGet()
            raw.closeQuietly()
            return
        }
        events.connectionOpened()
        try {
            workers.execute {
                try {
                    serve(raw)
                } finally {
                    raw.closeQuietly()
                    count.decrementAndGet()
                }
            }
        } catch (e: RejectedExecutionException) {
            raw.closeQuietly()
            count.decrementAndGet()
        }
    }

    private fun serve(raw: Socket) {
        var session: Session? = null
        try {
            raw.tcpNoDelay = true
            raw.soTimeout = Wire.HANDSHAKE_TIMEOUT_MS
            val socket = tls.server(raw)
            val fingerprint = tls.handshake(socket)
            session = Session(socket, fingerprint)
            sessions.add(session)
            session.run()
        } catch (e: GeneralSecurityException) {
            events.refused(raw.inetAddress, e.message ?: "security check failed")
        } catch (e: ProtocolException) {
            events.refused(raw.inetAddress, "bad message: ${e.message}")
        } catch (e: javax.net.ssl.SSLException) {
            if (session == null) events.refused(raw.inetAddress, "not a paired device")
        } catch (e: IOException) {
            // Normal end of a connection: the sender closed the app or left the network.
        } finally {
            session?.let {
                sessions.remove(it)
                it.close()
            }
        }
    }

    private inner class Session(private val socket: SSLSocket, private val fingerprint: Blob) {
        @Volatile var waitingFor: UUID? = null
        private val nonce = UUID.randomUUID()

        fun push(message: Message) = try {
            send(message)
        } catch (e: IOException) {
            close()
        }

        @Synchronized
        private fun send(message: Message) = MessageCodec.write(socket.outputStream, message)

        fun close() = socket.closeQuietly()

        private fun isPeer() = peer()?.fingerprint == fingerprint

        fun run() {
            // Taken before the greeting leaves, so network delay always counts against the call.
            val greetedAt = clock.now()
            send(Message.Hello(nonce, paired = isPeer(), pairingOpen = pairing()?.open == true))
            if (isPeer()) events.peerVerified(socket.inetAddress)
            socket.soTimeout = Wire.SILENCE_TIMEOUT_MS
            while (true) {
                when (val message = MessageCodec.read(socket.inputStream)) {
                    is Message.Ping -> send(Message.Pong(message.sequence))
                    is Message.Call -> onCall(message, greetedAt)
                    is Message.Query -> {
                        requirePeer()
                        waitingFor = message.callId
                        send(Message.CallState(message.callId, desk.stateOf(message.callId)))
                    }
                    is Message.PairRequest -> onPairRequest(message)
                    else -> throw ProtocolException("unexpected ${message.javaClass.simpleName}")
                }
            }
        }

        private fun onCall(message: Message.Call, greetedAt: Long) {
            requirePeer()
            if (message.nonce != nonce) throw ProtocolException("replayed call")
            val fresh = message.ageMs in 0..Wire.CALL_MAX_AGE_MS && clock.now() - greetedAt <= Wire.HELLO_FRESH_MS
            // Registered first, so an instant response cannot slip between ringing and waiting.
            waitingFor = message.callId
            send(Message.CallState(message.callId, desk.call(message.callId, message.test, fresh)))
        }

        private fun onPairRequest(message: Message.PairRequest) {
            val session = pairing()
            val proof = session?.let {
                PairingProof(it.code, fingerprint, identity.fingerprint, message.nonce, nonce)
            }
            if (proof == null || !session.redeem(proof, message.proof)) {
                send(Message.PairReject(if (session?.open == true) REJECT_WRONG_CODE else REJECT_CLOSED))
                events.refused(socket.inetAddress, "wrong or expired pairing code")
                return
            }
            events.paired(PairedPeer(message.name, fingerprint, proof.discoveryKey(), System.currentTimeMillis()))
            send(Message.PairAccept(deviceName, proof.fromReceiver()))
        }

        private fun requirePeer() {
            if (!isPeer()) throw GeneralSecurityException("not a paired device")
        }
    }

    companion object {
        const val REJECT_WRONG_CODE = 1
        const val REJECT_CLOSED = 2
        private const val MAX_CONNECTIONS = 16
        private const val MAX_PER_ADDRESS = 6
    }
}

internal fun java.io.Closeable.closeQuietly() {
    try {
        close()
    } catch (e: IOException) {
        // Nothing useful can be done.
    }
}
