package com.home.nenek

import android.content.Context
import com.home.grandmacall.android.SecureStore
import com.home.grandmacall.shared.DeskStore
import com.home.grandmacall.shared.VolumeBackup
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AlarmSound(val label: String, val resource: Int?) {
    ELECTRONIC("Electronic alarm", R.raw.alarm_electronic),
    CLASSIC("Classic alarm clock", R.raw.alarm_classic),
    TELEPHONE("Telephone bell", R.raw.alarm_telephone),
    EMERGENCY("Emergency beeping", R.raw.alarm_emergency),
    CUSTOM("My own audio file", null),
}

enum class Vibration(val label: String) { STRONG("Strong"), MEDIUM("Medium"), OFF("Off") }

enum class AlertTheme(val label: String, val background: Long, val text: Long) {
    GREEN("Neon green, black text", 0xFF39FF14, 0xFF000000),
    BLACK("Black, neon-green text", 0xFF000000, 0xFF39FF14),
    RED("Bright red, white text", 0xFFE60000, 0xFFFFFFFF),
    YELLOW("Bright yellow, black text", 0xFFFFE600, 0xFF000000),
}

data class ReceiverSettings(
    val listening: Boolean = true,
    val sound: AlarmSound = AlarmSound.ELECTRONIC,
    val customSoundName: String? = null,
    /** The person agreed, during setup, that a call may turn the alarm volume up. */
    val mayRaiseVolume: Boolean = false,
    val volumePercent: Int = 100,
    val vibration: Vibration = Vibration.STRONG,
    val theme: AlertTheme = AlertTheme.GREEN,
    val overlay: Boolean = true,
    /** Android cannot report this Samsung setting, so the person ticks it off. */
    val neverSleepingConfirmed: Boolean = false,
)

/** Ordinary settings. Device-protected, so they can be read after a reboot before the first unlock. */
class Settings(context: Context) : DeskStore, VolumeBackup {
    private val prefs = SecureStore.deviceContext(context).getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(read())
    val state: StateFlow<ReceiverSettings> = _state.asStateFlow()
    val now: ReceiverSettings get() = _state.value

    @Synchronized
    fun update(change: (ReceiverSettings) -> ReceiverSettings) {
        val next = change(_state.value)
        prefs.edit()
            .putBoolean("listening", next.listening)
            .putString("sound", next.sound.name)
            .putString("customSoundName", next.customSoundName)
            .putBoolean("mayRaiseVolume", next.mayRaiseVolume)
            .putInt("volumePercent", next.volumePercent)
            .putString("vibration", next.vibration.name)
            .putString("theme", next.theme.name)
            .putBoolean("overlay", next.overlay)
            .putBoolean("neverSleepingConfirmed", next.neverSleepingConfirmed)
            .apply()
        _state.value = next
    }

    private fun read(): ReceiverSettings {
        val base = ReceiverSettings()
        return ReceiverSettings(
            listening = prefs.getBoolean("listening", base.listening),
            sound = choice("sound", base.sound),
            customSoundName = prefs.getString("customSoundName", null),
            mayRaiseVolume = prefs.getBoolean("mayRaiseVolume", base.mayRaiseVolume),
            volumePercent = prefs.getInt("volumePercent", base.volumePercent),
            vibration = choice("vibration", base.vibration),
            theme = choice("theme", base.theme),
            overlay = prefs.getBoolean("overlay", base.overlay),
            neverSleepingConfirmed = prefs.getBoolean("neverSleepingConfirmed", base.neverSleepingConfirmed),
        )
    }

    private inline fun <reified T : Enum<T>> choice(key: String, fallback: T): T {
        val name = prefs.getString(key, null)
        return enumValues<T>().firstOrNull { it.name == name } ?: fallback
    }

    /** Wall-clock time of the last moment Grandma's phone proved its identity. */
    var lastVerified: Long
        get() = prefs.getLong("lastVerified", 0)
        set(value) = prefs.edit().putLong("lastVerified", value).apply()

    // Written with commit(): both must survive the process being killed a moment later.
    override fun load(): String? = prefs.getString("calls", null)
    override fun save(snapshot: String) {
        prefs.edit().putString("calls", snapshot).commit()
    }

    override var original: Int?
        get() = level("volumeOriginal")
        set(value) = setLevel("volumeOriginal", value)
    override var raisedTo: Int?
        get() = level("volumeRaisedTo")
        set(value) = setLevel("volumeRaisedTo", value)

    private fun level(key: String) = prefs.getInt(key, -1).takeIf { it >= 0 }
    private fun setLevel(key: String, value: Int?) {
        prefs.edit().putInt(key, value ?: -1).commit()
    }
}
