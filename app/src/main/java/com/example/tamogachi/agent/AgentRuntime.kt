package com.example.tamogachi.agent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.view.accessibility.AccessibilityManager
import com.example.tamogachi.agent.action.AccessibilityActionPerformer
import com.example.tamogachi.agent.action.ActionPerformer
import com.example.tamogachi.agent.config.AgentSettings
import com.example.tamogachi.agent.config.AgentSettingsRepository
import com.example.tamogachi.agent.llm.GeminiLlmClient
import com.example.tamogachi.agent.logging.TaskRunLogger
import com.example.tamogachi.agent.logging.TaskRunRecord
import com.example.tamogachi.agent.loop.AgentLoopController
import com.example.tamogachi.agent.loop.AgentLoopState
import com.example.tamogachi.agent.model.ActionResult
import com.example.tamogachi.agent.model.AgentLogEntry
import com.example.tamogachi.agent.model.PerceptionStatus
import com.example.tamogachi.agent.model.ScreenSnapshot
import com.example.tamogachi.agent.perception.AccessibilityScreenPerceiver
import com.example.tamogachi.agent.perception.ScreenPerceiver
import com.example.tamogachi.agent.util.PetLogger
import com.example.tamogachi.service.AgentForegroundService
import com.example.tamogachi.service.PetAccessibilityService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Clean facade connecting the Android AccessibilityService and ForegroundService
 * with the UI, Phase 2 LLM loop, and future Phase 3+ Avatar / Voice / Desktop modules.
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

    private val _fallbackSettings = MutableStateFlow(AgentSettings())
    private val _fallbackLoopState = MutableStateFlow(AgentLoopState())
    private val _fallbackRuns = MutableStateFlow<List<TaskRunRecord>>(emptyList())

    private val perceiver = AccessibilityScreenPerceiver { serviceRef.get() }

    @Volatile
    private var actionPerformer: AccessibilityActionPerformer? = null

    @Volatile
    private var settingsRepository: AgentSettingsRepository? = null

    @Volatile
    private var taskRunLogger: TaskRunLogger? = null

    @Volatile
    private var loopController: AgentLoopController? = null

    val settings: StateFlow<AgentSettings>
        get() = settingsRepository?.settings ?: _fallbackSettings.asStateFlow()

    val loopState: StateFlow<AgentLoopState>
        get() = loopController?.state ?: _fallbackLoopState.asStateFlow()

    val savedRuns: StateFlow<List<TaskRunRecord>>
        get() = taskRunLogger?.recentRuns ?: _fallbackRuns.asStateFlow()

    fun ensureInitialized(context: Context) {
        val appCtx = context.applicationContext
        val firstInit = appContextRef.compareAndSet(null, appCtx)
        if (firstInit || actionPerformer == null) {
            val performer = AccessibilityActionPerformer(
                appContext = appCtx,
                serviceProvider = { serviceRef.get() },
                perceiver = perceiver
            )
            val repo = AgentSettingsRepository(appCtx)
            val logger = TaskRunLogger(appCtx)
            val llmClient = GeminiLlmClient(
                apiKeyProvider = { repo.loadApiKey() },
                modelNameProvider = { repo.currentSettings().modelName }
            )
            val controller = AgentLoopController(
                perceiver = perceiver,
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
                    AgentForegroundService.current()?.stopForegroundAndSelf()
                },
                onActionLogged = { category, success, message ->
                    appendLog(category = category, success = success, message = message)
                }
            )

            actionPerformer = performer
            settingsRepository = repo
            taskRunLogger = logger
            loopController = controller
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

        appendLog("AGENT", true, "Starting autonomous goal: \"$cleanGoal\"")
        AgentForegroundService.start(context.applicationContext, cleanGoal)
        return true
    }

    internal fun runGoalInsideService(goal: String) {
        val controller = loopController ?: return
        val currentSettings = settingsRepository?.currentSettings() ?: AgentSettings()
        controller.start(goal = goal, settings = currentSettings)
    }

    fun stopAutonomousTask(context: Context, reason: String = "Stopped by user.") {
        loopController?.stop(reason)
        AgentForegroundService.stop(context.applicationContext)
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

    fun updateSettings(modelName: String, maxSteps: Int, sendScreenshots: Boolean) {
        settingsRepository?.updateSettings(modelName, maxSteps, sendScreenshots)
    }

    fun clearSavedRuns() {
        taskRunLogger?.clearRuns()
    }

    /**
     * Checks via [AccessibilityManager] whether PetAccessibilityService is enabled
     * in Android Settings (even if the system hasn't finished binding yet).
     */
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

    override fun latestSnapshot(): ScreenSnapshot? = perceiver.latestSnapshot()

    override fun captureScreen(): ScreenSnapshot {
        val snapshot = perceiver.captureScreen()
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
        perceiver.captureScreenshotBase64()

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
