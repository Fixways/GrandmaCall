package com.home.grandmacall.shared

import java.io.IOException
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Both ends of the real protocol over real sockets on this computer. Only the alarm is fake. */
class EndToEndTest {
    private val clock = MonotonicClock { System.nanoTime() / 1_000_000 }

    private class FakeAlarm : AlarmPort {
        val starts = AtomicInteger()
        val stops = AtomicInteger()
        @Volatile var works = true
        override fun start(test: Boolean): Boolean {
            starts.incrementAndGet()
            return works
        }
        override fun stop() {
            stops.incrementAndGet()
        }
    }

    private class Log : CallJournal {
        val lines = CopyOnWriteArrayList<String>()
        override fun received(callId: UUID, test: Boolean) { lines += "received" }
        override fun alarmStarted(callId: UUID) { lines += "started" }
        override fun alarmFailed(callId: UUID) { lines += "failed" }
        override fun duplicate(callId: UUID) { lines += "duplicate" }
        override fun repeated(callId: UUID, ringing: UUID) { lines += "repeated" }
        override fun acknowledged(callId: UUID) { lines += "acknowledged" }
        override fun expired(callId: UUID) { lines += "expired" }
    }

    private class Memory : DeskStore {
        @Volatile var text: String? = null
        override fun load() = text
        override fun save(snapshot: String) { text = snapshot }
    }

    /** A pretend Nenek phone at [host]. Linux answers for all of 127.0.0.0/8, so it can "move". */
    private inner class Receiver(val identity: DeviceIdentity = DeviceIdentity.generate("nenek")) : ReceiverServer.Events {
        val alarm = FakeAlarm()
        val log = Log()
        val memory = Memory()
        val refusals = CopyOnWriteArrayList<String>()
        @Volatile var peer: PairedPeer? = null
        @Volatile var session: PairingSession? = null
        var desk = CallDesk(alarm, log, memory)
        private var server: ReceiverServer? = null
        private var responder: DiscoveryResponder? = null
        lateinit var address: InetSocketAddress

        fun start(host: String, port: Int = PORT) = apply {
            val ip = InetAddress.getByName(host)
            val allow = { it: InetAddress -> it.isLoopbackAddress }
            val live = ReceiverServer(identity, "S24", desk, { peer }, { session }, this, clock, allow)
            val socket = Ports.tcp(ip, port)
            assertEquals("got the agreed port", port, socket.localPort)
            live.start(socket)
            server = live
            responder = DiscoveryResponder(Ports.udp(port, ip), { peer?.discoveryKey }, { live.port }, allow).apply { start() }
            address = InetSocketAddress(ip, port)
        }

        fun stop() {
            server?.stop()
            responder?.stop()
        }

        fun touchScreen() = server!!.announce(desk.acknowledge(), RingState.ACKNOWLEDGED)
        fun unpair() {
            peer = null
            server!!.disconnectAll()
        }

        override fun connectionOpened() = Unit
        override fun peerVerified(address: InetAddress) = Unit
        override fun paired(peer: PairedPeer) { this.peer = peer }
        override fun refused(address: InetAddress, reason: String) { refusals += reason }
        override fun listenerFailed(error: IOException) = Unit
    }

