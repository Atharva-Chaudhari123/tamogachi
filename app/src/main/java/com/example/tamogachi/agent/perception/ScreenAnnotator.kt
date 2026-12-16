package com.example.tamogachi.agent.perception

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import com.example.tamogachi.agent.model.ScreenSnapshot

/**
 * Draws a Set-of-Marks (`[index]` badges) and subtle percentage ruler overlay onto an
 * in-memory copy of a captured screen bitmap before sending to Gemini Vision models.
 *
 * This never draws onto the user's phone screen—only on the outbound JPEG frame so both
 * `click_element(index)` and `tap_screen(x_percent, y_percent)` align visually 1:1.
 */
object ScreenAnnotator {

    private const val MAX_ANNOTATED_ELEMENTS = 45

    fun annotateCopy(
        source: Bitmap,
        snapshot: ScreenSnapshot?,
        displayWidthPx: Int,
        displayHeightPx: Int
    ): Bitmap {
        val mutable = source.copy(Bitmap.Config.ARGB_8888, true) ?: return source
        val canvas = Canvas(mutable)
        val w = mutable.width.toFloat()
        val h = mutable.height.toFloat()

        // 1. Subtle 20% percentage guide grid + edge labels for exact visual (x_percent, y_percent)
        val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(48, 0, 229, 255)
            style = Paint.Style.STROKE
            strokeWidth = 1.2f
            pathEffect = DashPathEffect(floatArrayOf(6f, 6f), 0f)
        }
        val rulerTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(175, 0, 229, 255)
            textSize = (w * 0.022f).coerceIn(13f, 20f)
            typeface = Typeface.MONOSPACE
        }
        val rulerBgPaint = Paint().apply {
            color = Color.argb(145, 0, 0, 0)
            style = Paint.Style.FILL
        }

        val ticks = intArrayOf(20, 40, 60, 80)
        for (pct in ticks) {
            val gx = w * (pct / 100f)
            val gy = h * (pct / 100f)
            canvas.drawLine(gx, 0f, gx, h, gridPaint)
            canvas.drawLine(0f, gy, w, gy, gridPaint)

            val xLabel = "$pct%"
            canvas.drawRect(gx - 18f, 2f, gx + 18f, rulerTextPaint.textSize + 6f, rulerBgPaint)
            canvas.drawText(xLabel, gx - 14f, rulerTextPaint.textSize + 2f, rulerTextPaint)

            canvas.drawRect(2f, gy - rulerTextPaint.textSize, 38f, gy + 4f, rulerBgPaint)
            canvas.drawText(xLabel, 4f, gy - 2f, rulerTextPaint)
        }

        // 2. Numbered Set-of-Marks boxes from compact snapshot elements
        val elements = snapshot?.compactElements.orEmpty()
        if (elements.isEmpty() || displayWidthPx <= 0 || displayHeightPx <= 0) {
            return mutable
        }

        val scaleX = w / displayWidthPx.toFloat()
        val scaleY = h / displayHeightPx.toFloat()

        val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(170, 255, 214, 0)
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }
        val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(215, 20, 20, 24)
            style = Paint.Style.FILL
        }
        val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(255, 224, 64)
            textSize = (w * 0.024f).coerceIn(14f, 22f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }

        var drawn = 0
        for (el in elements) {
            if (drawn >= MAX_ANNOTATED_ELEMENTS) break
            if (!el.isClickable && !el.isEditable && !el.isCheckable && el.label.isNullOrBlank()) continue
            val b = el.bounds
            if (b.isEmpty) continue

            val left = (b.left * scaleX).coerceIn(0f, w - 2f)
            val top = (b.top * scaleY).coerceIn(0f, h - 2f)
            val right = (b.right * scaleX).coerceIn(left + 2f, w)
            val bottom = (b.bottom * scaleY).coerceIn(top + 2f, h)
            if (right - left < 8f || bottom - top < 8f) continue

            canvas.drawRect(left, top, right, bottom, boxPaint)

            val tag = el.index.toString()
            val textW = badgeTextPaint.measureText(tag)
            val tagH = badgeTextPaint.textSize + 4f
            val badgeLeft = left
            val badgeTop = (top - tagH).coerceAtLeast(0f)
            val badgeRect = RectF(
                badgeLeft,
                badgeTop,
                (badgeLeft + textW + 8f).coerceAtMost(w),
                (badgeTop + tagH).coerceAtMost(h)
            )
            canvas.drawRoundRect(badgeRect, 4f, 4f, badgeBgPaint)
            canvas.drawText(tag, badgeRect.left + 4f, badgeRect.bottom - 4f, badgeTextPaint)
            drawn++
        }

        return mutable
    }
}
