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

/**
 * Normalized, art-agnostic animation frame parameters consumed by [TamagotchiCharacter].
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
    val isBored: Boolean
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
