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
    THINKING("thinking"),
    WORKING("working"),
    HAPPY("happy"),
    CONFUSED("confused"),
    SAD("sad"),
    SLEEPING("sleeping"),
    TALKING("talking"),
    ATTENTION("attention")
}

/**
 * Normalized, art-agnostic animation frame parameters consumed by [TamagotchiCharacter].
 * Separating these parameters from drawing code lets you swap Canvas art for
 * Rive or sprite sheets in a future phase without changing state or animation logic.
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
    val isTired: Boolean,
    val isBored: Boolean
)

/**
 * Pure mapper from agent loop state + pet stats + inactivity/override -> [AvatarExpression].
 */
object AvatarStateMapper {

    fun resolveExpression(
        loopState: AgentLoopState,
        isSleeping: Boolean,
        postTaskHoldActive: Boolean,
        previewOverride: AvatarExpression?
    ): AvatarExpression {
        if (previewOverride != null) return previewOverride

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
                else if (isSleeping) AvatarExpression.SLEEPING
                else AvatarExpression.IDLE
            }
            AgentLoopPhase.FAILED -> {
                if (postTaskHoldActive) {
                    if (loopState.emotion == AgentEmotion.CONFUSED) {
                        AvatarExpression.CONFUSED
                    } else {
                        AvatarExpression.SAD
                    }
                } else if (isSleeping) {
                    AvatarExpression.SLEEPING
                } else {
                    AvatarExpression.IDLE
                }
            }
            AgentLoopPhase.IDLE,
            AgentLoopPhase.STOPPED -> {
                if (isSleeping) AvatarExpression.SLEEPING else AvatarExpression.IDLE
            }
        }
    }

    fun moodLabel(stats: PetStats): String = when {
        stats.isTired -> "Tired"
        stats.isBored -> "Bored"
        stats.mood >= 80 -> "Cheerful"
        else -> "Content"
    }
}
