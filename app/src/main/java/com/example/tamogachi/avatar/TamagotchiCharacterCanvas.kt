package com.example.tamogachi.avatar

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.tamogachi.agent.pet.PetStats
import com.example.tamogachi.ui.theme.TamogachiTheme

/**
 * Pure stateless 2D Tamagotchi blob renderer.
 *
 * Replace only this composable in a future phase when switching to Rive or
 * custom sprite sheets; [AvatarStateMapper] and [rememberAvatarRenderParams]
 * remain unchanged.
 */
@Composable
fun TamagotchiCharacter(
    params: AvatarRenderParams,
    modifier: Modifier = Modifier
) {
    val textMeasurer = rememberTextMeasurer()

    Box(modifier = modifier) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val baseRadius = minOf(w, h) * 0.34f
            val center = Offset(
                x = w * 0.5f,
                y = h * 0.54f + (params.bobOffsetDp + params.bounceOffsetDp).dp.toPx()
            )

            // Subtle floor shadow
            drawOval(
                color = Color.Black.copy(alpha = 0.18f),
                topLeft = Offset(
                    w * 0.5f - baseRadius * 0.72f,
                    h * 0.87f
                ),
                size = Size(baseRadius * 1.44f, baseRadius * 0.22f)
            )

            // Attention halo when waiting for confirmation
            if (params.expression == AvatarExpression.ATTENTION) {
                val haloRadius = baseRadius * (1.22f + 0.16f * params.attentionPulse)
                drawCircle(
                    color = Color(0xFFFFB300).copy(alpha = 0.42f + 0.35f * params.attentionPulse),
                    radius = haloRadius,
                    center = center,
                    style = Stroke(width = 4.dp.toPx())
                )
            }

            // Listening halo when microphone is active
            if (params.expression == AvatarExpression.LISTENING) {
                val micHaloRadius = baseRadius * (1.18f + 0.18f * params.listeningPulse)
                drawCircle(
                    color = Color(0xFF00B0FF).copy(alpha = 0.35f + 0.4f * params.listeningPulse),
                    radius = micHaloRadius,
                    center = center,
                    style = Stroke(width = 3.5.dp.toPx())
                )
            }

            val bodyColor = resolveBodyColor(params)
            val outlineColor = Color(0xFF1A252B)

            rotate(degrees = params.headTiltDeg, pivot = center) {
                scale(
                    scaleX = params.breathScale,
                    scaleY = 2f - params.breathScale, // squash-and-stretch volume preservation
                    pivot = center
                ) {
                    // Tiny ear/antenna nubs
                    val earOffsetX = baseRadius * 0.62f
                    val earOffsetY = baseRadius * 0.74f
                    val earRadius = baseRadius * 0.22f
                    drawCircle(
                        color = bodyColor,
                        radius = earRadius,
                        center = Offset(center.x - earOffsetX, center.y - earOffsetY)
                    )
                    drawCircle(
                        color = outlineColor,
                        radius = earRadius,
                        center = Offset(center.x - earOffsetX, center.y - earOffsetY),
                        style = Stroke(width = 2.dp.toPx())
                    )
                    drawCircle(
                        color = bodyColor,
                        radius = earRadius,
                        center = Offset(center.x + earOffsetX, center.y - earOffsetY)
                    )
                    drawCircle(
                        color = outlineColor,
                        radius = earRadius,
                        center = Offset(center.x + earOffsetX, center.y - earOffsetY),
                        style = Stroke(width = 2.dp.toPx())
                    )

                    // Main blob body
                    drawOval(
                        color = bodyColor,
                        topLeft = Offset(center.x - baseRadius * 1.04f, center.y - baseRadius * 0.94f),
                        size = Size(baseRadius * 2.08f, baseRadius * 1.88f)
                    )
                    drawOval(
                        color = outlineColor,
                        topLeft = Offset(center.x - baseRadius * 1.04f, center.y - baseRadius * 0.94f),
                        size = Size(baseRadius * 2.08f, baseRadius * 1.88f),
                        style = Stroke(width = 2.4.dp.toPx())
                    )

                    // Soft top-left highlight
                    drawOval(
                        color = Color.White.copy(alpha = 0.35f),
                        topLeft = Offset(center.x - baseRadius * 0.56f, center.y - baseRadius * 0.72f),
                        size = Size(baseRadius * 0.48f, baseRadius * 0.22f)
                    )

                    // Rosy cheeks
                    val cheekColor = Color(0xFFFF8A80).copy(
                        alpha = if (params.expression == AvatarExpression.HAPPY) 0.75f else 0.45f
                    )
                    val cheekY = center.y + baseRadius * 0.14f
                    drawOval(
                        color = cheekColor,
                        topLeft = Offset(center.x - baseRadius * 0.72f, cheekY),
                        size = Size(baseRadius * 0.28f, baseRadius * 0.16f)
                    )
                    drawOval(
                        color = cheekColor,
                        topLeft = Offset(center.x + baseRadius * 0.44f, cheekY),
                        size = Size(baseRadius * 0.28f, baseRadius * 0.16f)
                    )

                    // Expressive Eyes
                    val eyeSpacing = baseRadius * 0.42f
                    val eyeY = center.y - baseRadius * 0.10f
                    val eyeRadius = baseRadius * 0.22f
                    drawExpressiveEye(
                        eyeCenter = Offset(center.x - eyeSpacing, eyeY),
                        radius = eyeRadius * params.leftEyeScale,
                        params = params,
                        outlineColor = outlineColor
                    )
                    drawExpressiveEye(
                        eyeCenter = Offset(center.x + eyeSpacing, eyeY),
                        radius = eyeRadius * params.rightEyeScale,
                        params = params,
                        outlineColor = outlineColor
                    )

                    // Tear drop when sad
                    if (params.tearAlpha > 0.05f) {
                        val tearCenter = Offset(
                            center.x - eyeSpacing - eyeRadius * 0.3f,
                            eyeY + eyeRadius * 1.15f
                        )
                        drawCircle(
                            color = Color(0xFF64B5F6).copy(alpha = params.tearAlpha),
                            radius = baseRadius * 0.11f,
                            center = tearCenter
                        )
                    }

                    // Expressive Mouth
                    drawExpressiveMouth(
                        mouthCenter = Offset(center.x, center.y + baseRadius * 0.28f),
                        width = baseRadius * 0.42f,
                        params = params,
                        outlineColor = outlineColor
                    )
                }
            }

            // Floating status indicators (thought bubbles, ?, z, !)
            drawStatusAccents(
                center = center,
                baseRadius = baseRadius,
                params = params,
                textMeasurer = textMeasurer
            )
        }
    }
}

