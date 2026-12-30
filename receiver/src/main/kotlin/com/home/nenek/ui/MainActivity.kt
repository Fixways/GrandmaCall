package com.home.nenek.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.home.nenek.AlarmSound
import com.home.nenek.alarm.AlarmEngine
import com.home.nenek.alarm.AlarmNotifications
import com.home.nenek.core
import com.home.nenek.service.ListenerService
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Screen { HOME, SETUP, PAIR, HISTORY, DIAGNOSTICS }

class MainActivity : ComponentActivity() {
    /** Goes up each time the person returns, so permission states are read again. */
    private var visits by mutableIntStateOf(0)

    private val askPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        visits++
        if (granted) {
            core.rebuildListener()
        } else {
            Toast.makeText(this, "Not allowed. Use the second button to change it in settings.", Toast.LENGTH_LONG).show()
        }
    }

    private val pickSound = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importSound(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (core.settings.now.listening) ListenerService.start(this)
        setContent {
            NenekTheme {
                var screen by rememberSaveable { mutableStateOf(Screen.HOME) }
                val home = { screen = Screen.HOME }
                LaunchedEffect(Unit) {
                    withContext(Dispatchers.IO) {
                        try {
                            core.identity()
                        } catch (e: IOException) {
                            core.log.add("Pairing data cannot be read: ${e.message}")
                        }
                    }
                }
                BackHandler(enabled = screen != Screen.HOME) { home() }
                when (screen) {
                    Screen.HOME -> HomeScreen(core, visits, onOpen = { screen = it }, onPickSound = { pickSound.launch(arrayOf("audio/*")) })
                    Screen.SETUP -> SetupScreen(core, visits, onFix = ::fix, onBack = home)
                    Screen.PAIR -> PairScreen(core, onBack = home)
                    Screen.HISTORY -> HistoryScreen(core, onBack = home)
                    Screen.DIAGNOSTICS -> DiagnosticsScreen(core, onBack = home)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        visits++
        // Android honours "may interrupt Do Not Disturb" only once that access has been given.
        AlarmNotifications.createChannels(this)
        // Covers a permission granted in system settings a moment ago.
        if (core.settings.now.listening && core.server == null) core.rebuildListener()
    }

    private fun fix(fix: Fix) {
        when (fix) {
            is Fix.Permission -> askPermission.launch(fix.name)
            is Fix.Open -> openFirst(fix.screens)
            Fix.AllowVolume -> core.settings.update { it.copy(mayRaiseVolume = true) }
            Fix.ConfirmNeverSleeping -> core.settings.update { it.copy(neverSleepingConfirmed = true) }
        }
    }

    private fun openFirst(screens: List<Intent>) {
        for (screen in screens) {
            try {
                startActivity(screen)
                return
            } catch (e: ActivityNotFoundException) {
                // This phone does not have that screen. Try the next one.
            } catch (e: SecurityException) {
                // The screen exists but other apps may not open it.
            }
        }
        Toast.makeText(this, "This phone has no such settings screen", Toast.LENGTH_LONG).show()
    }

    /** Copies the file, so the alarm still works if the original is deleted or the phone was just restarted. */
    private fun importSound(uri: Uri) {
        core.scope.launch(Dispatchers.IO) {
            val target = AlarmEngine.customFile(this@MainActivity)
            val incoming = File(target.path + ".new")
            val problem = try {
                contentResolver.openInputStream(uri)?.use { input -> incoming.outputStream().use { input.copyLimited(it) } }
                    ?: throw IOException("the file cannot be opened")
                checkPlayable(incoming)
                if (!incoming.renameTo(target)) throw IOException("the file cannot be saved")
                null
            } catch (e: IOException) {
                e.message ?: "unreadable file"
            } catch (e: SecurityException) {
                "no access to the file"
            } finally {
                incoming.delete()
            }
            if (problem == null) {
                val name = displayName(uri)
                core.settings.update { it.copy(sound = AlarmSound.CUSTOM, customSoundName = name) }
            }
            withContext(Dispatchers.Main) {
                Toast.makeText(this@MainActivity, problem?.let { "Not used: $it" } ?: "Alarm sound changed", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun checkPlayable(file: File) {
        val player = android.media.MediaPlayer()
        try {
            player.setDataSource(file.path)
            player.prepare()
        } finally {
            player.release()
        }
    }

    private fun displayName(uri: Uri): String {
        val columns = arrayOf(android.provider.OpenableColumns.DISPLAY_NAME)
        return contentResolver.query(uri, columns, null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "My sound"
    }

    private fun java.io.InputStream.copyLimited(output: java.io.OutputStream) {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val count = read(buffer)
            if (count < 0) return
            total += count
            if (total > 30L * 1024 * 1024) throw IOException("the file is larger than 30 MB")
            output.write(buffer, 0, count)
        }
    }
}
