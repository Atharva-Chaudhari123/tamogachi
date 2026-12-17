package com.example.tamogachi.agent.action

import com.example.tamogachi.agent.model.ActionResult

/**
 * Abstraction for all device-control actions PetAgent can execute.
 *
 * Future LLM planners and automation loops depend only on this interface,
 * keeping Android AccessibilityService mechanics isolated behind it.
 */
interface ActionPerformer {
    suspend fun performBack(): ActionResult
    suspend fun performHome(): ActionResult
    suspend fun performRecents(): ActionResult

    /**
     * Clicks the element at [index] from the latest compact screen snapshot,
     * falling back to a coordinate tap at its center if direct Accessibility click fails.
     */
    suspend fun clickElementByIndex(index: Int): ActionResult

    suspend fun tapAt(x: Float, y: Float): ActionResult

    suspend fun swipe(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long = 300L
    ): ActionResult

    suspend fun typeText(text: String): ActionResult
    suspend fun scrollForward(): ActionResult
    suspend fun scrollBackward(): ActionResult
    suspend fun openApp(packageName: String): ActionResult
    suspend fun openSettingsPanel(settingKey: String): ActionResult

    suspend fun screenDimensions(): Pair<Int, Int> = 1080 to 2340

    suspend fun tapPercent(xPercent: Float, yPercent: Float): ActionResult =
        ActionResult(false, "TAP_PERCENT", "Percentage tap not implemented.")

    suspend fun swipeDirection(direction: String, durationMs: Long = 320L): ActionResult =
        ActionResult(false, "SWIPE($direction)", "Directional swipe not implemented.")

    suspend fun swipePercent(
        startXPercent: Float,
        startYPercent: Float,
        endXPercent: Float,
        endYPercent: Float,
        durationMs: Long = 300L
    ): ActionResult =
        ActionResult(false, "SWIPE_PERCENT", "Percentage swipe not implemented.")

    suspend fun adjustVolume(
        direction: String,
        percent: Int? = null,
        stream: String = "auto",
        steps: Int = 2
    ): ActionResult =
        ActionResult(false, "ADJUST_VOLUME", "Volume control not implemented.")

    suspend fun clickByText(query: String): ActionResult =
        ActionResult(false, "CLICK_TEXT", "Text click not implemented.")

    suspend fun typeTextAndSubmit(text: String, submit: Boolean = false): ActionResult =
        if (!submit) typeText(text) else typeText(text)

    suspend fun submitOrPressEnter(): ActionResult =
        ActionResult(false, "PRESS_ENTER", "IME submit not implemented.")

    suspend fun clipboardAction(
        action: String,
        text: String? = null,
        index: Int? = null
    ): ActionResult =
        ActionResult(false, "CLIPBOARD($action)", "Clipboard action not implemented.")
}
