package com.example.tamogachi.agent.voice

import com.example.tamogachi.agent.action.ActionPerformer
import com.example.tamogachi.agent.llm.AgentEmotion
import com.example.tamogachi.agent.llm.LlmDecision
import com.example.tamogachi.agent.model.ActionResult
import com.example.tamogachi.agent.model.PerceptionStatus
import com.example.tamogachi.agent.perception.ScreenPerceiver
import com.example.tamogachi.agent.pet.PetStats
import com.example.tamogachi.agent.safety.SensitiveActionPolicy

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
    private val isScreenSharing: () -> Boolean = { false },
    private val isBlindsActive: () -> Boolean = { false },
    private val petStatsProvider: () -> PetStats,
    private val onStartAutonomousGoal: (String) -> Boolean,
    private val onStopAutonomousGoal: () -> Unit,
    private val onRequestStartScreenShare: suspend () -> Boolean = { false },
    private val onStopScreenShare: () -> Unit = {},
    private val onEnterBlindsMode: suspend () -> Boolean = { false },
    private val onExitBlindsMode: suspend () -> Boolean = { true },
    private val awaitUiSettled: suspend (maxWaitMs: Long) -> Unit = {},
    private val requestManualConfirmation: suspend (actionSummary: String, reason: String) -> Boolean,
    private val onLogToolEvent: (success: Boolean, message: String) -> Unit
) {

    suspend fun execute(call: LiveFunctionCall): LiveToolResponseItem {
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
                val ok = snapshot.status == PerceptionStatus.SUCCESS
                val (w, h) = actionPerformer.screenDimensions()
                onLogToolEvent(ok, "Live tool get_screen_state() -> ${snapshot.status.name}")
                linkedMapOf<String, Any?>(
                    "success" to ok,
                    "status" to snapshot.status.name,
                    "package_name" to (snapshot.packageName ?: ""),
                    "window_title" to (snapshot.windowTitle ?: ""),
                    "screen_width" to w,
                    "screen_height" to h,
                    "screen_compact" to snapshot.toCompactString(),
                    "note" to (snapshot.note ?: "")
                )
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
                    executeWithSafety(decision, "open_app($pkg)") {
                        actionPerformer.openApp(pkg)
                    }
                }
            }

            LiveToolDeclarations.TOOL_OPEN_SETTINGS_PANEL -> {
                val setting = (call.args["setting"] as? String)?.trim().orEmpty()
                if (setting.isEmpty()) {
                    errorResult("Missing 'setting' parameter.")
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
                actionResultWithPostScreen(actionPerformer.performBack())

            LiveToolDeclarations.TOOL_PRESS_HOME ->
                actionResultWithPostScreen(actionPerformer.performHome())

            LiveToolDeclarations.TOOL_PRESS_RECENTS ->
                actionResultWithPostScreen(actionPerformer.performRecents())

            LiveToolDeclarations.TOOL_CLICK_ELEMENT -> {
                val idx = (call.args["index"] as? Number)?.toInt()
                if (idx == null || idx < 0) {
                    errorResult("Invalid or missing element index.")
                } else {
                    val decision = dummyDecision(
                        action = LlmDecision.ACTION_CLICK_INDEX,
                        index = idx,
                        message = "Click element [$idx]"
                    )
                    executeWithSafety(decision, "click_element($idx)") {
                        actionPerformer.clickElementByIndex(idx)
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
                if (text.isNullOrEmpty()) {
                    errorResult("Missing 'text' argument.")
                } else {
                    val decision = dummyDecision(
                        action = LlmDecision.ACTION_TYPE_TEXT,
                        text = text,
                        message = "Type text (${text.length} chars)"
                    )
                    executeWithSafety(decision, "type_text") {
                        actionPerformer.typeText(text)
                    }
                }
            }

            LiveToolDeclarations.TOOL_SCROLL_SCREEN -> {
                val dir = (call.args["direction"] as? String)?.trim()?.lowercase() ?: "forward"
                val pkg = perceiver.latestSnapshot()?.packageName.orEmpty().lowercase()
                val isLauncherHome = pkg.contains("launcher") || pkg.contains("trebuchet")

                val result = when {
                    dir == "left" || dir == "right" -> actionPerformer.swipeDirection(dir)
                    isLauncherHome && (dir == "up" || dir == "down" || dir == "app_drawer") ->
                        actionPerformer.swipeDirection(dir)
                    dir == "backward" -> actionPerformer.scrollBackward()
                    dir == "up" -> {
                        val scrollRes = actionPerformer.scrollBackward()
                        if (scrollRes.success) scrollRes else actionPerformer.swipeDirection("up")
                    }
                    dir == "down" -> {
                        val scrollRes = actionPerformer.scrollForward()
                        if (scrollRes.success) scrollRes else actionPerformer.swipeDirection("down")
                    }
                    else -> {
                        val scrollRes = actionPerformer.scrollForward()
                        if (scrollRes.success) scrollRes else actionPerformer.swipeDirection("up")
                    }
                }
                onLogToolEvent(result.success, "Live tool scroll_screen($dir) -> ${result.message}")
                actionResultWithPostScreen(result)
            }

            else -> errorResult("Unknown tool '${call.name}'.")
        }

        return LiveToolResponseItem(
            id = call.id,
            name = call.name,
            response = linkedMapOf("output" to resultMap)
        )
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
        perform: suspend () -> ActionResult
    ): Map<String, Any?> {
        if (!isAccessibilityConnected()) {
            return errorResult("Accessibility service is disconnected.")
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
        return actionResultWithPostScreen(res)
    }

    private suspend fun actionResultWithPostScreen(res: ActionResult): Map<String, Any?> {
        if (!res.success || !isAccessibilityConnected()) {
            return linkedMapOf(
                "success" to res.success,
                "action" to res.actionName,
                "message" to res.message
            )
        }
        awaitUiSettled(400L)
        val after = perceiver.captureScreen()
        val (w, h) = actionPerformer.screenDimensions()
        return linkedMapOf(
            "success" to res.success,
            "action" to res.actionName,
            "message" to res.message,
            "package_name" to (after.packageName ?: ""),
            "screen_width" to w,
            "screen_height" to h,
            "screen_compact_after" to after.toCompactString()
        )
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
