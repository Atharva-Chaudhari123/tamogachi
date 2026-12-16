package com.example.tamogachi.agent.voice

import com.example.tamogachi.agent.pet.PetStats
import com.example.tamogachi.agent.util.SimpleJson

/**
 * Function call requested by the Gemini Live server via `toolCall.functionCalls`.
 */
data class LiveFunctionCall(
    val id: String,
    val name: String,
    val args: Map<String, Any?> = emptyMap()
)

/**
 * Events decoded from incoming `BidiGenerateContent` WebSocket messages.
 */
sealed class LiveServerEvent {
    data object SetupComplete : LiveServerEvent()
    data class ModelAudioChunk(val base64Pcm: String, val mimeType: String) : LiveServerEvent()
    data class InputTranscription(val text: String) : LiveServerEvent()
    data class OutputTranscription(val text: String) : LiveServerEvent()
    data object Interrupted : LiveServerEvent()
    data object TurnComplete : LiveServerEvent()
    data class ToolCallRequested(val calls: List<LiveFunctionCall>) : LiveServerEvent()
    data class ToolCallCancelled(val ids: List<String>) : LiveServerEvent()
    data class GoAway(val timeLeft: String?) : LiveServerEvent()
    data class ServerError(val message: String) : LiveServerEvent()
    data class ParseError(val reason: String) : LiveServerEvent()
}

/**
 * Pure Kotlin wire encoder/decoder for Gemini Live API (`BidiGenerateContent`).
 * Completely independent of Android framework classes so it is fast and JVM unit-testable.
 */
object GeminiLiveProtocol {

    const val WS_BASE_URL =
        "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    const val INPUT_AUDIO_MIME_TYPE = "audio/pcm;rate=16000"
    const val INPUT_VIDEO_MIME_TYPE = "image/jpeg"
    const val DEFAULT_LIVE_MAX_OUTPUT_TOKENS = 512

    fun normalizeModelResource(modelName: String): String {
        val clean = modelName.trim().ifEmpty { "gemini-4-live" }
        return if (clean.startsWith("models/")) clean else "models/$clean"
    }

    /**
     * Builds the mandatory first `setup` payload sent immediately after opening the WebSocket.
     */
    fun buildSetupJson(
        modelName: String,
        voiceName: String,
        petStats: PetStats,
        recognitionLanguage: String = "en-IN",
        includeTools: Boolean = true,
        compressionTriggerTokens: Int = com.example.tamogachi.agent.config.AgentSettings.DEFAULT_COMPRESSION_TRIGGER_TOKENS
    ): String {
        val systemText = PetPersonalityPrompt.buildLiveSystemInstruction(
            petStats = petStats,
            recognitionLanguage = recognitionLanguage
        )

        val setupMap = linkedMapOf<String, Any?>(
            "model" to normalizeModelResource(modelName),
            "generationConfig" to linkedMapOf(
                "responseModalities" to listOf("AUDIO"),
                "maxOutputTokens" to DEFAULT_LIVE_MAX_OUTPUT_TOKENS,
                "speechConfig" to linkedMapOf(
                    "voiceConfig" to linkedMapOf(
                        "prebuiltVoiceConfig" to linkedMapOf(
                            "voiceName" to voiceName.trim().ifEmpty { "Aoede" }
                        )
                    )
                )
            ),
            "contextWindowCompression" to linkedMapOf(
                "triggerTokens" to compressionTriggerTokens,
                "slidingWindow" to emptyMap<String, Any?>()
            ),
            "inputAudioTranscription" to emptyMap<String, Any?>(),
            "outputAudioTranscription" to emptyMap<String, Any?>(),
            "systemInstruction" to linkedMapOf(
                "parts" to listOf(linkedMapOf("text" to systemText))
            )
        )

        if (includeTools) {
            setupMap["tools"] = listOf(
                linkedMapOf("functionDeclarations" to LiveToolDeclarations.buildFunctionDeclarations())
            )
        }

        return SimpleJson.stringify(linkedMapOf("setup" to setupMap))
    }

    /**
     * Encodes one base64 16 kHz mono little-endian PCM chunk using the current `realtimeInput.audio` schema.
     */
    fun buildRealtimeAudioJson(base64Pcm: String): String = SimpleJson.stringify(
        linkedMapOf(
            "realtimeInput" to linkedMapOf(
                "audio" to linkedMapOf(
                    "mimeType" to INPUT_AUDIO_MIME_TYPE,
                    "data" to base64Pcm
                )
            )
        )
    )

    /**
     * Encodes one compressed JPEG screen frame using the current `realtimeInput.video` schema.
     */
    fun buildRealtimeVideoJson(base64Jpeg: String): String = SimpleJson.stringify(
        linkedMapOf(
            "realtimeInput" to linkedMapOf(
                "video" to linkedMapOf(
                    "mimeType" to INPUT_VIDEO_MIME_TYPE,
                    "data" to base64Jpeg
                )
            )
        )
    )

    /**
     * Signals end-of-audio stream when user mutes/finishes speaking so buffered audio flushes cleanly.
     */
    fun buildAudioStreamEndJson(): String = SimpleJson.stringify(
        linkedMapOf(
            "realtimeInput" to linkedMapOf(
                "audioStreamEnd" to true
            )
        )
    )

