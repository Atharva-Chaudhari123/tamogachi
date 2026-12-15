package com.example.tamogachi.agent.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import com.example.tamogachi.agent.util.PetLogger

/**
 * Push-to-talk (tap-to-speak) wrapper around Android's built-in [SpeechRecognizer].
 *
 * Guarantees:
 * - Strictly runs on [Looper.getMainLooper()] as required by [SpeechRecognizer].
 * - Active ONLY after the user taps Mic until one utterance completes or is cancelled.
 * - Never records or stores audio files locally.
 * - Fails visibly with clear messages if mic permission is missing, offline, or
 *   blocked while another app is in the foreground.
 */
class SpeechInputManager(
    private val appContext: Context,
    private val onListeningChanged: (Boolean) -> Unit,
    private val onPartialTranscript: (String) -> Unit,
    private val onFinalTranscript: (String) -> Unit,
    private val onError: (String) -> Unit
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var activeSession = false

    fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

    fun startListening(languageTag: String) {
        mainHandler.post {
            if (!hasRecordAudioPermission()) {
                onListeningChanged(false)
                onError("Can't hear you right now: Microphone permission is not granted.")
                return@post
            }

            if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
                onListeningChanged(false)
                onError("Can't hear you right now: No speech recognition service available on this device.")
                return@post
            }

            destroyRecognizerInternal()

            val sr = try {
                SpeechRecognizer.createSpeechRecognizer(appContext)
            } catch (e: Exception) {
                PetLogger.e("Failed to create SpeechRecognizer", e)
                onListeningChanged(false)
                onError("Can't hear you right now: Could not start microphone (${e.message}).")
                return@post
            }

            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    activeSession = true
                    onListeningChanged(true)
                    vibrateStartCue()
                }

                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit

                override fun onEndOfSpeech() {
                    // Wait for onResults or onError to finalize.
                }

                override fun onError(error: Int) {
                    activeSession = false
                    onListeningChanged(false)
                    destroyRecognizerInternal()
                    val msg = mapRecognizerError(error, languageTag)
                    PetLogger.w("SpeechRecognizer error($error): $msg")
                    onError(msg)
                }

                override fun onResults(results: Bundle?) {
                    activeSession = false
                    onListeningChanged(false)
                    val matches = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val best = matches?.firstOrNull { it.isNotBlank() }?.trim()
                    destroyRecognizerInternal()

                    if (best.isNullOrEmpty()) {
                        onError("Can't hear you right now: Didn't catch any words.")
                    } else {
                        PetLogger.d("SpeechRecognizer heard: \"$best\"")
                        onFinalTranscript(best)
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull { it.isNotBlank() }
                        ?.trim()
                    if (!partial.isNullOrEmpty()) {
                        onPartialTranscript(partial)
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })

            recognizer = sr

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                )
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, languageTag)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
            }

            try {
                activeSession = true
                onListeningChanged(true)
                sr.startListening(intent)
            } catch (se: SecurityException) {
                activeSession = false
                onListeningChanged(false)
                destroyRecognizerInternal()
                PetLogger.w("SpeechRecognizer SecurityException", se)
                onError("Can't hear you right now: Microphone blocked by Android background restrictions.")
            } catch (e: Exception) {
                activeSession = false
                onListeningChanged(false)
                destroyRecognizerInternal()
                PetLogger.e("SpeechRecognizer startListening failed", e)
                onError("Can't hear you right now: ${e.message ?: "Speech input failed"}")
            }
        }
    }

    fun cancelListening() {
        mainHandler.post {
            activeSession = false
            onListeningChanged(false)
            runCatching { recognizer?.cancel() }
            destroyRecognizerInternal()
        }
    }

    fun destroy() {
        mainHandler.post {
            activeSession = false
            onListeningChanged(false)
            destroyRecognizerInternal()
        }
    }

    private fun destroyRecognizerInternal() {
        val sr = recognizer
        recognizer = null
        if (sr != null) {
            runCatching { sr.destroy() }
        }
    }

    @SuppressLint("MissingPermission")
    private fun vibrateStartCue() {
        runCatching {
            val effect = VibrationEffect.createOneShot(75L, VibrationEffect.DEFAULT_AMPLITUDE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                appContext.getSystemService(VibratorManager::class.java)?.defaultVibrator?.vibrate(effect)
            } else {
                @Suppress("DEPRECATION")
                appContext.getSystemService(Vibrator::class.java)?.vibrate(effect)
            }
        }
    }

    private fun mapRecognizerError(errorCode: Int, languageTag: String): String = when (errorCode) {
        SpeechRecognizer.ERROR_NO_MATCH ->
            "Can't hear you right now: Didn't catch any speech."
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
            "Can't hear you right now: Timed out waiting for speech."
        SpeechRecognizer.ERROR_NETWORK,
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
            "Can't hear you right now: No internet for speech recognition (or offline pack missing)."
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
            "Can't hear you right now: Microphone permission missing or blocked in background."
        SpeechRecognizer.ERROR_AUDIO ->
            "Can't hear you right now: Audio recording blocked or microphone busy."
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY ->
            "Can't hear you right now: Speech recognizer is busy—try again."
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
            "Can't hear you right now: Language '$languageTag' is unavailable on this speech engine."
        SpeechRecognizer.ERROR_CLIENT ->
            "Speech listening cancelled."
        else ->
            "Can't hear you right now: Speech error #$errorCode."
    }
}
