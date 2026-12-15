package com.example.tamogachi

import com.example.tamogachi.agent.action.ActionPerformer
import com.example.tamogachi.agent.config.AgentSettings
import com.example.tamogachi.agent.llm.AgentEmotion
import com.example.tamogachi.agent.llm.DecisionValidationResult
import com.example.tamogachi.agent.llm.DecisionValidator
import com.example.tamogachi.agent.llm.LlmClient
import com.example.tamogachi.agent.llm.LlmDecision
import com.example.tamogachi.agent.llm.LlmRawResult
import com.example.tamogachi.agent.llm.LlmStepRequest
import com.example.tamogachi.agent.logging.TaskRunLogger
import com.example.tamogachi.agent.loop.AgentLoopController
import com.example.tamogachi.agent.loop.AgentLoopPhase
import com.example.tamogachi.agent.loop.StuckDetector
import com.example.tamogachi.agent.model.ActionResult
import com.example.tamogachi.agent.model.CompactElement
import com.example.tamogachi.agent.model.ElementBounds
import com.example.tamogachi.agent.model.PerceptionStatus
import com.example.tamogachi.agent.model.ScreenSnapshot
import com.example.tamogachi.agent.perception.ScreenPerceiver
import com.example.tamogachi.agent.safety.SensitiveActionPolicy
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import kotlin.time.Duration.Companion.milliseconds

class Phase2BrainTest {

    @Test
    fun `DecisionValidator accepts valid JSON and strips code fences`() {
        val raw = """
            ```json
            {
              "action": "click_index",
              "index": 3,
              "reasoning": "Wi-Fi row is at index 3.",
              "message": "Opening Wi-Fi settings",
              "emotion": "working",
              "requires_confirmation": false
            }
            ```
        """.trimIndent()

        val result = DecisionValidator.parseAndValidate(raw)
        assertTrue(result is DecisionValidationResult.Valid)
        val decision = (result as DecisionValidationResult.Valid).decision
        assertEquals("click_index", decision.action)
        assertEquals(3, decision.index)
        assertEquals(AgentEmotion.WORKING, decision.emotion)
        assertFalse(decision.requiresConfirmation)
    }

    @Test
    fun `DecisionValidator rejects unknown action or missing required params`() {
        val unknownAction = """
            {"action":"fly_to_moon","reasoning":"r","message":"m","emotion":"working"}
        """.trimIndent()
        assertTrue(DecisionValidator.parseAndValidate(unknownAction) is DecisionValidationResult.Invalid)

        val missingIndex = """
            {"action":"click_index","reasoning":"r","message":"m","emotion":"working"}
        """.trimIndent()
        assertTrue(DecisionValidator.parseAndValidate(missingIndex) is DecisionValidationResult.Invalid)
    }

