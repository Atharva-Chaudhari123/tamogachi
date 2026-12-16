package com.example.tamogachi.agent.voice

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Base64
import com.example.tamogachi.agent.safety.SensitiveActionPolicy
import com.example.tamogachi.agent.util.PetLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds

/**
 * Pure Kotlin perceptual frame-difference & blank-frame guard for adaptive streaming
 * (~1 FPS max, skipping unchanged duplicate screens and black FLAG_SECURE captures).
 */
object ScreenFrameAnalyzer {

    private const val BLANK_LUMA_MAX = 6
    const val DEFAULT_CHANGE_THRESHOLD = 0.015f

    /**
     * Computes a compact 64-byte grayscale sample grid from ARGB pixel ints.
     */
    fun computeLumaGridFromArgb(
        argbPixels: IntArray,
        width: Int,
        height: Int,
        gridSize: Int = 8
    ): IntArray {
        if (width <= 0 || height <= 0 || argbPixels.size < width * height || gridSize <= 0) {
            return IntArray(0)
        }
        val out = IntArray(gridSize * gridSize)
        for (gy in 0 until gridSize) {
            val y = ((gy + 0.5f) * height / gridSize).toInt().coerceIn(0, height - 1)
            for (gx in 0 until gridSize) {
                val x = ((gx + 0.5f) * width / gridSize).toInt().coerceIn(0, width - 1)
                val px = argbPixels[y * width + x]
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF
                out[gy * gridSize + gx] = ((r * 30 + g * 59 + b * 11) / 100).coerceIn(0, 255)
            }
        }
        return out
    }

    /**
     * Normalized mean absolute difference in [0.0f, 1.0f] between two equal-sized luma grids.
     */
    fun normalizedDiff(previous: IntArray?, current: IntArray): Float {
        if (previous == null || previous.size != current.size || current.isEmpty()) return 1f
        var sumDiff = 0L
        for (i in current.indices) {
            sumDiff += abs(current[i] - previous[i]).toLong()
        }
        return (sumDiff.toFloat() / (current.size.toFloat() * 255f)).coerceIn(0f, 1f)
    }

    /**
     * Detects uniform pitch-black captures caused by Android `FLAG_SECURE` windows or display off.
     */
    fun isBlankOrSecureFrame(lumaGrid: IntArray): Boolean {
        if (lumaGrid.isEmpty()) return true
        var maxLuma = 0
        for (v in lumaGrid) {
            if (v > maxLuma) maxLuma = v
        }
        return maxLuma <= BLANK_LUMA_MAX
    }
}

/**
 * Outcome of an Accessibility-based zero-prompt screen capture request (Android 11+).
 */
sealed class AccessibilityCaptureOutcome {
    data class Captured(val bitmap: Bitmap) : AccessibilityCaptureOutcome()
    data object SecureWindow : AccessibilityCaptureOutcome()
    data object RateLimited : AccessibilityCaptureOutcome()
    data class Failed(val reason: String) : AccessibilityCaptureOutcome()
}

/**
 * Manages live Android screen capture, streaming downscaled changed JPEG frames (~1 FPS cap)
 * into Gemini Live `realtimeInput.video`.
 *
 * Uses zero-prompt `AccessibilityService.takeScreenshot()` on Android 11+ when enabled, with
 * `MediaProjection` + `VirtualDisplay` + `ImageReader` as automatic fallback.
 */