    private inner class Sender(
        retryWindowMs: Long = 4_000,
        val identity: DeviceIdentity = DeviceIdentity.generate("panggil"),
    ) : Link {
        override var problem = LinkProblem.NONE
        override var peer: PairedPeer? = null
        override var lastEndpoint: InetSocketAddress? = null
        val sockets = AtomicInteger()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = CallEngine(
            scope, identity, this, clock,
            CallEngine.Timing(retryWindowMs, reconnectWindowMs = retryWindowMs, showAcknowledgedMs = 300, restMs = 100),
        )

        override fun newSocket(): Socket {
            sockets.incrementAndGet()
            return Socket()
        }

        @Volatile var canDiscover = true

        override suspend fun discover(peer: PairedPeer, onFound: (InetSocketAddress) -> Unit) = if (!canDiscover) awaitCancellation() else UdpFinder.search(
            openSocket = { DatagramSocket() },
            key = peer.discoveryKey,
            broadcast = emptyList(),
            sweep = Subnet(InetAddress.getByName("127.0.0.1"), 24).hosts(),
            port = PORT,
            roundPauseMs = 500,
            onFound = onFound,
        )

        fun pairWith(receiver: Receiver, code: String, pin: Boolean = true) = PairingClient.pair(
            Socket(), receiver.address, identity, "Telefon Nenek", code, receiver.identity.fingerprint.takeIf { pin },
        )

        suspend inline fun <reified T : CallUi> await(limitMs: Long = 12_000): T =
            withTimeoutOrNull(limitMs) { engine.state.first { it is T } as T }
                ?: throw AssertionError("waited for ${T::class.java.simpleName} but the state is ${engine.state.value}")
    }

    private val opened = ArrayList<() -> Unit>()

    private fun receiver() = Receiver().also { opened += { it.stop() } }
    private fun sender(retryWindowMs: Long = 4_000) = Sender(retryWindowMs).also { opened += { it.scope.cancel() } }

    private fun pairedCouple(host: String = "127.0.0.10", retryWindowMs: Long = 4_000): Pair<Receiver, Sender> {
        val receiver = receiver().start(host)
        val sender = sender(retryWindowMs)
        receiver.session = PairingSession(clock)
        sender.peer = sender.pairWith(receiver, receiver.session!!.code)
        sender.lastEndpoint = receiver.address
        return receiver to sender
    }

    @After fun closeEverything() = opened.forEach { it() }

    @Test fun `tap, alarm, touch, confirmation`() = runBlocking {
        val (receiver, sender) = pairedCouple()
        assertTrue(sender.engine.call())
        sender.await<CallUi.Delivered>()
        assertEquals(1, receiver.alarm.starts.get())
        assertEquals(0, receiver.alarm.stops.get())
        receiver.touchScreen()
        sender.await<CallUi.Acknowledged>()
        assertEquals(1, receiver.alarm.stops.get())
        sender.await<CallUi.Idle>()
        assertEquals(listOf("received", "started", "acknowledged"), receiver.log.lines)
    }

    @Test fun `a second call works after the first was answered`() = runBlocking {
        val (receiver, sender) = pairedCouple()
        repeat(3) {
            assertTrue(sender.engine.call())
            sender.await<CallUi.Delivered>()
            receiver.touchScreen()
            sender.await<CallUi.Acknowledged>()
            sender.await<CallUi.Idle>()
            Thread.sleep(150)
        }
        assertEquals(3, receiver.alarm.starts.get())
    }

    @Test fun `rapid taps make one call`() = runBlocking {
        val (receiver, sender) = pairedCouple()
        val accepted = (1..20).count { sender.engine.call() }
        assertEquals(1, accepted)
        sender.await<CallUi.Delivered>()
        assertFalse(sender.engine.call())
        assertEquals(1, receiver.alarm.starts.get())
    }

    @Test fun `receiver is found again after its address changes`() = runBlocking {
        val (receiver, sender) = pairedCouple("127.0.0.10")
        receiver.stop()
        receiver.start("127.0.0.77")
        sender.engine.call()
        sender.await<CallUi.Delivered>()
        assertEquals("127.0.0.77", sender.lastEndpoint!!.address.hostAddress)
        assertEquals(1, receiver.alarm.starts.get())
    }

    @Test fun `receiver is found with no remembered address`() = runBlocking {
        val (receiver, sender) = pairedCouple("127.0.0.200")
        sender.lastEndpoint = null
        sender.engine.call()
        sender.await<CallUi.Delivered>()
        assertEquals(receiver.address, sender.lastEndpoint)
    }

