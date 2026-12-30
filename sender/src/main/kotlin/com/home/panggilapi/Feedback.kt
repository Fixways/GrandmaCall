package com.home.panggilapi

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.home.grandmacall.shared.CallUi
import java.io.IOException
import kotlinx.coroutines.flow.StateFlow

/** Vibration and the gentle "he has seen it" sound. Follows the call, not the screen. */
class Feedback(private val app: Context) {

    suspend fun follow(state: StateFlow<CallUi>) {
        var before: CallUi = CallUi.Idle
        state.collect { now ->
            when {
                now is CallUi.Calling && before !is CallUi.Calling -> vibrate(longArrayOf(0, 90))
                now is CallUi.Delivered && before !is CallUi.Delivered -> vibrate(longArrayOf(0, 60, 90, 60))
                now is CallUi.Acknowledged && before !is CallUi.Acknowledged -> {
                    vibrate(longArrayOf(0, 250, 150, 250, 150, 400))
                    chime()
                }
                now is CallUi.Failed && before !is CallUi.Failed -> vibrate(longArrayOf(0, 500))
            }
            before = now
        }
    }

    private fun vibrate(pattern: LongArray) {
        val vibrator = if (Build.VERSION.SDK_INT >= 31) {
            app.getSystemService(VibratorManager::class.java).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            app.getSystemService(Vibrator::class.java)
        }
        val effect = VibrationEffect.createWaveform(pattern, -1)
        if (Build.VERSION.SDK_INT >= 33) {
            vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
        } else {
            vibrator.vibrate(effect)
        }
    }

    private fun chime() {
        val player = MediaPlayer()
        try {
            // The alarm stream is audible even when her phone is in silent mode.
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            app.resources.openRawResourceFd(R.raw.confirm).use { player.setDataSource(it.fileDescriptor, it.startOffset, it.length) }
            player.setVolume(0.6f, 0.6f)
            player.setOnCompletionListener { it.release() }
            player.prepare()
            player.start()
        } catch (e: IOException) {
            player.release()
        } catch (e: IllegalStateException) {
            player.release()
        }
    }
}
