package com.home.grandmacall.shared

/** What the phone's audio hardware looks like at this moment. */
data class AudioScene(
    /** Wired, USB or Bluetooth headphones or hearing aids are connected. */
    val headphones: Boolean,
    /** Where the alarm is really playing, or null if Android has not said yet. */
    val playingOnSpeaker: Boolean?,
    val inPhoneCall: Boolean,
)

data class AudioDecision(
    /** The alarm player's own gain, 0..1. */
    val gain: Float,
    /** Whether the system alarm volume may be raised. */
    val raiseSystemVolume: Boolean,
)

/** Loud on the loudspeaker, never loud in someone's ears. */
object AlarmPolicy {
    fun decide(scene: AudioScene): AudioDecision = when {
        scene.inPhoneCall -> AudioDecision(gain = 0.15f, raiseSystemVolume = false)
        !scene.headphones -> AudioDecision(gain = 1f, raiseSystemVolume = true)
        // Android keeps one alarm volume per output, so raising it could reach the headphones.
        scene.playingOnSpeaker == true -> AudioDecision(gain = 1f, raiseSystemVolume = false)
        else -> AudioDecision(gain = 0.25f, raiseSystemVolume = false)
    }
}

interface VolumeControl {
    val maximum: Int
    var level: Int
}

/** Remembers the original volume in permanent storage, so a crash cannot leave it at maximum. */
interface VolumeBackup {
    var original: Int?
    var raisedTo: Int?
}

/** Raises the alarm volume for one alarm and puts it back, unless the person changed it meanwhile. */
class VolumeKeeper(private val control: VolumeControl, private val backup: VolumeBackup) {

    /** Safe to call repeatedly. Stops insisting once the person has moved the volume. */
    fun raise(percent: Int) {
        val target = targetLevel(percent)
        val raisedTo = backup.raisedTo
        if (raisedTo != null) return
        val current = control.level
        if (current >= target) return
        backup.original = current
        control.level = target
        // Read back: Android may refuse or limit the change.
        backup.raisedTo = control.level
    }

    fun restore() {
        val original = backup.original
        val raisedTo = backup.raisedTo
        if (original != null && raisedTo != null && control.level == raisedTo) control.level = original
        backup.original = null
        backup.raisedTo = null
    }

    fun targetLevel(percent: Int): Int =
        ((control.maximum * percent.coerceIn(0, 100) + 99) / 100).coerceIn(1, control.maximum)
}