    @Test fun `unreachable receiver ends in failure, never in delivered`() = runBlocking {
        val (receiver, sender) = pairedCouple()
        receiver.stop()
        val seen = CopyOnWriteArrayList<CallUi>()
        val start = clock.now()
        sender.engine.call()
        withTimeout(12_000) {
            sender.engine.state.first {
                seen += it
                it is CallUi.Failed
            }
        }
        assertEquals(CallUi.Failed(FailReason.UNREACHABLE), sender.engine.state.value)
        assertTrue(clock.now() - start in 3_900..5_500)
        assertFalse(seen.any { it is CallUi.Delivered || it is CallUi.Acknowledged })
    }

    @Test fun `call gets through when the receiver comes back within the retry window`() = runBlocking {
        val (receiver, sender) = pairedCouple()
        receiver.stop()
        sender.engine.call()
        Thread.sleep(1_500)
        receiver.start("127.0.0.10")
        sender.await<CallUi.Delivered>()
        assertEquals(1, receiver.alarm.starts.get())
    }

    @Test fun `connection lost while ringing reconnects without a second alarm`() = runBlocking {
        val (receiver, sender) = pairedCouple()
        sender.engine.call()
        sender.await<CallUi.Delivered>()
        receiver.stop()
        withTimeout(5_000) { sender.engine.state.first { it is CallUi.Delivered && it.reconnecting } }
        receiver.start("127.0.0.10")
        withTimeout(5_000) { sender.engine.state.first { it is CallUi.Delivered && !it.reconnecting } }
        receiver.touchScreen()
        sender.await<CallUi.Acknowledged>()
        assertEquals(1, receiver.alarm.starts.get())
    }

    @Test fun `answer given while disconnected still reaches the sender`() = runBlocking {
        val (receiver, sender) = pairedCouple()
        sender.engine.call()
        sender.await<CallUi.Delivered>()
        receiver.stop()
        receiver.desk.acknowledge()
        receiver.start("127.0.0.10")
        sender.await<CallUi.Acknowledged>()
        assertEquals(1, receiver.alarm.starts.get())
    }

    @Test fun `alarm that cannot start is reported as failure`() = runBlocking {
        val (receiver, sender) = pairedCouple()
        receiver.alarm.works = false
        sender.engine.call()
        val failed = sender.await<CallUi.Failed>()
        assertEquals(FailReason.ALARM_FAILED, failed.reason)
        assertTrue("retried", receiver.alarm.starts.get() > 1)
    }

    @Test fun `stranger on the same Wi-Fi cannot start an alarm`() = runBlocking {
        val (receiver, sender) = pairedCouple()
        val stranger = sender()
        stranger.peer = sender.peer // Even knowing the receiver's identity and discovery key.
        stranger.lastEndpoint = receiver.address
        stranger.engine.call()
        assertEquals(FailReason.REFUSED, stranger.await<CallUi.Failed>().reason)
        assertEquals(0, receiver.alarm.starts.get())
        assertTrue(receiver.refusals.contains("not a paired device"))
    }

    @Test fun `stranger cannot call during someone else's pairing window`() = runBlocking {
        val (receiver, _) = pairedCouple()
        receiver.session = PairingSession(clock)
        val stranger = DeviceIdentity.generate("stranger")
        ReceiverConnection.open(Socket(), receiver.address, stranger) { true }.use {
            assertFalse(it.hello.paired)
            it.send(Message.Call(UUID.randomUUID(), it.hello.nonce, 0, 1, false))
            try {
                it.read(3_000)
                fail("answered a stranger")
            } catch (e: IOException) {
                // Connection closed, as it should be.
            }
        }
        assertEquals(0, receiver.alarm.starts.get())
    }

    @Test fun `sender refuses an impostor at the receiver's address`() = runBlocking {
        val (receiver, sender) = pairedCouple()
        receiver.stop()
        val impostor = receiver()
        impostor.peer = PairedPeer("x", sender.identity.fingerprint, sender.peer!!.discoveryKey, 0)
        impostor.start("127.0.0.10")
        sender.engine.call()
        sender.await<CallUi.Failed>()
        assertEquals(0, impostor.alarm.starts.get())
    }

