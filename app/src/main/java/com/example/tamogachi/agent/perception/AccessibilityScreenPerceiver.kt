package com.example.tamogachi.agent.perception

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.util.Base64
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.example.tamogachi.agent.model.ElementBounds
import com.example.tamogachi.agent.model.PerceptionStatus
import com.example.tamogachi.agent.model.ScreenSnapshot
import com.example.tamogachi.agent.util.PetLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds

/**
 * Android AccessibilityService-backed implementation of [ScreenPerceiver].
 *
 * Inspects BOTH `service.rootInActiveWindow` AND floating application/system popup windows
 * (`service.windows`) so autocomplete dropdowns, spinners, dialogs, and date pickers are captured
 * with clickable indices, while excluding our own floating bubble overlay window.
 */
class AccessibilityScreenPerceiver(
    private val serviceProvider: () -> AccessibilityService?,
    private val ownPackageName: String = "com.example.tamogachi",
    private val withHiddenOverlayForScreenshot: suspend (suspend () -> AccessibilityService.ScreenshotResult?) -> AccessibilityService.ScreenshotResult? = { it() }
) : ScreenPerceiver {

    private val snapshotCounter = AtomicLong(0L)

    @Volatile
    private var lastSnapshot: ScreenSnapshot? = null

    @Volatile
    private var lastCompactNodeMap: Map<Int, AccessibilityNodeInfo> = emptyMap()

    override fun latestSnapshot(): ScreenSnapshot? = lastSnapshot

    /**
     * Looks up the live [AccessibilityNodeInfo] corresponding to [compactIndex]
     * from the most recent [captureScreen] call.
     */
    fun getNodeForCompactIndex(compactIndex: Int): AccessibilityNodeInfo? =
        lastCompactNodeMap[compactIndex]

    override fun captureScreen(): ScreenSnapshot {
        val snapshotId = snapshotCounter.incrementAndGet()
        val now = System.currentTimeMillis()
        val service = serviceProvider()

        if (service == null) {
            val snapshot = ScreenSnapshot(
                snapshotId = snapshotId,
                timestampMs = now,
                status = PerceptionStatus.SERVICE_NOT_CONNECTED,
                packageName = null,
                windowTitle = null,
                note = "Accessibility service is not enabled or not yet connected."
            )
            lastSnapshot = snapshot
            lastCompactNodeMap = emptyMap()
            return snapshot
        }

        val root: AccessibilityNodeInfo?
        val windowTitle: String?
        try {
            root = service.rootInActiveWindow
            windowTitle = resolveActiveWindowTitle(service, root)
        } catch (se: SecurityException) {
            PetLogger.w("Access blocked while reading active window", se)
            val snapshot = ScreenSnapshot(
                snapshotId = snapshotId,
                timestampMs = now,
                status = PerceptionStatus.ACCESS_BLOCKED,
                packageName = null,
                windowTitle = null,
                note = "Window access blocked by system or app security policy: ${se.message}"
            )
            lastSnapshot = snapshot
            lastCompactNodeMap = emptyMap()
            return snapshot
        } catch (e: Exception) {
            PetLogger.e("Unexpected error reading rootInActiveWindow", e)
            val snapshot = ScreenSnapshot(
                snapshotId = snapshotId,
                timestampMs = now,
                status = PerceptionStatus.ACCESS_BLOCKED,
                packageName = null,
                windowTitle = null,
                note = "Failed to inspect active window: ${e.message}"
            )
            lastSnapshot = snapshot
            lastCompactNodeMap = emptyMap()
            return snapshot
        }

        if (root == null) {
            val snapshot = ScreenSnapshot(
                snapshotId = snapshotId,
                timestampMs = now,
                status = PerceptionStatus.NO_ACTIVE_WINDOW,
                packageName = null,
                windowTitle = null,
                note = "No active window available (e.g. screen transition, lock screen, or FLAG_SECURE window)."
            )
            lastSnapshot = snapshot
            lastCompactNodeMap = emptyMap()
            PetLogger.d("Capture #$snapshotId -> NO_ACTIVE_WINDOW")
            return snapshot
        }

        val packageName = root.packageName?.toString()
        val rawNodes = mutableListOf<RawNode<AccessibilityNodeInfo>>()
        val extraRoots = collectAdditionalWindowRoots(service, root)

        try {
            traverseNode(
                node = root,
                depth = 0,
                out = rawNodes
            )
            for (popupRoot in extraRoots) {
                traverseNode(
                    node = popupRoot,
                    depth = 1,
                    out = rawNodes
                )
            }
        } catch (e: Exception) {
            PetLogger.e("Error traversing accessibility tree", e)
            val snapshot = ScreenSnapshot(
                snapshotId = snapshotId,
                timestampMs = now,
                status = PerceptionStatus.ACCESS_BLOCKED,
                packageName = packageName,
                windowTitle = windowTitle,
                note = "Tree traversal interrupted: ${e.message}"
            )
            lastSnapshot = snapshot
            lastCompactNodeMap = emptyMap()
            return snapshot
        }

        val built = ScreenTreeBuilder.build(
            snapshotId = snapshotId,
            timestampMs = now,
            packageName = packageName,
            windowTitle = windowTitle,
            rawNodes = rawNodes
        )

        lastSnapshot = built.snapshot
        lastCompactNodeMap = built.compactHandles

        // Log both detailed and compact dumps in chunks so Logcat never truncates them.
        PetLogger.dChunked("PERCEPTION_DETAILED#$snapshotId", built.snapshot.toDetailedString())
        PetLogger.dChunked("PERCEPTION_COMPACT#$snapshotId", built.snapshot.toCompactString())

        return built.snapshot
    }

    private fun traverseNode(
        node: AccessibilityNodeInfo,
        depth: Int,
        out: MutableList<RawNode<AccessibilityNodeInfo>>
    ) {
        if (depth > MAX_TREE_DEPTH || out.size >= MAX_TRAVERSED_NODES) return

        val rect = Rect()
        node.getBoundsInScreen(rect)

        val isPassword = ScreenTreeBuilder.isPasswordField(
            isPasswordFlag = node.isPassword,
            inputType = node.inputType
        )

        // Never call node.text on password fields so password characters aren't even copied into Strings.
        val safeRawText = if (isPassword) null else node.text?.toString()
        val safeHint = if (!isPassword) node.hintText?.toString() else null

        out.add(
            RawNode(
                depth = depth,
                className = node.className?.toString() ?: "android.view.View",
                viewId = node.viewIdResourceName,
                rawText = safeRawText,
                contentDescription = node.contentDescription?.toString(),
                hintText = safeHint,
                bounds = ElementBounds(
                    left = rect.left,
                    top = rect.top,
                    right = rect.right,
                    bottom = rect.bottom
                ),
                isClickable = node.isClickable,
                isLongClickable = node.isLongClickable,
                isEditable = node.isEditable,
                isScrollable = node.isScrollable,
                isFocused = node.isFocused,
                isCheckable = node.isCheckable,
                isChecked = readIsChecked(node),
                isEnabled = node.isEnabled,
                isVisibleToUser = node.isVisibleToUser,
                isPassword = isPassword,
                inputType = node.inputType,
                handle = node
            )
        )

        val childCount = node.childCount
        for (i in 0 until childCount) {
            if (out.size >= MAX_TRAVERSED_NODES) break
            val child = node.getChild(i) ?: continue
            traverseNode(child, depth + 1, out)
        }
    }

    /**
     * Collects additional visible app/dialog/dropdown windows from `service.windows`
     * (ordered topmost layer first) so popup lists and autocomplete stops are visible.
     */
    private fun collectAdditionalWindowRoots(
        service: AccessibilityService,
        activeRoot: AccessibilityNodeInfo
    ): List<AccessibilityNodeInfo> {
        val windows = runCatching { service.windows }.getOrNull() ?: return emptyList()
        val activeWindowId = activeRoot.windowId
        val activePkg = activeRoot.packageName?.toString()
        val candidates = windows
            .filter { win ->
                win.id != activeWindowId &&
                    (win.type == AccessibilityWindowInfo.TYPE_APPLICATION ||
                        win.type == AccessibilityWindowInfo.TYPE_SYSTEM)
            }
            .sortedByDescending { it.layer }

        val roots = mutableListOf<AccessibilityNodeInfo>()
        for (win in candidates) {
            val winRoot = runCatching { win.root }.getOrNull() ?: continue
            val winPkg = winRoot.packageName?.toString()
            // Skip PetAgent's own overlay bubble window when inspecting third-party apps.
            if (winPkg == ownPackageName && activePkg != ownPackageName) continue
            roots.add(winRoot)
        }
        return roots
    }

    private fun readIsChecked(node: AccessibilityNodeInfo): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            node.checked == AccessibilityNodeInfo.CHECKED_STATE_TRUE
        } else {
            @Suppress("DEPRECATION")
            node.isChecked
        }
    }

    private fun resolveActiveWindowTitle(
        service: AccessibilityService,
        root: AccessibilityNodeInfo?
    ): String? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val paneTitle = root?.paneTitle?.toString()
            if (!paneTitle.isNullOrBlank()) return paneTitle
        }
        return try {
            val windows = service.windows
            val active = windows?.firstOrNull { it.isActive } ?: windows?.firstOrNull { it.isFocused }
            active?.title?.toString()?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun captureScreenshotBase64(): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            PetLogger.d("Screenshot skipped: requires Android 11 (API 30)+.")
            return null
        }
        val service = serviceProvider() ?: return null

        val result = withHiddenOverlayForScreenshot {
            withTimeoutOrNull(SCREENSHOT_TIMEOUT_MS.milliseconds) {
                suspendCancellableCoroutine<AccessibilityService.ScreenshotResult?> { cont ->
                    try {
                        service.takeScreenshot(
                            Display.DEFAULT_DISPLAY,
                            service.mainExecutor,
                            object : AccessibilityService.TakeScreenshotCallback {
                                override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                                    if (cont.isActive) cont.resume(screenshot)
                                }

                                override fun onFailure(errorCode: Int) {
                                    PetLogger.w("takeScreenshot failed with code=$errorCode")
                                    if (cont.isActive) cont.resume(null)
                                }
                            }
                        )
                    } catch (e: Throwable) {
                        PetLogger.w("takeScreenshot threw exception", e)
                        if (cont.isActive) cont.resume(null)
                    }
                }
            }
        } ?: return null

        return withContext(Dispatchers.Default) {
            encodeScreenshotResultToBase64(result)
        }
    }

    private fun encodeScreenshotResultToBase64(
        screenshot: AccessibilityService.ScreenshotResult
    ): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val buffer = screenshot.hardwareBuffer
        var hardwareBitmap: Bitmap? = null
        var softwareBitmap: Bitmap? = null
        var scaledBitmap: Bitmap? = null
        var annotatedBitmap: Bitmap? = null
        return try {
            hardwareBitmap = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                ?: return null
            softwareBitmap = hardwareBitmap.copy(Bitmap.Config.ARGB_8888, false)
                ?: return null

            val baseBitmap = if (softwareBitmap.width > MAX_SCREENSHOT_WIDTH_PX) {
                val ratio = MAX_SCREENSHOT_WIDTH_PX.toFloat() / softwareBitmap.width.toFloat()
                val newH = (softwareBitmap.height * ratio).roundToInt().coerceAtLeast(1)
                scaledBitmap = Bitmap.createScaledBitmap(
                    softwareBitmap,
                    MAX_SCREENSHOT_WIDTH_PX,
                    newH,
                    true
                )
                scaledBitmap
            } else {
                softwareBitmap
            }

            val (displayW, displayH) = resolveDisplaySize()
            annotatedBitmap = ScreenAnnotator.annotateCopy(
                source = baseBitmap,
                snapshot = lastSnapshot,
                displayWidthPx = displayW,
                displayHeightPx = displayH
            )

            val out = ByteArrayOutputStream()
            annotatedBitmap.compress(Bitmap.CompressFormat.JPEG, SCREENSHOT_JPEG_QUALITY, out)
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        } catch (e: Throwable) {
            PetLogger.w("Failed encoding screenshot to JPEG", e)
            null
        } finally {
            if (annotatedBitmap !== scaledBitmap && annotatedBitmap !== softwareBitmap) {
                annotatedBitmap?.recycle()
            }
            scaledBitmap?.recycle()
            softwareBitmap?.recycle()
            hardwareBitmap?.recycle()
            buffer.close()
        }
    }

    private fun resolveDisplaySize(): Pair<Int, Int> {
        val service = serviceProvider()
        if (service != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = runCatching {
                service.getSystemService(WindowManager::class.java)?.currentWindowMetrics?.bounds
            }.getOrNull()
            if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                return bounds.width() to bounds.height()
            }
        }
        val dm = service?.resources?.displayMetrics
        return (dm?.widthPixels ?: 1080) to (dm?.heightPixels ?: 2340)
    }

    private companion object {
        const val MAX_TREE_DEPTH = 64
        const val MAX_TRAVERSED_NODES = 1500
        const val SCREENSHOT_TIMEOUT_MS = 3000L
        const val MAX_SCREENSHOT_WIDTH_PX = 720
        const val SCREENSHOT_JPEG_QUALITY = 72
    }
}
