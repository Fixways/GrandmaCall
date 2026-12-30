package com.home.grandmacall.android

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings

/** Android 17 blocks all home-network traffic until the person allows it. Older versions do not ask. */
object LocalNetworkAccess {
    const val PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"
    private const val FIRST_API = 37

    val needed: Boolean get() = Build.VERSION.SDK_INT >= FIRST_API

    fun granted(context: Context): Boolean =
        !needed || context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED
}

/**
 * Android removes permissions from apps nobody opens for months. Both of these apps are easily
 * "unused" by that definition, so the person should switch the feature off for them.
 */
object UnusedAppPause {
    fun switchedOff(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.R || context.packageManager.isAutoRevokeWhitelisted

    fun settingsIntent(context: Context): Intent {
        val uri = Uri.fromParts("package", context.packageName, null)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Intent(Intent.ACTION_AUTO_REVOKE_PERMISSIONS, uri)
        else Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri)
    }
}
