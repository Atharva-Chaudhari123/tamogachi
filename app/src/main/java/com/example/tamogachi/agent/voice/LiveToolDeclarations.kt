package com.example.tamogachi.agent.voice

/**
 * Declares PetAgent's Android companion capabilities and Accessibility actions as
 * Gemini Live API `functionDeclarations` schemas.
 *
 * Uses pure Kotlin maps/lists so schemas are serialized uniformly via `SimpleJson`
 * and verified directly in JVM unit tests without `android.jar` dependencies.
 */
object LiveToolDeclarations {

    const val TOOL_RUN_PHONE_TASK = "run_phone_task"
    const val TOOL_STOP_PHONE_TASK = "stop_phone_task"
    const val TOOL_GET_SCREEN_STATE = "get_screen_state"
    const val TOOL_OPEN_APP = "open_app"
    const val TOOL_PRESS_BACK = "press_back"
    const val TOOL_PRESS_HOME = "press_home"
    const val TOOL_PRESS_RECENTS = "press_recents"
    const val TOOL_CLICK_ELEMENT = "click_element"
    const val TOOL_TAP_SCREEN = "tap_screen"
    const val TOOL_SWIPE_SCREEN = "swipe_screen"
    const val TOOL_TYPE_TEXT = "type_text"
    const val TOOL_SCROLL_SCREEN = "scroll_screen"
    const val TOOL_GET_PET_STATUS = "get_pet_status"

    fun buildFunctionDeclarations(): List<Map<String, Any?>> = listOf(
        declaration(
            name = TOOL_RUN_PHONE_TASK,
            description = "Launch PetAgent's multi-step autonomous visual UI loop to complete a user's phone task (e.g., 'open Settings and turn on Wi-Fi'). Respects all safety and confirmation gates.",
            properties = mapOf(
                "goal" to prop("STRING", "Natural-language task goal faithful to the user's request.")
            ),
            required = listOf("goal")
        ),
        declaration(
            name = TOOL_STOP_PHONE_TASK,
            description = "Stop any currently running autonomous phone task immediately."
        ),
        declaration(
            name = TOOL_GET_SCREEN_STATE,
            description = "Read the active screen package, window title, and compact indexed interactive UI elements (passwords are always redacted)."
        ),
        declaration(
            name = TOOL_OPEN_APP,
            description = "Launch an installed Android application by its package name (for example, 'com.android.settings').",
            properties = mapOf(
                "package_name" to prop("STRING", "Exact Android package name to open.")
            ),
            required = listOf("package_name")
        ),
        declaration(
            name = TOOL_PRESS_BACK,
            description = "Perform the Android global Back navigation action."
        ),
        declaration(
            name = TOOL_PRESS_HOME,
            description = "Return to the Android Home screen."
        ),
        declaration(
            name = TOOL_PRESS_RECENTS,
            description = "Open the Android Recents / Overview screen."
        ),
        declaration(
            name = TOOL_CLICK_ELEMENT,
            description = "Click an interactive UI element by its compact index from get_screen_state (falls back to coordinate tap if needed).",
            properties = mapOf(
                "index" to prop("INTEGER", "Zero-based compact element index.")
            ),
            required = listOf("index")
        ),
        declaration(
            name = TOOL_TAP_SCREEN,
            description = "Tap specific pixel coordinates on the phone screen.",
            properties = mapOf(
                "x" to prop("NUMBER", "Horizontal screen coordinate in pixels."),
                "y" to prop("NUMBER", "Vertical screen coordinate in pixels.")
            ),
            required = listOf("x", "y")
        ),
        declaration(
            name = TOOL_SWIPE_SCREEN,
            description = "Swipe from (start_x, start_y) to (end_x, end_y) over an optional duration.",
            properties = mapOf(
                "start_x" to prop("NUMBER", "Start X pixel coordinate."),
                "start_y" to prop("NUMBER", "Start Y pixel coordinate."),
                "end_x" to prop("NUMBER", "End X pixel coordinate."),
                "end_y" to prop("NUMBER", "End Y pixel coordinate."),
                "duration_ms" to prop("INTEGER", "Gesture duration in milliseconds (default 300).")
            ),
            required = listOf("start_x", "start_y", "end_x", "end_y")
        ),
        declaration(
            name = TOOL_TYPE_TEXT,
            description = "Type text into the currently focused editable field on screen.",
            properties = mapOf(
                "text" to prop("STRING", "Text to enter into the focused input.")
            ),
            required = listOf("text")
        ),
        declaration(
            name = TOOL_SCROLL_SCREEN,
            description = "Scroll the current scrollable container forward or backward.",
            properties = mapOf(
                "direction" to prop("STRING", "Either 'forward' or 'backward'.")
            ),
            required = listOf("direction")
        ),
        declaration(
            name = TOOL_GET_PET_STATUS,
            description = "Read PetAgent's local mood and energy stats plus accessibility and overlay connection state."
        )
    )

    private fun declaration(
        name: String,
        description: String,
        properties: Map<String, Map<String, Any?>> = emptyMap(),
        required: List<String> = emptyList()
    ): Map<String, Any?> {
        val base = linkedMapOf<String, Any?>(
            "name" to name,
            "description" to description
        )
        if (properties.isNotEmpty()) {
            base["parameters"] = linkedMapOf(
                "type" to "OBJECT",
                "properties" to properties,
                "required" to required
            )
        }
        return base
    }

    private fun prop(type: String, description: String): Map<String, Any?> = linkedMapOf(
        "type" to type,
        "description" to description
    )
}
