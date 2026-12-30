package com.home.grandmacall.shared

import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID

class PairingException(val reason: Reason) : IOException(reason.name) {
    enum class Reason { WRONG_CODE, WINDOW_CLOSED, NOT_GENUINE }
}

/** Sender side of pairing. Blocking; call from an IO thread. */
object PairingClient {
    /** [pinned] is known when the QR code was scanned and null when the code was typed. */
    fun pair(
        raw: Socket,
        endpoint: InetSocketAddress,
        identity: DeviceIdentity,
        name: String,
        code: String,
        pinned: Blob?,
    ): PairedPeer = ReceiverConnection.open(raw, endpoint, identity) { pinned == null || it == pinned }.use { link ->
        if (!link.hello.pairingOpen) throw PairingException(PairingException.Reason.WINDOW_CLOSED)
        val nonce = UUID.randomUUID()
        val proof = PairingProof(code, identity.fingerprint, link.peerFingerprint, nonce, link.hello.nonce)
        link.send(Message.PairRequest(nonce, name, proof.fromSender()))
        when (val answer = link.read(Wire.FIRST_REPLY_TIMEOUT_MS)) {
            is Message.PairAccept -> {
                if (answer.proof != proof.fromReceiver()) throw PairingException(PairingException.Reason.NOT_GENUINE)
                PairedPeer(answer.name, link.peerFingerprint, proof.discoveryKey(), System.currentTimeMillis())
            }
            is Message.PairReject -> throw PairingException(
                if (answer.reason == ReceiverServer.REJECT_WRONG_CODE) PairingException.Reason.WRONG_CODE
                else PairingException.Reason.WINDOW_CLOSED,
            )
            else -> throw ProtocolException("unexpected answer to a pairing request")
        }
    }
}
