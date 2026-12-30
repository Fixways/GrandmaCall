package com.home.nenek.ui

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationManager
import android.app.usage.UsageStatsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import com.home.grandmacall.android.LocalNetworkAccess
import com.home.grandmacall.android.UnusedAppPause
import com.home.nenek.ReceiverSettings
import com.home.nenek.alarm.AlarmNotifications
import com.home.nenek.alarm.AudioOutputs
import com.home.nenek.core
import com.home.nenek.service.Watchdog

/** What a setup row does when pressed. */
sealed interface Fix {
    data class Permission(val name: String) : Fix

    /** The first screen that exists on this phone is opened. */
    data class Open(val screens: List<Intent>) : Fix
    data object AllowVolume : Fix
    data object ConfirmNeverSleeping : Fix
}

data class Check(
    val title: String,
    val level: Level,
    val status: String,
    val why: String,
    val fix: Fix? = null,
    val button: String = "Open settings",
    val secondFix: Fix? = null,
    val secondButton: String = "",
)

/** Reads the real state of every permission and setting the alarm depends on. */
object Checks {
    fun all(context: Context, settings: ReceiverSettings): List<Check> {
        val app = Uri.fromParts("package", context.packageName, null)
        val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app)
        val notifications = AlarmNotifications.manager(context)
        val power = context.getSystemService(PowerManager::class.java)
        val audio = context.getSystemService(AudioManager::class.java)
        val activity = context.getSystemService(ActivityManager::class.java)

        fun has(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

        return buildList {
            val network = LocalNetworkAccess.granted(context)
            add(
                Check(
                    "Local network access", if (network) Level.OK else Level.FAIL,
                    when {
                        !LocalNetworkAccess.needed -> "Not needed on this Android version"
                        network -> "Allowed"
                        else -> "Blocked"
                    },
                    "Android 17 calls this \"Nearby devices\" or \"Local network\". Without it no call can arrive.",
                    if (network) null else Fix.Permission(LocalNetworkAccess.PERMISSION), "Allow",
                    if (network) null else Fix.Open(listOf(details)), "Open app info",
                ),
            )

            val notify = notifications.areNotificationsEnabled()
            val channel = notifications.getNotificationChannel(AlarmNotifications.ALARM_CHANNEL)
            val channelOn = channel == null || channel.importance >= NotificationManager.IMPORTANCE_HIGH
            val notificationSettings = Fix.Open(
                listOf(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName), details),
            )
            add(
                Check(
                    "Notifications", if (notify && channelOn) Level.OK else Level.FAIL,
                    if (!notify) "Blocked" else if (!channelOn) "\"Nenek is calling\" is turned down" else "Allowed",
                    "The fullscreen alarm on a locked phone is opened by a notification.",
                    when {
                        notify && channelOn -> null
                        Build.VERSION.SDK_INT >= 33 && !has(Manifest.permission.POST_NOTIFICATIONS) ->
                            Fix.Permission(Manifest.permission.POST_NOTIFICATIONS)
                        else -> notificationSettings
                    },
                    "Allow",
                    if (notify && channelOn) null else notificationSettings, "Open settings",
                ),
            )

            val fullScreen = Build.VERSION.SDK_INT < 34 || notifications.canUseFullScreenIntent()
            add(
                Check(
                    "Fullscreen alerts", if (fullScreen) Level.OK else Level.FAIL, if (fullScreen) "Allowed" else "Blocked",
                    "Lets the alarm cover the lock screen. Without it you get sound and a banner only.",
                    if (fullScreen || Build.VERSION.SDK_INT < 34) null
                    else Fix.Open(listOf(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, app), details)),
                ),
            )

