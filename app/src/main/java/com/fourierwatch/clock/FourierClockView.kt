package com.fourierwatch.clock

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Typeface
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AttributeSet
import android.util.Log
import android.view.Display
import android.view.View
import com.fourierwatch.clock.lyrics.LyricState
import com.fourierwatch.clock.pomodoro.PomodoroState
import com.fourierwatch.clock.pomodoro.PomodoroStore
import com.fourierwatch.clock.render.ClockStyle
import com.fourierwatch.clock.render.FourierClockRenderer
import java.time.LocalDateTime
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * A self-contained Fourier clock view. It deliberately has no Compose or
 * AndroidX dependencies so it can be injected into a system AOD process by
 * the LSPosed module.
 */
class FourierClockView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    var clockStyle: ClockStyle = ClockStyle()
        set(value) {
            field = value
            invalidate()
        }

    /** Follows the app's light/dark setting; the AOD overlay always stays dark. */
    var dark: Boolean = true
        set(value) {
            field = value
            invalidate()
        }

    /**
     * Runs the minute-long trace. The AOD overlay leaves this on and sets
     * [frameDelayMs] to its panel's pace; the preview and full-screen clock
     * use the default 30 fps.
     */
    var animateTrace: Boolean = true
        set(value) {
            field = value
            restartTicker()
        }

    /**
     * Delay between frames while the trace runs. The AOD module sets its own
     * pace (100 ms by default); the preview and full-screen clock use 33 ms.
     */
    var frameDelayMs: Long = 33L
        set(value) {
            field = value.coerceAtLeast(16L)
            restartTicker()
        }

    /**
     * Logs the achieved frame pace to logcat. The AOD module turns this on
     * with a debug setting so the panel's real frame rate can be measured.
     */
    var traceDebugLog: Boolean = false

    /**
     * Turns the face with the device even when the host window cannot rotate
     * (the AOD host usually stays portrait). The face is drawn into a
     * logical landscape surface of swapped dimensions, so the plate and the
     * instrument column stay upright. When the host itself rotates, the view
     * is already landscape and the renderer lays the face out natively; the
     * sensor is ignored there so nothing is turned twice.
     */
    var followOrientation: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            syncOrientationSensor()
            invalidate()
        }

    /**
     * The preferences the face reads the pomodoro cycle and the mirrored
     * player state from. The app and the full-screen clock point this at the
     * shared settings file; the AOD module points it at its remote
     * preferences bridge. A null value draws neither instrument block.
     */
    var statePrefs: SharedPreferences? = null
        set(value) {
            field = value
            pomodoroCache = null
            lyricCache = null
            stateReadAt = 0L
            invalidate()
        }

    /**
     * Overrides the digit face. The AOD module passes the bundled Tinos Bold
     * read from the module's own APK, because the host process cannot see the
     * module's assets; a null value uses the app's bundled font.
     */
    var faceTypeface: Typeface? = null
        set(value) {
            if (field === value) return
            field = value
            renderer = FourierClockRenderer(context, value)
            invalidate()
        }

    private var pomodoroCache: PomodoroState? = null
    private var lyricCache: LyricState? = null
    private var stateReadAt = 0L

    private var lastDrawAt = 0L
    private var drawCount = 0

    private var renderer = FourierClockRenderer(context)
    private val handler = Handler(Looper.getMainLooper())

    private val sensorManager =
        context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val accelerometer = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gravity = FloatArray(3)
    private var gravitySeeded = false
    private var listeningForOrientation = false

    /** Degrees the sensor turns the content by: -90, 0 or 90. */
    private var contentRotation = 0

    private val orientationListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (event.sensor.type != Sensor.TYPE_ACCELEROMETER) return
            val values = event.values
            if (!gravitySeeded) {
                System.arraycopy(values, 0, gravity, 0, 3)
                gravitySeeded = true
            } else {
                for (axis in 0..2) {
                    gravity[axis] = gravity[axis] * 0.8f + values[axis] * 0.2f
                }
            }
            // Device x points right in the natural portrait. Turned so the top
            // edge faces left, gravity's reaction runs along +x; turned the
            // other way, along -x. Enter and exit use different thresholds so
            // the face does not flicker at the boundary.
            val next = when {
                gravity[0] > ORIENTATION_ENTER -> 90
                gravity[0] < -ORIENTATION_ENTER -> -90
                abs(gravity[0]) < ORIENTATION_EXIT -> 0
                else -> contentRotation
            }
            if (next != contentRotation) {
                contentRotation = next
                invalidate()
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private val ticker = object : Runnable {
        override fun run() {
            invalidate()
            val delay = if (animateTrace) {
                frameDelayMs
            } else {
                60_000L - System.currentTimeMillis() % 60_000L + 40L
            }
            handler.postDelayed(this, delay)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        restartTicker()
        syncOrientationSensor()
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(ticker)
        stopOrientationSensor()
        super.onDetachedFromWindow()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) {
            restartTicker()
            syncOrientationSensor()
        } else {
            handler.removeCallbacks(ticker)
            stopOrientationSensor()
        }
    }

    /**
     * Fires when an ancestor hides the face (the AOD scene fading out on wake
     * sets the root's visibility). Stopping the ticker here matters: every
     * invalidate inside the AOD window asks the scene for a DOZE frame, and a
     * DOZE frame during the wake animation keeps the panel at its low AOD
     * rate instead of letting it ramp up.
     */
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) {
            restartTicker()
            syncOrientationSensor()
        } else {
            handler.removeCallbacks(ticker)
            stopOrientationSensor()
        }
    }

    /**
     * Replays the current minute's trace from its start. This is a manual
     * replay, so it drifts from the wall clock until the next minute resets it.
     */
    fun restartTrace() {
        renderer.restartTrace(System.currentTimeMillis())
        restartTicker()
        invalidate()
    }

    private fun restartTicker() {
        handler.removeCallbacks(ticker)
        // isShown() covers GONE ancestors, not just the window: an overlay
        // added to a scene that is still hidden would otherwise start the
        // ticker, and a ticker running in a hidden scene keeps asking for
        // DOZE frames through the wake animation.
        if (isAttachedToWindow && windowVisibility == VISIBLE && isShown) handler.post(ticker)
    }

    private fun syncOrientationSensor() {
        if (followOrientation && isAttachedToWindow && windowVisibility == VISIBLE && isShown) {
            val manager = sensorManager ?: return
            val sensor = accelerometer ?: return
            if (!listeningForOrientation) {
                gravitySeeded = false
                listeningForOrientation = manager.registerListener(
                    orientationListener,
                    sensor,
                    SensorManager.SENSOR_DELAY_NORMAL,
                )
            }
        } else {
            stopOrientationSensor()
        }
    }

    private fun stopOrientationSensor() {
        if (listeningForOrientation) {
            sensorManager?.unregisterListener(orientationListener)
            listeningForOrientation = false
        }
        if (contentRotation != 0) {
            contentRotation = 0
            // Repaint only a face that is actually on screen; while hidden an
            // invalidate would ask the scene for one more DOZE frame.
            if (isShown) invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val startedAt = if (traceDebugLog) SystemClock.elapsedRealtime() else 0L
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val now = System.currentTimeMillis()
        val style = clockStyle
        var dx = 0f
        var dy = 0f
        if (style.burnInDrift) {
            val minuteOfDay = (now / 60_000L) % 1440L
            val amplitude = min(w, h) * 0.010f
            dx = (sin(minuteOfDay * 0.37) * amplitude).toFloat()
            dy = (cos(minuteOfDay * 0.53) * amplitude).toFloat()
        }

        val time = LocalDateTime.now()
        val (pomodoro, lyricState) = stateSnapshot(now)
        val lyrics = lyricState?.frameAt(now)
        val rotate = if (followOrientation && w <= h) contentRotation else 0
        if (rotate == 0) {
            renderer.draw(
                canvas = canvas,
                width = w,
                height = h,
                time = time,
                style = style,
                nowMs = now,
                compact = false,
                dark = dark,
                animate = animateTrace,
                offsetX = dx,
                offsetY = dy,
                pomodoro = pomodoro,
                lyrics = lyrics,
            )
        } else {
            // The view is portrait but the device is not: draw into a logical
            // landscape surface and turn it upright for the viewer. The
            // background fill maps exactly onto the view, so the panel stays
            // black edge to edge.
            canvas.save()
            canvas.translate(w / 2f, h / 2f)
            canvas.rotate(rotate.toFloat())
            canvas.translate(-h / 2f, -w / 2f)
            renderer.draw(
                canvas = canvas,
                width = h,
                height = w,
                time = time,
                style = style,
                nowMs = now,
                compact = false,
                dark = dark,
                animate = animateTrace,
                offsetX = dx,
                offsetY = dy,
                pomodoro = pomodoro,
                lyrics = lyrics,
            )
            canvas.restore()
        }
        if (traceDebugLog) logDraw(startedAt)
    }

    /** Logs every tenth frame: achieved interval, draw cost, and panel state. */
    private fun logDraw(startedAt: Long) {
        val now = SystemClock.elapsedRealtime()
        val since = if (lastDrawAt == 0L) 0L else now - lastDrawAt
        lastDrawAt = now
        drawCount++
        if (drawCount % 10 != 1) return
        val display = (context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)
            ?.getDisplay(Display.DEFAULT_DISPLAY)
        Log.d(
            LOG_TAG,
            "draw #$drawCount dt=${since}ms cost=${now - startedAt}ms " +
                "size=${width}x${height} state=${display?.state} hz=${display?.refreshRate}",
        )
    }

    /**
     * Reads the shared state at most once a second; the timer and the lyric
     * are derived from that snapshot at draw time, so both still advance
     * between reads.
     */
    private fun stateSnapshot(now: Long): Pair<PomodoroState?, LyricState?> {
        val prefs = statePrefs ?: return null to null
        if (pomodoroCache == null || now < stateReadAt || now - stateReadAt >= 1_000L) {
            pomodoroCache = PomodoroStore.read(prefs)
            lyricCache = LyricState.read(prefs)
            stateReadAt = now
        }
        return pomodoroCache to lyricCache
    }

    private companion object {
        const val LOG_TAG = "FourierAodDraw"

        /** Device x gravity that turns the face landscape; exit is lower so it settles. */
        const val ORIENTATION_ENTER = 6.0f
        const val ORIENTATION_EXIT = 4.5f
    }
}
