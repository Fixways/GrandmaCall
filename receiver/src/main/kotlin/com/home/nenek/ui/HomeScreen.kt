package com.home.nenek.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.home.nenek.AlarmSound
import com.home.nenek.AlertTheme
import com.home.nenek.CallRecord
import com.home.nenek.Core
import com.home.nenek.ListenerState
import com.home.nenek.ListenerStatus
import com.home.nenek.PeerState
import com.home.nenek.SelfTest
import com.home.nenek.alarm.AlarmActivity
import com.home.nenek.Vibration
import com.home.nenek.service.ListenerService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class Dialog { TEST_ALARM, SOUND, VIBRATION, THEME, UNPAIR, RESET }

fun formatTime(at: Long): String = SimpleDateFormat("dd MMM, HH:mm:ss", Locale.ENGLISH).format(Date(at))

@Composable
fun HomeScreen(core: Core, visits: Int, onOpen: (Screen) -> Unit, onPickSound: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by core.settings.state.collectAsState()
    val status by core.listener.collectAsState()
    val peer by core.peer.collectAsState()
    val wifi by core.wifi.state.collectAsState()
    val historyVersion by core.history.version.collectAsState()
    val lastCall by produceState<CallRecord?>(null, historyVersion) {
        value = withContext(Dispatchers.IO) { core.history.latest(1).firstOrNull() }
    }
    val permissions = remember(visits, settings) { Checks.summary(context) }
    var dialog by remember { mutableStateOf<Dialog?>(null) }
    var testResult by remember { mutableStateOf<SelfTest.Result?>(null) }

    Page("Nenek") {
        Headline(status, peer, permissions.problem)

        Panel {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Listen for calls", color = Color.White, fontSize = 18.sp, modifier = Modifier.weight(1f))
                Switch(
                    checked = settings.listening,
                    onCheckedChange = { on ->
                        core.settings.update { it.copy(listening = on) }
                        if (on) ListenerService.start(context) else ListenerService.stop(context)
                    },
                )
            }
        }

        Panel {
            val running = status.state != ListenerState.STOPPED
            StatusRow("Listening", ListenerService.describe(status), levelOf(status.state))
            StatusRow("Background service", if (running) "Running" else "Stopped", if (running) Level.OK else Level.FAIL)
            PeerRow(peer, status, core.settings.lastVerified)
            StatusRow("Wi-Fi", if (wifi != null) "Connected" else "Disconnected", if (wifi != null) Level.OK else Level.FAIL)
            StatusRow("This phone's address", wifi?.ip ?: "None", if (wifi != null) Level.INFO else Level.WARN)
            StatusRow(
                "Last contact with her phone",
                core.settings.lastVerified.takeIf { it > 0 }?.let(::formatTime) ?: "Never", Level.INFO,
            )
            StatusRow("Last call", lastCall?.let { "${formatTime(it.receivedAt)}\n${it.status.label}" } ?: "None", Level.INFO)
            StatusRow("Permissions", permissions.text, permissions.level) { onOpen(Screen.SETUP) }
        }

        BigButton("Test alarm") { dialog = Dialog.TEST_ALARM }
        BigButton("Test connection", filled = false) {
            testResult = null
            scope.launch { testResult = SelfTest.run(core) }
        }
        testResult?.let {
            Note(it.text, if (it.ok) Neon else Failure)
            Note("To test both phones together, open the hidden menu on Grandma's phone and press Test connection.")
        }

        Panel {
            ActionRow("Alarm sound", if (settings.sound == AlarmSound.CUSTOM) settings.customSoundName ?: "My sound" else settings.sound.label) {
                dialog = Dialog.SOUND
            }
            VolumeRow(settings.volumePercent, settings.mayRaiseVolume) { percent -> core.settings.update { it.copy(volumePercent = percent) } }
            ActionRow("Vibration", settings.vibration.label) { dialog = Dialog.VIBRATION }
            ActionRow("Alert colour", settings.theme.label) { dialog = Dialog.THEME }
            ActionRow("Open alarm over other apps", if (settings.overlay) "On" else "Off") {
                core.settings.update { it.copy(overlay = !it.overlay) }
            }
        }

        Panel {
            ActionRow("Setup and permissions", permissions.text) { onOpen(Screen.SETUP) }
            when (peer) {
                PeerState.None -> ActionRow("Pair device") { onOpen(Screen.PAIR) }
                is PeerState.Known -> {
                    ActionRow("Pair a different phone") { onOpen(Screen.PAIR) }
                    ActionRow("Unpair device") { dialog = Dialog.UNPAIR }
                }
                PeerState.Unreadable -> ActionRow("Reset damaged pairing") { dialog = Dialog.RESET }
            }
            ActionRow("Call history") { onOpen(Screen.HISTORY) }
            ActionRow("Diagnostics") { onOpen(Screen.DIAGNOSTICS) }
        }
    }

    val close = { dialog = null }
    when (dialog) {
        null -> Unit
        Dialog.TEST_ALARM -> Confirm(
            "Test the alarm?",
            "This is LOUD. The phone will sound at ${if (settings.mayRaiseVolume) "${settings.volumePercent}% alarm volume" else "your current alarm volume"} " +
                "and vibrate. Take off headphones and hold the phone away from your ears. Tap the green screen to stop.",
            "Start alarm", close,
        ) {
            core.scope.launch { core.alarm.start(test = true) }
            context.startActivity(AlarmActivity.intent(context))
        }
        Dialog.SOUND -> Choice("Alarm sound", AlarmSound.entries, settings.sound, { it.label }, close) { sound ->
            if (sound == AlarmSound.CUSTOM) onPickSound() else core.settings.update { it.copy(sound = sound) }
        }
        Dialog.VIBRATION -> Choice("Vibration", Vibration.entries, settings.vibration, { it.label }, close) { value ->
            core.settings.update { it.copy(vibration = value) }
        }
        Dialog.THEME -> Choice("Alert colour", AlertTheme.entries, settings.theme, { it.label }, close) { value ->
            core.settings.update { it.copy(theme = value) }
        }
        Dialog.UNPAIR -> Confirm(
            "Unpair Grandma's phone?", "Her calls will stop working at once, until you pair the phones again.", "Unpair", close,
        ) { core.scope.launch(Dispatchers.IO) { core.unpair() } }
        Dialog.RESET -> Confirm(
            "Reset the pairing?", "The saved pairing cannot be read. Resetting deletes it, and you must pair both phones again. " +
                "If the phone has just started, wait a minute first.", "Reset", close,
        ) { core.scope.launch(Dispatchers.IO) { core.resetSecureStorage() } }
    }
}