    @Test fun `unpaired phone loses access at once, even with a live connection`() = runBlocking {
        val (receiver, sender) = pairedCouple()
        assertNotNull(sender.engine.probe(3_000))
        receiver.unpair()
        assertNull(sender.engine.probe(1_500))
        sender.engine.call()
        assertEquals(FailReason.REFUSED, sender.await<CallUi.Failed>().reason)
        assertEquals(0, receiver.alarm.starts.get())
    }

    @Test fun `retransmitted, replayed and stale calls never start another alarm`() {
        val (receiver, sender) = pairedCouple()
        val id = UUID.randomUUID()
        fun open() = ReceiverConnection.open(Socket(), receiver.address, sender.identity) { it == receiver.identity.fingerprint }
        open().use {
            val call = Message.Call(id, it.hello.nonce, 0, 1, false)
            repeat(5) { _ ->
                it.send(call)
                assertEquals(Message.CallState(id, RingState.RINGING), it.read(3_000))
            }
        }
        assertEquals(1, receiver.alarm.starts.get())
        val oldNonce = open().use { it.hello.nonce }
        open().use {
            it.send(Message.Call(UUID.randomUUID(), oldNonce, 0, 1, false))
            try {
                it.read(3_000)
                fail("accepted a nonce from another connection")
            } catch (e: IOException) {
                // Expected.
            }
        }
        receiver.desk.acknowledge()
        open().use {
            it.send(Message.Call(id, it.hello.nonce, 0, 2, false))
            assertEquals(RingState.ACKNOWLEDGED, (it.read(3_000) as Message.CallState).state)
            for (age in listOf(Wire.CALL_MAX_AGE_MS.toInt() + 1, 3 * 3_600_000, -5)) {
                val old = UUID.randomUUID()
                it.send(Message.Call(old, it.hello.nonce, age, 1, false))
                assertEquals(Message.CallState(old, RingState.EXPIRED), it.read(3_000))
            }
        }
        assertEquals(1, receiver.alarm.starts.get())
    }

    @Test fun `call stuck in the network after the greeting is refused`() {
        val offset = AtomicLong()
        val alarm = FakeAlarm()
        val events = receiver()
        val sender = DeviceIdentity.generate("s")
        events.peer = PairedPeer("s", sender.fingerprint, Blob(ByteArray(32)), 0)
        val server = ReceiverServer(
            events.identity, "n", CallDesk(alarm, Log(), Memory()), { events.peer }, { null }, events,
            { clock.now() + offset.get() }, { true },
        )
        val socket = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        server.start(socket)
        ReceiverConnection.open(Socket(), InetSocketAddress("127.0.0.1", socket.localPort), sender) { true }.use {
            offset.set(Wire.HELLO_FRESH_MS + 500)
            it.send(Message.Call(UUID.randomUUID(), it.hello.nonce, 5, 1, false))
            assertEquals(RingState.EXPIRED, (it.read(3_000) as Message.CallState).state)
        }
        server.stop()
        assertEquals(0, alarm.starts.get())
    }

    @Test fun `memory of old calls survives a restart`() {
        val memory = Memory()
        val id = UUID.randomUUID()
        val alarm = FakeAlarm()
        val before = CallDesk(alarm, Log(), memory)
        assertEquals(RingState.RINGING, before.call(id, test = false, fresh = true))
        val after = CallDesk(alarm, Log(), memory)
        assertEquals(listOf(id), after.ringing)
        after.acknowledge()
        assertEquals(RingState.ACKNOWLEDGED, CallDesk(alarm, Log(), memory).call(id, test = false, fresh = true))
        assertEquals(1, alarm.starts.get())
        memory.text = "rubbish\n\nzz 9\n$id 99"
        assertEquals(RingState.UNKNOWN, CallDesk(alarm, Log(), memory).stateOf(id))
    }

    @Test fun `pressing again while ringing joins the same alarm and both are answered`() {
        val alarm = FakeAlarm()
        val log = Log()
        val desk = CallDesk(alarm, log, Memory())
        val first = UUID.randomUUID()
        val second = UUID.randomUUID()
        desk.call(first, test = false, fresh = true)
        assertEquals(RingState.RINGING, desk.call(second, test = false, fresh = true))
        assertEquals(1, alarm.starts.get())
        assertEquals(listOf(first, second), desk.acknowledge())
        assertEquals(listOf("received", "started", "repeated", "acknowledged", "acknowledged"), log.lines)
    }

