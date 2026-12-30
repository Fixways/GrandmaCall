package com.home.grandmacall.shared

/** Constants both applications must agree on. Change VERSION if the message format changes. */
object Wire {
    const val VERSION = 1

    /** Same number for TCP (calls) and UDP (discovery). Below Android's ephemeral port range. */
    const val PORT = 28620
    const val SERVICE_TYPE = "_grandmacall._tcp."

    const val MAX_FRAME = 512
    const val MAX_NAME_BYTES = 96

    /** Sender keeps trying this long before it reports failure. */
    const val RETRY_WINDOW_MS = 30_000L

    /** Receiver refuses a call older than this, measured from Grandma's tap. */
    const val CALL_MAX_AGE_MS = 35_000L

    /** Receiver refuses a call that arrives this long after its own greeting (stalled TCP data). */
    const val HELLO_FRESH_MS = 10_000L

    const val CONNECT_TIMEOUT_MS = 3_000
    const val HANDSHAKE_TIMEOUT_MS = 6_000
    const val FIRST_REPLY_TIMEOUT_MS = 6_000
    const val PING_INTERVAL_MS = 4_000L
    const val SILENCE_TIMEOUT_MS = 13_000

    const val PAIRING_TTL_MS = 5 * 60_000L
    const val PAIRING_MAX_ATTEMPTS = 5
}

/** Milliseconds that keep counting while the phone sleeps. Android passes elapsedRealtime(). */
fun interface MonotonicClock {
    fun now(): Long
}
