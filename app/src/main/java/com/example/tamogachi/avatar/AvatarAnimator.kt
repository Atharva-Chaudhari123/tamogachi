package com.example.tamogachi.avatar

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.example.tamogachi.agent.pet.PetStats
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds

/**
 * Produces smooth, battery-friendly [AvatarRenderParams] for [expression] and [petStats].
 *
 * When [expression] is [AvatarExpression.TALKING], [speechAudioLevel] (from live 24 kHz PCM)
 * and [speechWordPulse] modulate mouth openness smoothly in real time.
 */
@Composable
fun rememberAvatarRenderParams(
    expression: AvatarExpression,
    petStats: PetStats,
    speechWordPulse: Int = 0,
    speechAudioLevel: Float = 0f
): AvatarRenderParams {
    val transition = rememberInfiniteTransition(label = "avatar_cycle")

    val cycle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "master_cycle"
    )

    val fastCycle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 520, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "fast_cycle"
    )

    var blinkFactor by remember { mutableFloatStateOf(1f) }
    LaunchedEffect(expression) {
        if (expression == AvatarExpression.SLEEPING) {
            blinkFactor = 0f
            return@LaunchedEffect
        }
        blinkFactor = 1f
        while (true) {
            val waitMs = Random.nextLong(2400L, 4800L)
            delay(waitMs.milliseconds)
            blinkFactor = 0.08f
            delay(110.milliseconds)
            blinkFactor = 1f
        }
    }

    val twoPi = (2.0 * PI).toFloat()
    val waveSlow = sin(cycle * twoPi)

    val targetBreath = when (expression) {
        AvatarExpression.SLEEPING -> 1f + 0.035f * waveSlow
        AvatarExpression.IDLE -> 1f + (if (petStats.isTired) 0.028f else 0.022f) * waveSlow
        AvatarExpression.LISTENING -> 1f + 0.042f * fastCycle
        AvatarExpression.WORKING -> 1f + 0.03f * sin(fastCycle * twoPi)
        AvatarExpression.ATTENTION -> 1f + 0.055f * fastCycle
        else -> 1f + 0.02f * waveSlow
    }

    val targetBob = when (expression) {
        AvatarExpression.IDLE -> if (petStats.isTired) 1.5f * waveSlow else 2.5f * waveSlow
        AvatarExpression.LISTENING -> -1.8f
        AvatarExpression.WORKING -> 2.8f * sin(cycle * twoPi * 2f)
        AvatarExpression.THINKING -> 2.0f * waveSlow
        AvatarExpression.SLEEPING -> 1.2f * waveSlow
        AvatarExpression.SAD -> 1.0f * waveSlow
        else -> 1.8f * waveSlow
    }

    val targetBounce = when (expression) {
        AvatarExpression.HAPPY -> -7.5f * abs(sin(fastCycle * PI.toFloat()))
        AvatarExpression.ATTENTION -> -5.0f * fastCycle
        else -> 0f
    }

    val targetTilt = when (expression) {
        AvatarExpression.CONFUSED -> -11f
        AvatarExpression.THINKING -> 5f
        AvatarExpression.LISTENING -> 4f
        AvatarExpression.WORKING -> 4f * waveSlow
        AvatarExpression.ATTENTION -> 6f * (fastCycle * 2f - 1f)
        else -> 0f
    }

    val targetLookX = when (expression) {
        AvatarExpression.THINKING -> 0.55f
        AvatarExpression.WORKING -> 0.45f * waveSlow
        AvatarExpression.CONFUSED -> -0.25f
        else -> 0f
    }

    val targetLookY = when (expression) {
        AvatarExpression.THINKING -> -0.55f
        AvatarExpression.SAD -> 0.35f
        else -> 0f
    }

    val baseOpenness = when (expression) {
        AvatarExpression.SLEEPING -> 0f
        AvatarExpression.HAPPY -> 0.1f
        AvatarExpression.SAD -> 0.65f
        AvatarExpression.LISTENING -> 1.0f
        AvatarExpression.IDLE -> if (petStats.isTired) 0.58f else 1f
        else -> 1f
    } * blinkFactor

    val targetLeftScale = if (expression == AvatarExpression.CONFUSED) 1.18f else 1f
    val targetRightScale = if (expression == AvatarExpression.CONFUSED) 0.78f else 1f

    // When talking, synchronize mouth openness directly to 24 kHz PCM audio RMS when available,
    // blended with speechWordPulse / fastCycle motion for expressive animation.
    val targetMouthOpen = when (expression) {
        AvatarExpression.TALKING -> {
            if (speechAudioLevel > 0.005f) {
                (0.18f + speechAudioLevel * 3.2f).coerceIn(0.20f, 0.98f)
            } else {
                val pulseBoost = if (speechWordPulse % 2 == 0) 0.85f else 0.38f
                val basePulse = 0.28f + 0.58f * fastCycle
                (basePulse * 0.55f + pulseBoost * 0.45f).coerceIn(0.22f, 0.98f)
            }
        }
        AvatarExpression.HAPPY -> 0.45f
        AvatarExpression.ATTENTION -> 0.35f + 0.35f * fastCycle
        AvatarExpression.WORKING -> 0.15f
        else -> 0f
    }

    val targetMouthSmile = when (expression) {
        AvatarExpression.HAPPY -> 1f
        AvatarExpression.SAD -> -0.9f
        AvatarExpression.CONFUSED -> -0.25f
        AvatarExpression.ATTENTION -> -0.15f
        AvatarExpression.IDLE -> when {
            petStats.isBored || petStats.isTired -> -0.25f
            petStats.mood >= 75 -> 0.65f
            else -> 0.35f
        }
        else -> 0.25f
    }

    val springSpec = spring<Float>(stiffness = Spring.StiffnessMediumLow)
    val smoothBreath by animateFloatAsState(targetBreath, tween(160), label = "breath")
    val smoothBob by animateFloatAsState(targetBob, tween(160), label = "bob")
    val smoothBounce by animateFloatAsState(targetBounce, tween(140), label = "bounce")
    val smoothTilt by animateFloatAsState(targetTilt, springSpec, label = "tilt")
    val smoothLookX by animateFloatAsState(targetLookX, springSpec, label = "lookX")
    val smoothLookY by animateFloatAsState(targetLookY, springSpec, label = "lookY")
    val smoothOpen by animateFloatAsState(baseOpenness, tween(90), label = "eyeOpen")
    val smoothLeftScale by animateFloatAsState(targetLeftScale, springSpec, label = "leftScale")
    val smoothRightScale by animateFloatAsState(targetRightScale, springSpec, label = "rightScale")
    val smoothHappyArc by animateFloatAsState(
        if (expression == AvatarExpression.HAPPY) 1f else 0f,
        springSpec,
        label = "happyArc"
    )
    val smoothSadDroop by animateFloatAsState(
        if (expression == AvatarExpression.SAD || (expression == AvatarExpression.IDLE && petStats.isTired)) 1f else 0f,
        springSpec,
        label = "sadDroop"
    )
    val smoothMouthOpen by animateFloatAsState(targetMouthOpen, tween(70), label = "mouthOpen")
    val smoothMouthSmile by animateFloatAsState(targetMouthSmile, springSpec, label = "mouthSmile")
    val smoothTear by animateFloatAsState(
        if (expression == AvatarExpression.SAD) 1f else 0f,
        tween(350),
        label = "tear"
    )
    val smoothConfusedMark by animateFloatAsState(
        if (expression == AvatarExpression.CONFUSED) 1f else 0f,
        tween(250),
        label = "confusedMark"
    )
    val smoothAttention by animateFloatAsState(
        if (expression == AvatarExpression.ATTENTION) fastCycle else 0f,
        tween(120),
        label = "attention"
    )
    val smoothListening by animateFloatAsState(
        if (expression == AvatarExpression.LISTENING) fastCycle else 0f,
        tween(120),
        label = "listening"
    )

    return AvatarRenderParams(
        expression = expression,
        breathScale = smoothBreath,
        bobOffsetDp = smoothBob,
        bounceOffsetDp = smoothBounce,
        headTiltDeg = smoothTilt,
        eyeLookX = smoothLookX,
        eyeLookY = smoothLookY,
        eyeOpenness = smoothOpen,
        leftEyeScale = smoothLeftScale,
        rightEyeScale = smoothRightScale,
        happyEyeArc = smoothHappyArc,
        sadDroop = smoothSadDroop,
        mouthOpenness = smoothMouthOpen,
        mouthSmile = smoothMouthSmile,
        tearAlpha = smoothTear,
        thoughtProgress = if (expression == AvatarExpression.THINKING) cycle else 0f,
        sleepZProgress = if (expression == AvatarExpression.SLEEPING) cycle else 0f,
        confusedMarkAlpha = smoothConfusedMark,
        attentionPulse = smoothAttention,
        listeningPulse = smoothListening,
        isTired = petStats.isTired,
        isBored = petStats.isBored
    )
}
