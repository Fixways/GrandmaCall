package com.home.panggilapi

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.home.grandmacall.android.LocalNetworkAccess
import com.home.grandmacall.android.UnusedAppPause
import com.home.grandmacall.shared.CallUi
import com.home.grandmacall.shared.PairedPeer
import com.home.grandmacall.shared.PairingCode
import com.home.grandmacall.shared.PairingException
import com.home.grandmacall.shared.PairingPayload
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class Step { MENU, SCAN, TYPE }

/** Setup screen for the family member who installs the app. Grandma never needs it. */
class MaintenanceActivity : ComponentActivity() {
    private var visits by mutableIntStateOf(0)
    private var step by mutableStateOf(Step.MENU)

    private val askNetwork = registerForActivityResult(ActivityResultContracts.RequestPermission()) { visits++ }
    private val askCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) step = Step.SCAN
        else Toast.makeText(this, "Camera not allowed. Use \"Type the code\" instead.", Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Neon, onPrimary = Color.Black, background = Color.Black, surface = Panel)) {
                BackHandler(enabled = step != Step.MENU) { step = Step.MENU }
                Menu()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        visits++
    }

    @Composable
    private fun Menu() {
        val scope = rememberCoroutineScope()
        val pairing by core.pairing.collectAsState()
        val wifi by core.wifi.state.collectAsState()
        val networkAllowed = remember(visits) { LocalNetworkAccess.granted(this) }
        val kept = remember(visits) { UnusedAppPause.switchedOff(this) }
        var instant by remember { mutableStateOf(core.instantCall) }
        var message by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
        var busy by remember { mutableStateOf(false) }
        var confirmUnpair by remember { mutableStateOf(false) }
        val callState = remember(pairing) { core.engineState ?: MutableStateFlow(CallUi.Idle) }
        val call by callState.collectAsState()

        fun pair(action: suspend () -> PairedPeer) {
            step = Step.MENU
            busy = true
            message = "Pairing..." to true
            scope.launch {
                message = try {
                    "Paired with ${action().name}. Now press Test call." to true
                } catch (e: PairingException) {
                    when (e.reason) {
                        PairingException.Reason.WRONG_CODE -> "Wrong code. Check it and try again."
                        PairingException.Reason.WINDOW_CLOSED -> "The code has expired. Make a new one on the other phone."
                        PairingException.Reason.NOT_GENUINE -> "The other phone could not prove its identity. Do not continue on this network."
                    } to false
                } catch (e: IOException) {
                    "Pairing failed: ${e.message}" to false
                }
                busy = false
            }
        }

        Page {
            Title("Maintenance")
            Info("Grandma does not need this page. To open it again, hold two fingers on the big PANGGIL API screen for 5 seconds.")

            message?.let { (text, good) -> Text(text, color = if (good) Neon else Red, fontSize = 18.sp, fontWeight = FontWeight.SemiBold) }

            when (step) {
                Step.SCAN -> {
                    Info("Point the camera at the QR code on the other phone.")
                    QrScanner(this@MaintenanceActivity, Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(20.dp))) { payload ->
                        pair { core.pair(payload) }
                    }
                    Button("Cancel", filled = false) { step = Step.MENU }
                    return@Page
                }
                Step.TYPE -> {
                    TypeCode(onCancel = { step = Step.MENU }) { code, address -> pair { core.pair(code, address) } }
                    return@Page
                }
                Step.MENU -> Unit
            }

            if (!networkAllowed) {
                Info("1. Android 17 blocks the home network until you allow it.", Yellow)
                Button("Allow local network") { askNetwork.launch(LocalNetworkAccess.PERMISSION) }
                Button("Open app info", filled = false) { open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))) }
            }
            Info(
                "Wi-Fi: ${wifi?.ip ?: "not connected"}\n" + when (pairing) {
                    Pairing.PAIRED -> "Paired with ${core.peer?.name}"
                    Pairing.NONE -> "Not paired yet"
                    Pairing.LOADING -> "Loading"
                    Pairing.UNREADABLE -> "The saved pairing cannot be read. Restart the phone. If that does not help, reset it below."
                },
                Color.White,
            )

            if (pairing == Pairing.UNREADABLE) {
                Button("Reset pairing", filled = false) { scope.launch(Dispatchers.IO) { core.resetSecureStorage() } }
            } else {
                Button("Scan QR code", filled = pairing != Pairing.PAIRED, enabled = !busy && wifi != null && networkAllowed) {
                    if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) step = Step.SCAN
                    else askCamera.launch(Manifest.permission.CAMERA)
                }
                Button("Type the code", filled = false, enabled = !busy && wifi != null && networkAllowed) { step = Step.TYPE }
            }

            if (pairing == Pairing.PAIRED) {
                Button("Test connection", filled = false, enabled = !busy) {
                    busy = true
                    message = "Testing..." to true
                    scope.launch {
                        val ms = withContext(Dispatchers.Default) { core.prepare()?.probe() }
                        message = if (ms != null) "Nenek answered in $ms ms. No alarm was sounded." to true
                        else "No answer. Check that Nenek shows LISTENING." to false
                        busy = false
                    }
                }
                Button("Test call (rings loudly)") { core.call(test = true) }
                Info("Call state: ${describe(call)}", Color.White)

                Title("When Grandma taps the icon")
                Choice("Call immediately", "One tap on the icon is enough.", instant) {
                    core.instantCall = true
                    instant = true
                }
                Choice("Show the big button first", "She taps the icon, then the screen.", !instant) {
                    core.instantCall = false
                    instant = false
                }

                if (!kept) {
                    Info("Switch off \"Pause app activity if unused\", or Android may remove this app's permissions after a few months.", Yellow)
                    Button("Open that setting", filled = false) { open(UnusedAppPause.settingsIntent(this@MaintenanceActivity)) }
                }
                Info("On the next screen Android may say \"Viewing full screen\". Press \"Got it\" once, so Grandma never sees that box.", Yellow)
                Button("Finish. Show Grandma's screen") { finish() }
                Button("Unpair", filled = false) { confirmUnpair = true }
            }
        }

        if (confirmUnpair) {
            AlertDialog(
                onDismissRequest = { confirmUnpair = false },
                title = { Text("Unpair?") },
                text = { Text("Grandma cannot call until you pair again. Unpair on the Nenek phone too.") },
                confirmButton = {
                    TextButton(
                        onClick = {
                            confirmUnpair = false
                            scope.launch(Dispatchers.IO) { core.unpair() }
                        },
                    ) { Text("Unpair") }
                },
                dismissButton = { TextButton(onClick = { confirmUnpair = false }) { Text("Cancel") } },
            )
        }
    }

    private fun describe(state: CallUi): String = when (state) {
        CallUi.Idle -> "ready"
        is CallUi.Calling -> "calling (${state.progress.name.lowercase()})"
        is CallUi.Delivered -> "alarm confirmed ${state.latencyMs} ms after the tap, waiting for an answer"
        is CallUi.Acknowledged -> "answered after ${state.afterMs / 1000} s"
        is CallUi.Failed -> "failed (${state.reason.name.lowercase()})"
    }

    private fun open(intent: Intent) {
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "This phone has no such settings screen", Toast.LENGTH_LONG).show()
        }
    }
}

