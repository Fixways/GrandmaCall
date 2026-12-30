package com.home.nenek

import com.home.grandmacall.shared.Message
import com.home.grandmacall.shared.ReceiverConnection
import com.home.grandmacall.shared.Wire
import java.io.IOException
import java.net.InetSocketAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Connects to this phone's own listener over its real Wi-Fi address, encryption included. */
object SelfTest {
    data class Result(val ok: Boolean, val text: String)

    suspend fun run(core: Core): Result = withContext(Dispatchers.IO) {
        val wifi = core.wifi.state.value ?: return@withContext Result(false, "Wi-Fi is not connected.")
        val status = core.listener.value
        if (status.state != ListenerState.LISTENING) return@withContext Result(false, "The listener is not running.")
        val start = core.clock.now()
        try {
            val identity = core.identity()
            val address = InetSocketAddress(wifi.subnet.address, status.port)
            ReceiverConnection.open(wifi.newSocket(), address, identity) { it == identity.fingerprint }.use {
                it.send(Message.Ping(1))
                if (it.read(Wire.FIRST_REPLY_TIMEOUT_MS) !is Message.Pong) throw IOException("unexpected answer")
            }
            Result(true, "This phone's listener answered in ${core.clock.now() - start} ms.")
        } catch (e: IOException) {
            Result(false, "The listener did not answer: ${e.message}")
        }
    }
}
