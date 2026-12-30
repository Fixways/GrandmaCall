package com.home.nenek.ui

import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.media.AudioManager
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.home.grandmacall.android.LocalNetworkAccess
import com.home.grandmacall.shared.PairingCode
import com.home.grandmacall.shared.PairingPayload
import com.home.grandmacall.shared.Wire
import com.home.nenek.CallRecord
import com.home.nenek.CallStatus
import com.home.nenek.Core
import com.home.nenek.ListenerState
import com.home.nenek.PeerState
import com.home.nenek.alarm.AudioOutputs
import com.home.nenek.service.ListenerService
import com.home.nenek.service.Watchdog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

// ---- Setup ---------------------------------------------------------------------------------------

@Composable
fun SetupScreen(core: Core, visits: Int, onFix: (Fix) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val settings by core.settings.state.collectAsState()
    val checks = remember(visits, settings) { Checks.all(context, settings) }
    Page("Setup", onBack) {
        val open = checks.count { it.level != Level.OK }
        Note(if (open == 0) "Everything is ready." else "Work through the red and yellow items from top to bottom.")
        checks.forEach { check ->
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Surface).padding(18.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Dot(check.level)
                    Spacer(Modifier.width(12.dp))
                    Text(check.title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(4.dp))
                Text(check.status, color = check.level.color, fontSize = 15.sp)
                if (check.level != Level.OK) {
                    Spacer(Modifier.height(6.dp))
                    Note(check.why)
                    check.fix?.let {
                        Spacer(Modifier.height(12.dp))
                        BigButton(check.button) { onFix(it) }
                    }
                    check.secondFix?.let {
                        Spacer(Modifier.height(8.dp))
                        BigButton(check.secondButton, filled = false) { onFix(it) }
                    }
                }
            }
        }
    }
}

// ---- Pairing -------------------------------------------------------------------------------------

@Composable
fun PairScreen(core: Core, onBack: () -> Unit) {
    val status by core.listener.collectAsState()
    val wifi by core.wifi.state.collectAsState()
    val session by core.pairing.collectAsState()
    val peer by core.peer.collectAsState()
    var remaining by remember { mutableLongStateOf(0L) }
    val peerAtStart = remember { core.pairedPeer }
    var restarted by remember { mutableStateOf(0) }
    val listening = status.state == ListenerState.LISTENING

    LaunchedEffect(listening, restarted) { if (listening) core.openPairing() }
    DisposableEffect(Unit) { onDispose { core.closePairing() } }
    LaunchedEffect(session) {
        while (true) {
            remaining = session?.remainingMs ?: 0
            delay(500)
        }
    }

    Page("Pair device", onBack) {
        val known = (peer as? PeerState.Known)?.peer
        if (known != null && known != peerAtStart) {
            Text("Paired with ${known.name}", color = Neon, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Note("Now press Test call on Grandma's phone. This phone will ring at full alarm volume.")
            BigButton("Done", onClick = onBack)
            return@Page
        }
        if (!listening || wifi == null) {
            Note(ListenerService.describe(status), Failure)
            Note("Pairing needs this phone to be connected to your home Wi-Fi and listening.")
            return@Page
        }
        val live = session
        if (live == null || remaining <= 0) {
            Note("The pairing code has ended.")
            BigButton("New code") { restarted++ }
            return@Page
        }
        Note("On Grandma's phone open Panggil Api, choose Scan QR code and point the camera here.")
        val payload = remember(live, wifi, status.port) {
            PairingPayload(wifi!!.subnet.address, status.port, core.identity().fingerprint, live.code)
        }
        QrCode(payload.toUri())
        Text("Ends in ${remaining / 60_000}:${"%02d".format(remaining / 1000 % 60)}", color = Warning, fontSize = 17.sp)
        Panel {
            StatusRow("Camera not working?", "Type these instead", Level.INFO)
            StatusRow("Code", PairingCode.display(live.code), Level.OK)
            StatusRow("Address", wifi!!.ip, Level.INFO)
        }
    }
}

/** Black on white with a white margin, because that is what cameras read best. */
@Composable
private fun QrCode(text: String) {
    val matrix: BitMatrix = remember(text) {
        QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 3))
    }
    Canvas(
        Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(RoundedCornerShape(20.dp))
            .background(Color.White)
            .semantics { contentDescription = "Pairing QR code" },
    ) {
        val cell = size.width / matrix.width
        for (y in 0 until matrix.height) {
            for (x in 0 until matrix.width) {
                // A hair of overlap hides the gaps that rounding would leave between squares.
                if (matrix.get(x, y)) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.6f, cell + 0.6f))
            }
        }
    }
}

