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
    const val TOOL_START_SCREEN_SHARE = "start_screen_share"
    const val TOOL_STOP_SCREEN_SHARE = "stop_screen_share"
    const val TOOL_GET_SCREEN_STATE = "get_screen_state"
    const val TOOL_OPEN_APP = "open_app"
    const val TOOL_OPEN_SETTINGS_PANEL = "open_settings_panel"
    const val TOOL_PRESS_BACK = "press_back"
    const val TOOL_PRESS_HOME = "press_home"
    const val TOOL_PRESS_RECENTS = "press_recents"
    const val TOOL_CLICK_ELEMENT = "click_element"
    const val TOOL_TAP_SCREEN = "tap_screen"
    const val TOOL_SWIPE_SCREEN = "swipe_screen"
    const val TOOL_TYPE_TEXT = "type_text"
    const val TOOL_SCROLL_SCREEN = "scroll_screen"
    const val TOOL_ADJUST_VOLUME = "adjust_volume"
    const val TOOL_ENTER_BLINDS_MODE = "enter_blinds_mode"
    const val TOOL_EXIT_BLINDS_MODE = "exit_blinds_mode"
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
            name = TOOL_START_SCREEN_SHARE,
            description = "Start live screen sharing so PetAgent can visually see the user's phone screen in real time. Call this whenever the user says 'can you see my screen', 'turn on screen share', 'look at this', or asks a question about something currently visible on screen while screen sharing is off."
        ),
        declaration(
            name = TOOL_STOP_SCREEN_SHARE,
            description = "Stop live screen sharing when the user asks to turn off screen share, stop looking at the screen, or switch back to audio-only mode."
        ),
        declaration(
            name = TOOL_GET_SCREEN_STATE,
            description = "Read the active screen package, window title, screen pixel resolution, and compact indexed interactive UI elements (passwords are always redacted)."
        ),
        declaration(
            name = TOOL_OPEN_APP,
            description = "Launch an installed Android application by its package name OR friendly display name (for example, 'com.android.settings', 'Chrome', 'YouTube').",
            properties = mapOf(
                "package_name" to prop("STRING", "Android package name or app display name to open.")
            ),
            required = listOf("package_name")
        ),
        declaration(
            name = TOOL_OPEN_SETTINGS_PANEL,
            description = "Jump directly to an Android quick settings panel or settings page without extra clicks.",
            properties = mapOf(
                "setting" to prop("STRING", "One of: wifi, internet, bluetooth, volume, display, battery, apps, main.")
            ),
            required = listOf("setting")
        ),
        declaration(
            name = TOOL_ADJUST_VOLUME,
            description = "Directly change, raise, lower, mute, or set phone volume without hunting for sliders. Works on any screen.",
            properties = mapOf(
                "direction" to prop("STRING", "One of: 'up', 'down', 'set', 'mute', 'unmute'."),
                "percent" to prop("INTEGER", "Optional 0-100 target percentage (for 'set') or step percentage delta (for 'up'/'down')."),
                "stream" to prop("STRING", "Optional: 'auto' (default: lowers pet voice + media when talking), 'media', 'call', 'ring', 'alarm', 'notification'."),
                "steps" to prop("INTEGER", "Optional 1-10 steps for 'up'/'down' when percent is omitted (default 2).")
            ),
            required = listOf("direction")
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
            description = "Tap a location on screen. Prefer normalized percentage coordinates (x_percent, y_percent in 0..100) or exact display pixels (x, y) from get_screen_state.",
            properties = mapOf(
                "x_percent" to prop("NUMBER", "Horizontal screen position from 0 (left) to 100 (right)."),
                "y_percent" to prop("NUMBER", "Vertical screen position from 0 (top) to 100 (bottom)."),
                "x" to prop("NUMBER", "Optional horizontal coordinate in full screen pixels."),
                "y" to prop("NUMBER", "Optional vertical coordinate in full screen pixels.")
            )
        ),
        declaration(
            name = TOOL_SWIPE_SCREEN,
            description = "Swipe the screen. Use direction='up' on Home screen to open the App Drawer, 'notifications' to pull down notifications, 'down'/'left'/'right' for physical swipes, OR pass percentage/pixel endpoints.",
            properties = mapOf(
                "direction" to prop("STRING", "Preferred shortcut: 'up', 'down', 'left', 'right', 'app_drawer', or 'notifications'."),
                "start_x_percent" to prop("NUMBER", "Optional start X percentage 0..100."),
                "start_y_percent" to prop("NUMBER", "Optional start Y percentage 0..100."),
                "end_x_percent" to prop("NUMBER", "Optional end X percentage 0..100."),
                "end_y_percent" to prop("NUMBER", "Optional end Y percentage 0..100."),
                "start_x" to prop("NUMBER", "Optional start X in screen pixels."),
                "start_y" to prop("NUMBER", "Optional start Y in screen pixels."),
                "end_x" to prop("NUMBER", "Optional end X in screen pixels."),
                "end_y" to prop("NUMBER", "Optional end Y in screen pixels."),
                "duration_ms" to prop("INTEGER", "Gesture duration in milliseconds (default 320).")
            )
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
            description = "Scroll lists forward/backward or perform a directional swipe ('up', 'down', 'left', 'right') with automatic swipe fallback.",
            properties = mapOf(
                "direction" to prop("STRING", "One of: 'forward', 'backward', 'up', 'down', 'left', 'right'.")
            ),
            required = listOf("direction")
        ),
        declaration(
            name = TOOL_ENTER_BLINDS_MODE,
            description = "Put the phone into full-screen black Ambient Blinds mode showing the large expressive Tamagotchi face like a smart desk display. Call when the user says 'put blinds', 'blinds on', 'ambient mode', 'desk mode', or 'standby face'."
        ),
        declaration(
            name = TOOL_EXIT_BLINDS_MODE,
            description = "Exit Ambient Blinds mode back to the small corner bubble so the normal phone screen is visible. Call when the user says 'remove blinds', 'exit blinds', 'show my phone', or switches out of desk mode."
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