private fun levelOf(state: ListenerState) = when (state) {
    ListenerState.LISTENING -> Level.OK
    ListenerState.STARTING, ListenerState.NETWORK_ERROR -> Level.WARN
    else -> Level.FAIL
}

@Composable
private fun Headline(status: ListenerStatus, peer: PeerState, problem: String?) {
    val (title, text, level) = when {
        status.state != ListenerState.LISTENING -> Triple("NOT READY", ListenerService.describe(status), levelOf(status.state))
        peer !is PeerState.Known -> Triple("NOT PAIRED", "Pair Grandma's phone to receive calls.", Level.WARN)
        problem != null -> Triple("FIX THIS FIRST", "You could miss the alarm. $problem", Level.WARN)
        else -> Triple("LISTENING", "Ready for Grandma's call.", Level.OK)
    }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(level.color).padding(22.dp),
    ) {
        Text(title, color = Color.Black, fontSize = 30.sp, fontWeight = FontWeight.Bold)
        Text(text, color = Color.Black, fontSize = 17.sp)
    }
}

/** Green only when her phone has really proved itself since the listener started. */
@Composable
private fun PeerRow(peer: PeerState, status: ListenerStatus, lastVerified: Long) = when (peer) {
    PeerState.None -> StatusRow("Paired device", "None", Level.WARN)
    PeerState.Unreadable -> StatusRow("Paired device", "Saved pairing cannot be read", Level.FAIL)
    is PeerState.Known -> StatusRow(
        "Paired device",
        if (status.verifiedSinceStart) "${peer.peer.name}\nVerified ${formatTime(lastVerified)}" else "${peer.peer.name}\nNot verified since start",
        if (status.verifiedSinceStart) Level.OK else Level.WARN,
    )
}

@Composable
private fun VolumeRow(percent: Int, allowed: Boolean, onChange: (Int) -> Unit) {
    var value by remember(percent) { mutableFloatStateOf(percent.toFloat()) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp)) {
        Row {
            Text("Alarm volume", color = Color.White, fontSize = 17.sp, modifier = Modifier.weight(1f))
            Text(if (allowed) "${value.toInt()}%" else "Allow in Setup first", color = if (allowed) Neon else Warning, fontSize = 15.sp)
        }
        Slider(
            value = value,
            onValueChange = { value = it },
            valueRange = 40f..100f,
            steps = 5,
            enabled = allowed,
            onValueChangeFinished = { onChange(value.toInt()) },
        )
    }
}

@Composable
fun Confirm(title: String, text: String, action: String, onClose: () -> Unit, onConfirm: () -> Unit) = AlertDialog(
    onDismissRequest = onClose,
    title = { Text(title) },
    text = { Text(text) },
    confirmButton = {
        TextButton(
            onClick = {
                onClose()
                onConfirm()
            },
        ) { Text(action) }
    },
    dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
)

@Composable
private fun <T> Choice(title: String, options: List<T>, selected: T, label: (T) -> String, onClose: () -> Unit, onSelect: (T) -> Unit) = AlertDialog(
    onDismissRequest = onClose,
    title = { Text(title) },
    text = {
        Column {
            options.forEach { option ->
                val choose = {
                    onClose()
                    onSelect(option)
                }
                Row(
                    Modifier.fillMaxWidth().clickable(onClick = choose).heightIn(min = 52.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = option == selected, onClick = choose)
                    Spacer(Modifier.width(6.dp))
                    Text(label(option), fontSize = 17.sp)
                }
            }
        }
    },
    confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
)
