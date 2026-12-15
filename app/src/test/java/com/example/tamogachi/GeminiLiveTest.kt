package com.example.tamogachi

import com.example.tamogachi.agent.loop.AgentLoopPhase
import com.example.tamogachi.agent.loop.AgentLoopState
import com.example.tamogachi.agent.pet.PetStats
import com.example.tamogachi.agent.util.SimpleJson
import com.example.tamogachi.agent.voice.GeminiLiveProtocol
import com.example.tamogachi.agent.voice.LiveServerEvent
import com.example.tamogachi.agent.voice.LiveSfxSynthesizer
import com.example.tamogachi.agent.voice.LiveToolDeclarations
import com.example.tamogachi.agent.voice.LiveToolResponseItem
import com.example.tamogachi.agent.voice.PcmAudioMath
import com.example.tamogachi.avatar.AvatarExpression
import com.example.tamogachi.avatar.AvatarStateMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiLiveTest {

    @Test
    @Suppress("UNCHECKED_CAST")
    fun `setup json configures gemini-4-live with audio modality, voice, transcriptions, and tools`() {
        val raw = GeminiLiveProtocol.buildSetupJson(
            modelName = "gemini-4-live",
            voiceName = "Aoede",
            petStats = PetStats(mood = 88, energy = 74),
            recognitionLanguage = "en-IN",
            includeTools = true
        )
        val root = SimpleJson.parseObject(raw)
        val setup = root["setup"] as Map<String, Any?>
        assertEquals("models/gemini-4-live", setup["model"])

        val genConfig = setup["generationConfig"] as Map<String, Any?>
        assertEquals(listOf("AUDIO"), genConfig["responseModalities"])

        val speechConfig = genConfig["speechConfig"] as Map<String, Any?>
        val voiceConfig = speechConfig["voiceConfig"] as Map<String, Any?>
        val prebuilt = voiceConfig["prebuiltVoiceConfig"] as Map<String, Any?>
        assertEquals("Aoede", prebuilt["voiceName"])

        assertTrue(setup.containsKey("contextWindowCompression"))
        val compression = setup["contextWindowCompression"] as Map<String, Any?>
        assertTrue(compression.containsKey("slidingWindow"))
        assertTrue(setup.containsKey("inputAudioTranscription"))
        assertTrue(setup.containsKey("outputAudioTranscription"))
        assertTrue(setup.containsKey("systemInstruction"))

        val tools = setup["tools"] as List<Map<String, Any?>>
        val fnList = tools.first()["functionDeclarations"] as List<Map<String, Any?>>
        val declaredNames = fnList.map { it["name"] as String }.toSet()
        assertTrue(LiveToolDeclarations.TOOL_RUN_PHONE_TASK in declaredNames)
        assertTrue(LiveToolDeclarations.TOOL_START_SCREEN_SHARE in declaredNames)
        assertTrue(LiveToolDeclarations.TOOL_STOP_SCREEN_SHARE in declaredNames)
        assertTrue(LiveToolDeclarations.TOOL_OPEN_APP in declaredNames)
        assertTrue(LiveToolDeclarations.TOOL_OPEN_SETTINGS_PANEL in declaredNames)
        assertTrue(LiveToolDeclarations.TOOL_CLICK_ELEMENT in declaredNames)
        assertTrue(LiveToolDeclarations.TOOL_GET_SCREEN_STATE in declaredNames)
    }

    @Test
    @Suppress("UNCHECKED_CAST")
    fun `realtime audio, video, audioStreamEnd, and tool response serialization follow BidiGenerateContent schema`() {
        val audioRaw = GeminiLiveProtocol.buildRealtimeAudioJson("AAAA")
        val audioRoot = SimpleJson.parseObject(audioRaw)
        val realtime = audioRoot["realtimeInput"] as Map<String, Any?>
        val audioObj = realtime["audio"] as Map<String, Any?>
        assertEquals("audio/pcm;rate=16000", audioObj["mimeType"])
        assertEquals("AAAA", audioObj["data"])

        val videoRaw = GeminiLiveProtocol.buildRealtimeVideoJson("/9j/4AAQ")
        val videoRoot = SimpleJson.parseObject(videoRaw)
        val videoRealtime = videoRoot["realtimeInput"] as Map<String, Any?>
        val videoObj = videoRealtime["video"] as Map<String, Any?>
        assertEquals("image/jpeg", videoObj["mimeType"])
        assertEquals("/9j/4AAQ", videoObj["data"])

        val streamEndRaw = GeminiLiveProtocol.buildAudioStreamEndJson()
        val streamEndRoot = SimpleJson.parseObject(streamEndRaw)
        val endRealtime = streamEndRoot["realtimeInput"] as Map<String, Any?>
        assertEquals(true, endRealtime["audioStreamEnd"])

        val respRaw = GeminiLiveProtocol.buildToolResponseJson(
            listOf(
                LiveToolResponseItem(
                    id = "call_123",
                    name = "press_home",
                    response = mapOf("output" to mapOf("success" to true))
                )
            )
        )
        val respRoot = SimpleJson.parseObject(respRaw)
        val toolResp = respRoot["toolResponse"] as Map<String, Any?>
        val fnResponses = toolResp["functionResponses"] as List<Map<String, Any?>>
        assertEquals("call_123", fnResponses.first()["id"])
        assertEquals("press_home", fnResponses.first()["name"])
    }

    @Test
    fun `screen frame analyzer detects duplicate frames, screen changes, and blank FLAG_SECURE frames`() {
        val black = IntArray(4 * 4) { 0xFF000000.toInt() }
        val blackGrid = com.example.tamogachi.agent.voice.ScreenFrameAnalyzer.computeLumaGridFromArgb(black, 4, 4, 4)
        assertTrue(com.example.tamogachi.agent.voice.ScreenFrameAnalyzer.isBlankOrSecureFrame(blackGrid))

        val gray = IntArray(4 * 4) { 0xFF808080.toInt() }
        val grayGrid = com.example.tamogachi.agent.voice.ScreenFrameAnalyzer.computeLumaGridFromArgb(gray, 4, 4, 4)
        assertEquals(false, com.example.tamogachi.agent.voice.ScreenFrameAnalyzer.isBlankOrSecureFrame(grayGrid))
        assertEquals(
            0f,
            com.example.tamogachi.agent.voice.ScreenFrameAnalyzer.normalizedDiff(grayGrid, grayGrid),
            0.0001f
        )

        val white = IntArray(4 * 4) { 0xFFFFFFFF.toInt() }
        val whiteGrid = com.example.tamogachi.agent.voice.ScreenFrameAnalyzer.computeLumaGridFromArgb(white, 4, 4, 4)
        assertTrue(
            com.example.tamogachi.agent.voice.ScreenFrameAnalyzer.normalizedDiff(grayGrid, whiteGrid) > 0.3f
        )
    }

    @Test
    fun `parseServerMessage handles setupComplete, error, audio chunks, transcriptions, interrupted, and toolCall`() {
        val setupEvents = GeminiLiveProtocol.parseServerMessage("""{"setupComplete": {}}""")
        assertEquals(listOf(LiveServerEvent.SetupComplete), setupEvents)

        val errEvents = GeminiLiveProtocol.parseServerMessage(
            """{"error": {"code": 400, "message": "Invalid argument"}}"""
        )
        assertEquals(
            listOf(LiveServerEvent.ServerError("Gemini Live error (400): Invalid argument")),
            errEvents
        )

        val audioAndTextJson = """
            {
              "serverContent": {
                "modelTurn": {
                  "parts": [
                    {"inlineData": {"mimeType": "audio/pcm;rate=24000", "data": "AQID"}}
                  ]
                },
                "outputTranscription": {"text": "Hi friend!"},
                "turnComplete": true
              }
            }
        """.trimIndent()
        val combinedEvents = GeminiLiveProtocol.parseServerMessage(audioAndTextJson)
        assertTrue(combinedEvents.any { it == LiveServerEvent.ModelAudioChunk("AQID", "audio/pcm;rate=24000") })
        assertTrue(combinedEvents.any { it == LiveServerEvent.OutputTranscription("Hi friend!") })
        assertTrue(combinedEvents.any { it == LiveServerEvent.TurnComplete })

        val bargeInEvents = GeminiLiveProtocol.parseServerMessage("""{"serverContent": {"interrupted": true}}""")
        assertEquals(listOf(LiveServerEvent.Interrupted), bargeInEvents)

        val toolCallJson = """
            {
              "toolCall": {
                "functionCalls": [
                  {"id": "c1", "name": "run_phone_task", "args": {"goal": "open Settings"}}
                ]
              }
            }
        """.trimIndent()
        val toolEvents = GeminiLiveProtocol.parseServerMessage(toolCallJson)
        val req = toolEvents.single() as LiveServerEvent.ToolCallRequested
        assertEquals("c1", req.calls.single().id)
        assertEquals("run_phone_task", req.calls.single().name)
        assertEquals("open Settings", req.calls.single().args["goal"])

        val cancelEvents = GeminiLiveProtocol.parseServerMessage("""{"toolCallCancellation": {"ids": ["c1"]}}""")
        val cancelled = cancelEvents.single() as LiveServerEvent.ToolCallCancelled
        assertEquals(listOf("c1"), cancelled.ids)
    }

    @Test
    fun `pcm math and local sfx synthesizer produce valid 16-bit audio buffers`() {
        val silence = ByteArray(640)
        assertEquals(0f, PcmAudioMath.computeRmsNormalized(silence), 0.0001f)

        LiveSfxSynthesizer.EffectType.entries.forEach { effect ->
            val pcm = LiveSfxSynthesizer.synthesize(effect, pitchMultiplier = 1.0f)
            assertTrue("Expected even-length 16-bit PCM for $effect", pcm.isNotEmpty() && pcm.size % 2 == 0)
            val rms = PcmAudioMath.computeRmsNormalized(pcm)
            assertTrue("Expected audible RMS for $effect, got $rms", rms > 0.01f)
        }

        // 4800 bytes @ 24kHz mono 16-bit PCM == 100ms
        assertEquals(100L, PcmAudioMath.chunkDurationMs(4800, 24000))
        assertTrue(PcmAudioMath.isSpeakerEchoGateActive(nowMs = 1000L, speakerGateUntilMs = 1450L, hasExternalHeadset = false))
        assertEquals(false, PcmAudioMath.isSpeakerEchoGateActive(nowMs = 1500L, speakerGateUntilMs = 1450L, hasExternalHeadset = false))
        assertEquals(false, PcmAudioMath.isSpeakerEchoGateActive(nowMs = 1000L, speakerGateUntilMs = 1450L, hasExternalHeadset = true))
        assertEquals(2400L, PcmAudioMath.remainingFrames(totalWrittenFrames = 4800L, playbackHeadFrames = 2400L))
        assertEquals(0L, PcmAudioMath.remainingFrames(totalWrittenFrames = 2400L, playbackHeadFrames = 3000L))
    }

    @Test
    fun `avatar state mapper maps live tool execution and confirmation priority`() {
        val idle = AgentLoopState()
        assertEquals(
            AvatarExpression.WORKING,
            AvatarStateMapper.resolveExpression(
                loopState = idle,
                isSleeping = false,
                postTaskHoldActive = false,
                previewOverride = null,
                isExecutingLiveTool = true
            )
        )
        assertEquals(
            AvatarExpression.ATTENTION,
            AvatarStateMapper.resolveExpression(
                loopState = AgentLoopState(isRunning = true, phase = AgentLoopPhase.WAITING_CONFIRMATION),
                isSleeping = false,
                postTaskHoldActive = false,
                previewOverride = null,
                isSpeaking = true,
                isExecutingLiveTool = true
            )
        )
    }

    @Test
    fun `gesture geometry and live declarations support percentage taps, directional swipes, and adjust_volume`() {
        assertEquals(540f, com.example.tamogachi.agent.action.ScreenGestureGeometry.percentToPx(50f, 1080), 0.1f)
        val drawerSwipe = com.example.tamogachi.agent.action.ScreenGestureGeometry.swipeSpecForDirection(
            direction = "up",
            widthPx = 1080,
            heightPx = 2340
        )!!
        assertTrue("Swipe up for drawer should start lower than it ends", drawerSwipe.startY > drawerSwipe.endY)
        assertTrue("Swipe up should start above the bottom system gesture pill", drawerSwipe.startY < 2000f)

        val declNames = LiveToolDeclarations.buildFunctionDeclarations().map { it["name"] }
        assertTrue(declNames.contains(LiveToolDeclarations.TOOL_ADJUST_VOLUME))
        assertTrue(declNames.contains(LiveToolDeclarations.TOOL_ENTER_BLINDS_MODE))
        assertTrue(declNames.contains(LiveToolDeclarations.TOOL_EXIT_BLINDS_MODE))
    }

    @Test
    fun `blinds mode stays on for desk companion calls and auto-exits on phone action tools`() {
        var blinds = false
        val perceiver = object : com.example.tamogachi.agent.perception.ScreenPerceiver {
            override fun captureScreen() = com.example.tamogachi.agent.model.ScreenSnapshot(
                snapshotId = 1L,
                timestampMs = 1L,
                status = com.example.tamogachi.agent.model.PerceptionStatus.SUCCESS,
                packageName = "com.example.test",
                windowTitle = "Home"
            )
            override fun latestSnapshot() = captureScreen()
        }
        val performer = object : com.example.tamogachi.agent.action.ActionPerformer {
            override suspend fun performBack() = com.example.tamogachi.agent.model.ActionResult(true, "BACK", "ok")
            override suspend fun performHome() = com.example.tamogachi.agent.model.ActionResult(true, "HOME", "ok")
            override suspend fun performRecents() = com.example.tamogachi.agent.model.ActionResult(true, "RECENTS", "ok")
            override suspend fun clickElementByIndex(index: Int) = com.example.tamogachi.agent.model.ActionResult(true, "CLICK", "ok")
            override suspend fun tapAt(x: Float, y: Float) = com.example.tamogachi.agent.model.ActionResult(true, "TAP", "ok")
            override suspend fun swipe(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long) =
                com.example.tamogachi.agent.model.ActionResult(true, "SWIPE", "ok")
            override suspend fun typeText(text: String) = com.example.tamogachi.agent.model.ActionResult(true, "TYPE", "ok")
            override suspend fun scrollForward() = com.example.tamogachi.agent.model.ActionResult(true, "SCROLL_F", "ok")
            override suspend fun scrollBackward() = com.example.tamogachi.agent.model.ActionResult(true, "SCROLL_B", "ok")
            override suspend fun openApp(packageName: String) = com.example.tamogachi.agent.model.ActionResult(true, "OPEN", "ok")
            override suspend fun openSettingsPanel(settingKey: String) = com.example.tamogachi.agent.model.ActionResult(true, "PANEL", "ok")
            override suspend fun adjustVolume(direction: String, percent: Int?, stream: String, steps: Int) =
                com.example.tamogachi.agent.model.ActionResult(true, "VOL", "ok")
        }
        val executor = com.example.tamogachi.agent.voice.LiveToolExecutor(
            perceiver = perceiver,
            actionPerformer = performer,
            isAccessibilityConnected = { true },
            isOverlayVisible = { true },
            isTaskRunning = { false },
            isBlindsActive = { blinds },
            petStatsProvider = { PetStats() },
            onStartAutonomousGoal = { true },
            onStopAutonomousGoal = {},
            onEnterBlindsMode = {
                blinds = true
                true
            },
            onExitBlindsMode = {
                blinds = false
                true
            },
            requestManualConfirmation = { _, _ -> true },
            onLogToolEvent = { _, _ -> }
        )

        kotlinx.coroutines.runBlocking {
            executor.execute(com.example.tamogachi.agent.voice.LiveFunctionCall("1", LiveToolDeclarations.TOOL_ENTER_BLINDS_MODE))
            assertTrue("enter_blinds_mode should activate blinds", blinds)

            executor.execute(com.example.tamogachi.agent.voice.LiveFunctionCall("2", LiveToolDeclarations.TOOL_GET_PET_STATUS))
            assertTrue("get_pet_status should keep blinds active", blinds)

            executor.execute(
                com.example.tamogachi.agent.voice.LiveFunctionCall(
                    "3",
                    LiveToolDeclarations.TOOL_ADJUST_VOLUME,
                    mapOf("direction" to "down")
                )
            )
            assertTrue("adjust_volume should keep blinds active in Alexa desk mode", blinds)

            executor.execute(
                com.example.tamogachi.agent.voice.LiveFunctionCall(
                    "4",
                    LiveToolDeclarations.TOOL_OPEN_APP,
                    mapOf("package_name" to "Chrome")
                )
            )
            assertEquals("open_app signal must switch blinds off back to bubble mode", false, blinds)
        }
    }
}
