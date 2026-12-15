package com.example.tamogachi.agent.voice

import com.example.tamogachi.agent.llm.AgentEmotion
import com.example.tamogachi.agent.pet.PetStats

enum class VoiceRouteMode(val wireValue: String) {
    CHAT("chat"),
    TASK("task"),
    CLARIFY("clarify");

    companion object {
        fun fromWireValue(raw: String?): VoiceRouteMode? {
            val normalized = raw?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it.wireValue == normalized }
        }
    }
}

data class ChatMessage(
    val id: Long,
    val isUser: Boolean,
    val text: String,
    val modeLabel: String? = null,
    val timestampMs: Long = System.currentTimeMillis()
)

data class VoiceRouteRequest(
    val transcript: String,
    val history: List<ChatMessage>,
    val petStats: PetStats
)

data class VoiceRouteDecision(
    val mode: VoiceRouteMode,
    val reply: String,
    val taskGoal: String? = null,
    val emotion: AgentEmotion
)

sealed class VoiceRouterRawResult {
    data class Success(val rawText: String) : VoiceRouterRawResult()
    data class Error(val message: String) : VoiceRouterRawResult()
}

/**
 * Swappable interface for routing spoken/chat utterances into `chat`, `task`, or `clarify`.
 * Strictly isolated from screen perception and phone action executors.
 */
interface VoiceRouterClient {
    suspend fun routeUtterance(request: VoiceRouteRequest): VoiceRouterRawResult
}

data class PendingSpokenTask(
    val goal: String,
    val secondsRemaining: Int
)

enum class LiveSessionPhase(val label: String) {
    OFFLINE("Offline"),
    CONNECTING("Connecting..."),
    LISTENING("Listening"),
    THINKING("Thinking..."),
    SPEAKING("Speaking"),
    EXECUTING_TOOL("Running Action"),
    RECONNECTING("Reconnecting..."),
    ERROR("Live Error")
}

data class VoiceUiState(
    val isListening: Boolean = false,
    val isRouting: Boolean = false,
    val isSpeaking: Boolean = false,
    val isLiveSessionActive: Boolean = false,
    val isMicMuted: Boolean = false,
    val isScreenSharing: Boolean = false,
    val screenSharePausedReason: String? = null,
    val livePhase: LiveSessionPhase = LiveSessionPhase.OFFLINE,
    val activeToolName: String? = null,
    val micAudioLevel: Float = 0f,
    val speechAudioLevel: Float = 0f,
    val speechWordPulse: Int = 0,
    val partialTranscript: String = "",
    val lastTranscript: String = "",
    val currentModeLabel: String = "Offline",
    val pendingSpokenTask: PendingSpokenTask? = null,
    val transcriptHistory: List<ChatMessage> = emptyList(),
    val voiceError: String? = null,
    val lastChatEmotion: AgentEmotion? = null
)
