package com.example.tamogachi.agent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import com.example.tamogachi.agent.action.AccessibilityActionPerformer
import com.example.tamogachi.agent.action.ActionPerformer
import com.example.tamogachi.agent.config.AgentSettings
import com.example.tamogachi.agent.config.AgentSettingsRepository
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
import com.example.tamogachi.avatar.AvatarExpression
import com.example.tamogachi.overlay.FloatingOverlayManager
import com.example.tamogachi.service.AgentForegroundService
import com.example.tamogachi.service.PetAccessibilityService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Clean facade connecting the Android AccessibilityService, ForegroundService,
 * FloatingOverlayManager, LLM loop, Pet stats, and UI.
 *
 * Implements both [ScreenPerceiver] and [ActionPerformer] so downstream layers
 * never touch [AccessibilityService] directly.
 */
object AgentRuntime : ScreenPerceiver, ActionPerformer {

    private const val MAX_LOG_ENTRIES = 100

    private val appContextRef = AtomicReference<Context?>(null)
    private val serviceRef = AtomicReference<AccessibilityService?>(null)
    private val logIdCounter = AtomicLong(0L)

    private val _isServiceConnected = MutableStateFlow(false)
    val isServiceConnected: StateFlow<Boolean> = _isServiceConnected.asStateFlow()

    private val _lastSnapshot = MutableStateFlow<ScreenSnapshot?>(null)
    val lastSnapshot: StateFlow<ScreenSnapshot?> = _lastSnapshot.asStateFlow()

    private val _logs = MutableStateFlow<List<AgentLogEntry>>(emptyList())
    val logs: StateFlow<List<AgentLogEntry>> = _logs.asStateFlow()

    private val _previewOverride = MutableStateFlow<AvatarExpression?>(null)
    val previewOverride: StateFlow<AvatarExpression?> = _previewOverride.asStateFlow()

    private val _fallbackSettings = MutableStateFlow(AgentSettings())
    private val _fallbackLoopState = MutableStateFlow(AgentLoopState())
    private val _fallbackRuns = MutableStateFlow<List<TaskRunRecord>>(emptyList())
    private val _fallbackPetStats = MutableStateFlow(PetStats())
    private val _fallbackOverlayVisible = MutableStateFlow(false)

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
                }
            )

            val overlay = FloatingOverlayManager(
                appContext = appCtx,
                settingsRepository = repo,
                petRepository = petRepo,
                loopStateFlow = controller.state,
                previewOverrideFlow = _previewOverride.asStateFlow(),
                onStartGoal = { goal -> startAutonomousTask(appCtx, goal) },
                onStopTask = { stopAutonomousTask(appCtx) },
                onApproveConfirmation = { resolveConfirmation(true) },
                onDenyConfirmation = { resolveConfirmation(false) },
                onHideRequested = { hideOverlay(appCtx) }
            )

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
        petRepository?.recordUserInteraction()
    }

    // --- Phase 2 Autonomous Task Controls ---

    fun startAutonomousTask(context: Context, goal: String): Boolean {
        ensureInitialized(context)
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
        loopController?.stop(reason)
        AgentForegroundService.stopTask(context.applicationContext)
    }

    internal fun onForegroundStopRequested(reason: String) {
        loopController?.stop(reason)
    }

    internal fun onForegroundServiceDestroyed() {
        val current = loopController?.state?.value
        if (current?.isRunning == true) {
            loopController?.stop("Foreground service destroyed.")
        }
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
        confirmationTimeoutSeconds: Int
    ) {
        settingsRepository?.updateSettings(
            modelName = modelName,
            maxSteps = maxSteps,
            sendScreenshots = sendScreenshots,
            confirmationTimeoutSeconds = confirmationTimeoutSeconds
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
