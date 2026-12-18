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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.example.tamogachi.agent.pet.PetStats
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds

/**
 * Produces smooth, spring-physics-blended [AvatarRenderParams] driving Weeptchi across:
 * - Core Live & Task expressions
 * - Weighted [IdleQuirk] easter eggs / mini-skits
 * - [LockScreenSkit] showcase choreographies
 * - Tactile drag velocity inertia, edge snap squish, and rapid-tap escalation
 */
@Composable
fun rememberAvatarRenderParams(
    expression: AvatarExpression,
    petStats: PetStats,
    taskGoal: String = "",
    taskActive: Boolean = false,
    animationRequest: PetAnimationRequest? = null,
    speechWordPulse: Int = 0,
    speechAudioLevel: Float = 0f,
    dragVelocityX: Float = 0f,
    dragVelocityY: Float = 0f,
    edgeSnapPulse: Int = 0,
    tapCountPulse: Int = 0,
    tapEscalationCount: Int = 0,
    activeSkit: LockScreenSkit? = null,
    previewQuirkOverride: IdleQuirk? = null,
    isMotionPaused: Boolean = false,
    onIdleQuirkStarted: ((IdleQuirk) -> Unit)? = null
): AvatarRenderParams {
    val transition = rememberInfiniteTransition(label = "weeptchi_cycle")

    val rawCycle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2_600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "master_cycle"
    )
    val rawFastCycle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 520, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "fast_cycle"
    )

    val cycle = if (isMotionPaused) 0f else rawCycle
    val fastCycle = if (isMotionPaused) 0f else rawFastCycle

    var activeAnimation by remember { mutableStateOf<PetAnimation?>(null) }
    var animationProgress by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(animationRequest?.requestId, isMotionPaused) {
        val request = animationRequest ?: return@LaunchedEffect
        if (isMotionPaused) return@LaunchedEffect
        activeAnimation = request.animation
        animationProgress = 0f
        val durationMs = when (request.animation) {
            PetAnimation.DANCE -> 2_800L
            PetAnimation.SEARCH -> 3_200L
            PetAnimation.FLY -> 1_500L
        }
        val startedAt = System.currentTimeMillis()
        while (System.currentTimeMillis() - startedAt < durationMs) {
            animationProgress = ((System.currentTimeMillis() - startedAt).toFloat() / durationMs).coerceIn(0f, 1f)
            delay(16.milliseconds)
        }
        animationProgress = 1f
        activeAnimation = null
    }

    // Natural blinks paused during screen-off or SLEEPING.
    var blinkFactor by remember { mutableFloatStateOf(1f) }
    LaunchedEffect(expression, isMotionPaused, activeSkit) {
        if (isMotionPaused || expression == AvatarExpression.SLEEPING || activeSkit == LockScreenSkit.BEDTIME_MODE) {
            blinkFactor = if (expression == AvatarExpression.SLEEPING) 0f else 0.72f
            return@LaunchedEffect
        }
        blinkFactor = 1f
        while (true) {
            val waitMs = Random.nextLong(2_200L, 4_600L)
            delay(waitMs.milliseconds)
            blinkFactor = 0.06f
            delay(105.milliseconds)
            blinkFactor = 1f
            if (Random.nextFloat() < 0.25f) {
                delay(115.milliseconds)
                blinkFactor = 0.08f
                delay(95.milliseconds)
                blinkFactor = 1f
            }
        }
    }

    // Track how long SAD has been active so after ~1.5s Weeptchi wipes tears & nods bravely.
    var sadElapsedMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(expression, isMotionPaused) {
        sadElapsedMs = 0L
        if (expression == AvatarExpression.SAD && !isMotionPaused) {
            val started = System.currentTimeMillis()
            while (sadElapsedMs < 3_000L) {
                delay(80.milliseconds)
                sadElapsedMs = System.currentTimeMillis() - started
            }
        }
    }

    // Edge-snap squish impulse
    var snapSquishTarget by remember { mutableFloatStateOf(1f) }
    LaunchedEffect(edgeSnapPulse) {
        if (edgeSnapPulse > 0 && !isMotionPaused) {
            snapSquishTarget = 0.78f
            delay(120.milliseconds)
            snapSquishTarget = 1.09f
            delay(110.milliseconds)
            snapSquishTarget = 1f
        }
    }

    // Rapid tap reaction timer (clears cleanly after ~1.8s)
    var activeTapTier by remember { mutableIntStateOf(0) }
    LaunchedEffect(tapCountPulse) {
        if (tapCountPulse > 0 && !isMotionPaused) {
            activeTapTier = tapEscalationCount.coerceAtLeast(1)
            delay(if (activeTapTier >= 4) 2_100.milliseconds else 1_350.milliseconds)
            activeTapTier = 0
        }
    }

    // Weighted Idle Quirk Director (runs ONLY when calm in IDLE & not locked/paused)
    var scheduledQuirk by remember { mutableStateOf<IdleQuirk?>(null) }
    var quirkProgress by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(expression, activeSkit, previewQuirkOverride, isMotionPaused) {
        if (isMotionPaused || activeSkit != null) {
            scheduledQuirk = null
            quirkProgress = 0f
            return@LaunchedEffect
        }
        if (previewQuirkOverride != null) {
            scheduledQuirk = previewQuirkOverride
            while (true) {
                val steps = 24
                for (i in 0..steps) {
                    quirkProgress = i.toFloat() / steps.toFloat()
                    delay((previewQuirkOverride.durationMs / steps).milliseconds)
                }
                delay(600.milliseconds)
            }
        }
        if (expression != AvatarExpression.IDLE) {
            scheduledQuirk = null
            quirkProgress = 0f
            return@LaunchedEffect
        }
        var lastQuirk: IdleQuirk? = null
        while (true) {
            scheduledQuirk = null
            quirkProgress = 0f
            val restMs = IdleQuirkScheduler.nextRestIntervalMs(petStats)
            delay(restMs.milliseconds)
            val chosen = IdleQuirkScheduler.pickQuirk(petStats, lastQuirk)
            lastQuirk = chosen
            scheduledQuirk = chosen
            onIdleQuirkStarted?.invoke(chosen)
            val steps = 28
            val stepDelay = (chosen.durationMs / steps).coerceAtLeast(25L)
            for (i in 0..steps) {
                quirkProgress = i.toFloat() / steps.toFloat()
                delay(stepDelay.milliseconds)
            }
        }
    }

    val effectiveQuirk = previewQuirkOverride ?: if (expression == AvatarExpression.IDLE && activeSkit == null) {
        scheduledQuirk
    } else {
        null
    }

    // Skit looping progress when lock screen showcase skit is active
    var skitProgress by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(activeSkit, isMotionPaused) {
        if (activeSkit == null || isMotionPaused) {
            skitProgress = 0f
            return@LaunchedEffect
        }
        val started = System.currentTimeMillis()
        while (true) {
            val elapsed = (System.currentTimeMillis() - started)
            skitProgress = ((elapsed % 2_800L) / 2_800f)
            delay(32.milliseconds)
        }
    }

    val twoPi = (2.0 * PI).toFloat()
    val waveSlow = sin(cycle * twoPi)
    val figure8X = sin(cycle * twoPi)
    val figure8Y = sin(cycle * twoPi * 2f)

    // --- Base kinematics from Expression ---
    var targetBreath = when (expression) {
        AvatarExpression.SLEEPING -> 1f + 0.040f * waveSlow
        AvatarExpression.IDLE -> 1f + (if (petStats.isTired) 0.032f else 0.024f) * waveSlow
        AvatarExpression.LISTENING -> 1f + 0.044f * fastCycle
        AvatarExpression.WORKING -> 1f + 0.04f * sin(fastCycle * twoPi)
        AvatarExpression.ATTENTION -> 1f + 0.06f * fastCycle
        AvatarExpression.HAPPY -> 1f + 0.055f * cos(fastCycle * twoPi)
        AvatarExpression.TALKING -> 1f + (0.02f + speechAudioLevel.coerceIn(0f, 1f) * 0.09f)
        else -> 1f + 0.022f * waveSlow
    }
    var targetBob = when (expression) {
        AvatarExpression.IDLE -> if (petStats.isTired) 1.6f * waveSlow else 2.8f * figure8Y
        AvatarExpression.LISTENING -> -2.2f
        AvatarExpression.WORKING -> 2.6f * abs(sin(cycle * twoPi * 2.5f))
        AvatarExpression.THINKING -> 2.2f * waveSlow
        AvatarExpression.SLEEPING -> 1.1f * waveSlow
        AvatarExpression.SAD -> 2.0f
        else -> 1.8f * waveSlow
    }
    var targetBounce = when (expression) {
        AvatarExpression.HAPPY -> -9.5f * abs(sin(fastCycle * PI.toFloat()))
        AvatarExpression.ATTENTION -> -6.0f * fastCycle
        AvatarExpression.WORKING -> -3.2f * abs(sin(fastCycle * PI.toFloat()))
        else -> 0f
    }
    var targetTilt = when (expression) {
        AvatarExpression.CONFUSED -> -14f
        AvatarExpression.THINKING -> 8f
        AvatarExpression.LISTENING -> 4f
        AvatarExpression.WORKING -> 4.5f * waveSlow
        AvatarExpression.ATTENTION -> 5.5f * (fastCycle * 2f - 1f)
        else -> if (expression == AvatarExpression.IDLE) 2.2f * figure8X else 0f
    }
    var targetLookX = when (expression) {
        AvatarExpression.THINKING -> 0.58f
        AvatarExpression.WORKING -> 0.35f * waveSlow
        AvatarExpression.CONFUSED -> -0.32f
        AvatarExpression.IDLE -> 0.14f * figure8X
        else -> 0f
    }
    var targetLookY = when (expression) {
        AvatarExpression.THINKING -> -0.58f
        AvatarExpression.SAD -> 0.36f
        else -> 0f
    }
    var baseOpenness = when (expression) {
        AvatarExpression.SLEEPING -> 0f
        AvatarExpression.HAPPY -> 0.12f
        AvatarExpression.SAD -> if (sadElapsedMs in 1550L..2350L) 0.25f else 0.78f
        AvatarExpression.LISTENING -> 1.05f
        AvatarExpression.ATTENTION -> 1.08f
        AvatarExpression.IDLE -> if (petStats.isTired) 0.62f else 1f
        else -> 1f
    } * blinkFactor

    var targetLeftEyeScale = if (expression == AvatarExpression.CONFUSED) 1.20f else 1f
    var targetRightEyeScale = if (expression == AvatarExpression.CONFUSED) 0.76f else 1f

    var targetMouthOpen = when (expression) {
        AvatarExpression.TALKING -> {
            if (speechAudioLevel > 0.005f) {
                (0.20f + speechAudioLevel * 3.3f).coerceIn(0.22f, 0.98f)
            } else {
                val pulseBoost = if (speechWordPulse % 2 == 0) 0.85f else 0.36f
                (0.30f + 0.55f * fastCycle) * 0.55f + pulseBoost * 0.45f
            }
        }
        AvatarExpression.HAPPY -> 0.55f
        AvatarExpression.ATTENTION -> 0.38f + 0.32f * fastCycle
        AvatarExpression.WORKING -> 0.18f
        AvatarExpression.IDLE -> if (!petStats.isTired && !petStats.isBored) 0.36f else 0f
        else -> 0f
    }
    var targetMouthSmile = when (expression) {
        AvatarExpression.HAPPY -> 1f
        AvatarExpression.SAD -> -0.92f
        AvatarExpression.CONFUSED -> -0.30f
        AvatarExpression.ATTENTION -> -0.15f
        AvatarExpression.IDLE -> when {
            petStats.isBored || petStats.isTired -> -0.22f
            petStats.mood >= 75 -> 0.82f
            else -> 0.58f
        }
        else -> 0.45f
    }

    var targetWingAngle = when (expression) {
        AvatarExpression.IDLE -> 8f * waveSlow
        AvatarExpression.LISTENING -> -10f + 3f * fastCycle
        AvatarExpression.THINKING -> 5f * waveSlow
        AvatarExpression.WORKING -> 22f * sin(cycle * twoPi * 3.5f)
        AvatarExpression.HAPPY -> 26f * sin(cycle * twoPi * 4f)
        AvatarExpression.ATTENTION -> 24f * (fastCycle * 2f - 1f)
        AvatarExpression.SAD -> -14f
        AvatarExpression.SLEEPING -> -8f + 2f * waveSlow
        else -> 12f * waveSlow
    }
    var targetLeftArmAngle = when (expression) {
        AvatarExpression.WORKING -> -28f * sin(cycle * twoPi * 3f)
        AvatarExpression.HAPPY -> -45f - 12f * fastCycle
        AvatarExpression.CONFUSED -> -38f
        AvatarExpression.ATTENTION -> -34f - 10f * fastCycle
        AvatarExpression.TALKING -> -16f * sin(cycle * twoPi * 2f)
        AvatarExpression.SLEEPING -> 16f
        else -> 0f
    }
    var targetRightArmAngle = when (expression) {
        AvatarExpression.WORKING -> 28f * sin(cycle * twoPi * 3f)
        AvatarExpression.HAPPY -> 45f + 12f * fastCycle
        AvatarExpression.CONFUSED -> 38f
        AvatarExpression.ATTENTION -> 34f + 10f * fastCycle
        AvatarExpression.TALKING -> 16f * sin(cycle * twoPi * 2f)
        AvatarExpression.THINKING -> 42f // taps cheek
        AvatarExpression.SLEEPING -> -16f
        else -> 0f
    }
    var targetLeftArmRaise = if (expression == AvatarExpression.HAPPY || expression == AvatarExpression.ATTENTION) 0.85f else 0f
    var targetRightArmRaise = if (expression == AvatarExpression.HAPPY || expression == AvatarExpression.ATTENTION || expression == AvatarExpression.THINKING) 0.85f else 0f
    var targetBrowFurrow = when (expression) {
        AvatarExpression.WORKING -> 0.55f
        AvatarExpression.SAD -> 0.85f
        AvatarExpression.CONFUSED -> 0.35f
        else -> 0f
    }
    var targetHemDroop = if (expression == AvatarExpression.SAD) 0.55f else 0f
    var targetBlush = if (expression == AvatarExpression.HAPPY) 1.35f else 1f
    var targetWipeFace = if (expression == AvatarExpression.SAD && sadElapsedMs in 1450L..2550L) {
        val norm = ((sadElapsedMs - 1450L) / 1100f).coerceIn(0f, 1f)
        sin(norm * PI.toFloat())
    } else 0f
    if (expression == AvatarExpression.SAD && sadElapsedMs > 2400L) {
        // Determined little hopeful nod after wiping face
        targetBounce = -3.5f * abs(sin(((sadElapsedMs - 2400L) / 600f) * PI.toFloat()))
        targetMouthSmile = 0.25f
    }
    val targetSweatAlpha = if (expression == AvatarExpression.WORKING) (0.5f + 0.5f * sin(cycle * twoPi * 2f)) else 0f
    var targetTear = if (expression == AvatarExpression.SAD) 1f else 0f
    var targetTearStream = if (expression == AvatarExpression.SAD) ((sadElapsedMs % 1200L) / 1200f) else 0f
    var targetMouthQuiver = if (expression == AvatarExpression.SAD && sadElapsedMs < 1500L) sin(cycle * twoPi * 6f) else 0f
    var targetBurstAlpha = if (expression == AvatarExpression.HAPPY) 1f else 0f
    var targetTootAlpha = 0f
    var targetTootProgress = 0f
    var targetSneezeSquash = 0f
    var targetDevitchiAlpha = 0f
    var targetSnackProgress = 0f
    var targetMusicAlpha = 0f
    var targetPeekSlide = 1f
    var targetSpinDeg = 0f
    var targetDizzyAlpha = 0f

    // --- Overlay Idle Quirk choreography ---
    when (effectiveQuirk) {
        IdleQuirk.CURIOUS_PEEK -> {
            targetLookX = 0.72f * sin(quirkProgress * twoPi)
            targetTilt = 9f * sin(quirkProgress * twoPi)
        }
        IdleQuirk.SHY_BLINK_SQUEEZE -> {
            baseOpenness = 0.14f
            targetBlush = 1.45f
            targetLeftArmRaise = 0.45f
            targetRightArmRaise = 0.45f
        }
        IdleQuirk.WING_FLUFF -> {
            targetWingAngle = 28f * sin(quirkProgress * twoPi * 3f)
            targetBounce = -3.5f * abs(sin(quirkProgress * twoPi * 2f))
        }
        IdleQuirk.PEEK_BELOW -> {
            targetLookY = 0.75f
            targetTilt = 6f * sin(quirkProgress * PI.toFloat())
        }
        IdleQuirk.YAWN_BUBBLE -> {
            baseOpenness = 0.18f
            targetMouthOpen = 0.85f * sin(quirkProgress * PI.toFloat())
            targetMouthSmile = 0f
            targetBreath = 1.07f
        }
        IdleQuirk.STAR_CHASE -> {
            targetLookY = -0.78f
            targetLookX = -0.35f
            targetBounce = -6f * abs(sin(quirkProgress * twoPi))
            targetLeftArmRaise = 0.9f
            targetRightArmRaise = 0.9f
            targetLeftArmAngle = -55f
            targetRightArmAngle = 55f
        }
        IdleQuirk.SNACK_BREAK -> {
            targetSnackProgress = quirkProgress
            targetMouthOpen = 0.55f * abs(sin(quirkProgress * twoPi * 2f))
            targetBlush = 1.35f
            targetRightArmRaise = 0.7f
            targetBurstAlpha = if (quirkProgress > 0.65f) 0.75f else 0f
        }
        IdleQuirk.MINI_SINGER -> {
            targetMusicAlpha = sin(quirkProgress * PI.toFloat()).coerceIn(0f, 1f)
            baseOpenness = 0.15f
            targetMouthOpen = 0.45f + 0.35f * sin(quirkProgress * twoPi * 2f)
            targetTilt = 8f * sin(quirkProgress * twoPi)
        }
        IdleQuirk.BRAVE_MARCH -> {
            targetBrowFurrow = 0.65f
            targetTear = 0.55f
            targetBounce = -5f * abs(sin(quirkProgress * twoPi * 2f))
            targetLeftArmAngle = -35f * sin(quirkProgress * twoPi * 2f)
            targetRightArmAngle = 35f * sin(quirkProgress * twoPi * 2f)
            targetWingAngle = 22f * sin(quirkProgress * twoPi * 3f)
        }
        IdleQuirk.CHEEKY_TOOT -> {
            // Subtle wiggle -> blush & cover mouth + pastel toot cloud!
            targetTootAlpha = if (quirkProgress > 0.3f) sin(((quirkProgress - 0.3f) / 0.7f) * PI.toFloat()) else 0f
            targetTootProgress = ((quirkProgress - 0.3f) / 0.7f).coerceIn(0f, 1f)
            targetBlush = if (quirkProgress > 0.3f) 1.65f else 1f
            targetTear = if (quirkProgress > 0.35f) 0.7f else 0f
            if (quirkProgress > 0.3f) {
                targetLeftArmRaise = 0.85f
                targetRightArmRaise = 0.85f
                targetLeftArmAngle = 12f
                targetRightArmAngle = -12f
                targetMouthOpen = 0.2f
            } else {
                targetTilt = 10f * sin(quirkProgress * twoPi * 4f)
            }
        }
        IdleQuirk.DRAMATIC_SNEEZE -> {
            if (quirkProgress < 0.4f) {
                targetSneezeSquash = -0.14f
                baseOpenness = 0.2f
                targetMouthOpen = 0.55f
            } else if (quirkProgress < 0.6f) {
                targetSneezeSquash = 0.20f
                targetBounce = -7f
                targetWingAngle = 30f
                targetMouthOpen = 0.9f
            } else {
                targetBlush = 1.4f
                targetLookY = 0.3f
            }
        }
        IdleQuirk.DEVITCHI_MISCHIEF -> {
            targetDevitchiAlpha = sin(quirkProgress * PI.toFloat()).coerceIn(0f, 1f)
            targetRightEyeScale = 0.35f
            targetMouthSmile = 1f
            targetMouthOpen = 0.4f
            targetTilt = -8f
        }
        null -> Unit
    }

    // --- Lock Screen Skit Choreography ---
    when (activeSkit) {
        LockScreenSkit.EDGE_PEEK_WAKE -> {
            targetPeekSlide = (skitProgress * 2.2f).coerceIn(0.45f, 1f)
            targetLookX = -0.45f * (1f - targetPeekSlide)
            targetRightArmRaise = 0.9f
            targetRightArmAngle = 45f * sin(skitProgress * twoPi * 2f)
            targetWingAngle = 22f * sin(skitProgress * twoPi * 3f)
            targetMouthOpen = 0.45f
        }
        LockScreenSkit.CLOCK_PERCH -> {
            targetLookY = -0.62f
            targetTilt = 8f * sin(skitProgress * twoPi)
        }
        LockScreenSkit.DRAMATIC_PIEN_PLEA -> {
            targetLeftEyeScale = 1.18f
            targetRightEyeScale = 1.18f
            targetTear = 1f
            targetTearStream = (skitProgress * 2f) % 1f
            targetMouthQuiver = sin(skitProgress * twoPi * 6f)
            targetLeftArmRaise = 0.9f
            targetRightArmRaise = 0.9f
            targetLeftArmAngle = -40f * sin(skitProgress * twoPi * 2f)
            targetRightArmAngle = 40f * sin(skitProgress * twoPi * 2f)
            targetWipeFace = if (skitProgress > 0.72f) sin(((skitProgress - 0.72f) / 0.28f) * PI.toFloat()) else 0f
        }
        LockScreenSkit.SHAKE_STARTLE -> {
            targetTilt = 16f * sin(skitProgress * twoPi * 4f)
            targetWingAngle = 32f * sin(skitProgress * twoPi * 6f)
            targetMouthOpen = 0.72f
            targetBounce = -6f * abs(sin(skitProgress * twoPi * 3f))
        }
        LockScreenSkit.NOTIFICATION_CURIOSITY -> {
            targetLookY = 0.55f
            targetBounce = -6.5f * abs(sin(skitProgress * twoPi * 2f))
            targetLeftArmRaise = 0.6f
        }
        LockScreenSkit.CHARGING_POWER_UP -> {
            targetBurstAlpha = 1f
            targetBounce = -9f * abs(sin(skitProgress * twoPi * 2f))
            targetWingAngle = 28f * sin(skitProgress * twoPi * 4f)
            targetMouthSmile = 1f
            targetMouthOpen = 0.65f
        }
        LockScreenSkit.LOW_BATTERY_DROOP -> {
            baseOpenness = 0.55f
            targetHemDroop = 0.65f
            targetWingAngle = -18f
            targetBob = 1.0f * waveSlow
        }
        LockScreenSkit.BEDTIME_MODE -> {
            baseOpenness = if (skitProgress < 0.35f) 0.25f else 0.0f
            targetMouthOpen = if (skitProgress in 0.2f..0.48f) 0.7f else 0f
            targetLeftArmAngle = 15f
            targetRightArmAngle = -15f
        }
        LockScreenSkit.UNLOCK_CELEBRATION -> {
            targetSpinDeg = 360f * skitProgress
            targetBurstAlpha = 1f
            targetBounce = -10f * abs(sin(skitProgress * PI.toFloat()))
            targetMouthSmile = 1f
        }
        null -> Unit
    }

    // --- Rapid-Tap Escalation Override ---
    when {
        activeTapTier >= 4 -> {
            targetSpinDeg += 360f * cycle
            targetDizzyAlpha = 1f
            targetBlush = 1.55f
            targetTear = 0.75f
            targetMouthSmile = -0.35f
        }
        activeTapTier in 2..3 -> {
            targetBlush = 1.6f
            targetLeftArmRaise = 0.9f
            targetRightArmRaise = 0.9f
            targetLeftArmAngle = -42f * sin(fastCycle * PI.toFloat())
            targetRightArmAngle = 42f * sin(fastCycle * PI.toFloat())
            targetMouthSmile = 0.9f
        }
        activeTapTier == 1 -> {
            targetBounce = -8f * fastCycle
            targetBurstAlpha = 0.9f
            targetMouthSmile = 1f
            targetMouthOpen = 0.6f
        }
    }

    // --- Drag Velocity Inertia + Antenna/Wing Spring Lag ---
    val clampedVx = (dragVelocityX / 35f).coerceIn(-22f, 22f)
    val clampedVy = (dragVelocityY / 35f).coerceIn(-18f, 18f)
    val isMovingFast = abs(clampedVx) > 2f || abs(clampedVy) > 2f
    if (isMovingFast) {
        targetWingAngle += 24f * sin(cycle * twoPi * 5f)
    }

    val springMedium = spring<Float>(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow)
    val springLag = spring<Float>(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessLow)

    val smoothBreath by animateFloatAsState(targetBreath + targetSneezeSquash, tween(150), label = "breath")
    val smoothBob by animateFloatAsState(targetBob, tween(150), label = "bob")
    val smoothBounce by animateFloatAsState(targetBounce, tween(130), label = "bounce")
    val smoothTilt by animateFloatAsState(targetTilt + clampedVx * 0.65f, springMedium, label = "tilt")
    val smoothLookX by animateFloatAsState(targetLookX, springMedium, label = "lookX")
    val smoothLookY by animateFloatAsState(targetLookY, springMedium, label = "lookY")
    val smoothOpen by animateFloatAsState(baseOpenness, tween(85), label = "eyeOpen")
    val smoothLeftScale by animateFloatAsState(targetLeftEyeScale, springMedium, label = "leftScale")
    val smoothRightScale by animateFloatAsState(targetRightEyeScale, springMedium, label = "rightScale")
    val smoothHappyArc by animateFloatAsState(
        if (expression == AvatarExpression.HAPPY || activeTapTier == 1 || activeSkit == LockScreenSkit.CHARGING_POWER_UP) 1f else 0f,
        springMedium,
        label = "happyArc"
    )
    val smoothSadDroop by animateFloatAsState(
        if (expression == AvatarExpression.SAD || (expression == AvatarExpression.IDLE && petStats.isTired) || activeSkit == LockScreenSkit.LOW_BATTERY_DROOP) 1f else 0f,
        springMedium,
        label = "sadDroop"
    )
    val smoothMouthOpen by animateFloatAsState(targetMouthOpen, tween(65), label = "mouthOpen")
    val smoothMouthSmile by animateFloatAsState(targetMouthSmile, springMedium, label = "mouthSmile")
    val smoothTear by animateFloatAsState(targetTear, tween(280), label = "tear")
    val smoothConfusedMark by animateFloatAsState(if (expression == AvatarExpression.CONFUSED) 1f else 0f, tween(220), label = "confused")
    val smoothAttention by animateFloatAsState(if (expression == AvatarExpression.ATTENTION) fastCycle else 0f, tween(110), label = "attention")
    val smoothListening by animateFloatAsState(if (expression == AvatarExpression.LISTENING) fastCycle else 0f, tween(110), label = "listening")

    val smoothWing by animateFloatAsState(targetWingAngle, springMedium, label = "wing")
    val smoothWingLag by animateFloatAsState(targetWingAngle * 0.72f - clampedVy * 0.9f, springLag, label = "wingLag")
    val smoothLeftArmAngle by animateFloatAsState(targetLeftArmAngle, springMedium, label = "leftArm")
    val smoothRightArmAngle by animateFloatAsState(targetRightArmAngle, springMedium, label = "rightArm")
    val smoothLeftArmRaise by animateFloatAsState(targetLeftArmRaise, springMedium, label = "leftArmRaise")
    val smoothRightArmRaise by animateFloatAsState(targetRightArmRaise, springMedium, label = "rightArmRaise")
    val smoothHemTrailX by animateFloatAsState(-clampedVx * 0.85f, springLag, label = "hemTrail")
    val smoothHemDroop by animateFloatAsState(targetHemDroop, springMedium, label = "hemDroop")
    val smoothAntennaWhipX by animateFloatAsState(
        -clampedVx * 1.15f + (if (effectiveQuirk == IdleQuirk.DRAMATIC_SNEEZE && quirkProgress in 0.4f..0.7f) 14f else 0f),
        springLag,
        label = "antWhipX"
    )
    val smoothAntennaWhipY by animateFloatAsState(-clampedVy * 0.9f + targetBounce * 0.45f, springLag, label = "antWhipY")
    val smoothLeanX by animateFloatAsState(
        if (expression == AvatarExpression.LISTENING) 4f else clampedVx * 0.55f,
        springMedium,
        label = "leanX"
    )
    val smoothBrowFurrow by animateFloatAsState(targetBrowFurrow, springMedium, label = "browFurrow")
    val smoothBlush by animateFloatAsState(targetBlush, springMedium, label = "blush")
    val smoothWipe by animateFloatAsState(targetWipeFace, tween(120), label = "wipe")
    val smoothBurst by animateFloatAsState(targetBurstAlpha, tween(220), label = "burst")
    val smoothEdgeSquish by animateFloatAsState(snapSquishTarget, springMedium, label = "edgeSquish")
    val smoothSpin by animateFloatAsState(targetSpinDeg, tween(180), label = "spin")

    val starGlowArgb: Long = when {
        activeSkit == LockScreenSkit.BEDTIME_MODE || expression == AvatarExpression.SLEEPING -> 0x447986CBL
        activeSkit == LockScreenSkit.CHARGING_POWER_UP || expression == AvatarExpression.HAPPY -> 0x88FFD54FL
        expression == AvatarExpression.LISTENING -> 0x7700E5FFL
        expression == AvatarExpression.THINKING || expression == AvatarExpression.WORKING -> 0x77FFB300L
        expression == AvatarExpression.ATTENTION -> 0x99FFCA28L
        else -> 0x44FFE854L
    }

    return AvatarRenderParams(
        expression = expression,
        breathScale = smoothBreath,
        bobOffsetDp = smoothBob + when (activeAnimation) {
            PetAnimation.DANCE -> abs(sin(cycle * twoPi * 2f)) * 7f
            PetAnimation.FLY -> -animationProgress * 96f
            else -> 0f
        },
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
        sleepZProgress = if (expression == AvatarExpression.SLEEPING || activeSkit == LockScreenSkit.BEDTIME_MODE) cycle else 0f,
        confusedMarkAlpha = smoothConfusedMark,
        attentionPulse = smoothAttention,
        listeningPulse = smoothListening,
        isTired = petStats.isTired,
        isBored = petStats.isBored,
        wingFlapAngleDeg = smoothWing + when (activeAnimation) {
            PetAnimation.DANCE -> sin(cycle * twoPi * 2f) * 48f
            PetAnimation.FLY -> sin(cycle * twoPi * 3f) * 62f
            else -> 0f
        },
        wingSecondaryLagDeg = smoothWingLag,
        leftArmAngleDeg = smoothLeftArmAngle,
        rightArmAngleDeg = smoothRightArmAngle,
        leftArmRaise = smoothLeftArmRaise,
        rightArmRaise = smoothRightArmRaise,
        hemSwayPhase = cycle * twoPi,
        hemTrailX = smoothHemTrailX,
        hemDroop = smoothHemDroop,
        antennaWhipX = smoothAntennaWhipX,
        antennaWhipY = smoothAntennaWhipY,
        antennaSwirlDeg = if (expression == AvatarExpression.THINKING) sin(cycle * twoPi) * 14f else 0f,
        starGlowColorArgb = starGlowArgb,
        starGlowRadiusFactor = if (activeSkit == LockScreenSkit.BEDTIME_MODE) 0.7f else 1f + 0.18f * fastCycle,
        leanXDeg = smoothLeanX,
        browFurrow = smoothBrowFurrow,
        mouthQuiver = targetMouthQuiver,
        tongueVisible = if (expression == AvatarExpression.IDLE || expression == AvatarExpression.HAPPY || expression == AvatarExpression.TALKING) 1f else 0.4f,
        blushIntensity = smoothBlush,
        tearStreamProgress = targetTearStream,
        wipeFaceProgress = smoothWipe,
        sweatDropAlpha = targetSweatAlpha,
        tootCloudAlpha = targetTootAlpha,
        tootCloudProgress = targetTootProgress,
        sneezeSquash = targetSneezeSquash,
        devitchiAlpha = targetDevitchiAlpha,
        snackProgress = targetSnackProgress,
        musicNoteAlpha = targetMusicAlpha,
        burstProgress = cycle,
        burstAlpha = if (activeAnimation == PetAnimation.DANCE) maxOf(smoothBurst, (1f - animationProgress) * 0.9f) else smoothBurst,
        peekSlideProgress = if (activeAnimation == PetAnimation.FLY) (1f - animationProgress).coerceIn(0f, 1f) else targetPeekSlide,
        edgeSquishX = smoothEdgeSquish,
        spinDegrees = smoothSpin,
        dizzyAlpha = targetDizzyAlpha,
        activeQuirk = effectiveQuirk,
        activeSkit = activeSkit,
        taskAction = when {
            activeAnimation == PetAnimation.SEARCH -> AvatarTaskAction.SEARCH
            taskActive -> classifyTaskAction(taskGoal)
            else -> AvatarTaskAction.NONE
        },
        activeAnimation = activeAnimation,
        animationProgress = animationProgress
    )
}
