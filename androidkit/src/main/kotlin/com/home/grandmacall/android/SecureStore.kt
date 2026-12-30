package com.home.grandmacall.android

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.home.grandmacall.shared.DeviceIdentity
import com.home.grandmacall.shared.PairedPeer
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Stored secrets exist but cannot be read right now. Never treat this as "nothing stored". */
class SecureStorageException(cause: Throwable) : IOException("secure storage is not available", cause)

/**
 * Small secrets, encrypted with a key that never leaves the Android Keystore.
 * Uses device-protected storage so the receiver works after a reboot, before the first unlock.
 */
class SecureStore(context: Context) {
    private val prefs: SharedPreferences = deviceContext(context).getSharedPreferences("secure", Context.MODE_PRIVATE)

    fun identity(name: String): DeviceIdentity {
        read(IDENTITY)?.let { return DeviceIdentity.deserialize(it) }
        return DeviceIdentity.generate(name).also { write(IDENTITY, it.serialize()) }
    }

    var peer: PairedPeer?
        get() = read(PEER)?.let(PairedPeer::deserialize)
        set(value) = write(PEER, value?.serialize())

    /** Forgets this phone's identity and its partner. Both phones must be paired again. */
    fun reset() {
        prefs.edit().clear().commit()
        try {
            KeyStore.getInstance(PROVIDER).apply { load(null) }.deleteEntry(ALIAS)
        } catch (e: GeneralSecurityException) {
            // A new key replaces it on the next write.
        }
    }

    @Synchronized
    private fun write(name: String, value: ByteArray?) {
        if (value == null) {
            prefs.edit().remove(name).commit()
            return
        }
        val sealed = withKeystore {
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.ENCRYPT_MODE, key())
            cipher.updateAAD(name.toByteArray(Charsets.UTF_8))
            cipher.iv + cipher.doFinal(value)
        }
        prefs.edit().putString(name, Base64.encodeToString(sealed, Base64.NO_WRAP)).commit()
    }

    @Synchronized
    private fun read(name: String): ByteArray? {
        val text = prefs.getString(name, null) ?: return null
        val sealed = Base64.decode(text, Base64.NO_WRAP)
        return withKeystore {
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 0, IV_BYTES))
            cipher.updateAAD(name.toByteArray(Charsets.UTF_8))
            cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
        }
    }

    // The Keystore service can fail briefly, mostly just after boot. Retry before giving up.
    private fun <T> withKeystore(action: () -> T): T {
        var last: Exception? = null
        for (wait in longArrayOf(0, 80, 250, 600)) {
            if (wait > 0) Thread.sleep(wait)
            try {
                return action()
            } catch (e: AEADBadTagException) {
                throw SecureStorageException(e)
            } catch (e: GeneralSecurityException) {
                last = e
            } catch (e: IllegalStateException) {
                last = e
            }
        }
        throw SecureStorageException(last!!)
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    companion object {
        private const val PROVIDER = "AndroidKeyStore"
        private const val ALIAS = "grandmacall.master"
        private const val TRANSFORM = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12
        private const val IDENTITY = "identity"
        private const val PEER = "peer"

        fun deviceContext(context: Context): Context = context.applicationContext.createDeviceProtectedStorageContext()

        /** A name the other phone can show. */
        fun phoneName(): String = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"
    }
}
