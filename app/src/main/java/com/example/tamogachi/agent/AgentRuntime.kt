package com.example.tamogachi.agent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.provider.Settings
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import com.example.tamogachi.MainActivity
import com.example.tamogachi.agent.action.AccessibilityActionPerformer
import com.example.tamogachi.agent.action.ActionPerformer
import com.example.tamogachi.agent.config.AgentSettings
import com.example.tamogachi.agent.config.AgentSettingsRepository
import com.example.tamogachi.agent.llm.AgentEmotion
import com.example.tamogachi.agent.llm.GeminiLlmClient
import com.example.tamogachi.agent.logging.TaskRunLogger
import com.example.tamogachi.agent.logging.TaskRunRecord
import com.example.tamogachi.agent.loop.AgentLoopController
import com.example.tamogachi.agent.loop.AgentLoopPhase
import com.example.tamogachi.agent.loop.AgentLoopState
import com.example.tamogachi.agent.model.ActionResult
import com.example.tamogachi.agent.model.AgentLogEntry
import com.example.tamogachi.agent.model.PerceptionStatus
import com.example.tamogachi.agent.model.ScreenSnapshot
import com.example.tamogachi.agent.perception.AccessibilityScreenPerceiver
import com.example.tamogachi.agent.perception.ScreenAnnotator
import com.example.tamogachi.agent.perception.ScreenPerceiver
import com.example.tamogachi.agent.perception.ScreenTreeBuilder
import com.example.tamogachi.agent.pet.PetRepository
import com.example.tamogachi.agent.pet.PetStats
import com.example.tamogachi.agent.util.PetLogger
import com.example.tamogachi.agent.voice.AccessibilityCaptureOutcome
import com.example.tamogachi.agent.voice.ChatMessage
import com.example.tamogachi.agent.voice.ConversationMemory
import com.example.tamogachi.agent.voice.GeminiLiveClient
import com.example.tamogachi.agent.voice.GeminiVoiceRouterClient
import com.example.tamogachi.agent.voice.LiveAudioEngine
import com.example.tamogachi.agent.voice.LiveConnectOutcome
import com.example.tamogachi.agent.voice.LiveConnectionState
import com.example.tamogachi.agent.voice.LiveFunctionCall
import com.example.tamogachi.agent.voice.LiveScreenCapturer
import com.example.tamogachi.agent.voice.LiveServerEvent
import com.example.tamogachi.agent.voice.LiveSessionPhase
import com.example.tamogachi.agent.voice.LiveSfxSynthesizer
import com.example.tamogachi.agent.voice.LiveToolCallDeduplicator
import com.example.tamogachi.agent.voice.LiveToolExecutor
import com.example.tamogachi.agent.voice.LiveToolResponseItem
import com.example.tamogachi.agent.voice.PendingSpokenTask
import com.example.tamogachi.agent.voice.PetSoundEffects
import com.example.tamogachi.agent.voice.SpeechInputManager
import com.example.tamogachi.agent.voice.SpeechOutputManager
import com.example.tamogachi.agent.voice.VoiceCommandMatcher
import com.example.tamogachi.agent.voice.VoiceRouteMode
import com.example.tamogachi.agent.voice.VoiceRouteRequest
import com.example.tamogachi.agent.voice.VoiceRouterClient
import com.example.tamogachi.agent.voice.VoiceRouterRawResult
import com.example.tamogachi.agent.voice.VoiceRouterValidator
import com.example.tamogachi.agent.voice.VoiceUiState
import com.example.tamogachi.avatar.AvatarExpression
import com.example.tamogachi.overlay.FloatingOverlayManager
import com.example.tamogachi.service.AgentForegroundService
import com.example.tamogachi.service.PetAccessibilityService
import com.example.tamogachi.service.PetNotificationListenerService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Clean facade connecting the Android AccessibilityService, ForegroundService,
 * FloatingOverlayManager, LLM loop, Gemini Live Voice/Vision, Pet stats, and UI.
 */
object AgentRuntime : ScreenPerceiver, ActionPerformer {

    private const val MAX_LOG_ENTRIES = 100
    private const val MAX_UI_TRANSCRIPT_MESSAGES = 20
    private const val SPOKEN_TASK_COUNTDOWN_SECONDS = 3
    const val EXTRA_REQUEST_MIC = "extra_request_mic"
    const val EXTRA_REQUEST_SCREEN_SHARE = "extra_request_screen_share"

    private val runtimeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val appContextRef = AtomicReference<Context?>(null)
    private val serviceRef = AtomicReference<AccessibilityService?>(null)
    private val logIdCounter = AtomicLong(0L)
    private val chatIdCounter = AtomicLong(0L)

    private val _isServiceConnected = MutableStateFlow(false)
    val isServiceConnected: StateFlow<Boolean> = _isServiceConnected.asStateFlow()

    private val _lastSnapshot = MutableStateFlow<ScreenSnapshot?>(null)
    val lastSnapshot: StateFlow<ScreenSnapshot?> = _lastSnapshot.asStateFlow()

    private val _logs = MutableStateFlow<List<AgentLogEntry>>(emptyList())
    val logs: StateFlow<List<AgentLogEntry>> = _logs.asStateFlow()

    private val _previewOverride = MutableStateFlow<AvatarExpression?>(null)
    val previewOverride: StateFlow<AvatarExpression?> = _previewOverride.asStateFlow()

    private val animationRequestCounter = AtomicLong(0L)
    private val _petAnimationRequest = MutableStateFlow<com.example.tamogachi.avatar.PetAnimationRequest?>(null)
    val petAnimationRequest: StateFlow<com.example.tamogachi.avatar.PetAnimationRequest?> = _petAnimationRequest.asStateFlow()

    fun playPetAnimation(animation: com.example.tamogachi.avatar.PetAnimation) {
        _petAnimationRequest.value = com.example.tamogachi.avatar.PetAnimationRequest(
            animation = animation,
            requestId = animationRequestCounter.incrementAndGet()
        )
    }

    private val _voiceState = MutableStateFlow(VoiceUiState())
    val voiceState: StateFlow<VoiceUiState> = _voiceState.asStateFlow()

    private val _fallbackSettings = MutableStateFlow(AgentSettings())
    private val _fallbackLoopState = MutableStateFlow(AgentLoopState())
    private val _fallbackRuns = MutableStateFlow<List<TaskRunRecord>>(emptyList())
    private val _fallbackPetStats = MutableStateFlow(PetStats())
    private val _fallbackOverlayVisible = MutableStateFlow(false)
    private val _fallbackBlindsActive = MutableStateFlow(false)

    private val conversationMemory = ConversationMemory()
    private val lastConversationActivityMs = AtomicLong(System.currentTimeMillis())

    @Volatile
    private var perceiver: AccessibilityScreenPerceiver? = null

    @Volatile
    private var actionPerformer: AccessibilityActionPerformer? = null

    @Volatile
    private var settingsRepository: AgentSettingsRepository? = null

    @Volatile
    private var petRepository: PetRepository? = null

    @Volatile
    private var taskRunLogger: TaskRunLogger? = null

    @Volatile
    private var loopController: AgentLoopController? = null

    @Volatile
    private var overlayManager: FloatingOverlayManager? = null

    @Volatile
    private var voiceRouterClient: VoiceRouterClient? = null

    @Volatile
    private var speechInputManager: SpeechInputManager? = null

    @Volatile
    private var speechOutputManager: SpeechOutputManager? = null

    @Volatile
    private var liveAudioEngine: LiveAudioEngine? = null

    @Volatile
    private var liveScreenCapturer: LiveScreenCapturer? = null

    @Volatile
    private var petSoundEffects: PetSoundEffects? = null

    @Volatile
    private var geminiLiveClient: GeminiLiveClient? = null

    @Volatile
    private var liveToolExecutor: LiveToolExecutor? = null

    @Volatile
    private var pendingTaskJob: Job? = null

    @Volatile
    private var chatEmotionHoldJob: Job? = null

    @Volatile
    private var activeLiveToolJob: Job? = null

    @Volatile
    private var continuousScrollJob: Job? = null

    @Volatile
    private var gracefulLiveDisconnectJob: Job? = null

    @Volatile
    private var activeInputTranscriptId: Long? = null

    @Volatile
    private var activeOutputTranscriptId: Long? = null

    @Volatile
    private var latestActivePackage: String? = null

    @Volatile
    private var pendingScreenShareConsent: CompletableDeferred<Boolean>? = null

