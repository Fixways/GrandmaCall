package com.home.nenek.alarm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.home.nenek.R
import com.home.nenek.service.ListenerService
import com.home.nenek.ui.MainActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object AlarmNotifications {
    const val LISTENER_ID = 1
    private const val ALARM_ID = 2
    private const val MISSED_ID = 3
    private const val LISTENER_CHANNEL = "listener"
    const val ALARM_CHANNEL = "alarm"
    private const val MISSED_CHANNEL = "missed"
    private const val GREEN = 0xFF39FF14.toInt()

    fun manager(context: Context): NotificationManager = context.getSystemService(NotificationManager::class.java)

    fun createChannels(context: Context) {
        val listener = NotificationChannel(LISTENER_CHANNEL, "Listening for Nenek", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Shows that this phone can receive calls"
            setShowBadge(false)
        }
        // Sound and vibration come from the alarm engine, which also works in silent mode.
        val alarm = NotificationChannel(ALARM_CHANNEL, "Nenek is calling", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "The fullscreen alarm. Keep this on."
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            // Takes effect only while Do Not Disturb access is granted.
            setBypassDnd(true)
        }
        val missed = NotificationChannel(MISSED_CHANNEL, "Missed calls and problems", NotificationManager.IMPORTANCE_HIGH)
        manager(context).createNotificationChannels(listOf(listener, alarm, missed))
    }

    fun listening(context: Context, text: String): Notification =
        Notification.Builder(context, LISTENER_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Nenek")
            .setContentText(text)
            .setColor(GREEN)
            .setOngoing(true)
            .setShowWhen(false)
            .setContentIntent(openApp(context))
            .apply { if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) }
            .build()

    /**
     * Posts or refreshes the alarm notification. Returns false if notifications are switched off.
     * [quiet] is for when the fullscreen alarm is already on the display: the same notification
     * stays in the shade, but Android takes its banner off the alarm.
     */
    fun showAlarm(context: Context, test: Boolean, quiet: Boolean = false): Boolean {
        val fullScreen = PendingIntent.getActivity(context, 10, AlarmActivity.intent(context), FLAGS)
        val notification = Notification.Builder(context, if (quiet) LISTENER_CHANNEL else ALARM_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(if (test) "NENEK PANGGIL (test)" else "NENEK PANGGIL")
            .setContentText("Tap to open, or press STOP")
            .setColor(GREEN)
            .setCategory(Notification.CATEGORY_ALARM)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setContentIntent(fullScreen)
            .apply { if (!quiet) setFullScreenIntent(fullScreen, true) }
            // Android 14 and newer let people swipe away ongoing notifications. Swiping is not an
            // answer, so the service puts it straight back while the alarm is running.
            .setDeleteIntent(service(context, 11, ListenerService.ACTION_ALARM_SWIPED))
            .addAction(
                Notification.Action.Builder(null, "STOP", service(context, 12, ListenerService.ACTION_ACKNOWLEDGE)).build(),
            )
            .build()
        val manager = manager(context)
        manager.notify(ALARM_ID, notification)
        return manager.areNotificationsEnabled()
    }

    fun hideAlarm(context: Context) = manager(context).cancel(ALARM_ID)

    fun showMissed(context: Context, at: Long) {
        val time = SimpleDateFormat("dd MMM, HH:mm", Locale.ENGLISH).format(Date(at))
        val notification = Notification.Builder(context, MISSED_CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Missed call from Nenek")
            .setContentText("$time. The alarm was interrupted. Go and check on her.")
            .setColor(GREEN)
            .setAutoCancel(true)
            .setContentIntent(openApp(context))
            .build()
        manager(context).notify(MISSED_ID, notification)
    }

    private fun openApp(context: Context) =
        PendingIntent.getActivity(context, 1, Intent(context, MainActivity::class.java), FLAGS)

    private fun service(context: Context, code: Int, action: String) =
        PendingIntent.getForegroundService(context, code, Intent(context, ListenerService::class.java).setAction(action), FLAGS)

    private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
}
