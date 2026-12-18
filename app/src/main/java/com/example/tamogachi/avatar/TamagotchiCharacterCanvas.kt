package com.example.tamogachi.avatar

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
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
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private object WeeptchiPalette {
    val InkNavy = Color(0xFF143A6B)
    val GroundShadow = Color(0xFF0C356A)
    val HoodLavender = Color(0xFFC9BCE8)
    val HoodUnderside = Color(0xFFB2A3DA)
    val FaceCream = Color(0xFFFFFDF0)
    val CheekBlush = Color(0xFFFF9EBA)
    val TongueCoral = Color(0xFFFF6B81)
    val StarYellow = Color(0xFFFFE854)
    val TearCyan = Color(0xFF7AD7FF)
    val WingWhite = Color(0xFFFFFFFF)
    val WingShade = Color(0xFFF1EFF9)
    val DevitchiPurple = Color(0xFF4A2574)
    val SnackCrust = Color(0xFFF4B166)
    val SnackPink = Color(0xFFFFB7CE)
    val TootGreen = Color(0xFFD2F7D6)
}

/**
 * Pure stateless Jetpack Compose Canvas renderer for **Weeptchi**.
 *
 * Kept strictly decoupled from [AvatarStateMapper] and [rememberAvatarRenderParams].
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
            val baseR = minOf(w, h) * 0.295f
            val inkWidth = (baseR * 0.105f).coerceIn(2.0.dp.toPx(), 6.5.dp.toPx())

            val verticalFloatPx = (params.bobOffsetDp + params.bounceOffsetDp).dp.toPx()
            val peekOffsetX = -(1f - params.peekSlideProgress) * baseR * 1.4f
            val center = Offset(
                x = w * 0.5f + peekOffsetX,
                y = h * 0.58f + verticalFloatPx
            )

            // 1. Flat dark navy ground oval shadow scaling inversely with height
            val floatHeightFactor = ((-verticalFloatPx / (baseR * 0.6f)).coerceIn(-0.15f, 0.45f))
            val shadowScale = (1f - floatHeightFactor * 0.45f).coerceIn(0.55f, 1.12f)
            val shadowAlpha = (0.34f - floatHeightFactor * 0.28f).coerceIn(0.14f, 0.42f)
            drawOval(
                color = WeeptchiPalette.GroundShadow.copy(alpha = shadowAlpha),
                topLeft = Offset(
                    w * 0.5f + peekOffsetX - baseR * 0.72f * shadowScale,
                    h * 0.90f
                ),
                size = Size(baseR * 1.44f * shadowScale, baseR * 0.19f * shadowScale)
            )

            // Optional urgent confirmation / listening rings behind Weeptchi
            if (params.expression == AvatarExpression.ATTENTION) {
                drawCircle(
                    color = Color(0xFFFFCA28).copy(alpha = 0.35f + 0.38f * params.attentionPulse),
                    radius = baseR * (1.35f + 0.18f * params.attentionPulse),
                    center = center,
                    style = Stroke(width = 3.2.dp.toPx())
                )
            } else if (params.expression == AvatarExpression.LISTENING) {
                drawCircle(
                    color = Color(0xFF00E5FF).copy(alpha = 0.26f + 0.34f * params.listeningPulse),
                    radius = baseR * (1.30f + 0.16f * params.listeningPulse),
                    center = center,
                    style = Stroke(width = 2.8.dp.toPx())
                )
            }

            // Cheeky pastel toot cloud puff behind/out the bottom hem
            if (params.tootCloudAlpha > 0.04f) {
                drawTootCloud(
                    center = center,
                    baseR = baseR,
                    progress = params.tootCloudProgress,
                    alpha = params.tootCloudAlpha,
                    inkWidth = inkWidth * 0.72f
                )
            }

            val totalRotate = params.headTiltDeg + params.leanXDeg + params.spinDegrees
            val sx = (params.breathScale * params.edgeSquishX).coerceIn(0.72f, 1.32f)
            val sy = (2f - sx).coerceIn(0.72f, 1.32f)

            rotate(degrees = totalRotate, pivot = center) {
                scale(scaleX = sx, scaleY = sy, pivot = center) {
                    // 2. Two fluffy 3-lobed white angel wings poking from both cloak sides
                    drawAngelWing(
                        pivot = Offset(center.x - baseR * 0.86f, center.y + baseR * 0.08f),
                        baseR = baseR,
                        isRight = false,
                        angleDeg = -(params.wingFlapAngleDeg + params.wingSecondaryLagDeg * 0.35f),
                        inkWidth = inkWidth
                    )
                    drawAngelWing(
                        pivot = Offset(center.x + baseR * 0.86f, center.y + baseR * 0.08f),
                        baseR = baseR,
                        isRight = true,
                        angleDeg = (params.wingFlapAngleDeg + params.wingSecondaryLagDeg * 0.35f),
                        inkWidth = inkWidth
                    )

                    // 3. Curly heart-loop stem & sunny-yellow 5-point star antenna
                    drawCurlyStarAntenna(
                        hoodTopCenter = Offset(center.x, center.y - baseR * 0.94f),
                        baseR = baseR,
                        params = params,
                        inkWidth = inkWidth
                    )

                    // Brief Devitchi mischief tiny dark-purple horns
                    if (params.devitchiAlpha > 0.05f) {
                        drawDevitchiHorns(
                            hoodTopCenter = Offset(center.x, center.y - baseR * 0.88f),
                            baseR = baseR,
                            alpha = params.devitchiAlpha,
                            inkWidth = inkWidth * 0.82f
                        )
                    }

                    // 4. Lavender ghost-blanket body + wavy scalloped hem + underside fold
                    drawLavenderGhostCloak(
                        center = center,
                        baseR = baseR,
                        params = params,
                        inkWidth = inkWidth
                    )

                    // 5. Centered pale cream-yellow oval face inside hood
                    val faceW = baseR * 1.18f
                    val faceH = baseR * 1.00f
                    val faceTopLeft = Offset(center.x - faceW / 2f, center.y - baseR * 0.56f)
                    drawOval(
                        color = WeeptchiPalette.FaceCream,
                        topLeft = faceTopLeft,
                        size = Size(faceW, faceH)
                    )
                    drawOval(
                        color = WeeptchiPalette.InkNavy,
                        topLeft = faceTopLeft,
                        size = Size(faceW, faceH),
                        style = Stroke(width = inkWidth * 0.82f)
                    )

                    val faceCenter = Offset(center.x, faceTopLeft.y + faceH * 0.50f)

                    // 6. Soft pink oval blush cheeks
                    val blushAlpha = (0.78f * params.blushIntensity).coerceIn(0.35f, 1f)
                    val blushW = baseR * 0.25f
                    val blushH = baseR * 0.145f
                    val blushY = faceCenter.y + baseR * 0.13f
                    drawOval(
                        color = WeeptchiPalette.CheekBlush.copy(alpha = blushAlpha),
                        topLeft = Offset(faceCenter.x - baseR * 0.49f, blushY),
                        size = Size(blushW, blushH)
                    )
                    drawOval(
                        color = WeeptchiPalette.CheekBlush.copy(alpha = blushAlpha),
                        topLeft = Offset(faceCenter.x + baseR * 0.24f, blushY),
                        size = Size(blushW, blushH)
                    )

                    // 7. Worried upward-tilted short curved eyebrows
                    val browY = faceCenter.y - baseR * 0.29f + params.browFurrow * baseR * 0.04f
                    drawWorriedEyebrows(
                        faceCenter = faceCenter,
                        browY = browY,
                        baseR = baseR,
                        furrow = params.browFurrow,
                        inkWidth = inkWidth * 0.88f
                    )

                    // 8. Iconic Pien glossy dark navy eyes
                    val eyeSpacing = baseR * 0.255f
                    val eyeY = faceCenter.y - baseR * 0.045f
                    val eyeBaseR = baseR * 0.195f
                    drawPienEye(
                        center = Offset(faceCenter.x - eyeSpacing, eyeY),
                        radius = eyeBaseR * params.leftEyeScale,
                        params = params,
                        inkWidth = inkWidth * 0.85f
                    )
                    drawPienEye(
                        center = Offset(faceCenter.x + eyeSpacing, eyeY),
                        radius = eyeBaseR * params.rightEyeScale,
                        params = params,
                        inkWidth = inkWidth * 0.85f
                    )

                    // Overflowing tears & cheek tear droplets
                    if (params.tearAlpha > 0.05f) {
                        drawAnimatedTears(
                            faceCenter = faceCenter,
                            eyeSpacing = eyeSpacing,
                            eyeY = eyeY,
                            baseR = baseR,
                            alpha = params.tearAlpha,
                            streamProgress = params.tearStreamProgress
                        )
                    }

                    // 9. Expressive D-shaped mouth + coral tongue + quiver/yawn morphs
                    drawWeeptchiMouth(
                        mouthCenter = Offset(
                            faceCenter.x + params.mouthQuiver * baseR * 0.018f,
                            faceCenter.y + baseR * 0.20f
                        ),
                        mouthW = baseR * 0.30f,
                        params = params,
                        inkWidth = inkWidth * 0.88f
                    )

                    // 10. Two tiny stubby rounded lavender arms curled shyly inward
                    val wipeShiftX = params.wipeFaceProgress * baseR * 0.14f
                    val wipeShiftY = -params.wipeFaceProgress * baseR * 0.16f
                    drawStubbyArm(
                        shoulder = Offset(
                            center.x - baseR * 0.44f + wipeShiftX,
                            center.y + baseR * 0.42f - params.leftArmRaise * baseR * 0.15f + wipeShiftY
                        ),
                        baseR = baseR,
                        isRight = false,
                        angleDeg = params.leftArmAngleDeg - params.wipeFaceProgress * 35f,
                        inkWidth = inkWidth * 0.90f
                    )
                    drawStubbyArm(
                        shoulder = Offset(
                            center.x + baseR * 0.44f - wipeShiftX,
                            center.y + baseR * 0.42f - params.rightArmRaise * baseR * 0.15f + wipeShiftY
                        ),
                        baseR = baseR,
                        isRight = true,
                        angleDeg = params.rightArmAngleDeg + params.wipeFaceProgress * 35f,
                        inkWidth = inkWidth * 0.90f
                    )

                    // Snack break: pastry/flower bread nibble + crumbs
                    if (params.snackProgress > 0.01f && params.snackProgress < 0.98f) {
                        drawSnackPastry(
                            handPos = Offset(center.x + baseR * 0.26f, center.y + baseR * 0.30f),
                            baseR = baseR,
                            progress = params.snackProgress,
                            inkWidth = inkWidth * 0.68f
                        )
                    }

                    // Search skit: he raises a tiny lens and peers through it while the task runs.
                    if (params.taskAction == AvatarTaskAction.SEARCH) {
                        // Keep the lens large enough to read at floating-overlay size and let it
                        // wobble as Weeptchi peers around the screen.
                        val lens = Offset(center.x - baseR * 0.46f, center.y - baseR * 0.22f)
                        val lensRadius = baseR * 0.34f
                        val wobble = sin(params.hemSwayPhase * 1.6f) * 11f
                        val glint = (0.5f + 0.5f * sin(params.hemSwayPhase * 2.4f)).coerceIn(0f, 1f)
                        rotate(wobble, pivot = lens) {
                            drawCircle(Color(0xFFBCEBFF).copy(alpha = 0.72f), lensRadius, lens)
                            drawCircle(Color(0xFFEAF8FF).copy(alpha = 0.44f), lensRadius * 0.74f, lens)
                            drawCircle(WeeptchiPalette.InkNavy, lensRadius, lens, style = Stroke(inkWidth * 0.88f))
                            drawLine(
                                WeeptchiPalette.InkNavy,
                                lens + Offset(lensRadius * 0.58f, lensRadius * 0.58f),
                                lens + Offset(lensRadius * 1.56f, lensRadius * 1.56f),
                                inkWidth * 1.05f,
                                cap = StrokeCap.Round
                            )
                            drawCircle(
                                Color.White.copy(alpha = 0.58f + glint * 0.36f),
                                lensRadius * 0.19f,
                                lens + Offset(-lensRadius * 0.34f, -lensRadius * 0.32f)
                            )
                        }
                    }

                    // Sweat drop on hood during WORKING
                    if (params.sweatDropAlpha > 0.06f) {
                        drawSweatDrop(
                            pos = Offset(center.x + baseR * 0.66f, center.y - baseR * 0.42f),
                            baseR = baseR,
                            alpha = params.sweatDropAlpha,
                            inkWidth = inkWidth * 0.62f
                        )
                    }
                }
            }

            // 11. Floating sparkles, bursts, dizzy stars, badges (?, !, Zzz, ♪)
            drawFloatingEffects(
                center = center,
                baseR = baseR,
                params = params,
                textMeasurer = textMeasurer,
                inkWidth = inkWidth
            )
        }
    }
}

private fun DrawScope.drawAngelWing(
    pivot: Offset,
    baseR: Float,
    isRight: Boolean,
    angleDeg: Float,
    inkWidth: Float
) {
    val dir = if (isRight) 1f else -1f
    rotate(degrees = angleDeg, pivot = pivot) {
        val wingPath = Path().apply {
            moveTo(pivot.x, pivot.y - baseR * 0.14f)
            // Top broad outer feather lobe
            cubicTo(
                pivot.x + dir * baseR * 0.44f, pivot.y - baseR * 0.42f,
                pivot.x + dir * baseR * 0.72f, pivot.y - baseR * 0.16f,
                pivot.x + dir * baseR * 0.56f, pivot.y + baseR * 0.05f
            )
            // Middle scalloped lobe
            cubicTo(
                pivot.x + dir * baseR * 0.66f, pivot.y + baseR * 0.18f,
                pivot.x + dir * baseR * 0.48f, pivot.y + baseR * 0.32f,
                pivot.x + dir * baseR * 0.34f, pivot.y + baseR * 0.23f
            )
            // Bottom small feather lobe
            cubicTo(
                pivot.x + dir * baseR * 0.42f, pivot.y + baseR * 0.36f,
                pivot.x + dir * baseR * 0.22f, pivot.y + baseR * 0.44f,
                pivot.x + dir * baseR * 0.05f, pivot.y + baseR * 0.28f
            )
            close()
        }
        drawPath(path = wingPath, color = WeeptchiPalette.WingWhite)
        // Soft pale shadow along lower wing rim
        drawPath(
            path = wingPath,
            color = WeeptchiPalette.WingShade.copy(alpha = 0.65f),
            style = Stroke(width = inkWidth * 0.6f)
        )
        drawPath(
            path = wingPath,
            color = WeeptchiPalette.InkNavy,
            style = Stroke(width = inkWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

private fun DrawScope.drawCurlyStarAntenna(
    hoodTopCenter: Offset,
    baseR: Float,
    params: AvatarRenderParams,
    inkWidth: Float
) {
    val whipX = params.antennaWhipX.dp.toPx() * 0.35f
    val whipY = params.antennaWhipY.dp.toPx() * 0.28f
    val starTip = Offset(
        hoodTopCenter.x + baseR * 0.32f + whipX,
        hoodTopCenter.y - baseR * 0.68f + whipY
    )

    rotate(degrees = params.antennaSwirlDeg, pivot = hoodTopCenter) {
        // Curly leftward heart-loop stem matching Weeptchi's iconic silhouette
        val stemPath = Path().apply {
            moveTo(hoodTopCenter.x, hoodTopCenter.y + baseR * 0.04f)
            // Rise slightly up-left to loop entry
            cubicTo(
                hoodTopCenter.x + baseR * 0.08f, hoodTopCenter.y - baseR * 0.26f,
                hoodTopCenter.x - baseR * 0.08f, hoodTopCenter.y - baseR * 0.34f,
                hoodTopCenter.x - baseR * 0.22f, hoodTopCenter.y - baseR * 0.44f
            )
            // Leftward heart-curl lobe
            cubicTo(
                hoodTopCenter.x - baseR * 0.38f, hoodTopCenter.y - baseR * 0.56f,
                hoodTopCenter.x - baseR * 0.24f, hoodTopCenter.y - baseR * 0.72f,
                hoodTopCenter.x - baseR * 0.12f, hoodTopCenter.y - baseR * 0.56f
            )
            cubicTo(
                hoodTopCenter.x - baseR * 0.02f, hoodTopCenter.y - baseR * 0.70f,
                hoodTopCenter.x + baseR * 0.12f, hoodTopCenter.y - baseR * 0.52f,
                hoodTopCenter.x - baseR * 0.06f, hoodTopCenter.y - baseR * 0.35f
            )
            // Arc smoothly up-right toward the sunny star
            cubicTo(
                hoodTopCenter.x + baseR * 0.08f, hoodTopCenter.y - baseR * 0.34f,
                hoodTopCenter.x + baseR * 0.24f + whipX * 0.5f, hoodTopCenter.y - baseR * 0.45f,
                starTip.x, starTip.y
            )
        }
        drawPath(
            path = stemPath,
            color = WeeptchiPalette.InkNavy,
            style = Stroke(width = inkWidth * 0.85f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )

        // State-tinted outer glow behind the yellow star
        val glowColor = Color(params.starGlowColorArgb)
        val starR = baseR * 0.25f
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(glowColor, Color.Transparent),
                center = starTip,
                radius = starR * 2.1f * params.starGlowRadiusFactor
            ),
            radius = starR * 2.1f * params.starGlowRadiusFactor,
            center = starTip
        )

        drawFivePointStar(
            center = starTip,
            outerR = starR,
            innerR = starR * 0.46f,
            rotationDeg = -14f + params.antennaSwirlDeg * 0.6f,
            fillColor = WeeptchiPalette.StarYellow,
            outlineColor = WeeptchiPalette.InkNavy,
            inkWidth = inkWidth * 0.88f
        )
    }
}

private fun DrawScope.drawFivePointStar(
    center: Offset,
    outerR: Float,
    innerR: Float,
    rotationDeg: Float,
    fillColor: Color,
    outlineColor: Color,
    inkWidth: Float
) {
    val path = Path()
    val rotRad = (rotationDeg - 90f) * PI / 180.0
    for (i in 0 until 10) {
        val r = if (i % 2 == 0) outerR else innerR
        val angle = rotRad + i * (PI / 5.0)
        val px = center.x + (cos(angle) * r).toFloat()
        val py = center.y + (sin(angle) * r).toFloat()
        if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
    }
    path.close()
    drawPath(path = path, color = fillColor)
    drawPath(
        path = path,
        color = outlineColor,
        style = Stroke(width = inkWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)
    )
}

private fun DrawScope.drawLavenderGhostCloak(
    center: Offset,
    baseR: Float,
    params: AvatarRenderParams,
    inkWidth: Float
) {
    val trailX = params.hemTrailX.dp.toPx() * 0.42f
    val sway1 = sin(params.hemSwayPhase) * baseR * 0.065f
    val sway2 = cos(params.hemSwayPhase * 1.15f) * baseR * 0.065f
    val droop = params.hemDroop * baseR * 0.14f

    val topY = center.y - baseR * 0.96f
    val hemY = center.y + baseR * 0.86f + droop
    val leftShoulderX = center.x - baseR * 0.84f
    val rightShoulderX = center.x + baseR * 0.84f
    val leftSkirtX = center.x - baseR * 1.02f + trailX
    val rightSkirtX = center.x + baseR * 1.02f + trailX

    val cloakPath = Path().apply {
        moveTo(center.x, topY)
        // Right domed hood flaring smoothly to flared skirt tip
        cubicTo(
            center.x + baseR * 0.68f, topY,
            rightShoulderX, center.y - baseR * 0.35f,
            rightSkirtX, hemY - baseR * 0.06f
        )
        // 4 wavy scalloped ripples across the bottom hem from right -> left
        cubicTo(
            center.x + baseR * 0.78f + trailX, hemY + baseR * 0.14f + sway1,
            center.x + baseR * 0.56f + trailX, hemY + baseR * 0.12f - sway2,
            center.x + baseR * 0.40f + trailX, hemY - baseR * 0.02f + sway1 * 0.5f
        )
        cubicTo(
            center.x + baseR * 0.24f + trailX, hemY + baseR * 0.16f - sway1,
            center.x + baseR * 0.08f + trailX, hemY + baseR * 0.18f + sway2,
            center.x - baseR * 0.06f + trailX, hemY + baseR * 0.05f
        )
        cubicTo(
            center.x - baseR * 0.22f + trailX, hemY + baseR * 0.17f - sway2,
            center.x - baseR * 0.40f + trailX, hemY + baseR * 0.14f + sway1,
            center.x - baseR * 0.56f + trailX, hemY + baseR * 0.01f
        )
        cubicTo(
            center.x - baseR * 0.74f + trailX, hemY + baseR * 0.16f + sway2,
            center.x - baseR * 0.94f + trailX, hemY + baseR * 0.06f,
            leftSkirtX, hemY - baseR * 0.06f
        )
        // Back up the left hood side to top dome
        cubicTo(
            leftShoulderX, center.y - baseR * 0.35f,
            center.x - baseR * 0.68f, topY,
            center.x, topY
        )
        close()
    }

    drawPath(path = cloakPath, color = WeeptchiPalette.HoodLavender)

    // Cooler underside fold along lower scalloped hem edge
    val undersidePath = Path().apply {
        moveTo(leftSkirtX + baseR * 0.08f, hemY - baseR * 0.08f)
        quadraticTo(
            center.x + trailX * 0.6f, hemY + baseR * 0.24f,
            rightSkirtX - baseR * 0.08f, hemY - baseR * 0.08f
        )
        quadraticTo(
            center.x + trailX * 0.6f, hemY - baseR * 0.04f,
            leftSkirtX + baseR * 0.08f, hemY - baseR * 0.08f
        )
        close()
    }
    drawPath(path = undersidePath, color = WeeptchiPalette.HoodUnderside.copy(alpha = 0.58f))

    // Thick dark navy rounded ink border
    drawPath(
        path = cloakPath,
        color = WeeptchiPalette.InkNavy,
        style = Stroke(width = inkWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)
    )
}

private fun DrawScope.drawWorriedEyebrows(
    faceCenter: Offset,
    browY: Float,
    baseR: Float,
    furrow: Float,
    inkWidth: Float
) {
    val innerLift = baseR * (0.04f + furrow * 0.03f)
    val leftBrow = Path().apply {
        moveTo(faceCenter.x - baseR * 0.38f, browY + innerLift)
        quadraticTo(
            faceCenter.x - baseR * 0.25f, browY - baseR * 0.03f,
            faceCenter.x - baseR * 0.14f, browY - innerLift * 0.6f
        )
    }
    val rightBrow = Path().apply {
        moveTo(faceCenter.x + baseR * 0.14f, browY - innerLift * 0.6f)
        quadraticTo(
            faceCenter.x + baseR * 0.25f, browY - baseR * 0.03f,
            faceCenter.x + baseR * 0.38f, browY + innerLift
        )
    }
    drawPath(leftBrow, color = WeeptchiPalette.InkNavy, style = Stroke(inkWidth, cap = StrokeCap.Round))
    drawPath(rightBrow, color = WeeptchiPalette.InkNavy, style = Stroke(inkWidth, cap = StrokeCap.Round))
}

private fun DrawScope.drawPienEye(
    center: Offset,
    radius: Float,
    params: AvatarRenderParams,
    inkWidth: Float
) {
    // Sparkling curved happy arc "^"
    if (params.happyEyeArc > 0.5f) {
        val arcPath = Path().apply {
            moveTo(center.x - radius * 0.85f, center.y + radius * 0.18f)
            quadraticTo(
                center.x, center.y - radius * 0.88f,
                center.x + radius * 0.85f, center.y + radius * 0.18f
            )
        }
        drawPath(
            path = arcPath,
            color = WeeptchiPalette.InkNavy,
            style = Stroke(width = inkWidth * 1.15f, cap = StrokeCap.Round)
        )
        return
    }

    // Closed peaceful eye (sleeping / mid-blink / yawn squeeze)
    if (params.eyeOpenness < 0.18f) {
        val closedPath = Path().apply {
            moveTo(center.x - radius * 0.84f, center.y)
            quadraticTo(
                center.x, center.y + radius * 0.42f,
                center.x + radius * 0.84f, center.y
            )
        }
        drawPath(
            path = closedPath,
            color = WeeptchiPalette.InkNavy,
            style = Stroke(width = inkWidth * 1.1f, cap = StrokeCap.Round)
        )
        return
    }

    // Large slightly rounded-teardrop dark navy "Pien" eye
    val lookOffset = Offset(params.eyeLookX * radius * 0.28f, params.eyeLookY * radius * 0.24f)
    val eyeW = radius * 2.02f
    val eyeH = radius * 2.12f * params.eyeOpenness.coerceIn(0.32f, 1.08f)
    val ec = center + lookOffset

    drawOval(
        color = WeeptchiPalette.InkNavy,
        topLeft = Offset(ec.x - eyeW / 2f, ec.y - eyeH / 2f),
        size = Size(eyeW, eyeH)
    )

    // Bottom rim glossy shimmer crescent for teary-eyed hopeful sheen
    drawArc(
        color = Color(0xFFB3E5FC).copy(alpha = 0.72f),
        startAngle = 22f,
        sweepAngle = 136f,
        useCenter = false,
        topLeft = Offset(ec.x - eyeW * 0.34f, ec.y - eyeH * 0.28f),
        size = Size(eyeW * 0.68f, eyeH * 0.66f),
        style = Stroke(width = (radius * 0.16f).coerceAtLeast(1.4f), cap = StrokeCap.Round)
    )

    // Main top-left large crisp white highlight circle
    drawCircle(
        color = Color.White,
        radius = radius * 0.38f,
        center = Offset(ec.x - radius * 0.28f, ec.y - radius * 0.24f)
    )

    // Secondary crisp white sparkle dot on right/mid side
    drawCircle(
        color = Color.White,
        radius = radius * 0.21f,
        center = Offset(ec.x + radius * 0.34f, ec.y + radius * 0.08f)
    )

    // Tiny pinpoint micro-sparkle top-right
    drawCircle(
        color = Color.White.copy(alpha = 0.9f),
        radius = radius * 0.10f,
        center = Offset(ec.x + radius * 0.30f, ec.y - radius * 0.42f)
    )
}

private fun DrawScope.drawAnimatedTears(
    faceCenter: Offset,
    eyeSpacing: Float,
    eyeY: Float,
    baseR: Float,
    alpha: Float,
    streamProgress: Float
) {
    for (side in listOf(-1f, 1f)) {
        val poolCenter = Offset(faceCenter.x + side * eyeSpacing, eyeY + baseR * 0.18f)
        drawOval(
            color = WeeptchiPalette.TearCyan.copy(alpha = 0.85f * alpha),
            topLeft = Offset(poolCenter.x - baseR * 0.11f, poolCenter.y),
            size = Size(baseR * 0.22f, baseR * 0.09f)
        )
        val dropY = eyeY + baseR * 0.22f + streamProgress * baseR * 0.32f
        val dropCenter = Offset(faceCenter.x + side * (eyeSpacing + baseR * 0.08f), dropY)
        val dropAlpha = ((1f - streamProgress) * alpha).coerceIn(0f, 1f)
        drawCircle(
            color = WeeptchiPalette.TearCyan.copy(alpha = dropAlpha),
            radius = baseR * 0.075f,
            center = dropCenter
        )
    }
}

private fun DrawScope.drawWeeptchiMouth(
    mouthCenter: Offset,
    mouthW: Float,
    params: AvatarRenderParams,
    inkWidth: Float
) {
    if (params.mouthOpenness > 0.14f) {
        val h = mouthW * (0.36f + 0.52f * params.mouthOpenness)
        val topLeft = Offset(mouthCenter.x - mouthW * 0.52f, mouthCenter.y - h * 0.30f)
        val dPath = Path().apply {
            moveTo(topLeft.x, topLeft.y)
            lineTo(topLeft.x + mouthW * 1.04f, topLeft.y)
            cubicTo(
                topLeft.x + mouthW * 1.04f, topLeft.y + h * 1.15f,
                topLeft.x, topLeft.y + h * 1.15f,
                topLeft.x, topLeft.y
            )
            close()
        }
        drawPath(path = dPath, color = WeeptchiPalette.InkNavy)
        if (params.tongueVisible > 0.25f) {
            drawOval(
                color = WeeptchiPalette.TongueCoral.copy(alpha = params.tongueVisible),
                topLeft = Offset(mouthCenter.x - mouthW * 0.28f, topLeft.y + h * 0.38f),
                size = Size(mouthW * 0.56f, h * 0.44f)
            )
        }
        return
    }

    val curve = mouthW * 0.40f * params.mouthSmile
    val linePath = Path().apply {
        moveTo(mouthCenter.x - mouthW * 0.44f, mouthCenter.y)
        quadraticTo(mouthCenter.x, mouthCenter.y + curve, mouthCenter.x + mouthW * 0.44f, mouthCenter.y)
    }
    drawPath(
        path = linePath,
        color = WeeptchiPalette.InkNavy,
        style = Stroke(width = inkWidth, cap = StrokeCap.Round)
    )
}

private fun DrawScope.drawStubbyArm(
    shoulder: Offset,
    baseR: Float,
    isRight: Boolean,
    angleDeg: Float,
    inkWidth: Float
) {
    val dir = if (isRight) 1f else -1f
    rotate(degrees = angleDeg, pivot = shoulder) {
        val armPath = Path().apply {
            // Stubby rounded lavender mitten curling inward toward cheeks
            moveTo(shoulder.x - dir * baseR * 0.08f, shoulder.y + baseR * 0.14f)
            cubicTo(
                shoulder.x - dir * baseR * 0.26f, shoulder.y - baseR * 0.18f,
                shoulder.x - dir * baseR * 0.10f, shoulder.y - baseR * 0.30f,
                shoulder.x + dir * baseR * 0.06f, shoulder.y - baseR * 0.05f
            )
            cubicTo(
                shoulder.x + dir * baseR * 0.14f, shoulder.y + baseR * 0.10f,
                shoulder.x + dir * baseR * 0.04f, shoulder.y + baseR * 0.20f,
                shoulder.x - dir * baseR * 0.08f, shoulder.y + baseR * 0.14f
            )
        }
        drawPath(path = armPath, color = WeeptchiPalette.HoodLavender)
        drawPath(
            path = armPath,
            color = WeeptchiPalette.InkNavy,
            style = Stroke(width = inkWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

private fun DrawScope.drawTootCloud(
    center: Offset,
    baseR: Float,
    progress: Float,
    alpha: Float,
    inkWidth: Float
) {
    val puffPos = Offset(
        center.x - baseR * (0.72f + progress * 0.55f),
        center.y + baseR * (0.68f - progress * 0.18f)
    )
    val r = baseR * (0.16f + progress * 0.14f)
    for ((dx, dy, scaleR) in listOf(Triple(-r * 0.5f, 0f, 0.72f), Triple(r * 0.2f, -r * 0.25f, 0.9f), Triple(r * 0.65f, r * 0.1f, 0.65f))) {
        val pos = Offset(puffPos.x + dx, puffPos.y + dy)
        drawCircle(color = WeeptchiPalette.TootGreen.copy(alpha = alpha), radius = r * scaleR, center = pos)
        drawCircle(
            color = WeeptchiPalette.InkNavy.copy(alpha = alpha * 0.65f),
            radius = r * scaleR,
            center = pos,
            style = Stroke(width = inkWidth * 0.7f)
        )
    }
}

private fun DrawScope.drawDevitchiHorns(
    hoodTopCenter: Offset,
    baseR: Float,
    alpha: Float,
    inkWidth: Float
) {
    for (side in listOf(-1f, 1f)) {
        val hBase = Offset(hoodTopCenter.x + side * baseR * 0.34f, hoodTopCenter.y + baseR * 0.08f)
        val hornPath = Path().apply {
            moveTo(hBase.x - side * baseR * 0.08f, hBase.y)
            lineTo(hBase.x + side * baseR * 0.14f, hBase.y - baseR * 0.24f)
            lineTo(hBase.x + side * baseR * 0.10f, hBase.y + baseR * 0.03f)
            close()
        }
        drawPath(path = hornPath, color = WeeptchiPalette.DevitchiPurple.copy(alpha = alpha))
        drawPath(
            path = hornPath,
            color = WeeptchiPalette.InkNavy.copy(alpha = alpha),
            style = Stroke(width = inkWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

private fun DrawScope.drawSnackPastry(
    handPos: Offset,
    baseR: Float,
    progress: Float,
    inkWidth: Float
) {
    val biteScale = (1f - progress * 0.55f).coerceIn(0.35f, 1f)
    val pr = baseR * 0.17f * biteScale
    drawCircle(color = WeeptchiPalette.SnackCrust, radius = pr, center = handPos)
    drawCircle(color = WeeptchiPalette.SnackPink, radius = pr * 0.58f, center = handPos)
    drawCircle(color = WeeptchiPalette.InkNavy, radius = pr, center = handPos, style = Stroke(inkWidth))
}

private fun DrawScope.drawSweatDrop(
    pos: Offset,
    baseR: Float,
    alpha: Float,
    inkWidth: Float
) {
    val r = baseR * 0.09f
    val path = Path().apply {
        moveTo(pos.x, pos.y - r * 1.4f)
        cubicTo(pos.x + r * 1.1f, pos.y + r * 0.2f, pos.x + r * 0.9f, pos.y + r * 1.2f, pos.x, pos.y + r * 1.2f)
        cubicTo(pos.x - r * 0.9f, pos.y + r * 1.2f, pos.x - r * 1.1f, pos.y + r * 0.2f, pos.x, pos.y - r * 1.4f)
    }
    drawPath(path = path, color = WeeptchiPalette.TearCyan.copy(alpha = alpha))
    drawPath(path = path, color = WeeptchiPalette.InkNavy.copy(alpha = alpha), style = Stroke(inkWidth))
}

private fun DrawScope.drawFloatingEffects(
    center: Offset,
    baseR: Float,
    params: AvatarRenderParams,
    textMeasurer: TextMeasurer,
    inkWidth: Float
) {
    // Thinking orbital dots around star
    if (params.expression == AvatarExpression.THINKING) {
        val phase = params.thoughtProgress
        for (i in 0..2) {
            val dotAlpha = (0.35f + 0.65f * ((phase * 3f - i).coerceIn(0f, 1f)))
            val r = baseR * (0.045f + i * 0.018f)
            val dotPos = Offset(
                center.x + baseR * (0.64f + i * 0.19f),
                center.y - baseR * (0.98f + i * 0.19f)
            )
            drawCircle(color = Color.White.copy(alpha = dotAlpha), radius = r, center = dotPos)
            drawCircle(color = WeeptchiPalette.InkNavy.copy(alpha = dotAlpha), radius = r, center = dotPos, style = Stroke(inkWidth * 0.55f))
        }
    }

    // Happy / Charging / Unlock Burst miniature stars & hearts
    if (params.burstAlpha > 0.06f) {
        val orbit = params.burstProgress * 2f * PI.toFloat()
        for (i in 0..3) {
            val a = orbit + i * (PI.toFloat() / 2f)
            val pos = Offset(
                center.x + cos(a) * baseR * 1.18f,
                center.y - baseR * 0.25f + sin(a) * baseR * 0.85f
            )
            drawFivePointStar(
                center = pos,
                outerR = baseR * 0.10f,
                innerR = baseR * 0.045f,
                rotationDeg = (a * 180f / PI.toFloat()),
                fillColor = if (i % 2 == 0) WeeptchiPalette.StarYellow.copy(alpha = params.burstAlpha) else WeeptchiPalette.CheekBlush.copy(alpha = params.burstAlpha),
                outlineColor = WeeptchiPalette.InkNavy.copy(alpha = params.burstAlpha),
                inkWidth = inkWidth * 0.45f
            )
        }
    }

    // Dizzy stars on 4th+ rapid tap
    if (params.dizzyAlpha > 0.08f) {
        val spinAngle = params.spinDegrees * PI.toFloat() / 180f
        for (i in 0..2) {
            val a = spinAngle + i * (2f * PI.toFloat() / 3f)
            val p = Offset(center.x + cos(a) * baseR * 0.65f, center.y - baseR * 1.12f + sin(a) * baseR * 0.14f)
            drawFivePointStar(
                center = p,
                outerR = baseR * 0.09f,
                innerR = baseR * 0.04f,
                rotationDeg = 0f,
                fillColor = WeeptchiPalette.StarYellow,
                outlineColor = WeeptchiPalette.InkNavy,
                inkWidth = inkWidth * 0.45f
            )
        }
    }

    // Confused "?" mark
    if (params.confusedMarkAlpha > 0.1f) {
        val layout = textMeasurer.measure(
            text = "?",
            style = TextStyle(
                color = WeeptchiPalette.InkNavy.copy(alpha = params.confusedMarkAlpha),
                fontSize = 15.sp,
                fontWeight = FontWeight.ExtraBold
            )
        )
        drawText(
            textLayoutResult = layout,
            topLeft = Offset(center.x + baseR * 0.72f, center.y - baseR * 1.24f)
        )
    }

    // Music note for MINI_SINGER
    if (params.musicNoteAlpha > 0.08f) {
        val layout = textMeasurer.measure(
            text = "♪",
            style = TextStyle(
                color = WeeptchiPalette.InkNavy.copy(alpha = params.musicNoteAlpha),
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold
            )
        )
        drawText(
            textLayoutResult = layout,
            topLeft = Offset(center.x + baseR * 0.74f, center.y - baseR * 0.96f)
        )
    }

    // Sleeping floating "Zzz"
    if (params.expression == AvatarExpression.SLEEPING || params.activeSkit == LockScreenSkit.BEDTIME_MODE) {
        val drift = params.sleepZProgress
        val zAlpha = (if (drift < 0.8f) 1f else (1f - drift) * 5f).coerceIn(0f, 1f)
        val layout = textMeasurer.measure(
            text = "Zzz",
            style = TextStyle(
                color = WeeptchiPalette.InkNavy.copy(alpha = zAlpha),
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )
        )
        translate(left = 0f, top = -drift * 10.dp.toPx()) {
            drawText(
                textLayoutResult = layout,
                topLeft = Offset(center.x + baseR * 0.65f, center.y - baseR * 1.05f)
            )
        }
    }

    // Attention "!" badge
    if (params.expression == AvatarExpression.ATTENTION) {
        val badgeCenter = Offset(center.x + baseR * 0.86f, center.y - baseR * 0.82f)
        val badgeR = baseR * 0.18f
        drawCircle(color = Color(0xFFFFCA28), radius = badgeR, center = badgeCenter)
        drawCircle(color = WeeptchiPalette.InkNavy, radius = badgeR, center = badgeCenter, style = Stroke(inkWidth * 0.75f))
        val layout = textMeasurer.measure(
            text = "!",
            style = TextStyle(color = WeeptchiPalette.InkNavy, fontSize = 11.sp, fontWeight = FontWeight.Black)
        )
        drawText(
            textLayoutResult = layout,
            topLeft = Offset(badgeCenter.x - layout.size.width / 2f, badgeCenter.y - layout.size.height / 2f)
        )
    }
}

@Preview(name = "Weeptchi Idle & Cheerful", widthDp = 120, heightDp = 120)
@Composable
private fun PreviewWeeptchiIdle() {
    TamagotchiCharacter(
        params = rememberAvatarRenderParams(
            expression = AvatarExpression.IDLE,
            petStats = PetStats(mood = 90, energy = 85),
            isMotionPaused = true
        ),
        modifier = Modifier.size(110.dp)
    )
}

@Preview(name = "Weeptchi Pien Sad & Tears", widthDp = 120, heightDp = 120)
@Composable
private fun PreviewWeeptchiSad() {
    TamagotchiCharacter(
        params = rememberAvatarRenderParams(
            expression = AvatarExpression.SAD,
            petStats = PetStats(mood = 35, energy = 40),
            isMotionPaused = true
        ),
        modifier = Modifier.size(110.dp)
    )
}

@Preview(name = "Weeptchi Happy Star Burst", widthDp = 120, heightDp = 120)
@Composable
private fun PreviewWeeptchiHappy() {
    TamagotchiCharacter(
        params = rememberAvatarRenderParams(
            expression = AvatarExpression.HAPPY,
            petStats = PetStats(mood = 98, energy = 88),
            isMotionPaused = true
        ),
        modifier = Modifier.size(110.dp)
    )
}

@Preview(name = "Weeptchi Attention", widthDp = 120, heightDp = 120)
@Composable
private fun PreviewWeeptchiAttention() {
    TamagotchiCharacter(
        params = rememberAvatarRenderParams(
            expression = AvatarExpression.ATTENTION,
            petStats = PetStats(),
            isMotionPaused = true
        ),
        modifier = Modifier.size(110.dp)
    )
}

@Preview(name = "Weeptchi Cheeky Toot Quirk", widthDp = 120, heightDp = 120)
@Composable
private fun PreviewWeeptchiTootQuirk() {
    TamagotchiCharacter(
        params = rememberAvatarRenderParams(
            expression = AvatarExpression.IDLE,
            petStats = PetStats(mood = 80, energy = 80),
            previewQuirkOverride = IdleQuirk.CHEEKY_TOOT,
            isMotionPaused = true
        ),
        modifier = Modifier.size(110.dp)
    )
}

@Preview(name = "Weeptchi Snack & Mini Singer", widthDp = 120, heightDp = 120)
@Composable
private fun PreviewWeeptchiSnack() {
    TamagotchiCharacter(
        params = rememberAvatarRenderParams(
            expression = AvatarExpression.IDLE,
            petStats = PetStats(mood = 90, energy = 85),
            previewQuirkOverride = IdleQuirk.SNACK_BREAK,
            isMotionPaused = true
        ),
        modifier = Modifier.size(110.dp)
    )
}

@Preview(name = "Weeptchi Mini Singer", widthDp = 120, heightDp = 120)
@Composable
private fun PreviewWeeptchiSinger() {
    TamagotchiCharacter(
        params = rememberAvatarRenderParams(
            expression = AvatarExpression.IDLE,
            petStats = PetStats(mood = 90, energy = 85),
            previewQuirkOverride = IdleQuirk.MINI_SINGER,
            isMotionPaused = true
        ),
        modifier = Modifier.size(110.dp)
    )
}

@Preview(name = "Weeptchi Lock Screen Plea", widthDp = 160, heightDp = 160)
@Composable
private fun PreviewWeeptchiLockPlea() {
    TamagotchiCharacter(
        params = rememberAvatarRenderParams(
            expression = AvatarExpression.IDLE,
            petStats = PetStats(mood = 70, energy = 70),
            activeSkit = LockScreenSkit.DRAMATIC_PIEN_PLEA,
            isMotionPaused = true
        ),
        modifier = Modifier.size(150.dp)
    )
}

@Preview(name = "Weeptchi Lock Charging & Bedtime", widthDp = 160, heightDp = 160)
@Composable
private fun PreviewWeeptchiLockBedtime() {
    TamagotchiCharacter(
        params = rememberAvatarRenderParams(
            expression = AvatarExpression.SLEEPING,
            petStats = PetStats(mood = 75, energy = 40),
            activeSkit = LockScreenSkit.BEDTIME_MODE,
            isMotionPaused = true
        ),
        modifier = Modifier.size(150.dp)
    )
}