    private val uiTransitionEvents = MutableSharedFlow<Long>(
        replay = 0,
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    private var activeInputTranscriptBuffer = StringBuilder()
    private var activeOutputTranscriptBuffer = StringBuilder()
    private val cancelledToolCallIds = mutableSetOf<String>()
    private val pendingToolQueueLock = Any()
    private val pendingLiveToolCalls = ArrayDeque<LiveFunctionCall>()
    private val liveToolWorkerRunning = java.util.concurrent.atomic.AtomicBoolean(false)
    private val liveToolGeneration = AtomicLong(0L)
    private val liveToolDeduplicator = LiveToolCallDeduplicator()

    val settings: StateFlow<AgentSettings>
        get() = settingsRepository?.settings ?: _fallbackSettings.asStateFlow()

    val loopState: StateFlow<AgentLoopState>
        get() = loopController?.state ?: _fallbackLoopState.asStateFlow()

    val savedRuns: StateFlow<List<TaskRunRecord>>
        get() = taskRunLogger?.recentRuns ?: _fallbackRuns.asStateFlow()

    val petStats: StateFlow<PetStats>
        get() = petRepository?.stats ?: _fallbackPetStats.asStateFlow()

    val isOverlayVisible: StateFlow<Boolean>
        get() = overlayManager?.isVisible ?: _fallbackOverlayVisible.asStateFlow()

    val isBlindsActive: StateFlow<Boolean>
        get() = overlayManager?.isBlindsActive ?: _fallbackBlindsActive.asStateFlow()

    val isOverlaySleeping: StateFlow<Boolean>
        get() = overlayManager?.sleepingState ?: _fallbackBlindsActive.asStateFlow()

    fun ensureInitialized(context: Context) {
        val appCtx = context.applicationContext
        val firstInit = appContextRef.compareAndSet(null, appCtx)
        if (firstInit || actionPerformer == null || perceiver == null) {
            val repo = AgentSettingsRepository(appCtx)
            val petRepo = PetRepository(appCtx)
            val logger = TaskRunLogger(appCtx)

            val ttsManager = SpeechOutputManager(
                appContext = appCtx,
                onSpeakingChanged = { speaking ->
                    _voiceState.update { it.copy(isSpeaking = speaking) }
                },
                onWordPulse = {
                    _voiceState.update { it.copy(speechWordPulse = it.speechWordPulse + 1) }
                },
                onError = { err ->
                    _voiceState.update { it.copy(voiceError = err) }
                    appendLog("TTS", false, err)
                }
            )
            ttsManager.ensureInitialized()

            val sttManager = SpeechInputManager(
                appContext = appCtx,
                onListeningChanged = { listening ->
                    _voiceState.update {
                        it.copy(
                            isListening = listening,
                            currentModeLabel = if (listening) "Listening..." else it.currentModeLabel,
                            partialTranscript = if (!listening) "" else it.partialTranscript
                        )
                    }
                },
                onPartialTranscript = { partial ->
                    _voiceState.update { it.copy(partialTranscript = partial) }
                },
                onFinalTranscript = { transcript ->
                    handleSpokenTranscript(appCtx, transcript)
                },
                onError = { err ->
                    _voiceState.update {
                        it.copy(
                            isListening = false,
                            voiceError = err,
                            currentModeLabel = "Mic Error"
                        )
                    }
                    appendLog("VOICE_IN", false, err)
                }
            )

            val router = GeminiVoiceRouterClient(
                apiKeyProvider = { repo.loadApiKey() },
                modelNameProvider = { repo.currentSettings().modelName }
            )

            val screenPerceiver = AccessibilityScreenPerceiver(
                serviceProvider = { serviceRef.get() },
                ownPackageName = appCtx.packageName,
                withHiddenOverlayForScreenshot = { block ->
                    val mgr = overlayManager
                    if (mgr != null) mgr.withHiddenForScreenshot(block) else block()
                }
            )
            val performer = AccessibilityActionPerformer(
                appContext = appCtx,
                serviceProvider = { serviceRef.get() },
                perceiver = screenPerceiver,
                withGestureOverlayPassthrough = { block ->
                    val mgr = overlayManager
                    if (mgr != null) mgr.withTouchPassthrough(block) else block()
                }
            )
            val llmClient = GeminiLlmClient(
                apiKeyProvider = { repo.loadApiKey() },
                modelNameProvider = { repo.currentSettings().modelName }
            )
            val controller = AgentLoopController(
                perceiver = screenPerceiver,
                actionPerformer = performer,
                llmClient = llmClient,
                runLogger = logger,
                onNotificationUpdate = { title, detail ->
                    AgentForegroundService.current()?.updateNotification(title, detail)
                },
                onRequestForegroundForConfirmation = {
                    AgentForegroundService.current()?.bringAppToForeground()
                },
                onRunFinished = {
                    AgentForegroundService.current()?.onTaskLoopFinished()
                },
                onActionLogged = { category, success, message ->
                    appendLog(category = category, success = success, message = message)
                },
                isOverlayVisibleProvider = { overlayManager?.isVisible?.value == true },
                onTaskOutcome = { phase ->
                    when (phase) {
                        AgentLoopPhase.DONE -> petRepo.recordTaskSucceeded()
                        AgentLoopPhase.FAILED -> petRepo.recordTaskFailed()
                        AgentLoopPhase.STOPPED -> petRepo.recordTaskStopped()
                        else -> Unit
                    }
                },
                onSpeakTaskUpdate = { text ->
                    val current = repo.currentSettings()
                    if (current.spokenTaskUpdates && current.voiceOutputEnabled) {
                        ttsManager.speak(text, current.speechSpeed, current.recognitionLanguage)
                    }
                },
                onConfirmationRequested = { pending ->
                    if (_voiceState.value.isLiveSessionActive) {
                        val pinConfigured = repo.currentSettings().hasApprovalPin
                        val hint = if (pinConfigured) {
                            "[System update: Sensitive task step paused (${pending.actionSummary}: ${pending.reason}). Ask the user verbally for their Approval PIN (or tell them to tap Approve on screen). Call verify_approval_pin(pin) when spoken.]"
                        } else {
                            "[System update: Sensitive task step paused (${pending.actionSummary}: ${pending.reason}). No Approval PIN is set in Settings—tell the user to tap Approve on screen.]"
                        }
                        geminiLiveClient?.sendClientTextTurn(hint)
                    }
                },
                isLiveScreenSharingProvider = { _voiceState.value.isScreenSharing },
                awaitUiSettled = { maxWaitMs ->
                    awaitUiSettled(maxWaitMs)
                }
            )

            val overlay = FloatingOverlayManager(
                appContext = appCtx,
                settingsRepository = repo,
                petRepository = petRepo,
                loopStateFlow = controller.state,
                voiceStateFlow = _voiceState.asStateFlow(),
                previewOverrideFlow = _previewOverride.asStateFlow(),
                petAnimationFlow = _petAnimationRequest.asStateFlow(),
                onStartGoal = { goal -> startAutonomousTask(appCtx, goal) },
                onStopTask = { stopAutonomousTask(appCtx) },
                onApproveConfirmation = { resolveConfirmation(true) },
                onDenyConfirmation = { resolveConfirmation(false) },
                onHideRequested = { hideOverlay(appCtx) },
                onMicTap = {
                    val state = _voiceState.value
                    when {
                        !hasRecordAudioPermission(appCtx) -> openAppForMicPermission(appCtx)
                        state.isLiveSessionActive || state.livePhase == LiveSessionPhase.CONNECTING || state.livePhase == LiveSessionPhase.RECONNECTING ->
                            stopLiveVoice(appCtx)
                        else -> startVoiceListening(appCtx)
                    }
                },
                onCancelPendingSpokenTask = { cancelPendingSpokenTask() },
                onStopSpeaking = { stopSpeaking() },
                onGrantMicPermission = { openAppForMicPermission(appCtx) },
                onToggleScreenShare = {
                    if (_voiceState.value.isScreenSharing) {
                        stopScreenShare(appCtx)
                    } else if (!tryStartAccessibilityScreenShare(appCtx)) {
                        openAppForScreenSharePermission(appCtx)
                    }
                },
                onRefresh = { refreshCompanion(appCtx) },
                lastConversationActivityMsProvider = { lastConversationActivityMs.get() },
                onUserActivity = { recordConversationActivity() },
                onEnterBlindsEffect = {
                    if (_voiceState.value.isScreenSharing) {
                        stopScreenShare(appCtx)
                    }
                    com.example.tamogachi.overlay.AmbientBlindsActivity.launch(appCtx)
                },
                onExitBlindsEffect = {
                    com.example.tamogachi.overlay.AmbientBlindsActivity.closeIfShowing()
                },
                onAutoBlindsEntered = {
                    appendLog("BLINDS", true, "Auto-entered Ambient Blinds mode after inactivity.")
                },
                onIdlePauseLive = {
                    if (_voiceState.value.isLiveSessionActive) {
                        stopLiveVoice(appCtx)
                        appendLog("BLINDS", true, "Paused idle Live voice while in Ambient Blinds mode.")
                    }
                }
            )

            val soundEffects = PetSoundEffects(
                context = appCtx,
                isEnabledProvider = { repo.currentSettings().petSfxEnabled },
                volumeProvider = { repo.currentSettings().petSfxVolume },
                onSoundPlaybackStarted = { durationMs ->
                    liveAudioEngine?.notifyLocalSoundPlayed(durationMs)
                }
            )

            val audioEngine = LiveAudioEngine(
                appContext = appCtx,
                onCapturedAudioChunkBase64 = { base64Pcm, rms ->
                    geminiLiveClient?.sendAudioChunkBase64(base64Pcm)
                    if (rms >= 0.0012f) {
                        recordConversationActivity()
                    }
                    val smoothed = (rms * 12f).coerceIn(0f, 1f)
                    if (kotlin.math.abs(smoothed - _voiceState.value.micAudioLevel) > 0.04f) {
                        _voiceState.update { it.copy(micAudioLevel = smoothed) }
                    }
                },
                onCaptureGated = {
                    if (_voiceState.value.micAudioLevel > 0f) {
                        _voiceState.update { it.copy(micAudioLevel = 0f) }
                    }
                },
                onSilencedChanged = { silenced, reason ->
                    runtimeScope.launch {
                        if (silenced) {
                            val msg = reason ?: "Microphone silenced by another app."
                            _voiceState.update {
                                it.copy(
                                    voiceError = msg,
                                    micAudioLevel = 0f,
                                    currentModeLabel = if (it.isLiveSessionActive) "Live: Mic Silenced" else it.currentModeLabel
                                )
                            }
                            appendLog("LIVE_AUDIO", false, msg)
                        } else {
                            _voiceState.update {
                                if (!it.isLiveSessionActive) it
                                else it.copy(
                                    voiceError = if (it.currentModeLabel == "Live: Mic Silenced") null else it.voiceError,
                                    currentModeLabel = if (it.currentModeLabel == "Live: Mic Silenced") "Live: Listening" else it.currentModeLabel
                                )
                            }
                            appendLog("LIVE_AUDIO", true, "Microphone input restored.")
                        }
                    }
                },
                onUserSpeechEndedLocal = {
                    recordConversationActivity()
                    if (_voiceState.value.isLiveSessionActive &&
                        !_voiceState.value.isSpeaking &&
                        _voiceState.value.livePhase == LiveSessionPhase.LISTENING
                    ) {
                        soundEffects.play(LiveSfxSynthesizer.EffectType.SPEECH_END_CHIRP)
                        _voiceState.update {
                            it.copy(
                                livePhase = LiveSessionPhase.THINKING,
                                currentModeLabel = "Live: Thinking..."
                            )
                        }
                        AgentForegroundService.current()?.refreshNotificationForCurrentState()
                    }
                },
                onSpeakingStateChanged = { speaking, level ->
                    _voiceState.update { prev ->
                        val nextPhase = when {
                            !prev.isLiveSessionActive -> LiveSessionPhase.OFFLINE
                            speaking -> LiveSessionPhase.SPEAKING
                            prev.activeToolName != null -> LiveSessionPhase.EXECUTING_TOOL
                            else -> LiveSessionPhase.LISTENING
                        }
                        prev.copy(
                            isSpeaking = speaking,
                            speechAudioLevel = if (speaking) level else 0f,
                            speechWordPulse = if (speaking) prev.speechWordPulse + 1 else prev.speechWordPulse,
                            livePhase = nextPhase,
                            currentModeLabel = if (prev.isLiveSessionActive) "Live: ${nextPhase.label}" else prev.currentModeLabel
                        )
                    }
                },
                onAudioError = { err ->
                    soundEffects.play(LiveSfxSynthesizer.EffectType.ERROR_BOOP)
                    _voiceState.update {
                        it.copy(
                            voiceError = err,
                            livePhase = if (it.isLiveSessionActive) LiveSessionPhase.ERROR else it.livePhase,
                            currentModeLabel = "Mic Error"
                        )
                    }
                    appendLog("LIVE_AUDIO", false, err)
                }
            )

            val toolExec = LiveToolExecutor(
                perceiver = screenPerceiver,
                actionPerformer = performer,
                isAccessibilityConnected = { _isServiceConnected.value },
                isOverlayVisible = { overlayManager?.isVisible?.value == true },
                isTaskRunning = { loopController?.state?.value?.isRunning == true },
                activeGoalProvider = { controller.state.value.takeIf { it.isRunning }?.goal },
                isScreenSharing = { _voiceState.value.isScreenSharing },
                isBlindsActive = { overlayManager?.isBlindsActive?.value == true },
                petStatsProvider = { petRepo.stats.value },
                onStartAutonomousGoal = { goal -> startAutonomousTask(appCtx, goal) },
                onStopAutonomousGoal = { stopAutonomousTask(appCtx, "Stopped by Gemini Live tool call.") },
                onStartContinuousScroll = { direction, mode, intervalMs ->
                    startContinuousScroll(direction, mode, intervalMs)
                },
                onStopContinuousScroll = {
                    cancelContinuousScroll("Stopped by Gemini Live tool call.")
                },
                onRequestStartScreenShare = { requestScreenShareAndAwait(appCtx) },
                onStopScreenShare = { stopScreenShare(appCtx) },
                onEnterBlindsMode = { enterBlindsMode(appCtx) },
                onExitBlindsMode = { exitBlindsModeForPhoneAction() },
                onEndLiveSession = { scheduleGracefulLiveDisconnect(appCtx) },
                onPlayPetAnimation = ::playPetAnimation,
                hasApprovalPin = { repo.currentSettings().hasApprovalPin },
                verifyApprovalPin = { candidate -> repo.verifyApprovalPin(candidate) },
                confirmationTimeoutMsProvider = { repo.currentSettings().confirmationTimeoutSeconds * 1000L },
                hasPendingLoopConfirmation = {
                    val state = controller.state.value
                    state.phase == AgentLoopPhase.WAITING_CONFIRMATION && state.pendingConfirmation?.stepNumber != 0
                },
                onResolveLoopConfirmation = { approved -> controller.resolveConfirmation(approved) },
                onShowExternalConfirmation = { summary, reason ->
                    val snap = screenPerceiver.latestSnapshot()
                    controller.showExternalConfirmation(
                        actionSummary = summary,
                        reason = reason,
                        packageName = snap?.packageName,
                        screenContext = snap?.packageName ?: "Live tool call"
                    )
                },
                onClearExternalConfirmation = { statusMsg ->
                    controller.clearExternalConfirmation(statusMsg)
                },
                isNotificationAccessEnabled = {
                    PetNotificationListenerService.isEnabledInSystem(appCtx)
                },
                onReadNotifications = { limit, filter, includeOngoing ->
                    PetNotificationListenerService.readNotifications(limit, filter, includeOngoing)
                },
                onDismissNotification = { target ->
                    PetNotificationListenerService.dismissNotification(target)
                },
                onLocateVisualTarget = { target, screenshot, compact ->
                    llmClient.locateVisualTarget(target, screenshot, compact)
                },
                awaitUiSettled = { maxWaitMs -> awaitUiSettled(maxWaitMs) },
                requestManualConfirmation = { _, _ -> false },
                onLogToolEvent = { success, msg ->
                    appendLog("LIVE_TOOL", success, msg)
                }
            )

            val screenCapturer = LiveScreenCapturer(
                appContext = appCtx,
                activePackageProvider = { resolveLiveActivePackage() },
                isPasswordFocusedProvider = { isPasswordFieldCurrentlyFocused() },
                captureAccessibilityBitmapProvider = { maxWidthPx ->
                    captureBitmapViaAccessibility(maxWidthPx)
                },
                annotateFrame = { rawBmp ->
                    val dm = appCtx.resources.displayMetrics
                    val dw = dm.widthPixels.coerceAtLeast(rawBmp.width)
                    val dh = dm.heightPixels.coerceAtLeast(rawBmp.height)
                    val snap = screenPerceiver.captureScreen()
                    ScreenAnnotator.annotateCopy(rawBmp, snap, dw, dh)
                },
                onScreenFrameBase64 = { base64Jpeg ->
                    geminiLiveClient?.sendVideoFrameBase64(base64Jpeg)
                },
                onPausedStateChanged = { reason ->
                    if (_voiceState.value.screenSharePausedReason != reason) {
                        _voiceState.update { it.copy(screenSharePausedReason = reason) }
                        AgentForegroundService.current()?.refreshNotificationForCurrentState()
                    }
                },
                onProjectionStopped = { reason ->
                    _voiceState.update {
                        it.copy(
                            isScreenSharing = false,
                            screenSharePausedReason = null,
                            voiceError = reason ?: it.voiceError
                        )
                    }
                    AgentForegroundService.current()?.onLiveSessionFinished()
                }
            )

            val liveClient = GeminiLiveClient(
                apiKeyProvider = { repo.loadApiKey() },
                settingsProvider = { repo.currentSettings() },
                petStatsProvider = { petRepo.stats.value },
                onConnectionStateChanged = { connState, message ->
                    handleLiveConnectionChanged(connState, message)
                },
                onServerEvent = { event ->
                    handleLiveServerEvent(appCtx, event)
                }
            )

            speechOutputManager = ttsManager
            speechInputManager = sttManager
            voiceRouterClient = router
            liveAudioEngine = audioEngine
            liveScreenCapturer = screenCapturer
            petSoundEffects = soundEffects
            liveToolExecutor = toolExec
            geminiLiveClient = liveClient
            perceiver = screenPerceiver
            actionPerformer = performer
            settingsRepository = repo
            petRepository = petRepo
            taskRunLogger = logger
            loopController = controller
            overlayManager = overlay
        }
    }

    internal fun onServiceConnected(service: AccessibilityService) {
        ensureInitialized(service.applicationContext)
        serviceRef.set(service)
        _isServiceConnected.value = true
        PetLogger.d("PetAccessibilityService connected.")
        appendLog(
            category = "SERVICE",
            success = true,
            message = "Accessibility service connected."
        )
    }

    internal fun onServiceDisconnected() {
        serviceRef.set(null)
        latestActivePackage = null
        _isServiceConnected.value = false
        PetLogger.w("PetAccessibilityService disconnected.")
        appendLog(
            category = "SERVICE",
            success = false,
            message = "Accessibility service disconnected."
        )
    }

    internal fun onAccessibilityUiEvent(packageName: String?, eventType: Int) {
        val ownPkg = appContextRef.get()?.packageName
        if (packageName != null && packageName != ownPkg &&
            eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        ) {
            latestActivePackage = packageName
        }
        if (eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
            eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED
        ) {
            // Skip content-only noise coming solely from our own floating bubble overlay.
            if (packageName == ownPkg &&
                overlayManager?.isVisible?.value == true &&
                eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
            ) {
                return
            }
            uiTransitionEvents.tryEmit(System.currentTimeMillis())
            liveScreenCapturer?.requestImmediateCapture()
        }
    }

    private suspend fun awaitUiSettled(maxWaitMs: Long) {
        val clampedWait = maxWaitMs.coerceIn(90L, 4000L)
        val deadlineMs = System.currentTimeMillis() + clampedWait
        val sawChange = withTimeoutOrNull(clampedWait.milliseconds) {
            uiTransitionEvents.first()
            true
        } ?: false
        if (!sawChange) return

        // Drain rapid follow-up layout bursts (e.g. dynamic image/feed or loading-to-list updates)
        // until the UI is quiet for a short window or we reach the max wait budget.
        val quietWindowMs = if (clampedWait <= 450L) 110L else 220L
        while (true) {
            val remainingMs = deadlineMs - System.currentTimeMillis()
            if (remainingMs <= 0L) break
            val waitSlice = minOf(quietWindowMs, remainingMs)
            val gotAnother = withTimeoutOrNull(waitSlice.milliseconds) {
                uiTransitionEvents.first()
                true
            } ?: false
            if (!gotAnother) break
        }
    }

    private fun cancelContinuousScroll(reason: String) {
        val job = continuousScrollJob
        continuousScrollJob = null
        if (job?.isActive == true) {
            job.cancel()
            appendLog("CONTINUOUS_SCROLL", true, reason)
        }
    }

    private fun continuousScrollFingerprint(snapshot: ScreenSnapshot): String {
        val body = snapshot.compactElements.joinToString("|") { el ->
            "${el.shortType}:${el.label.orEmpty()}:${el.bounds.centerX}:${el.bounds.centerY}"
        }
        return "${snapshot.packageName.orEmpty()}:${snapshot.windowTitle.orEmpty()}#$body"
    }

    private fun startContinuousScroll(
        direction: String,
        mode: String,
        intervalMs: Long?
    ): Boolean {
        if (!_isServiceConnected.value) return false
        if (loopController?.state?.value?.isRunning == true) return false
        val performer = actionPerformer ?: return false
        val perceiver = this.perceiver ?: return false

        val normalizedMode = if (mode == "pages") "pages" else "until_stop"
        var normalizedDir = when (direction.trim().lowercase()) {
            "forward", "up" -> "up"
            "backward", "down" -> "down"
            "left" -> "left"
            "right" -> "right"
            else -> if (normalizedMode == "pages") "left" else "up"
        }
        val stepDelayMs = (intervalMs ?: if (normalizedMode == "pages") 1050L else 950L)
            .coerceIn(500L, 4000L)
        val maxSteps = if (normalizedMode == "pages") 25 else 120

        cancelContinuousScroll("Replaced by new continuous scroll ($normalizedMode/$normalizedDir).")

        val job = runtimeScope.launch {
            val seenFingerprints = linkedSetOf<String>()
            var initialSnap = perceiver.captureScreen()

            // If flipping "all pages" on a paged screen (e.g. Samsung App Drawer) that reopened on a later/last page,
            // jump cleanly to Page 1 first so the user actually sees pages 1..N in order.
            if (normalizedMode == "pages") {
                val page1Target = initialSnap.compactElements.firstOrNull { el ->
                    val lbl = el.label.orEmpty().trim()
                    el.isClickable &&
                        lbl.matches(Regex("^page\\s+1\\s+of\\s+\\d+.*", RegexOption.IGNORE_CASE)) &&
                        !lbl.contains("current page", ignoreCase = true)
                }
                if (page1Target != null) {
                    val jumpRes = performer.clickElementByIndex(page1Target.index)
                    if (jumpRes.success) {
                        delay(520.milliseconds)
                        if (!isActive || !_voiceState.value.isLiveSessionActive) return@launch
                        initialSnap = perceiver.captureScreen()
                        appendLog("CONTINUOUS_SCROLL", true, "Jumped to Page 1 before flipping all pages.")
                    }
                }
            }

            var prevFp = continuousScrollFingerprint(initialSnap)
            seenFingerprints.add(prevFp)

            var stepsDone = 0
            var unchangedStreak = 0
            var reversedOnWall = false
            var naturalFinishReason: String? = null

            while (isActive && stepsDone < maxSteps) {
                if (!_voiceState.value.isLiveSessionActive ||
                    loopController?.state?.value?.isRunning == true ||
                    overlayManager?.isBlindsActive?.value == true
                ) {
                    break
                }

                val swipeRes = performer.swipeDirection(normalizedDir, 280L)
                if (!swipeRes.success) {
                    naturalFinishReason = "Swipe blocked: ${swipeRes.message}"
                    break
                }
                stepsDone++
                recordConversationActivity()

                delay(stepDelayMs.milliseconds)

                if (!isActive || !_voiceState.value.isLiveSessionActive) break

                val afterSnap = perceiver.captureScreen()
                val afterFp = continuousScrollFingerprint(afterSnap)

                if (normalizedMode == "pages") {
                    if (afterFp == prevFp) {
                        if (stepsDone == 1 && !reversedOnWall && (normalizedDir == "left" || normalizedDir == "right")) {
                            // Started directly against an end wall without clickable Page 1 dot: reverse direction once.
                            normalizedDir = if (normalizedDir == "left") "right" else "left"
                            reversedOnWall = true
                            appendLog("CONTINUOUS_SCROLL", true, "Hit page wall on step 1; reversing direction to '$normalizedDir'.")
                            continue
                        }
                        naturalFinishReason = "Reached the last page after $stepsDone page flip(s)."
                        break
                    }
                    if (!seenFingerprints.add(afterFp)) {
                        naturalFinishReason = "Wrapped back to an already-seen page after $stepsDone page flip(s)."
                        break
                    }
                } else {
                    if (afterFp == prevFp) {
                        unchangedStreak++
                        if (unchangedStreak >= 2) {
                            naturalFinishReason = "Reached the end of the feed after $stepsDone scroll(s)."
                            break
                        }
                    } else {
                        unchangedStreak = 0
                    }
                }
                prevFp = afterFp
            }

            if (stepsDone >= maxSteps && naturalFinishReason == null) {
                naturalFinishReason = "Reached continuous scroll limit ($maxSteps steps)."
            }

            if (naturalFinishReason != null) {
                appendLog("CONTINUOUS_SCROLL", true, naturalFinishReason)
                if (normalizedMode == "pages" && _voiceState.value.isLiveSessionActive) {
                    geminiLiveClient?.sendClientTextTurn(
                        "[System update: Finished flipping all pages ($stepsDone step(s): $naturalFinishReason). Reply in 1-4 words.]"
                    )
                }
            }
        }

        continuousScrollJob = job
        appendLog(
            "CONTINUOUS_SCROLL",
            true,
            "Started continuous_scroll(mode=$normalizedMode, dir=$normalizedDir, interval=${stepDelayMs}ms)."
        )
        return true
    }

    private fun resolveLiveActivePackage(): String? {
        val service = serviceRef.get()
        val livePkg = runCatching { service?.rootInActiveWindow?.packageName?.toString() }.getOrNull()
        return livePkg ?: latestActivePackage
    }

    private fun isPasswordFieldCurrentlyFocused(): Boolean {
        val service = serviceRef.get() ?: return false
        val focused = runCatching { service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
            ?: return false
        return ScreenTreeBuilder.isPasswordField(
            isPasswordFlag = focused.isPassword,
            inputType = focused.inputType
        )
    }

    // --- Gemini Live & Voice Controls ---

    fun hasRecordAudioPermission(context: Context): Boolean {
        ensureInitialized(context)
        return liveAudioEngine?.hasRecordAudioPermission() == true ||
            speechInputManager?.hasRecordAudioPermission() == true
    }

    fun recordConversationActivity() {
        lastConversationActivityMs.set(System.currentTimeMillis())
    }

    /**
     * Starts a persistent bidirectional Gemini Live voice conversation inside
     * [AgentForegroundService] after verifying runtime permissions and API key.
     */
    fun startVoiceListening(context: Context) {
        ensureInitialized(context)
        recordConversationActivity()
        stopSpeaking()
        cancelPendingSpokenTask()
        _previewOverride.value = null
        _voiceState.update { it.copy(voiceError = null, partialTranscript = "") }

        if (!hasRecordAudioPermission(context)) {
            val msg = "Can't hear you right now: Microphone permission is not granted."
            petSoundEffects?.play(LiveSfxSynthesizer.EffectType.ERROR_BOOP)
            _voiceState.update {
                it.copy(
                    voiceError = msg,
                    livePhase = LiveSessionPhase.ERROR,
                    currentModeLabel = "Mic Blocked"
                )
            }
            appendLog("LIVE_MIC", false, msg)
            return
        }

        val repo = settingsRepository
        if (repo == null || !repo.currentSettings().hasApiKey) {
            val msg = "Gemini API key is missing. Paste your key in Agent Settings first."
            petSoundEffects?.play(LiveSfxSynthesizer.EffectType.ERROR_BOOP)
            _voiceState.update {
                it.copy(
                    voiceError = msg,
                    livePhase = LiveSessionPhase.ERROR,
                    currentModeLabel = "API Key Missing"
                )
            }
            appendLog("LIVE_WS", false, msg)
            return
        }

        gracefulLiveDisconnectJob?.cancel()
        gracefulLiveDisconnectJob = null

        _voiceState.update {
            it.copy(
                livePhase = LiveSessionPhase.CONNECTING,
                currentModeLabel = "Live: Connecting..."
            )
        }
        AgentForegroundService.startLiveVoice(context.applicationContext)
    }

    fun toggleLiveMicMute() {
        val engine = liveAudioEngine ?: return
        val nextMuted = !engine.isMicMuted()
        engine.setMicMuted(nextMuted)
        if (nextMuted) {
            geminiLiveClient?.sendAudioStreamEnd()
        }
        _voiceState.update {
            it.copy(
                isMicMuted = nextMuted,
                micAudioLevel = if (nextMuted) 0f else it.micAudioLevel,
                isListening = it.isLiveSessionActive && !nextMuted,
                livePhase = when {
                    !it.isLiveSessionActive -> LiveSessionPhase.OFFLINE
                    nextMuted && !it.isSpeaking -> LiveSessionPhase.THINKING
                    it.isSpeaking -> LiveSessionPhase.SPEAKING
                    else -> LiveSessionPhase.LISTENING
                },
                currentModeLabel = when {
                    !it.isLiveSessionActive -> it.currentModeLabel
                    nextMuted -> "Live: Muted"
                    else -> "Live: Listening"
                }
            )
        }
    }

    fun stopLiveVoice(context: Context) {
        ensureInitialized(context)
        stopLiveVoiceInternal()
        AgentForegroundService.stopLiveVoice(context.applicationContext)
    }

    internal fun startLiveVoiceInsideService() {
        val client = geminiLiveClient ?: return
        val engine = liveAudioEngine ?: return
        if (client.isReady() && _voiceState.value.isLiveSessionActive) {
            engine.startFullDuplex()
            return
        }

        runtimeScope.launch {
            petSoundEffects?.play(LiveSfxSynthesizer.EffectType.CONNECT)
            when (val outcome = client.connect()) {
                is LiveConnectOutcome.Ready -> {
                    engine.setMicMuted(false)
                    val captureStarted = engine.startFullDuplex()
                    if (captureStarted) {
                        petRepository?.recordUserInteraction()
                        petSoundEffects?.play(LiveSfxSynthesizer.EffectType.LISTENING_START)
                        _voiceState.update {
                            it.copy(
                                isLiveSessionActive = true,
                                isListening = true,
                                isMicMuted = false,
                                livePhase = LiveSessionPhase.LISTENING,
                                currentModeLabel = "Live: Listening",
                                voiceError = null
                            )
                        }
                        appendLog(
                            "LIVE_WS",
                            true,
                            "Connected to Gemini Live (${settingsRepository?.currentSettings()?.liveModelName})."
                        )
                    } else {
                        client.disconnect("Mic initialization failed")
                    }
                    AgentForegroundService.current()?.refreshNotificationForCurrentState()
                }

                is LiveConnectOutcome.Failed -> {
                    petSoundEffects?.play(LiveSfxSynthesizer.EffectType.ERROR_BOOP)
                    _voiceState.update {
                        it.copy(
                            isLiveSessionActive = false,
                            isListening = false,
                            livePhase = LiveSessionPhase.ERROR,
                            currentModeLabel = "Live Failed",
                            voiceError = outcome.message
                        )
                    }
                    appendLog("LIVE_WS", false, outcome.message)
                    AgentForegroundService.current()?.onLiveSessionFinished()
                }
            }
        }
    }

    internal fun stopLiveVoiceInternal() {
        gracefulLiveDisconnectJob?.cancel()
        gracefulLiveDisconnectJob = null
        liveToolExecutor?.clearPendingSensitiveAction("Live voice stopped.")
        cancelContinuousScroll("Live voice stopped.")
        liveToolGeneration.incrementAndGet()
        synchronized(pendingToolQueueLock) {
            pendingLiveToolCalls.clear()
        }
        activeLiveToolJob?.cancel()
        activeLiveToolJob = null
        liveToolWorkerRunning.set(false)
        liveToolDeduplicator.reset()
        activeInputTranscriptId = null
        activeOutputTranscriptId = null
        activeInputTranscriptBuffer.clear()
        activeOutputTranscriptBuffer.clear()
        cancelledToolCallIds.clear()

        speechInputManager?.cancelListening()
        speechOutputManager?.stop()
        liveAudioEngine?.stopAll()
        liveScreenCapturer?.stop()
        geminiLiveClient?.disconnect()

        _voiceState.update {
            it.copy(
                isListening = false,
                isSpeaking = false,
                isLiveSessionActive = false,
                isMicMuted = false,
                isScreenSharing = false,
                screenSharePausedReason = null,
                livePhase = LiveSessionPhase.OFFLINE,
                activeToolName = null,
                micAudioLevel = 0f,
                speechAudioLevel = 0f,
                partialTranscript = "",
                currentModeLabel = if (loopState.value.isRunning) "Task" else "Offline"
            )
        }
        AgentForegroundService.current()?.onLiveSessionFinished()
    }

    fun canUseAccessibilityScreenCapture(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val service = serviceRef.get() ?: return false
        val caps = runCatching { service.serviceInfo?.capabilities ?: 0 }.getOrDefault(0)
        return (caps and AccessibilityServiceInfo.CAPABILITY_CAN_TAKE_SCREENSHOT) != 0
    }

    /**
     * Starts live screen sharing instantly using the already-enabled Accessibility Service
     * (`AccessibilityService.takeScreenshot`, Android 11+), avoiding any system projection dialog
     * or bringing PetAgent to the foreground. Returns false if unavailable so caller can fall back
     * to MediaProjection.
     */
    fun tryStartAccessibilityScreenShare(context: Context): Boolean {
        ensureInitialized(context)
        if (_voiceState.value.isScreenSharing) return true
        if (!canUseAccessibilityScreenCapture()) return false
        val capturer = liveScreenCapturer ?: return false
        val started = capturer.startAccessibilityMode()
        _voiceState.update {
            it.copy(
                isScreenSharing = started,
                screenSharePausedReason = null,
                voiceError = if (started) null else it.voiceError
            )
        }
        if (started) {
            appendLog("LIVE_SCREEN", true, "Live screen sharing started via Accessibility (zero-prompt).")
            AgentForegroundService.current()?.refreshNotificationForCurrentState()
        }
        return started
    }

    private suspend fun captureBitmapViaAccessibility(maxWidthPx: Int): AccessibilityCaptureOutcome {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return AccessibilityCaptureOutcome.Failed("Requires Android 11+")
        }
        val service = serviceRef.get()
            ?: return AccessibilityCaptureOutcome.Failed("Accessibility service not connected")

        return withTimeoutOrNull(2_500.milliseconds) {
            suspendCancellableCoroutine { cont ->
                try {
                    service.takeScreenshot(
                        Display.DEFAULT_DISPLAY,
                        service.mainExecutor,
                        object : AccessibilityService.TakeScreenshotCallback {
                            override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                                if (!cont.isActive) {
                                    runCatching { screenshot.hardwareBuffer.close() }
                                    return
                                }
                                try {
                                    val hwBuffer = screenshot.hardwareBuffer
                                    val colorSpace = screenshot.colorSpace
                                    val hwBitmap = Bitmap.wrapHardwareBuffer(hwBuffer, colorSpace)
                                    val software = hwBitmap?.copy(Bitmap.Config.ARGB_8888, false)
                                    hwBitmap?.recycle()
                                    runCatching { hwBuffer.close() }
                                    if (software == null) {
                                        cont.resumeWith(
                                            Result.success(AccessibilityCaptureOutcome.Failed("Null screenshot bitmap"))
                                        )
                                        return
                                    }
                                    val resultBitmap = if (maxWidthPx > 0 && software.width > maxWidthPx) {
                                        val scaledH = ((software.height.toFloat() / software.width.toFloat()) * maxWidthPx)
                                            .toInt()
                                            .coerceAtLeast(1)
                                        Bitmap.createScaledBitmap(software, maxWidthPx, scaledH, true).also {
                                            if (it !== software) software.recycle()
                                        }
                                    } else {
                                        software
                                    }
                                    cont.resumeWith(Result.success(AccessibilityCaptureOutcome.Captured(resultBitmap)))
                                } catch (e: Exception) {
                                    cont.resumeWith(
                                        Result.success(
                                            AccessibilityCaptureOutcome.Failed(e.message ?: "Bitmap decode error")
                                        )
                                    )
                                }
                            }

                            override fun onFailure(errorCode: Int) {
                                if (!cont.isActive) return
                                val outcome = when (errorCode) {
                                    AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW ->
                                        AccessibilityCaptureOutcome.SecureWindow
                                    AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT ->
                                        AccessibilityCaptureOutcome.RateLimited
                                    else ->
                                        AccessibilityCaptureOutcome.Failed("takeScreenshot error $errorCode")
                                }
                                cont.resumeWith(Result.success(outcome))
                            }
                        }
                    )
                } catch (e: Exception) {
                    if (cont.isActive) {
                        cont.resumeWith(
                            Result.success(AccessibilityCaptureOutcome.Failed(e.message ?: "takeScreenshot exception"))
                        )
                    }
                }
            }
        } ?: AccessibilityCaptureOutcome.Failed("Screenshot timed out")
    }

