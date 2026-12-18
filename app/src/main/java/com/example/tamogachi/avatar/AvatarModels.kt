package com.example.tamogachi.avatar

import com.example.tamogachi.agent.llm.AgentEmotion
import com.example.tamogachi.agent.loop.AgentLoopPhase
import com.example.tamogachi.agent.loop.AgentLoopState
import com.example.tamogachi.agent.pet.PetStats

/**
 * High-level visual expressions supported by the Tamagotchi character.
 * Kept independent of the rendering technology (Compose Canvas today, Rive/sprites later).
 */
enum class AvatarExpression(val label: String) {
    IDLE("idle"),
    LISTENING("listening"),
    THINKING("thinking"),
    WORKING("working"),
    HAPPY("happy"),
    CONFUSED("confused"),
    SAD("sad"),
    SLEEPING("sleeping"),
    TALKING("talking"),
    ATTENTION("attention")
}

enum class AvatarTaskAction { NONE, SEARCH, MESSAGE, NAVIGATE, SETTINGS, GENERIC }

enum class PetAnimation { DANCE, SEARCH, FLY }

data class PetAnimationRequest(val animation: PetAnimation, val requestId: Long)

fun classifyTaskAction(goal: String): AvatarTaskAction {
    val text = goal.lowercase()
    return when {
        text.containsAny("search", "find", "look up", "google", "browse") -> AvatarTaskAction.SEARCH
        text.containsAny("message", "text", "reply", "send") -> AvatarTaskAction.MESSAGE
        text.containsAny("navigate", "directions", "route", "map") -> AvatarTaskAction.NAVIGATE
        text.containsAny("settings", "turn on", "enable", "wifi", "bluetooth") -> AvatarTaskAction.SETTINGS
        text.isBlank() -> AvatarTaskAction.NONE
        else -> AvatarTaskAction.GENERIC
    }
}

private fun String.containsAny(vararg terms: String): Boolean = terms.any(::contains)

enum class IdleQuirkTier {
    COMMON,
    PLAYFUL,
    RARE
}

/**
 * Playful idle mini-skits scheduled softly when Weeptchi is calm in [AvatarExpression.IDLE].
 */
enum class IdleQuirk(
    val tier: IdleQuirkTier,
    val durationMs: Long,
    val baseWeight: Int
) {
    // Common (~55% base pool)
    CURIOUS_PEEK(IdleQuirkTier.COMMON, 2_200L, 12),
    SHY_BLINK_SQUEEZE(IdleQuirkTier.COMMON, 1_900L, 11),
    WING_FLUFF(IdleQuirkTier.COMMON, 1_700L, 11),
    PEEK_BELOW(IdleQuirkTier.COMMON, 2_300L, 11),
    YAWN_BUBBLE(IdleQuirkTier.COMMON, 2_600L, 10),

    // Playful (~35% base pool)
    STAR_CHASE(IdleQuirkTier.PLAYFUL, 2_700L, 9),
    SNACK_BREAK(IdleQuirkTier.PLAYFUL, 2_900L, 9),
    MINI_SINGER(IdleQuirkTier.PLAYFUL, 3_000L, 9),
    BRAVE_MARCH(IdleQuirkTier.PLAYFUL, 2_500L, 8),

    // Rare Easter Eggs (~10% base pool)
    CHEEKY_TOOT(IdleQuirkTier.RARE, 2_800L, 4),
    DRAMATIC_SNEEZE(IdleQuirkTier.RARE, 2_200L, 3),
    DEVITCHI_MISCHIEF(IdleQuirkTier.RARE, 2_200L, 3)
}

/**
 * Distinct showcase choreography modes for Lock Screen Companion Mode.
 */
enum class LockScreenSkit(val label: String) {
    EDGE_PEEK_WAKE("Shy Edge-Peek"),
    CLOCK_PERCH("Star Clock Perch"),
    DRAMATIC_PIEN_PLEA("Don't Leave Me Locked!"),
    SHAKE_STARTLE("Pick-Up Startle"),
    NOTIFICATION_CURIOSITY("Notification Curiosity"),
    CHARGING_POWER_UP("Charging Sparkle"),
    LOW_BATTERY_DROOP("Low Battery Droop"),
    BEDTIME_MODE("Bedtime Lullaby"),
    UNLOCK_CELEBRATION("Unlock Celebration")
}

/**
 * Normalized, art-agnostic animation frame parameters consumed by [TamagotchiCharacter].
 * Drives both core expressions and Weeptchi's body/wing/arm/antenna/prop kinematics.
 */
