package com.home.grandmacall.shared

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec

/**
 * One phone's permanent identity: a P-256 key and a self-signed certificate.
 * There is no certificate authority. Each phone stores the other's certificate fingerprint
 * at pairing time and accepts nothing else.
 */
class DeviceIdentity private constructor(
    val privateKey: PrivateKey,
    val certificate: X509Certificate,
) {
    val fingerprint: Blob = fingerprintOf(certificate)

    /** Contains the private key. Callers must encrypt this before storing it. */
    fun serialize(): ByteArray {
        val bytes = ByteArrayOutputStream()
        val out = DataOutputStream(bytes)
        val key = privateKey.encoded
        val cert = certificate.encoded
        out.writeInt(key.size)
        out.write(key)
        out.writeInt(cert.size)
        out.write(cert)
        return bytes.toByteArray()
    }

    companion object {
        fun fingerprintOf(certificate: X509Certificate): Blob =
            Blob(MessageDigest.getInstance("SHA-256").digest(certificate.encoded))

        fun generate(commonName: String): DeviceIdentity {
            val generator = KeyPairGenerator.getInstance("EC")
            generator.initialize(ECGenParameterSpec("secp256r1"))
            val pair = generator.generateKeyPair()
            val der = selfSigned(commonName, pair.public.encoded, pair.private)
            return DeviceIdentity(pair.private, parse(der))
        }

        fun deserialize(data: ByteArray): DeviceIdentity {
            val input = DataInputStream(ByteArrayInputStream(data))
            val key = ByteArray(input.readInt().also { require(it in 1..4096) })
            input.readFully(key)
            val cert = ByteArray(input.readInt().also { require(it in 1..8192) })
            input.readFully(cert)
            val privateKey = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(key))
            return DeviceIdentity(privateKey, parse(cert))
        }

        private fun parse(der: ByteArray): X509Certificate =
            CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der)) as X509Certificate

        // Android has no public API that wraps an ordinary key in a certificate, so the container
        // is written here. The signature itself comes from the platform crypto provider.
        private fun selfSigned(commonName: String, subjectPublicKeyInfo: ByteArray, key: PrivateKey): ByteArray {
            val ecdsaSha256 = Der.sequence(Der.oid(1, 2, 840, 10045, 4, 3, 2))
            val name = Der.sequence(
                Der.set(Der.sequence(Der.oid(2, 5, 4, 3), Der.utf8(commonName))),
            )
            val serial = BigInteger(120, SecureRandom()).setBit(119)
            // Phones without internet can have a wrong clock, so validity is wide and never checked.
            val validity = Der.sequence(Der.utcTime("200101000000Z"), Der.generalizedTime("21200101000000Z"))
            val body = Der.sequence(
                Der.explicit(0, Der.integer(BigInteger.valueOf(2))),
                Der.integer(serial),
                ecdsaSha256,
                name,
                validity,
                name,
                subjectPublicKeyInfo,
            )
            val signer = Signature.getInstance("SHA256withECDSA")
            signer.initSign(key)
            signer.update(body)
            return Der.sequence(body, ecdsaSha256, Der.bitString(signer.sign()))
        }
    }
}

/** The few DER types a certificate needs. */
internal object Der {
    fun sequence(vararg parts: ByteArray) = tag(0x30, join(parts))
    fun set(vararg parts: ByteArray) = tag(0x31, join(parts))
    fun explicit(number: Int, part: ByteArray) = tag(0xA0 or number, part)
    fun integer(value: BigInteger) = tag(0x02, value.toByteArray())
    fun utf8(value: String) = tag(0x0C, value.toByteArray(Charsets.UTF_8))
    fun utcTime(value: String) = tag(0x17, value.toByteArray(Charsets.US_ASCII))
    fun generalizedTime(value: String) = tag(0x18, value.toByteArray(Charsets.US_ASCII))
    fun bitString(value: ByteArray) = tag(0x03, byteArrayOf(0) + value)

    fun oid(vararg arcs: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(arcs[0] * 40 + arcs[1])
        for (arc in arcs.drop(2)) {
            var shift = 28
            while (shift > 0 && (arc ushr shift) == 0) shift -= 7
            while (shift > 0) {
                out.write(((arc ushr shift) and 0x7f) or 0x80)
                shift -= 7
            }
            out.write(arc and 0x7f)
        }
        return tag(0x06, out.toByteArray())
    }

    private fun join(parts: Array<out ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        parts.forEach { out.write(it) }
        return out.toByteArray()
    }

    private fun tag(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(content.size + 6)
        out.write(tag)
        val n = content.size
        when {
            n < 0x80 -> out.write(n)
            n < 0x100 -> {
                out.write(0x81)
                out.write(n)
            }
            else -> {
                out.write(0x82)
                out.write(n ushr 8)
                out.write(n and 0xff)
            }
        }
        out.write(content)
        return out.toByteArray()
    }
}
