package com.example.tamogachi.overlay

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Looper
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
import com.example.tamogachi.agent.voice.LiveSessionPhase
import com.example.tamogachi.agent.voice.VoiceUiState
import com.example.tamogachi.avatar.AvatarExpression
import com.example.tamogachi.avatar.AvatarStateMapper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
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
    private val petAnimationFlow: StateFlow<com.example.tamogachi.avatar.PetAnimationRequest?>,
    private val onStartGoal: (String) -> Unit,
    private val onStopTask: () -> Unit,
    private val onApproveConfirmation: () -> Unit,
    private val onDenyConfirmation: () -> Unit,
    private val onHideRequested: () -> Unit,
    private val onMicTap: () -> Unit,
    private val onCancelPendingSpokenTask: () -> Unit,
    private val onStopSpeaking: () -> Unit,
    private val onGrantMicPermission: () -> Unit,
    private val onToggleScreenShare: () -> Unit = {},
    private val onRefresh: () -> Unit = {},
    private val lastConversationActivityMsProvider: () -> Long = { System.currentTimeMillis() },
    private val onUserActivity: () -> Unit = {},
    private val onEnterBlindsEffect: () -> Unit = {},
    private val onExitBlindsEffect: () -> Unit = {},
    private val onAutoBlindsEntered: () -> Unit = {},
    private val onIdlePauseLive: () -> Unit = {},
    private val onIdleQuirkStarted: (com.example.tamogachi.avatar.IdleQuirk) -> Unit = {},
    private val onTapReaction: (Int) -> Unit = {}
) {
    private val windowManager = appContext.getSystemService(WindowManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _isVisible = MutableStateFlow(false)
    val isVisible: StateFlow<Boolean> = _isVisible.asStateFlow()

    private val _isBlindsActive = MutableStateFlow(false)
    val isBlindsActive: StateFlow<Boolean> = _isBlindsActive.asStateFlow()

    private val panelMode = MutableStateFlow(OverlayPanelMode.COLLAPSED)
    private val blindsMenuOpen = MutableStateFlow(false)
    private val isSleeping = MutableStateFlow(false)
    val sleepingState: StateFlow<Boolean> = isSleeping.asStateFlow()
    private val postTaskHoldActive = MutableStateFlow(false)
    private val confirmationSecondsRemaining = MutableStateFlow<Int?>(null)
    private val dragVelocityX = MutableStateFlow(0f)
    private val dragVelocityY = MutableStateFlow(0f)
    private val edgeSnapPulse = MutableStateFlow(0)
    private val tapCountPulse = MutableStateFlow(0)
    private val tapEscalationCount = MutableStateFlow(0)
    private var lastBlobTapMs: Long = 0L
    private var lastDragMoveMs: Long = 0L
    private var dragDecayJob: Job? = null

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
    private var hiddenUnderBlinds = false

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
                val petAnimation by petAnimationFlow.collectAsState()
                val remainingSecs by confirmationSecondsRemaining.collectAsState()
                val menuOpen by blindsMenuOpen.collectAsState()
                val vx by dragVelocityX.collectAsState()
                val vy by dragVelocityY.collectAsState()
                val snapPulse by edgeSnapPulse.collectAsState()
                val tPulse by tapCountPulse.collectAsState()
                val tTier by tapEscalationCount.collectAsState()

                val expression = AvatarStateMapper.resolveExpression(
                    loopState = loop,
                    isSleeping = sleeping,
                    postTaskHoldActive = postHold,
                    previewOverride = overrideExpr,
                    isSpeaking = voice.isSpeaking,
                    isListening = voice.isListening,
                    isRouting = voice.isRouting ||
                        voice.livePhase == LiveSessionPhase.CONNECTING ||
                        voice.livePhase == LiveSessionPhase.THINKING ||
                        voice.livePhase == LiveSessionPhase.RECONNECTING,
                    isExecutingLiveTool = voice.activeToolName != null,
                    hasVoiceError = !voice.voiceError.isNullOrBlank(),
                    chatEmotion = voice.lastChatEmotion
                )

                FloatingOverlayContent(
                    panelMode = mode,
                    expression = expression,
                    loopState = loop,
                    petAnimationRequest = petAnimation,
                    voiceState = voice,
                    petStats = pet,
                    hasMicPermission = AgentRuntime.hasRecordAudioPermission(appContext),
                    confirmationSecondsRemaining = remainingSecs,
                    blindsMenuOpen = menuOpen,
                    dragVelocityX = vx,
                    dragVelocityY = vy,
                    edgeSnapPulse = snapPulse,
                    tapCountPulse = tPulse,
                    tapEscalationCount = tTier,
                    onIdleQuirkStarted = onIdleQuirkStarted,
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
                        exitBlindsMode()
                        setPanelMode(OverlayPanelMode.COLLAPSED)
                        onGrantMicPermission()
                    },
                    onToggleScreenShare = {
                        wakeUp()
                        onToggleScreenShare()
                    },
                    onEnterBlinds = {
                        wakeUp()
                        enterBlindsMode()
                    },
                    onExitBlinds = {
                        wakeUp()
                        exitBlindsMode()
                    },
                    onDismissBlindsMenu = {
                        wakeUp()
                        blindsMenuOpen.value = false
                    },
                    onRefresh = {
                        wakeUp()
                        blindsMenuOpen.value = false
                        if (panelMode.value != OverlayPanelMode.BLINDS) {
                            setPanelMode(OverlayPanelMode.COLLAPSED)
                        }
                        onRefresh()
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
                        exitBlindsMode()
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
            buildFlags(focusable = false, nonTouchable = false, keepScreenOn = false),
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
            _isBlindsActive.value = false
            blindsMenuOpen.value = false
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
        _isBlindsActive.value = false
        blindsMenuOpen.value = false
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
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                if (_isVisible.value && !hiddenUnderBlinds) {
                    composeView?.visibility = View.VISIBLE
                }
            }
        }
    }

    fun ensureVisibleIfShown() {
        if (!_isVisible.value || hiddenUnderBlinds) return
        scope.launch(Dispatchers.Main.immediate) {
            if (_isVisible.value && !hiddenUnderBlinds) {
                composeView?.visibility = View.VISIBLE
            }
        }
    }

    fun syncExternalBlindsState(visible: Boolean) {
        _isBlindsActive.value = visible
        setHiddenUnderBlinds(visible)
    }

    private fun setHiddenUnderBlinds(hidden: Boolean) {
        hiddenUnderBlinds = hidden
        if (!_isVisible.value) return
        val runUpdate = {
            composeView?.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runUpdate()
        } else {
            scope.launch(Dispatchers.Main.immediate) { runUpdate() }
        }
    }

    fun enterBlindsMode(): Boolean {
        if (!_isVisible.value && !show()) {
            return false
        }
        _isBlindsActive.value = true
        setHiddenUnderBlinds(true)
        onEnterBlindsEffect()
        return true
    }

    fun exitBlindsMode(): Boolean {
        blindsMenuOpen.value = false
        _isBlindsActive.value = false
        setHiddenUnderBlinds(false)
        setPanelMode(OverlayPanelMode.COLLAPSED)
        onExitBlindsEffect()
        return true
    }

    private fun setTouchPassthrough(nonTouchable: Boolean) {
        temporarilyNonTouchable = nonTouchable
        val view = composeView ?: return
        val params = layoutParams ?: return
        val focusable = shouldBeFocusable(panelMode.value, loopStateFlow.value, voiceStateFlow.value) && !nonTouchable
        params.flags = buildFlags(
            focusable = focusable,
            nonTouchable = nonTouchable,
            keepScreenOn = panelMode.value == OverlayPanelMode.BLINDS
        )
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    private fun handleBlobTap() {
        wakeUp()
        val now = System.currentTimeMillis()
        val nextCount = if (now - lastBlobTapMs <= 1_250L) {
            (tapEscalationCount.value + 1).coerceAtMost(8)
        } else {
            1
        }
        lastBlobTapMs = now
        tapEscalationCount.value = nextCount
        tapCountPulse.value = tapCountPulse.value + 1
        onTapReaction(nextCount)

        val loop = loopStateFlow.value

        // If a sensitive action needs explicit physical approval, exit blinds and show approval card.
        if (loop.phase == AgentLoopPhase.WAITING_CONFIRMATION) {
            setPanelMode(OverlayPanelMode.EXPANDED_PANEL)
            return
        }

        // In Blinds (desk showpiece) mode: tapping connects Gemini Live WITHOUT closing Blinds!
        if (panelMode.value == OverlayPanelMode.BLINDS) {
            if (blindsMenuOpen.value) {
                blindsMenuOpen.value = false
                return
            }
            if (voiceStateFlow.value.isSpeaking) {
                onStopSpeaking()
                return
            }
            if (!loop.isRunning) {
                petRepository.recordUserInteraction()
            }
            onMicTap()
            return
        }

        // If any menu was open in Bubble mode, tapping collapses back to bubble.
        if (panelMode.value != OverlayPanelMode.COLLAPSED) {
            setPanelMode(OverlayPanelMode.COLLAPSED)
            return
        }

        // If pet is mid-speech, single tap interrupts/flushes audio immediately back to listening.
        if (voiceStateFlow.value.isSpeaking) {
            onStopSpeaking()
            return
        }

        // Direct Companion Mode: single tap toggles Gemini Live listening directly!
        if (!loop.isRunning) {
            petRepository.recordUserInteraction()
        }
        onMicTap()
    }

    private fun handleBlobLongPress() {
        wakeUp()
        if (panelMode.value == OverlayPanelMode.BLINDS) {
            blindsMenuOpen.value = true
            return
        }
        if (voiceStateFlow.value.isSpeaking) {
            onStopSpeaking()
        }
        setPanelMode(OverlayPanelMode.LONG_PRESS_MENU)
    }

    private fun handleDragStart() {
        snapAnimator?.cancel()
        dragDecayJob?.cancel()
        dragVelocityX.value = 0f
        dragVelocityY.value = 0f
        lastDragMoveMs = System.currentTimeMillis()
        wakeUp()
    }

    private fun handleDragDelta(dx: Float, dy: Float) {
        val view = composeView ?: return
        val params = layoutParams ?: return
        val safe = getSafeDisplayBounds()
        val viewW = view.width.takeIf { it > 0 } ?: dpToPx(BLOB_SIZE_DP)
        val viewH = view.height.takeIf { it > 0 } ?: dpToPx(BLOB_SIZE_DP)

        val now = System.currentTimeMillis()
        val dtSec = ((now - lastDragMoveMs).coerceIn(8L, 120L)) / 1000f
        lastDragMoveMs = now
        val instVx = (dx / dtSec).coerceIn(-1_200f, 1_200f)
        val instVy = (dy / dtSec).coerceIn(-1_200f, 1_200f)
        dragVelocityX.value = dragVelocityX.value * 0.45f + instVx * 0.55f
        dragVelocityY.value = dragVelocityY.value * 0.45f + instVy * 0.55f

        dragDecayJob?.cancel()
        dragDecayJob = scope.launch {
            delay(110.milliseconds)
            dragVelocityX.value = 0f
            dragVelocityY.value = 0f
        }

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
        dragDecayJob?.cancel()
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
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    dragVelocityX.value = 0f
                    dragVelocityY.value = 0f
                    edgeSnapPulse.value = edgeSnapPulse.value + 1
                }
            })
            start()
        }
        collapsedY = params.y
        settingsRepository.saveOverlayPosition(
            OverlayPosition(x = targetX, y = params.y, isSnappedRight = snapRight)
        )
    }

    private fun setPanelMode(mode: OverlayPanelMode) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            applyPanelModeOnMain(mode)
        } else {
            scope.launch(Dispatchers.Main.immediate) {
                applyPanelModeOnMain(mode)
            }
        }
    }

    private fun applyPanelModeOnMain(mode: OverlayPanelMode) {
        panelMode.value = mode
        _isBlindsActive.value = (mode == OverlayPanelMode.BLINDS)
        if (mode != OverlayPanelMode.BLINDS) {
            blindsMenuOpen.value = false
        }
        val view = composeView ?: return
        val params = layoutParams ?: return
        val safe = getSafeDisplayBounds()

        when (mode) {
            OverlayPanelMode.COLLAPSED -> {
                params.width = WindowManager.LayoutParams.WRAP_CONTENT
                params.height = WindowManager.LayoutParams.WRAP_CONTENT
                params.x = collapsedX
                params.y = collapsedY
            }
            OverlayPanelMode.BLINDS -> {
                params.width = WindowManager.LayoutParams.MATCH_PARENT
                params.height = WindowManager.LayoutParams.MATCH_PARENT
                params.x = 0
                params.y = 0
            }
            OverlayPanelMode.LONG_PRESS_MENU -> {
                params.width = WindowManager.LayoutParams.WRAP_CONTENT
                params.height = WindowManager.LayoutParams.WRAP_CONTENT
                val menuW = dpToPx(224)
                val menuH = dpToPx(310)
                params.x = collapsedX.coerceIn(safe.left, (safe.right - menuW).coerceAtLeast(safe.left))
                params.y = collapsedY.coerceIn(safe.top, (safe.bottom - menuH).coerceAtLeast(safe.top))
            }
            OverlayPanelMode.EXPANDED_PANEL -> {
                params.width = WindowManager.LayoutParams.WRAP_CONTENT
                params.height = WindowManager.LayoutParams.WRAP_CONTENT
                val panelW = dpToPx(300)
                val panelH = dpToPx(260)
                params.x = collapsedX.coerceIn(safe.left, (safe.right - panelW).coerceAtLeast(safe.left))
                params.y = collapsedY.coerceIn(safe.top, (safe.bottom - panelH).coerceAtLeast(safe.top))
            }
        }

        val focusable = shouldBeFocusable(mode, loopStateFlow.value, voiceStateFlow.value) && !temporarilyNonTouchable
        params.flags = buildFlags(
            focusable = focusable,
            nonTouchable = temporarilyNonTouchable,
            keepScreenOn = mode == OverlayPanelMode.BLINDS
        )
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    private fun shouldBeFocusable(
        mode: OverlayPanelMode,
        loopState: AgentLoopState,
        voiceState: VoiceUiState
    ): Boolean = false // No text field in overlay -> keep non-focusable so underlying app never loses focus.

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
                    if (voice.isSpeaking ||
                        voice.isRouting ||
                        voice.activeToolName != null ||
                        voice.livePhase == LiveSessionPhase.CONNECTING ||
                        voice.livePhase == LiveSessionPhase.THINKING ||
                        voice.livePhase == LiveSessionPhase.RECONNECTING ||
                        voice.pendingSpokenTask != null
                    ) {
                        wakeUp(notifyRuntime = false)
                    }
                    syncFocusability()
                }
            }

            var tickCount = 0
            while (true) {
                delay(5_000L.milliseconds)
                tickCount++
                val voice = voiceStateFlow.value
                val hasActiveWork = loopStateFlow.value.isRunning ||
                    voice.isSpeaking ||
                    voice.isScreenSharing ||
                    voice.activeToolName != null ||
                    voice.isRouting ||
                    voice.livePhase == LiveSessionPhase.CONNECTING ||
                    voice.livePhase == LiveSessionPhase.THINKING ||
                    voice.livePhase == LiveSessionPhase.RECONNECTING ||
                    voice.pendingSpokenTask != null
                if (hasActiveWork) {
                    wakeUp(notifyRuntime = false)
                } else {
                    val lastActivity = maxOf(lastActivityMs, lastConversationActivityMsProvider())
                    val idleForMs = System.currentTimeMillis() - lastActivity
                    if (idleForMs >= INACTIVITY_SLEEP_MS && !isSleeping.value) {
                        isSleeping.value = true
                    }
                    val currentSettings = settingsRepository.currentSettings()
                    val autoBlindsMs = currentSettings.autoBlindsTimeoutSeconds * 1000L
                    if (currentSettings.autoBlindsEnabled && idleForMs >= autoBlindsMs) {
                        if (!_isBlindsActive.value && panelMode.value == OverlayPanelMode.COLLAPSED) {
                            enterBlindsMode()
                            onAutoBlindsEntered()
                            if (voice.isLiveSessionActive) {
                                onIdlePauseLive()
                            }
                        } else if (_isBlindsActive.value && voice.isLiveSessionActive) {
                            onIdlePauseLive()
                        }
                    }
                }
                if (tickCount % 12 == 0) {
                    petRepository.applyPassiveTick(isAgentRunning = hasActiveWork)
                }
            }
        }
    }

    private fun syncFocusability() {
        if (panelMode.value == OverlayPanelMode.EXPANDED_PANEL && !temporarilyNonTouchable) {
            val view = composeView ?: return
            val params = layoutParams ?: return
            val wantFocus = shouldBeFocusable(panelMode.value, loopStateFlow.value, voiceStateFlow.value)
            val desired = buildFlags(
                focusable = wantFocus,
                nonTouchable = false,
                keepScreenOn = false
            )
            if (params.flags != desired) {
                params.flags = desired
                runCatching { windowManager.updateViewLayout(view, params) }
            }
        }
    }

    private fun onPhaseTransition(oldPhase: AgentLoopPhase, newPhase: AgentLoopPhase) {
        wakeUp()

        if (newPhase == AgentLoopPhase.WAITING_CONFIRMATION) {
            exitBlindsMode()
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

    private fun wakeUp(notifyRuntime: Boolean = true) {
        lastActivityMs = System.currentTimeMillis()
        if (notifyRuntime) {
            onUserActivity()
        }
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

    private fun buildFlags(
        focusable: Boolean,
        nonTouchable: Boolean,
        keepScreenOn: Boolean = false
    ): Int {
        var flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        if (!focusable) {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        if (nonTouchable) {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        if (keepScreenOn) {
            flags = flags or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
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
