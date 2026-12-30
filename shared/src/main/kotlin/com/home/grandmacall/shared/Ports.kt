package com.home.grandmacall.shared

import java.io.IOException
import java.net.BindException
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket

/**
 * Opens sockets on the agreed port. After a Wi-Fi drop the old socket can hold the port for a
 * moment, so a busy port is retried before giving up. Blocking; call from a background thread.
 */
object Ports {
    private const val TRIES = 15
    private const val PAUSE_MS = 100L

    /** Falls back to any free port. The sender then learns the number through discovery. */
    fun tcp(address: InetAddress, port: Int = Wire.PORT): ServerSocket = try {
        retry { bindTcp(address, port) }
    } catch (e: BindException) {
        bindTcp(address, 0)
    }

    /** Discovery needs the exact port, so this fails rather than choose another. */
    fun udp(port: Int = Wire.PORT, address: InetAddress? = null, prepare: (DatagramSocket) -> Unit = {}): DatagramSocket = retry {
        val socket = DatagramSocket(null)
        try {
            socket.reuseAddress = true
            socket.broadcast = true
            prepare(socket)
            socket.bind(if (address == null) InetSocketAddress(port) else InetSocketAddress(address, port))
            socket
        } catch (e: IOException) {
            socket.close()
            throw e
        }
    }

    private fun bindTcp(address: InetAddress, port: Int): ServerSocket {
        val socket = ServerSocket()
        try {
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(address, port), 16)
            return socket
        } catch (e: IOException) {
            socket.close()
            throw e
        }
    }

    private fun <T> retry(open: () -> T): T {
        repeat(TRIES - 1) {
            try {
                return open()
            } catch (e: BindException) {
                Thread.sleep(PAUSE_MS)
            }
        }
        return open()
    }
}
