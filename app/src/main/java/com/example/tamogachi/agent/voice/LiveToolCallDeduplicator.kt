package com.example.tamogachi.agent.voice

/**
 * Pure-Kotlin idempotency & deduplication coordinator for incoming Gemini Live tool calls.
 *
 * Addresses three failure modes observed in real device logs:
 * 1. Exact duplicate `call.id` replay (e.g., on reconnect or server retry) -> returns cached
 *    response without re-running the phone side effect.
 * 2. Overlapping / burst duplicate calls with distinct `call.id`s (e.g., `type_text` or
 *    `click_text` emitted 30ms apart before the previous call settles) -> skips side-effect
 *    execution and returns a valid `toolResponse` marked `deduplicated=true` so Gemini Live
 *    protocol stays balanced without repeating actions or generating extra turns.
 * 3. Repeated `run_phone_task` invocations for the same normalized goal -> longer cooldown +
 *    active-goal check in [com.example.tamogachi.agent.AgentRuntime] so autonomous loops
 *    never restart mid-flight or re-run immediately.
 */
class LiveToolCallDeduplicator(
    private val timeProvider: () -> Long = { System.currentTimeMillis() }
) {

    sealed class BeginDecision {
        data object Execute : BeginDecision()
        data object SkipInFlightSameId : BeginDecision()
        data class ReturnDeduplicated(val response: LiveToolResponseItem) : BeginDecision()
    }

    private data class CompletedSignatureEntry(
        val completedAtMs: Long,
        val result: LiveToolResponseItem
    )

    private val lock = Any()
    private val inFlightIds = mutableSetOf<String>()
    private val inFlightSignatures = mutableSetOf<String>()
    private val completedById = LinkedHashMap<String, LiveToolResponseItem>()
    private val completedBySignature = HashMap<String, CompletedSignatureEntry>()

    fun begin(call: LiveFunctionCall): BeginDecision {
        val now = timeProvider()
        val callId = call.id.trim()
        val signature = canonicalSignature(call.name, call.args)

        synchronized(lock) {
            if (callId.isNotEmpty()) {
                if (inFlightIds.contains(callId)) {
                    return BeginDecision.SkipInFlightSameId
                }
                val cachedById = completedById[callId]
                if (cachedById != null) {
                    return BeginDecision.ReturnDeduplicated(
                        cachedById.copy(id = call.id, name = call.name)
                    )
                }
            }

            if (inFlightSignatures.contains(signature)) {
                return BeginDecision.ReturnDeduplicated(
                    buildDedupResponse(
                        call = call,
                        previousSuccess = true,
                        detail = "Skipped duplicate '${call.name}': identical action is already executing."
                    )
                )
            }

            val recent = completedBySignature[signature]
            if (recent != null) {
                val ageMs = (now - recent.completedAtMs).coerceAtLeast(0L)
                val cooldownMs = cooldownForToolMs(call.name)
                if (ageMs < cooldownMs) {
                    val prevSuccess = extractSuccess(recent.result.response)
                    val prevMsg = extractMessage(recent.result.response)
                    return BeginDecision.ReturnDeduplicated(
                        buildDedupResponse(
                            call = call,
                            previousSuccess = prevSuccess,
                            previousMessage = prevMsg,
                            detail = "Skipped duplicate '${call.name}' (already executed ${ageMs}ms ago). " +
                                "Do not repeat this action or speak the same confirmation again."
                        )
                    )
                }
            }

            if (callId.isNotEmpty()) {
                inFlightIds.add(callId)
            }
            inFlightSignatures.add(signature)
            return BeginDecision.Execute
        }
    }

    fun finish(call: LiveFunctionCall, response: LiveToolResponseItem?, executed: Boolean) {
        val now = timeProvider()
        val callId = call.id.trim()
        val signature = canonicalSignature(call.name, call.args)

        synchronized(lock) {
            if (callId.isNotEmpty()) {
                inFlightIds.remove(callId)
            }
            inFlightSignatures.remove(signature)

            if (executed && response != null) {
                if (callId.isNotEmpty()) {
                    completedById[callId] = response
                    while (completedById.size > MAX_CACHED_IDS) {
                        val oldestKey = completedById.entries.firstOrNull()?.key ?: break
                        completedById.remove(oldestKey)
                    }
                }
                completedBySignature[signature] = CompletedSignatureEntry(
                    completedAtMs = now,
                    result = response
                )
            }
        }
    }

    fun reset() {
        synchronized(lock) {
            inFlightIds.clear()
            inFlightSignatures.clear()
            completedById.clear()
            completedBySignature.clear()
        }
    }

    companion object {
        private const val MAX_CACHED_IDS = 128

        /** Autonomous goals get a longer idempotency window so loops cannot bounce back-to-back. */
        const val TASK_COOLDOWN_MS = 10_000L

        /** One-shot / stateful UI calls block bursts & stale immediate repeats cleanly. */
        const val STATEFUL_ACTION_COOLDOWN_MS = 2_500L

        /** Repeatable navigation / read tools block simultaneous burst frames (<150ms) only. */
        const val REPEATABLE_BURST_COOLDOWN_MS = 150L

        fun cooldownForToolMs(toolName: String): Long = when (toolName) {
            LiveToolDeclarations.TOOL_RUN_PHONE_TASK -> TASK_COOLDOWN_MS

            LiveToolDeclarations.TOOL_SCROLL_SCREEN,
            LiveToolDeclarations.TOOL_CONTINUOUS_SCROLL,
            LiveToolDeclarations.TOOL_SWIPE_SCREEN,
            LiveToolDeclarations.TOOL_PRESS_BACK,
            LiveToolDeclarations.TOOL_PRESS_HOME,
            LiveToolDeclarations.TOOL_PRESS_RECENTS,
            LiveToolDeclarations.TOOL_ADJUST_VOLUME,
            LiveToolDeclarations.TOOL_FIND_ON_SCREEN,
            LiveToolDeclarations.TOOL_GET_SCREEN_STATE,
            LiveToolDeclarations.TOOL_WAIT_FOR_UI,
            LiveToolDeclarations.TOOL_GET_PET_STATUS,
            LiveToolDeclarations.TOOL_READ_NOTIFICATIONS,
            LiveToolDeclarations.TOOL_VERIFY_APPROVAL_PIN,
            LiveToolDeclarations.TOOL_END_LIVE_CONVERSATION -> REPEATABLE_BURST_COOLDOWN_MS

            else -> STATEFUL_ACTION_COOLDOWN_MS
        }

        fun normalizeGoal(goal: String): String =
            goal.trim().lowercase().replace(Regex("\\s+"), " ")

        fun canonicalSignature(toolName: String, args: Map<String, Any?>): String {
            val cleanName = toolName.trim()
            if (cleanName == LiveToolDeclarations.TOOL_TYPE_TEXT) {
                // Ignore optional submit flag differences when deduplicating identical typed text bursts.
                return "$cleanName|{text=${canonicalValue(args["text"])}}"
            }
            if (cleanName == LiveToolDeclarations.TOOL_VERIFY_APPROVAL_PIN) {
                // Avoid retaining raw spoken/typed PIN digits in deduplication signature keys.
                val pinHash = canonicalValue(args["pin"]).hashCode()
                return "$cleanName|{pinHash=$pinHash}"
            }
            if (args.isEmpty()) return "$cleanName|{}"
            val sorted = args.entries
                .sortedBy { it.key }
                .joinToString(",") { (k, v) -> "$k=${canonicalValue(v)}" }
            return "$cleanName|{$sorted}"
        }

        private fun canonicalValue(value: Any?): String = when (value) {
            null -> "null"
            is String -> value.trim().replace(Regex("\\s+"), " ")
            is Number -> {
                val d = value.toDouble()
                if (d % 1.0 == 0.0) d.toLong().toString() else d.toString()
            }
            is Map<*, *> -> value.entries
                .sortedBy { it.key?.toString().orEmpty() }
                .joinToString(",", "{", "}") { (k, v) -> "$k=${canonicalValue(v)}" }
            is Iterable<*> -> value.joinToString(",", "[", "]") { canonicalValue(it) }
            else -> value.toString()
        }

        private fun extractSuccess(response: Map<String, Any?>): Boolean {
            @Suppress("UNCHECKED_CAST")
            val output = response["output"] as? Map<String, Any?> ?: response
            return (output["success"] as? Boolean) ?: true
        }

        private fun extractMessage(response: Map<String, Any?>): String? {
            @Suppress("UNCHECKED_CAST")
            val output = response["output"] as? Map<String, Any?> ?: response
            return output["message"] as? String
        }

        private fun buildDedupResponse(
            call: LiveFunctionCall,
            previousSuccess: Boolean,
            detail: String,
            previousMessage: String? = null
        ): LiveToolResponseItem {
            val payload = linkedMapOf<String, Any?>(
                "success" to previousSuccess,
                "deduplicated" to true,
                "already_executed" to true,
                "message" to detail
            )
            if (!previousMessage.isNullOrBlank()) {
                payload["previous_message"] = previousMessage
            }
            return LiveToolResponseItem(
                id = call.id,
                name = call.name,
                response = linkedMapOf("output" to payload)
            )
        }
    }
}
