package com.home.grandmacall.android

import android.app.Activity
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.view.WindowManager
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Poster-sized lettering that always fits. Each line fills the width on its own and is then
 * stretched taller, which is how two short words can fill most of a tall phone screen.
 */
object BigText {
    private const val REFERENCE = 200f

    /** Beyond this the letters become hard to read. */
    private const val MAX_STRETCH = 3.9f

    fun paint(): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        textSize = REFERENCE
    }

    fun draw(canvas: AndroidCanvas, paint: Paint, lines: List<String>, color: Int, area: RectF) {
        if (lines.isEmpty() || area.width() <= 0 || area.height() <= 0) return
        paint.color = color
        val gap = area.height() * 0.06f
        val rowHeight = (area.height() - gap * (lines.size - 1)) / lines.size
        val shapes = lines.map { line ->
            val bounds = Rect().also { paint.getTextBounds(line, 0, line.length, it) }
            val fitWidth = area.width() / bounds.width()
            // Descenders and dots must not change the letter height, so capitals set the scale.
            val fitHeight = rowHeight / bounds.height()
            val scaleY = minOf(fitHeight, fitWidth * MAX_STRETCH)
            val scaleX = minOf(fitWidth, scaleY)
            Shape(line, bounds, scaleX, scaleY)
        }
        val total = shapes.sumOf { it.height.toDouble() }.toFloat() + gap * (lines.size - 1)
        var top = area.centerY() - total / 2
        for (shape in shapes) {
            val save = canvas.save()
            canvas.translate(area.centerX() - shape.width / 2, top)
            canvas.scale(shape.scaleX, shape.scaleY)
            canvas.drawText(shape.text, -shape.bounds.left.toFloat(), -shape.bounds.top.toFloat(), paint)
            canvas.restoreToCount(save)
            top += shape.height + gap
        }
    }

    private class Shape(val text: String, val bounds: Rect, val scaleX: Float, val scaleY: Float) {
        val width get() = bounds.width() * scaleX
        val height get() = bounds.height() * scaleY
    }
}

@Composable
fun BigTextBlock(lines: List<String>, color: Color, modifier: Modifier = Modifier) {
    val paint = androidx.compose.runtime.remember { BigText.paint() }
    Canvas(modifier.semantics { contentDescription = lines.joinToString(" ") }) {
        val area = RectF(0f, 0f, size.width, size.height)
        drawIntoCanvas { BigText.draw(it.nativeCanvas, paint, lines, color.toArgb(), area) }
    }
}

/**
 * Uses the whole display and hides the status bar.
 *
 * Hiding the navigation bar as well makes Android show "Viewing full screen, Got it" once per phone.
 * That box swallows every touch until "Got it" is pressed, so a screen that must react to the very
 * first tap has to keep the navigation bar. It is transparent there.
 */
fun Activity.goFullscreen(hideNavigation: Boolean) {
    WindowCompat.setDecorFitsSystemWindows(window, false)
    window.attributes = window.attributes.apply {
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
    }
    window.isNavigationBarContrastEnforced = false
    WindowInsetsControllerCompat(window, window.decorView).apply {
        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        hide(if (hideNavigation) WindowInsetsCompat.Type.systemBars() else WindowInsetsCompat.Type.statusBars())
    }
}
