package com.home.grandmacall.shared

import java.io.Closeable
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.GeneralSecurityException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket

/** The other phone answered but does not recognise this one. */
class NotAuthorizedException(message: String) : IOException(message)

/** Sender's end of one authenticated connection. Blocking; call from an IO thread. */
class ReceiverConnection private constructor(
    private val socket: SSLSocket,
    val endpoint: InetSocketAddress,
    val peerFingerprint: Blob,
    val hello: Message.Hello,
) : Closeable {

    @Synchronized
    fun send(message: Message) = MessageCodec.write(socket.outputStream, message)

    fun read(timeoutMs: Int): Message {
        socket.soTimeout = timeoutMs
        return MessageCodec.read(socket.inputStream)
    }

    override fun close() = socket.closeQuietly()

    companion object {
        /**
         * Connects [raw], which must not be connected yet, and checks the certificate against [accept].
         * Closing [raw] from another thread aborts this at any stage.
         */
        fun open(
            raw: Socket,
            endpoint: InetSocketAddress,
            identity: DeviceIdentity,
            connectTimeoutMs: Int = Wire.CONNECT_TIMEOUT_MS,
            accept: (Blob) -> Boolean,
        ): ReceiverConnection {
            try {
                raw.connect(endpoint, connectTimeoutMs)
                raw.tcpNoDelay = true
                raw.soTimeout = Wire.HANDSHAKE_TIMEOUT_MS
                var genuine = false
                val tls = PinnedTls(identity) { fingerprint -> accept(fingerprint).also { genuine = it } }
                val socket = tls.client(raw)
                val fingerprint: Blob
                val first: Message
                try {
                    fingerprint = tls.handshake(socket)
                    first = MessageCodec.read(socket.inputStream)
                } catch (e: GeneralSecurityException) {
                    throw NotAuthorizedException("a different device answered")
                } catch (e: SocketTimeoutException) {
                    throw e
                } catch (e: ProtocolException) {
                    throw e
                } catch (e: IOException) {
                    // The receiver proved itself and then hung up: it does not accept this phone.
                    // Depending on timing that shows as a TLS alert, a reset or a plain close.
                    if (genuine) throw NotAuthorizedException("the receiver refused this phone")
                    if (e is SSLException) throw NotAuthorizedException("a different device answered")
                    throw e
                }
                val hello = first as? Message.Hello ?: throw ProtocolException("expected a greeting")
                return ReceiverConnection(socket, endpoint, fingerprint, hello)
            } catch (e: IOException) {
                raw.closeQuietly()
                throw e
            } catch (e: RuntimeException) {
                raw.closeQuietly()
                throw IOException("connection failed: ${e.message}", e)
            }
        }
    }
}
