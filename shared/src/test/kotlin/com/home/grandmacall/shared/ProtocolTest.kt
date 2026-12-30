package com.home.grandmacall.shared

import java.net.InetAddress
import java.util.Random
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ProtocolTest {
    private val proof = Blob(ByteArray(32) { it.toByte() })
    private val samples = listOf(
        Message.Hello(UUID.randomUUID(), paired = true, pairingOpen = false),
        Message.Call(UUID.randomUUID(), UUID.randomUUID(), 1234, 2, true),
        Message.Query(UUID.randomUUID()),
        Message.CallState(UUID.randomUUID(), RingState.ACKNOWLEDGED),
        Message.Ping(7),
        Message.Pong(-1),
        Message.PairRequest(UUID.randomUUID(), "Telefon Nenek 👵", proof),
        Message.PairAccept("S24 Ultra", proof),
        Message.PairReject(1),
    )

    @Test fun `every message survives a round trip`() {
        samples.forEach { assertEquals(it, MessageCodec.decode(MessageCodec.encode(it))) }
    }

    @Test fun `extra, missing and unknown bytes are refused`() {
        samples.forEach {
            val good = MessageCodec.encode(it)
            refused(good + 0)
            refused(good.copyOf(good.size - 1))
            refused(good.copyOf().also { b -> b[0] = 9 })
            refused(good.copyOf().also { b -> b[1] = 77 })
        }
    }

    @Test fun `random garbage never causes anything but a protocol error`() {
        val random = Random(42)
        repeat(50_000) {
            val bytes = ByteArray(random.nextInt(90) + 2).also(random::nextBytes)
            if (random.nextBoolean()) bytes[0] = 1
            if (random.nextBoolean()) bytes[1] = (random.nextInt(9) + 1).toByte()
            try {
                MessageCodec.decode(bytes)
            } catch (e: ProtocolException) {
                // Expected.
            }
        }
    }

    @Test fun `oversized frame is refused before its body is read`() {
        try {
            MessageCodec.read(byteArrayOf(0x7f, 0x7f).inputStream())
            fail()
        } catch (e: ProtocolException) {
            // Expected.
        }
    }

    @Test fun `names lose control characters and are cut on whole characters`() {
        assertEquals("ab", MessageCodec.cleanName(" a\n\u0000b "))
        val long = MessageCodec.cleanName("👵".repeat(60))
        assertEquals(Wire.MAX_NAME_BYTES, long.toByteArray().size)
        assertEquals("👵".repeat(24), long)
    }

    @Test fun `identity survives storage and has a usable certificate`() {
        val identity = DeviceIdentity.generate("test")
        identity.certificate.verify(identity.certificate.publicKey)
        assertEquals(identity.fingerprint, DeviceIdentity.deserialize(identity.serialize()).fingerprint)
        assertNotEquals(identity.fingerprint, DeviceIdentity.generate("test").fingerprint)
    }

    @Test fun `pairing codes forgive common typing mistakes`() {
        val code = PairingCode.generate()
        assertEquals(12, code.length)
        assertEquals(code, PairingCode.normalize(PairingCode.display(code).lowercase()))
        assertEquals("0011ABCDEFGH", PairingCode.normalize("oOiL abcd-efgh"))
        assertNull(PairingCode.normalize("short"))
        assertNull(PairingCode.normalize("ABCDEFGHJKM!"))
    }

    @Test fun `QR content survives a round trip and rejects anything else`() {
        val payload = PairingPayload(InetAddress.getByName("192.168.1.23"), Wire.PORT, proof, PairingCode.generate())
        assertEquals(payload, PairingPayload.parse(payload.toUri()))
        listOf(
            "https://example.com", "", payload.toUri().replace("v=1", "v=2"),
            payload.toUri().replace("192.168.1.23", "evil.example"),
            payload.toUri().replace("192.168.1.23", "999.1.1.1"),
            payload.toUri().dropLast(1),
        ).forEach { assertNull(it, PairingPayload.parse(it)) }
    }

    @Test fun `discovery packets need the pairing key`() {
        val key = Blob(ByteArray(32) { 1 })
        val other = Blob(ByteArray(32) { 2 })
        val nonce = UUID.randomUUID()
        val probe = DiscoveryPacket.probe(key, nonce)
        assertEquals(nonce, DiscoveryPacket.openProbe(key, probe, probe.size))
        assertNull(DiscoveryPacket.openProbe(other, probe, probe.size))
        assertNull(DiscoveryPacket.openProbe(key, probe, probe.size - 1))
        val reply = DiscoveryPacket.reply(key, nonce, 28620)
        assertEquals(28620, DiscoveryPacket.openReply(key, nonce, reply, reply.size))
        assertNull(DiscoveryPacket.openReply(key, UUID.randomUUID(), reply, reply.size))
        assertNull(DiscoveryPacket.openReply(key, nonce, probe, probe.size))
        reply[22] = 5
        assertNull(DiscoveryPacket.openReply(key, nonce, reply, reply.size))
    }

    @Test fun `subnet arithmetic`() {
        val net = Subnet(InetAddress.getByName("192.168.1.23"), 24)
        assertTrue(net.contains(InetAddress.getByName("192.168.1.200")))
        assertFalse(net.contains(InetAddress.getByName("192.168.2.1")))
        assertFalse(net.contains(InetAddress.getByName("8.8.8.8")))
        assertEquals("192.168.1.255", net.broadcast().hostAddress)
        assertEquals(253, net.hosts().size)
        assertFalse(net.hosts().any { it.hostAddress == "192.168.1.23" })
        assertEquals(253, Subnet(InetAddress.getByName("10.0.5.9"), 8).hosts().size)
        assertEquals(1021, Subnet(InetAddress.getByName("192.168.4.9"), 22).hosts().size)
    }
}

