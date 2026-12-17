package com.example.tamogachi.agent.action

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Path
import android.graphics.Rect
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.example.tamogachi.agent.model.ActionResult
import com.example.tamogachi.agent.perception.AccessibilityScreenPerceiver
import com.example.tamogachi.agent.perception.ElementTextMatcher
import com.example.tamogachi.agent.perception.ScreenTreeBuilder
import com.example.tamogachi.agent.util.PetLogger
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds

data class SwipeSpec(
    val startX: Float,
    val startY: Float,
    val endX: Float,
    val endY: Float,
    val durationMs: Long
)

/**
 * Pure Kotlin gesture coordinate helpers for normalized percentage and directional swipes.
 */
object ScreenGestureGeometry {

    fun percentToPx(percent: Float, totalPx: Int): Float =
        (percent.coerceIn(0f, 100f) / 100f) * totalPx.coerceAtLeast(1).toFloat()

    fun swipeSpecForDirection(
        direction: String,
        widthPx: Int,
        heightPx: Int,
        durationMs: Long = 320L
    ): SwipeSpec? {
        val w = widthPx.coerceAtLeast(320).toFloat()
        val h = heightPx.coerceAtLeast(480).toFloat()
        val clampedDuration = durationMs.coerceIn(120L, 2000L)
        return when (direction.trim().lowercase()) {
            "up", "app_drawer", "open_app_drawer" -> SwipeSpec(
                startX = w * 0.50f,
                startY = h * 0.76f,
                endX = w * 0.50f,
                endY = h * 0.24f,
                durationMs = clampedDuration
            )
            "down" -> SwipeSpec(
                startX = w * 0.50f,
                startY = h * 0.28f,
                endX = w * 0.50f,
                endY = h * 0.78f,
                durationMs = clampedDuration
            )
            "notifications", "quick_settings", "shade" -> SwipeSpec(
                startX = w * 0.50f,
                startY = h * 0.02f,
                endX = w * 0.50f,
                endY = h * 0.58f,
                durationMs = clampedDuration
            )
            "left" -> SwipeSpec(
                startX = w * 0.82f,
                startY = h * 0.50f,
                endX = w * 0.18f,
                endY = h * 0.50f,
                durationMs = clampedDuration
            )
            "right" -> SwipeSpec(
                startX = w * 0.18f,
                startY = h * 0.50f,
                endX = w * 0.82f,
                endY = h * 0.50f,
                durationMs = clampedDuration
            )
            else -> null
        }
    }

    /**
     * Identifies horizontal pagers/carousels (e.g., YouTube's `view_pager` or tab rows) so
     * vertical scroll requests do not accidentally swipe sideways between app tabs.
     */
    fun isLikelyHorizontalContainer(
        className: String?,
        viewId: String?,
        rowCount: Int?,
        columnCount: Int?
    ): Boolean {
        val cls = className.orEmpty().lowercase()
        val id = viewId.orEmpty().lowercase()
        if (cls.contains("viewpager") ||
            cls.contains("horizontalscrollview") ||
            cls.contains("tablayout")
        ) {
            return true
        }
        if (id.contains("view_pager") ||
            id.contains("viewpager") ||
            id.contains("tab_layout") ||
            id.contains("tablayout")
        ) {
            return true
        }
        if (rowCount != null && columnCount != null && rowCount <= 1 && columnCount > 1) {
            return true
        }
        return false
    }
}

/**
 * Pure-Kotlin helper resolving friendly app names (including brand prefixes like
 * "Google Play Store" -> "Play Store" / `com.android.vending` and space-collapsed
 * forms like "playstore") to installed package names.
 */
object AppPackageResolver {

    private val KNOWN_PACKAGE_ALIASES = mapOf(
        "playstore" to "com.android.vending",
        "googleplaystore" to "com.android.vending",
        "googleplay" to "com.android.vending",
        "play store" to "com.android.vending",
        "youtube" to "com.google.android.youtube",
        "settings" to "com.android.settings",
        "chrome" to "com.android.chrome"
    )

    fun resolvePackage(input: String, installedLabelsToPackages: List<Pair<String, String>>): String {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return trimmed
        if (trimmed.contains('.') && !trimmed.contains(' ')) return trimmed

        val qLower = trimmed.lowercase()
        val qStripped = stripBrandPrefix(qLower)
        val qCompact = collapseAlphaNum(qLower)
        val qStrippedCompact = collapseAlphaNum(qStripped)

        // 1. Exact case-insensitive label match
        installedLabelsToPackages.firstOrNull { (label, _) ->
            label.trim().equals(trimmed, ignoreCase = true)
        }?.let { return it.second }

        // 2. Space/symbol-collapsed match (e.g. "playstore" == "Play Store")
        installedLabelsToPackages.firstOrNull { (label, _) ->
            val lc = collapseAlphaNum(label.lowercase())
            lc.isNotEmpty() && (lc == qCompact || lc == qStrippedCompact)
        }?.let { return it.second }

        // 3. Partial label match ("Play Store" contains q or "Google Play Store" contains "Play Store")
        installedLabelsToPackages
            .filter { (label, _) ->
                val lLower = label.trim().lowercase()
                lLower.isNotEmpty() && (
                    lLower.contains(qLower) ||
                        (qStripped.length >= 3 && lLower.contains(qStripped)) ||
                        (lLower.length >= 4 && qLower.contains(lLower))
                    )
            }
            .sortedByDescending { (label, _) ->
                val lLower = label.trim().lowercase()
                when {
                    lLower == qStripped -> 10_000
                    lLower.startsWith(qStripped) -> 5_000 - lLower.length
                    else -> lLower.length
                }
            }
            .firstOrNull()
            ?.let { return it.second }

        // 4. Built-in fallback for common system/store apps
        return KNOWN_PACKAGE_ALIASES[qLower]
            ?: KNOWN_PACKAGE_ALIASES[qCompact]
            ?: trimmed
    }

