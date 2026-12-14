package com.example.tamogachi.agent.llm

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
 * Direct HTTPS Gemini REST client using [HttpURLConnection] and [JSONObject]
 * (zero extra third-party dependencies).
 */
class GeminiLlmClient(
    private val apiKeyProvider: () -> String?,
    private val modelNameProvider: () -> String
) : LlmClient {

    override val providerName: String = "Google Gemini REST"

    override suspend fun generateDecisionJson(request: LlmStepRequest): LlmRawResult =
        withContext(Dispatchers.IO) {
            val apiKey = apiKeyProvider()?.trim()
            if (apiKey.isNullOrEmpty()) {
                return@withContext LlmRawResult.Error(
                    message = "Gemini API key is missing. Open Settings in PetAgent and paste your key.",
                    isRetryable = false
                )
            }

            val model = modelNameProvider().trim()
            if (model.isEmpty()) {
                return@withContext LlmRawResult.Error(
                    message = "Model name is blank in Settings.",
                    isRetryable = false
                )
            }

            val endpoint = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
            val payload = buildRequestPayload(request)

            var conn: HttpURLConnection? = null
            try {
                conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    // Pass API key in header rather than URL query string so it never leaks in URLs.
                    setRequestProperty("x-goog-api-key", apiKey)
                }

                conn.outputStream.use { os ->
                    os.write(payload.toString().toByteArray(Charsets.UTF_8))
                }

                val statusCode = conn.responseCode
                val body = readBody(conn, isError = statusCode !in 200..299)

                if (statusCode !in 200..299) {
                    val friendly = parseApiErrorMessage(statusCode, body)
                    PetLogger.w("Gemini HTTP $statusCode: $friendly")
                    return@withContext LlmRawResult.Error(
                        message = friendly,
                        isRetryable = statusCode == 429 || statusCode >= 500
                    )
                }

                val extractedText = extractCandidateText(body)
                if (extractedText.isNullOrBlank()) {
                    return@withContext LlmRawResult.Error(
                        message = "Gemini returned an empty candidate response.",
                        isRetryable = true
                    )
                }

                LlmRawResult.Success(extractedText)
            } catch (_: UnknownHostException) {
                LlmRawResult.Error(
                    message = "No internet connection (could not reach generativelanguage.googleapis.com).",
                    isRetryable = false
                )
            } catch (_: SocketTimeoutException) {
                LlmRawResult.Error(
                    message = "Gemini request timed out after ${READ_TIMEOUT_MS / 1000}s.",
                    isRetryable = true
                )
            } catch (io: IOException) {
                LlmRawResult.Error(
                    message = "Network error calling Gemini: ${io.message ?: "I/O failure"}",
                    isRetryable = true
                )
            } catch (e: Exception) {
                PetLogger.e("Unexpected Gemini client error", e)
                LlmRawResult.Error(
                    message = "Unexpected LLM error: ${e.message ?: e::class.java.simpleName}",
                    isRetryable = false
                )
            } finally {
                conn?.disconnect()
            }
        }

    internal fun buildRequestPayload(request: LlmStepRequest): JSONObject {
        val parts = JSONArray().apply {
            put(JSONObject().put("text", AgentSystemPrompt.buildUserPrompt(request)))
            if (!request.screenshotJpegBase64.isNullOrBlank()) {
                put(
                    JSONObject().put(
                        "inline_data",
                        JSONObject()
                            .put("mime_type", "image/jpeg")
                            .put("data", request.screenshotJpegBase64)
                    )
                )
            }
        }

        val userContent = JSONObject()
            .put("role", "user")
            .put("parts", parts)

        val systemInstruction = JSONObject().put(
            "parts",
            JSONArray().put(JSONObject().put("text", AgentSystemPrompt.SYSTEM_PROMPT))
        )

        val generationConfig = JSONObject()
            .put("temperature", 0.2)
            .put("responseMimeType", "application/json")
            .put("responseSchema", buildResponseSchema())

        return JSONObject()
            .put("system_instruction", systemInstruction)
            .put("contents", JSONArray().put(userContent))
            .put("generationConfig", generationConfig)
    }

    private fun buildResponseSchema(): JSONObject {
        val properties = JSONObject()
            .put(
                "action",
                JSONObject()
                    .put("type", "STRING")
                    .put("enum", JSONArray(LlmDecision.ALL_ACTIONS.sorted()))
            )
            .put("index", JSONObject().put("type", "INTEGER"))
            .put("x", JSONObject().put("type", "NUMBER"))
            .put("y", JSONObject().put("type", "NUMBER"))
            .put("start_x", JSONObject().put("type", "NUMBER"))
            .put("start_y", JSONObject().put("type", "NUMBER"))
            .put("end_x", JSONObject().put("type", "NUMBER"))
            .put("end_y", JSONObject().put("type", "NUMBER"))
            .put("duration_ms", JSONObject().put("type", "INTEGER"))
            .put("text", JSONObject().put("type", "STRING"))
            .put("package_name", JSONObject().put("type", "STRING"))
            .put("reasoning", JSONObject().put("type", "STRING"))
            .put("message", JSONObject().put("type", "STRING"))
            .put(
                "emotion",
                JSONObject()
                    .put("type", "STRING")
                    .put("enum", JSONArray(AgentEmotion.entries.map { it.wireValue }))
            )
            .put("requires_confirmation", JSONObject().put("type", "BOOLEAN"))

        val required = JSONArray(
            listOf("action", "reasoning", "message", "emotion", "requires_confirmation")
        )

        return JSONObject()
            .put("type", "OBJECT")
            .put("properties", properties)
            .put("required", required)
    }

    private fun extractCandidateText(rawJson: String): String? {
        val root = JSONObject(rawJson)
        val candidates = root.optJSONArray("candidates") ?: return null
        if (candidates.length() == 0) return null
        val content = candidates.getJSONObject(0).optJSONObject("content") ?: return null
        val parts = content.optJSONArray("parts") ?: return null
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val partText = parts.getJSONObject(i).optString("text", "")
            if (partText.isNotEmpty()) sb.append(partText)
        }
        return sb.toString()
    }

    private fun readBody(conn: HttpURLConnection, isError: Boolean): String {
        val stream = if (isError) conn.errorStream ?: conn.inputStream else conn.inputStream
        return stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
    }

    private fun parseApiErrorMessage(statusCode: Int, body: String): String {
        val parsedMsg = runCatching {
            JSONObject(body).optJSONObject("error")?.optString("message")
        }.getOrNull()

        return when (statusCode) {
            400 -> "Gemini rejected request (400): ${parsedMsg ?: "Bad request"}"
            401, 403 -> "Authentication failed ($statusCode). Check your Gemini API key in Settings."
            404 -> "Model not found (404): ${parsedMsg ?: "Check the model name in Settings."}"
            429 -> "Gemini rate limit / quota exceeded (429). Wait a moment and try again."
            else -> "Gemini API error ($statusCode): ${parsedMsg ?: body.take(200)}"
        }
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 15_000
        const val READ_TIMEOUT_MS = 30_000
    }
}
