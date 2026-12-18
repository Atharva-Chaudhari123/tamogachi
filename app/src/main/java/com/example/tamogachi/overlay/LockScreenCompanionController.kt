package com.example.tamogachi.overlay

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.tamogachi.agent.config.AgentSettingsRepository
import com.example.tamogachi.agent.pet.PetRepository
import com.example.tamogachi.agent.util.PetLogger
import com.example.tamogachi.avatar.AvatarExpression
import com.example.tamogachi.avatar.LockScreenContext
import com.example.tamogachi.avatar.LockScreenSkit
import com.example.tamogachi.avatar.LockScreenSkitSelector
import com.example.tamogachi.avatar.TamagotchiCharacter
import com.example.tamogachi.avatar.rememberAvatarRenderParams
import com.example.tamogachi.service.PetNotificationListenerService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Calendar
import kotlin.math.sqrt
import kotlin.time.Duration.Companion.milliseconds

data class LockScreenShowcaseState(
    val isVisible: Boolean = false,
    val isMotionPaused: Boolean = false,
    val activeSkit: LockScreenSkit? = null
)

/**
 * Manages Lock Screen Companion Mode:
 * - Reacts cleanly to `ACTION_SCREEN_ON`, `ACTION_SCREEN_OFF`, `ACTION_USER_PRESENT`,
 *   charging/battery changes, lockscreen notification arrivals, and pick-up shake events.
 * - Renders via [PetAccessibilityService]'s `TYPE_ACCESSIBILITY_OVERLAY` (non-focusable,
 *   non-touchable, anchored clear of biometric/PIN pads), with an optional `showWhenLocked`
 *   transparent fallback Activity toggle for strict OEM Keyguards like One UI.
 * - Immediately pauses animations, timers, and accelerometer listeners on `ACTION_SCREEN_OFF`.
 */
