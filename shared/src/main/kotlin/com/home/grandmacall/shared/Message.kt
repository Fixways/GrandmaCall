package com.home.grandmacall.shared

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.UUID

class ProtocolException(message: String) : IOException(message)

/** What the receiver knows about one call. */
enum class RingState(val code: Int) {
    /** The alarm is running on the receiver right now. */
    RINGING(1),

    /** A person touched the receiver's screen. */
    ACKNOWLEDGED(2),

    /** The receiver has no record of this call. */
    UNKNOWN(3),

    /** The call was too old, so no alarm was started. */
    EXPIRED(4),

    /** The receiver got the call but could not start any alert. */
    ALARM_FAILED(5);

    companion object {
        fun of(code: Int) = entries.firstOrNull { it.code == code }
            ?: throw ProtocolException("unknown ring state $code")
    }
}

sealed interface Message {
    /** Receiver speaks first. The sender must echo [nonce], which proves the call is live. */
    data class Hello(val nonce: UUID, val paired: Boolean, val pairingOpen: Boolean) : Message
    data class Call(val callId: UUID, val nonce: UUID, val ageMs: Int, val attempt: Int, val test: Boolean) : Message
    data class Query(val callId: UUID) : Message
    data class CallState(val callId: UUID, val state: RingState) : Message
    data class Ping(val sequence: Int) : Message
    data class Pong(val sequence: Int) : Message
    data class PairRequest(val nonce: UUID, val name: String, val proof: Blob) : Message
    data class PairAccept(val name: String, val proof: Blob) : Message
    data class PairReject(val reason: Int) : Message
}

/**
 * Length-prefixed binary frames: u16 length, u8 version, u8 type, body.
 * Decoding is strict: unknown versions, types, flags, sizes and trailing bytes are all errors.
 */
object MessageCodec {
    private const val HELLO = 1
    private const val CALL = 2
    private const val QUERY = 3
    private const val CALL_STATE = 4
    private const val PING = 5
    private const val PONG = 6
    private const val PAIR_REQUEST = 7
    private const val PAIR_ACCEPT = 8
    private const val PAIR_REJECT = 9
    private const val PROOF_BYTES = 32

    fun write(output: OutputStream, message: Message) {
        val body = encode(message)
        val frame = ByteArray(body.size + 2)
        frame[0] = (body.size ushr 8).toByte()
        frame[1] = body.size.toByte()
        body.copyInto(frame, 2)
        output.write(frame)
        output.flush()
    }

    fun read(input: InputStream): Message {
        val hi = input.read()
        val lo = if (hi < 0) -1 else input.read()
        if (hi < 0 || lo < 0) throw EOFException("connection closed")
        val length = (hi shl 8) or lo
        if (length !in 2..Wire.MAX_FRAME) throw ProtocolException("bad frame length $length")
        val body = ByteArray(length)
        var done = 0
        while (done < length) {
            val n = input.read(body, done, length - done)
            if (n < 0) throw EOFException("connection closed inside a frame")
            done += n
        }
        return decode(body)
    }

    fun encode(message: Message): ByteArray {
        val bytes = ByteArrayOutputStream(80)
        val out = DataOutputStream(bytes)
        out.writeByte(Wire.VERSION)
        when (message) {
            is Message.Hello -> {
                out.writeByte(HELLO)
                out.uuid(message.nonce)
                out.flag(message.paired)
                out.flag(message.pairingOpen)
            }
            is Message.Call -> {
                out.writeByte(CALL)
                out.uuid(message.callId)
                out.uuid(message.nonce)
                out.writeInt(message.ageMs)
                out.writeShort(message.attempt.coerceIn(0, 65_535))
                out.flag(message.test)
            }
            is Message.Query -> {
                out.writeByte(QUERY)
                out.uuid(message.callId)
            }
            is Message.CallState -> {
                out.writeByte(CALL_STATE)
                out.uuid(message.callId)
                out.writeByte(message.state.code)
            }
            is Message.Ping -> {
                out.writeByte(PING)
                out.writeInt(message.sequence)
            }
            is Message.Pong -> {
                out.writeByte(PONG)
                out.writeInt(message.sequence)
            }
            is Message.PairRequest -> {
                out.writeByte(PAIR_REQUEST)
                out.uuid(message.nonce)
                out.name(message.name)
                out.proof(message.proof)
            }
            is Message.PairAccept -> {
                out.writeByte(PAIR_ACCEPT)
                out.name(message.name)
                out.proof(message.proof)
            }
            is Message.PairReject -> {
                out.writeByte(PAIR_REJECT)
                out.writeByte(message.reason)
            }
        }
        return bytes.toByteArray()
    }

