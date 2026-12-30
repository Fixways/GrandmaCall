package com.home.grandmacall.shared

import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class LinkProblem { NONE, NO_WIFI, NO_PERMISSION, NOT_PAIRED }

/** Everything the engine needs from the phone's Wi-Fi. */
interface Link {
    val problem: LinkProblem
    val peer: PairedPeer?

    /** Last address where the paired receiver proved its identity. */
    var lastEndpoint: InetSocketAddress?

    /** A new, unconnected socket that can only use the home Wi-Fi. */
    fun newSocket(): Socket

    /** Reports possible addresses until cancelled. */
    suspend fun discover(peer: PairedPeer, onFound: (InetSocketAddress) -> Unit)
}

enum class Progress { SEARCHING, RETRYING, NO_WIFI, NO_PERMISSION }

enum class FailReason { UNREACHABLE, NO_WIFI, NO_PERMISSION, NOT_PAIRED, REFUSED, ALARM_FAILED, CONNECTION_LOST }

sealed interface CallUi {
    data object Idle : CallUi
    data class Calling(val progress: Progress) : CallUi

    /** The receiver confirmed that its alarm is running. */
    data class Delivered(val latencyMs: Long, val reconnecting: Boolean = false) : CallUi
    data class Acknowledged(val afterMs: Long) : CallUi
    data class Failed(val reason: FailReason) : CallUi
}

/**
 * Runs one call from tap to response. Lives outside any screen, so rotation, recreation or
 * leaving the app can never repeat or cancel a call by accident.
 */