private fun resolveBodyColor(params: AvatarRenderParams): Color = when (params.expression) {
    AvatarExpression.ATTENTION -> Color(0xFFFFD54F)
    AvatarExpression.LISTENING -> Color(0xFF64E2FF)
    AvatarExpression.HAPPY -> Color(0xFF7CE8C6)
    AvatarExpression.SAD -> Color(0xFF8AB4D0)
    AvatarExpression.SLEEPING -> Color(0xFF9FB8C4)
    AvatarExpression.CONFUSED -> Color(0xFFA7D7E8)
    else -> when {
        params.isTired -> Color(0xFF9DC3C2)
        params.isBored -> Color(0xFF96CFD6)
        else -> Color(0xFF6EE7D8)
    }
}

private fun DrawScope.drawExpressiveEye(
    eyeCenter: Offset,
    radius: Float,
    params: AvatarRenderParams,
    outlineColor: Color
) {
    // Happy curved "^" eye
    if (params.happyEyeArc > 0.5f) {
        val path = Path().apply {
            moveTo(eyeCenter.x - radius * 0.9f, eyeCenter.y + radius * 0.2f)
            quadraticTo(
                eyeCenter.x,
                eyeCenter.y - radius * 0.95f,
                eyeCenter.x + radius * 0.9f,
                eyeCenter.y + radius * 0.2f
            )
        }
        drawPath(
            path = path,
            color = outlineColor,
            style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round)
        )
        return
    }

    // Closed eye (sleeping or mid-blink)
    if (params.eyeOpenness < 0.18f) {
        val path = Path().apply {
            moveTo(eyeCenter.x - radius * 0.85f, eyeCenter.y)
            quadraticTo(
                eyeCenter.x,
                eyeCenter.y + radius * 0.45f,
                eyeCenter.x + radius * 0.85f,
                eyeCenter.y
            )
        }
        drawPath(
            path = path,
            color = outlineColor,
            style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round)
        )
        return
    }

    // Open eye sclera + pupil + sparkle
    val heightFactor = params.eyeOpenness.coerceIn(0.25f, 1f)
    val eyeW = radius * 2f
    val eyeH = radius * 2f * heightFactor
    drawOval(
        color = Color.White,
        topLeft = Offset(eyeCenter.x - radius, eyeCenter.y - eyeH / 2f),
        size = Size(eyeW, eyeH)
    )
    drawOval(
        color = outlineColor,
        topLeft = Offset(eyeCenter.x - radius, eyeCenter.y - eyeH / 2f),
        size = Size(eyeW, eyeH),
        style = Stroke(width = 1.8.dp.toPx())
    )

    val pupilRadius = radius * 0.54f
    val pupilCenter = Offset(
        x = eyeCenter.x + params.eyeLookX * radius * 0.35f,
        y = eyeCenter.y + params.eyeLookY * radius * 0.3f * heightFactor
    )
    drawCircle(color = outlineColor, radius = pupilRadius, center = pupilCenter)
    drawCircle(
        color = Color.White,
        radius = pupilRadius * 0.32f,
        center = Offset(pupilCenter.x - pupilRadius * 0.28f, pupilCenter.y - pupilRadius * 0.28f)
    )

    // Droopy upper eyelid when sad or tired
    if (params.sadDroop > 0.25f) {
        val lidY = eyeCenter.y - eyeH * 0.22f
        drawLine(
            color = outlineColor,
            start = Offset(eyeCenter.x - radius * 0.95f, lidY - radius * 0.15f),
            end = Offset(eyeCenter.x + radius * 0.95f, lidY + radius * 0.15f),
            strokeWidth = 2.2.dp.toPx(),
            cap = StrokeCap.Round
        )
    }
}

