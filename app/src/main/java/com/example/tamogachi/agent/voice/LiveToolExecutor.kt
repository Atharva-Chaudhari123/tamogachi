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
    private val petStatsProvider: () -> PetStats,
    private val onStartAutonomousGoal: (String) -> Boolean,
    private val onStopAutonomousGoal: () -> Unit,
    private val requestManualConfirmation: suspend (actionSummary: String, reason: String) -> Boolean,
    private val onLogToolEvent: (success: Boolean, message: String) -> Unit
) {

    suspend fun execute(call: LiveFunctionCall): LiveToolResponseItem {
        val resultMap = when (call.name) {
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

            LiveToolDeclarations.TOOL_GET_SCREEN_STATE -> {
                val snapshot = perceiver.captureScreen()
                val ok = snapshot.status == PerceptionStatus.SUCCESS
                onLogToolEvent(ok, "Live tool get_screen_state() -> ${snapshot.status.name}")
                linkedMapOf<String, Any?>(
                    "success" to ok,
                    "status" to snapshot.status.name,
                    "package_name" to (snapshot.packageName ?: ""),
                    "window_title" to (snapshot.windowTitle ?: ""),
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

            LiveToolDeclarations.TOOL_PRESS_BACK ->
                actionResultToMap(actionPerformer.performBack())

            LiveToolDeclarations.TOOL_PRESS_HOME ->
                actionResultToMap(actionPerformer.performHome())

            LiveToolDeclarations.TOOL_PRESS_RECENTS ->
                actionResultToMap(actionPerformer.performRecents())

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
                val x = (call.args["x"] as? Number)?.toFloat()
                val y = (call.args["y"] as? Number)?.toFloat()
                if (x == null || y == null) {
                    errorResult("Missing x or y coordinates.")
                } else {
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
            }

            LiveToolDeclarations.TOOL_SWIPE_SCREEN -> {
                val sx = (call.args["start_x"] as? Number)?.toFloat()
                val sy = (call.args["start_y"] as? Number)?.toFloat()
                val ex = (call.args["end_x"] as? Number)?.toFloat()
                val ey = (call.args["end_y"] as? Number)?.toFloat()
                val dur = (call.args["duration_ms"] as? Number)?.toLong() ?: 300L
                if (sx == null || sy == null || ex == null || ey == null) {
                    errorResult("Missing swipe coordinates.")
                } else {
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
                val result = if (dir == "backward" || dir == "up") {
                    actionPerformer.scrollBackward()
                } else {
                    actionPerformer.scrollForward()
                }
                actionResultToMap(result)
            }

            else -> errorResult("Unknown tool '${call.name}'.")
        }

        return LiveToolResponseItem(
            id = call.id,
            name = call.name,
            response = linkedMapOf("output" to resultMap)
        )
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
        return actionResultToMap(res)
    }

    private fun actionResultToMap(res: ActionResult): Map<String, Any?> = linkedMapOf(
        "success" to res.success,
        "action" to res.actionName,
        "message" to res.message
    )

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
