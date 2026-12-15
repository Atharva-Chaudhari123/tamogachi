package com.example.tamogachi.agent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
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
import com.example.tamogachi.agent.perception.ScreenPerceiver
import com.example.tamogachi.agent.pet.PetRepository
import com.example.tamogachi.agent.pet.PetStats
import com.example.tamogachi.agent.util.PetLogger
import com.example.tamogachi.agent.voice.ChatMessage
import com.example.tamogachi.agent.voice.ConversationMemory
import com.example.tamogachi.agent.voice.GeminiVoiceRouterClient
import com.example.tamogachi.agent.voice.PendingSpokenTask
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Clean facade connecting the Android AccessibilityService, ForegroundService,
 * FloatingOverlayManager, LLM loop, Voice I/O, Pet stats, and UI.
 */
object AgentRuntime : ScreenPerceiver, ActionPerformer {

    private const val MAX_LOG_ENTRIES = 100
    private const val MAX_UI_TRANSCRIPT_MESSAGES = 20
    private const val SPOKEN_TASK_COUNTDOWN_SECONDS = 3
    const val EXTRA_REQUEST_MIC = "extra_request_mic"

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

    private val _voiceState = MutableStateFlow(VoiceUiState())
    val voiceState: StateFlow<VoiceUiState> = _voiceState.asStateFlow()

    private val _fallbackSettings = MutableStateFlow(AgentSettings())
    private val _fallbackLoopState = MutableStateFlow(AgentLoopState())
    private val _fallbackRuns = MutableStateFlow<List<TaskRunRecord>>(emptyList())
    private val _fallbackPetStats = MutableStateFlow(PetStats())
    private val _fallbackOverlayVisible = MutableStateFlow(false)

    private val conversationMemory = ConversationMemory()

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
    private var pendingTaskJob: Job? = null

    @Volatile
    private var chatEmotionHoldJob: Job? = null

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
                }
            )

            val overlay = FloatingOverlayManager(
                appContext = appCtx,
                settingsRepository = repo,
                petRepository = petRepo,
                loopStateFlow = controller.state,
                voiceStateFlow = _voiceState.asStateFlow(),
                previewOverrideFlow = _previewOverride.asStateFlow(),
                onStartGoal = { goal -> startAutonomousTask(appCtx, goal) },
                onStopTask = { stopAutonomousTask(appCtx) },
                onApproveConfirmation = { resolveConfirmation(true) },
                onDenyConfirmation = { resolveConfirmation(false) },
                onHideRequested = { hideOverlay(appCtx) },
                onMicTap = {
                    if (_voiceState.value.isListening) {
                        cancelVoiceListening()
                    } else {
                        startVoiceListening(appCtx)
                    }
                },
                onCancelPendingSpokenTask = { cancelPendingSpokenTask() },
                onStopSpeaking = { stopSpeaking() },
                onGrantMicPermission = { openAppForMicPermission(appCtx) }
            )

            speechOutputManager = ttsManager
            speechInputManager = sttManager
            voiceRouterClient = router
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
        _isServiceConnected.value = false
        PetLogger.w("PetAccessibilityService disconnected.")
        appendLog(
            category = "SERVICE",
            success = false,
            message = "Accessibility service disconnected."
        )
    }

    // --- Phase 4 Voice & Conversation Controls ---

    fun hasRecordAudioPermission(context: Context): Boolean {
        ensureInitialized(context)
        return speechInputManager?.hasRecordAudioPermission() == true
    }

    fun startVoiceListening(context: Context) {
        ensureInitialized(context)
        stopSpeaking()
        cancelPendingSpokenTask()
        _previewOverride.value = null
        _voiceState.update { it.copy(voiceError = null, partialTranscript = "") }

        val stt = speechInputManager ?: return
        if (!stt.hasRecordAudioPermission()) {
            val msg = "Can't hear you right now: Microphone permission is not granted."
            _voiceState.update { it.copy(voiceError = msg, currentModeLabel = "Mic Blocked") }
            appendLog("VOICE_IN", false, msg)
            return
        }

        val lang = settingsRepository?.currentSettings()?.recognitionLanguage
            ?: AgentSettings.DEFAULT_RECOGNITION_LANGUAGE
        stt.startListening(lang)
    }

    fun cancelVoiceListening() {
        speechInputManager?.cancelListening()
        _voiceState.update {
            it.copy(
                isListening = false,
                partialTranscript = "",
                currentModeLabel = if (loopState.value.isRunning) "Task" else "Idle"
            )
        }
    }

    fun stopSpeaking() {
        speechOutputManager?.stop()
        _voiceState.update { it.copy(isSpeaking = false) }
    }

    fun cancelPendingSpokenTask() {
        val job = pendingTaskJob
        pendingTaskJob = null
        job?.cancel()
        if (_voiceState.value.pendingSpokenTask != null) {
            _voiceState.update {
                it.copy(
                    pendingSpokenTask = null,
                    currentModeLabel = "Cancelled",
                    lastChatEmotion = AgentEmotion.IDLE
                )
            }
            appendLog("VOICE_TASK", true, "Cancelled spoken task before start.")
        }
    }

    fun clearConversationMemory() {
        conversationMemory.clear()
        _voiceState.update {
            it.copy(
                transcriptHistory = emptyList(),
                lastTranscript = "",
                voiceError = null,
                currentModeLabel = "Idle"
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
     * Handles a finalized spoken transcript (or text entered into chat/voice router).
     */
    fun submitSpokenOrChatText(context: Context, rawText: String) {
        ensureInitialized(context)
        val clean = rawText.trim()
        if (clean.isEmpty()) return
        handleSpokenTranscript(context.applicationContext, clean)
    }

    private fun handleSpokenTranscript(appCtx: Context, transcript: String) {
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
        AgentForegroundService.hideOverlay(context.applicationContext)
        appendLog("OVERLAY", true, "Floating Tamagotchi face hidden.")
    }

    internal fun showOverlayInternal(): Boolean =
        overlayManager?.show() == true

    internal fun hideOverlayInternal() {
        overlayManager?.hide()
    }

    fun setPreviewExpression(expression: AvatarExpression?) {
        _previewOverride.value = expression
    }

    fun recordPetInteraction() {
        stopSpeaking()
        petRepository?.recordUserInteraction()
    }

    // --- Phase 2 Autonomous Task Controls ---

    fun startAutonomousTask(context: Context, goal: String): Boolean {
        ensureInitialized(context)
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

        _previewOverride.value = null
        _voiceState.update { it.copy(currentModeLabel = "Task", lastChatEmotion = null) }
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
        speechInputManager?.destroy()
        speechOutputManager?.shutdown()
    }

    fun resolveConfirmation(approved: Boolean) {
        loopController?.resolveConfirmation(approved)
    }

    // --- Settings & Saved Runs ---

    fun saveApiKey(rawKey: String) {
        settingsRepository?.saveApiKey(rawKey)
    }

    fun clearApiKey() {
        settingsRepository?.clearApiKey()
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
        conversationMemoryEnabled: Boolean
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
            conversationMemoryEnabled = conversationMemoryEnabled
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