    private fun stripBrandPrefix(lower: String): String {
        val prefixes = listOf("google ", "samsung ", "microsoft ", "android ")
        for (p in prefixes) {
            if (lower.startsWith(p) && lower.length > p.length + 2) {
                return lower.removePrefix(p).trim()
            }
        }
        return lower
    }

    private fun collapseAlphaNum(text: String): String =
        buildString(text.length) {
            for (ch in text) {
                if (ch.isLetterOrDigit()) append(ch)
            }
        }
}

/**
 * Android AccessibilityService-backed implementation of [ActionPerformer].
 */
class AccessibilityActionPerformer(
    private val appContext: Context,
    private val serviceProvider: () -> AccessibilityService?,
    private val perceiver: AccessibilityScreenPerceiver,
    private val withGestureOverlayPassthrough: suspend (suspend () -> Boolean) -> Boolean = { it() }
) : ActionPerformer {

    private val mainHandler = Handler(Looper.getMainLooper())

    override suspend fun performBack(): ActionResult =
        performGlobal("BACK", AccessibilityService.GLOBAL_ACTION_BACK)

    override suspend fun performHome(): ActionResult =
        performGlobal("HOME", AccessibilityService.GLOBAL_ACTION_HOME)

    override suspend fun performRecents(): ActionResult =
        performGlobal("RECENTS", AccessibilityService.GLOBAL_ACTION_RECENTS)

    private fun performGlobal(name: String, globalAction: Int): ActionResult {
        val service = serviceProvider()
            ?: return fail(name, "Accessibility service is not connected.")

        val ok = runCatching { service.performGlobalAction(globalAction) }
            .getOrElse { e ->
                PetLogger.e("Global action $name threw exception", e)
                return fail(name, "Error executing $name: ${e.message}")
            }

        return if (ok) {
            succeed(name, "Performed global action $name.")
        } else {
            fail(name, "System rejected global action $name.")
        }
    }

    override suspend fun clickElementByIndex(index: Int): ActionResult {
        val actionName = "CLICK_INDEX($index)"
        val service = serviceProvider()
            ?: return fail(actionName, "Accessibility service is not connected.")

        val snapshot = perceiver.latestSnapshot()
            ?: return fail(actionName, "No screen snapshot captured yet. Capture the screen first.")

        val compact = snapshot.compactElements.getOrNull(index)
            ?: return fail(
                actionName,
                "Index $index out of range (valid: 0..${(snapshot.compactElements.size - 1).coerceAtLeast(0)}, total=${snapshot.compactElements.size})."
            )

        val node = perceiver.getNodeForCompactIndex(index)
        var directFailureReason = "no cached node"

        if (node != null) {
            val refreshed = runCatching { node.refresh() }.getOrDefault(false)
            if (refreshed) {
                val clicked = runCatching {
                    node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                }.getOrDefault(false)

                if (clicked) {
                    val labelDesc = compact.label?.let { " \"$it\"" }.orEmpty()
                    return succeed(
                        actionName,
                        "Clicked [$index] ${compact.shortType}$labelDesc via Accessibility ACTION_CLICK."
                    )
                }
                directFailureReason = "ACTION_CLICK returned false"
            } else {
                directFailureReason = "node became stale"
            }
        }

        // Fallback: dispatch a touch tap at the element's center coordinates.
        if (compact.bounds.isEmpty || compact.bounds.centerX < 0 || compact.bounds.centerY < 0) {
            return fail(
                actionName,
                "Direct click failed ($directFailureReason) and element bounds are invalid (${compact.bounds.toCompactString()})."
            )
        }

        val cx = compact.bounds.centerX.toFloat()
        val cy = compact.bounds.centerY.toFloat()
        val tapOk = dispatchStroke(
            service = service,
            path = Path().apply {
                moveTo(cx, cy)
                lineTo(cx + 0.5f, cy + 0.5f)
            },
            durationMs = TAP_DURATION_MS
        )

        return if (tapOk) {
            succeed(
                actionName,
                "Direct click failed ($directFailureReason); fallback coordinate tap at ($cx, $cy) succeeded."
            )
        } else {
            fail(
                actionName,
                "Direct click failed ($directFailureReason) AND fallback coordinate tap at ($cx, $cy) failed."
            )
        }
    }

    override suspend fun tapAt(x: Float, y: Float): ActionResult {
        val actionName = "TAP($x,$y)"
        val service = serviceProvider()
            ?: return fail(actionName, "Accessibility service is not connected.")

        if (!x.isFinite() || !y.isFinite() || x < 0f || y < 0f) {
            return fail(actionName, "Invalid tap coordinates: ($x, $y). Must be >= 0.")
        }

        val path = Path().apply {
            moveTo(x, y)
            lineTo(x + 0.5f, y + 0.5f)
        }
        val ok = dispatchStroke(service, path, TAP_DURATION_MS)
        return if (ok) {
            succeed(actionName, "Tapped at ($x, $y).")
        } else {
            fail(actionName, "Gesture dispatch failed or was cancelled for tap ($x, $y).")
        }
    }

    override suspend fun swipe(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long
    ): ActionResult {
        val actionName = "SWIPE($startX,$startY->$endX,$endY)"
        val service = serviceProvider()
            ?: return fail(actionName, "Accessibility service is not connected.")

        if (!startX.isFinite() || !startY.isFinite() || !endX.isFinite() || !endY.isFinite() ||
            startX < 0f || startY < 0f || endX < 0f || endY < 0f
        ) {
            return fail(actionName, "Invalid swipe coordinates. All coordinates must be finite and >= 0.")
        }

        val clampedDuration = durationMs.coerceIn(50L, 5000L)
        val path = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }

        val ok = dispatchStroke(service, path, clampedDuration)
        return if (ok) {
            succeed(actionName, "Swiped ($startX, $startY) -> ($endX, $endY) in ${clampedDuration}ms.")
        } else {
            fail(actionName, "Swipe gesture failed or was cancelled.")
        }
    }

    override suspend fun typeText(text: String): ActionResult =
        typeTextAndSubmit(text = text, submit = false)

    override suspend fun typeTextAndSubmit(text: String, submit: Boolean): ActionResult {
        val actionName = if (submit) "TYPE_AND_SUBMIT" else "TYPE_TEXT"
        val service = serviceProvider()
            ?: return fail(actionName, "Accessibility service is not connected.")

        var focusedNode = findFocusedEditableNode(service)
        if (focusedNode == null) {
            val fresh = perceiver.captureScreen()
            val editableIdx = fresh.compactElements.firstOrNull { it.isEditable && it.isEnabled }?.index
            if (editableIdx != null) {
                val candidate = perceiver.getNodeForCompactIndex(editableIdx)
                if (candidate != null) {
                    runCatching { candidate.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }
                    runCatching { candidate.performAction(AccessibilityNodeInfo.ACTION_CLICK) }
                    delay(120.milliseconds)
                    focusedNode = findFocusedEditableNode(service) ?: candidate
                }
            }
        }
        if (focusedNode == null) {
            return fail(
                actionName,
                "No focused input field found. Tap an editable field first, then retry."
            )
        }

        val isPassword = ScreenTreeBuilder.isPasswordField(
            isPasswordFlag = focusedNode.isPassword,
            inputType = focusedNode.inputType
        )

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }

        var ok = runCatching {
            focusedNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }.getOrElse { e ->
            PetLogger.e("ACTION_SET_TEXT failed with exception", e)
            false
        }

        // Clipboard paste fallback for non-standard editors when SET_TEXT is declined.
        if (!ok && !isPassword) {
            ok = runCatching {
                val cm = appContext.getSystemService(ClipboardManager::class.java)
                cm?.setPrimaryClip(ClipData.newPlainText("PetAgent", text))
                focusedNode.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            }.getOrDefault(false)
        }

        if (!ok) {
            val targetDesc = focusedNode.viewIdResourceName?.substringAfterLast('/')
                ?: focusedNode.className?.toString()?.substringAfterLast('.')
                ?: "focused field"
            return fail(
                actionName,
                "Focused node ($targetDesc) rejected ACTION_SET_TEXT (isEditable=${focusedNode.isEditable})."
            )
        }

        // Give TextWatchers / autocomplete suggestions time to populate.
        delay(140.milliseconds)

        var submitNote = ""
        if (submit) {
            val submitted = performImeSubmit(service, focusedNode)
            submitNote = if (submitted) " and submitted." else " (IME submit unavailable)."
        }

        val targetDesc = focusedNode.viewIdResourceName?.substringAfterLast('/')
            ?: focusedNode.className?.toString()?.substringAfterLast('.')
            ?: "focused field"
        val textPreview = if (isPassword) "[REDACTED]" else "\"${text.take(40)}\""
        return succeed(actionName, "Set text $textPreview (${text.length} chars) on $targetDesc$submitNote")
    }

    override suspend fun submitOrPressEnter(): ActionResult {
        val actionName = "PRESS_ENTER"
        val service = serviceProvider()
            ?: return fail(actionName, "Accessibility service is not connected.")
        val focused = findFocusedEditableNode(service)
        val ok = performImeSubmit(service, focused)
        return if (ok) {
            succeed(actionName, "Pressed Enter / IME submit action.")
        } else {
            fail(actionName, "No active IME action or keyboard Enter button found.")
        }
    }

    override suspend fun clickByText(query: String): ActionResult {
        val clean = query.trim()
        val actionName = "CLICK_TEXT($clean)"
        if (clean.isEmpty()) {
            return fail(actionName, "Target text query cannot be blank.")
        }
        val fresh = perceiver.captureScreen()
        val match = ElementTextMatcher.findBestMatch(fresh.compactElements, clean)
            ?: return fail(
                actionName,
                "No visible element matching '$clean' found across active windows (${fresh.compactElements.size} elements)."
            )
        return clickElementByIndex(match.index)
    }

    override suspend fun scrollForward(): ActionResult =
        performScroll(
            actionName = "SCROLL_FORWARD",
            accessibilityAction = AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        )

    override suspend fun scrollBackward(): ActionResult =
        performScroll(
            actionName = "SCROLL_BACKWARD",
            accessibilityAction = AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        )

    private fun performScroll(actionName: String, accessibilityAction: Int): ActionResult {
        val service = serviceProvider()
            ?: return fail(actionName, "Accessibility service is not connected.")

        val root = runCatching { service.rootInActiveWindow }.getOrNull()
            ?: return fail(actionName, "No active window available to scroll.")

        val candidates = mutableListOf<Pair<AccessibilityNodeInfo, Long>>()
        collectScrollableNodes(root, depth = 0, out = candidates)

        if (candidates.isEmpty()) {
            return fail(actionName, "No scrollable container found in the active window.")
        }

        // Filter out horizontal pagers (e.g. YouTube Home/Shorts/Subs ViewPager) so vertical
        // scrollForward/scrollBackward never switches tabs sideways.
        val verticalCandidates = candidates.filterNot { (node, _) ->
            val col = runCatching { node.collectionInfo }.getOrNull()
            ScreenGestureGeometry.isLikelyHorizontalContainer(
                className = node.className?.toString(),
                viewId = node.viewIdResourceName,
                rowCount = col?.rowCount,
                columnCount = col?.columnCount
            )
        }
        if (verticalCandidates.isEmpty()) {
            return fail(
                actionName,
                "No vertical scrollable container found (${candidates.size} horizontal container(s) skipped)."
            )
        }

        // Prefer nodes that explicitly advertise the requested scroll action,
        // breaking ties by largest visible area so main feeds beat compact inner widgets.
        val sorted = verticalCandidates.sortedWith(
            compareByDescending<Pair<AccessibilityNodeInfo, Long>> { (node, _) ->
                node.actionList.any { it.id == accessibilityAction }
            }.thenByDescending { (_, area) -> area }
        )

        for ((node, _) in sorted) {
            val ok = runCatching { node.performAction(accessibilityAction) }.getOrDefault(false)
            if (ok) {
                val idOrClass = node.viewIdResourceName?.substringAfterLast('/')
                    ?: node.className?.toString()?.substringAfterLast('.')
                    ?: "Scrollable"
                return succeed(actionName, "Scrolled $idOrClass successfully.")
            }
        }

        return fail(
            actionName,
            "Found ${verticalCandidates.size} vertical scrollable node(s), but none accepted $actionName (may already be at the end)."
        )
    }

    override suspend fun openApp(packageName: String): ActionResult {
        val trimmed = packageName.trim()
        val actionName = "OPEN_APP($trimmed)"
        if (trimmed.isEmpty()) {
            return fail(actionName, "Package or app name cannot be blank.")
        }

        val pm = appContext.packageManager
        val resolvedPackage = resolvePackageOrDisplayName(pm, trimmed)
        val launchIntent = pm.getLaunchIntentForPackage(resolvedPackage)
        if (launchIntent == null) {
            val installed = isPackageInstalled(pm, resolvedPackage)
            val reason = if (installed) {
                "Package '$resolvedPackage' is installed, but has no MAIN/LAUNCHER activity."
            } else {
                "App '$trimmed' was not found or has no launcher activity visible to PetAgent."
            }
            return fail(actionName, reason)
        }

        launchIntent.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
        )

        val starter: Context = serviceProvider() ?: appContext
        return try {
            starter.startActivity(launchIntent)
            succeed(actionName, "Launched '$resolvedPackage'.")
        } catch (e: ActivityNotFoundException) {
            fail(actionName, "No activity found to handle launch intent for '$resolvedPackage': ${e.message}")
        } catch (se: SecurityException) {
            fail(actionName, "Security policy blocked launching '$resolvedPackage': ${se.message}")
        } catch (e: Exception) {
            fail(actionName, "Failed to launch '$resolvedPackage': ${e.message}")
        }
    }

    override suspend fun openSettingsPanel(settingKey: String): ActionResult {
        val key = settingKey.trim().lowercase()
        val actionName = "OPEN_SETTINGS($key)"
        val intentAction = when (key) {
            "wifi", "wi-fi" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Settings.Panel.ACTION_WIFI
            } else {
                Settings.ACTION_WIFI_SETTINGS
            }
            "internet", "mobile_data", "data" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Settings.Panel.ACTION_INTERNET_CONNECTIVITY
            } else {
                Settings.ACTION_WIRELESS_SETTINGS
            }
            "bluetooth", "bt" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "volume", "sound", "audio" -> Settings.ACTION_SOUND_SETTINGS
            "display", "brightness", "screen" -> Settings.ACTION_DISPLAY_SETTINGS
            "battery", "power" -> Intent.ACTION_POWER_USAGE_SUMMARY
            "apps", "applications" -> Settings.ACTION_APPLICATION_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }

        val intent = Intent(intentAction).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val starter: Context = serviceProvider() ?: appContext
        return try {
            starter.startActivity(intent)
            succeed(actionName, "Opened system settings panel for '$key'.")
        } catch (e: Exception) {
            // Fallback to general Settings if a vendor custom ROM lacks a specific panel.
            runCatching {
                starter.startActivity(
                    Intent(Settings.ACTION_SETTINGS).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                )
            }
            fail(actionName, "Direct panel '$key' unavailable (${e.message}); opened general Settings instead.")
        }
    }

    override suspend fun screenDimensions(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val wm = appContext.getSystemService(WindowManager::class.java)
            val bounds = runCatching { wm?.currentWindowMetrics?.bounds }.getOrNull()
            if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                return bounds.width() to bounds.height()
            }
        }
        val metrics = appContext.resources.displayMetrics
        return metrics.widthPixels.coerceAtLeast(320) to metrics.heightPixels.coerceAtLeast(480)
    }

    override suspend fun tapPercent(xPercent: Float, yPercent: Float): ActionResult {
        if (!xPercent.isFinite() || !yPercent.isFinite()) {
            return fail("TAP_PERCENT", "Invalid percentage coordinates.")
        }
        val (w, h) = screenDimensions()
        val x = ScreenGestureGeometry.percentToPx(xPercent, w)
        val y = ScreenGestureGeometry.percentToPx(yPercent, h)
        return tapAt(x, y)
    }

    override suspend fun swipeDirection(direction: String, durationMs: Long): ActionResult {
        val (w, h) = screenDimensions()
        val spec = ScreenGestureGeometry.swipeSpecForDirection(direction, w, h, durationMs)
            ?: return fail(
                "SWIPE($direction)",
                "Unsupported swipe direction '$direction'. Use up, down, left, right, app_drawer, or notifications."
            )
        return swipe(spec.startX, spec.startY, spec.endX, spec.endY, spec.durationMs)
    }

    override suspend fun swipePercent(
        startXPercent: Float,
        startYPercent: Float,
        endXPercent: Float,
        endYPercent: Float,
        durationMs: Long
    ): ActionResult {
        if (!startXPercent.isFinite() || !startYPercent.isFinite() ||
            !endXPercent.isFinite() || !endYPercent.isFinite()
        ) {
            return fail("SWIPE_PERCENT", "Invalid percentage swipe coordinates.")
        }
        val (w, h) = screenDimensions()
        return swipe(
            startX = ScreenGestureGeometry.percentToPx(startXPercent, w),
            startY = ScreenGestureGeometry.percentToPx(startYPercent, h),
            endX = ScreenGestureGeometry.percentToPx(endXPercent, w),
            endY = ScreenGestureGeometry.percentToPx(endYPercent, h),
            durationMs = durationMs
        )
    }

    override suspend fun adjustVolume(
        direction: String,
        percent: Int?,
        stream: String,
        steps: Int
    ): ActionResult {
        val actionName = "ADJUST_VOLUME($direction)"
        val am = appContext.getSystemService(AudioManager::class.java)
            ?: return fail(actionName, "AudioManager service unavailable.")

        val dirNorm = direction.trim().lowercase()
        val streamNorm = stream.trim().lowercase()
        val targets: List<Pair<Int, String>> = when (streamNorm) {
            "media", "music" -> listOf(AudioManager.STREAM_MUSIC to "media")
            "call", "voice", "pet" -> listOf(AudioManager.STREAM_VOICE_CALL to "voice")
            "ring", "ringer" -> listOf(AudioManager.STREAM_RING to "ring")
            "alarm" -> listOf(AudioManager.STREAM_ALARM to "alarm")
            "notification", "notif" -> listOf(AudioManager.STREAM_NOTIFICATION to "notification")
            "all" -> listOf(AudioManager.STREAM_MUSIC to "media", AudioManager.STREAM_VOICE_CALL to "voice")
            else -> {
                if (am.mode == AudioManager.MODE_IN_COMMUNICATION && !am.isMusicActive) {
                    listOf(AudioManager.STREAM_VOICE_CALL to "voice", AudioManager.STREAM_MUSIC to "media")
                } else {
                    listOf(AudioManager.STREAM_MUSIC to "media")
                }
            }
        }

        val stepCount = steps.coerceIn(1, 10)
        val summaries = mutableListOf<String>()
        var anyChanged = false

        try {
            targets.forEachIndexed { idx, (streamId, label) ->
                val minVol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    runCatching { am.getStreamMinVolume(streamId) }.getOrDefault(0)
                } else {
                    0
                }
                val maxVol = am.getStreamMaxVolume(streamId).coerceAtLeast(minVol + 1)
                val currentVol = am.getStreamVolume(streamId)
                val span = (maxVol - minVol).coerceAtLeast(1)

                val targetVol = when (dirNorm) {
                    "set" -> {
                        val p = (percent ?: 50).coerceIn(0, 100)
                        minVol + ((span * p) / 100f).roundToInt()
                    }
                    "up", "increase", "raise", "louder", "higher" -> {
                        val delta = if (percent != null) {
                            ((span * percent.coerceIn(1, 100)) / 100f).roundToInt().coerceAtLeast(1)
                        } else {
                            stepCount
                        }
                        (currentVol + delta).coerceAtMost(maxVol)
                    }
                    "down", "decrease", "lower", "reduce", "quieter" -> {
                        val delta = if (percent != null) {
                            ((span * percent.coerceIn(1, 100)) / 100f).roundToInt().coerceAtLeast(1)
                        } else {
                            stepCount
                        }
                        (currentVol - delta).coerceAtLeast(minVol)
                    }
                    "mute", "silent" -> minVol
                    "unmute" -> maxOf(currentVol, minVol + (span * 0.4f).roundToInt())
                    else -> return fail(
                        actionName,
                        "Unknown volume direction '$direction'. Use up, down, set, mute, or unmute."
                    )
                }

                val flag = if (idx == 0) AudioManager.FLAG_SHOW_UI else 0
                am.setStreamVolume(streamId, targetVol, flag)
                val beforePct = (((currentVol - minVol).toFloat() / span) * 100f).roundToInt()
                val afterPct = (((targetVol - minVol).toFloat() / span) * 100f).roundToInt()
                summaries.add("$label $beforePct%->$afterPct%")
                anyChanged = true
            }
        } catch (se: SecurityException) {
            return fail(
                actionName,
                "System blocked changing '$streamNorm' volume (Do Not Disturb restriction): ${se.message}"
            )
        } catch (e: Exception) {
            return fail(actionName, "Volume adjustment failed: ${e.message}")
        }

        return if (anyChanged) {
            succeed(actionName, "Volume adjusted (${summaries.joinToString(", ")}).")
        } else {
            fail(actionName, "No volume stream adjusted.")
        }
    }

    override suspend fun clipboardAction(
        action: String,
        text: String?,
        index: Int?
    ): ActionResult {
        val op = action.trim().lowercase()
        val actionName = "CLIPBOARD_${op.uppercase()}"
        val cm = appContext.getSystemService(ClipboardManager::class.java)
            ?: return fail(actionName, "System ClipboardManager unavailable.")

        return when (op) {
            "read" -> {
                if (!cm.hasPrimaryClip()) {
                    return succeed(actionName, "Clipboard is empty.")
                }
                val desc = cm.primaryClipDescription
                val isSensitive = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    desc?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true
                } else {
                    false
                }
                if (isSensitive) {
                    return fail(actionName, "Clipboard contains sensitive content (password/OTP) and is redacted for safety.")
                }
                val clip = runCatching { cm.primaryClip }.getOrNull()
                val clipText = if (clip != null && clip.itemCount > 0) {
                    runCatching { clip.getItemAt(0)?.coerceToText(appContext)?.toString() }.getOrNull()
                } else {
                    null
                }
                when {
                    clipText != null -> succeed(actionName, clipText)
                    else -> fail(
                        actionName,
                        "Android restricted reading background clipboard from another app. You can still use clipboard_action('paste') directly into an active text field, or open PetAgent to inspect it."
                    )
                }
            }

            "copy" -> {
                val explicit = text?.takeIf { it.isNotEmpty() }
                if (explicit != null) {
                    return runCatching {
                        cm.setPrimaryClip(ClipData.newPlainText("PetAgent", explicit))
                        succeed(actionName, "Copied ${explicit.length} char(s) to clipboard.")
                    }.getOrElse { e ->
                        fail(actionName, "Failed to write clipboard: ${e.message}")
                    }
                }

                val service = serviceProvider()
                    ?: return fail(actionName, "Accessibility service is not connected.")
                val targetNode = resolveClipboardNode(service, index, writableOnly = false)
                    ?: return fail(actionName, "No focused or indexed element found to copy from.")

                val isPassword = ScreenTreeBuilder.isPasswordField(targetNode.isPassword, targetNode.inputType)
                if (isPassword) {
                    return fail(actionName, "Refused to copy from a password field.")
                }

                val directCopy = runCatching {
                    targetNode.performAction(AccessibilityNodeInfo.ACTION_COPY)
                }.getOrDefault(false)
                val nodeText = targetNode.text?.toString()?.takeIf { it.isNotEmpty() }
                    ?: targetNode.contentDescription?.toString()?.takeIf { it.isNotEmpty() }

                if (directCopy) {
                    return succeed(actionName, "Copied text via system ACTION_COPY.")
                }
                if (nodeText != null) {
                    return runCatching {
                        cm.setPrimaryClip(ClipData.newPlainText("PetAgent", nodeText))
                        succeed(actionName, "Copied \"${nodeText.take(60)}\" (${nodeText.length} chars) to clipboard.")
                    }.getOrElse { e ->
                        fail(actionName, "Failed to set clipboard from element text: ${e.message}")
                    }
                }
                fail(actionName, "Target element has no selected text or copyable text.")
            }

            "paste" -> {
                val service = serviceProvider()
                    ?: return fail(actionName, "Accessibility service is not connected.")
                val targetNode = resolveClipboardNode(service, index, writableOnly = true)
                    ?: return fail(actionName, "No focused editable field found to paste into.")

                val isPassword = ScreenTreeBuilder.isPasswordField(targetNode.isPassword, targetNode.inputType)
                if (!text.isNullOrEmpty() && !isPassword) {
                    runCatching { cm.setPrimaryClip(ClipData.newPlainText("PetAgent", text)) }
                }

                var pasted = runCatching {
                    targetNode.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                }.getOrDefault(false)

                if (!pasted && !isPassword) {
                    val fallbackText = text?.takeIf { it.isNotEmpty() } ?: runCatching {
                        val clip = cm.primaryClip
                        if (clip != null && clip.itemCount > 0) {
                            clip.getItemAt(0)?.coerceToText(appContext)?.toString()
                        } else null
                    }.getOrNull()
                    if (!fallbackText.isNullOrEmpty()) {
                        val args = Bundle().apply {
                            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, fallbackText)
                        }
                        pasted = runCatching {
                            targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                        }.getOrDefault(false)
                    }
                }

                if (pasted) {
                    succeed(actionName, "Pasted clipboard content into input field.")
                } else {
                    fail(actionName, "Input field rejected ACTION_PASTE and clipboard fallback is unavailable.")
                }
            }

            "cut" -> {
                val service = serviceProvider()
                    ?: return fail(actionName, "Accessibility service is not connected.")
                val targetNode = resolveClipboardNode(service, index, writableOnly = true)
                    ?: return fail(actionName, "No focused editable field found to cut from.")
                if (ScreenTreeBuilder.isPasswordField(targetNode.isPassword, targetNode.inputType)) {
                    return fail(actionName, "Refused to cut from a password field.")
                }
                val directCut = runCatching {
                    targetNode.performAction(AccessibilityNodeInfo.ACTION_CUT)
                }.getOrDefault(false)
                if (directCut) {
                    return succeed(actionName, "Cut selected text to clipboard.")
                }
                val existing = targetNode.text?.toString()?.takeIf { it.isNotEmpty() }
                if (existing != null) {
                    runCatching { cm.setPrimaryClip(ClipData.newPlainText("PetAgent", existing)) }
                    val clearArgs = Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
                    }
                    val cleared = runCatching {
                        targetNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, clearArgs)
                    }.getOrDefault(false)
                    if (cleared) {
                        return succeed(actionName, "Cut ${existing.length} char(s) to clipboard.")
                    }
                }
                fail(actionName, "Could not cut text from the target field.")
            }

            "clear" -> runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    cm.clearPrimaryClip()
                } else {
                    cm.setPrimaryClip(ClipData.newPlainText("", ""))
                }
                succeed(actionName, "Cleared clipboard.")
            }.getOrElse { e ->
                fail(actionName, "Failed to clear clipboard: ${e.message}")
            }

            else -> fail(actionName, "Unknown clipboard action '$action'. Use read, copy, paste, cut, or clear.")
        }
    }

    private fun resolveClipboardNode(
        service: AccessibilityService,
        index: Int?,
        writableOnly: Boolean
    ): AccessibilityNodeInfo? {
        if (index != null) {
            val node = perceiver.getNodeForCompactIndex(index)
            if (node != null && runCatching { node.refresh() }.getOrDefault(false)) {
                if (writableOnly) {
                    runCatching { node.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }
                }
                return node
            }
        }
        val focused = findFocusedEditableNode(service)
        if (focused != null && (!writableOnly || focused.isEditable)) {
            return focused
        }
        if (writableOnly) {
            val snap = perceiver.captureScreen()
            val editIdx = snap.compactElements.firstOrNull { it.isEditable && it.isEnabled }?.index
            if (editIdx != null) {
                val editNode = perceiver.getNodeForCompactIndex(editIdx)
                if (editNode != null) {
                    runCatching { editNode.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }
                    return editNode
                }
            }
        }
        return focused
    }

    private fun resolvePackageOrDisplayName(pm: PackageManager, input: String): String {
        if (input.contains('.') && !input.contains(' ')) return input
        val queryIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val candidates = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(queryIntent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(queryIntent, 0)
        }
        val labelsToPackages = candidates.mapNotNull { info ->
            val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
            val label = info.loadLabel(pm).toString()
            label to pkg
        }
        return AppPackageResolver.resolvePackage(input, labelsToPackages)
    }

    private fun isPackageInstalled(pm: PackageManager, packageName: String): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, 0)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun findFocusedEditableNode(service: AccessibilityService): AccessibilityNodeInfo? {
        val serviceFocus = runCatching { service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }
            .getOrNull()
        if (serviceFocus != null && serviceFocus.isEditable) {
            return serviceFocus
        }

        val root = runCatching { service.rootInActiveWindow }.getOrNull() ?: return serviceFocus
        val rootFocus = runCatching { root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
        if (rootFocus != null && rootFocus.isEditable) {
            return rootFocus
        }

        return findNodeRecursive(root, depth = 0) { it.isFocused && it.isEditable }
            ?: findNodeRecursive(root, depth = 0) { it.isFocused }
            ?: serviceFocus
            ?: rootFocus
    }

    private suspend fun performImeSubmit(
        service: AccessibilityService,
        focusedNode: AccessibilityNodeInfo?
    ): Boolean {
        if (focusedNode != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val actionOk = runCatching {
                focusedNode.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            }.getOrDefault(false)
            if (actionOk) return true
        }

        // Fallback: inspect open TYPE_INPUT_METHOD keyboard window and tap Enter / Search / Go / Done key.
        val imeRoot = runCatching {
            service.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.root
        }.getOrNull() ?: return false

        val keywords = listOf("search", "enter", "return", "done", "go", "send", "submit", "next")
        val keyNodes = mutableListOf<AccessibilityNodeInfo>()
        collectAllNodes(imeRoot, 0, keyNodes)

        val namedKey = keyNodes.firstOrNull { node ->
            if (!node.isVisibleToUser) return@firstOrNull false
            val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
            val txt = node.text?.toString()?.lowercase().orEmpty()
            keywords.any { kw -> desc == kw || txt == kw || desc.contains(kw) }
        }
        val targetNode = namedKey ?: keyNodes
            .filter { it.isVisibleToUser && it.isClickable }
            .maxByOrNull { node ->
                val r = Rect()
                node.getBoundsInScreen(r)
                r.centerX().toLong() + r.centerY().toLong()
            }
            ?: return false

        val r = Rect()
        targetNode.getBoundsInScreen(r)
        if (r.isEmpty) return false
        return dispatchStroke(
            service = service,
            path = Path().apply {
                moveTo(r.exactCenterX(), r.exactCenterY())
                lineTo(r.exactCenterX() + 0.5f, r.exactCenterY() + 0.5f)
            },
            durationMs = TAP_DURATION_MS
        )
    }

    private fun collectAllNodes(
        node: AccessibilityNodeInfo,
        depth: Int,
        out: MutableList<AccessibilityNodeInfo>
    ) {
        if (depth > MAX_SEARCH_DEPTH || out.size >= 250) return
        out.add(node)
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectAllNodes(child, depth + 1, out)
        }
    }

    private fun findNodeRecursive(
        node: AccessibilityNodeInfo,
        depth: Int,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        if (depth > MAX_SEARCH_DEPTH) return null
        if (predicate(node)) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val match = findNodeRecursive(child, depth + 1, predicate)
            if (match != null) return match
        }
        return null
    }

    private fun collectScrollableNodes(
        node: AccessibilityNodeInfo,
        depth: Int,
        out: MutableList<Pair<AccessibilityNodeInfo, Long>>
    ) {
        if (depth > MAX_SEARCH_DEPTH || out.size >= 100) return
        val supportsScroll = node.isScrollable || node.actionList.any {
            it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ||
                it.id == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        }
        if (supportsScroll && node.isVisibleToUser) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val area = rect.width().coerceAtLeast(0).toLong() * rect.height().coerceAtLeast(0).toLong()
            if (area > 0L) {
                out.add(node to area)
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            collectScrollableNodes(child, depth + 1, out)
        }
    }

    private suspend fun dispatchStroke(
        service: AccessibilityService,
        path: Path,
        durationMs: Long
    ): Boolean {
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        val result = withGestureOverlayPassthrough {
            withTimeoutOrNull((durationMs + GESTURE_TIMEOUT_BUFFER_MS).milliseconds) {
                suspendCancellableCoroutine { cont ->
                    val callback = object : AccessibilityService.GestureResultCallback() {
                        override fun onCompleted(gestureDescription: GestureDescription?) {
                            if (cont.isActive) cont.resume(true)
                        }

                        override fun onCancelled(gestureDescription: GestureDescription?) {
                            if (cont.isActive) cont.resume(false)
                        }
                    }
                    val dispatched = runCatching {
                        service.dispatchGesture(gesture, callback, mainHandler)
                    }.getOrDefault(false)

                    if (!dispatched && cont.isActive) {
                        cont.resume(false)
                    }
                }
            } ?: false
        }
        return result
    }

    private fun succeed(actionName: String, message: String): ActionResult {
        PetLogger.d("ACTION SUCCESS [$actionName]: $message")
        return ActionResult(success = true, actionName = actionName, message = message)
    }

    private fun fail(actionName: String, message: String): ActionResult {
        PetLogger.w("ACTION FAILED [$actionName]: $message")
        return ActionResult(success = false, actionName = actionName, message = message)
    }

    private companion object {
        const val TAP_DURATION_MS = 50L
        const val GESTURE_TIMEOUT_BUFFER_MS = 3000L
        const val MAX_SEARCH_DEPTH = 64
    }
}
