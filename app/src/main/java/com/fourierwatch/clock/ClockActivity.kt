package com.fourierwatch.clock

import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.fourierwatch.clock.pomodoro.PomodoroStore
import com.fourierwatch.clock.render.FaceTheme
import com.fourierwatch.clock.settings.ClockSettings
import com.fourierwatch.clock.ui.FourierTheme
import kotlinx.coroutines.delay

/**
 * Full-screen, burn-in-friendly clock. Tap anywhere to leave. The face follows
 * the device even when the system rotation lock is on, so turning the phone
 * sideways gives the landscape plate.
 */
class ClockActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settings = ClockSettings.load(this)
        val dark = settings.isDark(this)
        enableEdgeToEdge()
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        window.attributes = window.attributes.apply {
            screenBrightness = if (dark) 0.22f else 0.55f
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        setContent {
            FourierTheme(dark) {
                FullScreenClock(settings, dark, onExit = { finish() })
            }
        }
    }
}

@Composable
private fun FullScreenClock(settings: ClockSettings, dark: Boolean, onExit: () -> Unit) {
    var hintVisible by remember { mutableStateOf(true) }
    val theme = FaceTheme.of(settings.palette, dark)
    LaunchedEffect(Unit) {
        delay(2800)
        hintVisible = false
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(theme.background))
            .clickable { onExit() },
    ) {
        AndroidView(
            factory = { context ->
                FourierClockView(context).apply {
                    clockStyle = settings.toStyle()
                    this.dark = dark
                    animateTrace = true
                    followOrientation = true
                    statePrefs = PomodoroStore.prefs(context)
                }
            },
            update = { view ->
                view.clockStyle = settings.toStyle()
                view.dark = dark
            },
            modifier = Modifier.fillMaxSize(),
        )
        AnimatedVisibility(
            visible = hintVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 56.dp),
        ) {
            Text(
                text = "轻触退出",
                color = Color(theme.inkMuted).copy(alpha = 0.75f),
                fontSize = 12.sp,
            )
        }
    }
}
