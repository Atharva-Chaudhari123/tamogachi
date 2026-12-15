package com.example.tamogachi.agent.voice

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.example.tamogachi.agent.util.PetLogger
import java.util.Locale
import java.util.UUID

/**
 * Wrapper around Android's built-in [TextToSpeech] with [UtteranceProgressListener]
 * callbacks so the Tamagotchi mouth animates strictly while audio is speaking.
 */
class SpeechOutputManager(
    private val appContext: Context,
    private val onSpeakingChanged: (Boolean) -> Unit,
    private val onWordPulse: () -> Unit,
    private val onError: (String) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var tts: TextToSpeech? = null

    @Volatile
    private var isInitialized = false

    @Volatile
    private var initFailed = false

    private var pendingSpeech: PendingUtterance? = null

    private data class PendingUtterance(
        val text: String,
        val speed: Float,
        val languageTag: String
    )

    fun ensureInitialized() {
        if (tts != null || initFailed) return
        mainHandler.post {
            if (tts != null) return@post
            try {
                tts = TextToSpeech(appContext) { status ->
                    if (status == TextToSpeech.SUCCESS) {
                        isInitialized = true
                        attachProgressListener(tts)
                        val queued = pendingSpeech
                        pendingSpeech = null
                        if (queued != null) {
                            speakInternal(queued.text, queued.speed, queued.languageTag)
                        }
                    } else {
                        isInitialized = false
                        initFailed = true
                        onSpeakingChanged(false)
                        onError("Voice output unavailable (TTS init status=$status).")
                    }
                }
            } catch (e: Exception) {
                initFailed = true
                PetLogger.e("TextToSpeech creation failed", e)
                onSpeakingChanged(false)
                onError("Voice output unavailable: ${e.message}")
            }
        }
    }

    fun speak(text: String, speed: Float, languageTag: String) {
        val safeText = sanitizeForSpeech(text)
        if (safeText.isEmpty()) return

        mainHandler.post {
            if (initFailed) {
                onSpeakingChanged(false)
                onError("Voice output unavailable on this device.")
                return@post
            }
            if (tts == null || !isInitialized) {
                pendingSpeech = PendingUtterance(safeText, speed, languageTag)
                ensureInitialized()
                return@post
            }
            speakInternal(safeText, speed, languageTag)
        }
    }

    fun stop() {
        pendingSpeech = null
        // Reset speaking immediately so the mouth stops even if OEM TTS delays onStop().
        onSpeakingChanged(false)
        mainHandler.post {
            runCatching { tts?.stop() }
        }
    }

    fun shutdown() {
        pendingSpeech = null
        onSpeakingChanged(false)
        mainHandler.post {
            runCatching {
                tts?.stop()
                tts?.shutdown()
            }
            tts = null
            isInitialized = false
        }
    }

    private fun speakInternal(text: String, speed: Float, languageTag: String) {
        val engine = tts ?: return
        val locale = Locale.forLanguageTag(languageTag)
        val langResult = runCatching { engine.setLanguage(locale) }
            .getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)

        if (langResult == TextToSpeech.LANG_MISSING_DATA ||
            langResult == TextToSpeech.LANG_NOT_SUPPORTED
        ) {
            // Fall back to English if Hindi voice data isn't installed, while reporting visibly if even fallback fails.
            val fallback = engine.setLanguage(Locale.US)
            if (fallback == TextToSpeech.LANG_MISSING_DATA ||
                fallback == TextToSpeech.LANG_NOT_SUPPORTED
            ) {
                onSpeakingChanged(false)
                onError("Voice output blocked: TTS language '$languageTag' not installed.")
                return
            } else if (languageTag.startsWith("hi", ignoreCase = true)) {
                PetLogger.w("Hindi TTS pack missing; falling back to English TTS voice.")
            }
        }

        engine.setSpeechRate(speed.coerceIn(0.6f, 1.6f))
        val utteranceId = UUID.randomUUID().toString()
        val res = runCatching {
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        }.getOrDefault(TextToSpeech.ERROR)

        if (res == TextToSpeech.ERROR) {
            onSpeakingChanged(false)
            onError("Voice output was blocked or failed to start.")
        }
    }

    private fun attachProgressListener(engine: TextToSpeech?) {
        engine?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                onSpeakingChanged(true)
            }

            override fun onRangeStart(
                utteranceId: String?,
                start: Int,
                end: Int,
                frame: Int
            ) {
                onWordPulse()
            }

            override fun onDone(utteranceId: String?) {
                onSpeakingChanged(false)
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                onSpeakingChanged(false)
                this@SpeechOutputManager.onError("Voice output failed during playback.")
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                onSpeakingChanged(false)
                this@SpeechOutputManager.onError("Voice output error (#$errorCode).")
            }

            override fun onStop(utteranceId: String?, interrupted: Boolean) {
                onSpeakingChanged(false)
            }
        })
    }

    companion object {
        /**
         * Ensures sensitive placeholders or overly long technical text are never spoken aloud.
         */
        fun sanitizeForSpeech(raw: String): String {
            val cleaned = raw
                .replace("[REDACTED_PASSWORD]", "password field")
                .replace("[PASSWORD]", "password field")
                .replace("[REDACTED]", "hidden text")
                .replace(Regex("\\s+"), " ")
                .trim()
            return if (cleaned.length > 260) {
                cleaned.take(257).trimEnd() + "..."
            } else {
                cleaned
            }
        }
    }
}
