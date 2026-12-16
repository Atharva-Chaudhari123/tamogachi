package com.example.tamogachi.agent.loop

import com.example.tamogachi.agent.action.ActionPerformer
import com.example.tamogachi.agent.config.AgentSettings
import com.example.tamogachi.agent.llm.AgentEmotion
import com.example.tamogachi.agent.llm.DecisionValidationResult
import com.example.tamogachi.agent.llm.DecisionValidator
import com.example.tamogachi.agent.llm.LlmClient
import com.example.tamogachi.agent.llm.LlmDecision
import com.example.tamogachi.agent.llm.LlmRawResult
import com.example.tamogachi.agent.llm.LlmStepRequest
import com.example.tamogachi.agent.llm.StepHistoryItem
import com.example.tamogachi.agent.logging.TaskRunLogger
import com.example.tamogachi.agent.model.ActionResult
import com.example.tamogachi.agent.model.PerceptionStatus
import com.example.tamogachi.agent.model.ScreenSnapshot
import com.example.tamogachi.agent.perception.ScreenPerceiver
import com.example.tamogachi.agent.safety.SensitiveActionPolicy
import com.example.tamogachi.agent.util.PetLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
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
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Pure stuck-detection tracker extracted so it can be unit-tested cleanly.
 */
class StuckDetector(
    private val maxRepeatedSameScreenAndAction: Int = 2,
    private val maxSameScreenWithoutChange: Int = 3
) {
    private var lastScreenKey: String? = null
    private var lastActionSig: String? = null
    private var sameScreenAndActionCount = 0
    private var sameScreenCount = 0

    fun recordAndCheck(screenKey: String, decision: LlmDecision): String? {
        if (decision.action == LlmDecision.ACTION_DONE || decision.action == LlmDecision.ACTION_FAIL) {
            return null
        }

        val actionSig = decision.actionSignature()
        if (screenKey == lastScreenKey) {
            sameScreenCount++
            if (actionSig == lastActionSig) {
                sameScreenAndActionCount++
            } else {
                sameScreenAndActionCount = 1
                lastActionSig = actionSig
            }
        } else {
            lastScreenKey = screenKey
            lastActionSig = actionSig
            sameScreenCount = 1
            sameScreenAndActionCount = 1
        }

        if (sameScreenAndActionCount >= maxRepeatedSameScreenAndAction) {
            return "Stuck: repeated identical action '$actionSig' on an unchanged screen."
        }
        if (sameScreenCount >= maxSameScreenWithoutChange) {
            return "Stuck: screen did not change after $sameScreenCount consecutive actions."
        }
        return null
    }

    companion object {
        fun fingerprint(snapshot: ScreenSnapshot): String {
            val elementsPart = snapshot.compactElements.joinToString("|") { el ->
                "${el.shortType}:${el.label.orEmpty()}:${el.bounds.centerX},${el.bounds.centerY}:${el.isChecked}:${el.isFocused}"
            }
            return "${snapshot.status.name}:${snapshot.packageName.orEmpty()}:${snapshot.windowTitle.orEmpty()}#$elementsPart"
        }
    }
}

/**
 * Orchestrates the Perceive -> Think -> Safety Gate -> Act -> Settle loop.
 *
 * Driven by [com.example.tamogachi.service.AgentForegroundService] while a task is active
 * so backgrounded execution continues reliably across app switches.
 */
