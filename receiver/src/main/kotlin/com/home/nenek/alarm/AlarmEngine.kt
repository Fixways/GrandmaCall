package com.home.nenek.alarm

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.home.grandmacall.android.SecureStore
import com.home.grandmacall.shared.AlarmPolicy
import com.home.grandmacall.shared.AlarmPort
import com.home.grandmacall.shared.AudioScene
import com.home.grandmacall.shared.VolumeControl
import com.home.grandmacall.shared.VolumeKeeper
import com.home.nenek.AlarmSound
import com.home.nenek.EventLog
import com.home.nenek.Settings
import com.home.nenek.Vibration
import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The alarm itself: sound, vibration, volume, screen and notification. Ends only through [stop]. */
class AlarmEngine(
    private val app: Context,
    private val settings: Settings,
    private val log: EventLog,
) : AlarmPort {

    data class Active(val test: Boolean, val since: Long)

    private val audio = app.getSystemService(AudioManager::class.java)
    private val wakeLock = app.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "nenek:alarm").apply { setReferenceCounted(false) }
    private val worker = Handler(HandlerThread("alarm").apply { start() }.looper)
    private val main = Handler(Looper.getMainLooper())
    private val overlay = AlarmOverlay(app)

    private val volume = VolumeKeeper(
        object : VolumeControl {
            override val maximum get() = audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            override var level: Int
                get() = audio.getStreamVolume(AudioManager.STREAM_ALARM)
                set(value) = audio.setStreamVolume(AudioManager.STREAM_ALARM, value, 0)
        },
        settings,
    )

    private val _active = MutableStateFlow<Active?>(null)
    val active: StateFlow<Active?> = _active.asStateFlow()

    private var player: MediaPlayer? = null
    private var focus: AudioFocusRequest? = null
    private var ticks = 0

    /** The banner has been taken off because the alarm fills the screen. */
    private var bannerHidden = false

    private val attributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ALARM)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    @Synchronized
    override fun start(test: Boolean): Boolean {
        val running = _active.value
        if (running != null) {
            if (running.test && !test) _active.value = running.copy(test = false)
            return true
        }
        wakeLock.acquire(WAKE_MS)
        _active.value = Active(test, SystemClock.elapsedRealtime())
        ticks = 0
        bannerHidden = false
        val sounding = startSound()
        val vibrating = attempt("vibration") { startVibration() } ?: false
        val shown = attempt("notification") { AlarmNotifications.showAlarm(app, test) } ?: false
        if (!sounding && !vibrating && !shown) {
            log.add("ALARM FAILED: no sound, vibration or notification was possible")
            stop()
            return false
        }
        main.post { openScreen() }
        worker.removeCallbacks(tick)
        worker.postDelayed(tick, 300)
        log.add("Alarm started (sound=$sounding, vibration=$vibrating, notification=$shown)")
        return true
    }

    @Synchronized
    override fun stop() {
        worker.removeCallbacks(tick)
        attempt("stop sound") { releasePlayer() }
        attempt("stop vibration") { vibrator().cancel() }
        attempt("restore volume") { volume.restore() }
        attempt("release focus") {
            focus?.let(audio::abandonAudioFocusRequest)
            focus = null
        }
        attempt("notification") { AlarmNotifications.hideAlarm(app) }
        // The fullscreen activity watches this value, closes itself and drops its brightness.
        _active.value = null
        main.post { overlay.hide() }
        attempt("wake lock") { if (wakeLock.isHeld) wakeLock.release() }
    }

    /** Puts back anything a killed process left behind. Does nothing during an alarm. */
    @Synchronized
    fun cleanUpAfterCrash() {
        if (_active.value != null) return
        attempt("restore volume") { volume.restore() }
        attempt("notification") { AlarmNotifications.hideAlarm(app) }
        attempt("vibration") { vibrator().cancel() }
    }

    /** The notification was swiped away. That is not an answer. */
    fun notificationSwiped() {
        val alarm = _active.value ?: return
        AlarmNotifications.showAlarm(app, alarm.test, quiet = AlarmActivity.visible)
        main.post { openScreen() }
    }

    /** The fullscreen alarm has reached the display. */
    fun screenIsShowing() {
        overlay.hide()
        worker.post { updateBanner() }
    }

    /**
     * Banner off while the alarm fills the screen, back on if the person left it. The tick does the
     * second part, never the activity itself: posting from onPause could reopen the screen in a loop.
     */
    @Synchronized
    private fun updateBanner() {
        val alarm = _active.value ?: return
        val hide = AlarmActivity.visible
        if (hide == bannerHidden) return
        bannerHidden = hide
        // Normally gone already. This is the safety net if the drawing callback never came.
        if (hide) main.post { overlay.hide() }
        attempt("notification") { AlarmNotifications.showAlarm(app, alarm.test, quiet = hide) }
    }

    // ---- sound -------------------------------------------------------------------------------

    private fun startSound(): Boolean {
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attributes)
            // Losing focus never silences this alarm. Phone calls are handled in applyPolicy().
            .setOnAudioFocusChangeListener({ }, worker)
            .build()
        focus = request
        attempt("audio focus") {
            if (audio.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) log.add("Audio focus refused, playing anyway")
        }
        for (source in sources()) {
            val opened = attempt("sound ${source.first}") { open(source.second) } ?: continue
            player = opened
            applyPolicy()
            opened.start()
            return true
        }
        log.add("No alarm sound could be played")
        return false
    }

    /** The chosen sound first, then sounds that cannot be missing. */
    private fun sources(): List<Pair<String, (MediaPlayer) -> Unit>> = buildList {
        val chosen = settings.now.sound
        if (chosen == AlarmSound.CUSTOM) {
            add("custom" to { it.setDataSource(customFile(app).path) })
        }
        listOfNotNull(chosen.resource, AlarmSound.ELECTRONIC.resource).distinct().forEach { id ->
            add(
                "built-in" to { target: MediaPlayer ->
                    app.resources.openRawResourceFd(id).use { target.setDataSource(it.fileDescriptor, it.startOffset, it.length) }
                },
            )
        }
        add(
            "system" to { target: MediaPlayer ->
                val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: throw IOException("no system alarm sound")
                target.setDataSource(app, uri)
            },
        )
    }

    private fun open(load: (MediaPlayer) -> Unit): MediaPlayer {
        val fresh = MediaPlayer()
        try {
            fresh.setAudioAttributes(attributes)
            fresh.setWakeMode(app, PowerManager.PARTIAL_WAKE_LOCK)
            load(fresh)
            fresh.isLooping = true
            fresh.setOnErrorListener { _, what, extra ->
                log.add("Player error $what/$extra")
                true
            }
            fresh.addOnRoutingChangedListener({ worker.post { synchronized(this) { if (player != null) applyPolicy() } } }, worker)
            fresh.prepare()
            return fresh
        } catch (e: Exception) {
            fresh.release()
            throw e
        }
    }

    private fun releasePlayer() {
        val old = player ?: return
        player = null
        try {
            if (old.isPlaying) old.stop()
        } finally {
            old.release()
        }
    }

    /** Full volume on the phone's own speaker, restrained in headphones and during phone calls. */
    private fun applyPolicy() {
        val current = player ?: return
        val outputs = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val speaker = outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        // Setting it again would make Android re-route the sound every second.
        if (speaker != null && current.preferredDevice?.id != speaker.id) current.preferredDevice = speaker
        val route = current.routedDevice
        val decision = AlarmPolicy.decide(
            AudioScene(
                headphones = AudioOutputs.externalNames(audio).isNotEmpty(),
                playingOnSpeaker = route?.let { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER || it.type == TYPE_SPEAKER_SAFE },
                inPhoneCall = audio.mode == AudioManager.MODE_IN_CALL || audio.mode == AudioManager.MODE_IN_COMMUNICATION,
            ),
        )
        current.setVolume(decision.gain, decision.gain)
        if (decision.raiseSystemVolume) {
            if (settings.now.mayRaiseVolume) volume.raise(settings.now.volumePercent)
        } else {
            volume.restore()
        }
    }

    // ---- vibration ---------------------------------------------------------------------------

    private fun vibrator(): Vibrator = if (Build.VERSION.SDK_INT >= 31) {
        app.getSystemService(VibratorManager::class.java).defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        app.getSystemService(Vibrator::class.java)
    }

    private fun startVibration(): Boolean {
        val strength = when (settings.now.vibration) {
            Vibration.OFF -> return false
            Vibration.MEDIUM -> 130
            Vibration.STRONG -> 255
        }
        val device = vibrator()
        if (!device.hasVibrator()) return false
        val times = longArrayOf(0, 900, 200, 900, 200, 300, 120, 300, 120, 300, 400)
        val levels = IntArray(times.size) { if (it % 2 == 1) strength else 0 }
        val effect = VibrationEffect.createWaveform(times, levels, 0)
        if (Build.VERSION.SDK_INT >= 33) {
            device.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
        } else {
            @Suppress("DEPRECATION")
            device.vibrate(effect, attributes)
        }
        return true
    }

    // ---- keeping it alive --------------------------------------------------------------------

    private val tick = object : Runnable {
        override fun run() {
            synchronized(this@AlarmEngine) {
                if (_active.value == null) return
                ticks++
                // Renewed every second, so a crash can never leave the phone awake for long.
                wakeLock.acquire(WAKE_MS)
                attempt("sound check") {
                    if (player?.isPlaying == true) {
                        applyPolicy()
                    } else {
                        releasePlayer()
                        startSound()
                    }
                }
                if (ticks % 30 == 0) attempt("vibration") { startVibration() }
                if (ticks % 3 == 0) {
                    updateBanner()
                    if (!AlarmActivity.visible) main.post { openScreen() }
                }
                worker.postDelayed(this, 1_000)
            }
        }
    }

    /**
     * The notification's full-screen intent covers a locked or sleeping phone. While the phone is in
     * use Android shows only a banner, so with "Appear on top" the alarm opens itself as well.
     */
    private fun openScreen() {
        if (_active.value == null || AlarmActivity.visible) return
        val permitted = android.provider.Settings.canDrawOverlays(app)
        if (permitted && !settings.now.overlay) return
        if (permitted) attempt("overlay") { overlay.show(settings.now.theme) }
        // Without that access this works only while Nenek itself is open. Otherwise Android ignores it.
        attempt("fullscreen") { app.startActivity(AlarmActivity.intent(app)) }
    }

    /** One broken part must never stop the others from working. */
    private fun <T> attempt(what: String, action: () -> T): T? = try {
        action()
    } catch (e: Exception) {
        log.add("Alarm: $what failed: ${e.javaClass.simpleName} ${e.message}")
        null
    }

    companion object {
        private const val WAKE_MS = 15_000L
        private const val TYPE_SPEAKER_SAFE = 24 // AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE, API 30

        fun customFile(context: Context) = File(SecureStore.deviceContext(context).filesDir, "custom_alarm")
    }
}

/** Outputs that may be in or on someone's ears. A Bluetooth speaker looks the same, so it counts too. */
object AudioOutputs {
    private val external = mapOf(
        AudioDeviceInfo.TYPE_WIRED_HEADSET to "wired headset",
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES to "wired headphones",
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP to "Bluetooth audio",
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO to "Bluetooth headset",
        AudioDeviceInfo.TYPE_USB_HEADSET to "USB headset",
        AudioDeviceInfo.TYPE_USB_DEVICE to "USB audio",
        AudioDeviceInfo.TYPE_HEARING_AID to "hearing aid",
        26 to "Bluetooth LE headset", // TYPE_BLE_HEADSET, API 31
        27 to "Bluetooth LE speaker", // TYPE_BLE_SPEAKER, API 31
        30 to "Bluetooth LE broadcast", // TYPE_BLE_BROADCAST, API 33
    )

    fun externalNames(audio: AudioManager): List<String> =
        audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).mapNotNull { external[it.type] }.distinct()
}