// ---- History -------------------------------------------------------------------------------------

@Composable
fun HistoryScreen(core: Core, onBack: () -> Unit) {
    val version by core.history.version.collectAsState()
    val calls by produceState<List<CallRecord>>(emptyList(), version) {
        value = withContext(Dispatchers.IO) { core.history.latest() }
    }
    var confirming by remember { mutableStateOf(false) }
    Page("Call history", onBack) {
        if (calls.isEmpty()) Note("No calls yet.") else BigButton("Clear history", filled = false) { confirming = true }
        calls.forEach { call ->
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Surface).padding(18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Dot(levelOf(call.status))
                    Spacer(Modifier.width(12.dp))
                    Text(formatTime(call.receivedAt) + if (call.test) "  (test)" else "", color = Color.White, fontSize = 18.sp)
                }
                Spacer(Modifier.height(6.dp))
                Text(call.status.label, color = levelOf(call.status).color, fontSize = 15.sp)
                call.alarmStartedAt?.let { Note("Alarm started ${it - call.receivedAt} ms after the call arrived") }
                call.acknowledgedAt?.let { Note("Answered ${formatTime(it)}") }
                call.responseMs?.let { Note("Response time ${duration(it)}") }
                if (call.duplicates > 0) Note("Repeated ${call.duplicates} times while ringing")
            }
        }
    }
    if (confirming) {
        Confirm("Clear the history?", "This cannot be undone.", "Clear", { confirming = false }) { core.history.clear() }
    }
}

private fun levelOf(status: CallStatus) = when (status) {
    CallStatus.ANSWERED -> Level.OK
    CallStatus.RINGING, CallStatus.RECEIVED, CallStatus.EXPIRED -> Level.WARN
    CallStatus.ALARM_FAILED, CallStatus.MISSED -> Level.FAIL
}

private fun duration(ms: Long): String = if (ms < 60_000) "${ms / 1000}.${ms % 1000 / 100} s" else "${ms / 60_000} min ${ms / 1000 % 60} s"

// ---- Diagnostics ---------------------------------------------------------------------------------

@Composable
fun DiagnosticsScreen(core: Core, onBack: () -> Unit) {
    val context = LocalContext.current
    val status by core.listener.collectAsState()
    var refresh by remember { mutableStateOf(0) }
    val report by produceState("", status, refresh) {
        value = withContext(Dispatchers.IO) { diagnostics(context, core) }
    }
    Page("Diagnostics", onBack) {
        BigButton("Refresh", filled = false) { refresh++ }
        BigButton("Copy", filled = false) {
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Nenek diagnostics", report))
        }
        SelectionContainer {
            Text(report, color = Color.White, fontSize = 13.sp, lineHeight = 19.sp, fontFamily = FontFamily.Monospace)
        }
    }
}

private fun diagnostics(context: Context, core: Core): String = buildString {
    val status = core.listener.value
    val audio = context.getSystemService(AudioManager::class.java)
    val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
    appendLine("App            $version, protocol ${Wire.VERSION}")
    appendLine("Phone          ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
    appendLine("Listener       ${status.state} port ${status.port} ${status.detail}")
    appendLine("Wi-Fi address  ${core.wifi.state.value?.let { "${it.ip}/${it.subnet.prefix}" } ?: "none"}")
    appendLine("Local network  ${if (LocalNetworkAccess.granted(context)) "allowed" else "BLOCKED"}")
    appendLine("Exact alarms   ${if (Watchdog.exactAllowed(context)) "allowed" else "BLOCKED"}")
    appendLine("Standby bucket ${Checks.bucket(context)} (5 or 10 is best, 45 is restricted)")
    appendLine("Alarm volume   ${audio.getStreamVolume(AudioManager.STREAM_ALARM)} of ${audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)}")
    appendLine("Other outputs  ${AudioOutputs.externalNames(audio).joinToString().ifEmpty { "none" }}")
    if (Build.VERSION.SDK_INT >= 30) {
        val exits = context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(context.packageName, 0, 3)
        exits.forEach { appendLine("Earlier stop   ${formatTime(it.timestamp)} reason ${it.reason} ${it.description.orEmpty()}") }
    }
    appendLine()
    core.log.latest(80).forEach(::appendLine)
}
