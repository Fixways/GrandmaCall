package com.home.nenek.alarm

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import com.home.grandmacall.android.BigText
import com.home.nenek.AlertTheme
import com.home.nenek.core

/** Covers whatever is on the screen until the real alarm screen has opened. Main thread only. */
class AlarmOverlay(private val app: Context) {
    private val windows = app.getSystemService(WindowManager::class.java)
    private var view: View? = null

    fun show(theme: AlertTheme) {
        if (view != null) return
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.OPAQUE,
        ).apply {
            // Applies to this window only. The system brightness setting is never touched.
            screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        val fresh = OverlayView(app, theme) { app.core.acknowledge() }
        windows.addView(fresh, params)
        view = fresh
    }

    fun hide() {
        val old = view ?: return
        view = null
        windows.removeView(old)
    }

    private class OverlayView(context: Context, private val theme: AlertTheme, private val onTap: () -> Unit) : View(context) {
        private val guard = TapGuard()
        private val big = BigText.paint()
        private val area = RectF()
        private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = theme.text.toInt()
            textAlign = Paint.Align.CENTER
        }

        init {
            contentDescription = "Nenek panggil. Tap anywhere to stop"
        }

        override fun onDraw(canvas: Canvas) {
            canvas.drawColor(theme.background.toInt())
            area.set(width * 0.03f, height * 0.07f, width * 0.97f, height * 0.86f)
            BigText.draw(canvas, big, AlarmText.LINES, theme.text.toInt(), area)
            small.textSize = minOf(width, height) * 0.055f
            canvas.drawText(AlarmText.HINT, width / 2f, height * 0.93f, small)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (guard.isTap(event)) performClick()
            return true
        }

        override fun performClick(): Boolean {
            super.performClick()
            onTap()
            return true
        }
    }
}

object AlarmText {
    val LINES = listOf("NENEK", "PANGGIL")
    const val HINT = "Tap anywhere to stop"
}
