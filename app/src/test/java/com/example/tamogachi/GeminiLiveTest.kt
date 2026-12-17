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
        assertEquals(GeminiLiveProtocol.DEFAULT_LIVE_MAX_OUTPUT_TOKENS, (genConfig["maxOutputTokens"] as Number).toInt())

        val speechConfig = genConfig["speechConfig"] as Map<String, Any?>
        val voiceConfig = speechConfig["voiceConfig"] as Map<String, Any?>
        val prebuilt = voiceConfig["prebuiltVoiceConfig"] as Map<String, Any?>
        assertEquals("Aoede", prebuilt["voiceName"])

        assertTrue(setup.containsKey("contextWindowCompression"))
        val compression = setup["contextWindowCompression"] as Map<String, Any?>
        assertEquals(16_000, (compression["triggerTokens"] as Number).toInt())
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
        assertTrue(declNames.contains(LiveToolDeclarations.TOOL_CLICK_TEXT))
        assertTrue(declNames.contains(LiveToolDeclarations.TOOL_TAP_VISUAL))
        assertTrue(declNames.contains(LiveToolDeclarations.TOOL_PRESS_ENTER))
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

    @Test
    fun `click_text falls back to visual coordinate grounding when accessibility misses`() {
        var tappedPercent: Pair<Float, Float>? = null
        val perceiver = object : com.example.tamogachi.agent.perception.ScreenPerceiver {
            override fun captureScreen() = com.example.tamogachi.agent.model.ScreenSnapshot(
                snapshotId = 1L,
                timestampMs = 1L,
                status = com.example.tamogachi.agent.model.PerceptionStatus.SUCCESS,
                packageName = "com.msrtc.app",
                windowTitle = "Search"
            )
            override fun latestSnapshot() = captureScreen()
            override suspend fun captureScreenshotBase64() = "ZmFrZV9qcGVn"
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
            override suspend fun clickByText(query: String) =
                com.example.tamogachi.agent.model.ActionResult(false, "CLICK_TEXT($query)", "Not in accessibility")
            override suspend fun tapPercent(xPercent: Float, yPercent: Float): com.example.tamogachi.agent.model.ActionResult {
                tappedPercent = xPercent to yPercent
                return com.example.tamogachi.agent.model.ActionResult(true, "TAP_PERCENT", "ok")
            }
        }
        val executor = com.example.tamogachi.agent.voice.LiveToolExecutor(
            perceiver = perceiver,
            actionPerformer = performer,
            isAccessibilityConnected = { true },
            isOverlayVisible = { true },
            isTaskRunning = { false },
            petStatsProvider = { PetStats() },
            onStartAutonomousGoal = { true },
            onStopAutonomousGoal = {},
            onLocateVisualTarget = { _, _, _ ->
                com.example.tamogachi.agent.llm.VisualTargetLocateResult(
                    found = true,
                    xPercent = 42.5f,
                    yPercent = 63.0f,
                    reason = "Centered on Pune Swargate dropdown row"
                )
            },
            requestManualConfirmation = { _, _ -> true },
            onLogToolEvent = { _, _ -> }
        )

        kotlinx.coroutines.runBlocking {
            val res = executor.execute(
                com.example.tamogachi.agent.voice.LiveFunctionCall(
                    "call_99",
                    LiveToolDeclarations.TOOL_CLICK_TEXT,
                    mapOf("text" to "Pune Swargate")
                )
            )
            @Suppress("UNCHECKED_CAST")
            val output = res.response["output"] as Map<String, Any?>
            assertEquals(true, output["success"])
            assertEquals(42.5f to 63.0f, tappedPercent)
        }
    }

    @Test
    fun `tool call deduplicator enforces call id and semantic cooldowns across burst repeats`() {
        var fakeNow = 10_000L
        val dedup = com.example.tamogachi.agent.voice.LiveToolCallDeduplicator { fakeNow }

        val firstType = com.example.tamogachi.agent.voice.LiveFunctionCall(
            id = "id_1",
            name = LiveToolDeclarations.TOOL_TYPE_TEXT,
            args = mapOf("text" to "Nandurbar", "submit" to false)
        )
        assertTrue(dedup.begin(firstType) is com.example.tamogachi.agent.voice.LiveToolCallDeduplicator.BeginDecision.Execute)
        // Exact same call.id while in-flight is ignored.
        assertTrue(dedup.begin(firstType) is com.example.tamogachi.agent.voice.LiveToolCallDeduplicator.BeginDecision.SkipInFlightSameId)

        // Different call.id with identical args while in-flight is deduplicated cleanly.
        val overlappingDup = firstType.copy(id = "id_2")
        val inFlightDup = dedup.begin(overlappingDup)
        assertTrue(inFlightDup is com.example.tamogachi.agent.voice.LiveToolCallDeduplicator.BeginDecision.ReturnDeduplicated)

        val response = com.example.tamogachi.agent.voice.LiveToolResponseItem(
            id = "id_1",
            name = LiveToolDeclarations.TOOL_TYPE_TEXT,
            response = mapOf("output" to mapOf("success" to true, "message" to "Typed Nandurbar"))
        )
        dedup.finish(firstType, response, executed = true)

        // Exact same call.id replayed after completion returns cached result.
        val replaySameId = dedup.begin(firstType)
        assertTrue(replaySameId is com.example.tamogachi.agent.voice.LiveToolCallDeduplicator.BeginDecision.ReturnDeduplicated)

        // Identical semantic repeat 500ms later is blocked within stateful cooldown (2500ms).
        fakeNow += 500L
        val rapidRepeat = dedup.begin(firstType.copy(id = "id_3"))
        assertTrue(rapidRepeat is com.example.tamogachi.agent.voice.LiveToolCallDeduplicator.BeginDecision.ReturnDeduplicated)
        @Suppress("UNCHECKED_CAST")
        val dupOutput = (rapidRepeat as com.example.tamogachi.agent.voice.LiveToolCallDeduplicator.BeginDecision.ReturnDeduplicated)
            .response.response["output"] as Map<String, Any?>
        assertEquals(true, dupOutput["deduplicated"])

        // Different text arg is allowed immediately.
        val differentArg = com.example.tamogachi.agent.voice.LiveFunctionCall(
            id = "id_4",
            name = LiveToolDeclarations.TOOL_TYPE_TEXT,
            args = mapOf("text" to "Pune", "submit" to false)
        )
        assertTrue(dedup.begin(differentArg) is com.example.tamogachi.agent.voice.LiveToolCallDeduplicator.BeginDecision.Execute)
        dedup.finish(differentArg, null, executed = false)

        // Repeatable navigation tool blocks simultaneous burst (<150ms) and allows intentional rapid page flips (>=150ms).
        val scroll1 = com.example.tamogachi.agent.voice.LiveFunctionCall(
            id = "s_1",
            name = LiveToolDeclarations.TOOL_SCROLL_SCREEN,
            args = mapOf("direction" to "down")
        )
        assertTrue(dedup.begin(scroll1) is com.example.tamogachi.agent.voice.LiveToolCallDeduplicator.BeginDecision.Execute)
        dedup.finish(
            scroll1,
            com.example.tamogachi.agent.voice.LiveToolResponseItem(
                "s_1",
                LiveToolDeclarations.TOOL_SCROLL_SCREEN,
                mapOf("output" to mapOf("success" to true, "message" to "Scrolled"))
            ),
            executed = true
        )
        fakeNow += 80L
        assertTrue(dedup.begin(scroll1.copy(id = "s_2")) is com.example.tamogachi.agent.voice.LiveToolCallDeduplicator.BeginDecision.ReturnDeduplicated)
        fakeNow += 200L
        assertTrue(dedup.begin(scroll1.copy(id = "s_3")) is com.example.tamogachi.agent.voice.LiveToolCallDeduplicator.BeginDecision.Execute)
    }

    @Test
    fun `run_phone_task is idempotent and direct ui tools refuse to fight active autonomous loop`() {
        var startCount = 0
        var clickCount = 0
        val perceiver = object : com.example.tamogachi.agent.perception.ScreenPerceiver {
            override fun captureScreen() = com.example.tamogachi.agent.model.ScreenSnapshot(
                snapshotId = 1L,
                timestampMs = 1L,
                status = com.example.tamogachi.agent.model.PerceptionStatus.SUCCESS,
                packageName = "com.msrtc.app",
                windowTitle = "Search"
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
            override suspend fun clickByText(query: String): com.example.tamogachi.agent.model.ActionResult {
                clickCount++
                return com.example.tamogachi.agent.model.ActionResult(true, "CLICK_TEXT", "ok")
            }
        }
        val executor = com.example.tamogachi.agent.voice.LiveToolExecutor(
            perceiver = perceiver,
            actionPerformer = performer,
            isAccessibilityConnected = { true },
            isOverlayVisible = { true },
            isTaskRunning = { true },
            activeGoalProvider = { "Select Nandurbar to Pune bus" },
            petStatsProvider = { PetStats() },
            onStartAutonomousGoal = {
                startCount++
                true
            },
            onStopAutonomousGoal = {},
            requestManualConfirmation = { _, _ -> true },
            onLogToolEvent = { _, _ -> }
        )

        kotlinx.coroutines.runBlocking {
            val dupTask = executor.execute(
                com.example.tamogachi.agent.voice.LiveFunctionCall(
                    "t1",
                    LiveToolDeclarations.TOOL_RUN_PHONE_TASK,
                    mapOf("goal" to "  select   nandurbar to pune bus ")
                )
            )
            @Suppress("UNCHECKED_CAST")
            val taskOut = dupTask.response["output"] as Map<String, Any?>
            assertEquals(true, taskOut["success"])
            assertEquals(true, taskOut["already_running"])
            assertEquals(true, taskOut["deduplicated"])
            assertEquals(0, startCount)

            val collidingClick = executor.execute(
                com.example.tamogachi.agent.voice.LiveFunctionCall(
                    "c_collide",
                    LiveToolDeclarations.TOOL_CLICK_TEXT,
                    mapOf("text" to "Nandurbar")
                )
            )
            @Suppress("UNCHECKED_CAST")
            val clickOut = collidingClick.response["output"] as Map<String, Any?>
            assertEquals(false, clickOut["success"])
            assertEquals(0, clickCount)
        }
    }

    @Test
    fun `horizontal pagers are excluded from vertical scroll and calendar date queries match day cells`() {
        assertTrue(
            com.example.tamogachi.agent.action.ScreenGestureGeometry.isLikelyHorizontalContainer(
                className = "androidx.viewpager.widget.ViewPager",
                viewId = "com.google.android.youtube:id/view_pager",
                rowCount = null,
                columnCount = null
            )
        )
        assertEquals(
            false,
            com.example.tamogachi.agent.action.ScreenGestureGeometry.isLikelyHorizontalContainer(
                className = "android.support.v7.widget.RecyclerView",
                viewId = "com.google.android.youtube:id/results",
                rowCount = 20,
                columnCount = 1
            )
        )

        val bounds = com.example.tamogachi.agent.model.ElementBounds(100, 200, 220, 320)
        fun element(idx: Int, label: String, clickable: Boolean) = com.example.tamogachi.agent.model.CompactElement(
            index = idx,
            shortType = "TextView",
            label = label,
            viewIdShort = null,
            bounds = bounds,
            isClickable = clickable,
            isEditable = false,
            isScrollable = false,
            isFocused = false,
            isCheckable = true,
            isChecked = false,
            isEnabled = true,
            isPassword = false
        )
        val elements = listOf(
            element(1, "16 Dec 2026 (Current selection: Wednesday, 16 December 2026)", clickable = false),
            element(34, "Thursday, 17 December 2026", clickable = true),
            element(35, "Friday, 18 December 2026", clickable = true)
        )
        assertEquals(35, com.example.tamogachi.agent.perception.ElementTextMatcher.findBestMatch(elements, "18/12/2026")?.index)
        assertEquals(34, com.example.tamogachi.agent.perception.ElementTextMatcher.findBestMatch(elements, "17 Dec 2026")?.index)
        assertEquals(35, com.example.tamogachi.agent.perception.ElementTextMatcher.findBestMatch(elements, "December 18")?.index)

        assertEquals(
            com.example.tamogachi.agent.voice.LiveToolCallDeduplicator.canonicalSignature(
                LiveToolDeclarations.TOOL_TYPE_TEXT,
                mapOf("text" to "Nashik", "submit" to true)
            ),
            com.example.tamogachi.agent.voice.LiveToolCallDeduplicator.canonicalSignature(
                LiveToolDeclarations.TOOL_TYPE_TEXT,
                mapOf("text" to "Nashik", "submit" to false)
            )
        )
    }

    @Test
    fun `find_on_screen scrolls long lists to find 6am alarm and toggles only active row switch`() {
        var currentPage = 0
        val clickedIndices = mutableListOf<Int>()

        fun el(
            index: Int,
            type: String,
            label: String,
            top: Int,
            checkable: Boolean = false,
            checked: Boolean = false
        ) = com.example.tamogachi.agent.model.CompactElement(
            index = index,
            shortType = type,
            label = label,
            viewIdShort = null,
            bounds = com.example.tamogachi.agent.model.ElementBounds(
                if (checkable) 900 else 60,
                top,
                if (checkable) 1060 else 400,
                top + 120
            ),
            isClickable = true,
            isEditable = false,
            isScrollable = false,
            isFocused = false,
            isCheckable = checkable,
            isChecked = checked,
            isEnabled = true,
            isPassword = false
        )

        val pages = listOf(
            // Page 0: other alarms + an OFF 06:00 alarm (so toggle_off must keep scrolling to find the ON one)
            listOf(
                el(10, "TextView", "05:30 (05 30 )", top = 300),
                el(11, "Switch", "05 30 , Daily", top = 300, checkable = true, checked = false),
                el(13, "TextView", "06:00 (06 )", top = 600),
                el(21, "Switch", "06 , Every Monday", top = 600, checkable = true, checked = false),
                el(31, "TextView", "06:05 (06 05 )", top = 900),
                el(33, "Switch", "06 05 , Thu", top = 900, checkable = true, checked = true)
            ),
            // Page 1: contains the active 06:00 AM alarm (checked = true)
            listOf(
                el(24, "ViewGroup", "06 , Thursday, 17 December, On, Double tap to edit.", top = 900),
                el(25, "TextView", "06:00 (06 )", top = 900),
                el(27, "Switch", "06 , Thursday, 17 December", top = 900, checkable = true, checked = true),
                el(37, "TextView", "06:06 (06 06 )", top = 1300)
            )
        )

        val perceiver = object : com.example.tamogachi.agent.perception.ScreenPerceiver {
            override fun captureScreen() = com.example.tamogachi.agent.model.ScreenSnapshot(
                snapshotId = currentPage.toLong() + 1L,
                timestampMs = 1L,
                status = com.example.tamogachi.agent.model.PerceptionStatus.SUCCESS,
                packageName = "com.sec.android.app.clockpackage",
                windowTitle = "Clock",
                compactElements = pages[currentPage]
            )
            override fun latestSnapshot() = captureScreen()
        }
        val performer = object : com.example.tamogachi.agent.action.ActionPerformer {
            override suspend fun performBack() = com.example.tamogachi.agent.model.ActionResult(true, "BACK", "ok")
            override suspend fun performHome() = com.example.tamogachi.agent.model.ActionResult(true, "HOME", "ok")
            override suspend fun performRecents() = com.example.tamogachi.agent.model.ActionResult(true, "RECENTS", "ok")
            override suspend fun clickElementByIndex(index: Int): com.example.tamogachi.agent.model.ActionResult {
                clickedIndices.add(index)
                return com.example.tamogachi.agent.model.ActionResult(true, "CLICK($index)", "Clicked $index")
            }
            override suspend fun tapAt(x: Float, y: Float) = com.example.tamogachi.agent.model.ActionResult(true, "TAP", "ok")
            override suspend fun swipe(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long) =
                com.example.tamogachi.agent.model.ActionResult(true, "SWIPE", "ok")
            override suspend fun typeText(text: String) = com.example.tamogachi.agent.model.ActionResult(true, "TYPE", "ok")
            override suspend fun scrollForward(): com.example.tamogachi.agent.model.ActionResult {
                return if (currentPage < pages.lastIndex) {
                    currentPage++
                    com.example.tamogachi.agent.model.ActionResult(true, "SCROLL_F", "Scrolled page")
                } else {
                    com.example.tamogachi.agent.model.ActionResult(false, "SCROLL_F", "End")
                }
            }
            override suspend fun scrollBackward(): com.example.tamogachi.agent.model.ActionResult {
                return if (currentPage > 0) {
                    currentPage--
                    com.example.tamogachi.agent.model.ActionResult(true, "SCROLL_B", "Scrolled page")
                } else {
                    com.example.tamogachi.agent.model.ActionResult(false, "SCROLL_B", "Top")
                }
            }
            override suspend fun openApp(packageName: String) = com.example.tamogachi.agent.model.ActionResult(true, "OPEN", "ok")
            override suspend fun openSettingsPanel(settingKey: String) = com.example.tamogachi.agent.model.ActionResult(true, "PANEL", "ok")
        }

        val executor = com.example.tamogachi.agent.voice.LiveToolExecutor(
            perceiver = perceiver,
            actionPerformer = performer,
            isAccessibilityConnected = { true },
            isOverlayVisible = { true },
            isTaskRunning = { false },
            petStatsProvider = { PetStats() },
            onStartAutonomousGoal = { true },
            onStopAutonomousGoal = {},
            requestManualConfirmation = { _, _ -> true },
            onLogToolEvent = { _, _ -> }
        )

        kotlinx.coroutines.runBlocking {
            val res = executor.execute(
                com.example.tamogachi.agent.voice.LiveFunctionCall(
                    "find_6am",
                    LiveToolDeclarations.TOOL_FIND_ON_SCREEN,
                    mapOf("query" to "6 am", "action" to "toggle_off", "scroll_to_find" to true)
                )
            )
            @Suppress("UNCHECKED_CAST")
            val output = res.response["output"] as Map<String, Any?>
            assertEquals(true, output["success"])
            assertEquals("Should scroll to page 1 and toggle ONLY the ON 06:00 switch [27], not 06:05 or OFF [21]", listOf(27), clickedIndices)
        }
    }

    @Test
    fun `app package resolver matches Google Play Store, Playstore, and Samsung brand prefixes`() {
        val apps = listOf(
            "YouTube" to "com.google.android.youtube",
            "Play Store" to "com.android.vending",
            "Calculator" to "com.sec.android.app.popupcalculator",
            "Gallery" to "com.sec.android.gallery3d",
            "Clock" to "com.sec.android.app.clockpackage"
        )
        assertEquals("com.android.vending", com.example.tamogachi.agent.action.AppPackageResolver.resolvePackage("Google Play Store", apps))
        assertEquals("com.android.vending", com.example.tamogachi.agent.action.AppPackageResolver.resolvePackage("playstore", apps))
        assertEquals("com.sec.android.app.popupcalculator", com.example.tamogachi.agent.action.AppPackageResolver.resolvePackage("Calculator", apps))
        assertEquals("com.sec.android.gallery3d", com.example.tamogachi.agent.action.AppPackageResolver.resolvePackage("Samsung Gallery", apps))
    }

    @Test
    fun `continuous_scroll declaration and LiveToolExecutor start-stop-cancel routing work`() {
        val decl = LiveToolDeclarations.buildFunctionDeclarations()
            .firstOrNull { it["name"] == LiveToolDeclarations.TOOL_CONTINUOUS_SCROLL }
        assertTrue("continuous_scroll tool should be declared", decl != null)

        assertEquals(
            com.example.tamogachi.agent.voice.LiveToolCallDeduplicator.REPEATABLE_BURST_COOLDOWN_MS,
            com.example.tamogachi.agent.voice.LiveToolCallDeduplicator.cooldownForToolMs(LiveToolDeclarations.TOOL_CONTINUOUS_SCROLL)
        )

        val startedCalls = mutableListOf<Triple<String, String, Long?>>()
        var stopCalls = 0

        val perceiver = object : com.example.tamogachi.agent.perception.ScreenPerceiver {
            override fun captureScreen() = com.example.tamogachi.agent.model.ScreenSnapshot(
                snapshotId = 1L,
                timestampMs = 1L,
                status = com.example.tamogachi.agent.model.PerceptionStatus.SUCCESS,
                packageName = "com.sec.android.app.launcher",
                windowTitle = "Home",
                compactElements = emptyList()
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
        }

        val executor = com.example.tamogachi.agent.voice.LiveToolExecutor(
            perceiver = perceiver,
            actionPerformer = performer,
            isAccessibilityConnected = { true },
            isOverlayVisible = { true },
            isTaskRunning = { false },
            petStatsProvider = { PetStats() },
            onStartAutonomousGoal = { true },
            onStopAutonomousGoal = {},
            onStartContinuousScroll = { dir, mode, intervalMs ->
                startedCalls.add(Triple(dir, mode, intervalMs))
                true
            },
            onStopContinuousScroll = { stopCalls++ },
            requestManualConfirmation = { _, _ -> true },
            onLogToolEvent = { _, _ -> }
        )

        kotlinx.coroutines.runBlocking {
            val startRes = executor.execute(
                com.example.tamogachi.agent.voice.LiveFunctionCall(
                    "cs_start",
                    LiveToolDeclarations.TOOL_CONTINUOUS_SCROLL,
                    mapOf("action" to "start", "direction" to "left", "mode" to "pages", "interval_ms" to 1100)
                )
            )
            @Suppress("UNCHECKED_CAST")
            val startOut = startRes.response["output"] as Map<String, Any?>
            assertEquals(true, startOut["success"])
            assertEquals(true, startOut["scrolling"])
            assertEquals(listOf(Triple("left", "pages", 1100L)), startedCalls)
            assertEquals(0, stopCalls)

            // Another UI navigation tool automatically cancels continuous scroll first.
            executor.execute(
                com.example.tamogachi.agent.voice.LiveFunctionCall(
                    "cs_home",
                    LiveToolDeclarations.TOOL_PRESS_HOME,
                    emptyMap()
                )
            )
            assertEquals(1, stopCalls)

            val stopRes = executor.execute(
                com.example.tamogachi.agent.voice.LiveFunctionCall(
                    "cs_stop",
                    LiveToolDeclarations.TOOL_CONTINUOUS_SCROLL,
                    mapOf("action" to "stop")
                )
            )
            @Suppress("UNCHECKED_CAST")
            val stopOut = stopRes.response["output"] as Map<String, Any?>
            assertEquals(true, stopOut["success"])
            assertEquals(false, stopOut["scrolling"])
            assertEquals(2, stopCalls)
        }
    }

    @Test
    fun `safeRemainingTrackBufferMs never locks speaker gate after flush or stale drain`() {
        val rate = 24_000
        // Actively playing: 24,000 frames written, 12,000 played, last write 100ms ago -> 500ms remaining
        assertEquals(
            500L,
            PcmAudioMath.safeRemainingTrackBufferMs(
                totalWrittenFrames = 24_000L,
                playbackHeadFrames = 12_000L,
                sampleRateHz = rate,
                lastWriteAtMs = 1_000L,
                nowMs = 1_100L,
                maxDrainWindowMs = 2_200L
            )
        )

        // Post-flush barge-in race: lastWriteAtMs == 0L must immediately return 0ms even if framesWritten > 0
        assertEquals(
            0L,
            PcmAudioMath.safeRemainingTrackBufferMs(
                totalWrittenFrames = 4_800L,
                playbackHeadFrames = 0L,
                sampleRateHz = rate,
                lastWriteAtMs = 0L,
                nowMs = 1_100L,
                maxDrainWindowMs = 2_200L
            )
        )

        // Stale HAL playbackHeadPosition past drain timeout: must return 0ms so mic gate cannot lock forever
        assertEquals(
            0L,
            PcmAudioMath.safeRemainingTrackBufferMs(
                totalWrittenFrames = 4_800L,
                playbackHeadFrames = 0L,
                sampleRateHz = rate,
                lastWriteAtMs = 1_000L,
                nowMs = 3_500L,
                maxDrainWindowMs = 2_200L
            )
        )
    }

    @Test
    fun `type_text waits for delayed async stops and click_element rebinds shifted dynamic indices`() {
        val waitDecl = LiveToolDeclarations.buildFunctionDeclarations()
            .firstOrNull { it["name"] == LiveToolDeclarations.TOOL_WAIT_FOR_UI }
        assertTrue("wait_for_ui tool should be declared", waitDecl != null)

        fun el(
            idx: Int,
            type: String,
            label: String,
            editable: Boolean = false,
            clickable: Boolean = !editable
        ) = com.example.tamogachi.agent.model.CompactElement(
            index = idx,
            shortType = type,
            viewIdShort = null,
            label = label,
            bounds = com.example.tamogachi.agent.model.ElementBounds(0, idx * 100, 400, idx * 100 + 80),
            isClickable = clickable,
            isEditable = editable,
            isScrollable = false,
            isFocused = editable,
            isCheckable = false,
            isChecked = false,
            isEnabled = true,
            isPassword = false
        )

        var captureCall = 0
        var phase = "typing" // typing -> fetched -> shifted
        val clickedIndices = mutableListOf<Int>()
        val snapshots = listOf(
            // Snapshot #1 (typing baseline before async stops arrive)
            com.example.tamogachi.agent.model.ScreenSnapshot(
                snapshotId = 101L,
                timestampMs = 1L,
                status = com.example.tamogachi.agent.model.PerceptionStatus.SUCCESS,
                packageName = "com.itms_consumer.msrtc.msrtc",
                windowTitle = "Search Stop",
                compactElements = listOf(
                    el(0, "EditText", "Nandurbar", editable = true),
                    el(1, "ProgressBar", "Loading...", editable = false, clickable = false)
                )
            ),
            // Snapshot #2 (server fetched bus stops!)
            com.example.tamogachi.agent.model.ScreenSnapshot(
                snapshotId = 102L,
                timestampMs = 2L,
                status = com.example.tamogachi.agent.model.PerceptionStatus.SUCCESS,
                packageName = "com.itms_consumer.msrtc.msrtc",
                windowTitle = "Search Stop",
                compactElements = listOf(
                    el(0, "EditText", "Nandurbar", editable = true),
                    el(1, "TextView", "Nandurbar CBS"),
                    el(2, "TextView", "Nandurbar Bus Stand")
                )
            ),
            // Snapshot #3 (dynamic tree shift: banner inserted above, Nandurbar CBS shifted from [1] to [2]!)
            com.example.tamogachi.agent.model.ScreenSnapshot(
                snapshotId = 103L,
                timestampMs = 3L,
                status = com.example.tamogachi.agent.model.PerceptionStatus.SUCCESS,
                packageName = "com.itms_consumer.msrtc.msrtc",
                windowTitle = "Search Stop",
                compactElements = listOf(
                    el(0, "EditText", "Nandurbar", editable = true),
                    el(1, "TextView", "Recent Ad Banner"),
                    el(2, "TextView", "Nandurbar CBS"),
                    el(3, "TextView", "Nandurbar Bus Stand")
                )
            )
        )

        val perceiver = object : com.example.tamogachi.agent.perception.ScreenPerceiver {
            override fun captureScreen(): com.example.tamogachi.agent.model.ScreenSnapshot {
                captureCall++
                return when (phase) {
                    "typing" -> {
                        if (captureCall <= 2) snapshots[0] else snapshots[1]
                    }
                    "shifted" -> snapshots[2]
                    else -> snapshots[1]
                }
            }
            override fun latestSnapshot() = when (phase) {
                "shifted" -> snapshots[2]
                else -> snapshots[1]
            }
        }
        val performer = object : com.example.tamogachi.agent.action.ActionPerformer {
            override suspend fun performBack() = com.example.tamogachi.agent.model.ActionResult(true, "BACK", "ok")
            override suspend fun performHome() = com.example.tamogachi.agent.model.ActionResult(true, "HOME", "ok")
            override suspend fun performRecents() = com.example.tamogachi.agent.model.ActionResult(true, "RECENTS", "ok")
            override suspend fun clickElementByIndex(index: Int): com.example.tamogachi.agent.model.ActionResult {
                clickedIndices.add(index)
                return com.example.tamogachi.agent.model.ActionResult(true, "CLICK($index)", "Clicked [$index]")
            }
            override suspend fun tapAt(x: Float, y: Float) = com.example.tamogachi.agent.model.ActionResult(true, "TAP", "ok")
            override suspend fun swipe(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long) =
                com.example.tamogachi.agent.model.ActionResult(true, "SWIPE", "ok")
            override suspend fun typeText(text: String) = com.example.tamogachi.agent.model.ActionResult(true, "TYPE", "Typed")
            override suspend fun typeTextAndSubmit(text: String, submit: Boolean) =
                com.example.tamogachi.agent.model.ActionResult(true, "TYPE", "Typed '$text'")
            override suspend fun scrollForward() = com.example.tamogachi.agent.model.ActionResult(true, "SCROLL_F", "ok")
            override suspend fun scrollBackward() = com.example.tamogachi.agent.model.ActionResult(true, "SCROLL_B", "ok")
            override suspend fun openApp(packageName: String) = com.example.tamogachi.agent.model.ActionResult(true, "OPEN", "ok")
            override suspend fun openSettingsPanel(settingKey: String) = com.example.tamogachi.agent.model.ActionResult(true, "PANEL", "ok")
        }

        val executor = com.example.tamogachi.agent.voice.LiveToolExecutor(
            perceiver = perceiver,
            actionPerformer = performer,
            isAccessibilityConnected = { true },
            isOverlayVisible = { true },
            isTaskRunning = { false },
            petStatsProvider = { PetStats() },
            onStartAutonomousGoal = { true },
            onStopAutonomousGoal = {},
            requestManualConfirmation = { _, _ -> true },
            onLogToolEvent = { _, _ -> }
        )

        kotlinx.coroutines.runBlocking {
            // 1. Typing "Nandurbar" (submit=false) waits past Loading... and returns the populated stops!
            val typeRes = executor.execute(
                com.example.tamogachi.agent.voice.LiveFunctionCall(
                    "type_nandurbar",
                    LiveToolDeclarations.TOOL_TYPE_TEXT,
                    mapOf("text" to "Nandurbar", "submit" to false)
                )
            )
            @Suppress("UNCHECKED_CAST")
            val typeOut = typeRes.response["output"] as Map<String, Any?>
            val postScreen = typeOut["screen_compact_after"] as String
            assertTrue("Async suggestions should appear in post-type screen: $postScreen", postScreen.contains("Nandurbar CBS"))
            assertEquals(102L, typeOut["snapshot_id"])

            // 2. Dynamic banner shifts Nandurbar CBS from [1] to [2], while Gemini still calls click_element(1, snapshot_id=102)
            phase = "shifted"
            val clickRes = executor.execute(
                com.example.tamogachi.agent.voice.LiveFunctionCall(
                    "click_stop",
                    LiveToolDeclarations.TOOL_CLICK_ELEMENT,
                    mapOf("index" to 1, "snapshot_id" to 102)
                )
            )
            @Suppress("UNCHECKED_CAST")
            val clickOut = clickRes.response["output"] as Map<String, Any?>
            assertEquals(true, clickOut["success"])
            assertEquals("Should automatically rebind [1] -> [2] ('Nandurbar CBS'), never clicking Ad Banner [1]", listOf(2), clickedIndices)
        }
    }

    @Test
    fun `stale screen package change aborts misclick and open_app waits past launcher animation`() {
        fun el(idx: Int, label: String) = com.example.tamogachi.agent.model.CompactElement(
            index = idx,
            shortType = "TextView",
            viewIdShort = null,
            label = label,
            bounds = com.example.tamogachi.agent.model.ElementBounds(0, idx * 80, 400, idx * 80 + 70),
            isClickable = true,
            isEditable = false,
            isScrollable = false,
            isFocused = false,
            isCheckable = false,
            isChecked = false,
            isEnabled = true,
            isPassword = false
        )

        val msrtcSnap = com.example.tamogachi.agent.model.ScreenSnapshot(
            snapshotId = 201L,
            timestampMs = 1L,
            status = com.example.tamogachi.agent.model.PerceptionStatus.SUCCESS,
            packageName = "com.itms_consumer.msrtc.msrtc",
            windowTitle = "MSRTCN",
            compactElements = listOf(el(0, "From"), el(1, "To"))
        )
        val launcherMidTransitionSnap = com.example.tamogachi.agent.model.ScreenSnapshot(
            snapshotId = 202L,
            timestampMs = 2L,
            status = com.example.tamogachi.agent.model.PerceptionStatus.SUCCESS,
            packageName = "com.sec.android.app.launcher",
            windowTitle = "One UI Home",
            compactElements = listOf(el(0, "Zomato"))
        )
        val zomatoLoadedSnap = com.example.tamogachi.agent.model.ScreenSnapshot(
            snapshotId = 203L,
            timestampMs = 3L,
            status = com.example.tamogachi.agent.model.PerceptionStatus.SUCCESS,
            packageName = "com.application.zomato",
            windowTitle = "Zomato",
            compactElements = listOf(el(0, "Search"), el(1, "Delivery"), el(2, "Dining"), el(3, "Offers"))
        )

        var mode = "msrtc"
        var openAppReads = 0
        val clicks = mutableListOf<Int>()

        val perceiver = object : com.example.tamogachi.agent.perception.ScreenPerceiver {
            override fun captureScreen() = when (mode) {
                "msrtc" -> msrtcSnap
                "launcher" -> launcherMidTransitionSnap
                else -> {
                    openAppReads++
                    if (openAppReads == 1) launcherMidTransitionSnap else zomatoLoadedSnap
                }
            }
            override fun latestSnapshot() = when (mode) {
                "msrtc" -> msrtcSnap
                "launcher" -> launcherMidTransitionSnap
                else -> if (openAppReads <= 1) launcherMidTransitionSnap else zomatoLoadedSnap
            }
        }
        val performer = object : com.example.tamogachi.agent.action.ActionPerformer {
            override suspend fun performBack() = com.example.tamogachi.agent.model.ActionResult(true, "BACK", "ok")
            override suspend fun performHome() = com.example.tamogachi.agent.model.ActionResult(true, "HOME", "ok")
            override suspend fun performRecents() = com.example.tamogachi.agent.model.ActionResult(true, "RECENTS", "ok")
            override suspend fun clickElementByIndex(index: Int): com.example.tamogachi.agent.model.ActionResult {
                clicks.add(index)
                return com.example.tamogachi.agent.model.ActionResult(true, "CLICK($index)", "ok")
            }
            override suspend fun tapAt(x: Float, y: Float) = com.example.tamogachi.agent.model.ActionResult(true, "TAP", "ok")
            override suspend fun swipe(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long) =
                com.example.tamogachi.agent.model.ActionResult(true, "SWIPE", "ok")
            override suspend fun typeText(text: String) = com.example.tamogachi.agent.model.ActionResult(true, "TYPE", "ok")
            override suspend fun scrollForward() = com.example.tamogachi.agent.model.ActionResult(true, "SCROLL_F", "ok")
            override suspend fun scrollBackward() = com.example.tamogachi.agent.model.ActionResult(true, "SCROLL_B", "ok")
            override suspend fun openApp(packageName: String) =
                com.example.tamogachi.agent.model.ActionResult(true, "OPEN_APP($packageName)", "Launched $packageName")
            override suspend fun openSettingsPanel(settingKey: String) = com.example.tamogachi.agent.model.ActionResult(true, "PANEL", "ok")
        }

        val executor = com.example.tamogachi.agent.voice.LiveToolExecutor(
            perceiver = perceiver,
            actionPerformer = performer,
            isAccessibilityConnected = { true },
            isOverlayVisible = { true },
            isTaskRunning = { false },
            petStatsProvider = { PetStats() },
            onStartAutonomousGoal = { true },
            onStopAutonomousGoal = {},
            requestManualConfirmation = { _, _ -> true },
            onLogToolEvent = { _, _ -> }
        )

        kotlinx.coroutines.runBlocking {
            // 1. Model sees MSRTCN (201), then phone switches externally to Launcher before click_element(0).
            executor.execute(com.example.tamogachi.agent.voice.LiveFunctionCall("g1", LiveToolDeclarations.TOOL_GET_SCREEN_STATE))
            mode = "launcher"
            val staleClick = executor.execute(
                com.example.tamogachi.agent.voice.LiveFunctionCall(
                    "c_stale",
                    LiveToolDeclarations.TOOL_CLICK_ELEMENT,
                    mapOf("index" to 0, "snapshot_id" to 201)
                )
            )
            @Suppress("UNCHECKED_CAST")
            val staleOut = staleClick.response["output"] as Map<String, Any?>
            assertEquals(false, staleOut["success"])
            assertEquals(true, staleOut["stale_screen_detected"])
            assertTrue("Should NOT click wrong screen index", clicks.isEmpty())
            assertEquals("com.sec.android.app.launcher", staleOut["package_name"])

            // 2. open_app('Zomato') should wait past mid-transition launcher frame and return com.application.zomato!
            mode = "opening_zomato"
            val openRes = executor.execute(
                com.example.tamogachi.agent.voice.LiveFunctionCall(
                    "open_z",
                    LiveToolDeclarations.TOOL_OPEN_APP,
                    mapOf("package_name" to "Zomato")
                )
            )
            @Suppress("UNCHECKED_CAST")
            val openOut = openRes.response["output"] as Map<String, Any?>
            assertEquals(true, openOut["success"])
            assertEquals("com.application.zomato", openOut["package_name"])
            assertEquals(203L, openOut["snapshot_id"])
        }
    }

    @Test
    fun `punctuation tolerant ElementTextMatcher and HOME-RECENTS transition settle work`() {
        fun el(idx: Int, label: String, clickable: Boolean = true) = com.example.tamogachi.agent.model.CompactElement(
            index = idx,
            shortType = "TextView",
            viewIdShort = null,
            label = label,
            bounds = com.example.tamogachi.agent.model.ElementBounds(0, idx * 80, 400, idx * 80 + 70),
            isClickable = clickable,
            isEditable = false,
            isScrollable = false,
            isFocused = false,
            isCheckable = false,
            isChecked = false,
            isEnabled = true,
            isPassword = false
        )

        val sortOptions = listOf(
            el(2, "Sort", clickable = false),
            el(8, "What's new"),
            el(12, "Price - high to low"),
            el(24, "Price - low to high")
        )
        val matched = com.example.tamogachi.agent.perception.ElementTextMatcher.findBestMatch(sortOptions, "Price: Low to High")
        assertEquals("Should match 'Price - low to high' despite ':' vs '-'", 24, matched?.index)

        val myntraClosing = com.example.tamogachi.agent.model.ScreenSnapshot(
            snapshotId = 301L,
            timestampMs = 1L,
            status = com.example.tamogachi.agent.model.PerceptionStatus.SUCCESS,
            packageName = "com.myntra.android",
            windowTitle = "Myntra",
            compactElements = listOf(el(0, "Sort"), el(1, "Filter"), el(2, "Men"), el(3, "Sneakers"))
        )
        val homeSettled = com.example.tamogachi.agent.model.ScreenSnapshot(
            snapshotId = 302L,
            timestampMs = 2L,
            status = com.example.tamogachi.agent.model.PerceptionStatus.SUCCESS,
            packageName = "com.sec.android.app.launcher",
            windowTitle = "One UI Home",
            compactElements = listOf(el(0, "Phone"), el(1, "Play Store"), el(2, "Clock"), el(3, "Camera"))
        )
        val noActiveWindow = com.example.tamogachi.agent.model.ScreenSnapshot(
            snapshotId = 303L,
            timestampMs = 3L,
            status = com.example.tamogachi.agent.model.PerceptionStatus.NO_ACTIVE_WINDOW,
            packageName = null,
            windowTitle = null,
            compactElements = emptyList()
        )
        val recentsSettled = com.example.tamogachi.agent.model.ScreenSnapshot(
            snapshotId = 304L,
            timestampMs = 4L,
            status = com.example.tamogachi.agent.model.PerceptionStatus.SUCCESS,
            packageName = "com.sec.android.app.launcher",
            windowTitle = "One UI Home",
            compactElements = listOf(el(6, "Close all"), el(7, "Play Store"))
        )

        var scenario = "home"
        var callNum = 0
        val perceiver = object : com.example.tamogachi.agent.perception.ScreenPerceiver {
            override fun captureScreen(): com.example.tamogachi.agent.model.ScreenSnapshot {
                callNum++
                return when (scenario) {
                    "home" -> if (callNum == 1) myntraClosing else homeSettled
                    else -> if (callNum == 1) noActiveWindow else recentsSettled
                }
            }
            override fun latestSnapshot() = when (scenario) {
                "home" -> myntraClosing
                else -> homeSettled
            }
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
        }

        val executor = com.example.tamogachi.agent.voice.LiveToolExecutor(
            perceiver = perceiver,
            actionPerformer = performer,
            isAccessibilityConnected = { true },
            isOverlayVisible = { true },
            isTaskRunning = { false },
            petStatsProvider = { PetStats() },
            onStartAutonomousGoal = { true },
            onStopAutonomousGoal = {},
            requestManualConfirmation = { _, _ -> true },
            onLogToolEvent = { _, _ -> }
        )

        kotlinx.coroutines.runBlocking {
            val homeRes = executor.execute(com.example.tamogachi.agent.voice.LiveFunctionCall("h1", LiveToolDeclarations.TOOL_PRESS_HOME))
            @Suppress("UNCHECKED_CAST")
            val homeOut = homeRes.response["output"] as Map<String, Any?>
            assertEquals("com.sec.android.app.launcher", homeOut["package_name"])
            assertEquals(302L, homeOut["snapshot_id"])

            scenario = "recents"
            callNum = 0
            val recentsRes = executor.execute(com.example.tamogachi.agent.voice.LiveFunctionCall("r1", LiveToolDeclarations.TOOL_PRESS_RECENTS))
            @Suppress("UNCHECKED_CAST")
            val recentsOut = recentsRes.response["output"] as Map<String, Any?>
            assertEquals("com.sec.android.app.launcher", recentsOut["package_name"])
            assertEquals(304L, recentsOut["snapshot_id"])
            assertTrue((recentsOut["screen_compact_after"] as String).contains("Close all"))
        }
    }

    @Test
    fun `youtube miniplayer settles before press_back returns and guards shifted search_query index`() {
        fun el(
            idx: Int,
            type: String,
            label: String?,
            viewId: String?,
            bounds: com.example.tamogachi.agent.model.ElementBounds,
            clickable: Boolean = true
        ) = com.example.tamogachi.agent.model.CompactElement(
            index = idx,
            shortType = type,
            label = label,
            viewIdShort = viewId,
            bounds = bounds,
            isClickable = clickable,
            isEditable = false,
            isScrollable = false,
            isFocused = false,
            isCheckable = false,
            isChecked = false,
            isEnabled = true,
            isPassword = false
        )

        val miniBounds = com.example.tamogachi.agent.model.ElementBounds(555, 1910, 1059, 2193)
        val searchBounds = com.example.tamogachi.agent.model.ElementBounds(147, 104, 723, 188)

        val watchFullSnap = com.example.tamogachi.agent.model.ScreenSnapshot(
            snapshotId = 400L,
            timestampMs = 1L,
            status = com.example.tamogachi.agent.model.PerceptionStatus.SUCCESS,
            packageName = "com.google.android.youtube",
            windowTitle = "YouTube",
            compactElements = listOf(
                el(0, "FrameLayout", "Video player", "watch_player", com.example.tamogachi.agent.model.ElementBounds(0, 83, 1080, 691), clickable = false),
                el(1, "ViewGroup", "Video player overlay (tap for controls)", "player_overlays", com.example.tamogachi.agent.model.ElementBounds(0, 83, 1080, 691))
            )
        )
        // Transient mid-inflation snapshot (#25 style): mini watch box exists, no modern_miniplayer_close yet, search_query is [3].
        val transientMiniSnap = com.example.tamogachi.agent.model.ScreenSnapshot(
            snapshotId = 401L,
            timestampMs = 2L,
            status = com.example.tamogachi.agent.model.PerceptionStatus.SUCCESS,
            packageName = "com.google.android.youtube",
            windowTitle = "YouTube",
            compactElements = listOf(
                el(0, "FrameLayout", "Video player", "watch_player", miniBounds, clickable = false),
                el(1, "ViewGroup", "Minimised player overlay (tapping expands video)", "player_overlays", miniBounds),
                el(2, "ImageButton", "Navigate up", null, com.example.tamogachi.agent.model.ElementBounds(0, 83, 147, 209)),
                el(3, "TextView", "Java tutorial", "search_query", searchBounds)
            )
        )
        // Settled miniplayer snapshot (#26 style): modern_miniplayer_close inflated, #search_query moved to [8], #player_overlays at [3].
        val settledMiniSnap = com.example.tamogachi.agent.model.ScreenSnapshot(
            snapshotId = 402L,
            timestampMs = 3L,
            status = com.example.tamogachi.agent.model.PerceptionStatus.SUCCESS,
            packageName = "com.google.android.youtube",
            windowTitle = "YouTube",
            compactElements = listOf(
                el(0, "SeekBar", "2:46", "floaty_bar_time_bar_view", miniBounds),
                el(1, "FrameLayout", "Minimised player", "floaty_bar_controls_view", miniBounds),
                el(2, "FrameLayout", "Video player", "watch_player", miniBounds, clickable = false),
                el(3, "ViewGroup", "Minimised player overlay (tapping expands video)", "player_overlays", miniBounds),
                el(4, "ViewGroup", "Minimised player", null, miniBounds, clickable = false),
                el(5, "ImageView", "Play video", "modern_miniplayer_overlay_action_button", miniBounds),
                el(6, "ImageView", "Close minimised player", "modern_miniplayer_close", miniBounds),
                el(7, "ImageButton", "Navigate up", null, com.example.tamogachi.agent.model.ElementBounds(0, 83, 147, 209)),
                el(8, "TextView", "Java tutorial", "search_query", searchBounds)
            )
        )

        var readsAfterBack = 0
        var settledPhase = false
        val clickedIndices = mutableListOf<Int>()
        val perceiver = object : com.example.tamogachi.agent.perception.ScreenPerceiver {
            override fun captureScreen(): com.example.tamogachi.agent.model.ScreenSnapshot {
                if (settledPhase) return settledMiniSnap
                readsAfterBack++
                return if (readsAfterBack == 1) transientMiniSnap else settledMiniSnap
            }
            override fun latestSnapshot() = if (settledPhase) settledMiniSnap else watchFullSnap
        }
        val performer = object : com.example.tamogachi.agent.action.ActionPerformer {
            override suspend fun performBack() = com.example.tamogachi.agent.model.ActionResult(true, "BACK", "ok")
            override suspend fun performHome() = com.example.tamogachi.agent.model.ActionResult(true, "HOME", "ok")
            override suspend fun performRecents() = com.example.tamogachi.agent.model.ActionResult(true, "RECENTS", "ok")
            override suspend fun clickElementByIndex(index: Int): com.example.tamogachi.agent.model.ActionResult {
                clickedIndices.add(index)
                return com.example.tamogachi.agent.model.ActionResult(true, "CLICK($index)", "ok")
            }
            override suspend fun tapAt(x: Float, y: Float) = com.example.tamogachi.agent.model.ActionResult(true, "TAP", "ok")
            override suspend fun swipe(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long) =
                com.example.tamogachi.agent.model.ActionResult(true, "SWIPE", "ok")
            override suspend fun typeText(text: String) = com.example.tamogachi.agent.model.ActionResult(true, "TYPE", "ok")
            override suspend fun scrollForward() = com.example.tamogachi.agent.model.ActionResult(true, "SCROLL_F", "ok")
            override suspend fun scrollBackward() = com.example.tamogachi.agent.model.ActionResult(true, "SCROLL_B", "ok")
            override suspend fun openApp(packageName: String) = com.example.tamogachi.agent.model.ActionResult(true, "OPEN", "ok")
            override suspend fun openSettingsPanel(settingKey: String) = com.example.tamogachi.agent.model.ActionResult(true, "PANEL", "ok")
        }

        val executor = com.example.tamogachi.agent.voice.LiveToolExecutor(
            perceiver = perceiver,
            actionPerformer = performer,
            isAccessibilityConnected = { true },
            isOverlayVisible = { true },
            isTaskRunning = { false },
            petStatsProvider = { PetStats() },
            onStartAutonomousGoal = { true },
            onStopAutonomousGoal = {},
            requestManualConfirmation = { _, _ -> true },
            onLogToolEvent = { _, _ -> }
        )

        kotlinx.coroutines.runBlocking {
            // 1. press_back must wait past the transient miniplayer state and return settledMiniSnap (402).
            val backRes = executor.execute(com.example.tamogachi.agent.voice.LiveFunctionCall("b1", LiveToolDeclarations.TOOL_PRESS_BACK))
            @Suppress("UNCHECKED_CAST")
            val backOut = backRes.response["output"] as Map<String, Any?>
            assertEquals(402L, backOut["snapshot_id"])
            assertTrue((backOut["screen_compact_after"] as String).contains("Close minimised player"))

            // 2. If click_element targets [3] with expected_label='Java tutorial', it rebinds [3]->[8] instead of tapping #player_overlays.
            settledPhase = true
            val reboundClick = executor.execute(
                com.example.tamogachi.agent.voice.LiveFunctionCall(
                    "c1",
                    LiveToolDeclarations.TOOL_CLICK_ELEMENT,
                    mapOf("index" to 3, "expected_label" to "Java tutorial", "snapshot_id" to 402)
                )
            )
            @Suppress("UNCHECKED_CAST")
            val clickOut = reboundClick.response["output"] as Map<String, Any?>
            assertEquals(true, clickOut["success"])
            assertEquals("Must rebind [3]->[8] (#search_query), NEVER tapping #player_overlays [3]", listOf(8), clickedIndices)
        }
    }

    @Test
    fun `bye bye disconnect, verbal approval pin, notifications, and clipboard tools work safely`() {
        // 1. ApprovalPinMatcher spoken & spaced digit normalization
        assertTrue(com.example.tamogachi.agent.safety.ApprovalPinMatcher.matches("4820", "four eight two zero"))
        assertTrue(com.example.tamogachi.agent.safety.ApprovalPinMatcher.matches("0709", "oh seven zero nine"))
        assertTrue(com.example.tamogachi.agent.safety.ApprovalPinMatcher.matches("1234", "ek do teen char"))
        assertEquals(false, com.example.tamogachi.agent.safety.ApprovalPinMatcher.matches("1234", "9999"))
        assertEquals(false, com.example.tamogachi.agent.safety.ApprovalPinMatcher.matches("1234", "no"))

        // 2. NotificationFeedStore filtering & clearable matching
        val notifStore = com.example.tamogachi.agent.perception.NotificationFeedStore()
        notifStore.replaceAll(
            listOf(
                com.example.tamogachi.agent.perception.CapturedNotification(
                    key = "k1",
                    packageName = "com.whatsapp",
                    appName = "WhatsApp",
                    title = "Mom",
                    text = "Call me later",
                    subText = null,
                    category = "msg",
                    postTimeMs = 200L,
                    isOngoing = false,
                    isClearable = true
                ),
                com.example.tamogachi.agent.perception.CapturedNotification(
                    key = "k2",
                    packageName = "com.spotify.music",
                    appName = "Spotify",
                    title = "Playing",
                    text = "Lo-fi",
                    subText = null,
                    category = "transport",
                    postTimeMs = 300L,
                    isOngoing = true,
                    isClearable = false
                )
            )
        )
        assertEquals(1, notifStore.query(limit = 10, filter = null, includeOngoing = false).size)
        assertEquals("k1", notifStore.findBestKeyForDismiss("whatsapp")?.key)

        // 3. Tool declarations + end_live_conversation + challenge PIN + tap Approve + clipboard + read_notifications
        val declNames = LiveToolDeclarations.buildFunctionDeclarations().map { it["name"] }.toSet()
        assertTrue(LiveToolDeclarations.TOOL_END_LIVE_CONVERSATION in declNames)
        assertTrue(LiveToolDeclarations.TOOL_VERIFY_APPROVAL_PIN in declNames)
        assertTrue(LiveToolDeclarations.TOOL_READ_NOTIFICATIONS in declNames)
        assertTrue(LiveToolDeclarations.TOOL_DISMISS_NOTIFICATION in declNames)
        assertTrue(LiveToolDeclarations.TOOL_CLIPBOARD_ACTION in declNames)

        var endedLiveCount = 0
        var shownConfirmations = 0
        var clearedConfirmations = 0
        var executedSensitiveCount = 0
        val clipCalls = mutableListOf<Triple<String, String?, Int?>>()

        val snap = com.example.tamogachi.agent.model.ScreenSnapshot(
            snapshotId = 501L,
            timestampMs = 1L,
            status = com.example.tamogachi.agent.model.PerceptionStatus.SUCCESS,
            packageName = "com.android.settings",
            windowTitle = "App info"
        )
        val perceiver = object : com.example.tamogachi.agent.perception.ScreenPerceiver {
            override fun captureScreen() = snap
            override fun latestSnapshot() = snap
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
            override suspend fun openApp(packageName: String): com.example.tamogachi.agent.model.ActionResult {
                executedSensitiveCount++
                return com.example.tamogachi.agent.model.ActionResult(true, "OPEN_APP", "Opened $packageName")
            }
            override suspend fun openSettingsPanel(settingKey: String) = com.example.tamogachi.agent.model.ActionResult(true, "PANEL", "ok")
            override suspend fun clipboardAction(action: String, text: String?, index: Int?): com.example.tamogachi.agent.model.ActionResult {
                clipCalls.add(Triple(action, text, index))
                return com.example.tamogachi.agent.model.ActionResult(true, "CLIPBOARD", "clipboard ok")
            }
        }

        val executor = com.example.tamogachi.agent.voice.LiveToolExecutor(
            perceiver = perceiver,
            actionPerformer = performer,
            isAccessibilityConnected = { true },
            isOverlayVisible = { true },
            isTaskRunning = { false },
            petStatsProvider = { PetStats() },
            onStartAutonomousGoal = { true },
            onStopAutonomousGoal = {},
            onEndLiveSession = { endedLiveCount++ },
            hasApprovalPin = { true },
            verifyApprovalPin = { candidate ->
                com.example.tamogachi.agent.safety.ApprovalPinMatcher.matches("4820", candidate)
            },
            onShowExternalConfirmation = { _, _ -> shownConfirmations++ },
            onClearExternalConfirmation = { clearedConfirmations++ },
            isNotificationAccessEnabled = { true },
            onReadNotifications = { limit, filter, ongoing -> notifStore.query(limit, filter, ongoing) },
            onDismissNotification = { key ->
                notifStore.findBestKeyForDismiss(key)?.let {
                    notifStore.remove(it.key)
                    true to "Dismissed"
                } ?: (false to "Not found")
            },
            requestManualConfirmation = { _, _ -> false },
            onLogToolEvent = { _, _ -> }
        )

        kotlinx.coroutines.runBlocking {
            // A. Sensitive action pauses with awaiting_approval=true (non-blocking)
            val bankRes = executor.execute(
                com.example.tamogachi.agent.voice.LiveFunctionCall(
                    "bank1",
                    LiveToolDeclarations.TOOL_OPEN_APP,
                    mapOf("package_name" to "com.phonepe.app")
                )
            )
            @Suppress("UNCHECKED_CAST")
            val bankOut = bankRes.response["output"] as Map<String, Any?>
            assertEquals(false, bankOut["success"])
            assertEquals(true, bankOut["awaiting_approval"])
            assertEquals(true, bankOut["pin_configured"])
            assertEquals(1, shownConfirmations)
            assertEquals(0, executedSensitiveCount)

            // B. Wrong spoken PIN is rejected and action stays paused
            val badPinRes = executor.execute(
                com.example.tamogachi.agent.voice.LiveFunctionCall(
                    "pin_bad",
                    LiveToolDeclarations.TOOL_VERIFY_APPROVAL_PIN,
                    mapOf("pin" to "1111")
                )
            )
            @Suppress("UNCHECKED_CAST")
            val badOut = badPinRes.response["output"] as Map<String, Any?>
            assertEquals(false, badOut["pin_valid"])
            assertEquals(2, badOut["attempts_remaining"])
            assertEquals(0, executedSensitiveCount)

            // C. Correct spoken PIN unlocks and runs pending action immediately
            val goodPinRes = executor.execute(
                com.example.tamogachi.agent.voice.LiveFunctionCall(
                    "pin_ok",
                    LiveToolDeclarations.TOOL_VERIFY_APPROVAL_PIN,
                    mapOf("pin" to "four eight two zero")
                )
            )
            @Suppress("UNCHECKED_CAST")
            val goodOut = goodPinRes.response["output"] as Map<String, Any?>
            assertEquals(true, goodOut["success"])
            assertEquals(true, goodOut["pin_valid"])
            assertEquals(1, executedSensitiveCount)
            assertEquals(1, clearedConfirmations)

            // D. Physical Approve button tap also executes a paused sensitive action
            executor.execute(
                com.example.tamogachi.agent.voice.LiveFunctionCall(
                    "bank2",
                    LiveToolDeclarations.TOOL_OPEN_APP,
                    mapOf("package_name" to "com.google.android.apps.nbu.paisa.user")
                )
            )
            val manualOutcome = executor.resolvePendingSensitiveAction(true)
            assertEquals(true, manualOutcome?.approved)
            assertEquals(2, executedSensitiveCount)

            // E. Notifications read + clipboard copy + bye-bye disconnect
            val notifRes = executor.execute(
                com.example.tamogachi.agent.voice.LiveFunctionCall("n1", LiveToolDeclarations.TOOL_READ_NOTIFICATIONS)
            )
            @Suppress("UNCHECKED_CAST")
            val notifOut = notifRes.response["output"] as Map<String, Any?>
            assertEquals(1, notifOut["count"])

            executor.execute(
                com.example.tamogachi.agent.voice.LiveFunctionCall(
                    "clip1",
                    LiveToolDeclarations.TOOL_CLIPBOARD_ACTION,
                    mapOf("action" to "copy", "text" to "Hello")
                )
            )
            assertEquals(listOf(Triple("copy", "Hello", null)), clipCalls)

            val byeRes = executor.execute(
                com.example.tamogachi.agent.voice.LiveFunctionCall("bye1", LiveToolDeclarations.TOOL_END_LIVE_CONVERSATION)
            )
            @Suppress("UNCHECKED_CAST")
            val byeOut = byeRes.response["output"] as Map<String, Any?>
            assertEquals(true, byeOut["closing"])
            assertEquals(1, endedLiveCount)
        }
    }
}