    /**
     * Sends a typed user message inside the active Live session so text & voice share context.
     */
    fun buildClientTextTurnJson(text: String): String = SimpleJson.stringify(
        linkedMapOf(
            "clientContent" to linkedMapOf(
                "turns" to listOf(
                    linkedMapOf(
                        "role" to "user",
                        "parts" to listOf(linkedMapOf("text" to text))
                    )
                ),
                "turnComplete" to true
            )
        )
    )

    /**
     * Formats one or more completed function responses for `toolResponse`.
     */
    fun buildToolResponseJson(
        responses: List<LiveToolResponseItem>
    ): String {
        val items = responses.map { item ->
            linkedMapOf(
                "id" to item.id,
                "name" to item.name,
                "response" to item.response
            )
        }
        return SimpleJson.stringify(
            linkedMapOf(
                "toolResponse" to linkedMapOf(
                    "functionResponses" to items
                )
            )
        )
    }

    /**
     * Parses one incoming WebSocket frame into zero or more ordered [LiveServerEvent] items.
     */
    @Suppress("UNCHECKED_CAST")
    fun parseServerMessage(rawJson: String): List<LiveServerEvent> {
        val root = try {
            SimpleJson.parseObject(rawJson)
        } catch (e: Exception) {
            return listOf(LiveServerEvent.ParseError("Malformed Live JSON: ${e.message}"))
        }

        val events = mutableListOf<LiveServerEvent>()

        val err = root["error"] as? Map<String, Any?>
        if (err != null) {
            val code = err["code"]?.toString()
            val msg = (err["message"] as? String) ?: err.toString()
            events.add(
                LiveServerEvent.ServerError(
                    if (code != null) "Gemini Live error ($code): $msg" else "Gemini Live error: $msg"
                )
            )
        }

        if (root.containsKey("setupComplete")) {
            events.add(LiveServerEvent.SetupComplete)
        }

        val goAway = root["goAway"] as? Map<String, Any?>
        if (goAway != null) {
            events.add(LiveServerEvent.GoAway(goAway["timeLeft"] as? String))
        }

        val toolCall = root["toolCall"] as? Map<String, Any?>
        if (toolCall != null) {
            val rawCalls = (toolCall["functionCalls"] as? List<*>) ?: emptyList<Any?>()
            val parsedCalls = rawCalls.mapNotNull { entry ->
                val callMap = entry as? Map<String, Any?> ?: return@mapNotNull null
                val name = (callMap["name"] as? String)?.trim().orEmpty()
                if (name.isEmpty()) return@mapNotNull null
                val id = (callMap["id"] as? String)?.trim().orEmpty()
                val args = (callMap["args"] as? Map<String, Any?>) ?: emptyMap()
                LiveFunctionCall(id = id, name = name, args = args)
            }
            if (parsedCalls.isNotEmpty()) {
                events.add(LiveServerEvent.ToolCallRequested(parsedCalls))
            }
        }

        val cancel = root["toolCallCancellation"] as? Map<String, Any?>
        if (cancel != null) {
            val ids = ((cancel["ids"] as? List<*>) ?: emptyList<Any?>())
                .mapNotNull { it as? String }
            if (ids.isNotEmpty()) {
                events.add(LiveServerEvent.ToolCallCancelled(ids))
            }
        }

        val serverContent = root["serverContent"] as? Map<String, Any?>
        if (serverContent != null) {
            if (serverContent["interrupted"] == true) {
                events.add(LiveServerEvent.Interrupted)
            }

            val inputTx = serverContent["inputTranscription"] as? Map<String, Any?>
            val inputText = (inputTx?.get("text") as? String)?.takeIf { it.isNotEmpty() }
            if (inputText != null) {
                events.add(LiveServerEvent.InputTranscription(inputText))
            }

            val modelTurn = serverContent["modelTurn"] as? Map<String, Any?>
            val parts = (modelTurn?.get("parts") as? List<*>) ?: emptyList<Any?>()
            for (part in parts) {
                val partMap = part as? Map<String, Any?> ?: continue
                val inlineData = partMap["inlineData"] as? Map<String, Any?> ?: continue
                val mimeType = (inlineData["mimeType"] as? String).orEmpty()
                val data = (inlineData["data"] as? String).orEmpty()
                if (data.isNotEmpty() && mimeType.startsWith("audio/", ignoreCase = true)) {
                    events.add(LiveServerEvent.ModelAudioChunk(base64Pcm = data, mimeType = mimeType))
                }
            }

            val outputTx = serverContent["outputTranscription"] as? Map<String, Any?>
            val outputText = (outputTx?.get("text") as? String)?.takeIf { it.isNotEmpty() }
            if (outputText != null) {
                events.add(LiveServerEvent.OutputTranscription(outputText))
            }

            if (serverContent["turnComplete"] == true) {
                events.add(LiveServerEvent.TurnComplete)
            }
        }

        return events
    }
}

data class LiveToolResponseItem(
    val id: String,
    val name: String,
    val response: Map<String, Any?>
)
