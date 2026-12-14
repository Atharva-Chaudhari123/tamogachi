package com.example.tamogachi.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import com.example.tamogachi.MainActivity
import com.example.tamogachi.R
import com.example.tamogachi.agent.AgentRuntime
import com.example.tamogachi.agent.util.PetLogger
import java.util.concurrent.atomic.AtomicReference

/**
 * Foreground service hosting PetAgent's autonomous Phase 2 loop.
 *
 * Running inside a foreground service (type `specialUse` on Android 14+):
 * - Keeps the Perceive -> Think -> Act loop alive when PetAgent switches to other apps.
 * - Shows a persistent notification with a **STOP** action reachable from any app.
 * - Can bring [MainActivity] back to the foreground when user confirmation is needed.
 */
class AgentForegroundService : Service() {

    private lateinit var notificationManager: NotificationManager

    override fun onCreate() {
        super.onCreate()
        activeInstance.set(this)
        AgentRuntime.ensureInitialized(applicationContext)
        notificationManager = getSystemService(NotificationManager::class.java)
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                PetLogger.d("AgentForegroundService received ACTION_STOP")
                AgentRuntime.onForegroundStopRequested("Stopped from notification.")
                stopForegroundAndSelf()
                return START_NOT_STICKY
            }

            ACTION_START -> {
                val goal = intent.getStringExtra(EXTRA_GOAL).orEmpty().trim()
                if (goal.isEmpty()) {
                    stopForegroundAndSelf()
                    return START_NOT_STICKY
                }
                promoteToForeground(
                    title = "PetAgent running",
                    detail = "Goal: $goal"
                )
                AgentRuntime.runGoalInsideService(goal)
                return START_NOT_STICKY
            }

            else -> {
                stopForegroundAndSelf()
                return START_NOT_STICKY
            }
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        PetLogger.w("AgentForegroundService hit system timeout; stopping safely.")
        AgentRuntime.onForegroundStopRequested("Stopped due to system service timeout.")
        stopForegroundAndSelf()
    }

    override fun onDestroy() {
        if (activeInstance.get() === this) {
            activeInstance.set(null)
        }
        AgentRuntime.onForegroundServiceDestroyed()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    fun updateNotification(title: String, detail: String) {
        val notification = buildNotification(title, detail)
        runCatching { notificationManager.notify(NOTIFICATION_ID, notification) }
    }

    fun bringAppToForeground() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        runCatching { startActivity(intent) }
            .onFailure { e -> PetLogger.w("Could not bring MainActivity to foreground", e) }
    }

    fun stopForegroundAndSelf() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun promoteToForeground(title: String, detail: String) {
        val notification = buildNotification(title, detail)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(title: String, detail: String): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            REQ_OPEN_APP,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this,
            REQ_STOP,
            Intent(this, AgentForegroundService::class.java).apply {
                action = ACTION_STOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopAction = Notification.Action.Builder(
            null,
            "STOP",
            stopIntent
        ).build()

        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(detail)
            .setStyle(Notification.BigTextStyle().bigText(detail))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent)
            .addAction(stopAction)
            .build()
    }

    private fun ensureNotificationChannel() {
        val existing = notificationManager.getNotificationChannel(CHANNEL_ID)
        if (existing != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "PetAgent Autonomous Runner",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Shows live task progress and an always-reachable STOP button."
            setShowBadge(false)
        }
        notificationManager.createNotificationChannel(channel)
    }

    companion object {
        private const val CHANNEL_ID = "petagent_runner"
        private const val NOTIFICATION_ID = 4001
        private const val REQ_OPEN_APP = 100
        private const val REQ_STOP = 101

        const val ACTION_START = "com.example.tamogachi.action.START_AGENT"
        const val ACTION_STOP = "com.example.tamogachi.action.STOP_AGENT"
        const val EXTRA_GOAL = "extra_goal"

        private val activeInstance = AtomicReference<AgentForegroundService?>(null)

        fun current(): AgentForegroundService? = activeInstance.get()

        fun start(context: Context, goal: String) {
            val intent = Intent(context, AgentForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_GOAL, goal)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val currentService = activeInstance.get()
            if (currentService != null) {
                currentService.stopForegroundAndSelf()
            } else {
                runCatching {
                    context.stopService(Intent(context, AgentForegroundService::class.java))
                }
            }
        }
    }
}
