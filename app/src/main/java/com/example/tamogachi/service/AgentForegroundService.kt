package com.example.tamogachi.service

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
import androidx.core.content.ContextCompat
import com.example.tamogachi.MainActivity
import com.example.tamogachi.R
import com.example.tamogachi.agent.AgentRuntime
import com.example.tamogachi.agent.util.PetLogger
import java.util.concurrent.atomic.AtomicReference

/**
 * Foreground service hosting both:
 * 1. PetAgent's floating Tamagotchi overlay (Standby or Active mode)
 * 2. PetAgent's autonomous Phase 2 Perceive -> Think -> Act loop
 *
 * Notification actions keep **STOP** (during tasks) and **Hide Pet** (while overlay
 * is shown) reachable from any app via the notification shade.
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
            ACTION_SHOW_OVERLAY -> {
                promoteToForeground(
                    title = "PetAgent is watching",
                    detail = "Standby mode — tap character to talk or run a goal.",
                    isTaskRunning = AgentRuntime.loopState.value.isRunning,
                    isOverlayShown = true,
                    isLiveVoiceActive = AgentRuntime.voiceState.value.isLiveSessionActive
                )
                val shown = AgentRuntime.showOverlayInternal()
                if (!shown && !AgentRuntime.loopState.value.isRunning && !AgentRuntime.voiceState.value.isLiveSessionActive) {
                    stopForegroundAndSelf()
                } else {
                    refreshNotificationForCurrentState()
                }
                return START_NOT_STICKY
            }

            ACTION_HIDE_OVERLAY -> {
                AgentRuntime.hideOverlayInternal()
                if (!AgentRuntime.loopState.value.isRunning && !AgentRuntime.voiceState.value.isLiveSessionActive) {
                    stopForegroundAndSelf()
                } else {
                    refreshNotificationForCurrentState()
                }
                return START_NOT_STICKY
            }

            ACTION_START_LIVE_VOICE -> {
                promoteToForeground(
                    title = "PetAgent Live Voice",
                    detail = "Connecting Gemini Live voice companion...",
                    isTaskRunning = AgentRuntime.loopState.value.isRunning,
                    isOverlayShown = AgentRuntime.isOverlayVisible.value,
                    isLiveVoiceActive = true
                )
                AgentRuntime.startLiveVoiceInsideService()
                return START_NOT_STICKY
            }

            ACTION_STOP_LIVE_VOICE -> {
                AgentRuntime.stopLiveVoiceInternal()
                if (!AgentRuntime.loopState.value.isRunning && !AgentRuntime.isOverlayVisible.value) {
                    stopForegroundAndSelf()
                } else {
                    refreshNotificationForCurrentState()
                }
                return START_NOT_STICKY
            }

            ACTION_STOP -> {
                PetLogger.d("AgentForegroundService received ACTION_STOP")
                AgentRuntime.onForegroundStopRequested("Stopped from notification.")
                if (AgentRuntime.isOverlayVisible.value || AgentRuntime.voiceState.value.isLiveSessionActive) {
                    refreshNotificationForCurrentState()
                } else {
                    stopForegroundAndSelf()
                }
                return START_NOT_STICKY
            }

            ACTION_START -> {
                val goal = intent.getStringExtra(EXTRA_GOAL).orEmpty().trim()
                if (goal.isEmpty()) {
                    if (!AgentRuntime.isOverlayVisible.value && !AgentRuntime.voiceState.value.isLiveSessionActive) {
                        stopForegroundAndSelf()
                    }
                    return START_NOT_STICKY
                }
                promoteToForeground(
                    title = "PetAgent running",
                    detail = "Goal: $goal",
                    isTaskRunning = true,
                    isOverlayShown = AgentRuntime.isOverlayVisible.value,
                    isLiveVoiceActive = AgentRuntime.voiceState.value.isLiveSessionActive
                )
                AgentRuntime.runGoalInsideService(goal)
                return START_NOT_STICKY
            }

            else -> {
                if (!AgentRuntime.isOverlayVisible.value &&
                    !AgentRuntime.loopState.value.isRunning &&
                    !AgentRuntime.voiceState.value.isLiveSessionActive
                ) {
                    stopForegroundAndSelf()
                }
                return START_NOT_STICKY
            }
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        PetLogger.w("AgentForegroundService hit system timeout; stopping safely.")
        AgentRuntime.onForegroundStopRequested("Stopped due to system service timeout.")
        AgentRuntime.stopLiveVoiceInternal()
        AgentRuntime.hideOverlayInternal()
        stopForegroundAndSelf()
    }

    override fun onDestroy() {
        if (activeInstance.get() === this) {
            activeInstance.set(null)
        }
        AgentRuntime.stopLiveVoiceInternal()
        AgentRuntime.hideOverlayInternal()
        AgentRuntime.onForegroundServiceDestroyed()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    fun updateNotification(title: String, detail: String) {
        val notification = buildNotification(
            title = title,
            detail = detail,
            isTaskRunning = AgentRuntime.loopState.value.isRunning,
            isOverlayShown = AgentRuntime.isOverlayVisible.value,
            isLiveVoiceActive = AgentRuntime.voiceState.value.isLiveSessionActive
        )
        runCatching { notificationManager.notify(NOTIFICATION_ID, notification) }
    }

    fun refreshNotificationForCurrentState() {
        val running = AgentRuntime.loopState.value.isRunning
        val overlayShown = AgentRuntime.isOverlayVisible.value
        val liveActive = AgentRuntime.voiceState.value.isLiveSessionActive
        if (!running && !overlayShown && !liveActive) {
            stopForegroundAndSelf()
            return
        }
        val title = when {
            running -> "PetAgent running"
            liveActive -> "PetAgent Live (${AgentRuntime.voiceState.value.livePhase.label})"
            else -> "PetAgent is watching"
        }
        val detail = when {
            running -> AgentRuntime.loopState.value.statusMessage
            liveActive -> "Gemini Live voice session active."
            else -> "Standby mode — tap character to talk or give a goal."
        }
        updateNotification(title, detail)
    }

    fun onTaskLoopFinished() {
        if (AgentRuntime.isOverlayVisible.value || AgentRuntime.voiceState.value.isLiveSessionActive) {
            refreshNotificationForCurrentState()
        } else {
            stopForegroundAndSelf()
        }
    }

    fun onLiveSessionFinished() {
        if (AgentRuntime.isOverlayVisible.value || AgentRuntime.loopState.value.isRunning) {
            refreshNotificationForCurrentState()
        } else {
            stopForegroundAndSelf()
        }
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

    private fun promoteToForeground(
        title: String,
        detail: String,
        isTaskRunning: Boolean,
        isOverlayShown: Boolean,
        isLiveVoiceActive: Boolean
    ) {
        val notification = buildNotification(title, detail, isTaskRunning, isOverlayShown, isLiveVoiceActive)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val hasMic = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED

            val fgsTypes = if (hasMic) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            }

            try {
                startForeground(NOTIFICATION_ID, notification, fgsTypes)
            } catch (se: SecurityException) {
                PetLogger.w(
                    "startForeground with microphone type rejected (falling back to specialUse only)",
                    se
                )
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } catch (e: Exception) {
                PetLogger.w("startForeground failed with combined type; retrying specialUse", e)
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            }
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(
        title: String,
        detail: String,
        isTaskRunning: Boolean,
        isOverlayShown: Boolean,
        isLiveVoiceActive: Boolean
    ): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            REQ_OPEN_APP,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(detail)
            .setStyle(Notification.BigTextStyle().bigText(detail))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent)

        if (isTaskRunning) {
            val stopIntent = PendingIntent.getService(
                this,
                REQ_STOP,
                Intent(this, AgentForegroundService::class.java).apply {
                    action = ACTION_STOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(Notification.Action.Builder(null, "STOP", stopIntent).build())
        }

        if (isLiveVoiceActive) {
            val endLiveIntent = PendingIntent.getService(
                this,
                REQ_STOP_LIVE,
                Intent(this, AgentForegroundService::class.java).apply {
                    action = ACTION_STOP_LIVE_VOICE
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(Notification.Action.Builder(null, "End Live", endLiveIntent).build())
        }

        if (isOverlayShown) {
            val hideIntent = PendingIntent.getService(
                this,
                REQ_HIDE_OVERLAY,
                Intent(this, AgentForegroundService::class.java).apply {
                    action = ACTION_HIDE_OVERLAY
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(Notification.Action.Builder(null, "Hide Pet", hideIntent).build())
        }

        return builder.build()
    }

    private fun ensureNotificationChannel() {
        val existing = notificationManager.getNotificationChannel(CHANNEL_ID)
        if (existing != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "PetAgent Runner & Face",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Keeps the floating PetAgent face active and shows STOP / Live Voice / Hide Pet controls."
            setShowBadge(false)
        }
        notificationManager.createNotificationChannel(channel)
    }

    companion object {
        private const val CHANNEL_ID = "petagent_runner"
        private const val NOTIFICATION_ID = 4001
        private const val REQ_OPEN_APP = 100
        private const val REQ_STOP = 101
        private const val REQ_HIDE_OVERLAY = 102
        private const val REQ_STOP_LIVE = 103

        const val ACTION_START = "com.example.tamogachi.action.START_AGENT"
        const val ACTION_STOP = "com.example.tamogachi.action.STOP_AGENT"
        const val ACTION_SHOW_OVERLAY = "com.example.tamogachi.action.SHOW_OVERLAY"
        const val ACTION_HIDE_OVERLAY = "com.example.tamogachi.action.HIDE_OVERLAY"
        const val ACTION_START_LIVE_VOICE = "com.example.tamogachi.action.START_LIVE_VOICE"
        const val ACTION_STOP_LIVE_VOICE = "com.example.tamogachi.action.STOP_LIVE_VOICE"
        const val EXTRA_GOAL = "extra_goal"

        private val activeInstance = AtomicReference<AgentForegroundService?>(null)

        fun current(): AgentForegroundService? = activeInstance.get()

        fun startTask(context: Context, goal: String) {
            val intent = Intent(context, AgentForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_GOAL, goal)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun startLiveVoice(context: Context) {
            val intent = Intent(context, AgentForegroundService::class.java).apply {
                action = ACTION_START_LIVE_VOICE
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stopLiveVoice(context: Context) {
            val currentService = activeInstance.get()
            if (currentService != null) {
                val intent = Intent(context, AgentForegroundService::class.java).apply {
                    action = ACTION_STOP_LIVE_VOICE
                }
                currentService.onStartCommand(intent, 0, 0)
            }
        }

        fun showOverlay(context: Context) {
            val intent = Intent(context, AgentForegroundService::class.java).apply {
                action = ACTION_SHOW_OVERLAY
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun hideOverlay(context: Context) {
            val currentService = activeInstance.get()
            if (currentService != null) {
                val intent = Intent(context, AgentForegroundService::class.java).apply {
                    action = ACTION_HIDE_OVERLAY
                }
                currentService.onStartCommand(intent, 0, 0)
            }
        }

        fun stopTask(context: Context) {
            val currentService = activeInstance.get()
            if (currentService != null) {
                val intent = Intent(context, AgentForegroundService::class.java).apply {
                    action = ACTION_STOP
                }
                currentService.onStartCommand(intent, 0, 0)
            }
        }
    }
}
