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

        assertTrue(setup.containsKey("inputAudioTranscription"))
        assertTrue(setup.containsKey("outputAudioTranscription"))
        assertTrue(setup.containsKey("systemInstruction"))

        val tools = setup["tools"] as List<Map<String, Any?>>
        val fnList = tools.first()["functionDeclarations"] as List<Map<String, Any?>>
        val declaredNames = fnList.map { it["name"] as String }.toSet()
        assertTrue(LiveToolDeclarations.TOOL_RUN_PHONE_TASK in declaredNames)
        assertTrue(LiveToolDeclarations.TOOL_OPEN_APP in declaredNames)
        assertTrue(LiveToolDeclarations.TOOL_CLICK_ELEMENT in declaredNames)
        assertTrue(LiveToolDeclarations.TOOL_GET_SCREEN_STATE in declaredNames)
    }

    @Test
    @Suppress("UNCHECKED_CAST")
    fun `realtime audio, audioStreamEnd, and tool response serialization follow BidiGenerateContent schema`() {
        val audioRaw = GeminiLiveProtocol.buildRealtimeAudioJson("AAAA")
        val audioRoot = SimpleJson.parseObject(audioRaw)
        val realtime = audioRoot["realtimeInput"] as Map<String, Any?>
        val audioObj = realtime["audio"] as Map<String, Any?>
        assertEquals("audio/pcm;rate=16000", audioObj["mimeType"])
        assertEquals("AAAA", audioObj["data"])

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
}
