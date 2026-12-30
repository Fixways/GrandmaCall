package com.home.nenek.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import com.home.nenek.ListenerState
import com.home.nenek.core

/**
 * Wakes briefly every 15 minutes to check that the listener still runs. An exact alarm is one of
 * the few things that may start a foreground service from the background.
 */
class Watchdog : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val core = context.core
        if (!core.settings.now.listening) return
        schedule(context)
        if (core.listener.value.state == ListenerState.STOPPED) core.log.add("Watchdog: restarting the listener")
        ListenerService.start(context)
    }

    companion object {
        private const val PERIOD_MS = 15 * 60_000L
        private const val SOON_MS = 5_000L

        fun schedule(context: Context, soon: Boolean = false) {
            val alarms = context.getSystemService(AlarmManager::class.java)
            val at = SystemClock.elapsedRealtime() + if (soon) SOON_MS else PERIOD_MS
            try {
                if (exactAllowed(context)) {
                    alarms.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, intent(context))
                } else {
                    alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, intent(context))
                }
            } catch (e: SecurityException) {
                context.core.log.add("Watchdog could not be scheduled: ${e.message}")
            }
        }

        fun cancel(context: Context) = context.getSystemService(AlarmManager::class.java).cancel(intent(context))

        /** Also decides whether Android 17 lets the alarm make sound from the background. */
        fun exactAllowed(context: Context): Boolean =
            Build.VERSION.SDK_INT < 31 || context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

        private fun intent(context: Context): PendingIntent = PendingIntent.getBroadcast(
            context, 20, Intent(context, Watchdog::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}

/** Starts listening again after a reboot, before the first unlock where possible, and after an update. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val expected = setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_LOCKED_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)
        if (intent?.action !in expected) return
        context.core.log.add("Started by ${intent?.action?.substringAfterLast('.')}")
        if (context.core.settings.now.listening) ListenerService.start(context)
    }
}
