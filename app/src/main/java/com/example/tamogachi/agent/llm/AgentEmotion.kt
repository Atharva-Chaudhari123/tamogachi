package com.example.tamogachi.agent.llm

/**
 * Emotional state emitted by the LLM and loop lifecycle.
 * Phase 3's Tamagotchi avatar will map these directly to character animations.
 */
enum class AgentEmotion(val wireValue: String) {
    IDLE("idle"),
    THINKING("thinking"),
    WORKING("working"),
    HAPPY("happy"),
    CONFUSED("confused"),
    SAD("sad");

    companion object {
        fun fromWireValue(raw: String?): AgentEmotion? {
            val normalized = raw?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it.wireValue == normalized }
        }
    }
}