            val exact = Watchdog.exactAllowed(context)
            add(
                Check(
                    "Alarms and reminders", if (exact) Level.OK else Level.FAIL, if (exact) "Allowed" else "Blocked",
                    "Android 17 silences alarm sounds from background apps that do not have this.",
                    if (exact || Build.VERSION.SDK_INT < 31) null
                    else Fix.Open(listOf(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, app), details)),
                ),
            )

            val overlay = Settings.canDrawOverlays(context)
            add(
                Check(
                    "Appear on top", if (overlay && settings.overlay) Level.OK else Level.WARN,
                    if (!settings.overlay) "Switched off in this app" else if (overlay) "Allowed" else "Not allowed",
                    "Opens the fullscreen alarm while you are using the phone, for example in YouTube or a game. " +
                        "Without it Android shows only a banner at the top. If the switch is greyed out or says \"Restricted setting\": " +
                        "open App info, press the three dots, choose \"Allow restricted settings\", then try again.",
                    if (overlay) null else Fix.Open(listOf(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, app), details)), "Open settings",
                    if (overlay) null else Fix.Open(listOf(details)), "Open app info",
                ),
            )

            add(
                Check(
                    "Maximum alarm volume", if (settings.mayRaiseVolume) Level.OK else Level.WARN,
                    if (settings.mayRaiseVolume) "Allowed, ${settings.volumePercent}%" else "Not authorised",
                    "During a call the alarm volume goes up to your chosen level, then back to what it was. " +
                        "This can be very loud close to your ears.",
                    if (settings.mayRaiseVolume) null else Fix.AllowVolume, "Allow maximum volume",
                ),
            )

            val external = AudioOutputs.externalNames(audio)
            val level = audio.getStreamVolume(AudioManager.STREAM_ALARM)
            val maximum = audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            val quiet = level * 10 < maximum * 6
            add(
                Check(
                    "Sound output", if (external.isNotEmpty() || quiet) Level.WARN else Level.OK,
                    if (external.isNotEmpty()) "Connected now: ${external.joinToString()}" else "Phone speaker, normal alarm volume $level of $maximum",
                    "With headphones connected the app asks Android to use the phone speaker, but it never raises the volume, " +
                        "to protect your hearing. Your normal alarm volume is used then, so keep that fairly high.",
                    if (quiet) Fix.Open(listOf(Intent(Settings.ACTION_SOUND_SETTINGS))) else null,
                ),
            )

            add(doNotDisturb(context, notifications))

            val unrestricted = power.isIgnoringBatteryOptimizations(context.packageName)
            add(
                Check(
                    "Battery optimisation", if (unrestricted) Level.OK else Level.FAIL, if (unrestricted) "Unrestricted" else "Optimised",
                    "An optimised app loses the network while the phone sleeps.",
                    if (unrestricted) null
                    else Fix.Open(
                        listOf(
                            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, app),
                            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS), details,
                        ),
                    ),
                    "Set to unrestricted",
                ),
            )

            val restricted = activity.isBackgroundRestricted
            add(
                Check(
                    "Background activity", if (restricted) Level.FAIL else Level.OK, if (restricted) "Restricted" else "Allowed",
                    "In App info, Battery must not be set to Restricted.",
                    if (restricted) Fix.Open(listOf(details)) else null,
                ),
            )

            if (Build.MANUFACTURER.equals("samsung", ignoreCase = true)) {
                val sleeping = bucket(context) >= UsageStatsManager.STANDBY_BUCKET_RESTRICTED
                add(
                    Check(
                        "Samsung: never sleeping apps",
                        if (sleeping) Level.FAIL else if (settings.neverSleepingConfirmed) Level.OK else Level.WARN,
                        if (sleeping) "Android reports this app as asleep" else if (settings.neverSleepingConfirmed) "You confirmed this" else "Not confirmed",
                        "Settings > Battery > Background usage limits > Never auto sleeping apps > add Nenek. " +
                            "Android cannot tell the app whether this is done.",
                        Fix.Open(
                            listOf(
                                Intent().setComponent(ComponentName("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity")),
                                Intent(Intent.ACTION_POWER_USAGE_SUMMARY), details,
                            ),
                        ),
                        "Open battery settings",
                        if (settings.neverSleepingConfirmed) null else Fix.ConfirmNeverSleeping, "I have added it",
                    ),
                )
            }

            val kept = UnusedAppPause.switchedOff(context)
            add(
                Check(
                    "Pause app if unused", if (kept) Level.OK else Level.WARN, if (kept) "Off" else "On",
                    "You rarely open this app, so Android may decide it is unused after a few months and remove its permissions. Switch this off.",
                    if (kept) null else Fix.Open(listOf(UnusedAppPause.settingsIntent(context), details)),
                ),
            )
        }
    }

    private fun doNotDisturb(context: Context, notifications: NotificationManager): Check {
        val access = notifications.isNotificationPolicyAccessGranted
        val filter = notifications.currentInterruptionFilter
        val alarmsAllowed = !access ||
            notifications.notificationPolicy.priorityCategories and NotificationManager.Policy.PRIORITY_CATEGORY_ALARMS != 0
        val silenced = filter == NotificationManager.INTERRUPTION_FILTER_NONE ||
            (filter == NotificationManager.INTERRUPTION_FILTER_PRIORITY && !alarmsAllowed)
        val rules = Fix.Open(listOf(Intent(Settings.ACTION_ZEN_MODE_PRIORITY_SETTINGS), Intent(Settings.ACTION_SOUND_SETTINGS)))
        val accessScreen = Fix.Open(listOf(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)))
        return when {
            silenced -> Check(
                "Do Not Disturb", Level.FAIL, "Alarms are silenced right now",
                "In Do Not Disturb, open \"Alarms and sounds\" or \"Exceptions\" and allow alarms. Android does not let any app override this for you.",
                rules,
            )
            !alarmsAllowed -> Check(
                "Do Not Disturb", Level.WARN, "Alarms are not an exception",
                "The next time Do Not Disturb turns on, the alarm will be silent. Allow alarms in its exceptions.",
                rules,
            )
            access -> Check("Do Not Disturb", Level.OK, "Alarms are allowed", "The alarm sounds in silent mode and in Do Not Disturb.")
            else -> Check(
                "Do Not Disturb", Level.WARN, "Cannot be checked",
                "Give Do Not Disturb access, so the app can warn you if alarms are blocked and its banner can show in that mode.",
                accessScreen, "Give access", rules, "Open exceptions",
            )
        }
    }

    fun bucket(context: Context): Int = context.getSystemService(UsageStatsManager::class.java).appStandbyBucket

    /** [problem] names the first thing that can stop the alarm, or is null. */
    data class Summary(val text: String, val level: Level, val problem: String?)

    fun summary(context: Context): Summary {
        val checks = all(context, context.core.settings.now)
        val failed = checks.count { it.level == Level.FAIL }
        val problem = checks.firstOrNull { it.level == Level.FAIL }?.let { "${it.title}: ${it.status}" }
        val warned = checks.count { it.level == Level.WARN }
        return when {
            failed > 0 -> Summary("$failed to fix", Level.FAIL, problem)
            warned > 0 -> Summary("$warned to review", Level.WARN, null)
            else -> Summary("All good", Level.OK, null)
        }
    }
}
