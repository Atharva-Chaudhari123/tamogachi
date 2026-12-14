package com.example.tamogachi.agent.llm

import com.example.tamogachi.agent.util.SimpleJson

sealed class DecisionValidationResult {
    data class Valid(val decision: LlmDecision) : DecisionValidationResult()
    data class Invalid(val errorMessage: String) : DecisionValidationResult()
}

/**
 * Parses and strictly validates the LLM's JSON response before any action runs.
 */
object DecisionValidator {

    fun parseAndValidate(rawResponse: String): DecisionValidationResult {
        val jsonText = stripCodeFences(rawResponse).trim()
        if (jsonText.isEmpty()) {
            return DecisionValidationResult.Invalid("Empty response; expected a JSON object.")
        }

        val obj = try {
            SimpleJson.parseObject(jsonText)
        } catch (e: Exception) {
            return DecisionValidationResult.Invalid("Invalid JSON syntax: ${e.message}")
        }

        val action = (obj["action"] as? String)?.trim()?.lowercase().orEmpty()
        if (action !in LlmDecision.ALL_ACTIONS) {
            return DecisionValidationResult.Invalid(
                "Unknown or missing 'action': '$action'. Allowed: ${LlmDecision.ALL_ACTIONS.sorted().joinToString()}"
            )
        }

        val reasoning = (obj["reasoning"] as? String)?.trim().orEmpty()
        if (reasoning.isEmpty()) {
            return DecisionValidationResult.Invalid("Missing non-empty 'reasoning' field.")
        }

        val message = (obj["message"] as? String)?.trim().orEmpty()
        if (message.isEmpty()) {
            return DecisionValidationResult.Invalid("Missing non-empty 'message' field.")
        }

        val emotionRaw = (obj["emotion"] as? String)?.trim().orEmpty()
        val emotion = AgentEmotion.fromWireValue(emotionRaw)
            ?: return DecisionValidationResult.Invalid(
                "Unknown or missing 'emotion': '$emotionRaw'. Allowed: ${AgentEmotion.entries.joinToString { it.wireValue }}"
            )

        val requiresConfirmation = (obj["requires_confirmation"] as? Boolean) ?: false

        // Validate action-specific parameters
        var index: Int? = null
        var x: Float? = null
        var y: Float? = null
        var startX: Float? = null
        var startY: Float? = null
        var endX: Float? = null
        var endY: Float? = null
        var durationMs: Long? = null
        var text: String? = null
        var packageName: String? = null

        when (action) {
            LlmDecision.ACTION_CLICK_INDEX -> {
                val rawIndex = obj["index"] as? Number
                    ?: return DecisionValidationResult.Invalid("Action 'click_index' requires integer 'index'.")
                val parsed = rawIndex.toInt()
                if (parsed < 0) {
                    return DecisionValidationResult.Invalid("'index' must be >= 0 (got $parsed).")
                }
                index = parsed
            }

            LlmDecision.ACTION_TAP -> {
                val px = readFiniteNonNegativeFloat(obj, "x")
                    ?: return DecisionValidationResult.Invalid("Action 'tap' requires non-negative number 'x'.")
                val py = readFiniteNonNegativeFloat(obj, "y")
                    ?: return DecisionValidationResult.Invalid("Action 'tap' requires non-negative number 'y'.")
                x = px
                y = py
            }

            LlmDecision.ACTION_SWIPE -> {
                val sx = readFiniteNonNegativeFloat(obj, "start_x")
                    ?: return DecisionValidationResult.Invalid("Action 'swipe' requires non-negative number 'start_x'.")
                val sy = readFiniteNonNegativeFloat(obj, "start_y")
                    ?: return DecisionValidationResult.Invalid("Action 'swipe' requires non-negative number 'start_y'.")
                val ex = readFiniteNonNegativeFloat(obj, "end_x")
                    ?: return DecisionValidationResult.Invalid("Action 'swipe' requires non-negative number 'end_x'.")
                val ey = readFiniteNonNegativeFloat(obj, "end_y")
                    ?: return DecisionValidationResult.Invalid("Action 'swipe' requires non-negative number 'end_y'.")
                startX = sx
                startY = sy
                endX = ex
                endY = ey
                durationMs = ((obj["duration_ms"] as? Number)?.toLong() ?: 300L)
                    .coerceIn(50L, 5000L)
            }

            LlmDecision.ACTION_TYPE_TEXT -> {
                val rawText = obj["text"] as? String
                    ?: return DecisionValidationResult.Invalid("Action 'type_text' requires string 'text'.")
                text = rawText
            }

            LlmDecision.ACTION_OPEN_APP -> {
                val pkg = (obj["package_name"] as? String)?.trim().orEmpty()
                if (pkg.isEmpty()) {
                    return DecisionValidationResult.Invalid("Action 'open_app' requires non-empty string 'package_name'.")
                }
                packageName = pkg
            }
        }

        return DecisionValidationResult.Valid(
            LlmDecision(
                action = action,
                index = index,
                x = x,
                y = y,
                startX = startX,
                startY = startY,
                endX = endX,
                endY = endY,
                durationMs = durationMs,
                text = text,
                packageName = packageName,
                reasoning = reasoning,
                message = message,
                emotion = emotion,
                requiresConfirmation = requiresConfirmation
            )
        )
    }

    private fun readFiniteNonNegativeFloat(obj: Map<String, Any?>, key: String): Float? {
        val num = obj[key] as? Number ?: return null
        val d = num.toDouble()
        if (d.isNaN() || d.isInfinite() || d < 0.0) return null
        return d.toFloat()
    }

    private fun stripCodeFences(raw: String): String {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("```")) return trimmed
        val firstNewline = trimmed.indexOf('\n')
        val withoutStart = if (firstNewline >= 0) trimmed.substring(firstNewline + 1) else trimmed
        val lastFence = withoutStart.lastIndexOf("```")
        return if (lastFence >= 0) withoutStart.substring(0, lastFence) else withoutStart
    }
}