    @Test fun `typed code pairs without the QR fingerprint`() {
        val receiver = receiver().start("127.0.0.10")
        val sender = sender()
        receiver.session = PairingSession(clock)
        val peer = sender.pairWith(receiver, receiver.session!!.code, pin = false)
        assertEquals(receiver.identity.fingerprint, peer.fingerprint)
        assertEquals(sender.identity.fingerprint, receiver.peer!!.fingerprint)
        assertEquals(receiver.peer!!.discoveryKey, peer.discoveryKey)
        assertEquals("Telefon Nenek", receiver.peer!!.name)
        assertEquals(peer, PairedPeer.deserialize(peer.serialize()))
    }

    @Test fun `pairing codes fail when wrong, reused, exhausted or expired`() {
        val receiver = receiver().start("127.0.0.10")
        val sender = sender()
        fun attempt(code: String) = try {
            sender.pairWith(receiver, code)
            null
        } catch (e: PairingException) {
            e.reason
        } catch (e: NotAuthorizedException) {
            PairingException.Reason.WINDOW_CLOSED
        }
        val wrong = "000000000000"
        assertEquals("no window", PairingException.Reason.WINDOW_CLOSED, attempt(wrong))
        receiver.session = PairingSession(clock)
        repeat(4) { assertEquals(PairingException.Reason.WRONG_CODE, attempt(wrong)) }
        assertEquals(PairingException.Reason.WINDOW_CLOSED, attempt(wrong))
        assertEquals("too many tries", PairingException.Reason.WINDOW_CLOSED, attempt(receiver.session!!.code))
        assertNull(receiver.peer)

        var now = 0L
        receiver.session = PairingSession({ now })
        now = Wire.PAIRING_TTL_MS
        assertEquals("expired", PairingException.Reason.WINDOW_CLOSED, attempt(receiver.session!!.code))

        receiver.session = PairingSession(clock)
        assertNull(attempt(receiver.session!!.code))
        assertEquals("used twice", PairingException.Reason.WINDOW_CLOSED, attempt(receiver.session!!.code))
    }

    @Test fun `man in the middle cannot relay a typed code`() {
        val receiver = receiver().start("127.0.0.10")
        receiver.session = PairingSession(clock)
        val code = receiver.session!!.code
        val victim = DeviceIdentity.generate("victim")
        val attacker = DeviceIdentity.generate("attacker")
        ReceiverConnection.open(Socket(), receiver.address, attacker) { true }.use {
            // The victim connected to the attacker, so its proof names the attacker's certificate.
            val nonce = UUID.randomUUID()
            val stolen = PairingProof(code, victim.fingerprint, attacker.fingerprint, nonce, it.hello.nonce).fromSender()
            it.send(Message.PairRequest(nonce, "evil", stolen))
            assertEquals(Message.PairReject(ReceiverServer.REJECT_WRONG_CODE), it.read(3_000))
        }
        assertNull(receiver.peer)
    }

    @Test fun `missing Wi-Fi, permission and pairing are reported as such`() = runBlocking {
        val sender = sender()
        sender.engine.call()
        assertEquals(FailReason.NOT_PAIRED, sender.await<CallUi.Failed>().reason)
        sender.engine.dismissFailure()
        Thread.sleep(150)
        val (_, paired) = pairedCouple("127.0.0.30")
        paired.problem = LinkProblem.NO_PERMISSION
        paired.engine.call()
        assertEquals(FailReason.NO_PERMISSION, paired.await<CallUi.Failed>().reason)
        Thread.sleep(150)
        paired.problem = LinkProblem.NO_WIFI
        paired.engine.call()
        withTimeout(2_000) { paired.engine.state.first { it == CallUi.Calling(Progress.NO_WIFI) } }
        paired.problem = LinkProblem.NONE
        paired.await<CallUi.Delivered>()
        Unit
    }

