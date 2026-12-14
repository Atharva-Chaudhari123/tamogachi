package com.example.tamogachi.agent.loop

import com.example.tamogachi.agent.llm.AgentEmotion
import com.example.tamogachi.agent.llm.LlmDecision

enum class AgentLoopPhase {
    IDLE,
    PERCEIVING,
    THINKING,
    WAITING_CONFIRMATION,
    ACTING,
    SETTLING,
    DONE,
    FAILED,
    STOPPED
}

data class PendingConfirmation(
    val stepNumber: Int,
    val actionSummary: String,
    val reason: String,
    val packageName: String?,
    val screenContext: String,
    val agentMessage: String
)

data class AgentStepRecord(
    val stepNumber: Int,
    val timestampMs: Long,
    val packageName: String?,
    val screenSummary: String,
    val decision: LlmDecision?,
    val emotion: AgentEmotion,
    val confirmationStatus: String? = null,
    val confirmationReason: String? = null,
    val actionSuccess: Boolean? = null,
    val actionResultMessage: String? = null
)

data class AgentLoopState(
    val isRunning: Boolean = false,
    val phase: AgentLoopPhase = AgentLoopPhase.IDLE,
    val goal: String = "",
    val currentStep: Int = 0,
    val maxSteps: Int = 20,
    val emotion: AgentEmotion = AgentEmotion.IDLE,
    val statusMessage: String = "Ready. Enter a goal and tap Start.",
    val steps: List<AgentStepRecord> = emptyList(),
    val pendingConfirmation: PendingConfirmation? = null
)
