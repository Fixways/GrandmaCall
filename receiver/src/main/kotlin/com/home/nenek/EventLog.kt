package com.home.nenek

import android.content.Context
import com.home.grandmacall.android.SecureStore
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A short local log for the Diagnostics screen. Never leaves the phone and holds no secrets. */
class EventLog(context: Context) {
    private val file = File(SecureStore.deviceContext(context).filesDir, "events.log")
    private val format = SimpleDateFormat("dd MMM HH:mm:ss", Locale.ENGLISH)

    @Synchronized
    fun add(text: String) {
        try {
            if (file.length() > MAX_BYTES) file.writeText(file.readLines().takeLast(KEEP_LINES).joinToString("\n", postfix = "\n"))
            file.appendText("${format.format(Date())}  ${text.replace('\n', ' ')}\n")
        } catch (e: IOException) {
            // A full disk must never stop an alarm.
        }
    }

    @Synchronized
    fun latest(count: Int): List<String> = try {
        if (file.exists()) file.readLines().takeLast(count).reversed() else emptyList()
    } catch (e: IOException) {
        emptyList()
    }

    private companion object {
        const val MAX_BYTES = 64 * 1024L
        const val KEEP_LINES = 300
    }
}
