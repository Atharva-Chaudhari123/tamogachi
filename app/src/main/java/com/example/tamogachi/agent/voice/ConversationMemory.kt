package com.example.tamogachi.agent.voice

import java.util.concurrent.atomic.AtomicLong

/**
 * Local, in-memory-only rolling conversation memory for chat turns.
 * Never persisted to disk or sent to cloud storage.
 */
class ConversationMemory(
    private val maxMessages: Int = DEFAULT_MAX_MESSAGES
) {
    private val idCounter = AtomicLong(0L)
    private val messages = mutableListOf<ChatMessage>()

    @Synchronized
    fun addMessage(isUser: Boolean, text: String, modeLabel: String? = null): ChatMessage {
        val msg = ChatMessage(
            id = idCounter.incrementAndGet(),
            isUser = isUser,
            text = text.trim(),
            modeLabel = modeLabel
        )
        messages.add(msg)
        if (messages.size > maxMessages) {
            val overflow = messages.size - maxMessages
            repeat(overflow) { messages.removeAt(0) }
        }
        return msg
    }

    @Synchronized
    fun snapshot(): List<ChatMessage> = messages.toList()

    @Synchronized
    fun clear() {
        messages.clear()
    }

    private companion object {
        const val DEFAULT_MAX_MESSAGES = 16
    }
}