class LiveScreenCapturer(
    private val appContext: Context,
    private val activePackageProvider: () -> String?,
    private val isPasswordFocusedProvider: () -> Boolean,
    private val captureAccessibilityBitmapProvider: suspend (maxWidthPx: Int) -> AccessibilityCaptureOutcome = {
        AccessibilityCaptureOutcome.Failed("Accessibility capture unavailable")
    },
    private val annotateFrame: (Bitmap) -> Bitmap = { it },
    private val onScreenFrameBase64: (base64Jpeg: String) -> Unit,
    private val onPausedStateChanged: (pausedReason: String?) -> Unit,
    private val onProjectionStopped: (reason: String?) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var mediaProjection: MediaProjection? = null

    @Volatile
    private var virtualDisplay: VirtualDisplay? = null

    @Volatile
    private var imageReader: ImageReader? = null

    @Volatile
    private var handlerThread: HandlerThread? = null

    private enum class CaptureMode {
        NONE,
        MEDIA_PROJECTION,
        ACCESSIBILITY
    }

    private var captureLoopJob: Job? = null
    private val triggerChannel = Channel<Unit>(Channel.CONFLATED)
    private val isRunning = AtomicBoolean(false)
    @Volatile
    private var captureMode = CaptureMode.NONE
    private val lastFrameSentMs = AtomicLong(0L)
    private val sentFrameCount = AtomicLong(0L)
    private val rateLimitRetryScheduled = AtomicBoolean(false)

    private var lastLumaGrid: IntArray? = null
    private var targetWidth = MAX_CAPTURE_WIDTH_PX
    private var targetHeight = 1170

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            PetLogger.w("MediaProjection.Callback.onStop() received from system.")
            stop(notifySystemStop = true, reason = "Screen sharing stopped from system bar.")
        }
    }

    fun isActive(): Boolean = isRunning.get()

    /**
     * Starts `MediaProjection` + `VirtualDisplay`.
     * IMPORTANT: On Android 14+, the caller MUST have promoted `AgentForegroundService`
     * with `FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION` BEFORE calling this method.
     */
    fun start(resultCode: Int, data: Intent): Boolean {
        stop(notifySystemStop = false, reason = null)

        val projectionManager = appContext.getSystemService(MediaProjectionManager::class.java)
            ?: return false

        val projection = try {
            projectionManager.getMediaProjection(resultCode, data)
        } catch (se: SecurityException) {
            PetLogger.e("getMediaProjection rejected by Android security policy", se)
            onProjectionStopped("Screen capture blocked: foreground mediaProjection service wasn't ready.")
            return false
        } catch (e: Exception) {
            PetLogger.e("Failed to obtain MediaProjection", e)
            onProjectionStopped("Screen capture failed: ${e.message}")
            return false
        } ?: return false

        val metrics = appContext.resources.displayMetrics
        val srcWidth = metrics.widthPixels.coerceAtLeast(720)
        val srcHeight = metrics.heightPixels.coerceAtLeast(1280)
        val scale = (MAX_CAPTURE_WIDTH_PX.toFloat() / maxOf(srcWidth, 1).toFloat()).coerceAtMost(1f)
        targetWidth = (srcWidth * scale).roundToInt().coerceAtLeast(360) and 0xFFFE
        targetHeight = (srcHeight * scale).roundToInt().coerceAtLeast(480) and 0xFFFE

        val thread = HandlerThread("PetLiveScreenCapture").apply { start() }
        val bgHandler = Handler(thread.looper)

        val reader = ImageReader.newInstance(
            targetWidth,
            targetHeight,
            PixelFormat.RGBA_8888,
            2
        )

        try {
            projection.registerCallback(projectionCallback, mainHandler)
            val display = projection.createVirtualDisplay(
                "PetAgentLiveScreen",
                targetWidth,
                targetHeight,
                metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                bgHandler
            )
            mediaProjection = projection
            virtualDisplay = display
            imageReader = reader
            handlerThread = thread
            captureMode = CaptureMode.MEDIA_PROJECTION
            lastLumaGrid = null
            lastFrameSentMs.set(0L)
            sentFrameCount.set(0L)
            isRunning.set(true)

            startCaptureWorker()
            requestImmediateCapture()
            PetLogger.d("LiveScreenCapturer started MediaProjection (${targetWidth}x${targetHeight} JPEG stream).")
            return true
        } catch (e: Exception) {
            PetLogger.e("Failed creating VirtualDisplay", e)
            runCatching { reader.close() }
            runCatching { thread.quitSafely() }
            runCatching { projection.stop() }
            onProjectionStopped("VirtualDisplay failed: ${e.message}")
            return false
        }
    }

    /**
     * Starts zero-prompt live screen capture backed by `AccessibilityService.takeScreenshot()` (Android 11+).
     * Requires no per-session MediaProjection dialog and never brings the app to the foreground.
     */
    fun startAccessibilityMode(): Boolean {
        stop(notifySystemStop = false, reason = null)
        captureMode = CaptureMode.ACCESSIBILITY
        lastLumaGrid = null
        lastFrameSentMs.set(0L)
        sentFrameCount.set(0L)
        isRunning.set(true)
        startCaptureWorker()
        requestImmediateCapture()
        PetLogger.d("LiveScreenCapturer started in zero-prompt Accessibility mode (${MAX_CAPTURE_WIDTH_PX}px wide).")
        return true
    }

    /**
     * Nudge from Accessibility events when a screen/window transition happens so the model sees it fast.
     */
    fun requestImmediateCapture() {
        if (isRunning.get()) {
            triggerChannel.trySend(Unit)
        }
    }

    fun stop() {
        stop(notifySystemStop = false, reason = null)
    }

    private fun stop(notifySystemStop: Boolean, reason: String?) {
        val wasRunning = isRunning.getAndSet(false)
        captureMode = CaptureMode.NONE
        captureLoopJob?.cancel()
        captureLoopJob = null

        val proj = mediaProjection
        mediaProjection = null
        val vd = virtualDisplay
        virtualDisplay = null
        val reader = imageReader
        imageReader = null
        val thread = handlerThread
        handlerThread = null

        runCatching { vd?.release() }
        runCatching { reader?.close() }
        if (proj != null) {
            runCatching { proj.unregisterCallback(projectionCallback) }
            runCatching { proj.stop() }
        }
        runCatching { thread?.quitSafely() }
        onPausedStateChanged(null)

        if (notifySystemStop && wasRunning) {
            onProjectionStopped(reason)
        }
    }

    private fun startCaptureWorker() {
        captureLoopJob?.cancel()
        captureLoopJob = scope.launch {
            while (isActive && isRunning.get()) {
                // Wait up to 1s between checks OR wake early on Accessibility window events.
                withTimeoutOrNull(PERIODIC_CHECK_MS.milliseconds) {
                    triggerChannel.receive()
                }
                if (!isRunning.get()) break

                val now = System.currentTimeMillis()
                val elapsed = now - lastFrameSentMs.get()
                if (elapsed < MIN_FRAME_INTERVAL_MS) {
                    delay((MIN_FRAME_INTERVAL_MS - elapsed).milliseconds)
                }
                if (!isRunning.get()) break

                captureAndSendIfChanged()
            }
        }
    }

    private suspend fun captureAndSendIfChanged() {
        val pkg = activePackageProvider()
        if (SensitiveActionPolicy.isBankingOrPaymentPackage(pkg)) {
            onPausedStateChanged("Paused in banking/payment app ($pkg)")
            return
        }
        if (isPasswordFocusedProvider()) {
            onPausedStateChanged("Paused while password field is focused")
            return
        }

        var secureOrRatePause: String? = null
        val bitmap = when (captureMode) {
            CaptureMode.ACCESSIBILITY -> {
                when (val outcome = captureAccessibilityBitmapProvider(MAX_CAPTURE_WIDTH_PX)) {
                    is AccessibilityCaptureOutcome.Captured -> {
                        onPausedStateChanged(null)
                        outcome.bitmap
                    }
                    AccessibilityCaptureOutcome.SecureWindow -> {
                        secureOrRatePause = "Paused on FLAG_SECURE window"
                        null
                    }
                    AccessibilityCaptureOutcome.RateLimited -> {
                        if (rateLimitRetryScheduled.compareAndSet(false, true)) {
                            scope.launch {
                                delay(380.milliseconds)
                                rateLimitRetryScheduled.set(false)
                                requestImmediateCapture()
                            }
                        }
                        null
                    }
                    is AccessibilityCaptureOutcome.Failed -> {
                        PetLogger.w("Accessibility screenshot failed: ${outcome.reason}")
                        null
                    }
                }
            }
            CaptureMode.MEDIA_PROJECTION -> {
                acquireLatestBitmap()?.also { onPausedStateChanged(null) }
            }
            CaptureMode.NONE -> null
        }
        if (secureOrRatePause != null) {
            onPausedStateChanged(secureOrRatePause)
        }
        bitmap ?: return

        try {
            val w = bitmap.width
            val h = bitmap.height
            val pixels = IntArray(w * h)
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            val grid = ScreenFrameAnalyzer.computeLumaGridFromArgb(pixels, w, h)

            if (ScreenFrameAnalyzer.isBlankOrSecureFrame(grid)) {
                onPausedStateChanged("Paused on FLAG_SECURE / blank screen")
                return
            }

            val diff = ScreenFrameAnalyzer.normalizedDiff(lastLumaGrid, grid)
            val elapsed = System.currentTimeMillis() - lastFrameSentMs.get()
            if (diff < ScreenFrameAnalyzer.DEFAULT_CHANGE_THRESHOLD &&
                lastFrameSentMs.get() > 0L &&
                elapsed < MAX_STATIC_HEARTBEAT_MS
            ) {
                return
            }

            lastLumaGrid = grid
            lastFrameSentMs.set(System.currentTimeMillis())

            val outbound = runCatching { annotateFrame(bitmap) }.getOrDefault(bitmap)
            try {
                val jpegStream = ByteArrayOutputStream()
                outbound.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, jpegStream)
                val base64 = Base64.encodeToString(jpegStream.toByteArray(), Base64.NO_WRAP)
                onScreenFrameBase64(base64)

                val count = sentFrameCount.incrementAndGet()
                if (count == 1L || count % 15L == 0L) {
                    PetLogger.d(
                        "LiveScreenCapturer sent frame #$count (${outbound.width}x${outbound.height}, ${jpegStream.size() / 1024} KB, diff=$diff)"
                    )
                }
            } finally {
                if (outbound !== bitmap) {
                    runCatching { outbound.recycle() }
                }
            }
        } catch (_: CancellationException) {
            // Expected on stop
        } catch (e: Exception) {
            PetLogger.w("LiveScreenCapturer frame encode skipped: ${e.message}")
        } finally {
            runCatching { bitmap.recycle() }
        }
    }

    private fun acquireLatestBitmap(): Bitmap? {
        val reader = imageReader ?: return null
        val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return null
        return try {
            val planes = image.planes
            if (planes.isEmpty()) return null
            val buffer = planes[0].buffer
            val pixelStride = planes[0].pixelStride
            val rowStride = planes[0].rowStride
            val rowPadding = rowStride - pixelStride * image.width
            val rawBitmap = Bitmap.createBitmap(
                image.width + rowPadding / pixelStride,
                image.height,
                Bitmap.Config.ARGB_8888
            )
            rawBitmap.copyPixelsFromBuffer(buffer)
            if (rawBitmap.width == image.width && rawBitmap.height == image.height) {
                rawBitmap
            } else {
                Bitmap.createBitmap(rawBitmap, 0, 0, image.width, image.height).also {
                    rawBitmap.recycle()
                }
            }
        } catch (e: Exception) {
            PetLogger.w("acquireLatestBitmap failed: ${e.message}")
            null
        } finally {
            runCatching { image.close() }
        }
    }

    companion object {
        private const val MAX_CAPTURE_WIDTH_PX = 720
        private const val JPEG_QUALITY = 72
        private const val MIN_FRAME_INTERVAL_MS = 850L
        private const val PERIODIC_CHECK_MS = 1_000L
        private const val MAX_STATIC_HEARTBEAT_MS = 18_000L
    }
}