class LockScreenCompanionController(
    private val appContext: Context,
    private val settingsRepository: AgentSettingsRepository,
    private val petRepository: PetRepository,
    private val accessibilityServiceProvider: () -> AccessibilityService?,
    private val onPlayLockScreenSkitSfx: (LockScreenSkit) -> Unit = {}
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val keyguardManager = appContext.getSystemService(KeyguardManager::class.java)
    private val powerManager = appContext.getSystemService(PowerManager::class.java)
    private val sensorManager = appContext.getSystemService(SensorManager::class.java)

    private val _showcaseState = MutableStateFlow(LockScreenShowcaseState())
    val showcaseState: StateFlow<LockScreenShowcaseState> = _showcaseState.asStateFlow()

    private val _isOnLockScreen = MutableStateFlow(false)
    val isOnLockScreen: StateFlow<Boolean> = _isOnLockScreen.asStateFlow()

    private val _isScreenOn = MutableStateFlow(powerManager?.isInteractive ?: true)
    val isScreenOn: StateFlow<Boolean> = _isScreenOn.asStateFlow()

    private var registered = false
    private var tickJob: Job? = null
    private var notifJob: Job? = null
    private var previewJob: Job? = null
    private var unlockFinishJob: Job? = null

    private var overlayView: ComposeView? = null
    private var overlayLifecycle: OverlayLifecycleOwner? = null
    private var overlayWindowManager: WindowManager? = null

    private var wakeTimestampMs: Long = System.currentTimeMillis()
    private var lastTouchTimestampMs: Long = System.currentTimeMillis()
    private var pluggedInUntilMs: Long = 0L
    private var shakeUntilMs: Long = 0L
    private var notifArrivedUntilMs: Long = 0L
    private var unlockUntilMs: Long = 0L
    private var isCharging: Boolean = false
    private var batteryPct: Int = 100
    private var lastAnnouncedSkit: LockScreenSkit? = null
    private var shakeListenerRegistered = false

    private val accelListener = object : SensorEventListener {
        private var lastMag = SensorManager.GRAVITY_EARTH
        private var lastShakeAtMs = 0L

        override fun onSensorChanged(event: SensorEvent) {
            if (event.sensor.type != Sensor.TYPE_ACCELEROMETER) return
            val x = event.values[0]
            val y = event.values[1]
            val z = event.values[2]
            val mag = sqrt(x * x + y * y + z * z)
            val delta = kotlin.math.abs(mag - lastMag)
            lastMag = mag
            val now = System.currentTimeMillis()
            if (delta > 4.2f && now - lastShakeAtMs > 1_800L) {
                lastShakeAtMs = now
                shakeUntilMs = now + 2_600L
                refreshSkitStateNow()
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            val now = System.currentTimeMillis()
            when (action) {
                Intent.ACTION_SCREEN_ON -> {
                    _isScreenOn.value = true
                    _isOnLockScreen.value = keyguardManager?.isKeyguardLocked == true
                    wakeTimestampMs = now
                    lastTouchTimestampMs = now
                    updateActiveState()
                }
                Intent.ACTION_SCREEN_OFF -> {
                    _isScreenOn.value = false
                    _isOnLockScreen.value = true
                    pauseForScreenOff()
                }
                Intent.ACTION_USER_PRESENT -> {
                    _isScreenOn.value = true
                    _isOnLockScreen.value = false
                    handleUserUnlocked()
                }
                Intent.ACTION_POWER_CONNECTED -> {
                    isCharging = true
                    pluggedInUntilMs = now + 3_200L
                    refreshSkitStateNow()
                }
                Intent.ACTION_POWER_DISCONNECTED -> {
                    isCharging = false
                    pluggedInUntilMs = 0L
                    refreshSkitStateNow()
                }
                Intent.ACTION_BATTERY_CHANGED -> {
                    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
                    if (level >= 0 && scale > 0) {
                        batteryPct = ((level * 100f) / scale).toInt().coerceIn(0, 100)
                    }
                    val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                    isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                        status == BatteryManager.BATTERY_STATUS_FULL
                }
            }
        }
    }

    fun start() {
        if (registered) {
            syncBatteryFromSticky()
            updateActiveState()
            return
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        }
        ContextCompat.registerReceiver(
            appContext,
            systemReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        registered = true
        syncBatteryFromSticky()

        notifJob?.cancel()
        notifJob = scope.launch {
            var first = true
            PetNotificationListenerService.notificationArrivalPulse.collect {
                if (first) {
                    first = false
                    return@collect
                }
                if (_isScreenOn.value && _isOnLockScreen.value) {
                    notifArrivedUntilMs = System.currentTimeMillis() + 3_200L
                    refreshSkitStateNow()
                }
            }
        }

        _isScreenOn.value = powerManager?.isInteractive ?: true
        _isOnLockScreen.value = keyguardManager?.isKeyguardLocked == true
        updateActiveState()
    }

    fun stop() {
        tickJob?.cancel()
        tickJob = null
        notifJob?.cancel()
        notifJob = null
        previewJob?.cancel()
        previewJob = null
        unlockFinishJob?.cancel()
        unlockFinishJob = null
        unregisterShakeSensor()
        detachAccessibilityOverlay()
        LockScreenCompanionActivity.closeIfShowing()
        if (registered) {
            runCatching { appContext.unregisterReceiver(systemReceiver) }
            registered = false
        }
        _showcaseState.value = LockScreenShowcaseState()
    }

    fun onAccessibilityConnected() {
        updateActiveState()
    }

    fun onAccessibilityDisconnected() {
        detachAccessibilityOverlay()
    }

    fun triggerShowcasePreview() {
        previewJob?.cancel()
        previewJob = scope.launch {
            val sequence = listOf(
                LockScreenSkit.EDGE_PEEK_WAKE,
                LockScreenSkit.CLOCK_PERCH,
                LockScreenSkit.DRAMATIC_PIEN_PLEA,
                LockScreenSkit.CHARGING_POWER_UP,
                LockScreenSkit.SHAKE_STARTLE,
                LockScreenSkit.BEDTIME_MODE,
                LockScreenSkit.UNLOCK_CELEBRATION
            )
            attachOverlayIfNeeded(preferActivity = false)
            for (skit in sequence) {
                _showcaseState.value = LockScreenShowcaseState(
                    isVisible = true,
                    isMotionPaused = false,
                    activeSkit = skit
                )
                onPlayLockScreenSkitSfx(skit)
                delay(2_200.milliseconds)
            }
            _showcaseState.value = LockScreenShowcaseState(isVisible = false, isMotionPaused = false, activeSkit = null)
            updateActiveState()
        }
    }

    private fun pauseForScreenOff() {
        tickJob?.cancel()
        tickJob = null
        unregisterShakeSensor()
        _showcaseState.value = _showcaseState.value.copy(
            isMotionPaused = true
        )
        overlayView?.visibility = View.GONE
        LockScreenCompanionActivity.closeIfShowing()
    }

    private fun handleUserUnlocked() {
        unregisterShakeSensor()
        val settings = settingsRepository.currentSettings()
        if (!settings.lockScreenCompanionEnabled || overlayView == null && !LockScreenCompanionActivity.isActive()) {
            _showcaseState.value = LockScreenShowcaseState()
            detachAccessibilityOverlay()
            LockScreenCompanionActivity.closeIfShowing()
            return
        }
        unlockUntilMs = System.currentTimeMillis() + 650L
        _showcaseState.value = LockScreenShowcaseState(
            isVisible = true,
            isMotionPaused = false,
            activeSkit = LockScreenSkit.UNLOCK_CELEBRATION
        )
        onPlayLockScreenSkitSfx(LockScreenSkit.UNLOCK_CELEBRATION)
        unlockFinishJob?.cancel()
        unlockFinishJob = scope.launch {
            delay(650.milliseconds)
            tickJob?.cancel()
            tickJob = null
            _showcaseState.value = LockScreenShowcaseState()
            lastAnnouncedSkit = null
            detachAccessibilityOverlay()
            LockScreenCompanionActivity.closeIfShowing()
        }
    }

    private fun updateActiveState() {
        val settings = settingsRepository.currentSettings()
        val lockedAndAwake = settings.lockScreenCompanionEnabled &&
            _isScreenOn.value &&
            _isOnLockScreen.value
        if (!lockedAndAwake) {
            if (previewJob?.isActive != true && unlockFinishJob?.isActive != true) {
                tickJob?.cancel()
                tickJob = null
                unregisterShakeSensor()
                _showcaseState.value = LockScreenShowcaseState()
                lastAnnouncedSkit = null
                detachAccessibilityOverlay()
                LockScreenCompanionActivity.closeIfShowing()
            }
            return
        }

        registerShakeSensor()
        attachOverlayIfNeeded(preferActivity = settings.lockScreenActivityFallbackEnabled)
        startSkitTickerIfNeeded()
        refreshSkitStateNow()
    }

    private fun startSkitTickerIfNeeded() {
        if (tickJob?.isActive == true) return
        tickJob = scope.launch {
            while (_isScreenOn.value && _isOnLockScreen.value && settingsRepository.currentSettings().lockScreenCompanionEnabled) {
                refreshSkitStateNow()
                delay(450.milliseconds)
            }
        }
    }

    private fun refreshSkitStateNow() {
        if (previewJob?.isActive == true) return
        val now = System.currentTimeMillis()
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val skit = LockScreenSkitSelector.selectSkit(
            LockScreenContext(
                isScreenOn = _isScreenOn.value,
                isOnLockScreen = _isOnLockScreen.value,
                isCharging = isCharging,
                justPluggedIn = now < pluggedInUntilMs,
                batteryPct = batteryPct,
                hourOfDay24 = hour,
                msSinceWake = (now - wakeTimestampMs).coerceAtLeast(0L),
                msUntouched = (now - lastTouchTimestampMs).coerceAtLeast(0L),
                shakeDetected = now < shakeUntilMs,
                notificationArrived = now < notifArrivedUntilMs,
                justUnlocked = now < unlockUntilMs
            )
        )
        _showcaseState.value = LockScreenShowcaseState(
            isVisible = skit != null,
            isMotionPaused = !_isScreenOn.value,
            activeSkit = skit
        )
        if (skit != null && skit != lastAnnouncedSkit) {
            lastAnnouncedSkit = skit
            onPlayLockScreenSkitSfx(skit)
        }
    }

    @SuppressLint("InlinedApi")
    private fun attachOverlayIfNeeded(preferActivity: Boolean) {
        val service = accessibilityServiceProvider()
        if (preferActivity && !LockScreenCompanionActivity.isActive()) {
            LockScreenCompanionActivity.launch(appContext)
        }
        if (service == null) return
        if (overlayView != null) {
            overlayView?.visibility = View.VISIBLE
            return
        }

        val wm = service.getSystemService(WindowManager::class.java) ?: return
        val owner = OverlayLifecycleOwner()
        val view = ComposeView(service).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            owner.attachToView(this)
            setContent {
                LockScreenWeeptchiBadge(
                    showcaseStateFlow = showcaseState,
                    petRepository = petRepository
                )
            }
        }
        val params = WindowManager.LayoutParams(
            dpToPx(116),
            dpToPx(116),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dpToPx(14)
            y = dpToPx(84)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        try {
            owner.onCreateAndResume()
            wm.addView(view, params)
            overlayView = view
            overlayLifecycle = owner
            overlayWindowManager = wm
        } catch (e: Exception) {
            PetLogger.w("Could not attach lock screen accessibility overlay: ${e.message}")
            runCatching { owner.onDestroy() }
        }
    }

    private fun detachAccessibilityOverlay() {
        val view = overlayView
        val wm = overlayWindowManager
        if (view != null && wm != null) {
            runCatching { wm.removeViewImmediate(view) }
        }
        runCatching { overlayLifecycle?.onDestroy() }
        overlayView = null
        overlayLifecycle = null
        overlayWindowManager = null
    }

    private fun registerShakeSensor() {
        if (shakeListenerRegistered) return
        val accel = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        val ok = runCatching {
            sensorManager?.registerListener(accelListener, accel, SensorManager.SENSOR_DELAY_UI)
        }.getOrDefault(false)
        shakeListenerRegistered = (ok == true)
    }

    private fun unregisterShakeSensor() {
        if (!shakeListenerRegistered) return
        runCatching { sensorManager?.unregisterListener(accelListener) }
        shakeListenerRegistered = false
    }

    private fun syncBatteryFromSticky() {
        val sticky = runCatching {
            appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull() ?: return
        val level = sticky.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = sticky.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level >= 0 && scale > 0) {
            batteryPct = ((level * 100f) / scale).toInt().coerceIn(0, 100)
        }
        val status = sticky.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
    }

    private fun dpToPx(dp: Int): Int =
        (dp * appContext.resources.displayMetrics.density).toInt()
}

@Composable
internal fun LockScreenWeeptchiBadge(
    showcaseStateFlow: StateFlow<LockScreenShowcaseState>,
    petRepository: PetRepository
) {
    val state by showcaseStateFlow.collectAsState()
    val petStats by petRepository.stats.collectAsState()
    if (!state.isVisible) return

    val expr = when (state.activeSkit) {
        LockScreenSkit.BEDTIME_MODE -> AvatarExpression.SLEEPING
        LockScreenSkit.CHARGING_POWER_UP,
        LockScreenSkit.UNLOCK_CELEBRATION -> AvatarExpression.HAPPY
        LockScreenSkit.DRAMATIC_PIEN_PLEA,
        LockScreenSkit.LOW_BATTERY_DROOP -> AvatarExpression.SAD
        else -> AvatarExpression.IDLE
    }

    val params = rememberAvatarRenderParams(
        expression = expr,
        petStats = petStats,
        activeSkit = state.activeSkit,
        isMotionPaused = state.isMotionPaused
    )
    Box(modifier = Modifier.fillMaxSize()) {
        TamagotchiCharacter(
            params = params,
            modifier = Modifier.size(112.dp)
        )
    }
}
