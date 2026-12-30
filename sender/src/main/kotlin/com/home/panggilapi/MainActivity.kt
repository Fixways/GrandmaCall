package com.home.panggilapi

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import com.home.grandmacall.android.BigTextBlock
import com.home.grandmacall.android.goFullscreen
import com.home.grandmacall.shared.CallUi
import com.home.grandmacall.shared.FailReason
import com.home.grandmacall.shared.Progress
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Grandma's only screen. */
class MainActivity : ComponentActivity() {
    private var leftAt = 0L
    private var shown: StateFlow<CallUi>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        goFullscreen(hideNavigation = true)
        core.prepare()
        when (core.pairing.value) {
            Pairing.PAIRED -> {
                // savedInstanceState is set after rotation or when Android rebuilt the screen.
                if (savedInstanceState == null) callIfIconWasTapped(intent)
            }
            // Only before the first setup, or if Android lost the pairing.
            else -> if (savedInstanceState == null) startActivity(Intent(this, MaintenanceActivity::class.java))
        }
        val state = core.engineState ?: MutableStateFlow<CallUi>(CallUi.Idle)
        shown = state
        setContent {
            val call by state.collectAsState()
            val view: View = LocalView.current
            LaunchedEffect(call) { view.keepScreenOn = call !is CallUi.Idle && call !is CallUi.Failed }
            CallScreen(
                state = call,
                onTap = { core.call() },
                onMaintenance = { startActivity(Intent(this, MaintenanceActivity::class.java)) },
            )
        }
    }

    /** The icon was tapped while the app was still open somewhere. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        callIfIconWasTapped(intent)
    }

    /** Returning through Recents or unlocking the phone never lands here with a launcher intent. */
    private fun callIfIconWasTapped(intent: Intent?) {
        if (intent == null || !core.instantCall) return
        val icon = intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_LAUNCHER)
        val fromRecents = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (icon && !fromRecents) core.call()
    }

    override fun onStart() {
        super.onStart()
        // The pairing was reset in the maintenance menu, so this screen follows a call engine that is gone.
        core.engineState?.let { if (it !== shown) recreate() }
        // Yesterday's failure should not greet her today.
        if (leftAt != 0L && SystemClock.elapsedRealtime() - leftAt > 60_000) core.prepare()?.dismissFailure()
    }

    override fun onStop() {
        leftAt = SystemClock.elapsedRealtime()
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) goFullscreen(hideNavigation = true)
    }
}

private val Neon = Color(0xFF39FF14)
private val Yellow = Color(0xFFFFE600)
private val Red = Color(0xFFFF2020)

private class Face(val lines: List<String>, val color: Color, val detail: String = "")

private fun faceOf(state: CallUi): Face = when (state) {
    CallUi.Idle -> Face(listOf("PANGGIL", "API"), Neon)
    is CallUi.Calling -> Face(
        listOf("MEMANGGIL", "API..."), Yellow,
        when (state.progress) {
            Progress.SEARCHING -> ""
            Progress.RETRYING -> "Sedang mencuba lagi"
            Progress.NO_WIFI -> "Menunggu Wi-Fi"
            Progress.NO_PERMISSION -> "Tiada kebenaran rangkaian"
        },
    )
    is CallUi.Delivered -> Face(listOf("PANGGILAN", "DITERIMA"), Neon, if (state.reconnecting) "Sedang menyambung semula" else "")
    is CallUi.Acknowledged -> Face(listOf("API DAH", "TERIMA"), Neon)
    is CallUi.Failed -> Face(
        listOf("TAK BERJAYA", "CUBA LAGI"), Red,
        when (state.reason) {
            FailReason.UNREACHABLE -> "Telefon Api tak dapat dihubungi"
            FailReason.NO_WIFI -> "Wi-Fi telefon ini tutup"
            FailReason.NO_PERMISSION -> "Tiada kebenaran rangkaian"
            FailReason.NOT_PAIRED, FailReason.REFUSED -> "Telefon belum dipasangkan"
            FailReason.ALARM_FAILED -> "Penggera telefon Api tak berbunyi"
            FailReason.CONNECTION_LOST -> "Sambungan terputus"
        },
    )
}

@Composable
private fun CallScreen(state: CallUi, onTap: () -> Unit, onMaintenance: () -> Unit) {
    val face = faceOf(state)
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .semantics(mergeDescendants = true) {
                onClick(label = "Panggil Api") {
                    onTap()
                    true
                }
            }
            .pointerInput(Unit) { wholeScreenGestures(onTap, onMaintenance) },
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val sideways = maxWidth > maxHeight
            BigTextBlock(
                lines = face.lines,
                color = face.color,
                modifier = Modifier.fillMaxSize().padding(
                    start = 12.dp, end = 12.dp,
                    top = if (sideways) 20.dp else 52.dp,
                    bottom = if (sideways) 48.dp else 96.dp,
                ),
            )
            if (face.detail.isNotEmpty()) {
                Text(
                    face.detail,
                    color = face.color,
                    fontSize = if (min(maxWidth, maxHeight) < 340.dp) 20.sp else 24.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 16.dp, vertical = if (sideways) 8.dp else 28.dp),
                )
            }
        }
    }
}

private const val MAINTENANCE_HOLD_MS = 5_000L

/**
 * Any press and release counts as a tap: short, long, trembling, or with part of the palm.
 * The one exception is two or more fingers held still on the glass for five full seconds,
 * which opens the maintenance menu.
 */
private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.wholeScreenGestures(
    onTap: () -> Unit,
    onMaintenance: () -> Unit,
) = awaitEachGesture {
    awaitFirstDown(requireUnconsumed = false)
    var maintenance = false
    while (true) {
        val pressed = currentEvent.changes.count { it.pressed }
        if (pressed == 0) break
        if (pressed >= 2 && !maintenance) {
            val released = try {
                withTimeout(MAINTENANCE_HOLD_MS) {
                    while (currentEvent.changes.count { it.pressed } >= 2) awaitPointerEvent()
                    true
                }
            } catch (e: PointerEventTimeoutCancellationException) {
                false
            }
            if (!released) {
                maintenance = true
                onMaintenance()
            }
        } else {
            awaitPointerEvent()
        }
    }
    // When Android takes a touch away, for example for the swipe that goes home, it ends as "consumed".
    val cancelled = currentEvent.changes.any { it.isConsumed }
    if (!maintenance && !cancelled) onTap()
}