    @Test fun `random bytes and half-open connections do not stop the listener`() = runBlocking {
        val (receiver, sender) = pairedCouple()
        repeat(4) {
            Socket().use { s ->
                s.connect(receiver.address)
                s.getOutputStream().write(ByteArray(300) { (it * 7).toByte() })
            }
        }
        val idle = List(3) { Socket().also { s -> s.connect(receiver.address) } }
        sender.engine.call()
        sender.await<CallUi.Delivered>()
        idle.forEach { it.close() }
    }

    @Test fun `delivery time on this computer`() = runBlocking {
        val (receiver, sender) = pairedCouple()
        val times = (1..15).map {
            sender.engine.call()
            val latency = sender.await<CallUi.Delivered>().latencyMs
            receiver.touchScreen()
            sender.await<CallUi.Idle>()
            Thread.sleep(150)
            latency
        }.sorted()
        println("LATENCY loopback ms: median=${times[7]} max=${times.last()} all=$times")
        assertTrue(times[7] < 1_000)
    }

    /** Forwards to [target], delays every packet, and cuts many connections at a random moment. */
    private class BadWifi(private val target: InetSocketAddress, seed: Long) {
        private val random = java.util.Random(seed)
        private val server = ServerSocket(0, 20, InetAddress.getByName("127.0.0.1"))
        val address = InetSocketAddress("127.0.0.1", server.localPort)
        val cuts = AtomicInteger()
        val accepted = AtomicInteger()

        init {
            daemon {
                while (true) {
                    val near = server.accept()
                    accepted.incrementAndGet()
                    val far = Socket().apply { connect(target) }
                    val cutAfter = synchronized(random) { if (random.nextInt(100) < 45) random.nextInt(350) else -1 }
                    pipe(near, far)
                    pipe(far, near)
                    if (cutAfter >= 0) daemon {
                        Thread.sleep(cutAfter.toLong())
                        cuts.incrementAndGet()
                        near.close()
                        far.close()
                    }
                }
            }
        }

        private fun pipe(from: Socket, to: Socket) = daemon {
            val buffer = ByteArray(4096)
            while (true) {
                val count = from.getInputStream().read(buffer)
                if (count < 0) break
                Thread.sleep(synchronized(random) { 10L + random.nextInt(50) })
                to.getOutputStream().write(buffer, 0, count)
            }
            to.shutdownOutput()
        }

        private fun daemon(work: () -> Unit) {
            Thread {
                try {
                    work()
                } catch (e: IOException) {
                    // The connection was cut or the test ended.
                }
            }.apply { isDaemon = true }.start()
        }

        fun stop() = server.close()
    }

    @Test fun `on a bad connection every call rings exactly once and every answer arrives`() = runBlocking {
        val seeds = System.getProperty("badWifiSeeds", "7").split(',').map { it.toLong() }
        for (seed in seeds) {
            val (receiver, sender) = pairedCouple("127.0.0.${20 + seed % 200}", retryWindowMs = Wire.RETRY_WINDOW_MS)
            val wifi = BadWifi(receiver.address, seed)
            opened += { wifi.stop() }
            sender.canDiscover = false
            sender.lastEndpoint = wifi.address
            val calls = 12
            val times = (1..calls).map { number ->
                assertTrue(sender.engine.call())
                val latency = sender.await<CallUi.Delivered>(35_000).latencyMs
                assertEquals("alarms after call $number", number, receiver.alarm.starts.get())
                receiver.touchScreen()
                sender.await<CallUi.Acknowledged>(35_000)
                sender.await<CallUi.Idle>()
                Thread.sleep(150)
                latency
            }.sorted()
            println("LATENCY bad link ms: seed=$seed median=${times[calls / 2]} max=${times.last()} cut=${wifi.cuts.get()} of ${wifi.accepted.get()}")
            assertTrue("the link was really bad", wifi.cuts.get() > 0)
            receiver.stop()
        }
    }

    private companion object {
        const val PORT = 28621
    }
}