private fun refused(bytes: ByteArray) {
    try {
        MessageCodec.decode(bytes)
    } catch (e: ProtocolException) {
        return
    }
    fail("accepted ${bytes.size} bad bytes")
}

class AlarmPolicyTest {
    private class FakeVolume(override val maximum: Int, override var level: Int) : VolumeControl
    private class FakeBackup : VolumeBackup {
        override var original: Int? = null
        override var raisedTo: Int? = null
    }

    @Test fun `volume goes to maximum and comes back`() {
        val volume = FakeVolume(15, 4)
        val keeper = VolumeKeeper(volume, FakeBackup())
        keeper.raise(100)
        assertEquals(15, volume.level)
        keeper.raise(100)
        keeper.restore()
        assertEquals(4, volume.level)
    }

    @Test fun `a volume the person chose during the alarm is kept`() {
        val volume = FakeVolume(15, 4)
        val keeper = VolumeKeeper(volume, FakeBackup())
        keeper.raise(100)
        volume.level = 9
        keeper.raise(100)
        assertEquals(9, volume.level)
        keeper.restore()
        assertEquals(9, volume.level)
    }

    @Test fun `volume is restored by a new process after a crash`() {
        val volume = FakeVolume(15, 6)
        val backup = FakeBackup()
        VolumeKeeper(volume, backup).raise(100)
        VolumeKeeper(volume, backup).restore()
        assertEquals(6, volume.level)
    }

    @Test fun `volume is never lowered to reach the target`() {
        val volume = FakeVolume(15, 15)
        val keeper = VolumeKeeper(volume, FakeBackup())
        keeper.raise(50)
        assertEquals(15, volume.level)
        keeper.restore()
        assertEquals(15, volume.level)
        assertEquals(8, keeper.targetLevel(50))
        assertEquals(1, keeper.targetLevel(0))
    }

    @Test fun `headphones and phone calls never get full volume`() {
        for (onSpeaker in listOf(true, false, null)) {
            val headphones = AlarmPolicy.decide(AudioScene(headphones = true, playingOnSpeaker = onSpeaker, inPhoneCall = false))
            assertFalse(headphones.raiseSystemVolume)
            if (onSpeaker != true) assertTrue(headphones.gain <= 0.25f)
        }
        val call = AlarmPolicy.decide(AudioScene(headphones = false, playingOnSpeaker = true, inPhoneCall = true))
        assertFalse(call.raiseSystemVolume)
        assertTrue(call.gain <= 0.25f)
        assertEquals(AudioDecision(1f, true), AlarmPolicy.decide(AudioScene(false, null, false)))
    }
}
