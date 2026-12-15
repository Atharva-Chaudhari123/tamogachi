package com.example.tamogachi.agent.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.util.Base64
import androidx.core.content.ContextCompat
import com.example.tamogachi.agent.util.PetLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.sqrt
import kotlin.time.Duration.Companion.milliseconds

/**
 * Pure PCM helper math kept free of Android framework dependencies for unit testing.
 */
object PcmAudioMath {
    /**
     * Normalized RMS amplitude in [0.0f, 1.0f] for 16-bit little-endian signed PCM bytes.
     */
    fun computeRmsNormalized(pcmBytes: ByteArray, length: Int = pcmBytes.size): Float {
        val usable = length.coerceAtMost(pcmBytes.size)
        val sampleCount = usable / 2
        if (sampleCount <= 0) return 0f
        var sumSq = 0.0
        for (i in 0 until sampleCount) {
            val lo = pcmBytes[i * 2].toInt() and 0xFF
            val hi = pcmBytes[i * 2 + 1].toInt()
            val sample = ((hi shl 8) or lo).toShort().toDouble()
            sumSq += sample * sample
        }
        val rms = sqrt(sumSq / sampleCount.toDouble())
        return (rms / Short.MAX_VALUE.toDouble()).toFloat().coerceIn(0f, 1f)
    }
}

/**
 * Full-duplex streaming PCM audio pipeline for Gemini Live:
 * - Captures microphone input as 16 kHz, 16-bit mono little-endian PCM using
 *   `VOICE_COMMUNICATION` + [AcousticEchoCanceler] (+ [NoiseSuppressor] when available).
 * - Streams incoming 24 kHz mono little-endian PCM chunks immediately through [AudioTrack]
 *   routed for voice communication (`USAGE_VOICE_COMMUNICATION`).
 * - Supports instant barge-in flushing via [flushPlaybackForBargeIn] and end-of-user-speech
 *   chirp detection.
 */
