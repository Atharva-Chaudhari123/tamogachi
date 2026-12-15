package com.example.tamogachi.agent.voice

import com.example.tamogachi.agent.llm.AgentEmotion
import com.example.tamogachi.agent.util.PetLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException

/**
 * Gemini REST implementation of [VoiceRouterClient].
 * Sees ONLY the user's transcript, short chat history, and pet stats — never
 * screen content or notifications.
 */
class GeminiVoiceRouterClient(
    private val apiKeyProvider: () -> String?,
    private val modelNameProvider: () -> String
) : VoiceRouterClient {

    override suspend fun routeUtterance(request: VoiceRouteRequest): VoiceRouterRawResult =
        withContext(Dispatchers.IO) {
            val apiKey = apiKeyProvider()?.trim()
            if (apiKey.isNullOrEmpty()) {
                return@withContext VoiceRouterRawResult.Error(
                    "Gemini API key is missing. Set it in Agent Settings."
                )
            }
            val model = modelNameProvider().trim()
            if (model.isEmpty()) {
                return@withContext VoiceRouterRawResult.Error("Model name is blank in Settings.")
            }

            val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
            val payload = buildPayload(request)

            var conn: HttpURLConnection? = null
            try {
                conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    setRequestProperty("x-goog-api-key", apiKey)
                }
                conn.outputStream.use { os ->
                    os.write(payload.toString().toByteArray(Charsets.UTF_8))
                }

                val statusCode = conn.responseCode
                val stream = if (statusCode in 200..299) conn.inputStream else conn.errorStream ?: conn.inputStream
                val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()

                if (statusCode !in 200..299) {
                    val apiMsg = runCatching {
                        JSONObject(body).optJSONObject("error")?.optString("message")
                    }.getOrNull()
                    return@withContext VoiceRouterRawResult.Error(
                        "Gemini router error ($statusCode): ${apiMsg ?: body.take(180)}"
                    )
                }

                val text = extractCandidateText(body)
                if (text.isNullOrBlank()) {
                    return@withContext VoiceRouterRawResult.Error("Gemini returned an empty reply.")
                }

                VoiceRouterRawResult.Success(text)
            } catch (_: UnknownHostException) {
                VoiceRouterRawResult.Error("No internet connection for chat/routing.")
            } catch (_: SocketTimeoutException) {
                VoiceRouterRawResult.Error("Voice router request timed out.")
            } catch (io: IOException) {
                VoiceRouterRawResult.Error("Network error: ${io.message ?: "I/O failure"}")
            } catch (e: Exception) {
                PetLogger.e("Unexpected GeminiVoiceRouterClient error", e)
                VoiceRouterRawResult.Error("Router error: ${e.message ?: e::class.java.simpleName}")
            } finally {
                conn?.disconnect()
            }
        }

    private fun buildPayload(request: VoiceRouteRequest): JSONObject {
        val systemInstruction = JSONObject().put(
            "parts",
            JSONArray().put(JSONObject().put("text", PetPersonalityPrompt.SYSTEM_PROMPT))
        )
        val userContent = JSONObject()
            .put("role", "user")
            .put(
                "parts",
                JSONArray().put(JSONObject().put("text", PetPersonalityPrompt.buildUserPrompt(request)))
            )

        val properties = JSONObject()
            .put(
                "mode",
                JSONObject()
                    .put("type", "STRING")
                    .put("enum", JSONArray(VoiceRouteMode.entries.map { it.wireValue }))
            )
            .put("reply", JSONObject().put("type", "STRING"))
            .put("task_goal", JSONObject().put("type", "STRING"))
            .put(
                "emotion",
                JSONObject()
                    .put("type", "STRING")
                    .put("enum", JSONArray(AgentEmotion.entries.map { it.wireValue }))
            )

        val schema = JSONObject()
            .put("type", "OBJECT")
            .put("properties", properties)
            .put("required", JSONArray(listOf("mode", "reply", "emotion")))

        val genConfig = JSONObject()
            .put("temperature", 0.4)
            .put("responseMimeType", "application/json")
            .put("responseSchema", schema)

        return JSONObject()
            .put("system_instruction", systemInstruction)
            .put("contents", JSONArray().put(userContent))
            .put("generationConfig", genConfig)
    }

    private fun extractCandidateText(rawJson: String): String? {
        val root = JSONObject(rawJson)
        val candidates = root.optJSONArray("candidates") ?: return null
        if (candidates.length() == 0) return null
        val content = candidates.getJSONObject(0).optJSONObject("content") ?: return null
        val parts = content.optJSONArray("parts") ?: return null
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val t = parts.getJSONObject(i).optString("text", "")
            if (t.isNotEmpty()) sb.append(t)
        }
        return sb.toString()
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 12_000
        const val READ_TIMEOUT_MS = 20_000
    }
}
