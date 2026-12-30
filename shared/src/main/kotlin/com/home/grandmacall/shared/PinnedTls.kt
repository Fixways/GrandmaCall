package com.home.grandmacall.shared

import java.net.Socket
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509ExtendedTrustManager

/**
 * Mutually authenticated TLS 1.3 using the platform's own TLS library.
 * Trust is a single question: is the other side's certificate fingerprint one we accept?
 */
class PinnedTls(identity: DeviceIdentity, private val accept: (Blob) -> Boolean) {

    private val context: SSLContext = SSLContext.getInstance("TLS").apply {
        init(arrayOf(IdentityKeyManager(identity)), arrayOf(PinTrustManager(accept)), null)
    }

    fun client(raw: Socket): SSLSocket = wrap(raw).apply { useClientMode = true }

    fun server(raw: Socket): SSLSocket = wrap(raw).apply {
        useClientMode = false
        needClientAuth = true
    }

    private fun wrap(raw: Socket): SSLSocket {
        val host = raw.inetAddress.hostAddress
        val socket = context.socketFactory.createSocket(raw, host, raw.port, true) as SSLSocket
        socket.enabledProtocols = arrayOf("TLSv1.3")
        return socket
    }

    /**
     * Completes the handshake and returns the other side's fingerprint.
     * The check is repeated here because a resumed TLS session skips the trust manager,
     * and a phone that was unpaired a minute ago must not get back in that way.
     */
    fun handshake(socket: SSLSocket): Blob {
        socket.startHandshake()
        val certificate = socket.session.peerCertificates.firstOrNull() as? X509Certificate
            ?: throw CertificateException("no certificate")
        val fingerprint = DeviceIdentity.fingerprintOf(certificate)
        if (!accept(fingerprint)) throw CertificateException("not a paired device")
        return fingerprint
    }

    private class PinTrustManager(private val accept: (Blob) -> Boolean) : X509ExtendedTrustManager() {
        private fun check(chain: Array<out X509Certificate>?) {
            val certificate = chain?.firstOrNull() ?: throw CertificateException("no certificate")
            if (!accept(DeviceIdentity.fingerprintOf(certificate))) throw CertificateException("not a paired device")
        }

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = check(chain)
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = check(chain)
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = check(chain)
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = check(chain)
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = check(chain)
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = check(chain)
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private class IdentityKeyManager(private val identity: DeviceIdentity) : X509ExtendedKeyManager() {
        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) = arrayOf(ALIAS)
        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?) = arrayOf(ALIAS)
        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = ALIAS
        override fun chooseEngineClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?) = ALIAS
        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?) = aliasFor(keyType)
        override fun chooseEngineServerAlias(keyType: String?, issuers: Array<out Principal>?, engine: SSLEngine?) = aliasFor(keyType)
        override fun getCertificateChain(alias: String?): Array<X509Certificate> = arrayOf(identity.certificate)
        override fun getPrivateKey(alias: String?): PrivateKey = identity.privateKey

        private fun aliasFor(keyType: String?): String? =
            if (keyType == null || keyType.startsWith("EC")) ALIAS else null
    }

    private companion object {
        const val ALIAS = "device"
    }
}