class AgentLoopController(
    private val perceiver: ScreenPerceiver,
    private val actionPerformer: ActionPerformer,
    private val llmClient: LlmClient,
    private val runLogger: TaskRunLogger,
    private val onNotificationUpdate: (title: String, detail: String) -> Unit,
    private val onRequestForegroundForConfirmation: () -> Unit,
    private val onRunFinished: () -> Unit,
    private val onActionLogged: (category: String, success: Boolean, message: String) -> Unit,
    private val isOverlayVisibleProvider: () -> Boolean = { false },
    private val onTaskOutcome: (AgentLoopPhase) -> Unit = {},
    private val onSpeakTaskUpdate: (String) -> Unit = {},
    private val isLiveScreenSharingProvider: () -> Boolean = { false },
    private val awaitUiSettled: suspend (maxWaitMs: Long) -> Unit = { maxWait ->
        delay(minOf(DEFAULT_STEP_SETTLE_MS, maxWait).milliseconds)
    },
    private val initialSettleDelayMs: Long = INITIAL_SETTLE_MS,
    private val stepSettleDelayMs: Long = STEP_SETTLE_MS
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _state = MutableStateFlow(AgentLoopState())
    val state: StateFlow<AgentLoopState> = _state.asStateFlow()

    @Volatile
    private var activeJob: Job? = null

    @Volatile
    private var activeConfirmation: CompletableDeferred<Boolean>? = null

    fun start(goal: String, settings: AgentSettings) {
        val cleanGoal = goal.trim()
        if (cleanGoal.isEmpty()) {
            _state.update {
                it.copy(
                    isRunning = false,
                    phase = AgentLoopPhase.FAILED,
                    emotion = AgentEmotion.CONFUSED,
                    statusMessage = "Enter a goal before starting."
                )
            }
            onRunFinished()
            return
        }

        activeConfirmation?.cancel()
        activeConfirmation = null
        activeJob?.cancel()

        val runId = UUID.randomUUID().toString().take(8)
        val startedAtMs = System.currentTimeMillis()
        val maxSteps = settings.maxSteps.coerceIn(AgentSettings.MIN_STEPS, AgentSettings.MAX_STEPS_CAP)

        _state.value = AgentLoopState(
            isRunning = true,
            phase = AgentLoopPhase.PERCEIVING,
            goal = cleanGoal,
            currentStep = 0,
            maxSteps = maxSteps,
            emotion = AgentEmotion.THINKING,
            statusMessage = "Starting task: \"$cleanGoal\"",
            steps = emptyList(),
            pendingConfirmation = null
        )

        activeJob = scope.launch {
            executeLoop(
                runId = runId,
                goal = cleanGoal,
                settings = settings,
                maxSteps = maxSteps,
                startedAtMs = startedAtMs
            )
        }
    }

    fun stop(reason: String = "Stopped by user.") {
        activeConfirmation?.complete(false)
        activeConfirmation = null
        val job = activeJob
        activeJob = null
        job?.cancel()

        val snapshotState = _state.value
        if (snapshotState.isRunning) {
            _state.update {
                it.copy(
                    isRunning = false,
                    phase = AgentLoopPhase.STOPPED,
                    emotion = AgentEmotion.IDLE,
                    statusMessage = reason,
                    pendingConfirmation = null
                )
            }
            onActionLogged("LOOP_STOP", true, reason)
        }
        onRunFinished()
    }

    fun resolveConfirmation(approved: Boolean) {
        activeConfirmation?.complete(approved)
    }

    /**
     * Pauses a live tool call for explicit manual user approval on the overlay/console UI.
     */
    suspend fun requestExternalConfirmation(
        actionSummary: String,
        reason: String,
        packageName: String?,
        screenContext: String,
        timeoutSeconds: Int
    ): Boolean {
        val pending = PendingConfirmation(
            stepNumber = 0,
            actionSummary = actionSummary,
            reason = reason,
            packageName = packageName,
            screenContext = screenContext,
            agentMessage = reason
        )
        val deferred = CompletableDeferred<Boolean>()
        activeConfirmation?.cancel()
        activeConfirmation = deferred

        _state.update {
            it.copy(
                phase = AgentLoopPhase.WAITING_CONFIRMATION,
                emotion = AgentEmotion.CONFUSED,
                statusMessage = "Waiting for approval: $actionSummary",
                pendingConfirmation = pending
            )
        }
        onNotificationUpdate("Approval needed", reason)
        if (!isOverlayVisibleProvider()) {
            onRequestForegroundForConfirmation()
        }

        val result = withTimeoutOrNull(timeoutSeconds.coerceIn(10, 300).seconds) {
            deferred.await()
        } ?: false
        activeConfirmation = null

        _state.update { current ->
            current.copy(
                phase = if (current.isRunning) current.phase else AgentLoopPhase.IDLE,
                emotion = AgentEmotion.IDLE,
                statusMessage = if (result) "Approved: $actionSummary" else "Denied: $actionSummary",
                pendingConfirmation = null
            )
        }
        onRunFinished()
        return result
    }

    private suspend fun executeLoop(
        runId: String,
        goal: String,
        settings: AgentSettings,
        maxSteps: Int,
        startedAtMs: Long
    ) {
        val history = mutableListOf<StepHistoryItem>()
        val stepRecords = mutableListOf<AgentStepRecord>()
        val stuckDetector = StuckDetector()

        var finalPhase = AgentLoopPhase.FAILED
        var finalEmotion = AgentEmotion.SAD
        var finalMessage = "Task ended unexpectedly."

        try {
            // Brief initial grace pause so the user sees the Start state cleanly.
            delay(initialSettleDelayMs.milliseconds)

            for (step in 1..maxSteps) {
                // 1. PERCEIVE
                updateProgress(
                    step = step,
                    phase = AgentLoopPhase.PERCEIVING,
                    emotion = AgentEmotion.THINKING,
                    message = "Step $step/$maxSteps: Reading screen..."
                )
                onNotificationUpdate("PetAgent Step $step/$maxSteps", "Reading screen...")

                val snapshot = perceiver.captureScreen()
                if (snapshot.status == PerceptionStatus.SERVICE_NOT_CONNECTED) {
                    finalPhase = AgentLoopPhase.FAILED
                    finalEmotion = AgentEmotion.SAD
                    finalMessage = "Accessibility service disconnected. Enable PetAgent Accessibility in Settings."
                    break
                }

                val screenshotBase64 = if (settings.sendScreenshots || isLiveScreenSharingProvider()) {
                    perceiver.captureScreenshotBase64()
                } else {
                    null
                }

                val screenSummary = buildShortScreenSummary(snapshot)

                // 2. THINK (with single corrective JSON/validation retry)
                updateProgress(
                    step = step,
                    phase = AgentLoopPhase.THINKING,
                    emotion = AgentEmotion.THINKING,
                    message = "Step $step/$maxSteps: Thinking..."
                )
                onNotificationUpdate("PetAgent Step $step/$maxSteps", "Asking ${settings.modelName}...")

                val decisionResult = requestAndValidateDecision(
                    goal = goal,
                    step = step,
                    maxSteps = maxSteps,
                    snapshot = snapshot,
                    history = history,
                    screenshotBase64 = screenshotBase64
                )

                val decision = when (decisionResult) {
                    is ThinkOutcome.Success -> decisionResult.decision
                    is ThinkOutcome.Failure -> {
                        val failedStep = AgentStepRecord(
                            stepNumber = step,
                            timestampMs = System.currentTimeMillis(),
                            packageName = snapshot.packageName,
                            screenSummary = screenSummary,
                            decision = null,
                            emotion = AgentEmotion.CONFUSED,
                            actionSuccess = false,
                            actionResultMessage = decisionResult.errorMessage
                        )
                        stepRecords.add(failedStep)
                        _state.update { it.copy(steps = stepRecords.toList()) }
                        onActionLogged("THINK", false, decisionResult.errorMessage)

                        finalPhase = AgentLoopPhase.FAILED
                        finalEmotion = AgentEmotion.CONFUSED
                        finalMessage = decisionResult.errorMessage
                        break
                    }
                }

                // Terminal actions: DONE / FAIL
                if (decision.action == LlmDecision.ACTION_DONE) {
                    val doneRecord = AgentStepRecord(
                        stepNumber = step,
                        timestampMs = System.currentTimeMillis(),
                        packageName = snapshot.packageName,
                        screenSummary = screenSummary,
                        decision = decision,
                        emotion = decision.emotion,
                        actionSuccess = true,
                        actionResultMessage = decision.message
                    )
                    stepRecords.add(doneRecord)
                    _state.update { it.copy(steps = stepRecords.toList()) }
                    onActionLogged("LOOP_DONE", true, decision.message)

                    finalPhase = AgentLoopPhase.DONE
                    finalEmotion = AgentEmotion.HAPPY
                    finalMessage = decision.message
                    onSpeakTaskUpdate("Done. ${decision.message}")
                    break
                }

                if (decision.action == LlmDecision.ACTION_FAIL) {
                    val failRecord = AgentStepRecord(
                        stepNumber = step,
                        timestampMs = System.currentTimeMillis(),
                        packageName = snapshot.packageName,
                        screenSummary = screenSummary,
                        decision = decision,
                        emotion = decision.emotion,
                        actionSuccess = false,
                        actionResultMessage = decision.message
                    )
                    stepRecords.add(failRecord)
                    _state.update { it.copy(steps = stepRecords.toList()) }
                    onActionLogged("LOOP_FAIL", false, decision.message)

                    finalPhase = AgentLoopPhase.FAILED
                    finalEmotion = AgentEmotion.SAD
                    finalMessage = decision.message
                    onSpeakTaskUpdate("I couldn't complete that.")
                    break
                }

                // 3. STUCK DETECTION
                val screenKey = StuckDetector.fingerprint(snapshot)
                val stuckReason = stuckDetector.recordAndCheck(screenKey, decision)
                if (stuckReason != null) {
                    val stuckRecord = AgentStepRecord(
                        stepNumber = step,
                        timestampMs = System.currentTimeMillis(),
                        packageName = snapshot.packageName,
                        screenSummary = screenSummary,
                        decision = decision,
                        emotion = AgentEmotion.CONFUSED,
                        actionSuccess = false,
                        actionResultMessage = stuckReason
                    )
                    stepRecords.add(stuckRecord)
                    _state.update { it.copy(steps = stepRecords.toList()) }
                    onActionLogged("STUCK", false, stuckReason)

                    finalPhase = AgentLoopPhase.FAILED
                    finalEmotion = AgentEmotion.CONFUSED
                    finalMessage = stuckReason
                    break
                }

                // 4. SAFETY GATE / CONFIRMATION
                val safety = SensitiveActionPolicy.evaluate(decision, snapshot)
                var confirmationStatus: String? = null
                if (safety.requiresConfirmation) {
                    val reasonText = safety.reason ?: "Sensitive action requires confirmation."
                    val pending = PendingConfirmation(
                        stepNumber = step,
                        actionSummary = "${decision.action}(${decision.targetSummary()})",
                        reason = reasonText,
                        packageName = snapshot.packageName,
                        screenContext = screenSummary,
                        agentMessage = decision.message
                    )
                    val deferred = CompletableDeferred<Boolean>()
                    activeConfirmation = deferred

                    _state.update {
                        it.copy(
                            phase = AgentLoopPhase.WAITING_CONFIRMATION,
                            emotion = AgentEmotion.CONFUSED,
                            statusMessage = "Waiting for your approval: ${pending.actionSummary}",
                            pendingConfirmation = pending
                        )
                    }
                    onNotificationUpdate(
                        "Approval needed (Step $step/$maxSteps)",
                        reasonText
                    )
                    onSpeakTaskUpdate("Please check the panel for approval.")
                    if (!isOverlayVisibleProvider()) {
                        onRequestForegroundForConfirmation()
                    }

                    val timeoutSecs = settings.confirmationTimeoutSeconds
                    val decisionResultBool = withTimeoutOrNull(timeoutSecs.seconds) {
                        deferred.await()
                    }
                    activeConfirmation = null
                    _state.update { it.copy(pendingConfirmation = null) }

                    if (decisionResultBool != true) {
                        val timedOut = decisionResultBool == null
                        confirmationStatus = if (timedOut) "TIMED_OUT (DENIED)" else "DENIED"
                        val denialDetail = if (timedOut) {
                            "Confirmation timed out after ${timeoutSecs}s (treated as Deny)."
                        } else {
                            "Action denied by user."
                        }
                        val deniedRecord = AgentStepRecord(
                            stepNumber = step,
                            timestampMs = System.currentTimeMillis(),
                            packageName = snapshot.packageName,
                            screenSummary = screenSummary,
                            decision = decision,
                            emotion = AgentEmotion.IDLE,
                            confirmationStatus = confirmationStatus,
                            confirmationReason = reasonText,
                            actionSuccess = false,
                            actionResultMessage = denialDetail
                        )
                        stepRecords.add(deniedRecord)
                        _state.update { it.copy(steps = stepRecords.toList()) }
                        onActionLogged("SAFETY_GATE", false, denialDetail)

                        finalPhase = AgentLoopPhase.STOPPED
                        finalEmotion = AgentEmotion.IDLE
                        finalMessage = if (timedOut) {
                            "Stopped: confirmation timed out after ${timeoutSecs}s (treated as Deny) for '${pending.actionSummary}'."
                        } else {
                            "Stopped: you denied sensitive action '${pending.actionSummary}'."
                        }
                        break
                    }
                    confirmationStatus = "APPROVED"
                    onActionLogged("SAFETY_GATE", true, "User approved: ${pending.actionSummary}")
                }

                // 5. ACT
                updateProgress(
                    step = step,
                    phase = AgentLoopPhase.ACTING,
                    emotion = decision.emotion,
                    message = "Step $step/$maxSteps: ${decision.message}"
                )
                onNotificationUpdate("PetAgent Step $step/$maxSteps", decision.message)
                // Never read typed text or password-context updates aloud.
                if (decision.action != LlmDecision.ACTION_TYPE_TEXT &&
                    confirmationStatus == null
                ) {
                    onSpeakTaskUpdate(decision.message)
                }

                val actionResult = executeDecision(decision)
                onActionLogged(actionResult.actionName, actionResult.success, actionResult.message)

                val record = AgentStepRecord(
                    stepNumber = step,
                    timestampMs = System.currentTimeMillis(),
                    packageName = snapshot.packageName,
                    screenSummary = screenSummary,
                    decision = decision,
                    emotion = decision.emotion,
                    confirmationStatus = confirmationStatus,
                    confirmationReason = safety.reason,
                    actionSuccess = actionResult.success,
                    actionResultMessage = actionResult.message
                )
                stepRecords.add(record)
                _state.update { it.copy(steps = stepRecords.toList()) }

                history.add(
                    StepHistoryItem(
                        stepNumber = step,
                        action = decision.action,
                        targetSummary = decision.targetSummary(),
                        success = actionResult.success,
                        resultMessage = actionResult.message
                    )
                )

                if (step == maxSteps) {
                    finalPhase = AgentLoopPhase.FAILED
                    finalEmotion = AgentEmotion.CONFUSED
                    finalMessage = "Stopped after reaching step limit ($maxSteps steps)."
                    break
                }

                // 6. EVENT-DRIVEN SETTLE
                _state.update {
                    it.copy(
                        phase = AgentLoopPhase.SETTLING,
                        statusMessage = "Waiting for screen update..."
                    )
                }
                val settleMs = if (
                    decision.action == LlmDecision.ACTION_TYPE_TEXT ||
                    decision.action == LlmDecision.ACTION_OPEN_APP
                ) {
                    maxOf(stepSettleDelayMs, 1150L)
                } else {
                    stepSettleDelayMs
                }
                awaitUiSettled(settleMs)
            }
        } catch (ce: CancellationException) {
            finalPhase = AgentLoopPhase.STOPPED
            finalEmotion = AgentEmotion.IDLE
            finalMessage = "Stopped by user."
            PetLogger.d("Agent loop cancelled: ${ce.message}")
        } catch (e: Exception) {
            PetLogger.e("Unhandled error in agent loop", e)
            finalPhase = AgentLoopPhase.FAILED
            finalEmotion = AgentEmotion.SAD
            finalMessage = "Unexpected error: ${e.message ?: e::class.java.simpleName}"
        } finally {
            activeConfirmation?.cancel()
            activeConfirmation = null
            activeJob = null

            val endedAtMs = System.currentTimeMillis()
            runLogger.saveRun(
                runId = runId,
                goal = goal,
                modelName = settings.modelName,
                startedAtMs = startedAtMs,
                endedAtMs = endedAtMs,
                finalPhase = finalPhase,
                summaryMessage = finalMessage,
                steps = stepRecords
            )

            _state.update {
                it.copy(
                    isRunning = false,
                    phase = finalPhase,
                    emotion = finalEmotion,
                    statusMessage = finalMessage,
                    pendingConfirmation = null
                )
            }
            onTaskOutcome(finalPhase)
            onRunFinished()
        }
    }

    private sealed class ThinkOutcome {
        data class Success(val decision: LlmDecision) : ThinkOutcome()
        data class Failure(val errorMessage: String) : ThinkOutcome()
    }

    private suspend fun requestAndValidateDecision(
        goal: String,
        step: Int,
        maxSteps: Int,
        snapshot: ScreenSnapshot,
        history: List<StepHistoryItem>,
        screenshotBase64: String?
    ): ThinkOutcome {
        var correctiveFeedback: String? = null

        for (attempt in 1..2) {
            val request = LlmStepRequest(
                goal = goal,
                stepNumber = step,
                maxSteps = maxSteps,
                screenText = snapshot.toCompactString(),
                history = history,
                screenshotJpegBase64 = if (attempt == 1) screenshotBase64 else null,
                correctiveFeedback = correctiveFeedback
            )

            when (val raw = llmClient.generateDecisionJson(request)) {
                is LlmRawResult.Error -> {
                    if (attempt == 1 && raw.isRetryable) {
                        correctiveFeedback = "Previous call failed (${raw.message}). Please output valid JSON."
                        delay(RETRY_BACKOFF_MS.milliseconds)
                        continue
                    }
                    return ThinkOutcome.Failure(raw.message)
                }

                is LlmRawResult.Success -> {
                    when (val validated = DecisionValidator.parseAndValidate(raw.rawText)) {
                        is DecisionValidationResult.Valid -> {
                            return ThinkOutcome.Success(validated.decision)
                        }
                        is DecisionValidationResult.Invalid -> {
                            PetLogger.w("LLM validation error (attempt $attempt): ${validated.errorMessage}")
                            if (attempt == 1) {
                                correctiveFeedback =
                                    "Your previous JSON was invalid: ${validated.errorMessage}. " +
                                        "Return ONLY a valid JSON object matching the exact schema."
                            } else {
                                return ThinkOutcome.Failure(
                                    "LLM returned invalid decision twice: ${validated.errorMessage}"
                                )
                            }
                        }
                    }
                }
            }
        }

        return ThinkOutcome.Failure("Failed to obtain a valid decision from LLM.")
    }

    private suspend fun executeDecision(decision: LlmDecision): ActionResult {
        return when (decision.action) {
            LlmDecision.ACTION_CLICK_INDEX ->
                actionPerformer.clickElementByIndex(decision.index ?: -1)
            LlmDecision.ACTION_TAP ->
                actionPerformer.tapAt(decision.x ?: 0f, decision.y ?: 0f)
            LlmDecision.ACTION_SWIPE ->
                actionPerformer.swipe(
                    startX = decision.startX ?: 0f,
                    startY = decision.startY ?: 0f,
                    endX = decision.endX ?: 0f,
                    endY = decision.endY ?: 0f,
                    durationMs = decision.durationMs ?: 300L
                )
            LlmDecision.ACTION_TYPE_TEXT ->
                actionPerformer.typeText(decision.text.orEmpty())
            LlmDecision.ACTION_SCROLL_FORWARD ->
                actionPerformer.scrollForward()
            LlmDecision.ACTION_SCROLL_BACKWARD ->
                actionPerformer.scrollBackward()
            LlmDecision.ACTION_OPEN_APP ->
                actionPerformer.openApp(decision.packageName.orEmpty())
            LlmDecision.ACTION_BACK ->
                actionPerformer.performBack()
            LlmDecision.ACTION_HOME ->
                actionPerformer.performHome()
            LlmDecision.ACTION_RECENTS ->
                actionPerformer.performRecents()
            else -> ActionResult(false, decision.action, "Unsupported action '${decision.action}'")
        }
    }

    private fun updateProgress(
        step: Int,
        phase: AgentLoopPhase,
        emotion: AgentEmotion,
        message: String
    ) {
        _state.update {
            it.copy(
                currentStep = step,
                phase = phase,
                emotion = emotion,
                statusMessage = message
            )
        }
    }

    private fun buildShortScreenSummary(snapshot: ScreenSnapshot): String {
        val pkg = snapshot.packageName ?: "unknown"
        val win = snapshot.windowTitle ?: "none"
        val topLabels = snapshot.compactElements
            .mapNotNull { it.label?.take(24) }
            .distinct()
            .take(4)
            .joinToString(", ")
        return "$pkg ($win) • ${snapshot.compactElements.size} items" +
            if (topLabels.isNotBlank()) " [$topLabels]" else ""
    }

    private companion object {
        const val INITIAL_SETTLE_MS = 150L
        const val STEP_SETTLE_MS = 900L
        const val DEFAULT_STEP_SETTLE_MS = 900L
        const val RETRY_BACKOFF_MS = 600L
    }
}