private val Neon = Color(0xFF39FF14)
private val Yellow = Color(0xFFFFD60A)
private val Red = Color(0xFFFF453A)
private val Panel = Color(0xFF141414)

@Composable
private fun TypeCode(onCancel: () -> Unit, onDone: (String, java.net.InetAddress?) -> Unit) {
    var code by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    val clean = PairingCode.normalize(code)
    val ip = PairingPayload.parseAddress(address)
    Info("Type the 12-character code shown on the other phone. The address is optional; leave it empty to search.")
    OutlinedTextField(value = code, onValueChange = { code = it.take(20) }, label = { Text("Code") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(value = address, onValueChange = { address = it.take(15) }, label = { Text("Address, for example 192.168.1.20") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    Button("Pair", enabled = clean != null && (address.isBlank() || ip != null)) { if (clean != null) onDone(clean, ip) }
    Button("Cancel", filled = false, onClick = onCancel)
}

@Composable
private fun Page(content: @Composable ColumnScope.() -> Unit) = Box(Modifier.fillMaxSize().background(Color.Black)) {
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        content = content,
    )
}

@Composable
private fun Title(text: String) = Text(text, color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.SemiBold)

@Composable
private fun Info(text: String, color: Color = Color(0xFFA0A0A0)) = Text(text, color = color, fontSize = 16.sp, lineHeight = 22.sp)

@Composable
private fun Button(text: String, filled: Boolean = true, enabled: Boolean = true, onClick: () -> Unit) {
    val shape = RoundedCornerShape(28.dp)
    val tint = if (enabled) Neon else Color(0xFF6A6A6A)
    Box(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .then(if (filled) Modifier.background(tint) else Modifier.border(1.5.dp, tint, shape))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = if (filled) Color.Black else tint, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
    }
}

@Composable
private fun Choice(title: String, text: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Panel)
            .border(if (selected) 2.dp else 0.dp, if (selected) Neon else Panel, shape)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(18.dp),
    ) {
        Text(if (selected) "$title  (selected)" else title, color = if (selected) Neon else Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Info(text)
    }
}
