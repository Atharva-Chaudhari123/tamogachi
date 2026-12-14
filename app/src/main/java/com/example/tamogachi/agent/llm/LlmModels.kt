package com.example.tamogachi.agent.llm

/**
 * Compact summary of one completed step passed back to the LLM as rolling history.
 */
data class StepHistoryItem(
    val stepNumber: Int,
    val action: String,
    val targetSummary: String,
    val success: Boolean,
    val resultMessage: String
)

/**
 * Provider-agnostic input for a single Think step.
 */
data class LlmStepRequest(
    val goal: String,
    val stepNumber: Int,
    val maxSteps: Int,
    val screenText: String,
    val history: List<StepHistoryItem>,
    val screenshotJpegBase64: String? = null,
    val correctiveFeedback: String? = null
)

/**
 * Validated, structured decision returned by the LLM for one step.
 */
data class LlmDecision(
    val action: String,
    val index: Int? = null,
    val x: Float? = null,
    val y: Float? = null,
    val startX: Float? = null,
    val startY: Float? = null,
    val endX: Float? = null,
    val endY: Float? = null,
    val durationMs: Long? = null,
    val text: String? = null,
    val packageName: String? = null,
    val reasoning: String,
    val message: String,
    val emotion: AgentEmotion,
    val requiresConfirmation: Boolean = false
) {
    fun actionSignature(): String = when (action) {
        ACTION_CLICK_INDEX -> "$action($index)"
        ACTION_TAP -> "$action(${x?.toInt()},${y?.toInt()})"
        ACTION_SWIPE -> "$action(${startX?.toInt()},${startY?.toInt()}->${endX?.toInt()},${endY?.toInt()})"
        ACTION_TYPE_TEXT -> "$action(len=${text?.length ?: 0}:${text?.hashCode()})"
        ACTION_OPEN_APP -> "$action($packageName)"
        else -> action
    }

    fun targetSummary(): String = when (action) {
        ACTION_CLICK_INDEX -> "index=$index"
        ACTION_TAP -> "($x, $y)"
        ACTION_SWIPE -> "($startX,$startY)->($endX,$endY)"
        ACTION_TYPE_TEXT -> "chars=${text?.length ?: 0}"
        ACTION_OPEN_APP -> packageName.orEmpty()
        else -> action
    }

    companion object {
        const val ACTION_CLICK_INDEX = "click_index"
        const val ACTION_TAP = "tap"
        const val ACTION_SWIPE = "swipe"
        const val ACTION_TYPE_TEXT = "type_text"
        const val ACTION_SCROLL_FORWARD = "scroll_forward"
        const val ACTION_SCROLL_BACKWARD = "scroll_backward"
        const val ACTION_OPEN_APP = "open_app"
        const val ACTION_BACK = "back"
        const val ACTION_HOME = "home"
        const val ACTION_RECENTS = "recents"
        const val ACTION_DONE = "done"
        const val ACTION_FAIL = "fail"

        val ALL_ACTIONS: Set<String> = setOf(
            ACTION_CLICK_INDEX,
            ACTION_TAP,
            ACTION_SWIPE,
            ACTION_TYPE_TEXT,
            ACTION_SCROLL_FORWARD,
            ACTION_SCROLL_BACKWARD,
            ACTION_OPEN_APP,
            ACTION_BACK,
            ACTION_HOME,
            ACTION_RECENTS,
            ACTION_DONE,
            ACTION_FAIL
        )
    }
}

sealed class LlmRawResult {
    data class Success(val rawText: String) : LlmRawResult()
    data class Error(val message: String, val isRetryable: Boolean = false) : LlmRawResult()
}

/**
 * Clean, swappable LLM provider interface.
 * Implement this interface to add OpenAI, Anthropic, or local models without
 * touching [com.example.tamogachi.agent.loop.AgentLoopController].
 */
interface LlmClient {
    val providerName: String
    suspend fun generateDecisionJson(request: LlmStepRequest): LlmRawResult
}
