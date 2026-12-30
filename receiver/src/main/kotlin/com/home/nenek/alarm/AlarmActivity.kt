package com.home.nenek.alarm

import android.content.Context
import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.media.AudioManager
import android.os.Bundle
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.home.grandmacall.android.BigTextBlock
import com.home.grandmacall.android.goFullscreen
import com.home.nenek.AlertTheme
import com.home.nenek.core

/** The fullscreen alarm. Shows above the lock screen and closes only when the alarm ends. */
class AlarmActivity : ComponentActivity() {
    private val guard = TapGuard()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // This window only. Android returns to the normal brightness when the window closes.
        window.attributes = window.attributes.apply {
            screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL
        }
        goFullscreen(hideNavigation = false)
        volumeControlStream = AudioManager.STREAM_ALARM
        window.setBackgroundDrawable(ColorDrawable(core.settings.now.theme.background.toInt()))

        setContent {
            BackHandler { /* Only a tap on the screen answers the call. */ }
            val active by core.alarm.active.collectAsState()
            LaunchedEffect(active) { if (active == null) finishAndRemoveTask() }
            AlarmScreen(core.settings.now.theme, test = active?.test == true) { core.acknowledge() }
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (guard.isTap(event)) core.acknowledge()
        return super.dispatchTouchEvent(event)
    }

    override fun onResume() {
        super.onResume()
        visible = true
        // The overlay stays until this screen has really been drawn, so the alarm never blinks off.
        val content = window.decorView
        content.viewTreeObserver.registerFrameCommitCallback { runOnUiThread { core.alarm.screenIsShowing() } }
        content.invalidate()
    }

    override fun onPause() {
        visible = false
        super.onPause()
    }

    companion object {
        /** True while the person can see this screen. */
        @Volatile var visible = false
            private set

        fun intent(context: Context): Intent = Intent(context, AlarmActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
    }
}

@Composable
private fun AlarmScreen(theme: AlertTheme, test: Boolean, onStop: () -> Unit) {
    // One soft pulse every 3.6 seconds. Never a flash.
    val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(
        initialValue = 1f,
        targetValue = 0.95f,
        animationSpec = infiniteRepeatable(tween(1_800, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "pulse",
    )
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(Color(theme.background))
            .semantics(mergeDescendants = true) {
                onClick(label = "Stop the alarm") {
                    onStop()
                    true
                }
            },
    ) {
        val sideways = maxWidth > maxHeight
        BigTextBlock(
            lines = AlarmText.LINES,
            color = Color(theme.text),
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    start = 10.dp, end = 10.dp,
                    top = if (sideways) 20.dp else 52.dp,
                    bottom = if (sideways) 52.dp else 96.dp,
                )
                .graphicsLayer {
                    scaleX = pulse
                    scaleY = pulse
                },
        )
        Text(
            text = if (test) "TEST. ${AlarmText.HINT}" else AlarmText.HINT,
            color = Color(theme.text),
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = if (sideways) 10.dp else 36.dp),
        )
    }
}
