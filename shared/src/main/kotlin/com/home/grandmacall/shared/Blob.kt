package com.home.grandmacall.shared

import java.security.MessageDigest

/** Immutable byte string with constant-time equality. */
class Blob(source: ByteArray) {
    private val data = source.copyOf()
    val size: Int get() = data.size

    fun toByteArray(): ByteArray = data.copyOf()

    fun hex(): String {
        val out = StringBuilder(data.size * 2)
        for (b in data) {
            val v = b.toInt() and 0xff
            out.append(DIGITS[v ushr 4]).append(DIGITS[v and 15])
        }
        return out.toString()
    }

    override fun equals(other: Any?): Boolean = other is Blob && MessageDigest.isEqual(data, other.data)
    override fun hashCode(): Int = data.contentHashCode()

    /** Never prints contents: a Blob may hold key material. */
    override fun toString(): String = "Blob(${data.size})"

    companion object {
        private const val DIGITS = "0123456789abcdef"

        fun fromHex(text: String): Blob {
            require(text.length % 2 == 0) { "odd hex length" }
            val out = ByteArray(text.length / 2)
            for (i in out.indices) {
                val hi = Character.digit(text[i * 2], 16)
                val lo = Character.digit(text[i * 2 + 1], 16)
                require(hi >= 0 && lo >= 0) { "bad hex" }
                out[i] = ((hi shl 4) or lo).toByte()
            }
            return Blob(out)
        }
    }
}
