package com.home.grandmacall.shared

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** The phone on the other end, as remembered after pairing. */
data class PairedPeer(val name: String, val fingerprint: Blob, val discoveryKey: Blob, val pairedAtWall: Long) {
    /** Public identifier used in mDNS records. Reveals nothing secret. */
    val shortId: String get() = fingerprint.hex().take(16)

    fun serialize(): ByteArray {
        val bytes = ByteArrayOutputStream()
        val out = DataOutputStream(bytes)
        out.writeUTF(name)
        out.write(fingerprint.toByteArray())
        out.write(discoveryKey.toByteArray())
        out.writeLong(pairedAtWall)
        return bytes.toByteArray()
    }

    companion object {
        fun deserialize(data: ByteArray): PairedPeer {
            val input = DataInputStream(ByteArrayInputStream(data))
            val name = input.readUTF()
            val fingerprint = ByteArray(32).also { input.readFully(it) }
            val key = ByteArray(32).also { input.readFully(it) }
            return PairedPeer(name, Blob(fingerprint), Blob(key), input.readLong())
        }
    }
}

/** 60 random bits as 12 letters and digits, with no characters that look alike. */
object PairingCode {
    private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
    const val LENGTH = 12

    fun generate(random: SecureRandom = SecureRandom()): String =
        String(CharArray(LENGTH) { ALPHABET[random.nextInt(32)] })

    /** Accepts lower case, spaces and dashes, and the usual misreadings. Returns null if unusable. */
    fun normalize(typed: String): String? {
        val text = typed.uppercase()
            .filter { it != ' ' && it != '-' }
            .map { if (it == 'O') '0' else if (it == 'I' || it == 'L') '1' else it }
            .joinToString("")
        return text.takeIf { it.length == LENGTH && it.all { c -> c in ALPHABET } }
    }

    fun display(code: String): String = code.chunked(4).joinToString("-")
}

/** The content of the pairing QR code. */
data class PairingPayload(val address: InetAddress, val port: Int, val fingerprint: Blob, val code: String) {
    fun toUri(): String =
        "grandmacall://pair?v=${Wire.VERSION}&a=${address.hostAddress}&p=$port&f=${fingerprint.hex()}&c=$code"

    companion object {
        private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")

        fun parseAddress(text: String): InetAddress? {
            val clean = text.trim()
            if (!IPV4.matches(clean)) return null
            val parts = clean.split('.').map { it.toInt() }
            if (parts.any { it > 255 }) return null
            return InetAddress.getByAddress(ByteArray(4) { parts[it].toByte() })
        }

        fun parse(text: String): PairingPayload? {
            val prefix = "grandmacall://pair?"
            if (text.length > 400 || !text.startsWith(prefix)) return null
            val fields = text.removePrefix(prefix).split('&').associate {
                it.substringBefore('=') to it.substringAfter('=', "")
            }
            if (fields["v"] != Wire.VERSION.toString()) return null
            val address = parseAddress(fields["a"].orEmpty()) ?: return null
            val port = fields["p"]?.toIntOrNull()?.takeIf { it in 1..65_535 } ?: return null
            val fingerprint = try {
                Blob.fromHex(fields["f"].orEmpty())
            } catch (e: IllegalArgumentException) {
                return null
            }
            if (fingerprint.size != 32) return null
            val code = PairingCode.normalize(fields["c"].orEmpty()) ?: return null
            return PairingPayload(address, port, fingerprint, code)
        }
    }
}

/**
 * Proves both phones know the code without sending it. The proof covers both certificates,
 * so a device sitting in the middle, which must present its own certificate, cannot reuse it.
 */
class PairingProof(
    code: String,
    private val senderFingerprint: Blob,
    private val receiverFingerprint: Blob,
    private val senderNonce: UUID,
    private val receiverNonce: UUID,
) {
    private val key = MessageDigest.getInstance("SHA-256").digest("grandmacall-pair:$code".toByteArray(Charsets.UTF_8))

    fun fromSender() = derive("sender")
    fun fromReceiver() = derive("receiver")
    fun discoveryKey() = derive("discovery")

    private fun derive(label: String): Blob = Blob(
        hmac(
            key,
            label.toByteArray(Charsets.UTF_8),
            senderFingerprint.toByteArray(),
            receiverFingerprint.toByteArray(),
            senderNonce.toBytes(),
            receiverNonce.toBytes(),
        ),
    )
}

/** One pairing window on the receiver. Ends on success, expiry, or too many wrong codes. */
class PairingSession(private val clock: MonotonicClock, val code: String = PairingCode.generate()) {
    private val expiresAt = clock.now() + Wire.PAIRING_TTL_MS
    private var attemptsLeft = Wire.PAIRING_MAX_ATTEMPTS
    private var used = false

    @get:Synchronized
    val open: Boolean get() = !used && attemptsLeft > 0 && clock.now() < expiresAt

    val remainingMs: Long get() = if (open) expiresAt - clock.now() else 0

    /** Checks a proof. Success closes the session so the code works exactly once. */
    @Synchronized
    fun redeem(proof: PairingProof, offered: Blob): Boolean {
        if (!open) return false
        if (proof.fromSender() == offered) {
            used = true
            return true
        }
        attemptsLeft--
        return false
    }

    @Synchronized
    fun cancel() {
        used = true
    }
}

internal fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(key, "HmacSHA256"))
    for (part in parts) {
        // Length prefix, so that moving bytes between fields changes the result.
        mac.update(byteArrayOf((part.size ushr 8).toByte(), part.size.toByte()))
        mac.update(part)
    }
    return mac.doFinal()
}

internal fun UUID.toBytes(): ByteArray =
    ByteBuffer.allocate(16).putLong(mostSignificantBits).putLong(leastSignificantBits).array()
