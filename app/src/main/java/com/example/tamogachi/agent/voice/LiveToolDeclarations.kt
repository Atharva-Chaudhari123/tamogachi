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
    const val TOOL_WAIT_FOR_UI = "wait_for_ui"
    const val TOOL_OPEN_APP = "open_app"
    const val TOOL_OPEN_SETTINGS_PANEL = "open_settings_panel"
    const val TOOL_PRESS_BACK = "press_back"
    const val TOOL_PRESS_HOME = "press_home"
    const val TOOL_PRESS_RECENTS = "press_recents"
    const val TOOL_CLICK_ELEMENT = "click_element"
    const val TOOL_CLICK_TEXT = "click_text"
    const val TOOL_FIND_ON_SCREEN = "find_on_screen"
    const val TOOL_TAP_VISUAL = "tap_visual"
    const val TOOL_TAP_SCREEN = "tap_screen"
    const val TOOL_SWIPE_SCREEN = "swipe_screen"
    const val TOOL_TYPE_TEXT = "type_text"
    const val TOOL_PRESS_ENTER = "press_enter"
    const val TOOL_SCROLL_SCREEN = "scroll_screen"
    const val TOOL_CONTINUOUS_SCROLL = "continuous_scroll"
    const val TOOL_ADJUST_VOLUME = "adjust_volume"
    const val TOOL_ENTER_BLINDS_MODE = "enter_blinds_mode"
    const val TOOL_EXIT_BLINDS_MODE = "exit_blinds_mode"
    const val TOOL_GET_PET_STATUS = "get_pet_status"
    const val TOOL_PLAY_PET_ANIMATION = "play_pet_animation"
    const val TOOL_END_LIVE_CONVERSATION = "end_live_conversation"
    const val TOOL_VERIFY_APPROVAL_PIN = "verify_approval_pin"
    const val TOOL_READ_NOTIFICATIONS = "read_notifications"
    const val TOOL_DISMISS_NOTIFICATION = "dismiss_notification"
    const val TOOL_CLIPBOARD_ACTION = "clipboard_action"

    fun buildFunctionDeclarations(): List<Map<String, Any?>> = listOf(
        declaration(
            name = TOOL_RUN_PHONE_TASK,
            description = "Launch PetAgent's multi-step autonomous visual UI loop to complete a user's phone task (e.g., 'open Settings and turn on Wi-Fi'). Respects all safety and confirmation gates.",
            properties = mapOf(
                "goal" to prop("STRING", "Natural-language task goal faithful to the user's request. Include any switch constraint (e.g., dismiss current video/item and pick a different one).")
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
            description = "Read the active screen package, window title, snapshot_id, screen pixel resolution, and compact indexed interactive UI elements across active windows/popups (passwords are always redacted)."
        ),
        declaration(
            name = TOOL_WAIT_FOR_UI,
            description = "Wait briefly for server-fetched autocomplete stops, search results, spinners, or dynamic media transitions to finish loading, waking immediately when screen content changes, and return the refreshed UI tree.",
            properties = mapOf(
                "wait_ms" to prop("INTEGER", "Max milliseconds to wait (400..4000, default 1500)."),
                "reason" to prop("STRING", "Optional short reason (e.g., 'waiting for bus stops').")
            )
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
            description = "Click an interactive UI element by its compact index from the latest screen tree (falls back to coordinate tap or expected_label re-match if dynamic updates shifted indices).",
            properties = mapOf(
                "index" to prop("INTEGER", "Zero-based compact element index."),
                "expected_label" to prop("STRING", "Recommended on dynamic UIs: exact/partial label shown at that index so PetAgent re-locates it safely if indices shifted."),
                "snapshot_id" to prop("INTEGER", "Optional snapshot_id from get_screen_state / screen_compact_after.")
            ),
            required = listOf("index")
        ),
        declaration(
            name = TOOL_CLICK_TEXT,
            description = "Find and click a visible button, bus stop, dropdown suggestion, menu option, tab, or date by its exact or partial text across ALL active windows and popups (falls back to visual coordinate grounding if needed).",
            properties = mapOf(
                "text" to prop("STRING", "Visible label or partial text to click (e.g., 'Pune Swargate', '17', 'Search Buses').")
            ),
            required = listOf("text")
        ),
        declaration(
            name = TOOL_FIND_ON_SCREEN,
            description = "Search the screen (auto-scrolling long lists up and down if needed) for any label, alarm time (e.g. '6:00', '6 am'), setting, contact, or button. Returns exact indices, screen positions, and paired row Switch ON/OFF states so you can point out what's where or toggle/click it accurately.",
            properties = mapOf(
                "query" to prop("STRING", "Text, time, or item label to search for (e.g. '6 am', '06:00', 'Bluetooth', 'Save')."),
                "action" to prop("STRING", "One of: 'find' (default, locate and report positions/states), 'click' (tap the match), 'toggle_off' (turn off a matching Switch if ON), 'toggle_on' (turn on a matching Switch if OFF)."),
                "scroll_to_find" to prop("BOOLEAN", "Whether to scroll long lists automatically to find off-screen items (default true)."),
                "max_scrolls" to prop("INTEGER", "Maximum scroll steps per direction while searching (default 10).")
            ),
            required = listOf("query")
        ),
        declaration(
            name = TOOL_TAP_VISUAL,
            description = "Use precision vision grounding on a high-res coordinate-grid screenshot to locate and tap any visual UI element, icon, calendar date, or custom canvas target by description.",
            properties = mapOf(
                "target" to prop("STRING", "Clear visual description of what to tap (e.g., 'the 17 date in tomorrow column', 'the Swargate option in dropdown', 'blue arrow icon').")
            ),
            required = listOf("target")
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
            description = "Type text into the focused editable field (auto-focuses an editable box if needed), optionally pressing Enter / Search.",
            properties = mapOf(
                "text" to prop("STRING", "Text to enter into the input field."),
                "submit" to prop("BOOLEAN", "Set true to press Enter / IME Search after typing (leave false for autocomplete dropdowns).")
            ),
            required = listOf("text")
        ),
        declaration(
            name = TOOL_PRESS_ENTER,
            description = "Press Enter / Search / Done via IME action or by tapping the soft keyboard's action key."
        ),
        declaration(
            name = TOOL_SCROLL_SCREEN,
            description = "Scroll a vertical feed or perform a single directional swipe. Use 'forward'/'down' to scroll further down the list, 'backward'/'up' to scroll back up toward the top, or 'left'/'right' to switch tabs/pages. When the user specifically says 'swipe up' or 'swipe down', prefer swipe_screen.",
            properties = mapOf(
                "direction" to prop("STRING", "One of: 'forward', 'backward', 'up', 'down', 'left', 'right'.")
            ),
            required = listOf("direction")
        ),
        declaration(
            name = TOOL_CONTINUOUS_SCROLL,
            description = "Start or stop automatic repeated scrolling/page-flipping asynchronously while staying open to voice. Use mode='pages' (direction='left' on Samsung App Drawer/launcher) for 'show me all pages one by one' so it flips through every page automatically and stops at the end; use mode='until_stop' (direction='up' to move down a feed) for 'scroll until I tell you to stop'; use action='stop' to halt immediately.",
            properties = mapOf(
                "action" to prop("STRING", "One of: 'start', 'stop' (default 'start')."),
                "direction" to prop("STRING", "Swipe direction: 'left' (next page), 'right' (prev page), 'up' (scroll feed down), or 'down' (scroll feed up)."),
                "mode" to prop("STRING", "'pages' (flip all pages and auto-stop on repeat/end) or 'until_stop' (keep scrolling until stopped or feed ends)."),
                "interval_ms" to prop("INTEGER", "Delay in ms between scrolls (500..4000, default ~1150).")
            ),
            required = listOf("action")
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
        ),
        declaration(
            name = TOOL_PLAY_PET_ANIMATION,
            description = "Play a brief expressive Weeptchi animation when it fits the conversation. Use dance for explicit dance requests, thanks, or clear happiness; search when beginning a search task; fly for goodbye or when the user asks Weeptchi to go idle. Do not call repeatedly.",
            properties = mapOf(
                "animation" to prop("STRING", "One of: dance, search, fly.")
            ),
            required = listOf("animation")
        ),
        declaration(
            name = TOOL_END_LIVE_CONVERSATION,
            description = "Close the Gemini Live voice session cleanly and return the pet to idle mode. Call whenever the user says 'bye', 'bye bye', 'goodbye', 'see you later', or ends the chat."
        ),
        declaration(
            name = TOOL_VERIFY_APPROVAL_PIN,
            description = "Verify the user's spoken Approval PIN to authorize a pending sensitive action without manually tapping Approve. NEVER guess or autofill a PIN—only pass the PIN spoken aloud by the user.",
            properties = mapOf(
                "pin" to prop("STRING", "PIN spoken by the user (digits or number words).")
            ),
            required = listOf("pin")
        ),
        declaration(
            name = TOOL_READ_NOTIFICATIONS,
            description = "Read the user's active notifications via Notification Access (app name, title, text, time). Requires Notification Access to be enabled.",
            properties = mapOf(
                "filter" to prop("STRING", "Optional app name, package, or keyword filter (e.g., 'WhatsApp', 'Gmail')."),
                "limit" to prop("INTEGER", "Max notifications to return (1..30, default 15)."),
                "include_ongoing" to prop("BOOLEAN", "Include ongoing/persistent notifications like media players (default false).")
            )
        ),
        declaration(
            name = TOOL_DISMISS_NOTIFICATION,
            description = "Dismiss a clearable active notification by app name, title keyword, or notification key.",
            properties = mapOf(
                "target" to prop("STRING", "Notification key, app name, or title keyword to dismiss.")
            ),
            required = listOf("target")
        ),
        declaration(
            name = TOOL_CLIPBOARD_ACTION,
            description = "Perform copy, paste, cut, read, or clear clipboard operations across apps.",
            properties = mapOf(
                "action" to prop("STRING", "One of: 'copy', 'paste', 'cut', 'read', 'clear'."),
                "text" to prop("STRING", "Optional text to copy (for 'copy') or put on clipboard before pasting (for 'paste')."),
                "index" to prop("INTEGER", "Optional compact element index to copy from or paste/cut into.")
            ),
            required = listOf("action")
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