    fun decode(body: ByteArray): Message {
        val source = ByteArrayInputStream(body)
        val input = DataInputStream(source)
        try {
            val version = input.readUnsignedByte()
            if (version != Wire.VERSION) throw ProtocolException("unsupported version $version")
            val message = when (val type = input.readUnsignedByte()) {
                HELLO -> Message.Hello(input.uuid(), input.flag(), input.flag())
                CALL -> Message.Call(
                    callId = input.uuid(),
                    nonce = input.uuid(),
                    ageMs = input.readInt(),
                    attempt = input.readUnsignedShort(),
                    test = input.flag(),
                )
                QUERY -> Message.Query(input.uuid())
                CALL_STATE -> Message.CallState(input.uuid(), RingState.of(input.readUnsignedByte()))
                PING -> Message.Ping(input.readInt())
                PONG -> Message.Pong(input.readInt())
                PAIR_REQUEST -> Message.PairRequest(input.uuid(), input.name(), input.proof())
                PAIR_ACCEPT -> Message.PairAccept(input.name(), input.proof())
                PAIR_REJECT -> Message.PairReject(input.readUnsignedByte())
                else -> throw ProtocolException("unknown message type $type")
            }
            if (source.available() != 0) throw ProtocolException("trailing bytes")
            return message
        } catch (e: EOFException) {
            throw ProtocolException("truncated message")
        }
    }

    private fun DataOutputStream.uuid(value: UUID) {
        writeLong(value.mostSignificantBits)
        writeLong(value.leastSignificantBits)
    }

    private fun DataOutputStream.flag(value: Boolean) = writeByte(if (value) 1 else 0)

    private fun DataOutputStream.name(value: String) {
        val bytes = cleanName(value).toByteArray(Charsets.UTF_8)
        writeByte(bytes.size)
        write(bytes)
    }

    private fun DataOutputStream.proof(value: Blob) {
        require(value.size == PROOF_BYTES) { "proof must be $PROOF_BYTES bytes" }
        write(value.toByteArray())
    }

    private fun DataInputStream.uuid() = UUID(readLong(), readLong())

    private fun DataInputStream.flag(): Boolean = when (val b = readUnsignedByte()) {
        0 -> false
        1 -> true
        else -> throw ProtocolException("bad flag $b")
    }

    private fun DataInputStream.name(): String {
        val length = readUnsignedByte()
        if (length > Wire.MAX_NAME_BYTES) throw ProtocolException("name too long")
        val bytes = ByteArray(length)
        readFully(bytes)
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val text = try {
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: CharacterCodingException) {
            throw ProtocolException("name is not UTF-8")
        }
        return cleanName(text)
    }

    private fun DataInputStream.proof(): Blob {
        val bytes = ByteArray(PROOF_BYTES)
        readFully(bytes)
        return Blob(bytes)
    }

    /** Removes control characters and trims to a whole number of UTF-8 characters. */
    fun cleanName(value: String): String {
        var text = value.filter { !it.isISOControl() }.trim()
        while (text.toByteArray(Charsets.UTF_8).size > Wire.MAX_NAME_BYTES) {
            val cut = if (text.length >= 2 && Character.isSurrogatePair(text[text.length - 2], text[text.length - 1])) 2 else 1
            text = text.dropLast(cut)
        }
        return text
    }
}