    @Test
    fun `SensitiveActionPolicy flags banking apps, password fields, and sensitive labels without flagging Wi-Fi`() {
        val wifiSnapshot = ScreenSnapshot(
            snapshotId = 1,
            timestampMs = 1000L,
            status = PerceptionStatus.SUCCESS,
            packageName = "com.android.settings",
            windowTitle = "Settings",
            compactElements = listOf(
                CompactElement(
                    index = 0,
                    shortType = "LinearLayout",
                    label = "Connections",
                    viewIdShort = null,
                    bounds = ElementBounds(0, 100, 1080, 200),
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
        val safeClick = LlmDecision(
            action = "click_index",
            index = 0,
            reasoning = "Even if Samsung account is elsewhere on screen, I am opening Connections.",
            message = "Opening Connections",
            emotion = AgentEmotion.WORKING
        )
        assertFalse(SensitiveActionPolicy.evaluate(safeClick, wifiSnapshot).requiresConfirmation)

        // Banking app always triggers confirmation
        val bankSnapshot = wifiSnapshot.copy(packageName = "com.google.android.apps.nbu.paisa.user")
        assertTrue(SensitiveActionPolicy.evaluate(safeClick, bankSnapshot).requiresConfirmation)

        // Send button triggers confirmation
        val msgSnapshot = wifiSnapshot.copy(
            packageName = "com.google.android.apps.messaging",
            compactElements = listOf(
                wifiSnapshot.compactElements[0].copy(label = "Send SMS")
            )
        )
        assertTrue(SensitiveActionPolicy.evaluate(safeClick, msgSnapshot).requiresConfirmation)
    }

    @Test
    fun `StuckDetector triggers when same action repeats on unchanged screen`() {
        val detector = StuckDetector(maxRepeatedSameScreenAndAction = 2, maxSameScreenWithoutChange = 3)
        val snapshot = ScreenSnapshot(
            snapshotId = 1,
            timestampMs = 1L,
            status = PerceptionStatus.SUCCESS,
            packageName = "com.example",
            windowTitle = "Test"
        )
        val key = StuckDetector.fingerprint(snapshot)
        val action = LlmDecision(
            action = "scroll_forward",
            reasoning = "r",
            message = "m",
            emotion = AgentEmotion.WORKING
        )

        assertEquals(null, detector.recordAndCheck(key, action))
        val stuck = detector.recordAndCheck(key, action)
        assertTrue(stuck != null && stuck.contains("Stuck"))
    }

    @Test
    fun `AgentLoopController retries broken JSON once and completes goal when LLM returns done`() = runBlocking {
        val tempDir = Files.createTempDirectory("petagent_runs_test").toFile()
        try {
            val runLogger = TaskRunLogger(tempDir)
            val perceiver = object : ScreenPerceiver {
                private var counter = 0L
                override fun captureScreen(): ScreenSnapshot {
                    counter++
                    return ScreenSnapshot(
                        snapshotId = counter,
                        timestampMs = counter * 1000L,
                        status = PerceptionStatus.SUCCESS,
                        packageName = if (counter == 1L) "com.example.tamogachi" else "com.android.settings",
                        windowTitle = if (counter == 1L) "PetAgent" else "Settings"
                    )
                }

                override fun latestSnapshot(): ScreenSnapshot? = null
            }
            val performer = FakeActionPerformer()
            var callNum = 0
            val llmClient = object : LlmClient {
                override val providerName: String = "Fake"
                override suspend fun generateDecisionJson(request: LlmStepRequest): LlmRawResult {
                    callNum++
                    return when (callNum) {
                        1 -> LlmRawResult.Success("not valid json")
                        2 -> LlmRawResult.Success(
                            """{"action":"open_app","package_name":"com.android.settings","reasoning":"Open settings","message":"Opening Settings","emotion":"working","requires_confirmation":false}"""
                        )
                        else -> LlmRawResult.Success(
                            """{"action":"done","reasoning":"Settings is open","message":"Settings opened!","emotion":"happy","requires_confirmation":false}"""
                        )
                    }
                }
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
                initialSettleDelayMs = 0L,
                stepSettleDelayMs = 0L
            )

            controller.start("open Settings", AgentSettings(maxSteps = 5))
            // Wait up to 2s for async coroutine to finish
            var waited = 0
            while (!finished && waited < 2000) {
                delay(20.milliseconds)
                waited += 20
            }

            assertTrue(finished)
            assertEquals(AgentLoopPhase.DONE, controller.state.value.phase)
            assertEquals(AgentEmotion.HAPPY, controller.state.value.emotion)
            assertEquals(1, runLogger.recentRuns.value.size)
            assertEquals(2, controller.state.value.steps.size)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private class FakeActionPerformer : ActionPerformer {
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
        override suspend fun openApp(packageName: String) = ActionResult(true, "OPEN_APP", "Launched $packageName")
        override suspend fun openSettingsPanel(settingKey: String) =
            ActionResult(true, "OPEN_SETTINGS", "Opened $settingKey")
    }
}