data class AvatarRenderParams(
    val expression: AvatarExpression,
    val breathScale: Float,
    val bobOffsetDp: Float,
    val bounceOffsetDp: Float,
    val headTiltDeg: Float,
    val eyeLookX: Float,
    val eyeLookY: Float,
    val eyeOpenness: Float,
    val leftEyeScale: Float,
    val rightEyeScale: Float,
    val happyEyeArc: Float,
    val sadDroop: Float,
    val mouthOpenness: Float,
    val mouthSmile: Float,
    val tearAlpha: Float,
    val thoughtProgress: Float,
    val sleepZProgress: Float,
    val confusedMarkAlpha: Float,
    val attentionPulse: Float,
    val listeningPulse: Float,
    val isTired: Boolean,
    val isBored: Boolean,
    // Extended Weeptchi articulation & props (defaults keep callers concise)
    val wingFlapAngleDeg: Float = 0f,
    val wingSecondaryLagDeg: Float = 0f,
    val leftArmAngleDeg: Float = 0f,
    val rightArmAngleDeg: Float = 0f,
    val leftArmRaise: Float = 0f,
    val rightArmRaise: Float = 0f,
    val hemSwayPhase: Float = 0f,
    val hemTrailX: Float = 0f,
    val hemDroop: Float = 0f,
    val antennaWhipX: Float = 0f,
    val antennaWhipY: Float = 0f,
    val antennaSwirlDeg: Float = 0f,
    val starGlowColorArgb: Long = 0x44FFE854L,
    val starGlowRadiusFactor: Float = 1f,
    val leanXDeg: Float = 0f,
    val browFurrow: Float = 0f,
    val mouthQuiver: Float = 0f,
    val tongueVisible: Float = 1f,
    val blushIntensity: Float = 1f,
    val tearStreamProgress: Float = 0f,
    val wipeFaceProgress: Float = 0f,
    val sweatDropAlpha: Float = 0f,
    val tootCloudAlpha: Float = 0f,
    val tootCloudProgress: Float = 0f,
    val sneezeSquash: Float = 0f,
    val devitchiAlpha: Float = 0f,
    val snackProgress: Float = 0f,
    val musicNoteAlpha: Float = 0f,
    val burstProgress: Float = 0f,
    val burstAlpha: Float = 0f,
    val peekSlideProgress: Float = 1f,
    val edgeSquishX: Float = 1f,
    val spinDegrees: Float = 0f,
    val dizzyAlpha: Float = 0f,
    val activeQuirk: IdleQuirk? = null,
    val activeSkit: LockScreenSkit? = null,
    val taskAction: AvatarTaskAction = AvatarTaskAction.NONE,
    val activeAnimation: PetAnimation? = null,
    val animationProgress: Float = 0f
)

/**
 * Pure mapper from agent loop state + voice state + pet stats -> [AvatarExpression].
 */
object AvatarStateMapper {

    fun resolveExpression(
        loopState: AgentLoopState,
        isSleeping: Boolean,
        postTaskHoldActive: Boolean,
        previewOverride: AvatarExpression?,
        isSpeaking: Boolean = false,
        isListening: Boolean = false,
        isRouting: Boolean = false,
        isExecutingLiveTool: Boolean = false,
        hasVoiceError: Boolean = false,
        chatEmotion: AgentEmotion? = null
    ): AvatarExpression {
        if (previewOverride != null) return previewOverride

        if (loopState.phase == AgentLoopPhase.WAITING_CONFIRMATION) {
            return AvatarExpression.ATTENTION
        }

        if (isSpeaking) return AvatarExpression.TALKING
        if (isExecutingLiveTool) return AvatarExpression.WORKING
        if (isListening) return AvatarExpression.LISTENING
        if (isRouting) return AvatarExpression.THINKING
        if (hasVoiceError && !loopState.isRunning) return AvatarExpression.CONFUSED

        return when (loopState.phase) {
            AgentLoopPhase.WAITING_CONFIRMATION -> AvatarExpression.ATTENTION
            AgentLoopPhase.PERCEIVING,
            AgentLoopPhase.THINKING -> {
                if (loopState.emotion == AgentEmotion.CONFUSED) {
                    AvatarExpression.CONFUSED
                } else {
                    AvatarExpression.THINKING
                }
            }
            AgentLoopPhase.ACTING,
            AgentLoopPhase.SETTLING -> when (loopState.emotion) {
                AgentEmotion.HAPPY -> AvatarExpression.HAPPY
                AgentEmotion.CONFUSED -> AvatarExpression.CONFUSED
                AgentEmotion.SAD -> AvatarExpression.SAD
                AgentEmotion.THINKING -> AvatarExpression.THINKING
                AgentEmotion.WORKING,
                AgentEmotion.IDLE -> AvatarExpression.WORKING
            }
            AgentLoopPhase.DONE -> {
                if (postTaskHoldActive) AvatarExpression.HAPPY
                else mapIdleOrChat(chatEmotion, isSleeping)
            }
            AgentLoopPhase.FAILED -> {
                if (postTaskHoldActive) {
                    if (loopState.emotion == AgentEmotion.CONFUSED) {
                        AvatarExpression.CONFUSED
                    } else {
                        AvatarExpression.SAD
                    }
                } else {
                    mapIdleOrChat(chatEmotion, isSleeping)
                }
            }
            AgentLoopPhase.IDLE,
            AgentLoopPhase.STOPPED -> mapIdleOrChat(chatEmotion, isSleeping)
        }
    }

    private fun mapIdleOrChat(chatEmotion: AgentEmotion?, isSleeping: Boolean): AvatarExpression {
        if (chatEmotion != null) {
            return when (chatEmotion) {
                AgentEmotion.HAPPY -> AvatarExpression.HAPPY
                AgentEmotion.CONFUSED -> AvatarExpression.CONFUSED
                AgentEmotion.SAD -> AvatarExpression.SAD
                AgentEmotion.THINKING -> AvatarExpression.THINKING
                AgentEmotion.WORKING -> AvatarExpression.WORKING
                AgentEmotion.IDLE -> AvatarExpression.IDLE
            }
        }
        return if (isSleeping) AvatarExpression.SLEEPING else AvatarExpression.IDLE
    }

    fun moodLabel(stats: PetStats): String = when {
        stats.isTired -> "Tired"
        stats.isBored -> "Bored"
        stats.mood >= 80 -> "Cheerful"
        else -> "Content"
    }
}
