package com.pranto.rapidtap.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.Build
import android.os.IBinder
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.pranto.rapidtap.MainActivity
import com.pranto.rapidtap.R
import com.pranto.rapidtap.RapidTapApp
import com.pranto.rapidtap.data.EngineType
import com.pranto.rapidtap.data.RootStatus
import com.pranto.rapidtap.data.RuntimeState
import com.pranto.rapidtap.engine.AccessibilityEngine
import com.pranto.rapidtap.overlay.OverlayController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Foreground service that hosts the floating overlay and owns the click engines' lifetime. */
class OverlayService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var controller: OverlayController? = null
    private var a11yEngine: AccessibilityEngine? = null
    private var userStopped = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Floating button", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            userStopped = true
            stopSelf()
            return START_NOT_STICKY
        }
        startInForeground()
        if (controller != null) return START_STICKY

        val app = application as RapidTapApp
        val engine = AccessibilityEngine().also { a11yEngine = it }
        val c = OverlayController(this, app.settings, app.rootEngine, engine, scope)
        if (!c.show()) {
            Toast.makeText(this, "Grant \"Display over other apps\" first.", Toast.LENGTH_LONG).show()
            stopSelf()
            return START_NOT_STICKY
        }
        controller = c
        RuntimeState.overlayRunning.value = true

        scope.launch {
            RuntimeState.events.collect { Toast.makeText(this@OverlayService, it, Toast.LENGTH_SHORT).show() }
        }

        if (app.settings.current.engine == EngineType.ROOT && RuntimeState.rootStatus.value !is RootStatus.Ready) {
            scope.launch(Dispatchers.IO) {
                val st = app.rootEngine.prepare()
                if (st !is RootStatus.Ready) {
                    app.settings.update { it.copy(engine = EngineType.ACCESSIBILITY) }
                    RuntimeState.events.tryEmit("Root unavailable, using Accessibility Engine.")
                }
            }
        }
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        controller?.onConfigurationChanged()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!userStopped) {
            val restart = Intent(applicationContext, OverlayService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    applicationContext.startForegroundService(restart)
                } else {
                    applicationContext.startService(restart)
                }
            } catch (_: Exception) {
            }
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        controller?.hide()
        controller = null
        a11yEngine?.shutdown()
        a11yEngine = null
        (application as RapidTapApp).rootEngine.close()
        RuntimeState.overlayRunning.value = false
        scope.cancel()
        super.onDestroy()
    }

    private fun startInForeground() {
        val n = buildNotification()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, OverlayService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Rapid Tap is running")
            .setContentText("Hold the floating button to fire taps")
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    companion object {
        const val ACTION_STOP = "com.pranto.rapidtap.STOP"
        private const val CHANNEL_ID = "overlay"
        private const val NOTIF_ID = 1
    }
}
