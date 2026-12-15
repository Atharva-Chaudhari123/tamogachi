package com.example.tamogachi.agent.voice

import com.example.tamogachi.agent.llm.AgentEmotion
import com.example.tamogachi.agent.util.SimpleJson

/**
 * Validates and safely parses router JSON.
 *
 * Safety invariant: any malformed JSON, missing field, or missing `task_goal`
 * falls back to [VoiceRouteMode.CLARIFY] so a broken response can NEVER launch
 * a phone task.
 */
object VoiceRouterValidator {

    private const val FALLBACK_CLARIFY_REPLY =
        "I didn't quite catch if you want to chat or run a phone task. Could you say that again?"

    fun parseOrClarify(rawResponse: String): VoiceRouteDecision {
        val cleaned = stripCodeFences(rawResponse).trim()
        if (cleaned.isEmpty()) {
            return clarifyFallback()
        }

        val obj = try {
            SimpleJson.parseObject(cleaned)
        } catch (_: Exception) {
            return clarifyFallback()
        }

        val mode = VoiceRouteMode.fromWireValue(obj["mode"] as? String)
            ?: return clarifyFallback()

        val reply = (obj["reply"] as? String)?.trim().orEmpty()
        if (reply.isEmpty()) {
            return clarifyFallback()
        }

        val emotion = AgentEmotion.fromWireValue(obj["emotion"] as? String)
            ?: AgentEmotion.CONFUSED

        val taskGoal = (obj["task_goal"] as? String)?.trim()?.takeIf { it.isNotEmpty() }

        if (mode == VoiceRouteMode.TASK && taskGoal == null) {
            return clarifyFallback(
                reply = "I heard a phone request, but I'm not sure what exact action to run. Please repeat it clearly."
            )
        }

        return VoiceRouteDecision(
            mode = mode,
            reply = reply,
            taskGoal = if (mode == VoiceRouteMode.TASK) taskGoal else null,
            emotion = emotion
        )
    }

    private fun clarifyFallback(reply: String = FALLBACK_CLARIFY_REPLY): VoiceRouteDecision =
        VoiceRouteDecision(
            mode = VoiceRouteMode.CLARIFY,
            reply = reply,
            taskGoal = null,
            emotion = AgentEmotion.CONFUSED
        )

    private fun stripCodeFences(raw: String): String {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("```")) return trimmed
        val firstNewline = trimmed.indexOf('\n')
        val withoutStart = if (firstNewline >= 0) trimmed.substring(firstNewline + 1) else trimmed
        val lastFence = withoutStart.lastIndexOf("```")
        return if (lastFence >= 0) withoutStart.substring(0, lastFence) else withoutStart
    }
}

/**
 * Local deterministic voice commands recognized while a task is active.
 * Never approves sensitive confirmations (only stops/cancels).
 */
object VoiceCommandMatcher {

    private val STOP_OR_CANCEL_PHRASES: Set<String> = setOf(
        "stop",
        "stop it",
        "stop now",
        "stop agent",
        "cancel",
        "cancel it",
        "halt",
        "abort",
        "ruko",
        "ruk jao",
        "band karo",
        "bandh karo",
        "rok do",
        "रुक",
        "रुको",
        "रुक जाओ",
        "बंद करो",
        "रोक दो"
    )

    fun isStopOrCancelCommand(transcript: String): Boolean {
        val normalized = transcript.trim().lowercase()
            .replace(Regex("[.!?,।]+"), "")
            .replace(Regex("\\s+"), " ")
        if (normalized.isEmpty()) return false
        if (normalized in STOP_OR_CANCEL_PHRASES) return true
        // Also match short trailing/leading phrases like "please stop" or "petagent stop"
        val words = normalized.split(' ')
        return words.size <= 3 && (words.contains("stop") || words.contains("cancel") || words.contains("ruko") || words.contains("रुको"))
    }
}