class LiveAudioEngine(
    private val appContext: Context,
    private val onCapturedAudioChunkBase64: (base64Pcm: String, rms: Float) -> Unit,
    private val onUserSpeechEndedLocal: () -> Unit,
    private val onSpeakingStateChanged: (speaking: Boolean, level: Float) -> Unit,
    private val onAudioError: (String) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val audioManager = appContext.getSystemService(AudioManager::class.java)

    private var recordJob: Job? = null
    private var playJob: Job? = null
    private var idleTailJob: Job? = null

    @Volatile
    private var audioRecord: AudioRecord? = null

    @Volatile
    private var audioTrack: AudioTrack? = null

    @Volatile
    private var echoCanceler: AcousticEchoCanceler? = null

    @Volatile
    private var noiseSuppressor: NoiseSuppressor? = null

    @Volatile
    private var playbackQueue = Channel<QueuedAudio>(Channel.UNLIMITED)

    private val isCapturing = AtomicBoolean(false)
    private val isMicMuted = AtomicBoolean(false)
    private val playbackGeneration = AtomicLong(0L)
    private val pendingPlaybackChunks = AtomicInteger(0)
    private var savedAudioMode: Int? = null
    private var savedSpeakerphone: Boolean? = null

    private class QueuedAudio(
        val generation: Long,
        val pcm: ByteArray
    )

    fun hasRecordAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

    fun currentAudioSessionId(): Int = audioRecord?.audioSessionId ?: 0

    fun setMicMuted(muted: Boolean) {
        isMicMuted.set(muted)
    }

    fun isMicMuted(): Boolean = isMicMuted.get()

    /**
     * Starts both the 16 kHz mic capture loop and the 24 kHz streaming playback worker.
     * Captures first so `AudioRecord.audioSessionId` can be shared with `AudioTrack` for AEC.
     */
    fun startFullDuplex(): Boolean {
        if (!hasRecordAudioPermission()) {
            onAudioError("Can't hear you right now: Microphone permission is not granted.")
            return false
        }
        if (isCapturing.get()) return true

        enterCommunicationAudioMode()
        val captureStarted = startCaptureLoop()
        if (captureStarted) {
            startPlaybackWorkerIfNeeded()
        }
        return captureStarted
    }

    fun startPlaybackOnly() {
        enterCommunicationAudioMode()
        startPlaybackWorkerIfNeeded()
    }

    @SuppressLint("MissingPermission")
    private fun startCaptureLoop(): Boolean {
        if (!hasRecordAudioPermission()) {
            onAudioError("Microphone permission denied.")
            return false
        }

        val minBuf = AudioRecord.getMinBufferSize(
            INPUT_SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) {
            onAudioError("Device audio capture configuration unsupported.")
            return false
        }

        val frameBytes = INPUT_CHUNK_SAMPLES * 2 // 40ms @ 16kHz = 640 samples = 1280 bytes
        val bufferSize = maxOf(minBuf * 2, frameBytes * 4)

        val record = try {
            AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(INPUT_SAMPLE_RATE_HZ)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .build()
                )
                .setBufferSizeInBytes(bufferSize)
                .build()
        } catch (se: SecurityException) {
            onAudioError("Can't hear you right now: Microphone access blocked (${se.message}).")
            return false
        } catch (e: Exception) {
            onAudioError("Failed to initialize microphone: ${e.message}")
            return false
        }

        if (record.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { record.release() }
            onAudioError("Can't hear you right now: AudioRecord failed to initialize.")
            return false
        }

        attachAudioEffects(record.audioSessionId)

        try {
            record.startRecording()
        } catch (e: Exception) {
            releaseAudioEffects()
            runCatching { record.release() }
            onAudioError("Can't hear you right now: AudioRecord start failed (${e.message}).")
            return false
        }

        audioRecord = record
        isCapturing.set(true)

        recordJob?.cancel()
        recordJob = scope.launch {
            val buffer = ByteArray(frameBytes)
            var speechActive = false
            var silenceFrames = 0
            var frameCounter = 0L
            var maxWindowRms = 0f

            try {
                while (isActive && isCapturing.get()) {
                    val read = record.read(buffer, 0, buffer.size)
                    if (read < 0) {
                        PetLogger.w("AudioRecord.read returned error code $read")
                        if (read == AudioRecord.ERROR_DEAD_OBJECT || read == AudioRecord.ERROR_INVALID_OPERATION) {
                            onAudioError("Can't hear you right now: Microphone stream interrupted ($read).")
                            break
                        }
                        continue
                    }
                    if (read == 0) continue

                    if (isMicMuted.get()) {
                        speechActive = false
                        silenceFrames = 0
                        continue
                    }

                    val rms = PcmAudioMath.computeRmsNormalized(buffer, read)
                    if (rms > maxWindowRms) maxWindowRms = rms
                    frameCounter++
                    if (frameCounter == 1L || frameCounter % 50L == 0L) {
                        PetLogger.d("LiveAudioEngine mic frame #$frameCounter: bytes=$read rms=$rms peakWindow=$maxWindowRms")
                        maxWindowRms = 0f
                    }

                    if (rms >= SPEECH_ENERGY_THRESHOLD) {
                        speechActive = true
                        silenceFrames = 0
                    } else if (speechActive) {
                        silenceFrames++
                        if (silenceFrames >= SPEECH_END_SILENCE_FRAMES) {
                            speechActive = false
                            silenceFrames = 0
                            onUserSpeechEndedLocal()
                        }
                    }

                    val base64 = Base64.encodeToString(buffer, 0, read, Base64.NO_WRAP)
                    onCapturedAudioChunkBase64(base64, rms)
                }
            } catch (_: CancellationException) {
                // Expected on stop
            } catch (e: Exception) {
                PetLogger.e("LiveAudioEngine capture error", e)
                onAudioError("Can't hear you right now: ${e.message ?: "Microphone capture stopped"}")
            } finally {
                isCapturing.set(false)
                releaseAudioEffects()
                runCatching { record.stop() }
                runCatching { record.release() }
                if (audioRecord === record) {
                    audioRecord = null
                }
            }
        }
        return true
    }

    private fun startPlaybackWorkerIfNeeded() {
        if (playJob?.isActive == true && audioTrack != null) return

        val minBuf = AudioTrack.getMinBufferSize(
            OUTPUT_SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val bufferSize = maxOf(minBuf * 2, OUTPUT_SAMPLE_RATE_HZ / 5 * 2) // >= 200ms buffer

        val track = try {
            val builder = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(OUTPUT_SAMPLE_RATE_HZ)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(bufferSize)

            val captureSession = audioRecord?.audioSessionId ?: 0
            if (captureSession > 0) {
                builder.setSessionId(captureSession)
            }
            builder.build()
        } catch (e: Exception) {
            onAudioError("Voice playback initialization failed: ${e.message}")
            return
        }

        if (track.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { track.release() }
            onAudioError("Voice playback failed to initialize AudioTrack.")
            return
        }

        track.play()
        audioTrack = track
        playbackQueue = Channel(Channel.UNLIMITED)

        playJob?.cancel()
        playJob = scope.launch {
            try {
                for (item in playbackQueue) {
                    pendingPlaybackChunks.updateAndGet { c -> (c - 1).coerceAtLeast(0) }
                    if (!isActive) break
                    if (item.generation != playbackGeneration.get()) continue
                    if (item.pcm.isEmpty()) continue

                    idleTailJob?.cancel()
                    val level = PcmAudioMath.computeRmsNormalized(item.pcm)
                    onSpeakingStateChanged(true, level)

                    var written = 0
                    while (written < item.pcm.size && isActive) {
                        if (item.generation != playbackGeneration.get()) break
                        val res = track.write(
                            item.pcm,
                            written,
                            item.pcm.size - written,
                            AudioTrack.WRITE_BLOCKING
                        )
                        if (res <= 0) break
                        written += res
                    }
                    scheduleIdleTailCheck(item.generation)
                }
            } catch (_: CancellationException) {
                // Expected on shutdown
            } catch (e: Exception) {
                PetLogger.e("LiveAudioEngine playback error", e)
            } finally {
                pendingPlaybackChunks.set(0)
                onSpeakingStateChanged(false, 0f)
                runCatching {
                    track.pause()
                    track.flush()
                    track.stop()
                    track.release()
                }
                if (audioTrack === track) {
                    audioTrack = null
                }
            }
        }
    }

    /**
     * Decodes a base64 24 kHz PCM chunk from `serverContent.modelTurn` and plays it immediately.
     */
    fun enqueueOutputAudioBase64(base64Pcm: String) {
        if (base64Pcm.isBlank()) return
        startPlaybackWorkerIfNeeded()
        val decoded = try {
            Base64.decode(base64Pcm, Base64.DEFAULT)
        } catch (_: IllegalArgumentException) {
            return
        }
        if (decoded.isEmpty()) return
        val gen = playbackGeneration.get()
        pendingPlaybackChunks.incrementAndGet()
        if (!playbackQueue.trySend(QueuedAudio(gen, decoded)).isSuccess) {
            pendingPlaybackChunks.updateAndGet { c -> (c - 1).coerceAtLeast(0) }
        }
    }

    /**
     * Called on `serverContent.interrupted` (user barge-in) to stop and flush audio immediately.
     */
    fun flushPlaybackForBargeIn() {
        val nextGen = playbackGeneration.incrementAndGet()
        idleTailJob?.cancel()
        drainQueue()
        val track = audioTrack
        if (track != null) {
            runCatching {
                track.pause()
                track.flush()
                track.play()
            }
        }
        onSpeakingStateChanged(false, 0f)
        PetLogger.d("LiveAudioEngine flushed playback buffer for barge-in (gen=$nextGen).")
    }

    fun markModelTurnComplete() {
        scheduleIdleTailCheck(playbackGeneration.get())
    }

    fun stopAll() {
        playbackGeneration.incrementAndGet()
        isCapturing.set(false)
        idleTailJob?.cancel()
        recordJob?.cancel()
        recordJob = null
        drainQueue()
        playbackQueue.close()
        playJob?.cancel()
        playJob = null
        onSpeakingStateChanged(false, 0f)
        restoreCommunicationAudioMode()
    }

    private fun scheduleIdleTailCheck(gen: Long) {
        idleTailJob?.cancel()
        idleTailJob = scope.launch {
            delay(280.milliseconds)
            if (playbackGeneration.get() == gen && pendingPlaybackChunks.get() == 0) {
                onSpeakingStateChanged(false, 0f)
            }
        }
    }

    private fun drainQueue() {
        while (true) {
            if (!playbackQueue.tryReceive().isSuccess) break
        }
        pendingPlaybackChunks.set(0)
    }

    private fun attachAudioEffects(sessionId: Int) {
        releaseAudioEffects()
        runCatching {
            if (AcousticEchoCanceler.isAvailable()) {
                echoCanceler = AcousticEchoCanceler.create(sessionId)?.apply {
                    enabled = true
                }
                PetLogger.d("AcousticEchoCanceler enabled=$sessionId (active=${echoCanceler?.enabled})")
            } else {
                PetLogger.w("AcousticEchoCanceler not reported available on this device.")
            }
        }.onFailure { e ->
            PetLogger.w("AcousticEchoCanceler attach failed: ${e.message}")
        }

        runCatching {
            if (NoiseSuppressor.isAvailable()) {
                noiseSuppressor = NoiseSuppressor.create(sessionId)?.apply {
                    enabled = true
                }
            }
        }
    }

    private fun releaseAudioEffects() {
        runCatching { echoCanceler?.release() }
        echoCanceler = null
        runCatching { noiseSuppressor?.release() }
        noiseSuppressor = null
    }

    private fun enterCommunicationAudioMode() {
        val am = audioManager ?: return
        runCatching {
            if (savedAudioMode == null) {
                savedAudioMode = am.mode
            }
            if (am.mode != AudioManager.MODE_IN_COMMUNICATION) {
                am.mode = AudioManager.MODE_IN_COMMUNICATION
            }
            @Suppress("DEPRECATION")
            if (!am.isBluetoothScoOn && !am.isWiredHeadsetOn) {
                if (savedSpeakerphone == null) {
                    savedSpeakerphone = am.isSpeakerphoneOn
                }
                am.isSpeakerphoneOn = true
            }
        }.onFailure { e ->
            PetLogger.w("Could not switch AudioManager to MODE_IN_COMMUNICATION: ${e.message}")
        }
    }

    private fun restoreCommunicationAudioMode() {
        val am = audioManager ?: return
        runCatching {
            savedSpeakerphone?.let { prev ->
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = prev
            }
            savedSpeakerphone = null
            savedAudioMode?.let { prev ->
                am.mode = prev
            }
            savedAudioMode = null
        }
    }

    companion object {
        const val INPUT_SAMPLE_RATE_HZ = 16000
        const val OUTPUT_SAMPLE_RATE_HZ = 24000
        const val INPUT_CHUNK_SAMPLES = 640 // 40ms @ 16kHz -> 1280 bytes PCM
        private const val SPEECH_ENERGY_THRESHOLD = 0.015f
        private const val SPEECH_END_SILENCE_FRAMES = 14 // ~560ms silence after speech
    }
}