private fun DrawScope.drawExpressiveMouth(
    mouthCenter: Offset,
    width: Float,
    params: AvatarRenderParams,
    outlineColor: Color
) {
    if (params.mouthOpenness > 0.18f) {
        val h = width * (0.28f + 0.45f * params.mouthOpenness)
        drawRoundRect(
            color = Color(0xFFD8435E),
            topLeft = Offset(mouthCenter.x - width * 0.38f, mouthCenter.y - h * 0.35f),
            size = Size(width * 0.76f, h),
            cornerRadius = CornerRadius(h / 2f, h / 2f)
        )
        drawRoundRect(
            color = outlineColor,
            topLeft = Offset(mouthCenter.x - width * 0.38f, mouthCenter.y - h * 0.35f),
            size = Size(width * 0.76f, h),
            cornerRadius = CornerRadius(h / 2f, h / 2f),
            style = Stroke(width = 2.dp.toPx())
        )
        return
    }

    val curveOffset = width * 0.36f * params.mouthSmile
    val path = Path().apply {
        moveTo(mouthCenter.x - width * 0.5f, mouthCenter.y)
        quadraticTo(
            mouthCenter.x,
            mouthCenter.y + curveOffset,
            mouthCenter.x + width * 0.5f,
            mouthCenter.y
        )
    }
    drawPath(
        path = path,
        color = outlineColor,
        style = Stroke(width = 2.3.dp.toPx(), cap = StrokeCap.Round)
    )
}

private fun DrawScope.drawStatusAccents(
    center: Offset,
    baseRadius: Float,
    params: AvatarRenderParams,
    textMeasurer: TextMeasurer
) {
    // Thinking dots
    if (params.expression == AvatarExpression.THINKING) {
        val phase = params.thoughtProgress
        for (i in 0..2) {
            val dotAlpha = ((phase * 3f - i).coerceIn(0f, 1f))
            val r = (2.2f + i * 1.1f).dp.toPx()
            drawCircle(
                color = Color.White.copy(alpha = 0.85f * (0.4f + 0.6f * dotAlpha)),
                radius = r,
                center = Offset(
                    center.x + baseRadius * (0.65f + i * 0.25f),
                    center.y - baseRadius * (0.95f + i * 0.22f)
                )
            )
            drawCircle(
                color = Color(0xFF1A252B),
                radius = r,
                center = Offset(
                    center.x + baseRadius * (0.65f + i * 0.25f),
                    center.y - baseRadius * (0.95f + i * 0.22f)
                ),
                style = Stroke(width = 1.2.dp.toPx())
            )
        }
    }

    // Confused "?"
    if (params.confusedMarkAlpha > 0.1f) {
        val layout = textMeasurer.measure(
            text = "?",
            style = TextStyle(
                color = Color(0xFFFF7043).copy(alpha = params.confusedMarkAlpha),
                fontSize = 16.sp,
                fontWeight = FontWeight.ExtraBold
            )
        )
        drawText(
            textLayoutResult = layout,
            topLeft = Offset(center.x + baseRadius * 0.72f, center.y - baseRadius * 1.25f)
        )
    }

    // Sleeping floating "z"
    if (params.expression == AvatarExpression.SLEEPING) {
        val drift = params.sleepZProgress
        val zAlpha = if (drift < 0.8f) 1f else (1f - drift) * 5f
        val layout = textMeasurer.measure(
            text = "z",
            style = TextStyle(
                color = Color(0xFF263238).copy(alpha = zAlpha.coerceIn(0f, 1f)),
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold
            )
        )
        translate(left = 0f, top = -drift * 10.dp.toPx()) {
            drawText(
                textLayoutResult = layout,
                topLeft = Offset(center.x + baseRadius * 0.68f, center.y - baseRadius * 1.05f)
            )
        }
    }

    // Attention "!" badge when waiting for confirmation
    if (params.expression == AvatarExpression.ATTENTION) {
        val badgeCenter = Offset(center.x + baseRadius * 0.82f, center.y - baseRadius * 0.82f)
        val badgeRadius = 9.dp.toPx()
        drawCircle(color = Color(0xFFD32F2F), radius = badgeRadius, center = badgeCenter)
        val layout = textMeasurer.measure(
            text = "!",
            style = TextStyle(
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.ExtraBold
            )
        )
        drawText(
            textLayoutResult = layout,
            topLeft = Offset(
                badgeCenter.x - layout.size.width / 2f,
                badgeCenter.y - layout.size.height / 2f
            )
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun TamagotchiStatesPreview() {
    TamogachiTheme {
        val params = rememberAvatarRenderParams(
            expression = AvatarExpression.IDLE,
            petStats = PetStats()
        )
        TamagotchiCharacter(params = params, modifier = Modifier.size(84.dp))
    }
}
