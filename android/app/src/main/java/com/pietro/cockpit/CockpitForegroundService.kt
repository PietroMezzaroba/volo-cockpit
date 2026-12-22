package com.pietro.cockpit

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.cockpit_core.FlightPhase

class CockpitForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var tickerJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopTrackingAndSelf()
            return START_NOT_STICKY
        }

        ensureChannel()
        val app = application as CockpitApplication
        app.stoppedWhenIdle = false
        app.startAllSensors()

        val notif = buildNotification(app)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val hasLoc = ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.ACCESS_FINE_LOCATION,
                ) == PackageManager.PERMISSION_GRANTED ||
                    ContextCompat.checkSelfPermission(
                        this,
                        Manifest.permission.ACCESS_COARSE_LOCATION,
                    ) == PackageManager.PERMISSION_GRANTED
                if (hasLoc) {
                    startForeground(
                        NOTIF_ID,
                        notif,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
                    )
                } else {
                    startForeground(NOTIF_ID, notif)
                }
            } else {
                startForeground(NOTIF_ID, notif)
            }
            _running.value = true
        } catch (_: Throwable) {
            _running.value = false
            stopSelf()
            return START_NOT_STICKY
        }

        tickerJob?.cancel()
        tickerJob = scope.launch {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(IDLE_NOTIF_ID)
            val idle = IdleStop()
            while (isActive) {
                delay(2_000L)
                val f = app.flightBridge.state.value
                val still = idle.check(
                    SystemClock.elapsedRealtime(),
                    busy = app.onScreen || f.phaseSnapshot?.airborne == true || f.recording || app.cellularBridge.state.value.recording,
                    landed = f.phaseSnapshot?.phase == FlightPhase.ATTERRATO,
                    lat = f.lat.takeIf { f.hasLiveFix }, lon = f.lon.takeIf { f.hasLiveFix }, accuracyM = f.hAccM,
                )
                // On the main thread, where the activity comes and goes: it may just have been opened
                if (still != null) withContext(Dispatchers.Main) {
                    if (app.onScreen) return@withContext
                    app.stoppedWhenIdle = true
                    nm.notify(IDLE_NOTIF_ID, idleNotification(still))
                    stopTrackingAndSelf() // ends this job too
                }
                try {
                    nm.notify(NOTIF_ID, buildNotification(app))
                } catch (_: Throwable) {
                }
            }
        }

        return START_STICKY
    }

    private fun stopTrackingAndSelf() {
        tickerJob?.cancel()
        tickerJob = null
        _running.value = false
        val app = application as CockpitApplication
        if (!app.onScreen) app.stopAllSensors()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        tickerJob?.cancel()
        scope.cancel()
        _running.value = false
        super.onDestroy()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "Telemetria live Volo & Rete",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "Mantiene attivi GNSS, barometro, IMU e monitor 4G/5G in background"
                    setShowBadge(false)
                    setSound(null, null)
                    enableVibration(false)
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    private fun openApp() = PendingIntent.getActivity(
        this,
        1,
        Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun idleNotification(stillMs: Long) = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_cockpit_notif)
        .setContentTitle("Spento per risparmiare batteria")
        .setContentText("Sei fermo da ${if (stillMs >= 3_600_000) "${stillMs / 3_600_000} ore" else "${stillMs / 60_000} minuti"}. Tocca per riaccendere.")
        .setContentIntent(openApp())
        .setAutoCancel(true)
        .setSilent(true)
        .build()

    private fun buildNotification(app: CockpitApplication): Notification {

        val stopIntent = Intent(this, CockpitForegroundService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            2,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return liveStatus(this, CHANNEL_ID, app.flightBridge.state.value, app.cellularBridge.state.value)
            .setContentIntent(openApp())
            .addAction(0, "Ferma", stopPending)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "cockpit_live_v1"
        private const val NOTIF_ID = 2601
        private const val IDLE_NOTIF_ID = 2602
        private const val ACTION_STOP = "com.pietro.cockpit.ACTION_STOP_BG"

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running.asStateFlow()

        fun start(context: Context) {
            val intent = Intent(context.applicationContext, CockpitForegroundService::class.java)
            ContextCompat.startForegroundService(context.applicationContext, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context.applicationContext, CockpitForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            context.applicationContext.startService(intent)
        }
    }
}
