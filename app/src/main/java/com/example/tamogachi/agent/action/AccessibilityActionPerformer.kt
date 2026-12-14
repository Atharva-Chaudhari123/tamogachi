package com.example.tamogachi.agent.action

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo
import com.example.tamogachi.agent.model.ActionResult
import com.example.tamogachi.agent.perception.AccessibilityScreenPerceiver
import com.example.tamogachi.agent.perception.ScreenTreeBuilder
import com.example.tamogachi.agent.util.PetLogger
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.time.Duration.Companion.milliseconds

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

    override suspend fun typeText(text: String): ActionResult {
        val actionName = "TYPE_TEXT"
        val service = serviceProvider()
            ?: return fail(actionName, "Accessibility service is not connected.")

        val focusedNode = findFocusedEditableNode(service)
            ?: return fail(
                actionName,
                "No focused input field found. Tap an editable field first, then retry."
            )

        val isPassword = ScreenTreeBuilder.isPasswordField(
            isPasswordFlag = focusedNode.isPassword,
            inputType = focusedNode.inputType
        )

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }

        val ok = runCatching {
            focusedNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }.getOrElse { e ->
            PetLogger.e("ACTION_SET_TEXT failed with exception", e)
            return fail(actionName, "Error typing into focused field: ${e.message}")
        }

        val targetDesc = focusedNode.viewIdResourceName?.substringAfterLast('/')
            ?: focusedNode.className?.toString()?.substringAfterLast('.')
            ?: "focused field"
        val textPreview = if (isPassword) "[REDACTED]" else "\"${text.take(40)}\""

        return if (ok) {
            succeed(actionName, "Set text $textPreview (${text.length} chars) on $targetDesc.")
        } else {
            fail(
                actionName,
                "Focused node ($targetDesc) rejected ACTION_SET_TEXT (isEditable=${focusedNode.isEditable})."
            )
        }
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

        // Prefer nodes that explicitly advertise the requested scroll action,
        // breaking ties by largest visible area so main content beats small carousels.
        val sorted = candidates.sortedWith(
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
            "Found ${candidates.size} scrollable node(s), but none accepted $actionName (may already be at the end)."
        )
    }

    override suspend fun openApp(packageName: String): ActionResult {
        val trimmed = packageName.trim()
        val actionName = "OPEN_APP($trimmed)"
        if (trimmed.isEmpty()) {
            return fail(actionName, "Package name cannot be blank.")
        }

        val pm = appContext.packageManager
        val launchIntent = pm.getLaunchIntentForPackage(trimmed)
        if (launchIntent == null) {
            val installed = isPackageInstalled(pm, trimmed)
            val reason = if (installed) {
                "Package '$trimmed' is installed, but has no MAIN/LAUNCHER activity."
            } else {
                "Package '$trimmed' was not found or has no launcher activity visible to PetAgent."
            }
            return fail(actionName, reason)
        }

        launchIntent.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
        )

        val starter: Context = serviceProvider() ?: appContext
        return try {
            starter.startActivity(launchIntent)
            succeed(actionName, "Launched '$trimmed'.")
        } catch (e: ActivityNotFoundException) {
            fail(actionName, "No activity found to handle launch intent for '$trimmed': ${e.message}")
        } catch (se: SecurityException) {
            fail(actionName, "Security policy blocked launching '$trimmed': ${se.message}")
        } catch (e: Exception) {
            fail(actionName, "Failed to launch '$trimmed': ${e.message}")
        }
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
            ?: serviceFocus
            ?: rootFocus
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
