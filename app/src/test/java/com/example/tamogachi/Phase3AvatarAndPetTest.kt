package com.example.tamogachi

import com.example.tamogachi.agent.config.AgentSettings
import com.example.tamogachi.agent.llm.AgentEmotion
import com.example.tamogachi.agent.llm.LlmClient
import com.example.tamogachi.agent.llm.LlmRawResult
import com.example.tamogachi.agent.llm.LlmStepRequest
import com.example.tamogachi.agent.logging.TaskRunLogger
import com.example.tamogachi.agent.loop.AgentLoopController
import com.example.tamogachi.agent.loop.AgentLoopPhase
import com.example.tamogachi.agent.loop.AgentLoopState
import com.example.tamogachi.agent.model.ActionResult
import com.example.tamogachi.agent.model.CompactElement
import com.example.tamogachi.agent.model.ElementBounds
import com.example.tamogachi.agent.model.PerceptionStatus
import com.example.tamogachi.agent.model.ScreenSnapshot
import com.example.tamogachi.agent.perception.ScreenPerceiver
import com.example.tamogachi.agent.pet.PetStats
import com.example.tamogachi.agent.pet.PetStatsReducer
import com.example.tamogachi.avatar.AvatarExpression
import com.example.tamogachi.avatar.AvatarStateMapper
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import kotlin.time.Duration.Companion.milliseconds

class Phase3AvatarAndPetTest {

    @Test
    fun `PetStatsReducer updates mood and energy on outcomes, interaction, and passive recovery`() {
        val t0 = 10_000_000L
        var stats = PetStats(mood = 60, energy = 50, lastInteractionMs = t0, lastRecoveryCheckMs = t0)

        stats = PetStatsReducer.onTaskSucceeded(stats, t0 + 1000L)
        assertEquals(72, stats.mood)
        assertEquals(40, stats.energy)

        stats = PetStatsReducer.onTaskFailed(stats, t0 + 2000L)
        assertEquals(62, stats.mood)
        assertEquals(32, stats.energy)
        assertTrue(stats.isTired)

        // Cooldown prevents spam interaction boosts within 10s, allows after 10s
        val spammed = PetStatsReducer.onUserInteraction(stats, t0 + 4000L)
        assertEquals(62, spammed.mood)
        val petted = PetStatsReducer.onUserInteraction(stats, t0 + 15_000L)
        assertEquals(65, petted.mood)

        // 10 idle minutes recovers +20 energy
        val recovered = PetStatsReducer.applyPassiveTick(petted, isAgentRunning = false, nowMs = t0 + 15_000L + 600_000L)
        assertEquals(52, recovered.energy)
    }

    @Test
    fun `AvatarStateMapper maps loop phases, emotions, sleep, and confirmation attention`() {
        val waiting = AgentLoopState(
            isRunning = true,
            phase = AgentLoopPhase.WAITING_CONFIRMATION,
            emotion = AgentEmotion.CONFUSED
        )
        assertEquals(
            AvatarExpression.ATTENTION,
            AvatarStateMapper.resolveExpression(waiting, isSleeping = false, postTaskHoldActive = false, previewOverride = null)
        )

        val actingHappy = AgentLoopState(
            isRunning = true,
            phase = AgentLoopPhase.ACTING,
            emotion = AgentEmotion.HAPPY
        )
        assertEquals(
            AvatarExpression.HAPPY,
            AvatarStateMapper.resolveExpression(actingHappy, isSleeping = false, postTaskHoldActive = false, previewOverride = null)
        )

        val idle = AgentLoopState(isRunning = false, phase = AgentLoopPhase.IDLE)
        assertEquals(
            AvatarExpression.SLEEPING,
            AvatarStateMapper.resolveExpression(idle, isSleeping = true, postTaskHoldActive = false, previewOverride = null)
        )
        assertEquals(
            AvatarExpression.TALKING,
            AvatarStateMapper.resolveExpression(idle, isSleeping = true, postTaskHoldActive = false, previewOverride = AvatarExpression.TALKING)
        )
    }

    @Test
    fun `AgentLoopController treats confirmation timeout as Deny and stops safely`() = runBlocking {
        val tempDir = Files.createTempDirectory("petagent_timeout_test").toFile()
        try {
            val runLogger = TaskRunLogger(tempDir)
            val perceiver = object : ScreenPerceiver {
                override fun captureScreen(): ScreenSnapshot = ScreenSnapshot(
                    snapshotId = 1L,
                    timestampMs = 1000L,
                    status = PerceptionStatus.SUCCESS,
                    packageName = "com.android.settings",
                    windowTitle = "App info",
                    compactElements = listOf(
                        CompactElement(
                            index = 0,
                            shortType = "Button",
                            label = "Uninstall",
                            viewIdShort = "button2",
                            bounds = ElementBounds(100, 100, 300, 200),
                            isClickable = true,
                            isEditable = false,
                            isScrollable = false,
                            isFocused = false,
                            isCheckable = false,
                            isChecked = false,
                            isEnabled = true,
                            isPassword = false
                        )
                    )
                )

                override fun latestSnapshot(): ScreenSnapshot? = null
            }

            val llmClient = object : LlmClient {
                override val providerName: String = "Fake"
                override suspend fun generateDecisionJson(request: LlmStepRequest): LlmRawResult =
                    LlmRawResult.Success(
                        """{"action":"click_index","index":0,"reasoning":"Tap uninstall","message":"Tap Uninstall","emotion":"working","requires_confirmation":true}"""
                    )
            }

            val performer = object : com.example.tamogachi.agent.action.ActionPerformer {
                override suspend fun performBack() = ActionResult(true, "BACK", "ok")
                override suspend fun performHome() = ActionResult(true, "HOME", "ok")
                override suspend fun performRecents() = ActionResult(true, "RECENTS", "ok")
                override suspend fun clickElementByIndex(index: Int) = ActionResult(true, "CLICK", "ok")
                override suspend fun tapAt(x: Float, y: Float) = ActionResult(true, "TAP", "ok")
                override suspend fun swipe(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long) =
                    ActionResult(true, "SWIPE", "ok")
                override suspend fun typeText(text: String) = ActionResult(true, "TYPE", "ok")
                override suspend fun scrollForward() = ActionResult(true, "SCROLL_FWD", "ok")
                override suspend fun scrollBackward() = ActionResult(true, "SCROLL_BWD", "ok")
                override suspend fun openApp(packageName: String) = ActionResult(true, "OPEN_APP", "ok")
                override suspend fun openSettingsPanel(settingKey: String) =
                    ActionResult(true, "OPEN_SETTINGS", "ok")
            }

            var finished = false
            val controller = AgentLoopController(
                perceiver = perceiver,
                actionPerformer = performer,
                llmClient = llmClient,
                runLogger = runLogger,
                onNotificationUpdate = { _, _ -> },
                onRequestForegroundForConfirmation = {},
                onRunFinished = { finished = true },
                onActionLogged = { _, _, _ -> },
                isOverlayVisibleProvider = { true },
                initialSettleDelayMs = 0L,
                stepSettleDelayMs = 0L
            )

            controller.start(
                "uninstall app",
                AgentSettings(maxSteps = 5, confirmationTimeoutSeconds = 1)
            )
            var waited = 0
            while (!finished && waited < 3500) {
                delay(25.milliseconds)
                waited += 25
            }

            assertTrue(finished)
            assertEquals(AgentLoopPhase.STOPPED, controller.state.value.phase)
            assertTrue(controller.state.value.statusMessage.contains("timed out"))
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