    fun openAppForScreenSharePermission(context: Context) {
        val intent = Intent(context, MainActivity::class.java).apply {
            putExtra(EXTRA_REQUEST_SCREEN_SHARE, true)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        runCatching { context.startActivity(intent) }
    }

    suspend fun requestScreenShareAndAwait(context: Context): Boolean {
        if (_voiceState.value.isScreenSharing) return true
        if (tryStartAccessibilityScreenShare(context)) return true
        val deferred = CompletableDeferred<Boolean>()
        pendingScreenShareConsent?.complete(false)
        pendingScreenShareConsent = deferred
        openAppForScreenSharePermission(context.applicationContext)
        val granted = withTimeoutOrNull(25_000.milliseconds) {
            deferred.await()
        } ?: false
        if (pendingScreenShareConsent === deferred) {
            pendingScreenShareConsent = null
        }
        return granted
    }

    fun onScreenSharePermissionResult(
        context: Context,
        resultCode: Int,
        data: Intent?
    ) {
        ensureInitialized(context)
        if (resultCode != android.app.Activity.RESULT_OK || data == null) {
            val msg = "Screen share permission declined."
            _voiceState.update { it.copy(voiceError = msg) }
            appendLog("LIVE_SCREEN", false, msg)
            pendingScreenShareConsent?.complete(false)
            pendingScreenShareConsent = null
            return
        }
        _voiceState.update { it.copy(voiceError = null) }
        AgentForegroundService.startScreenShare(context.applicationContext, resultCode, data)
    }

    internal fun startScreenShareInsideService(resultCode: Int, data: Intent): Boolean {
        val capturer = liveScreenCapturer ?: run {
            pendingScreenShareConsent?.complete(false)
            pendingScreenShareConsent = null
            return false
        }
        val started = capturer.start(resultCode, data)
        _voiceState.update {
            it.copy(
                isScreenSharing = started,
                screenSharePausedReason = null
            )
        }
        pendingScreenShareConsent?.complete(started)
        pendingScreenShareConsent = null
        appendLog("LIVE_SCREEN", started, if (started) "Live screen sharing started." else "Screen share failed.")
        return started
    }

    fun stopScreenShare(context: Context) {
        ensureInitialized(context)
        stopScreenShareInternal()
        AgentForegroundService.stopScreenShare(context.applicationContext)
    }

    internal fun stopScreenShareInternal() {
        liveScreenCapturer?.stop()
        overlayManager?.ensureVisibleIfShown()
        pendingScreenShareConsent?.complete(false)
        pendingScreenShareConsent = null
        _voiceState.update {
            it.copy(
                isScreenSharing = false,
                screenSharePausedReason = null
            )
        }
    }

    /**
     * Resets/restarts the Gemini Live companion and remounts the floating bubble if stuck.
     */
    fun refreshCompanion(context: Context) {
        ensureInitialized(context)
        val appCtx = context.applicationContext
        val shouldRestartLive = (_voiceState.value.isLiveSessionActive ||
            _voiceState.value.livePhase != LiveSessionPhase.OFFLINE) &&
            hasRecordAudioPermission(appCtx)

        stopLiveVoiceInternal()
        _previewOverride.value = null
        _voiceState.update {
            it.copy(
                voiceError = null,
                partialTranscript = "",
                currentModeLabel = "Refreshed"
            )
        }

        val overlay = overlayManager
        if (overlay != null && overlay.isVisible.value) {
            runtimeScope.launch {
                overlay.hide()
                delay(120.milliseconds)
                overlay.show()
                AgentForegroundService.current()?.refreshNotificationForCurrentState()
                if (shouldRestartLive) {
                    startVoiceListening(appCtx)
                }
            }
        } else if (shouldRestartLive) {
            startVoiceListening(appCtx)
        }
        appendLog("COMPANION", true, "Refreshed overlay bubble and Gemini Live state.")
    }

    fun cancelVoiceListening() {
        val ctx = appContextRef.get()
        if (ctx != null && _voiceState.value.isLiveSessionActive) {
            stopLiveVoice(ctx)
            return
        }
        speechInputManager?.cancelListening()
        _voiceState.update {
            it.copy(
                isListening = false,
                partialTranscript = "",
                currentModeLabel = if (loopState.value.isRunning) "Task" else "Offline"
            )
        }
    }

    fun stopSpeaking() {
        speechOutputManager?.stop()
        if (_voiceState.value.isSpeaking) {
            liveAudioEngine?.flushPlaybackForBargeIn()
        }
        _voiceState.update { state ->
            state.copy(
                isSpeaking = false,
                speechAudioLevel = 0f,
                livePhase = if (state.isLiveSessionActive && !state.isMicMuted) {
                    LiveSessionPhase.LISTENING
                } else {
                    state.livePhase
                }
            )
        }
    }

    fun cancelPendingSpokenTask() {
        val job = pendingTaskJob
        pendingTaskJob = null
        job?.cancel()
        if (_voiceState.value.pendingSpokenTask != null) {
            _voiceState.update {
                it.copy(
                    pendingSpokenTask = null,
                    currentModeLabel = if (it.isLiveSessionActive) "Live: Listening" else "Cancelled",
                    lastChatEmotion = AgentEmotion.IDLE
                )
            }
            appendLog("VOICE_TASK", true, "Cancelled spoken task before start.")
        }
    }

    fun clearConversationMemory() {
        conversationMemory.clear()
        activeInputTranscriptId = null
        activeOutputTranscriptId = null
        activeInputTranscriptBuffer.clear()
        activeOutputTranscriptBuffer.clear()
        _voiceState.update {
            it.copy(
                transcriptHistory = emptyList(),
                lastTranscript = "",
                partialTranscript = "",
                voiceError = null,
                currentModeLabel = if (it.isLiveSessionActive) "Live: Listening" else "Offline"
            )
        }
        appendLog("CHAT", true, "Cleared in-memory conversation history.")
    }

    fun openAppForMicPermission(context: Context) {
        val intent = Intent(context, MainActivity::class.java).apply {
            putExtra(EXTRA_REQUEST_MIC, true)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
        }
        runCatching { context.startActivity(intent) }
    }

    fun onMicPermissionResult(context: Context, granted: Boolean) {
        ensureInitialized(context)
        if (granted) {
            _voiceState.update { it.copy(voiceError = null) }
            appendLog("MIC", true, "Microphone permission granted.")
            // Re-promote running foreground service from foreground Activity so Android 14+ grants microphone WIU capability.
            if (isOverlayVisible.value) {
                AgentForegroundService.showOverlay(context.applicationContext)
            }
        } else {
            val msg = "Microphone permission denied. Voice input stays disabled until allowed."
            _voiceState.update { it.copy(voiceError = msg, currentModeLabel = "Mic Denied") }
            appendLog("MIC", false, msg)
        }
    }

    /**
     * Sends typed chat/commands over the active Gemini Live WebSocket if connected,
     * or falls back cleanly to the offline/REST router when Live voice is idle.
     */
    private fun maybePlayDirectPetAnimation(text: String) {
        val lower = text.lowercase()
        when {
            listOf("thank you", "thanks", "dance", "i'm happy", "i am happy", "so happy").any(lower::contains) ->
                playPetAnimation(com.example.tamogachi.avatar.PetAnimation.DANCE)
            listOf("goodbye", "good bye", "bye", "go idle", "go to idle", "fly away").any(lower::contains) ->
                playPetAnimation(com.example.tamogachi.avatar.PetAnimation.FLY)
        }
    }

    fun submitSpokenOrChatText(context: Context, rawText: String) {
        ensureInitialized(context)
        val clean = rawText.trim()
        if (clean.isEmpty()) return
        if (!_voiceState.value.isLiveSessionActive) maybePlayDirectPetAnimation(clean)

        val client = geminiLiveClient
        if (_voiceState.value.isLiveSessionActive && client?.isReady() == true) {
            appendTranscriptMessage(isUser = true, text = clean, modeLabel = "Live")
            _voiceState.update { it.copy(lastTranscript = clean, voiceError = null) }
            if (VoiceCommandMatcher.isStopOrCancelCommand(clean) && loopState.value.isRunning) {
                stopAutonomousTask(context.applicationContext, "Stopped by command: \"$clean\".")
            }
            petSoundEffects?.play(LiveSfxSynthesizer.EffectType.SPEECH_END_CHIRP)
            _voiceState.update {
                it.copy(
                    livePhase = LiveSessionPhase.THINKING,
                    currentModeLabel = "Live: Thinking..."
                )
            }
            if (!client.sendClientTextTurn(clean)) {
                _voiceState.update { it.copy(voiceError = "Failed to send message over Live WebSocket.") }
            }
            return
        }

        handleSpokenTranscript(context.applicationContext, clean)
    }

    private fun handleLiveConnectionChanged(state: LiveConnectionState, message: String?) {
        runtimeScope.launch {
            when (state) {
                LiveConnectionState.CONNECTING -> {
                    _voiceState.update {
                        it.copy(
                            livePhase = LiveSessionPhase.CONNECTING,
                            currentModeLabel = "Live: Connecting..."
                        )
                    }
                }

                LiveConnectionState.READY -> {
                    if (geminiLiveClient?.isSessionActive() == true) {
                        liveAudioEngine?.startFullDuplex()
                        _voiceState.update {
                            it.copy(
                                isLiveSessionActive = true,
                                isListening = !it.isMicMuted,
                                livePhase = LiveSessionPhase.LISTENING,
                                currentModeLabel = "Live: Listening",
                                voiceError = null
                            )
                        }
                    }
                }

                LiveConnectionState.RECONNECTING -> {
                    liveAudioEngine?.flushPlaybackForBargeIn()
                    _voiceState.update {
                        it.copy(
                            isSpeaking = false,
                            livePhase = LiveSessionPhase.RECONNECTING,
                            currentModeLabel = "Live: Reconnecting...",
                            voiceError = message
                        )
                    }
                    if (!message.isNullOrBlank()) {
                        appendLog("LIVE_WS", false, message)
                    }
                }

                LiveConnectionState.ERROR -> {
                    liveAudioEngine?.stopAll()
                    petSoundEffects?.play(LiveSfxSynthesizer.EffectType.ERROR_BOOP)
                    _voiceState.update {
                        it.copy(
                            isLiveSessionActive = false,
                            isListening = false,
                            isSpeaking = false,
                            activeToolName = null,
                            livePhase = LiveSessionPhase.ERROR,
                            currentModeLabel = "Live Error",
                            voiceError = message ?: "Live WebSocket disconnected."
                        )
                    }
                    if (!message.isNullOrBlank()) {
                        appendLog("LIVE_WS", false, message)
                    }
                    AgentForegroundService.current()?.onLiveSessionFinished()
                }

                LiveConnectionState.OFFLINE -> {
                    liveAudioEngine?.stopAll()
                    _voiceState.update {
                        it.copy(
                            isLiveSessionActive = false,
                            isListening = false,
                            isSpeaking = false,
                            activeToolName = null,
                            livePhase = LiveSessionPhase.OFFLINE,
                            currentModeLabel = if (loopState.value.isRunning) "Task" else "Offline",
                            voiceError = message ?: it.voiceError
                        )
                    }
                    AgentForegroundService.current()?.onLiveSessionFinished()
                }
            }
        }
    }

    private fun handleLiveServerEvent(appCtx: Context, event: LiveServerEvent) {
        when (event) {
            is LiveServerEvent.ModelAudioChunk -> {
                recordConversationActivity()
                if (settingsRepository?.currentSettings()?.voiceOutputEnabled != false) {
                    liveAudioEngine?.enqueueOutputAudioBase64(event.base64Pcm)
                }
            }

            LiveServerEvent.Interrupted -> {
                recordConversationActivity()
                // Instant barge-in: flush output buffer immediately on audio thread/queue,
                // then synchronize UI/transcript state on Main.
                liveAudioEngine?.flushPlaybackForBargeIn()
                petSoundEffects?.play(LiveSfxSynthesizer.EffectType.BARGE_IN)
                runtimeScope.launch {
                    activeOutputTranscriptId = null
                    activeOutputTranscriptBuffer.clear()
                    _voiceState.update { state ->
                        state.copy(
                            isSpeaking = false,
                            speechAudioLevel = 0f,
                            livePhase = if (state.isLiveSessionActive && !state.isMicMuted) {
                                LiveSessionPhase.LISTENING
                            } else {
                                LiveSessionPhase.OFFLINE
                            },
                            currentModeLabel = "Live: Listening (Interrupted)"
                        )
                    }
                    appendLog("LIVE_BARGE_IN", true, "User interrupted model speech; playback flushed.")
                }
            }

            is LiveServerEvent.InputTranscription -> {
                recordConversationActivity()
                runtimeScope.launch {
                    activeInputTranscriptBuffer.append(event.text)
                    val combined = activeInputTranscriptBuffer.toString().trim()
                    if (combined.isNotEmpty()) {
                        activeInputTranscriptId = upsertStreamingTranscriptMessage(
                            existingId = activeInputTranscriptId,
                            isUser = true,
                            text = combined,
                            modeLabel = "Live"
                        )
                        _voiceState.update { it.copy(lastTranscript = combined) }

                        if (VoiceCommandMatcher.isStopOrCancelCommand(combined)) {
                            cancelContinuousScroll("Stopped by live voice command: \"$combined\".")
                            if (loopState.value.isRunning) {
                                stopAutonomousTask(appCtx, "Stopped by live voice command: \"$combined\".")
                            }
                        }
                    }
                }
            }

            is LiveServerEvent.OutputTranscription -> {
                recordConversationActivity()
                runtimeScope.launch {
                    if (activeOutputTranscriptId == null) {
                        activeInputTranscriptId = null
                        activeInputTranscriptBuffer.clear()
                    }
                    activeOutputTranscriptBuffer.append(event.text)
                    val combined = activeOutputTranscriptBuffer.toString().trim()
                    if (combined.isNotEmpty()) {
                        activeOutputTranscriptId = upsertStreamingTranscriptMessage(
                            existingId = activeOutputTranscriptId,
                            isUser = false,
                            text = combined,
                            modeLabel = "Live"
                        )
                    }
                }
            }

            LiveServerEvent.TurnComplete -> {
                recordConversationActivity()
                liveAudioEngine?.markModelTurnComplete()
                runtimeScope.launch {
                    activeInputTranscriptId = null
                    activeOutputTranscriptId = null
                    activeInputTranscriptBuffer.clear()
                    activeOutputTranscriptBuffer.clear()
                    _voiceState.update { state ->
                        if (!state.isLiveSessionActive) state
                        else state.copy(
                            livePhase = if (state.isSpeaking) {
                                LiveSessionPhase.SPEAKING
                            } else if (state.isMicMuted) {
                                LiveSessionPhase.THINKING
                            } else {
                                LiveSessionPhase.LISTENING
                            },
                            currentModeLabel = if (state.isSpeaking) "Live: Speaking" else "Live: Listening"
                        )
                    }
                }
            }

            is LiveServerEvent.ToolCallRequested -> {
                recordConversationActivity()
                executeLiveToolCallsAsync(event.calls)
            }

            is LiveServerEvent.ToolCallCancelled -> {
                synchronized(cancelledToolCallIds) {
                    cancelledToolCallIds.addAll(event.ids)
                }
                appendLog("LIVE_TOOL", false, "Cancelled tool calls: ${event.ids.joinToString()}")
            }

            is LiveServerEvent.GoAway -> {
                appendLog("LIVE_WS", true, "Server requested session refresh (timeLeft=${event.timeLeft ?: "now"}). Reconnecting...")
            }

            LiveServerEvent.SetupComplete,
            is LiveServerEvent.ServerError,
            is LiveServerEvent.ParseError -> Unit
        }
    }

    private fun executeLiveToolCallsAsync(calls: List<LiveFunctionCall>) {
        if (calls.isEmpty()) return
        val callSummary = calls.joinToString(", ") { "${it.name}#${it.id.ifBlank { "?" }}" }
        PetLogger.d("Gemini Live received toolCall batch (${calls.size}): [$callSummary]")

        synchronized(pendingToolQueueLock) {
            pendingLiveToolCalls.addAll(calls)
        }
        startLiveToolWorkerIfNeeded()
    }

    private fun startLiveToolWorkerIfNeeded() {
        val executor = liveToolExecutor ?: return
        val client = geminiLiveClient ?: return
        if (!liveToolWorkerRunning.compareAndSet(false, true)) return

        val expectedGeneration = liveToolGeneration.get()
        activeLiveToolJob = runtimeScope.launch(Dispatchers.Default) {
            val responses = mutableListOf<LiveToolResponseItem>()
            var announcedToolUi = false
            var priorUiFailureMessage: String? = null

            val independentBatchTools = setOf(
                com.example.tamogachi.agent.voice.LiveToolDeclarations.TOOL_OPEN_APP,
                com.example.tamogachi.agent.voice.LiveToolDeclarations.TOOL_ADJUST_VOLUME,
                com.example.tamogachi.agent.voice.LiveToolDeclarations.TOOL_GET_PET_STATUS,
                com.example.tamogachi.agent.voice.LiveToolDeclarations.TOOL_START_SCREEN_SHARE,
                com.example.tamogachi.agent.voice.LiveToolDeclarations.TOOL_STOP_SCREEN_SHARE,
                com.example.tamogachi.agent.voice.LiveToolDeclarations.TOOL_ENTER_BLINDS_MODE,
                com.example.tamogachi.agent.voice.LiveToolDeclarations.TOOL_EXIT_BLINDS_MODE,
                com.example.tamogachi.agent.voice.LiveToolDeclarations.TOOL_STOP_PHONE_TASK,
                com.example.tamogachi.agent.voice.LiveToolDeclarations.TOOL_END_LIVE_CONVERSATION,
                com.example.tamogachi.agent.voice.LiveToolDeclarations.TOOL_VERIFY_APPROVAL_PIN,
                com.example.tamogachi.agent.voice.LiveToolDeclarations.TOOL_READ_NOTIFICATIONS,
                com.example.tamogachi.agent.voice.LiveToolDeclarations.TOOL_DISMISS_NOTIFICATION
            )

            suspend fun executeOneQueuedCall(call: LiveFunctionCall) {
                if (liveToolGeneration.get() != expectedGeneration) return
                val cancelled = synchronized(cancelledToolCallIds) {
                    cancelledToolCallIds.remove(call.id)
                }
                if (cancelled) {
                    PetLogger.d("Live toolCall skipped (cancelled by server): ${call.name}#${call.id}")
                    return
                }

                if (priorUiFailureMessage != null && call.name !in independentBatchTools) {
                    val skippedResp = LiveToolResponseItem(
                        id = call.id,
                        name = call.name,
                        response = linkedMapOf(
                            "output" to linkedMapOf<String, Any?>(
                                "success" to false,
                                "skipped_after_failure" to true,
                                "message" to "Skipped queued '${call.name}' because an earlier UI step failed or changed screens ($priorUiFailureMessage)."
                            )
                        )
                    )
                    responses.add(skippedResp)
                    return
                }

                when (val decision = liveToolDeduplicator.begin(call)) {
                    LiveToolCallDeduplicator.BeginDecision.SkipInFlightSameId -> {
                        PetLogger.d("LIVE_TOOL_DEDUP skipped in-flight call id=${call.id} (${call.name})")
                    }

                    is LiveToolCallDeduplicator.BeginDecision.ReturnDeduplicated -> {
                        PetLogger.d("LIVE_TOOL_DEDUP skipped duplicate ${call.name}#${call.id}; returning cached/idempotent result.")
                        appendLog("LIVE_TOOL_DEDUP", true, "Skipped duplicate ${call.name} (already executed).")
                        responses.add(decision.response)
                    }

                    LiveToolCallDeduplicator.BeginDecision.Execute -> {
                        if (!announcedToolUi) {
                            announcedToolUi = true
                            petSoundEffects?.play(LiveSfxSynthesizer.EffectType.TASK_START)
                            _voiceState.update {
                                it.copy(
                                    livePhase = LiveSessionPhase.EXECUTING_TOOL,
                                    activeToolName = call.name,
                                    currentModeLabel = "Live Tool: ${call.name}"
                                )
                            }
                            AgentForegroundService.current()?.refreshNotificationForCurrentState()
                        } else {
                            _voiceState.update {
                                it.copy(
                                    activeToolName = call.name,
                                    currentModeLabel = "Live Tool: ${call.name}"
                                )
                            }
                        }

                        var result: LiveToolResponseItem? = null
                        var completed = false
                        try {
                            result = executor.execute(call)
                            completed = true
                            responses.add(result)
                            if (call.name !in independentBatchTools) {
                                @Suppress("UNCHECKED_CAST")
                                val outputMap = result.response["output"] as? Map<String, Any?>
                                if (outputMap?.get("success") == false) {
                                    priorUiFailureMessage = (outputMap["message"] as? String) ?: "${call.name} failed"
                                }
                            }
                        } finally {
                            liveToolDeduplicator.finish(call, result, executed = completed)
                        }
                    }
                }
            }

            try {
                // Short coalesce window collects back-to-back toolCall frames emitted within the same turn.
                delay(110.milliseconds)

                while (liveToolGeneration.get() == expectedGeneration) {
                    var nextCall = synchronized(pendingToolQueueLock) {
                        if (pendingLiveToolCalls.isNotEmpty()) pendingLiveToolCalls.removeFirst() else null
                    }
                    if (nextCall == null) {
                        // Brief settle check in case another toolCall frame arrived while the prior tool ran.
                        delay(120.milliseconds)
                        nextCall = synchronized(pendingToolQueueLock) {
                            if (pendingLiveToolCalls.isNotEmpty()) pendingLiveToolCalls.removeFirst() else null
                        }
                        if (nextCall == null) break
                    }

                    executeOneQueuedCall(nextCall)

                    if (responses.size >= 10 &&
                        liveToolGeneration.get() == expectedGeneration &&
                        client.isReady()
                    ) {
                        client.sendToolResponses(responses.toList())
                        responses.clear()
                    }
                }

                if (responses.isNotEmpty() &&
                    liveToolGeneration.get() == expectedGeneration &&
                    client.isReady()
                ) {
                    client.sendToolResponses(responses.toList())
                }
            } finally {
                val hasMore = synchronized(pendingToolQueueLock) {
                    if (liveToolGeneration.get() != expectedGeneration) {
                        pendingLiveToolCalls.clear()
                    }
                    pendingLiveToolCalls.isNotEmpty()
                }
                if (activeLiveToolJob === coroutineContext[Job]) {
                    activeLiveToolJob = null
                }
                liveToolWorkerRunning.set(false)
                _voiceState.update { state ->
                    val nextPhase = when {
                        !state.isLiveSessionActive -> LiveSessionPhase.OFFLINE
                        state.isSpeaking -> LiveSessionPhase.SPEAKING
                        else -> LiveSessionPhase.THINKING
                    }
                    state.copy(
                        activeToolName = null,
                        livePhase = nextPhase,
                        currentModeLabel = if (state.isLiveSessionActive) "Live: ${nextPhase.label}" else state.currentModeLabel
                    )
                }
                AgentForegroundService.current()?.refreshNotificationForCurrentState()
                if (hasMore && liveToolGeneration.get() == expectedGeneration && client.isReady()) {
                    startLiveToolWorkerIfNeeded()
                }
            }
        }
    }

    private fun upsertStreamingTranscriptMessage(
        existingId: Long?,
        isUser: Boolean,
        text: String,
        modeLabel: String?
    ): Long {
        if (existingId != null) {
            var updated = false
            _voiceState.update { state ->
                val list = state.transcriptHistory.map { item ->
                    if (item.id == existingId) {
                        updated = true
                        item.copy(text = text)
                    } else {
                        item
                    }
                }
                state.copy(transcriptHistory = list)
            }
            if (updated) return existingId
        }
        val msg = ChatMessage(
            id = chatIdCounter.incrementAndGet(),
            isUser = isUser,
            text = text,
            modeLabel = modeLabel
        )
        _voiceState.update { state ->
            state.copy(
                transcriptHistory = (state.transcriptHistory + msg).takeLast(MAX_UI_TRANSCRIPT_MESSAGES)
            )
        }
        return msg.id
    }

    private fun handleSpokenTranscript(appCtx: Context, transcript: String) {
        if (!_voiceState.value.isLiveSessionActive) maybePlayDirectPetAnimation(transcript)
        appendTranscriptMessage(isUser = true, text = transcript, modeLabel = null)
        _voiceState.update { it.copy(lastTranscript = transcript, voiceError = null) }

        val currentLoop = loopState.value
        if (currentLoop.isRunning) {
            if (VoiceCommandMatcher.isStopOrCancelCommand(transcript)) {
                stopAutonomousTask(appCtx, "Stopped by voice command: \"$transcript\".")
                val reply = "Stopped."
                appendTranscriptMessage(isUser = false, text = reply, modeLabel = "Stop")
                _voiceState.update { it.copy(currentModeLabel = "Stopped") }
                speakIfVoiceEnabled(reply)
            } else if (currentLoop.phase == AgentLoopPhase.WAITING_CONFIRMATION) {
                val msg = "Tap Approve or Deny in the panel. Voice approval is disabled for safety."
                appendTranscriptMessage(isUser = false, text = msg, modeLabel = "Safety")
                speakIfVoiceEnabled("Tap Approve in the panel.")
            } else {
                val msg = "Task is running. Say 'stop' or tap STOP AGENT."
                appendTranscriptMessage(isUser = false, text = msg, modeLabel = "Task")
            }
            return
        }

        val router = voiceRouterClient ?: return
        val repo = settingsRepository ?: return
        val petRepo = petRepository ?: return

        runtimeScope.launch {
            _voiceState.update {
                it.copy(
                    isRouting = true,
                    currentModeLabel = "Thinking...",
                    voiceError = null
                )
            }

            val currentSettings = repo.currentSettings()
            val history = if (currentSettings.conversationMemoryEnabled) {
                conversationMemory.snapshot()
            } else {
                emptyList()
            }

            val raw = router.routeUtterance(
                VoiceRouteRequest(
                    transcript = transcript,
                    history = history,
                    petStats = petRepo.stats.value
                )
            )

            _voiceState.update { it.copy(isRouting = false) }

            when (raw) {
                is VoiceRouterRawResult.Error -> {
                    _voiceState.update {
                        it.copy(
                            currentModeLabel = "Error",
                            voiceError = raw.message,
                            lastChatEmotion = AgentEmotion.CONFUSED
                        )
                    }
                    appendTranscriptMessage(isUser = false, text = raw.message, modeLabel = "Error")
                    appendLog("VOICE_ROUTER", false, raw.message)
                }

                is VoiceRouterRawResult.Success -> {
                    val decision = VoiceRouterValidator.parseOrClarify(raw.rawText)
                    when (decision.mode) {
                        VoiceRouteMode.CHAT,
                        VoiceRouteMode.CLARIFY -> {
                            petRepo.recordUserInteraction()
                            if (currentSettings.conversationMemoryEnabled) {
                                conversationMemory.addMessage(
                                    isUser = true,
                                    text = transcript,
                                    modeLabel = decision.mode.wireValue
                                )
                                conversationMemory.addMessage(
                                    isUser = false,
                                    text = decision.reply,
                                    modeLabel = decision.mode.wireValue
                                )
                            }
                            val modeTag = if (decision.mode == VoiceRouteMode.CHAT) "Chat" else "Clarify"
                            appendTranscriptMessage(isUser = false, text = decision.reply, modeLabel = modeTag)
                            _voiceState.update {
                                it.copy(
                                    currentModeLabel = modeTag,
                                    lastChatEmotion = decision.emotion
                                )
                            }
                            holdChatEmotionBriefly(decision.emotion)
                            speakIfVoiceEnabled(decision.reply)
                            appendLog("VOICE_$modeTag", true, decision.reply)
                        }

                        VoiceRouteMode.TASK -> {
                            val goal = decision.taskGoal ?: transcript
                            appendTranscriptMessage(
                                isUser = false,
                                text = "Starting task in 3s: \"$goal\"",
                                modeLabel = "Task"
                            )
                            appendLog("VOICE_TASK", true, "Recognized task goal: \"$goal\"")
                            startPendingSpokenTaskCountdown(appCtx, goal)
                        }
                    }
                }
            }
        }
    }

    private fun startPendingSpokenTaskCountdown(appCtx: Context, goal: String) {
        pendingTaskJob?.cancel()
        pendingTaskJob = runtimeScope.launch {
            for (rem in SPOKEN_TASK_COUNTDOWN_SECONDS downTo 1) {
                _voiceState.update {
                    it.copy(
                        pendingSpokenTask = PendingSpokenTask(goal = goal, secondsRemaining = rem),
                        currentModeLabel = "Task (${rem}s)",
                        lastChatEmotion = AgentEmotion.THINKING
                    )
                }
                delay(1.seconds)
            }
            _voiceState.update {
                it.copy(
                    pendingSpokenTask = null,
                    currentModeLabel = "Task",
                    lastChatEmotion = null
                )
            }
            pendingTaskJob = null
            startAutonomousTask(appCtx, goal)
        }
    }

    private fun holdChatEmotionBriefly(emotion: AgentEmotion) {
        chatEmotionHoldJob?.cancel()
        chatEmotionHoldJob = runtimeScope.launch {
            // Wait slightly past speech start/completion before returning to idle.
            delay(4500.milliseconds)
            _voiceState.update { it.copy(lastChatEmotion = null) }
        }
    }

    private fun speakIfVoiceEnabled(text: String) {
        val current = settingsRepository?.currentSettings() ?: return
        if (!current.voiceOutputEnabled) return
        speechOutputManager?.speak(
            text = text,
            speed = current.speechSpeed,
            languageTag = current.recognitionLanguage
        )
    }

    private fun appendTranscriptMessage(isUser: Boolean, text: String, modeLabel: String?) {
        val msg = ChatMessage(
            id = chatIdCounter.incrementAndGet(),
            isUser = isUser,
            text = text,
            modeLabel = modeLabel
        )
        _voiceState.update { state ->
            state.copy(
                transcriptHistory = (state.transcriptHistory + msg).takeLast(MAX_UI_TRANSCRIPT_MESSAGES)
            )
        }
    }

    // --- Phase 3 Overlay & Pet Controls ---

    fun canDrawOverlays(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun showOverlay(context: Context): Boolean {
        ensureInitialized(context)
        if (!canDrawOverlays(context)) {
            appendLog("OVERLAY", false, "Grant 'Appear on top' permission before showing Pet.")
            return false
        }
        AgentForegroundService.showOverlay(context.applicationContext)
        appendLog("OVERLAY", true, "Showing floating Tamagotchi face in standby mode.")
        return true
    }

    fun hideOverlay(context: Context) {
        ensureInitialized(context)
        stopSpeaking()
        cancelVoiceListening()
        com.example.tamogachi.overlay.AmbientBlindsActivity.closeIfShowing()
        AgentForegroundService.hideOverlay(context.applicationContext)
        appendLog("OVERLAY", true, "Floating Tamagotchi face hidden.")
    }

    internal fun showOverlayInternal(): Boolean =
        overlayManager?.show() == true

    internal fun hideOverlayInternal() {
        com.example.tamogachi.overlay.AmbientBlindsActivity.closeIfShowing()
        overlayManager?.hide()
    }

    internal fun onBlindsActivityVisibilityChanged(visible: Boolean) {
        overlayManager?.syncExternalBlindsState(visible)
    }

    fun onBlindsScreenTapped(context: Context) {
        ensureInitialized(context)
        recordConversationActivity()
        val state = _voiceState.value
        if (state.isSpeaking) {
            stopSpeaking()
            return
        }
        petRepository?.recordUserInteraction()
        when {
            !hasRecordAudioPermission(context) -> {
                exitBlindsMode(context)
                openAppForMicPermission(context.applicationContext)
            }
            state.isLiveSessionActive || state.livePhase == LiveSessionPhase.CONNECTING || state.livePhase == LiveSessionPhase.RECONNECTING ->
                stopLiveVoice(context)
            else ->
                startVoiceListening(context)
        }
    }

    fun enterBlindsMode(context: Context): Boolean {
        ensureInitialized(context)
        if (!canDrawOverlays(context)) {
            appendLog("BLINDS", false, "Grant 'Appear on top' permission before putting Blinds.")
            return false
        }
        recordConversationActivity()
        cancelContinuousScroll("Entered Ambient Blinds.")
        if (_voiceState.value.isScreenSharing) {
            stopScreenShare(context)
        }
        val mgr = overlayManager
        if (mgr != null && mgr.isVisible.value) {
            mgr.enterBlindsMode()
        } else {
            AgentForegroundService.showOverlay(context.applicationContext)
            com.example.tamogachi.overlay.AmbientBlindsActivity.launch(context.applicationContext)
            runtimeScope.launch {
                delay(220.milliseconds)
                overlayManager?.syncExternalBlindsState(true)
            }
        }
        appendLog("BLINDS", true, "Ambient Blinds desk display active.")
        return true
    }

    fun exitBlindsMode(context: Context): Boolean {
        ensureInitialized(context)
        recordConversationActivity()
        com.example.tamogachi.overlay.AmbientBlindsActivity.closeIfShowing()
        overlayManager?.exitBlindsMode()
        appendLog("BLINDS", true, "Exited Ambient Blinds to Bubble mode.")
        return true
    }

    private suspend fun exitBlindsModeForPhoneAction(): Boolean {
        val wasBlinds = (overlayManager?.isBlindsActive?.value == true) ||
            com.example.tamogachi.overlay.AmbientBlindsActivity.isShowing()
        com.example.tamogachi.overlay.AmbientBlindsActivity.closeIfShowing()
        overlayManager?.exitBlindsMode()
        if (wasBlinds) {
            delay(240.milliseconds)
            appendLog("BLINDS", true, "Switched Blinds -> Bubble for phone action.")
        }
        return true
    }

    fun setPreviewExpression(expression: AvatarExpression?) {
        _previewOverride.value = expression
    }

    fun recordPetInteraction() {
        recordConversationActivity()
        stopSpeaking()
        petRepository?.recordUserInteraction()
    }

    // --- Phase 2 Autonomous Task Controls ---

    fun startAutonomousTask(context: Context, goal: String): Boolean {
        ensureInitialized(context)
        recordConversationActivity()
        overlayManager?.exitBlindsMode()
        cancelPendingSpokenTask()
        val cleanGoal = goal.trim()
        if (cleanGoal.isEmpty()) {
            appendLog("AGENT", false, "Enter a goal before starting.")
            return false
        }
        if (!_isServiceConnected.value) {
            appendLog("AGENT", false, "Enable PetAgent Accessibility before starting a task.")
            return false
        }
        val repo = settingsRepository
        if (repo == null || !repo.currentSettings().hasApiKey) {
            appendLog("AGENT", false, "Missing Gemini API key. Paste your key in Settings first.")
            return false
        }

        val currentLoop = loopController?.state?.value
        if (currentLoop?.isRunning == true &&
            LiveToolCallDeduplicator.normalizeGoal(currentLoop.goal) ==
            LiveToolCallDeduplicator.normalizeGoal(cleanGoal)
        ) {
            appendLog(
                "AGENT",
                true,
                "Ignoring duplicate start for already-running goal \"$cleanGoal\" (step ${currentLoop.currentStep}/${currentLoop.maxSteps})."
            )
            return true
        }

        if (com.example.tamogachi.avatar.classifyTaskAction(cleanGoal) == com.example.tamogachi.avatar.AvatarTaskAction.SEARCH) {
            playPetAnimation(com.example.tamogachi.avatar.PetAnimation.SEARCH)
        }
        _previewOverride.value = null
        _voiceState.update { it.copy(currentModeLabel = "Task", lastChatEmotion = null) }
        if (repo.currentSettings().liveScreenShareAutoStart &&
            _voiceState.value.isLiveSessionActive &&
            !_voiceState.value.isScreenSharing
        ) {
            if (!tryStartAccessibilityScreenShare(context)) {
                openAppForScreenSharePermission(context.applicationContext)
            }
        }
        appendLog("AGENT", true, "Starting autonomous goal: \"$cleanGoal\"")
        AgentForegroundService.startTask(context.applicationContext, cleanGoal)
        return true
    }

    internal fun runGoalInsideService(goal: String) {
        val controller = loopController ?: return
        val currentSettings = settingsRepository?.currentSettings() ?: AgentSettings()
        controller.start(goal = goal, settings = currentSettings)
    }

    fun stopAutonomousTask(context: Context, reason: String = "Stopped by user.") {
        cancelContinuousScroll(reason)
        cancelPendingSpokenTask()
        loopController?.stop(reason)
        AgentForegroundService.stopTask(context.applicationContext)
    }

    internal fun onForegroundStopRequested(reason: String) {
        cancelPendingSpokenTask()
        loopController?.stop(reason)
    }

    internal fun onForegroundServiceDestroyed() {
        val current = loopController?.state?.value
        if (current?.isRunning == true) {
            loopController?.stop("Foreground service destroyed.")
        }
        stopLiveVoiceInternal()
        speechInputManager?.destroy()
        speechOutputManager?.shutdown()
    }

    fun resolveConfirmation(approved: Boolean) {
        val exec = liveToolExecutor
        val state = loopController?.state?.value
        if (exec != null && state?.pendingConfirmation?.stepNumber == 0) {
            runtimeScope.launch {
                val outcome = exec.resolvePendingSensitiveAction(approved)
                if (outcome != null && _voiceState.value.isLiveSessionActive) {
                    val note = if (outcome.approved) {
                        "[System update: User tapped Approve; executed '${outcome.summary}' (${outcome.message}). Reply in 1-4 words.]"
                    } else {
                        "[System update: User tapped Deny; cancelled '${outcome.summary}'. Reply in 1-4 words.]"
                    }
                    geminiLiveClient?.sendClientTextTurn(note)
                }
            }
            return
        }
        loopController?.resolveConfirmation(approved)
    }

    private fun scheduleGracefulLiveDisconnect(appCtx: Context) {
        if (gracefulLiveDisconnectJob?.isActive == true) return
        gracefulLiveDisconnectJob = runtimeScope.launch {
            // Allow the toolResponse to send and any short spoken "Bye!" audio to play out cleanly.
            delay(500.milliseconds)
            val deadlineMs = System.currentTimeMillis() + 3_500L
            var quietStreak = 0
            while (isActive && _voiceState.value.isLiveSessionActive && System.currentTimeMillis() < deadlineMs) {
                val v = _voiceState.value
                if (!v.isSpeaking && v.livePhase != LiveSessionPhase.EXECUTING_TOOL) {
                    quietStreak++
                    if (quietStreak >= 3) break
                } else {
                    quietStreak = 0
                }
                delay(200.milliseconds)
            }
            if (_voiceState.value.isLiveSessionActive) {
                appendLog("LIVE_WS", true, "Closed Live session cleanly to idle after goodbye.")
                stopLiveVoice(appCtx)
            }
        }
    }

    // --- Settings & Saved Runs ---

    fun saveApiKey(rawKey: String) {
        settingsRepository?.saveApiKey(rawKey)
    }

    fun clearApiKey() {
        settingsRepository?.clearApiKey()
    }

    fun saveApprovalPin(rawPin: String) {
        settingsRepository?.saveApprovalPin(rawPin)
    }

    fun clearApprovalPin() {
        settingsRepository?.clearApprovalPin()
    }

    fun isNotificationAccessEnabled(context: Context): Boolean =
        PetNotificationListenerService.isEnabledInSystem(context)

    fun openNotificationAccessSettings(context: Context) {
        PetNotificationListenerService.openSettings(context)
    }

    fun updateSettings(
        modelName: String,
        maxSteps: Int,
        sendScreenshots: Boolean,
        confirmationTimeoutSeconds: Int,
        voiceOutputEnabled: Boolean,
        speechSpeed: Float,
        recognitionLanguage: String,
        spokenTaskUpdates: Boolean,
        conversationMemoryEnabled: Boolean,
        liveModelName: String = settings.value.liveModelName,
        liveVoiceName: String = settings.value.liveVoiceName,
        liveAutoReconnect: Boolean = settings.value.liveAutoReconnect,
        liveScreenShareAutoStart: Boolean = settings.value.liveScreenShareAutoStart,
        autoBlindsEnabled: Boolean = settings.value.autoBlindsEnabled,
        autoBlindsTimeoutSeconds: Int = settings.value.autoBlindsTimeoutSeconds,
        lockScreenCompanionEnabled: Boolean = settings.value.lockScreenCompanionEnabled,
        lockScreenActivityFallbackEnabled: Boolean = settings.value.lockScreenActivityFallbackEnabled,
        petSfxEnabled: Boolean = settings.value.petSfxEnabled,
        petSfxVolume: Float = settings.value.petSfxVolume,
        lockScreenSoundEnabled: Boolean = settings.value.lockScreenSoundEnabled
    ) {
        settingsRepository?.updateSettings(
            modelName = modelName,
            maxSteps = maxSteps,
            sendScreenshots = sendScreenshots,
            confirmationTimeoutSeconds = confirmationTimeoutSeconds,
            voiceOutputEnabled = voiceOutputEnabled,
            speechSpeed = speechSpeed,
            recognitionLanguage = recognitionLanguage,
            spokenTaskUpdates = spokenTaskUpdates,
            conversationMemoryEnabled = conversationMemoryEnabled,
            liveModelName = liveModelName,
            liveVoiceName = liveVoiceName,
            liveAutoReconnect = liveAutoReconnect,
            liveScreenShareAutoStart = liveScreenShareAutoStart,
            autoBlindsEnabled = autoBlindsEnabled,
            autoBlindsTimeoutSeconds = autoBlindsTimeoutSeconds,
            lockScreenCompanionEnabled = lockScreenCompanionEnabled,
            lockScreenActivityFallbackEnabled = lockScreenActivityFallbackEnabled,
            petSfxEnabled = petSfxEnabled,
            petSfxVolume = petSfxVolume,
            lockScreenSoundEnabled = lockScreenSoundEnabled
        )
    }

    fun clearSavedRuns() {
        taskRunLogger?.clearRuns()
    }

    fun isServiceEnabledInSystem(context: Context): Boolean {
        if (_isServiceConnected.value) return true
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
            ?: return false
        val expected = ComponentName(context, PetAccessibilityService::class.java)
        val enabledServices = am.getEnabledAccessibilityServiceList(
            AccessibilityServiceInfo.FEEDBACK_ALL_MASK
        )
        return enabledServices.any { info ->
            val serviceInfo = info.resolveInfo?.serviceInfo ?: return@any false
            ComponentName(serviceInfo.packageName, serviceInfo.name) == expected
        }
    }

    override fun latestSnapshot(): ScreenSnapshot? = perceiver?.latestSnapshot()

    override fun captureScreen(): ScreenSnapshot {
        val activePerceiver = perceiver
            ?: return ScreenSnapshot(
                snapshotId = 0L,
                timestampMs = System.currentTimeMillis(),
                status = PerceptionStatus.SERVICE_NOT_CONNECTED,
                packageName = null,
                windowTitle = null,
                note = "AgentRuntime not initialized."
            )
        val snapshot = activePerceiver.captureScreen()
        _lastSnapshot.value = snapshot

        val summary = when (snapshot.status) {
            PerceptionStatus.SUCCESS ->
                "Captured ${snapshot.compactElements.size} compact / ${snapshot.allElements.size} total " +
                    "in ${snapshot.packageName ?: "unknown"}"
            else ->
                "${snapshot.status.name}: ${snapshot.note ?: "No details"}"
        }
        appendLog(
            category = "PERCEIVE",
            success = snapshot.status == PerceptionStatus.SUCCESS,
            message = summary
        )
        return snapshot
    }

    override suspend fun captureScreenshotBase64(): String? =
        perceiver?.captureScreenshotBase64()

    override suspend fun performBack(): ActionResult =
        runAction { it.performBack() }

    override suspend fun performHome(): ActionResult =
        runAction { it.performHome() }

    override suspend fun performRecents(): ActionResult =
        runAction { it.performRecents() }

    override suspend fun clickElementByIndex(index: Int): ActionResult =
        runAction { it.clickElementByIndex(index) }

    override suspend fun tapAt(x: Float, y: Float): ActionResult =
        runAction { it.tapAt(x, y) }

    override suspend fun swipe(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long
    ): ActionResult =
        runAction { it.swipe(startX, startY, endX, endY, durationMs) }

    override suspend fun typeText(text: String): ActionResult =
        runAction { it.typeText(text) }

    override suspend fun scrollForward(): ActionResult =
        runAction { it.scrollForward() }

    override suspend fun scrollBackward(): ActionResult =
        runAction { it.scrollBackward() }

    override suspend fun openApp(packageName: String): ActionResult =
        runAction { it.openApp(packageName) }

    override suspend fun openSettingsPanel(settingKey: String): ActionResult =
        runAction { it.openSettingsPanel(settingKey) }

    override suspend fun screenDimensions(): Pair<Int, Int> =
        actionPerformer?.screenDimensions() ?: (1080 to 2340)

    override suspend fun tapPercent(xPercent: Float, yPercent: Float): ActionResult =
        runAction { it.tapPercent(xPercent, yPercent) }

    override suspend fun swipeDirection(direction: String, durationMs: Long): ActionResult =
        runAction { it.swipeDirection(direction, durationMs) }

    override suspend fun swipePercent(
        startXPercent: Float,
        startYPercent: Float,
        endXPercent: Float,
        endYPercent: Float,
        durationMs: Long
    ): ActionResult =
        runAction { it.swipePercent(startXPercent, startYPercent, endXPercent, endYPercent, durationMs) }

    override suspend fun adjustVolume(
        direction: String,
        percent: Int?,
        stream: String,
        steps: Int
    ): ActionResult =
        runAction { it.adjustVolume(direction, percent, stream, steps) }

    override suspend fun clickByText(query: String): ActionResult =
        runAction { it.clickByText(query) }

    override suspend fun typeTextAndSubmit(text: String, submit: Boolean): ActionResult =
        runAction { it.typeTextAndSubmit(text, submit) }

    override suspend fun submitOrPressEnter(): ActionResult =
        runAction { it.submitOrPressEnter() }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    fun appendInfoLog(category: String, message: String) {
        appendLog(category = category, success = true, message = message)
    }

    private suspend fun runAction(
        block: suspend (ActionPerformer) -> ActionResult
    ): ActionResult {
        val performer = actionPerformer
        if (performer == null) {
            val result = ActionResult(
                success = false,
                actionName = "ACTION",
                message = "AgentRuntime not initialized yet."
            )
            appendLog(result.actionName, false, result.message)
            return result
        }
        val result = block(performer)
        appendLog(
            category = result.actionName,
            success = result.success,
            message = result.message
        )
        return result
    }

    private fun appendLog(category: String, success: Boolean, message: String) {
        val entry = AgentLogEntry(
            id = logIdCounter.incrementAndGet(),
            timestampMs = System.currentTimeMillis(),
            category = category,
            success = success,
            message = message
        )
        _logs.update { current ->
            (listOf(entry) + current).take(MAX_LOG_ENTRIES)
        }
    }
}
