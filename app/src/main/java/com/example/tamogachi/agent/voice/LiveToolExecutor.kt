package com.example.tamogachi.agent.voice

import com.example.tamogachi.agent.action.ActionPerformer
import com.example.tamogachi.agent.llm.AgentEmotion
import com.example.tamogachi.agent.llm.LlmDecision
import com.example.tamogachi.agent.llm.VisualTargetLocateResult
import com.example.tamogachi.agent.model.ActionResult
import com.example.tamogachi.agent.model.CompactElement
import com.example.tamogachi.agent.model.PerceptionStatus
import com.example.tamogachi.agent.model.ScreenSnapshot
import com.example.tamogachi.agent.perception.ElementTextMatcher
import com.example.tamogachi.agent.perception.ScreenPerceiver
import com.example.tamogachi.agent.perception.ScreenSearchMatch
import com.example.tamogachi.agent.pet.PetStats
import com.example.tamogachi.agent.safety.SensitiveActionPolicy
import kotlinx.coroutines.delay
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds

/**
 * Executes `toolCall` requests received from the Gemini Live WebSocket against PetAgent's
 * perception, action, safety, and autonomous task layers.
 */
class LiveToolExecutor(
    private val perceiver: ScreenPerceiver,
    private val actionPerformer: ActionPerformer,
    private val isAccessibilityConnected: () -> Boolean,
    private val isOverlayVisible: () -> Boolean,
    private val isTaskRunning: () -> Boolean,
    private val activeGoalProvider: () -> String? = { null },
    private val isScreenSharing: () -> Boolean = { false },
    private val isBlindsActive: () -> Boolean = { false },
    private val petStatsProvider: () -> PetStats,
    private val onStartAutonomousGoal: (String) -> Boolean,
    private val onStopAutonomousGoal: () -> Unit,
    private val onStartContinuousScroll: (direction: String, mode: String, intervalMs: Long?) -> Boolean = { _, _, _ -> false },
    private val onStopContinuousScroll: () -> Unit = {},
    private val onRequestStartScreenShare: suspend () -> Boolean = { false },
    private val onStopScreenShare: () -> Unit = {},
    private val onEnterBlindsMode: suspend () -> Boolean = { false },
    private val onExitBlindsMode: suspend () -> Boolean = { true },
    private val onLocateVisualTarget: suspend (target: String, screenshotBase64: String, compactContext: String) -> VisualTargetLocateResult = { _, _, _ ->
        VisualTargetLocateResult(found = false, reason = "Visual grounder unavailable.")
    },
    private val awaitUiSettled: suspend (maxWaitMs: Long) -> Unit = {},
    private val requestManualConfirmation: suspend (actionSummary: String, reason: String) -> Boolean,
    private val onLogToolEvent: (success: Boolean, message: String) -> Unit
) {

    private val recentSnapshots = ArrayDeque<ScreenSnapshot>()

    suspend fun execute(call: LiveFunctionCall): LiveToolResponseItem {
        if (call.name != LiveToolDeclarations.TOOL_CONTINUOUS_SCROLL &&
            call.name != LiveToolDeclarations.TOOL_GET_PET_STATUS &&
            call.name != LiveToolDeclarations.TOOL_WAIT_FOR_UI &&
            call.name != LiveToolDeclarations.TOOL_START_SCREEN_SHARE &&
            call.name != LiveToolDeclarations.TOOL_STOP_SCREEN_SHARE
        ) {
            onStopContinuousScroll()
        }
        ensureBubbleModeIfPhoneAction(call.name)

        val resultMap = when (call.name) {
            LiveToolDeclarations.TOOL_ENTER_BLINDS_MODE -> {
                val entered = onEnterBlindsMode()
                onLogToolEvent(entered, "Live tool enter_blinds_mode() -> entered=$entered")
                linkedMapOf<String, Any?>(
                    "success" to entered,
                    "blinds_active" to entered,
                    "message" to if (entered) {
                        "Ambient Blinds mode is now active showing the large Tamagotchi face."
                    } else {
                        "Could not enable Blinds mode (ensure overlay permission is granted)."
                    }
                )
            }

            LiveToolDeclarations.TOOL_EXIT_BLINDS_MODE -> {
                val exited = onExitBlindsMode()
                onLogToolEvent(exited, "Live tool exit_blinds_mode() -> exited=$exited")
                linkedMapOf<String, Any?>(
                    "success" to exited,
                    "blinds_active" to false,
                    "message" to "Switched back to Bubble mode so the normal phone screen is visible."
                )
            }

            LiveToolDeclarations.TOOL_GET_PET_STATUS -> {
                val stats = petStatsProvider()
                linkedMapOf<String, Any?>(
                    "success" to true,
                    "mood" to stats.mood,
                    "energy" to stats.energy,
                    "is_tired" to stats.isTired,
                    "is_bored" to stats.isBored,
                    "accessibility_connected" to isAccessibilityConnected(),
                    "overlay_visible" to isOverlayVisible(),
                    "blinds_active" to isBlindsActive(),
                    "task_running" to isTaskRunning()
                )
            }

            LiveToolDeclarations.TOOL_RUN_PHONE_TASK -> {
                val goal = (call.args["goal"] as? String)?.trim().orEmpty()
                if (goal.isEmpty()) {
                    errorResult("Missing required 'goal' argument.")
                } else if (!isAccessibilityConnected()) {
                    errorResult("Accessibility service is disconnected. Ask the user to enable PetAgent Accessibility.")
                } else if (isTaskRunning()) {
                    val runningGoal = activeGoalProvider().orEmpty()
                    val sameGoal = runningGoal.isNotEmpty() &&
                        LiveToolCallDeduplicator.normalizeGoal(runningGoal) ==
                        LiveToolCallDeduplicator.normalizeGoal(goal)
                    if (sameGoal) {
                        onLogToolEvent(true, "Live tool run_phone_task('$goal') -> deduplicated (already running)")
                        linkedMapOf<String, Any?>(
                            "success" to true,
                            "already_running" to true,
                            "deduplicated" to true,
                            "goal" to goal,
                            "message" to "Autonomous task '$goal' is already running. Wait for it to finish instead of restarting."
                        )
                    } else {
                        errorResult("Another autonomous task ('$runningGoal') is already running. Call stop_phone_task first before starting a new task.")
                    }
                } else {
                    val started = onStartAutonomousGoal(goal)
                    onLogToolEvent(started, "Live tool run_phone_task(goal=\"$goal\") -> started=$started")
                    linkedMapOf<String, Any?>(
                        "success" to started,
                        "goal" to goal,
                        "message" to if (started) {
                            "Started autonomous phone task loop for '$goal'. Updates and any manual safety approvals will happen on screen."
                        } else {
                            "Could not start phone task (check Accessibility service and API key)."
                        }
                    )
                }
            }

            LiveToolDeclarations.TOOL_STOP_PHONE_TASK -> {
                onStopAutonomousGoal()
                onLogToolEvent(true, "Live tool stop_phone_task()")
                linkedMapOf<String, Any?>(
                    "success" to true,
                    "message" to "Stopped active phone task."
                )
            }

            LiveToolDeclarations.TOOL_START_SCREEN_SHARE -> {
                if (isScreenSharing()) {
                    onLogToolEvent(true, "Live tool start_screen_share() -> already active")
                    linkedMapOf<String, Any?>(
                        "success" to true,
                        "already_active" to true,
                        "message" to "Live screen sharing is already active."
                    )
                } else {
                    val started = onRequestStartScreenShare()
                    onLogToolEvent(started, "Live tool start_screen_share() -> started=$started")
                    linkedMapOf<String, Any?>(
                        "success" to started,
                        "message" to if (started) {
                            "Screen sharing is now active. Live frames of the phone screen are streaming."
                        } else {
                            "Screen share was cancelled or permission was not granted."
                        }
                    )
                }
            }

            LiveToolDeclarations.TOOL_STOP_SCREEN_SHARE -> {
                onStopScreenShare()
                onLogToolEvent(true, "Live tool stop_screen_share()")
                linkedMapOf<String, Any?>(
                    "success" to true,
                    "message" to "Stopped live screen sharing."
                )
            }

            LiveToolDeclarations.TOOL_GET_SCREEN_STATE -> {
                val snapshot = perceiver.captureScreen()
                rememberPresentedSnapshot(snapshot)
                val ok = snapshot.status == PerceptionStatus.SUCCESS
                val (w, h) = actionPerformer.screenDimensions()
                onLogToolEvent(ok, "Live tool get_screen_state() -> ${snapshot.status.name}")
                linkedMapOf<String, Any?>(
                    "success" to ok,
                    "snapshot_id" to snapshot.snapshotId,
                    "status" to snapshot.status.name,
                    "package_name" to (snapshot.packageName ?: ""),
                    "window_title" to (snapshot.windowTitle ?: ""),
                    "screen_width" to w,
                    "screen_height" to h,
                    "screen_compact" to snapshot.toCompactString(),
                    "note" to (snapshot.note ?: "")
                )
            }

            LiveToolDeclarations.TOOL_WAIT_FOR_UI -> {
                if (!isAccessibilityConnected()) {
                    errorResult("Accessibility service is disconnected.")
                } else {
                    val waitMs = ((call.args["wait_ms"] as? Number)?.toLong() ?: 1_500L)
                        .coerceIn(400L, 4_000L)
                    val reason = (call.args["reason"] as? String)?.trim().orEmpty()
                    val before = perceiver.captureScreen()
                    val beforeFp = snapshotFingerprint(before)
                    val settled = awaitDynamicResults(
                        baseline = before,
                        queryHint = null,
                        maxWaitMs = waitMs,
                        requireChange = true
                    )
                    rememberPresentedSnapshot(settled)
                    val changed = snapshotFingerprint(settled) != beforeFp
                    val (w, h) = actionPerformer.screenDimensions()
                    onLogToolEvent(
                        true,
                        "Live tool wait_for_ui(${waitMs}ms${if (reason.isNotEmpty()) ", $reason" else ""}) -> changed=$changed"
                    )
                    linkedMapOf<String, Any?>(
                        "success" to true,
                        "changed" to changed,
                        "snapshot_id" to settled.snapshotId,
                        "package_name" to (settled.packageName ?: ""),
                        "window_title" to (settled.windowTitle ?: ""),
                        "screen_width" to w,
                        "screen_height" to h,
                        "screen_compact_after" to settled.toCompactString(),
                        "message" to if (changed) {
                            "Screen updated; refreshed UI elements returned."
                        } else {
                            "Screen remained unchanged after ${waitMs}ms."
                        }
                    )
                }
            }

            LiveToolDeclarations.TOOL_OPEN_APP -> {
                val pkg = (call.args["package_name"] as? String)?.trim().orEmpty()
                if (pkg.isEmpty()) {
                    errorResult("Missing 'package_name'.")
                } else {
                    val decision = dummyDecision(
                        action = LlmDecision.ACTION_OPEN_APP,
                        packageName = pkg,
                        message = "Open app $pkg"
                    )
                    executeWithSafety(
                        decision = decision,
                        summary = "open_app($pkg)",
                        maxSettleWaitMs = 900L
                    ) {
                        actionPerformer.openApp(pkg)
                    }
                }
            }

            LiveToolDeclarations.TOOL_OPEN_SETTINGS_PANEL -> {
                val setting = (call.args["setting"] as? String)?.trim().orEmpty()
                if (setting.isEmpty()) {
                    errorResult("Missing 'setting' parameter.")
                } else if (isTaskRunning()) {
                    errorResult("An autonomous task is currently running. Call stop_phone_task first before direct screen actions.")
                } else {
                    val res = actionPerformer.openSettingsPanel(setting)
                    onLogToolEvent(res.success, "Live tool open_settings_panel($setting) -> ${res.message}")
                    actionResultWithPostScreen(res)
                }
            }

            LiveToolDeclarations.TOOL_ADJUST_VOLUME -> {
                val dir = (call.args["direction"] as? String)?.trim().orEmpty().ifEmpty { "down" }
                val percent = (call.args["percent"] as? Number)?.toInt()
                val stream = (call.args["stream"] as? String)?.trim().orEmpty().ifEmpty { "auto" }
                val steps = (call.args["steps"] as? Number)?.toInt() ?: 2
                val res = actionPerformer.adjustVolume(
                    direction = dir,
                    percent = percent,
                    stream = stream,
                    steps = steps
                )
                onLogToolEvent(res.success, "Live tool adjust_volume($dir, stream=$stream) -> ${res.message}")
                linkedMapOf<String, Any?>(
                    "success" to res.success,
                    "action" to res.actionName,
                    "message" to res.message
                )
            }

            LiveToolDeclarations.TOOL_PRESS_BACK ->
                if (isTaskRunning()) {
                    errorResult("An autonomous task is currently running. Call stop_phone_task first.")
                } else {
                    val before = perceiver.latestSnapshot()
                    actionResultWithPostScreen(
                        res = actionPerformer.performBack(),
                        beforePkg = before?.packageName,
                        beforeFp = before?.let(::snapshotFingerprint)
                    )
                }

            LiveToolDeclarations.TOOL_PRESS_HOME ->
                if (isTaskRunning()) {
                    errorResult("An autonomous task is currently running. Call stop_phone_task first.")
                } else {
                    val before = perceiver.latestSnapshot()
                    actionResultWithPostScreen(
                        res = actionPerformer.performHome(),
                        beforePkg = before?.packageName,
                        beforeFp = before?.let(::snapshotFingerprint)
                    )
                }

            LiveToolDeclarations.TOOL_PRESS_RECENTS ->
                if (isTaskRunning()) {
                    errorResult("An autonomous task is currently running. Call stop_phone_task first.")
                } else {
                    val before = perceiver.latestSnapshot()
                    actionResultWithPostScreen(
                        res = actionPerformer.performRecents(),
                        beforePkg = before?.packageName,
                        beforeFp = before?.let(::snapshotFingerprint)
                    )
                }

            LiveToolDeclarations.TOOL_CLICK_ELEMENT -> {
                val idx = (call.args["index"] as? Number)?.toInt()
                val explicitLabel = (call.args["expected_label"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
                val snapshotId = (call.args["snapshot_id"] as? Number)?.toLong()
                if (idx == null || idx < 0) {
                    errorResult("Invalid or missing element index.")
                } else {
                    val presentedSnap = snapshotById(snapshotId)
                    val presentedEl = presentedSnap?.compactElements?.getOrNull(idx)
                    val expectedLabel = explicitLabel ?: presentedEl
                        ?.label
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }

                    val decision = dummyDecision(
                        action = LlmDecision.ACTION_CLICK_INDEX,
                        index = idx,
                        message = if (expectedLabel != null) "Click [$idx] '$expectedLabel'" else "Click element [$idx]"
                    )
                    val summaryLabel = expectedLabel?.let { ", '$it'" }.orEmpty()
                    executeWithSafety(decision, "click_element($idx$summaryLabel)") {
                        performSafeIndexClick(
                            idx = idx,
                            expectedLabel = expectedLabel,
                            presentedSnap = presentedSnap,
                            presentedEl = presentedEl,
                            hasExplicitLabel = explicitLabel != null
                        )
                    }
                }
            }

            LiveToolDeclarations.TOOL_CLICK_TEXT -> {
                val text = (call.args["text"] as? String)?.trim().orEmpty()
                if (text.isEmpty()) {
                    errorResult("Missing 'text' argument.")
                } else {
                    val decision = dummyDecision(
                        action = LlmDecision.ACTION_CLICK_INDEX,
                        message = "Click '$text'"
                    )
                    executeWithSafety(decision, "click_text($text)") {
                        val a11yRes = actionPerformer.clickByText(text)
                        if (a11yRes.success) {
                            a11yRes
                        } else {
                            // Automatic high-precision visual grounding fallback when Accessibility lacks the label.
                            performVisualLocateAndTap(text) ?: a11yRes
                        }
                    }
                }
            }

            LiveToolDeclarations.TOOL_FIND_ON_SCREEN -> {
                val query = (call.args["query"] as? String)?.trim().orEmpty()
                val action = (call.args["action"] as? String)?.trim()?.lowercase().orEmpty().ifEmpty { "find" }
                val scrollToFind = (call.args["scroll_to_find"] as? Boolean) ?: true
                val maxScrolls = ((call.args["max_scrolls"] as? Number)?.toInt() ?: 10).coerceIn(1, 15)
                if (query.isEmpty()) {
                    errorResult("Missing required 'query' argument.")
                } else if (action !in setOf("find", "click", "toggle_off", "toggle_on")) {
                    errorResult("Invalid action '$action'. Use 'find', 'click', 'toggle_off', or 'toggle_on'.")
                } else {
                    executeFindOnScreen(
                        query = query,
                        action = action,
                        scrollToFind = scrollToFind,
                        maxScrolls = maxScrolls
                    )
                }
            }

            LiveToolDeclarations.TOOL_TAP_VISUAL -> {
                val target = (call.args["target"] as? String)?.trim().orEmpty()
                if (target.isEmpty()) {
                    errorResult("Missing 'target' description.")
                } else {
                    val decision = dummyDecision(
                        action = LlmDecision.ACTION_TAP,
                        message = "Tap visual target: $target"
                    )
                    executeWithSafety(decision, "tap_visual($target)") {
                        performVisualLocateAndTap(target)
                            ?: ActionResult(false, "TAP_VISUAL($target)", "Screenshot unavailable for visual grounding.")
                    }
                }
            }

            LiveToolDeclarations.TOOL_TAP_SCREEN -> {
                val xPct = (call.args["x_percent"] as? Number)?.toFloat()
                val yPct = (call.args["y_percent"] as? Number)?.toFloat()
                val x = (call.args["x"] as? Number)?.toFloat()
                val y = (call.args["y"] as? Number)?.toFloat()
                when {
                    xPct != null && yPct != null -> {
                        val decision = dummyDecision(
                            action = LlmDecision.ACTION_TAP,
                            message = "Tap at (${xPct.toInt()}%, ${yPct.toInt()}%)"
                        )
                        executeWithSafety(decision, "tap_screen(${xPct.toInt()}%,${yPct.toInt()}%)") {
                            actionPerformer.tapPercent(xPct, yPct)
                        }
                    }
                    x != null && y != null -> {
                        val decision = dummyDecision(
                            action = LlmDecision.ACTION_TAP,
                            x = x,
                            y = y,
                            message = "Tap at (${x.toInt()}, ${y.toInt()})"
                        )
                        executeWithSafety(decision, "tap_screen(${x.toInt()},${y.toInt()})") {
                            actionPerformer.tapAt(x, y)
                        }
                    }
                    else -> errorResult("Provide (x_percent, y_percent) or pixel (x, y).")
                }
            }

            LiveToolDeclarations.TOOL_SWIPE_SCREEN -> {
                val dir = (call.args["direction"] as? String)?.trim().orEmpty()
                val sxPct = (call.args["start_x_percent"] as? Number)?.toFloat()
                val syPct = (call.args["start_y_percent"] as? Number)?.toFloat()
                val exPct = (call.args["end_x_percent"] as? Number)?.toFloat()
                val eyPct = (call.args["end_y_percent"] as? Number)?.toFloat()
                val sx = (call.args["start_x"] as? Number)?.toFloat()
                val sy = (call.args["start_y"] as? Number)?.toFloat()
                val ex = (call.args["end_x"] as? Number)?.toFloat()
                val ey = (call.args["end_y"] as? Number)?.toFloat()
                val dur = (call.args["duration_ms"] as? Number)?.toLong() ?: 320L

                when {
                    dir.isNotEmpty() -> {
                        val decision = dummyDecision(
                            action = LlmDecision.ACTION_SWIPE,
                            durationMs = dur,
                            message = "Swipe $dir"
                        )
                        executeWithSafety(decision, "swipe_screen($dir)") {
                            actionPerformer.swipeDirection(dir, dur)
                        }
                    }
                    sxPct != null && syPct != null && exPct != null && eyPct != null -> {
                        val decision = dummyDecision(
                            action = LlmDecision.ACTION_SWIPE,
                            durationMs = dur,
                            message = "Swipe (${sxPct.toInt()}%,${syPct.toInt()}%)->(${exPct.toInt()}%,${eyPct.toInt()}%)"
                        )
                        executeWithSafety(decision, "swipe_screen_percent") {
                            actionPerformer.swipePercent(sxPct, syPct, exPct, eyPct, dur)
                        }
                    }
                    sx != null && sy != null && ex != null && ey != null -> {
                        val decision = dummyDecision(
                            action = LlmDecision.ACTION_SWIPE,
                            startX = sx,
                            startY = sy,
                            endX = ex,
                            endY = ey,
                            durationMs = dur,
                            message = "Swipe screen"
                        )
                        executeWithSafety(decision, "swipe_screen") {
                            actionPerformer.swipe(sx, sy, ex, ey, dur)
                        }
                    }
                    else -> errorResult("Provide 'direction' or start/end coordinates.")
                }
            }

            LiveToolDeclarations.TOOL_TYPE_TEXT -> {
                val text = call.args["text"] as? String
                val submit = (call.args["submit"] as? Boolean) == true
                if (text.isNullOrEmpty()) {
                    errorResult("Missing 'text' argument.")
                } else {
                    val decision = dummyDecision(
                        action = LlmDecision.ACTION_TYPE_TEXT,
                        text = text,
                        message = "Type text (${text.length} chars)"
                    )
                    executeWithSafety(
                        decision = decision,
                        summary = if (submit) "type_text(submit)" else "type_text",
                        maxSettleWaitMs = if (!submit) 1_500L else 850L,
                        typedAutocompleteQuery = if (!submit && text.trim().length in 2..40) text.trim() else null
                    ) {
                        actionPerformer.typeTextAndSubmit(text, submit)
                    }
                }
            }

            LiveToolDeclarations.TOOL_PRESS_ENTER -> {
                val decision = dummyDecision(
                    action = LlmDecision.ACTION_CLICK_INDEX,
                    message = "Press Enter / Search"
                )
                executeWithSafety(decision, "press_enter") {
                    actionPerformer.submitOrPressEnter()
                }
            }

            LiveToolDeclarations.TOOL_SCROLL_SCREEN -> {
                if (isTaskRunning()) {
                    errorResult("An autonomous task is currently running. Call stop_phone_task first.")
                } else {
                    val dir = (call.args["direction"] as? String)?.trim()?.lowercase() ?: "forward"
                    val pkg = perceiver.latestSnapshot()?.packageName.orEmpty().lowercase()
                    val isLauncherHome = pkg.contains("launcher") || pkg.contains("trebuchet")

                    val result = when {
                        dir == "left" || dir == "right" -> actionPerformer.swipeDirection(dir)
                        isLauncherHome && (dir == "up" || dir == "down" || dir == "app_drawer") ->
                            actionPerformer.swipeDirection(dir)
                        dir == "backward" || dir == "up" -> {
                            val scrollRes = actionPerformer.scrollBackward()
                            if (scrollRes.success) scrollRes else actionPerformer.swipeDirection("down")
                        }
                        else -> {
                            // "forward" or "down": move down the feed (physical finger drag upward fallback).
                            val scrollRes = actionPerformer.scrollForward()
                            if (scrollRes.success) scrollRes else actionPerformer.swipeDirection("up")
                        }
                    }
                    onLogToolEvent(result.success, "Live tool scroll_screen($dir) -> ${result.message}")
                    actionResultWithPostScreen(result)
                }
            }

            LiveToolDeclarations.TOOL_CONTINUOUS_SCROLL -> {
                val action = (call.args["action"] as? String)?.trim()?.lowercase() ?: "start"
                if (action == "stop") {
                    onStopContinuousScroll()
                    onLogToolEvent(true, "Live tool continuous_scroll(stop)")
                    linkedMapOf<String, Any?>(
                        "success" to true,
                        "scrolling" to false,
                        "message" to "Stopped continuous scrolling."
                    )
                } else if (!isAccessibilityConnected()) {
                    errorResult("Accessibility service is disconnected.")
                } else if (isTaskRunning()) {
                    errorResult("An autonomous task is currently running. Call stop_phone_task first.")
                } else {
                    val modeRaw = (call.args["mode"] as? String)?.trim()?.lowercase() ?: "until_stop"
                    val mode = if (modeRaw == "pages" || modeRaw == "all_pages") "pages" else "until_stop"
                    val defaultDir = if (mode == "pages") "left" else "up"
                    val dir = (call.args["direction"] as? String)?.trim()?.lowercase()?.ifEmpty { defaultDir } ?: defaultDir
                    val intervalMs = (call.args["interval_ms"] as? Number)?.toLong()
                    val started = onStartContinuousScroll(dir, mode, intervalMs)
                    onLogToolEvent(started, "Live tool continuous_scroll(start, dir=$dir, mode=$mode) -> started=$started")
                    linkedMapOf<String, Any?>(
                        "success" to started,
                        "scrolling" to started,
                        "direction" to dir,
                        "mode" to mode,
                        "message" to if (started) {
                            if (mode == "pages") {
                                "Flipping through all pages ($dir) one by one automatically. Stay silent while pages flip until the completion update."
                            } else {
                                "Continuously scrolling ($dir) until the user says stop or reaches the end."
                            }
                        } else {
                            "Could not start continuous scrolling."
                        }
                    )
                }
            }

            else -> errorResult("Unknown tool '${call.name}'.")
        }

        return LiveToolResponseItem(
            id = call.id,
            name = call.name,
            response = linkedMapOf("output" to resultMap)
        )
    }

    private suspend fun performVisualLocateAndTap(targetDescription: String): ActionResult? {
        val snap = perceiver.captureScreen()
        val screenshot = perceiver.captureScreenshotBase64() ?: return null
        val located = onLocateVisualTarget(targetDescription, screenshot, snap.toCompactString())
        if (!located.found) {
            return ActionResult(
                success = false,
                actionName = "TAP_VISUAL($targetDescription)",
                message = "Visual grounder could not locate '$targetDescription': ${located.reason}"
            )
        }
        val tapRes = actionPerformer.tapPercent(located.xPercent, located.yPercent)
        return ActionResult(
            success = tapRes.success,
            actionName = "TAP_VISUAL($targetDescription)",
            message = "${tapRes.message} (grounded '${targetDescription}' at ${located.xPercent.toInt()}%,${located.yPercent.toInt()}%: ${located.reason})"
        )
    }

    private suspend fun executeFindOnScreen(
        query: String,
        action: String,
        scrollToFind: Boolean,
        maxScrolls: Int
    ): Map<String, Any?> {
        if (!isAccessibilityConnected()) {
            return errorResult("Accessibility service is disconnected.")
        }
        if (action != "find" && isTaskRunning()) {
            return errorResult("An autonomous task is currently running. Call stop_phone_task first before direct screen actions.")
        }

        val allowScroll = scrollToFind && !isTaskRunning()
        var currentSnap = perceiver.captureScreen()
        if (currentSnap.status != PerceptionStatus.SUCCESS) {
            return errorResult(currentSnap.note ?: "Could not read active window (${currentSnap.status.name}).")
        }

        var currentMatches = ElementTextMatcher.findAllMatches(currentSnap.compactElements, query)
        var fallbackMatchSnap: ScreenSnapshot? = if (currentMatches.isNotEmpty()) currentSnap else null
        var fallbackMatches: List<ScreenSearchMatch> = currentMatches
        var scrollsPerformed = 0

        suspend fun scanDirection(forward: Boolean) {
            var steps = 0
            var lastFp = snapshotFingerprint(currentSnap)
            while (!hasActionableMatch(currentMatches, action) && steps < maxScrolls) {
                val scrollRes = if (forward) {
                    actionPerformer.scrollForward()
                } else {
                    actionPerformer.scrollBackward()
                }
                if (!scrollRes.success) break
                steps++
                scrollsPerformed++
                awaitUiSettled(420L)
                val nextSnap = perceiver.captureScreen()
                if (nextSnap.status != PerceptionStatus.SUCCESS) break
                val nextFp = snapshotFingerprint(nextSnap)
                currentSnap = nextSnap
                currentMatches = ElementTextMatcher.findAllMatches(nextSnap.compactElements, query)
                if (fallbackMatches.isEmpty() && currentMatches.isNotEmpty()) {
                    fallbackMatchSnap = nextSnap
                    fallbackMatches = currentMatches
                }
                if (nextFp == lastFp) break
                lastFp = nextFp
            }
        }

        if (!hasActionableMatch(currentMatches, action) && allowScroll) {
            scanDirection(forward = true)
            if (!hasActionableMatch(currentMatches, action)) {
                scanDirection(forward = false)
            }
        }

        val effectiveSnap = if (currentMatches.isNotEmpty()) currentSnap else (fallbackMatchSnap ?: currentSnap)
        val effectiveMatches = if (currentMatches.isNotEmpty()) currentMatches else fallbackMatches

        if (effectiveMatches.isEmpty()) {
            onLogToolEvent(false, "Live tool find_on_screen('$query', action=$action) -> not found after $scrollsPerformed scroll(s)")
            return linkedMapOf<String, Any?>(
                "success" to false,
                "found" to false,
                "query" to query,
                "scrolls_performed" to scrollsPerformed,
                "package_name" to (effectiveSnap.packageName ?: ""),
                "screen_compact" to effectiveSnap.toCompactString(),
                "message" to "No element matching '$query' found (checked ${scrollsPerformed + 1} screen view(s) in ${effectiveSnap.windowTitle ?: effectiveSnap.packageName ?: "screen"})."
            )
        }

        val (screenW, screenH) = actionPerformer.screenDimensions()
        val matchPayload = effectiveMatches.take(8).map { hit ->
            val el = hit.element
            val sw = hit.pairedSwitch
            val xPct = ((el.bounds.centerX.toFloat() / screenW.coerceAtLeast(1)) * 100f).roundToInt()
            val yPct = ((el.bounds.centerY.toFloat() / screenH.coerceAtLeast(1)) * 100f).roundToInt()
            linkedMapOf<String, Any?>(
                "index" to el.index,
                "label" to (el.label ?: ""),
                "type" to el.shortType,
                "x_px" to el.bounds.centerX,
                "y_px" to el.bounds.centerY,
                "x_percent" to xPct,
                "y_percent" to yPct,
                "position_hint" to formatPositionHint(xPct, yPct),
                "clickable" to el.isClickable,
                "checkable" to el.isCheckable,
                "checked" to el.isChecked,
                "paired_switch_index" to sw?.index,
                "paired_switch_checked" to sw?.isChecked
            )
        }

        if (action == "find") {
            val summary = matchPayload.joinToString("; ") { m ->
                val swState = (m["paired_switch_checked"] as? Boolean)?.let {
                    if (it) " [switch ON idx=${m["paired_switch_index"]}]" else " [switch OFF idx=${m["paired_switch_index"]}]"
                }.orEmpty()
                "[${m["index"]}] \"${m["label"]}\" at ${m["position_hint"]} (${m["x_percent"]}%, ${m["y_percent"]}%)$swState"
            }
            onLogToolEvent(true, "Live tool find_on_screen('$query') -> ${effectiveMatches.size} match(es) after $scrollsPerformed scroll(s)")
            return linkedMapOf<String, Any?>(
                "success" to true,
                "found" to true,
                "query" to query,
                "match_count" to effectiveMatches.size,
                "scrolls_performed" to scrollsPerformed,
                "package_name" to (effectiveSnap.packageName ?: ""),
                "matches" to matchPayload,
                "message" to "Found ${effectiveMatches.size} match(es) for '$query': $summary"
            )
        }

        val chosen = pickMatchForAction(effectiveMatches, action)
        if (action == "toggle_off" || action == "toggle_on") {
            val wantChecked = action == "toggle_on"
            val sw = chosen.pairedSwitch
            if (sw != null && sw.isChecked == wantChecked) {
                onLogToolEvent(true, "Live tool find_on_screen('$query', $action) -> already ${if (wantChecked) "ON" else "OFF"}")
                return linkedMapOf<String, Any?>(
                    "success" to true,
                    "found" to true,
                    "already_in_desired_state" to true,
                    "query" to query,
                    "matches" to matchPayload,
                    "message" to "Matching item '${chosen.element.label}' is already ${if (wantChecked) "ON" else "OFF"}."
                )
            }
            val targetEl: CompactElement = sw ?: chosen.element
            val decision = dummyDecision(
                action = LlmDecision.ACTION_CLICK_INDEX,
                index = targetEl.index,
                message = "Toggle '${chosen.element.label}' ${if (wantChecked) "ON" else "OFF"}"
            )
            return executeWithSafety(decision, "find_on_screen($query,$action)->idx=${targetEl.index}") {
                actionPerformer.clickElementByIndex(targetEl.index)
            }
        }

        // action == "click"
        val targetEl = if (chosen.element.isClickable) chosen.element else (chosen.pairedSwitch ?: chosen.element)
        val decision = dummyDecision(
            action = LlmDecision.ACTION_CLICK_INDEX,
            index = targetEl.index,
            message = "Click '${targetEl.label ?: query}'"
        )
        return executeWithSafety(decision, "find_on_screen($query,click)->idx=${targetEl.index}") {
            actionPerformer.clickElementByIndex(targetEl.index)
        }
    }

    private fun hasActionableMatch(matches: List<ScreenSearchMatch>, action: String): Boolean {
        if (matches.isEmpty()) return false
        return when (action) {
            "toggle_off" -> matches.any { it.pairedSwitch?.isChecked == true }
            "toggle_on" -> matches.any { it.pairedSwitch?.isChecked == false }
            else -> true
        }
    }

    private fun pickMatchForAction(matches: List<ScreenSearchMatch>, action: String): ScreenSearchMatch = when (action) {
        "toggle_off" -> matches.firstOrNull { it.pairedSwitch?.isChecked == true } ?: matches.first()
        "toggle_on" -> matches.firstOrNull { it.pairedSwitch?.isChecked == false } ?: matches.first()
        else -> matches.first()
    }

    private fun formatPositionHint(xPct: Int, yPct: Int): String {
        val v = when {
            yPct < 33 -> "top"
            yPct < 67 -> "middle"
            else -> "bottom"
        }
        val h = when {
            xPct < 35 -> "left"
            xPct < 65 -> "center"
            else -> "right"
        }
        return "$v-$h"
    }

    private fun snapshotFingerprint(snapshot: ScreenSnapshot): String {
        val body = snapshot.compactElements.joinToString("|") { el ->
            "${el.shortType}:${el.label.orEmpty()}:${el.bounds.centerY}:${el.isChecked}"
        }
        return "${snapshot.packageName.orEmpty()}:${snapshot.windowTitle.orEmpty()}#$body"
    }

    private suspend fun ensureBubbleModeIfPhoneAction(toolName: String) {
        val keepBlinds = toolName == LiveToolDeclarations.TOOL_GET_PET_STATUS ||
            toolName == LiveToolDeclarations.TOOL_ADJUST_VOLUME ||
            toolName == LiveToolDeclarations.TOOL_ENTER_BLINDS_MODE ||
            toolName == LiveToolDeclarations.TOOL_STOP_PHONE_TASK ||
            toolName == LiveToolDeclarations.TOOL_STOP_SCREEN_SHARE
        if (!keepBlinds && isBlindsActive()) {
            onExitBlindsMode()
        }
    }

    private suspend fun executeWithSafety(
        decision: LlmDecision,
        summary: String,
        maxSettleWaitMs: Long = 260L,
        typedAutocompleteQuery: String? = null,
        perform: suspend () -> ActionResult
    ): Map<String, Any?> {
        if (!isAccessibilityConnected()) {
            return errorResult("Accessibility service is disconnected.")
        }
        if (isTaskRunning()) {
            return errorResult("An autonomous task is currently running. Call stop_phone_task first before direct screen actions.")
        }
        val snapshot = perceiver.latestSnapshot() ?: perceiver.captureScreen()
        val safety = SensitiveActionPolicy.evaluate(decision, snapshot)
        if (safety.requiresConfirmation) {
            val reason = safety.reason ?: "Sensitive phone action detected."
            val approved = requestManualConfirmation(summary, reason)
            onLogToolEvent(approved, "Safety gate for live tool '$summary': approved=$approved")
            if (!approved) {
                return linkedMapOf(
                    "success" to false,
                    "blocked_by_safety" to true,
                    "message" to "Action cancelled: $reason User did not approve it manually."
                )
            }
        }
        val res = perform()
        onLogToolEvent(res.success, "Live tool $summary -> ${res.message}")
        return actionResultWithPostScreen(
            res = res,
            maxSettleWaitMs = maxSettleWaitMs,
            typedAutocompleteQuery = typedAutocompleteQuery,
            beforePkg = snapshot.packageName,
            beforeFp = snapshotFingerprint(snapshot)
        )
    }

    private suspend fun actionResultWithPostScreen(
        res: ActionResult,
        maxSettleWaitMs: Long = 260L,
        typedAutocompleteQuery: String? = null,
        beforePkg: String? = null,
        beforeFp: String? = null
    ): Map<String, Any?> {
        if (res.actionName.startsWith("CLICK_STALE_SCREEN") && isAccessibilityConnected()) {
            val fresh = perceiver.latestSnapshot() ?: perceiver.captureScreen()
            rememberPresentedSnapshot(fresh)
            val (w, h) = actionPerformer.screenDimensions()
            return linkedMapOf(
                "success" to false,
                "stale_screen_detected" to true,
                "action" to res.actionName,
                "message" to res.message,
                "snapshot_id" to fresh.snapshotId,
                "package_name" to (fresh.packageName ?: ""),
                "screen_width" to w,
                "screen_height" to h,
                "screen_compact_after" to fresh.toCompactString()
            )
        }
        if (!res.success || !isAccessibilityConnected()) {
            return linkedMapOf(
                "success" to res.success,
                "action" to res.actionName,
                "message" to res.message
            )
        }
        awaitUiSettled(minOf(maxSettleWaitMs, 320L))
        var after = perceiver.captureScreen()

        val isLauncherSource = beforePkg?.lowercase()?.contains("launcher") == true &&
            (res.actionName.startsWith("CLICK_") || res.actionName.startsWith("TAP_"))
        val isHomeFromNonLauncher = res.actionName == "HOME" &&
            beforePkg != null && !beforePkg.lowercase().contains("launcher")
        val expectPackageTransition = res.actionName.startsWith("OPEN_APP(") || isLauncherSource || isHomeFromNonLauncher

        if (after.status != PerceptionStatus.SUCCESS) {
            // Transient empty/animating window (e.g., Recents opening): wait briefly for active UI to appear.
            after = awaitDynamicResults(
                baseline = after,
                queryHint = null,
                maxWaitMs = 950L,
                requireChange = true,
                requireActiveWindow = true
            )
        } else if (typedAutocompleteQuery != null || hasLoadingIndicator(after)) {
            val asyncBudget = maxOf(maxSettleWaitMs, if (hasLoadingIndicator(after)) 2_000L else 1_400L)
            after = awaitDynamicResults(
                baseline = after,
                queryHint = typedAutocompleteQuery,
                maxWaitMs = asyncBudget,
                requireChange = typedAutocompleteQuery == null
            )
        } else if (isTransientMiniplayer(after)) {
            // Wait briefly for YouTube miniplayer controls (#modern_miniplayer_close) to finish inflating so indices don't shift right after return.
            after = awaitDynamicResults(
                baseline = after,
                queryHint = null,
                maxWaitMs = 750L,
                requireChange = true
            )
        } else if (expectPackageTransition && beforePkg != null && after.packageName == beforePkg) {
            // Wait past app-launch / Home-closing animation until the target window lands.
            after = awaitDynamicResults(
                baseline = after,
                queryHint = null,
                maxWaitMs = 1_100L,
                requireChange = true,
                requirePackageChangeFrom = beforePkg
            )
        } else if (beforeFp != null && snapshotFingerprint(after) == beforeFp) {
            // Navigation/tap animation hasn't completed yet: give one extra settle pass before returning old UI.
            awaitUiSettled(360L)
            after = perceiver.captureScreen()
        }

        rememberPresentedSnapshot(after)
        val (w, h) = actionPerformer.screenDimensions()
        return linkedMapOf(
            "success" to res.success,
            "action" to res.actionName,
            "message" to res.message,
            "snapshot_id" to after.snapshotId,
            "package_name" to (after.packageName ?: ""),
            "screen_width" to w,
            "screen_height" to h,
            "screen_compact_after" to after.toCompactString()
        )
    }

    private fun isTransientMiniplayer(snapshot: ScreenSnapshot): Boolean {
        if (snapshot.packageName != "com.google.android.youtube") return false
        val hasMiniWatchBox = snapshot.compactElements.any { el ->
            el.viewIdShort == "watch_player" && el.bounds.top >= 800 && el.bounds.height in 1..650
        }
        val hasCloseButton = snapshot.compactElements.any { el ->
            el.viewIdShort == "modern_miniplayer_close" ||
                el.label?.contains("close minimised player", ignoreCase = true) == true ||
                el.label?.contains("close minimized player", ignoreCase = true) == true
        }
        return hasMiniWatchBox && !hasCloseButton
    }

    private suspend fun performSafeIndexClick(
        idx: Int,
        expectedLabel: String?,
        presentedSnap: ScreenSnapshot?,
        presentedEl: CompactElement? = presentedSnap?.compactElements?.getOrNull(idx),
        hasExplicitLabel: Boolean = false
    ): ActionResult {
        val liveSnap = perceiver.captureScreen()
        val oldPkg = presentedSnap?.packageName
        val newPkg = liveSnap.packageName
        if (oldPkg != null && newPkg != null && oldPkg != newPkg) {
            val labelPresentOnNewScreen = expectedLabel != null &&
                ElementTextMatcher.findAllMatches(liveSnap.compactElements, expectedLabel).isNotEmpty()
            if (!labelPresentOnNewScreen) {
                return ActionResult(
                    success = false,
                    actionName = "CLICK_STALE_SCREEN($oldPkg->$newPkg)",
                    message = "Screen changed from '$oldPkg' to '$newPkg'; aborted stale index [$idx] tap and refreshed screen."
                )
            }
        }

        val liveEl = liveSnap.compactElements.getOrNull(idx)
        val viewIdChanged = expectedLabel == null &&
            presentedEl?.viewIdShort != null &&
            liveEl?.viewIdShort != presentedEl.viewIdShort
        val indexStillMatches = when {
            expectedLabel != null -> labelsMatchForRebind(liveEl?.label, expectedLabel)
            viewIdChanged -> false
            else -> true
        }

        val accidentalMiniplayerExpand = !hasExplicitLabel &&
            liveEl?.viewIdShort == "player_overlays" &&
            liveEl.bounds.top >= 800 &&
            liveEl.bounds.height in 1..650 &&
            presentedEl?.viewIdShort != "player_overlays"

        if (indexStillMatches && liveEl != null && !accidentalMiniplayerExpand) {
            val direct = actionPerformer.clickElementByIndex(idx)
            if (direct.success || expectedLabel == null) return direct
        }

        if (expectedLabel != null) {
            // Dynamic UI shift (e.g. YouTube thumbnail refresh or MSRTCN stop load): re-locate by label!
            val matches = ElementTextMatcher.findAllMatches(liveSnap.compactElements, expectedLabel)
            val best = matches.firstOrNull { it.element.isClickable } ?: matches.firstOrNull()
            if (best != null) {
                val targetEl = if (best.element.isClickable) best.element else (best.pairedSwitch ?: best.element)
                val rebound = actionPerformer.clickElementByIndex(targetEl.index)
                if (rebound.success) {
                    return ActionResult(
                        success = true,
                        actionName = "CLICK_REBOUND($idx->${targetEl.index}:'$expectedLabel')",
                        message = "Dynamic UI shifted [$idx]->[${targetEl.index}]; ${rebound.message}"
                    )
                }
            }
            val textClick = actionPerformer.clickByText(expectedLabel)
            if (textClick.success) return textClick
            return performVisualLocateAndTap(expectedLabel) ?: textClick
        }

        if (viewIdChanged) {
            val targetId = presentedEl.viewIdShort
            val idMatch = liveSnap.compactElements.firstOrNull { it.viewIdShort == targetId && it.isClickable }
                ?: liveSnap.compactElements.firstOrNull { it.viewIdShort == targetId }
            if (idMatch != null) {
                val rebound = actionPerformer.clickElementByIndex(idMatch.index)
                if (rebound.success) {
                    return ActionResult(
                        success = true,
                        actionName = "CLICK_REBOUND($idx->${idMatch.index}:#$targetId)",
                        message = "Dynamic UI shifted #$targetId [$idx]->[${idMatch.index}]; ${rebound.message}"
                    )
                }
            }
            return ActionResult(
                success = false,
                actionName = "CLICK_STALE_INDEX($idx)",
                message = "Element at [$idx] shifted (#$targetId -> #${liveEl?.viewIdShort}); aborted stale tap and refreshed screen."
            )
        }

        if (accidentalMiniplayerExpand) {
            return ActionResult(
                success = false,
                actionName = "CLICK_STALE_INDEX($idx)",
                message = "Blocked stale tap on YouTube minimised player overlay at [$idx]; dismiss 'Close minimised player' or click by text."
            )
        }

        return actionPerformer.clickElementByIndex(idx)
    }

    private suspend fun awaitDynamicResults(
        baseline: ScreenSnapshot,
        queryHint: String?,
        maxWaitMs: Long,
        requireChange: Boolean,
        requirePackageChangeFrom: String? = null,
        requireActiveWindow: Boolean = false
    ): ScreenSnapshot {
        if (!requireChange && queryHint != null && hasNonInputSuggestion(baseline, queryHint) && !hasLoadingIndicator(baseline)) {
            return baseline
        }
        val startMs = System.currentTimeMillis()
        val baselineFp = snapshotFingerprint(baseline)
        var latest = baseline
        val maxPasses = 5
        for (pass in 0 until maxPasses) {
            val remaining = maxWaitMs - (System.currentTimeMillis() - startMs)
            if (remaining <= 60L) break
            awaitUiSettled(minOf(remaining, 320L))
            if (System.currentTimeMillis() - startMs < (pass + 1) * 140L) {
                delay(120.milliseconds)
            }
            val candidate = perceiver.captureScreen()
            latest = candidate
            val loadingNow = hasLoadingIndicator(candidate)
            if (requireActiveWindow) {
                if (candidate.status == PerceptionStatus.SUCCESS &&
                    candidate.compactElements.isNotEmpty() &&
                    !loadingNow
                ) {
                    return candidate
                }
                continue
            }
            if (requirePackageChangeFrom != null) {
                if (candidate.status == PerceptionStatus.SUCCESS &&
                    candidate.packageName != null &&
                    candidate.packageName != requirePackageChangeFrom &&
                    candidate.compactElements.size > 3 &&
                    !loadingNow
                ) {
                    return candidate
                }
                continue
            }
            if (queryHint != null && hasNonInputSuggestion(candidate, queryHint) && !loadingNow) {
                return candidate
            }
            val changed = snapshotFingerprint(candidate) != baselineFp
            if (changed && !loadingNow) {
                return candidate
            }
        }
        return latest
    }

    private fun hasLoadingIndicator(snapshot: ScreenSnapshot): Boolean =
        snapshot.compactElements.any { el ->
            val t = el.shortType.lowercase()
            val lbl = el.label.orEmpty().lowercase()
            t.contains("progressbar") ||
                lbl == "loading" ||
                lbl.contains("loading...") ||
                lbl.contains("please wait") ||
                lbl.contains("fetching") ||
                lbl.contains("searching")
        }

    private fun hasNonInputSuggestion(snapshot: ScreenSnapshot, query: String): Boolean {
        val tokens = query.trim().lowercase().split(Regex("\\s+")).filter { it.length >= 2 }
        if (tokens.isEmpty()) return false
        return snapshot.compactElements.any { el ->
            if (el.isEditable) return@any false
            val lbl = el.label.orEmpty().lowercase()
            if (lbl.isEmpty()) return@any false
            tokens.any { token -> lbl.contains(token) }
        }
    }

    private fun labelsMatchForRebind(currentLabel: String?, expectedLabel: String): Boolean {
        val curr = currentLabel?.trim()?.lowercase().orEmpty()
        val exp = expectedLabel.trim().lowercase()
        if (curr.isEmpty() || exp.isEmpty()) return false
        return curr == exp || curr.contains(exp) || exp.contains(curr)
    }

    private fun rememberPresentedSnapshot(snapshot: ScreenSnapshot) {
        if (snapshot.status != PerceptionStatus.SUCCESS) return
        if (recentSnapshots.lastOrNull()?.snapshotId == snapshot.snapshotId) return
        recentSnapshots.addLast(snapshot)
        while (recentSnapshots.size > MAX_REMEMBERED_SNAPSHOTS) {
            recentSnapshots.removeFirst()
        }
    }

    private fun snapshotById(snapshotId: Long?): ScreenSnapshot? {
        if (snapshotId != null) {
            recentSnapshots.firstOrNull { it.snapshotId == snapshotId }?.let { return it }
        }
        return recentSnapshots.lastOrNull()
    }

    companion object {
        private const val MAX_REMEMBERED_SNAPSHOTS = 6
    }

    private fun errorResult(msg: String): Map<String, Any?> = linkedMapOf(
        "success" to false,
        "message" to msg
    )

    private fun dummyDecision(
        action: String,
        index: Int? = null,
        x: Float? = null,
        y: Float? = null,
        startX: Float? = null,
        startY: Float? = null,
        endX: Float? = null,
        endY: Float? = null,
        durationMs: Long? = null,
        text: String? = null,
        packageName: String? = null,
        message: String
    ) = LlmDecision(
        action = action,
        index = index,
        x = x,
        y = y,
        startX = startX,
        startY = startY,
        endX = endX,
        endY = endY,
        durationMs = durationMs,
        text = text,
        packageName = packageName,
        reasoning = "Requested via Gemini Live tool call",
        message = message,
        emotion = AgentEmotion.WORKING
    )
}
