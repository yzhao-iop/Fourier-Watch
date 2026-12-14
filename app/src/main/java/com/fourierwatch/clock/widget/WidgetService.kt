package com.fourierwatch.clock.widget

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.fourierwatch.clock.MainActivity
import com.fourierwatch.clock.R

/**
 * Keeps home-screen widgets aligned to the minute while the screen is on.
 * The service stops itself when the last widget is removed.
 */
class WidgetService : Service() {

    private lateinit var workerThread: HandlerThread
    private lateinit var worker: Handler
    private val main = Handler(Looper.getMainLooper())
    private var screenOn = true
    private var receiverRegistered = false

    private val tick = object : Runnable {
        override fun run() {
            if (!hasWidgets(this@WidgetService)) {
                stopSelf()
                return
            }
            worker.post { WidgetRenderer.updateAll(this@WidgetService) }
            val intoMinute = System.currentTimeMillis() % 60_000L
            main.postDelayed(this, 60_000L - intoMinute + 40L)
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_ON -> {
                    screenOn = true
                    schedule()
                }
                Intent.ACTION_SCREEN_OFF -> {
                    screenOn = false
                    main.removeCallbacks(tick)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        workerThread = HandlerThread("fourier-widget-render").apply { start() }
        worker = Handler(workerThread.looper)
        createChannel()
        if (!startInForeground()) {
            stopSelf()
            return
        }

        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        screenOn = power.isInteractive
        ContextCompat.registerReceiver(
            this,
            screenReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        receiverRegistered = true
        schedule()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        schedule()
        return START_STICKY
    }

    /**
     * A rotation swaps the span's portrait and landscape sizes. The host
     * re-picks the matching layout itself once it lays the view out again;
     * redrawing here also brings the time up to date immediately.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (screenOn) schedule()
    }

    private fun schedule() {
        main.removeCallbacks(tick)
        if (!hasWidgets(this)) {
            stopSelf()
            return
        }
        if (screenOn) main.post(tick)
    }

    private fun startInForeground(): Boolean = try {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        true
    } catch (t: Throwable) {
        // ColorOS may refuse a background foreground-service start; the widget
        // then falls back to its periodic update until the app is opened again.
        Log.w(TAG, "Unable to enter foreground", t)
        false
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_fourier)
            .setContentTitle("傅里叶时钟")
            .setContentText("桌面小组件正在每分钟刷新")
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "小组件刷新",
            NotificationManager.IMPORTANCE_MIN,
        ).apply {
            description = "保持傅里叶时钟小组件每分钟刷新"
            setShowBadge(false)
            setSound(null, null)
        }
        manager.createNotificationChannel(channel)
    }

    override fun onDestroy() {
        main.removeCallbacks(tick)
        if (receiverRegistered) {
            runCatching { unregisterReceiver(screenReceiver) }
            receiverRegistered = false
        }
        worker.removeCallbacksAndMessages(null)
        workerThread.quitSafely()
        WidgetRenderer.clear()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "FourierWidget"
        private const val CHANNEL_ID = "fourier_widget"
        private const val NOTIFICATION_ID = 42
        private const val ACTION_STOP = "com.fourierwatch.clock.action.STOP_WIDGET"

        fun hasWidgets(context: Context): Boolean {
            val manager = AppWidgetManager.getInstance(context)
            return manager.getAppWidgetIds(
                ComponentName(context, FourierWidgetProvider::class.java),
            ).isNotEmpty()
        }

        fun start(context: Context) {
            if (!hasWidgets(context)) return
            try {
                context.startForegroundService(Intent(context, WidgetService::class.java))
            } catch (t: Throwable) {
                Log.w(TAG, "Unable to start widget service", t)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, WidgetService::class.java))
        }
    }
}