class CallEngine(
    private val scope: CoroutineScope,
    private val identity: DeviceIdentity,
    private val link: Link,
    private val clock: MonotonicClock,
    private val timing: Timing = Timing(),
) {
    data class Timing(
        val retryWindowMs: Long = Wire.RETRY_WINDOW_MS,
        val reconnectWindowMs: Long = 60_000,
        val showAcknowledgedMs: Long = 5_000,
        val restMs: Long = 800,
        val discoveryHeadStartMs: Long = 500,
    )

    private val _state = MutableStateFlow<CallUi>(CallUi.Idle)
    val state: StateFlow<CallUi> = _state.asStateFlow()

    @Volatile var lastLatencyMs: Long? = null
        private set

    private var job: Job? = null
    private var restUntil = Long.MIN_VALUE

    /** Starts a call unless one is running or has only just finished. Returns whether it started. */
    @Synchronized
    fun call(test: Boolean = false): Boolean {
        if (job?.isActive == true || clock.now() < restUntil) return false
        _state.value = CallUi.Calling(Progress.SEARCHING)
        job = scope.launch {
            try {
                run(UUID.randomUUID(), test)
            } finally {
                restUntil = clock.now() + timing.restMs
                if (_state.value !is CallUi.Failed) _state.value = CallUi.Idle
            }
        }
        return true
    }

    /** Clears a failure from the screen. Never interrupts a running call. */
    @Synchronized
    fun dismissFailure() {
        if (job?.isActive != true) _state.value = CallUi.Idle
    }

    private class CallFailure(val reason: FailReason) : Exception(reason.name)

    private suspend fun run(callId: UUID, test: Boolean) {
        val tappedAt = clock.now()
        var deadline = tappedAt + timing.retryWindowMs
        var deliveredLatency: Long? = null
        var attempt = 0
        var refused = false
        var alarmFailed = false

        while (true) {
            val remaining = deadline - clock.now()
            if (remaining <= 0) {
                _state.value = CallUi.Failed(finalReason(deliveredLatency != null, refused, alarmFailed))
                return
            }
            attempt++
            try {
                val connection = dial(
                    remainingMs = remaining,
                    onProgress = { progress ->
                        // Android needs a moment to report Wi-Fi after a cold start. Do not alarm Grandma about it.
                        val settling = progress == Progress.NO_WIFI && clock.now() - tappedAt < 1_000
                        if (deliveredLatency == null && !settling) {
                            val first = attempt == 1 && progress == Progress.SEARCHING
                            _state.value = CallUi.Calling(if (first || progress != Progress.SEARCHING) progress else Progress.RETRYING)
                        }
                    },
                    onRefused = { refused = it },
                ) ?: continue
                refused = false
                connection.use {
                    converse(it, callId, test, tappedAt, attempt, deliveredLatency) { latency ->
                        if (deliveredLatency == null) lastLatencyMs = latency
                        deliveredLatency = deliveredLatency ?: latency
                        _state.value = CallUi.Delivered(deliveredLatency ?: latency)
                    }
                }
                _state.value = CallUi.Acknowledged(clock.now() - tappedAt)
                delay(timing.showAcknowledgedMs)
                return
            } catch (e: CallFailure) {
                if (e.reason == FailReason.ALARM_FAILED) {
                    alarmFailed = true
                } else {
                    _state.value = CallUi.Failed(e.reason)
                    return
                }
            } catch (e: IOException) {
                // Connection dropped. Fall through and try again.
            }
            deliveredLatency?.let {
                // Already ringing: the 30-second limit is over, now only the response is missing.
                deadline = clock.now() + timing.reconnectWindowMs
                _state.value = CallUi.Delivered(it, reconnecting = true)
            } ?: run { _state.value = CallUi.Calling(Progress.RETRYING) }
            delay(backoff(attempt))
        }
    }

    private fun finalReason(delivered: Boolean, refused: Boolean, alarmFailed: Boolean) = when {
        delivered -> FailReason.CONNECTION_LOST
        alarmFailed -> FailReason.ALARM_FAILED
        link.problem == LinkProblem.NO_WIFI -> FailReason.NO_WIFI
        link.problem == LinkProblem.NO_PERMISSION -> FailReason.NO_PERMISSION
        link.problem == LinkProblem.NOT_PAIRED -> FailReason.NOT_PAIRED
        refused -> FailReason.REFUSED
        else -> FailReason.UNREACHABLE
    }

    private fun backoff(attempt: Int): Long = minOf(2_000L, 250L shl minOf(attempt - 1, 3))

    /** Returns a verified connection, or null if this round failed. Tries every known route at once. */
    private suspend fun dial(
        remainingMs: Long,
        onProgress: (Progress) -> Unit = {},
        onRefused: (Boolean) -> Unit = {},
    ): ReceiverConnection? {
        when (link.problem) {
            LinkProblem.NOT_PAIRED -> throw CallFailure(FailReason.NOT_PAIRED)
            LinkProblem.NO_PERMISSION -> throw CallFailure(FailReason.NO_PERMISSION)
            LinkProblem.NO_WIFI -> {
                onProgress(Progress.NO_WIFI)
                delay(minOf(100, remainingMs))
                return null
            }
            LinkProblem.NONE -> Unit
        }
        val peer = link.peer ?: throw CallFailure(FailReason.NOT_PAIRED)
        onProgress(Progress.SEARCHING)
        val sockets = Collections.synchronizedSet(HashSet<Socket>())
        val winner = CompletableDeferred<ReceiverConnection>()
        var connection: ReceiverConnection? = null
        try {
            coroutineScope {
                val candidates = Channel<InetSocketAddress>(Channel.UNLIMITED)
                val dialling = AddressBook()
                val known = link.lastEndpoint
                known?.let { candidates.trySend(it) }
                launch {
                    delay(SLOW_NOTICE_MS)
                    onProgress(Progress.RETRYING)
                }
                launch {
                    if (known != null) delay(timing.discoveryHeadStartMs)
                    try {
                        link.discover(peer) { candidates.trySend(it) }
                    } catch (e: IOException) {
                        // The remembered address may still work.
                    }
                }
                launch {
                    for (address in candidates) {
                        if (!dialling.claim(address)) continue
                        launch(Dispatchers.IO) {
                            try {
                                val raw = link.newSocket()
                                sockets.add(raw)
                                if (winner.isCompleted) raw.close()
                                val opened = ReceiverConnection.open(raw, address, identity) { it == peer.fingerprint }
                                if (!opened.hello.paired) {
                                    opened.close()
                                    throw NotAuthorizedException("the receiver no longer knows this phone")
                                }
                                if (winner.complete(opened)) link.lastEndpoint = address else opened.close()
                            } catch (e: NotAuthorizedException) {
                                onRefused(true)
                            } catch (e: IOException) {
                                // Try this address again below. The latest result is the one reported.
                                onRefused(false)
                            }
                            if (!winner.isCompleted) {
                                delay(300)
                                dialling.release(address)
                                candidates.trySend(address)
                            }
                        }
                    }
                }
                connection = withTimeoutOrNull(remainingMs) { winner.await() }
                coroutineContext.cancelChildren()
                closeLosers(sockets, winner, connection)
            }
        } catch (e: CancellationException) {
            closeLosers(sockets, winner, null)
            throw e
        }
        return connection
    }

    // Closing the sockets is what unblocks threads that are waiting inside connect().
    private fun closeLosers(sockets: Set<Socket>, winner: CompletableDeferred<ReceiverConnection>, keep: ReceiverConnection?) {
        if (keep == null) {
            winner.cancel()
            synchronized(sockets) { sockets.toList() }.forEach { it.closeQuietly() }
        } else {
            synchronized(sockets) { sockets.toList() }
                .filter { it.isClosed || it.remoteSocketAddress != keep.endpoint }
                .forEach { it.closeQuietly() }
        }
    }

    /** Returns when a person acknowledged the call. Every other ending is an exception. */
    private suspend fun converse(
        connection: ReceiverConnection,
        callId: UUID,
        test: Boolean,
        tappedAt: Long,
        attempt: Int,
        alreadyDelivered: Long?,
        onDelivered: (Long) -> Unit,
    ) = coroutineScope {
        val reader = launch(Dispatchers.IO) {
            var delivered = alreadyDelivered != null
            connection.send(
                if (delivered) Message.Query(callId)
                else Message.Call(callId, connection.hello.nonce, (clock.now() - tappedAt).toInt(), attempt, test),
            )
            var pinger: Job? = null
            try {
                while (true) {
                    val timeout = if (pinger == null) Wire.FIRST_REPLY_TIMEOUT_MS else Wire.SILENCE_TIMEOUT_MS
                    val message = try {
                        connection.read(timeout)
                    } catch (e: SocketTimeoutException) {
                        throw IOException("the receiver went quiet", e)
                    }
                    if (message !is Message.CallState || message.callId != callId) continue
                    when (message.state) {
                        RingState.RINGING -> {
                            delivered = true
                            onDelivered(clock.now() - tappedAt)
                            if (pinger == null) pinger = this@coroutineScope.launch(Dispatchers.IO) { keepAlive(connection) }
                        }
                        RingState.ACKNOWLEDGED -> return@launch
                        RingState.EXPIRED -> throw CallFailure(FailReason.UNREACHABLE)
                        RingState.ALARM_FAILED -> throw CallFailure(FailReason.ALARM_FAILED)
                        RingState.UNKNOWN -> throw CallFailure(FailReason.CONNECTION_LOST)
                    }
                }
            } finally {
                pinger?.cancel()
            }
        }
        try {
            reader.join()
        } catch (e: CancellationException) {
            connection.close()
            throw e
        }
    }

    private suspend fun keepAlive(connection: ReceiverConnection) {
        var sequence = 0
        while (true) {
            delay(Wire.PING_INTERVAL_MS)
            try {
                connection.send(Message.Ping(sequence++))
            } catch (e: IOException) {
                connection.close()
                return
            }
        }
    }

    /** One round trip without starting an alarm. Returns milliseconds, or null if unreachable. */
    suspend fun probe(timeoutMs: Long = 10_000): Long? = withContext(Dispatchers.IO) {
        val start = clock.now()
        val connection = try {
            dial(timeoutMs)
        } catch (e: CallFailure) {
            null
        } ?: return@withContext null
        connection.use {
            it.send(Message.Ping(1))
            try {
                if (it.read(Wire.FIRST_REPLY_TIMEOUT_MS) is Message.Pong) clock.now() - start else null
            } catch (e: IOException) {
                null
            }
        }
    }

    private companion object {
        const val SLOW_NOTICE_MS = 3_000L
    }
}
