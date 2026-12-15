package com.example.tamogachi

import com.example.tamogachi.agent.llm.AgentEmotion
import com.example.tamogachi.agent.loop.AgentLoopPhase
import com.example.tamogachi.agent.loop.AgentLoopState
import com.example.tamogachi.agent.voice.ConversationMemory
import com.example.tamogachi.agent.voice.SpeechOutputManager
import com.example.tamogachi.agent.voice.VoiceCommandMatcher
import com.example.tamogachi.agent.voice.VoiceRouteMode
import com.example.tamogachi.agent.voice.VoiceRouterValidator
import com.example.tamogachi.avatar.AvatarExpression
import com.example.tamogachi.avatar.AvatarStateMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase4VoiceTest {

    @Test
    fun `broken router json falls back safely to clarify`() {
        val decision = VoiceRouterValidator.parseOrClarify("{not valid json")
        assertEquals(VoiceRouteMode.CLARIFY, decision.mode)
        assertNull(decision.taskGoal)
        assertEquals(AgentEmotion.CONFUSED, decision.emotion)
        assertTrue(decision.reply.isNotBlank())
    }

    @Test
    fun `task mode without task_goal falls back to clarify`() {
        val raw = """
            {"mode": "task", "reply": "Opening settings.", "task_goal": "   ", "emotion": "working"}
        """.trimIndent()
        val decision = VoiceRouterValidator.parseOrClarify(raw)
        assertEquals(VoiceRouteMode.CLARIFY, decision.mode)
        assertNull(decision.taskGoal)
    }

    @Test
    fun `unknown mode or missing reply falls back to clarify`() {
        val unknownMode = """
            {"mode": "execute_now", "reply": "Okay", "task_goal": "do it", "emotion": "happy"}
        """.trimIndent()
        val emptyReply = """
            {"mode": "chat", "reply": "", "task_goal": null, "emotion": "happy"}
        """.trimIndent()

        assertEquals(VoiceRouteMode.CLARIFY, VoiceRouterValidator.parseOrClarify(unknownMode).mode)
        assertEquals(VoiceRouteMode.CLARIFY, VoiceRouterValidator.parseOrClarify(emptyReply).mode)
    }

    @Test
    fun `valid chat and task json parse faithfully including fenced blocks`() {
        val chatJson = """
            ```json
            {"mode": "chat", "reply": "Paris is the capital of France.", "task_goal": "should be ignored", "emotion": "happy"}
            ```
        """.trimIndent()
        val chatDecision = VoiceRouterValidator.parseOrClarify(chatJson)
        assertEquals(VoiceRouteMode.CHAT, chatDecision.mode)
        assertEquals("Paris is the capital of France.", chatDecision.reply)
        assertNull(chatDecision.taskGoal)
        assertEquals(AgentEmotion.HAPPY, chatDecision.emotion)

        val taskJson = """
            {"mode": "task", "reply": "Got it, opening Settings.", "task_goal": "open Settings and turn on Wi-Fi", "emotion": "working"}
        """.trimIndent()
        val taskDecision = VoiceRouterValidator.parseOrClarify(taskJson)
        assertEquals(VoiceRouteMode.TASK, taskDecision.mode)
        assertEquals("open Settings and turn on Wi-Fi", taskDecision.taskGoal)
        assertEquals(AgentEmotion.WORKING, taskDecision.emotion)
    }

    @Test
    fun `voice stop command matcher recognizes english and hindi phrases without false positives`() {
        assertTrue(VoiceCommandMatcher.isStopOrCancelCommand("stop"))
        assertTrue(VoiceCommandMatcher.isStopOrCancelCommand("Please stop!"))
        assertTrue(VoiceCommandMatcher.isStopOrCancelCommand("cancel"))
        assertTrue(VoiceCommandMatcher.isStopOrCancelCommand("ruko"))
        assertTrue(VoiceCommandMatcher.isStopOrCancelCommand("band karo"))
        assertTrue(VoiceCommandMatcher.isStopOrCancelCommand("रुको"))
        assertTrue(VoiceCommandMatcher.isStopOrCancelCommand("बंद करो"))

        assertFalse(VoiceCommandMatcher.isStopOrCancelCommand("open settings and stop background apps"))
        assertFalse(VoiceCommandMatcher.isStopOrCancelCommand("what is the capital of France"))
        assertFalse(VoiceCommandMatcher.isStopOrCancelCommand("   "))
    }

    @Test
    fun `conversation memory caps rolling window and clears cleanly`() {
        val memory = ConversationMemory(maxMessages = 4)
        memory.addMessage(isUser = true, text = "m1")
        memory.addMessage(isUser = false, text = "m2")
        memory.addMessage(isUser = true, text = "m3")
        memory.addMessage(isUser = false, text = "m4")
        memory.addMessage(isUser = true, text = "m5")

        val snap = memory.snapshot()
        assertEquals(listOf("m2", "m3", "m4", "m5"), snap.map { it.text })

        memory.clear()
        assertTrue(memory.snapshot().isEmpty())
    }

    @Test
    fun `speech sanitizer replaces redacted tokens and caps long text`() {
        val sanitized = SpeechOutputManager.sanitizeForSpeech(
            "Enter [REDACTED_PASSWORD] or [PASSWORD]   now"
        )
        assertEquals("Enter password field or password field now", sanitized)

        val longText = "word ".repeat(80)
        val truncated = SpeechOutputManager.sanitizeForSpeech(longText)
        assertTrue(truncated.length <= 260)
        assertTrue(truncated.endsWith("..."))
    }

    @Test
    fun `avatar state mapper prioritizes confirmation over talking and listening`() {
        val waitingState = AgentLoopState(
            isRunning = true,
            phase = AgentLoopPhase.WAITING_CONFIRMATION
        )
        assertEquals(
            AvatarExpression.ATTENTION,
            AvatarStateMapper.resolveExpression(
                loopState = waitingState,
                isSleeping = false,
                postTaskHoldActive = false,
                previewOverride = null,
                isSpeaking = true,
                isListening = true
            )
        )

        val idleState = AgentLoopState()
        assertEquals(
            AvatarExpression.TALKING,
            AvatarStateMapper.resolveExpression(
                loopState = idleState,
                isSleeping = false,
                postTaskHoldActive = false,
                previewOverride = null,
                isSpeaking = true,
                isListening = true
            )
        )
        assertEquals(
            AvatarExpression.LISTENING,
            AvatarStateMapper.resolveExpression(
                loopState = idleState,
                isSleeping = false,
                postTaskHoldActive = false,
                previewOverride = null,
                isSpeaking = false,
                isListening = true
            )
        )
        assertEquals(
            AvatarExpression.CONFUSED,
            AvatarStateMapper.resolveExpression(
                loopState = idleState,
                isSleeping = false,
                postTaskHoldActive = false,
                previewOverride = null,
                hasVoiceError = true
            )
        )
        assertEquals(
            AvatarExpression.HAPPY,
            AvatarStateMapper.resolveExpression(
                loopState = idleState,
                isSleeping = false,
                postTaskHoldActive = false,
                previewOverride = null,
                chatEmotion = AgentEmotion.HAPPY
            )
        )
    }
}
