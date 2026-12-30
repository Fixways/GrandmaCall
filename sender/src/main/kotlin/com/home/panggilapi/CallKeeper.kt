package com.home.panggilapi

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.home.grandmacall.shared.CallUi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Lets a call finish if Grandma taps the icon and at once puts the phone down or goes home.
 * Runs only during a call. Android limits this kind of service to about three minutes, which
 * covers delivery. The visible app does not need it at all.
 */
class CallKeeper : Service() {
    private val scope: CoroutineScope = MainScope()
    private var waiting: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
            } else {
                startForeground(1, notification())
            }
        } catch (e: RuntimeException) {
            // Not allowed right now. The call itself continues while the app is on the screen.
            stopSelf()
            return START_NOT_STICKY
        }
        waiting?.cancel()
        waiting = scope.launch {
            core.engineState?.first { it is CallUi.Idle || it is CallUi.Failed }
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int) = stopSelf()

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Panggilan", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Memanggil Api...")
            .setContentIntent(open)
            .build()
    }

    companion object {
        private const val CHANNEL = "call"

        fun start(context: Context) {
            try {
                context.startForegroundService(Intent(context, CallKeeper::class.java))
            } catch (e: IllegalStateException) {
                // Only possible if the app left the screen in the same instant.
            }
        }
    }
}
