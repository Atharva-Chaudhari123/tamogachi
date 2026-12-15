package com.example.tamogachi.agent.voice

import com.example.tamogachi.agent.config.AgentSettings
import com.example.tamogachi.agent.pet.PetStats
import com.example.tamogachi.agent.util.PetLogger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.milliseconds

enum class LiveConnectionState {
    OFFLINE,
    CONNECTING,
    READY,
    RECONNECTING,
    ERROR
}

sealed class LiveConnectOutcome {
    data object Ready : LiveConnectOutcome()
    data class Failed(val message: String) : LiveConnectOutcome()
}

/**
 * Persistent bidirectional WebSocket client for Google's Gemini Live API (`BidiGenerateContent`).
 *
 * Lifecycle guarantees:
 * - Sends the `setup` configuration message immediately on socket open.
 * - Suspends `connect()` until `setupComplete` arrives (or times out / errors).
 * - Handles both UTF-8 text and binary JSON frames cleanly via OkHttp.
 * - Automatically attempts bounded exponential-backoff reconnection on transient drops or
 *   server `goAway` / inactivity closes while the live session remains user-desired.
 */
class GeminiLiveClient(
    private val apiKeyProvider: () -> String?,
    private val settingsProvider: () -> AgentSettings,
    private val petStatsProvider: () -> PetStats,
    private val onConnectionStateChanged: (LiveConnectionState, String?) -> Unit,
    private val onServerEvent: (LiveServerEvent) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(0L, TimeUnit.MILLISECONDS) // Required for streaming WebSockets
        .writeTimeout(WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .pingInterval(PING_INTERVAL_MS, TimeUnit.MILLISECONDS)
        .build()

    @Volatile
    private var activeWebSocket: WebSocket? = null

    @Volatile
    private var setupDeferred: CompletableDeferred<LiveConnectOutcome>? = null

    @Volatile
    private var inactivityJob: Job? = null
    private var reconnectJob: Job? = null

    private val sessionDesired = AtomicBoolean(false)
    private val isSetupReady = AtomicBoolean(false)
    private val sessionGeneration = AtomicLong(0L)
    private val reconnectAttempts = AtomicInteger(0)

    private val sentAudioChunkCount = AtomicLong(0L)
    private val lastActivityAtMs = AtomicLong(0L)

    fun isReady(): Boolean = isSetupReady.get() && activeWebSocket != null

    fun isSessionActive(): Boolean = sessionDesired.get()

    /**
     * Opens the persistent Live WebSocket, sends `setup`, and awaits `setupComplete`.
     */
    suspend fun connect(): LiveConnectOutcome {
        val apiKey = apiKeyProvider()?.trim()
        if (apiKey.isNullOrEmpty()) {
            val msg = "Gemini API key is missing. Set it in Agent Settings."
            onConnectionStateChanged(LiveConnectionState.ERROR, msg)
            return LiveConnectOutcome.Failed(msg)
        }

        reconnectJob?.cancel()
        reconnectJob = null
        sessionDesired.set(true)
        reconnectAttempts.set(0)
        return openAndAwaitSetup(apiKey, isReconnect = false)
    }

    private suspend fun openAndAwaitSetup(
        apiKey: String,
        isReconnect: Boolean
    ): LiveConnectOutcome {
        val gen = sessionGeneration.incrementAndGet()
        closeSocketOnly()
        isSetupReady.set(false)
        sentAudioChunkCount.set(0L)

        val settings = settingsProvider()
        val deferred = CompletableDeferred<LiveConnectOutcome>()
        setupDeferred = deferred

        onConnectionStateChanged(
            if (isReconnect) LiveConnectionState.RECONNECTING else LiveConnectionState.CONNECTING,
            null
        )

        val request = Request.Builder()
            .url(GeminiLiveProtocol.WS_BASE_URL)
            .addHeader("x-goog-api-key", apiKey)
            .build()

        val ws = okHttpClient.newWebSocket(request, createListener(gen, settings))
        activeWebSocket = ws

        val outcome = withTimeoutOrNull(SETUP_TIMEOUT_MS.milliseconds) {
            deferred.await()
        } ?: LiveConnectOutcome.Failed("Timed out waiting for Gemini Live setupComplete.")

        if (outcome is LiveConnectOutcome.Failed && sessionGeneration.get() == gen) {
            isSetupReady.set(false)
            closeSocketOnly()
            if (!isReconnect) {
                sessionDesired.set(false)
            }
            onConnectionStateChanged(LiveConnectionState.ERROR, outcome.message)
        } else if (outcome is LiveConnectOutcome.Ready) {
            reconnectAttempts.set(0)
            startInactivityWatcher(gen)
        }
        return outcome
    }

    fun sendAudioChunkBase64(base64Pcm: String): Boolean {
        if (!isSetupReady.get()) return false
        val ws = activeWebSocket ?: return false
        val json = GeminiLiveProtocol.buildRealtimeAudioJson(base64Pcm)
        recordActivity()
        val sent = ws.send(json)
        if (!sent) {
            PetLogger.w("Gemini Live ws.send(audio) returned false.")
        } else {
            val count = sentAudioChunkCount.incrementAndGet()
            if (count == 1L || count % 50L == 0L) {
                PetLogger.d("Gemini Live streamed audio chunk #$count (${base64Pcm.length} b64 chars)")
            }
        }
        return sent
    }

    fun sendAudioStreamEnd(): Boolean {
        if (!isSetupReady.get()) return false
        val ws = activeWebSocket ?: return false
        PetLogger.d("Gemini Live sending realtimeInput.audioStreamEnd")
        recordActivity()
        return ws.send(GeminiLiveProtocol.buildAudioStreamEndJson())
    }

    fun sendVideoFrameBase64(base64Jpeg: String): Boolean {
        if (!isSetupReady.get() || base64Jpeg.isBlank()) return false
        val ws = activeWebSocket ?: return false
        val json = GeminiLiveProtocol.buildRealtimeVideoJson(base64Jpeg)
        recordActivity()
        val sent = ws.send(json)
        if (!sent) {
            PetLogger.w("Gemini Live ws.send(video) returned false.")
        }
        return sent
    }

    fun sendClientTextTurn(text: String): Boolean {
        if (!isSetupReady.get()) return false
        val ws = activeWebSocket ?: return false
        val json = GeminiLiveProtocol.buildClientTextTurnJson(text)
        PetLogger.d("Gemini Live sending clientContent text turn (${text.length} chars)")
        recordActivity()
        return ws.send(json)
    }

    fun sendToolResponses(responses: List<LiveToolResponseItem>): Boolean {
        if (!isSetupReady.get() || responses.isEmpty()) return false
        val ws = activeWebSocket ?: return false
        val json = GeminiLiveProtocol.buildToolResponseJson(responses)
        PetLogger.d("Gemini Live sending toolResponse (${responses.size} responses)")
        recordActivity()
        return ws.send(json)
    }

    fun disconnect(reason: String = "User closed live session") {
        sessionDesired.set(false)
        isSetupReady.set(false)
        reconnectJob?.cancel()
        reconnectJob = null
        inactivityJob?.cancel()
        inactivityJob = null
        sessionGeneration.incrementAndGet()
        setupDeferred?.complete(LiveConnectOutcome.Failed(reason))
        setupDeferred = null
        closeSocketOnly()
        onConnectionStateChanged(LiveConnectionState.OFFLINE, null)
    }

    private fun closeSocketOnly() {
        val old = activeWebSocket
        activeWebSocket = null
        runCatching { old?.close(1000, "Closing session") }
    }

    private fun recordActivity() {
        lastActivityAtMs.set(System.currentTimeMillis())
    }

    private fun startInactivityWatcher(gen: Long) {
        recordActivity()
        val previous = inactivityJob
        val next = scope.launch {
            while (isActive && sessionDesired.get() && sessionGeneration.get() == gen) {
                delay(5_000.milliseconds)
                if (!sessionDesired.get() || sessionGeneration.get() != gen) break
                val idleMs = System.currentTimeMillis() - lastActivityAtMs.get()
                if (idleMs >= SESSION_INACTIVITY_TIMEOUT_MS) {
                    PetLogger.d("Gemini Live session timed out after ${idleMs}ms of inactivity; closing cleanly.")
                    sessionDesired.set(false)
                    isSetupReady.set(false)
                    closeSocketOnly()
                    onConnectionStateChanged(
                        LiveConnectionState.OFFLINE,
                        "Live session closed after inactivity timeout."
                    )
                    break
                }
            }
        }
        inactivityJob = next
        previous?.cancel()
    }

    private fun scheduleReconnectIfDesired(reason: String) {
        if (!sessionDesired.get()) return
        val settings = settingsProvider()
        if (!settings.liveAutoReconnect) {
            sessionDesired.set(false)
            onConnectionStateChanged(LiveConnectionState.ERROR, reason)
            return
        }

        val attempt = reconnectAttempts.incrementAndGet()
        if (attempt > MAX_RECONNECT_ATTEMPTS) {
            sessionDesired.set(false)
            val finalMsg = "Live connection lost ($reason). Tap Live Mic to reconnect."
            onConnectionStateChanged(LiveConnectionState.ERROR, finalMsg)
            return
        }

        val apiKey = apiKeyProvider()?.trim()
        if (apiKey.isNullOrEmpty()) {
            sessionDesired.set(false)
            onConnectionStateChanged(LiveConnectionState.ERROR, "Missing API key.")
            return
        }

        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            val backoffMs = RECONNECT_BASE_DELAY_MS * (1L shl (attempt - 1))
            onConnectionStateChanged(
                LiveConnectionState.RECONNECTING,
                "Reconnecting ($attempt/$MAX_RECONNECT_ATTEMPTS)..."
            )
            delay(backoffMs.milliseconds)
            if (sessionDesired.get()) {
                val outcome = openAndAwaitSetup(apiKey, isReconnect = true)
                if (outcome is LiveConnectOutcome.Failed && sessionDesired.get()) {
                    scheduleReconnectIfDesired(outcome.message)
                }
            }
        }
    }

    private fun createListener(gen: Long, settings: AgentSettings) = object : WebSocketListener() {

        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (sessionGeneration.get() != gen) {
                webSocket.close(1000, "Stale session")
                return
            }
            val setupPayload = GeminiLiveProtocol.buildSetupJson(
                modelName = settings.liveModelName,
                voiceName = settings.liveVoiceName,
                petStats = petStatsProvider(),
                recognitionLanguage = settings.recognitionLanguage,
                includeTools = true
            )
            PetLogger.d("Gemini Live WebSocket opened (${settings.liveModelName}); sending setup.")
            val sent = webSocket.send(setupPayload)
            if (!sent) {
                setupDeferred?.complete(LiveConnectOutcome.Failed("Failed to send Live setup payload."))
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            handleRawFrame(gen, text)
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            handleRawFrame(gen, bytes.utf8())
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            PetLogger.w("Gemini Live WebSocket closing ($code): $reason")
            webSocket.close(code, reason)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (sessionGeneration.get() != gen) return
            isSetupReady.set(false)
            if (activeWebSocket === webSocket) {
                activeWebSocket = null
            }
            if (!sessionDesired.get()) {
                onConnectionStateChanged(LiveConnectionState.OFFLINE, null)
            } else {
                scheduleReconnectIfDesired("Socket closed ($code ${reason.ifBlank { "no reason" }})")
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (sessionGeneration.get() != gen) return
            isSetupReady.set(false)
            if (activeWebSocket === webSocket) {
                activeWebSocket = null
            }
            val httpHint = response?.let { "HTTP ${it.code} ${it.message}" }
            val errMsg = listOfNotNull(httpHint, t.message).joinToString(": ")
                .ifBlank { t::class.java.simpleName }
            PetLogger.e("Gemini Live WebSocket failure: $errMsg", t)

            val pendingSetup = setupDeferred
            if (pendingSetup != null && !pendingSetup.isCompleted) {
                pendingSetup.complete(LiveConnectOutcome.Failed("Live connect failed: $errMsg"))
                return
            }

            if (sessionDesired.get()) {
                scheduleReconnectIfDesired(errMsg)
            } else {
                onConnectionStateChanged(LiveConnectionState.OFFLINE, null)
            }
        }
    }

    private fun handleRawFrame(gen: Long, rawJson: String) {
        if (sessionGeneration.get() != gen) return
        recordActivity()
        val events = GeminiLiveProtocol.parseServerMessage(rawJson)
        if (events.isEmpty()) {
            PetLogger.w("Gemini Live unrecognized server frame: ${rawJson.take(280)}")
            return
        }
        for (event in events) {
            when (event) {
                LiveServerEvent.SetupComplete -> {
                    PetLogger.d("Gemini Live received setupComplete")
                    isSetupReady.set(true)
                    setupDeferred?.complete(LiveConnectOutcome.Ready)
                    onConnectionStateChanged(LiveConnectionState.READY, null)
                }

                is LiveServerEvent.ServerError -> {
                    PetLogger.e("Gemini Live server error: ${event.message}")
                    val pendingSetup = setupDeferred
                    if (pendingSetup != null && !pendingSetup.isCompleted) {
                        pendingSetup.complete(LiveConnectOutcome.Failed(event.message))
                    } else {
                        onConnectionStateChanged(LiveConnectionState.ERROR, event.message)
                    }
                }

                is LiveServerEvent.GoAway -> {
                    PetLogger.w("Gemini Live server GoAway (timeLeft=${event.timeLeft})")
                    onServerEvent(event)
                    if (sessionDesired.get()) {
                        scheduleReconnectIfDesired("Server requested session refresh")
                    }
                }

                is LiveServerEvent.ParseError -> {
                    PetLogger.w(event.reason)
                }

                else -> onServerEvent(event)
            }
        }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 15_000L
        private const val WRITE_TIMEOUT_MS = 15_000L
        private const val SETUP_TIMEOUT_MS = 12_000L
        private const val PING_INTERVAL_MS = 20_000L
        private const val SESSION_INACTIVITY_TIMEOUT_MS = 180_000L // 3 minutes idle timeout
        private const val MAX_RECONNECT_ATTEMPTS = 3
        private const val RECONNECT_BASE_DELAY_MS = 1_200L
    }
}
