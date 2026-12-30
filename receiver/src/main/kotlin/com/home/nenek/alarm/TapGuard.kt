package com.home.nenek.alarm

import android.os.SystemClock
import android.view.MotionEvent

/**
 * Ignores touches during the first second. Someone playing a game is tapping constantly, and
 * without this the alarm would be "answered" before anyone saw it, and Grandma told so.
 * A touch counts only if the finger went down after that second.
 */
class TapGuard {
    private val armedAt = SystemClock.uptimeMillis() + 1_000
    private var valid = false

    fun isTap(event: MotionEvent): Boolean = when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
            valid = event.eventTime >= armedAt
            false
        }
        MotionEvent.ACTION_CANCEL -> {
            valid = false
            false
        }
        MotionEvent.ACTION_UP -> valid.also { valid = false }
        else -> false
    }
}
