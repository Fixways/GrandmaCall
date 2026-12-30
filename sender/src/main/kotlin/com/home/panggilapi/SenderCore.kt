package com.home.panggilapi

import android.content.Context
import android.os.SystemClock
import com.home.grandmacall.android.LocalNetworkAccess
import com.home.grandmacall.android.NsdFinder
import com.home.grandmacall.android.SecureStorageException
import com.home.grandmacall.android.SecureStore
import com.home.grandmacall.android.WifiMonitor
import com.home.grandmacall.shared.Blob
import com.home.grandmacall.shared.CallEngine
import com.home.grandmacall.shared.CallUi
import com.home.grandmacall.shared.DeviceIdentity
import com.home.grandmacall.shared.Link
import com.home.grandmacall.shared.LinkProblem
import com.home.grandmacall.shared.MonotonicClock
import com.home.grandmacall.shared.PairedPeer
import com.home.grandmacall.shared.PairingClient
import com.home.grandmacall.shared.PairingPayload
import com.home.grandmacall.shared.UdpFinder
import com.home.grandmacall.shared.Wire
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class Pairing { LOADING, NONE, PAIRED, UNREADABLE }

/** Everything that must outlive screens. One instance per process. */
class SenderCore(context: Context) : Link {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val prefs = SecureStore.deviceContext(app).getSharedPreferences("sender", Context.MODE_PRIVATE)
    private val secure = SecureStore(app)
    private val finder = NsdFinder(app)
    private val feedback = Feedback(app)
    private val clock = MonotonicClock { SystemClock.elapsedRealtime() }
    val wifi = WifiMonitor(app)

    private val _pairing = MutableStateFlow(Pairing.LOADING)
    val pairing: StateFlow<Pairing> = _pairing.asStateFlow()

    private var identity: DeviceIdentity? = null
    private var readyEngine: CallEngine? = null

    @Volatile override var peer: PairedPeer? = null
        private set

    /** Loads identity and pairing once. Returns null while Android cannot unlock them. */
    @Synchronized
    fun prepare(): CallEngine? {
        readyEngine?.let { return it }
        return try {
            val own = secure.identity("Panggil Api")
            identity = own
            peer = secure.peer
            _pairing.value = if (peer == null) Pairing.NONE else Pairing.PAIRED
            CallEngine(scope, own, this, clock).also { engine ->
                readyEngine = engine
                scope.launch { feedback.follow(engine.state) }
            }
        } catch (e: SecureStorageException) {
            _pairing.value = Pairing.UNREADABLE
            null
        }
    }

    /** Tapping the icon calls at once. Otherwise the icon only opens the big button. */
    var instantCall: Boolean
        get() = prefs.getBoolean("instantCall", true)
        set(value) = prefs.edit().putBoolean("instantCall", value).apply()

    /** Starts a call. Returns false if one is already running. */
    fun call(test: Boolean = false): Boolean {
        val started = prepare()?.call(test) == true
        if (started) CallKeeper.start(app)
        return started
    }

    // ---- Link --------------------------------------------------------------------------------

    override val problem: LinkProblem
        get() = when {
            peer == null -> LinkProblem.NOT_PAIRED
            !LocalNetworkAccess.granted(app) -> LinkProblem.NO_PERMISSION
            wifi.state.value == null -> LinkProblem.NO_WIFI
            else -> LinkProblem.NONE
        }

    override var lastEndpoint: InetSocketAddress?
        get() {
            val address = prefs.getString("lastAddress", null)?.let(PairingPayload::parseAddress) ?: return null
            // An address from another network (a neighbour's Wi-Fi, say) is never tried.
            if (wifi.state.value?.subnet?.contains(address) != true) return null
            return InetSocketAddress(address, prefs.getInt("lastPort", Wire.PORT))
        }
        set(value) {
            val edit = prefs.edit()
            if (value == null) edit.remove("lastAddress").remove("lastPort")
            else edit.putString("lastAddress", value.address.hostAddress).putInt("lastPort", value.port)
            edit.apply()
        }

    override fun newSocket(): Socket = wifi.state.value?.newSocket() ?: throw IOException("Wi-Fi is not connected")

    override suspend fun discover(peer: PairedPeer, onFound: (InetSocketAddress) -> Unit) = coroutineScope {
        val home = wifi.state.value ?: return@coroutineScope
        val nearby: (InetSocketAddress) -> Unit = { if (home.subnet.contains(it.address)) onFound(it) }
        launch { finder.search(peer.shortId, nearby) }
        launch {
            try {
                UdpFinder.search(
                    openSocket = home::newDatagramSocket,
                    key = peer.discoveryKey,
                    broadcast = listOf(home.subnet.broadcast()),
                    sweep = home.subnet.hosts(),
                    onFound = nearby,
                )
            } catch (e: IOException) {
                // mDNS continues on its own.
            }
        }
        Unit
    }

    // ---- setup -------------------------------------------------------------------------------

    suspend fun pair(payload: PairingPayload): PairedPeer =
        pairAt(InetSocketAddress(payload.address, payload.port), payload.code, payload.fingerprint)

    /** Pairs with a typed code. Without an address, the receiver is looked up through mDNS. */
    suspend fun pair(code: String, address: InetAddress?): PairedPeer {
        val endpoint = address?.let { InetSocketAddress(it, Wire.PORT) } ?: findAnyReceiver()
            ?: throw IOException("Nenek was not found. Type the address shown on the other phone.")
        return pairAt(endpoint, code, pinned = null)
    }

    private suspend fun pairAt(endpoint: InetSocketAddress, code: String, pinned: Blob?): PairedPeer =
        withContext(Dispatchers.IO) {
            val home = wifi.state.value ?: throw IOException("This phone is not connected to Wi-Fi.")
            if (!home.subnet.contains(endpoint.address)) throw IOException("The two phones are not on the same home network.")
            prepare()
            val own = identity ?: throw IOException("Secure storage is not available. Restart the phone and try again.")
            val found = PairingClient.pair(home.newSocket(), endpoint, own, SecureStore.phoneName(), code, pinned)
            secure.peer = found
            peer = found
            lastEndpoint = endpoint
            _pairing.value = Pairing.PAIRED
            found
        }

    private suspend fun findAnyReceiver(): InetSocketAddress? = coroutineScope {
        val found = Channel<InetSocketAddress>(Channel.CONFLATED)
        val search = launch { finder.search(null) { found.trySend(it) } }
        withTimeoutOrNull(8_000) { found.receive() }.also { search.cancel() }
    }

    fun unpair() {
        secure.peer = null
        peer = null
        lastEndpoint = null
        _pairing.value = Pairing.NONE
    }

    /** Last resort when Android has lost the key that protects the pairing. */
    fun resetSecureStorage() {
        secure.reset()
        synchronized(this) {
            identity = null
            readyEngine = null
        }
        peer = null
        lastEndpoint = null
        prepare()
    }

    val engineState: StateFlow<CallUi>? get() = readyEngine?.state
}
