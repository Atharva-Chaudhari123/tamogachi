package com.example.tamogachi.overlay

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import com.example.tamogachi.MainActivity
import com.example.tamogachi.agent.AgentRuntime
import com.example.tamogachi.agent.config.AgentSettingsRepository
import com.example.tamogachi.agent.config.OverlayPosition
import com.example.tamogachi.agent.loop.AgentLoopPhase
import com.example.tamogachi.agent.loop.AgentLoopState
import com.example.tamogachi.agent.pet.PetRepository
import com.example.tamogachi.agent.util.PetLogger
import com.example.tamogachi.agent.voice.VoiceUiState
import com.example.tamogachi.avatar.AvatarExpression
import com.example.tamogachi.avatar.AvatarStateMapper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds

/**
 * Manages the floating Tamagotchi [ComposeView] inside [WindowManager].
 */
class FloatingOverlayManager(
    private val appContext: Context,
    private val settingsRepository: AgentSettingsRepository,
    private val petRepository: PetRepository,
    private val loopStateFlow: StateFlow<AgentLoopState>,
    private val voiceStateFlow: StateFlow<VoiceUiState>,
    private val previewOverrideFlow: StateFlow<AvatarExpression?>,
    private val onStartGoal: (String) -> Unit,
    private val onStopTask: () -> Unit,
    private val onApproveConfirmation: () -> Unit,
    private val onDenyConfirmation: () -> Unit,
    private val onHideRequested: () -> Unit,
    private val onMicTap: () -> Unit,
    private val onCancelPendingSpokenTask: () -> Unit,
    private val onStopSpeaking: () -> Unit,
    private val onGrantMicPermission: () -> Unit
) {
    private val windowManager = appContext.getSystemService(WindowManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _isVisible = MutableStateFlow(false)
    val isVisible: StateFlow<Boolean> = _isVisible.asStateFlow()

    private val panelMode = MutableStateFlow(OverlayPanelMode.COLLAPSED)
    private val isSleeping = MutableStateFlow(false)
    private val postTaskHoldActive = MutableStateFlow(false)
    private val confirmationSecondsRemaining = MutableStateFlow<Int?>(null)

    private var composeView: ComposeView? = null
    private var lifecycleOwner: OverlayLifecycleOwner? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var snapAnimator: ValueAnimator? = null
    private var watcherJob: Job? = null
    private var postTaskHoldJob: Job? = null
    private var confirmationTimerJob: Job? = null

    private var collapsedX: Int = 0
    private var collapsedY: Int = 280
    private var isSnappedRight: Boolean = true
    private var lastActivityMs: Long = System.currentTimeMillis()
    private var temporarilyNonTouchable = false

    fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(appContext)

    fun show(): Boolean {
        if (!canDrawOverlays()) {
            PetLogger.w("Cannot show overlay: SYSTEM_ALERT_WINDOW permission not granted.")
            return false
        }
        if (_isVisible.value && composeView != null) {
            return true
        }

        val safeBounds = getSafeDisplayBounds()
        val blobSizePx = dpToPx(BLOB_SIZE_DP)
        val saved = settingsRepository.loadOverlayPosition()
        if (saved != null) {
            isSnappedRight = saved.isSnappedRight
            collapsedX = if (saved.isSnappedRight) {
                safeBounds.right - blobSizePx
            } else {
                safeBounds.left
            }
            collapsedY = saved.y.coerceIn(
                safeBounds.top,
                (safeBounds.bottom - blobSizePx).coerceAtLeast(safeBounds.top)
            )
        } else {
            isSnappedRight = true
            collapsedX = safeBounds.right - blobSizePx
            collapsedY = (safeBounds.top + safeBounds.height() / 3).coerceAtMost(
                (safeBounds.bottom - blobSizePx).coerceAtLeast(safeBounds.top)
            )
        }

        val owner = OverlayLifecycleOwner()
        val view = ComposeView(appContext).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            owner.attachToView(this)
            setContent {
                val mode by panelMode.collectAsState()
                val loop by loopStateFlow.collectAsState()
                val voice by voiceStateFlow.collectAsState()
                val pet by petRepository.stats.collectAsState()
                val sleeping by isSleeping.collectAsState()
                val postHold by postTaskHoldActive.collectAsState()
                val overrideExpr by previewOverrideFlow.collectAsState()
                val remainingSecs by confirmationSecondsRemaining.collectAsState()

                val expression = AvatarStateMapper.resolveExpression(
                    loopState = loop,
                    isSleeping = sleeping,
                    postTaskHoldActive = postHold,
                    previewOverride = overrideExpr,
                    isSpeaking = voice.isSpeaking,
                    isListening = voice.isListening,
                    isRouting = voice.isRouting ||
                        voice.livePhase == com.example.tamogachi.agent.voice.LiveSessionPhase.CONNECTING ||
                        voice.livePhase == com.example.tamogachi.agent.voice.LiveSessionPhase.THINKING ||
                        voice.livePhase == com.example.tamogachi.agent.voice.LiveSessionPhase.RECONNECTING,
                    isExecutingLiveTool = voice.activeToolName != null,
                    hasVoiceError = !voice.voiceError.isNullOrBlank(),
                    chatEmotion = voice.lastChatEmotion
                )

                FloatingOverlayContent(
                    panelMode = mode,
                    expression = expression,
                    loopState = loop,
                    voiceState = voice,
                    petStats = pet,
                    hasMicPermission = AgentRuntime.hasRecordAudioPermission(appContext),
                    confirmationSecondsRemaining = remainingSecs,
                    onBlobTap = ::handleBlobTap,
                    onBlobLongPress = ::handleBlobLongPress,
                    onDragStart = ::handleDragStart,
                    onDragByRawDelta = ::handleDragDelta,
                    onDragEnd = ::handleDragEnd,
                    onStartGoal = { goal ->
                        wakeUp()
                        setPanelMode(OverlayPanelMode.COLLAPSED)
                        onStartGoal(goal)
                    },
                    onStopTask = {
                        wakeUp()
                        onStopTask()
                    },
                    onApproveConfirmation = {
                        wakeUp()
                        setPanelMode(OverlayPanelMode.COLLAPSED)
                        onApproveConfirmation()
                    },
                    onDenyConfirmation = {
                        wakeUp()
                        setPanelMode(OverlayPanelMode.COLLAPSED)
                        onDenyConfirmation()
                    },
                    onMicTap = {
                        wakeUp()
                        onMicTap()
                    },
                    onCancelPendingSpokenTask = {
                        wakeUp()
                        onCancelPendingSpokenTask()
                    },
                    onStopSpeaking = {
                        wakeUp()
                        onStopSpeaking()
                    },
                    onGrantMicPermission = {
                        wakeUp()
                        setPanelMode(OverlayPanelMode.COLLAPSED)
                        onGrantMicPermission()
                    },
                    onCollapse = {
                        wakeUp()
                        setPanelMode(OverlayPanelMode.COLLAPSED)
                    },
                    onHideOverlay = {
                        onHideRequested()
                    },
                    onOpenMainApp = {
                        wakeUp()
                        setPanelMode(OverlayPanelMode.COLLAPSED)
                        openMainApp()
                    }
                )
            }
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            buildFlags(focusable = false, nonTouchable = false),
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = collapsedX
            y = collapsedY
        }

        return try {
            owner.onCreateAndResume()
            windowManager.addView(view, params)
            lifecycleOwner = owner
            composeView = view
            layoutParams = params
            panelMode.value = OverlayPanelMode.COLLAPSED
            _isVisible.value = true
            wakeUp()
            startStateWatcher()
            true
        } catch (e: Exception) {
            PetLogger.e("Failed to add floating overlay view", e)
            runCatching { owner.onDestroy() }
            false
        }
    }

    fun hide() {
        watcherJob?.cancel()
        watcherJob = null
        postTaskHoldJob?.cancel()
        postTaskHoldJob = null
        confirmationTimerJob?.cancel()
        confirmationTimerJob = null
        snapAnimator?.cancel()
        snapAnimator = null

        val view = composeView
        val owner = lifecycleOwner
        composeView = null
        lifecycleOwner = null
        layoutParams = null
        temporarilyNonTouchable = false
        _isVisible.value = false
        panelMode.value = OverlayPanelMode.COLLAPSED

        if (view != null) {
            runCatching { windowManager.removeViewImmediate(view) }
        }
        owner?.onDestroy()
    }

    suspend fun <T> withTouchPassthrough(block: suspend () -> T): T {
        if (!_isVisible.value || composeView == null) {
            return block()
        }
        withContext(Dispatchers.Main.immediate) {
            setTouchPassthrough(true)
        }
        return try {
            block()
        } finally {
            withContext(Dispatchers.Main.immediate) {
                setTouchPassthrough(false)
            }
        }
    }

    suspend fun <T> withHiddenForScreenshot(block: suspend () -> T): T {
        if (!_isVisible.value || composeView == null) {
            return block()
        }
        withContext(Dispatchers.Main.immediate) {
            composeView?.visibility = View.INVISIBLE
        }
        delay(45.milliseconds)
        return try {
            block()
        } finally {
            withContext(Dispatchers.Main.immediate) {
                composeView?.visibility = View.VISIBLE
            }
        }
    }

    private fun setTouchPassthrough(nonTouchable: Boolean) {
        temporarilyNonTouchable = nonTouchable
        val view = composeView ?: return
        val params = layoutParams ?: return
        val focusable = shouldBeFocusable(panelMode.value, loopStateFlow.value, voiceStateFlow.value) && !nonTouchable
        params.flags = buildFlags(focusable = focusable, nonTouchable = nonTouchable)
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    private fun handleBlobTap() {
        wakeUp()
        // If pet is speaking, tapping the character stops speech immediately.
        if (voiceStateFlow.value.isSpeaking) {
            onStopSpeaking()
            return
        }
        val loop = loopStateFlow.value
        if (!loop.isRunning) {
            petRepository.recordUserInteraction()
        }
        val nextMode = when (panelMode.value) {
            OverlayPanelMode.COLLAPSED -> OverlayPanelMode.EXPANDED_PANEL
            OverlayPanelMode.EXPANDED_PANEL,
            OverlayPanelMode.LONG_PRESS_MENU -> OverlayPanelMode.COLLAPSED
        }
        setPanelMode(nextMode)
    }

    private fun handleBlobLongPress() {
        wakeUp()
        if (voiceStateFlow.value.isSpeaking) {
            onStopSpeaking()
        }
        setPanelMode(OverlayPanelMode.LONG_PRESS_MENU)
    }

    private fun handleDragStart() {
        snapAnimator?.cancel()
        wakeUp()
    }

    private fun handleDragDelta(dx: Float, dy: Float) {
        val view = composeView ?: return
        val params = layoutParams ?: return
        val safe = getSafeDisplayBounds()
        val viewW = view.width.takeIf { it > 0 } ?: dpToPx(BLOB_SIZE_DP)
        val viewH = view.height.takeIf { it > 0 } ?: dpToPx(BLOB_SIZE_DP)

        val nextX = (params.x + dx.roundToInt())
            .coerceIn(safe.left, (safe.right - viewW).coerceAtLeast(safe.left))
        val nextY = (params.y + dy.roundToInt())
            .coerceIn(safe.top, (safe.bottom - viewH).coerceAtLeast(safe.top))

        params.x = nextX
        params.y = nextY
        collapsedX = nextX
        collapsedY = nextY
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    private fun handleDragEnd() {
        val view = composeView ?: return
        val params = layoutParams ?: return
        val safe = getSafeDisplayBounds()
        val viewW = view.width.takeIf { it > 0 } ?: dpToPx(BLOB_SIZE_DP)
        val centerX = params.x + viewW / 2
        val snapRight = centerX >= (safe.left + safe.right) / 2
        val targetX = if (snapRight) {
            (safe.right - viewW).coerceAtLeast(safe.left)
        } else {
            safe.left
        }
        isSnappedRight = snapRight

        snapAnimator?.cancel()
        val startX = params.x
        snapAnimator = ValueAnimator.ofInt(startX, targetX).apply {
            duration = 180L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val curX = anim.animatedValue as Int
                params.x = curX
                collapsedX = curX
                runCatching { windowManager.updateViewLayout(view, params) }
            }
            start()
        }
        collapsedY = params.y
        settingsRepository.saveOverlayPosition(
            OverlayPosition(x = targetX, y = params.y, isSnappedRight = snapRight)
        )
    }

    private fun setPanelMode(mode: OverlayPanelMode) {
        panelMode.value = mode
        val view = composeView ?: return
        val params = layoutParams ?: return
        val safe = getSafeDisplayBounds()

        when (mode) {
            OverlayPanelMode.COLLAPSED -> {
                params.x = collapsedX
                params.y = collapsedY
            }
            OverlayPanelMode.LONG_PRESS_MENU -> {
                val menuW = dpToPx(210)
                val menuH = dpToPx(200)
                params.x = collapsedX.coerceIn(safe.left, (safe.right - menuW).coerceAtLeast(safe.left))
                params.y = collapsedY.coerceIn(safe.top, (safe.bottom - menuH).coerceAtLeast(safe.top))
            }
            OverlayPanelMode.EXPANDED_PANEL -> {
                val panelW = dpToPx(308)
                val panelH = dpToPx(360)
                params.x = collapsedX.coerceIn(safe.left, (safe.right - panelW).coerceAtLeast(safe.left))
                params.y = collapsedY.coerceIn(safe.top, (safe.bottom - panelH).coerceAtLeast(safe.top))
            }
        }

        val focusable = shouldBeFocusable(mode, loopStateFlow.value, voiceStateFlow.value) && !temporarilyNonTouchable
        params.flags = buildFlags(focusable = focusable, nonTouchable = temporarilyNonTouchable)
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    private fun shouldBeFocusable(
        mode: OverlayPanelMode,
        loopState: AgentLoopState,
        voiceState: VoiceUiState
    ): Boolean {
        return mode == OverlayPanelMode.EXPANDED_PANEL &&
            !loopState.isRunning &&
            !voiceState.isListening &&
            !voiceState.isRouting &&
            voiceState.pendingSpokenTask == null
    }

    private fun startStateWatcher() {
        watcherJob?.cancel()
        watcherJob = scope.launch {
            var prevPhase = loopStateFlow.value.phase

            launch {
                loopStateFlow.collect { state ->
                    val newPhase = state.phase
                    if (newPhase != prevPhase) {
                        onPhaseTransition(prevPhase, newPhase)
                        prevPhase = newPhase
                    }
                    syncFocusability()
                }
            }

            launch {
                voiceStateFlow.collect { voice ->
                    if (voice.isListening || voice.isSpeaking || voice.isRouting || voice.pendingSpokenTask != null) {
                        wakeUp()
                    }
                    if ((voice.pendingSpokenTask != null || !voice.voiceError.isNullOrBlank()) &&
                        panelMode.value == OverlayPanelMode.COLLAPSED
                    ) {
                        setPanelMode(OverlayPanelMode.EXPANDED_PANEL)
                    }
                    syncFocusability()
                }
            }

            var tickCount = 0
            while (true) {
                delay(10_000L.milliseconds)
                tickCount++
                val voice = voiceStateFlow.value
                val busy = loopStateFlow.value.isRunning ||
                    voice.isListening ||
                    voice.isSpeaking ||
                    voice.isRouting ||
                    voice.pendingSpokenTask != null
                if (busy) {
                    wakeUp()
                } else {
                    val idleForMs = System.currentTimeMillis() - lastActivityMs
                    if (idleForMs >= INACTIVITY_SLEEP_MS && !isSleeping.value) {
                        isSleeping.value = true
                    }
                }
                if (tickCount % 6 == 0) {
                    petRepository.applyPassiveTick(isAgentRunning = busy)
                }
            }
        }
    }

    private fun syncFocusability() {
        if (panelMode.value == OverlayPanelMode.EXPANDED_PANEL && !temporarilyNonTouchable) {
            val view = composeView ?: return
            val params = layoutParams ?: return
            val wantFocus = shouldBeFocusable(panelMode.value, loopStateFlow.value, voiceStateFlow.value)
            val desired = buildFlags(focusable = wantFocus, nonTouchable = false)
            if (params.flags != desired) {
                params.flags = desired
                runCatching { windowManager.updateViewLayout(view, params) }
            }
        }
    }

    private fun onPhaseTransition(oldPhase: AgentLoopPhase, newPhase: AgentLoopPhase) {
        wakeUp()

        if (newPhase == AgentLoopPhase.WAITING_CONFIRMATION) {
            triggerShortVibration()
            setPanelMode(OverlayPanelMode.EXPANDED_PANEL)
            startConfirmationCountdown()
        } else if (oldPhase == AgentLoopPhase.WAITING_CONFIRMATION) {
            confirmationTimerJob?.cancel()
            confirmationTimerJob = null
            confirmationSecondsRemaining.value = null
            if (panelMode.value == OverlayPanelMode.EXPANDED_PANEL && loopStateFlow.value.isRunning) {
                setPanelMode(OverlayPanelMode.COLLAPSED)
            }
        }

        if (newPhase == AgentLoopPhase.DONE || newPhase == AgentLoopPhase.FAILED) {
            postTaskHoldJob?.cancel()
            postTaskHoldActive.value = true
            postTaskHoldJob = scope.launch {
                delay(POST_TASK_HOLD_MS.milliseconds)
                postTaskHoldActive.value = false
            }
        } else if (newPhase != AgentLoopPhase.IDLE && newPhase != AgentLoopPhase.STOPPED) {
            postTaskHoldJob?.cancel()
            postTaskHoldActive.value = false
        }
    }

    private fun startConfirmationCountdown() {
        confirmationTimerJob?.cancel()
        val total = settingsRepository.currentSettings().confirmationTimeoutSeconds
        confirmationTimerJob = scope.launch {
            for (rem in total downTo 1) {
                confirmationSecondsRemaining.value = rem
                delay(1000L.milliseconds)
            }
            confirmationSecondsRemaining.value = 0
        }
    }

    private fun wakeUp() {
        lastActivityMs = System.currentTimeMillis()
        if (isSleeping.value) {
            isSleeping.value = false
        }
    }

    private fun openMainApp() {
        val intent = Intent(appContext, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        runCatching { appContext.startActivity(intent) }
    }

    @SuppressLint("MissingPermission")
    private fun triggerShortVibration() {
        runCatching {
            val effect = VibrationEffect.createOneShot(180L, VibrationEffect.DEFAULT_AMPLITUDE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = appContext.getSystemService(VibratorManager::class.java)
                vm?.defaultVibrator?.vibrate(effect)
            } else {
                @Suppress("DEPRECATION")
                val vibrator = appContext.getSystemService(Vibrator::class.java)
                vibrator?.vibrate(effect)
            }
        }
    }

    private fun buildFlags(focusable: Boolean, nonTouchable: Boolean): Int {
        var flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        if (!focusable) {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        if (nonTouchable) {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        return flags
    }

    private fun getSafeDisplayBounds(): Rect {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = windowManager.currentWindowMetrics
            val bounds = Rect(metrics.bounds)
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            Rect(
                bounds.left + insets.left,
                bounds.top + insets.top,
                bounds.right - insets.right,
                bounds.bottom - insets.bottom
            )
        } else {
            @Suppress("DEPRECATION")
            val dm = appContext.resources.displayMetrics
            val statusTop = dpToPx(28)
            val navBottom = dpToPx(48)
            Rect(0, statusTop, dm.widthPixels, (dm.heightPixels - navBottom).coerceAtLeast(statusTop + 100))
        }
    }

    private fun dpToPx(dp: Int): Int =
        (dp * appContext.resources.displayMetrics.density).roundToInt()

    private companion object {
        const val BLOB_SIZE_DP = 76
        const val INACTIVITY_SLEEP_MS = 60_000L
        const val POST_TASK_HOLD_MS = 4500L
    }
}
