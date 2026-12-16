package com.example.tamogachi.agent.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler
import android.os.Looper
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

    fun chunkDurationMs(byteCount: Int, sampleRateHz: Int): Long {
        if (byteCount <= 0 || sampleRateHz <= 0) return 0L
        return (byteCount / 2L * 1000L) / sampleRateHz.toLong()
    }

    fun isSpeakerEchoGateActive(
        nowMs: Long,
        speakerGateUntilMs: Long,
        hasExternalHeadset: Boolean
    ): Boolean = !hasExternalHeadset && nowMs < speakerGateUntilMs

    /**
     * Unplayed frames remaining inside an AudioTrack given total written PCM frames
     * and `playbackHeadPosition` (unsigned 32-bit frame counter).
     */
    fun remainingFrames(totalWrittenFrames: Long, playbackHeadFrames: Long): Long {
        if (totalWrittenFrames <= 0L) return 0L
        val played = playbackHeadFrames and 0xFFFFFFFFL
        return (totalWrittenFrames - played).coerceAtLeast(0L)
    }

    /**
     * Guards against stale HAL `playbackHeadPosition` / post-flush races permanently locking the mic gate:
     * once no chunk has been written for longer than [maxDrainWindowMs], remaining buffer is guaranteed 0.
     */
    fun safeRemainingTrackBufferMs(
        totalWrittenFrames: Long,
        playbackHeadFrames: Long,
        sampleRateHz: Int,
        lastWriteAtMs: Long,
        nowMs: Long,
        maxDrainWindowMs: Long = 2_500L
    ): Long {
        if (totalWrittenFrames <= 0L || sampleRateHz <= 0 || lastWriteAtMs <= 0L) return 0L
        if (nowMs - lastWriteAtMs > maxDrainWindowMs) return 0L
        val remaining = remainingFrames(totalWrittenFrames, playbackHeadFrames)
        return ((remaining * 1000L) / sampleRateHz.toLong()).coerceIn(0L, maxDrainWindowMs)
    }
}

/**
 * Full-duplex streaming PCM audio pipeline for Gemini Live:
 * - Captures microphone input as 16 kHz, 16-bit mono little-endian PCM using
 *   `VOICE_COMMUNICATION` + [AcousticEchoCanceler] (+ [NoiseSuppressor] when available).
 * - Streams incoming 24 kHz mono little-endian PCM chunks immediately through [AudioTrack]
 *   routed to the built-in speaker (or connected headset).
 * - Automatically gates mic capture while playing through the built-in loudspeaker (+ echo tail)
 *   so speaker playback never feeds back into Gemini Live as user speech; full-duplex stays
 *   active when headphones/Bluetooth are connected, and tapping to interrupt clears the gate immediately.
 */
class LiveAudioEngine(
    private val appContext: Context,
    private val onCapturedAudioChunkBase64: (base64Pcm: String, rms: Float) -> Unit,
    private val onCaptureGated: () -> Unit = {},
    private val onSilencedChanged: (silenced: Boolean, reason: String?) -> Unit = { _, _ -> },
    private val onUserSpeechEndedLocal: () -> Unit,
    private val onSpeakingStateChanged: (speaking: Boolean, level: Float) -> Unit,
    private val onAudioError: (String) -> Unit
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val audioManager = appContext.getSystemService(AudioManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())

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
    private var audioFocusRequest: AudioFocusRequest? = null

    @Volatile
    private var recordingCallback: AudioManager.AudioRecordingCallback? = null

    @Volatile
    private var playbackQueue = Channel<QueuedAudio>(Channel.UNLIMITED)

    private val isCapturing = AtomicBoolean(false)
    private val isMicMuted = AtomicBoolean(false)
    private val isClientSilenced = AtomicBoolean(false)
    private val playbackGeneration = AtomicLong(0L)
    private val pendingPlaybackChunks = AtomicInteger(0)
    private val totalOutputFramesWritten = AtomicLong(0L)
    private val lastOutputWriteAtMs = AtomicLong(0L)
    private val isWritingToTrack = AtomicBoolean(false)
    private val speakerGateUntilMs = AtomicLong(0L)
    private var savedAudioMode: Int? = null
    private var savedSpeakerphone: Boolean? = null

    @Volatile
    private var externalHeadsetCached = false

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
     * Prevents short local UI chirps played over the loudspeaker from triggering Gemini VAD.
     */
    fun notifyLocalSoundPlayed(durationMs: Long) {
        if (hasExternalHeadsetConnected()) return
        bumpSpeakerGate(durationMs + LOCAL_SFX_TAIL_GUARD_MS)
    }

    private fun bumpSpeakerGate(holdDurationMs: Long) {
        val target = System.currentTimeMillis() + holdDurationMs.coerceAtLeast(0L)
        speakerGateUntilMs.updateAndGet { prev -> maxOf(prev, target) }
    }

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
        isClientSilenced.set(false)
        registerRecordingCallback(record.audioSessionId)

        recordJob?.cancel()
        recordJob = scope.launch {
            val buffer = ByteArray(frameBytes)
            var speechActive = false
            var silenceFrames = 0
            var consecutiveZeroFrames = 0
            var reportedZeroSilence = false
            var frameCounter = 0L
            var maxWindowRms = 0f
            var consecutiveIdleGateSkips = 0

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
                        consecutiveIdleGateSkips = 0
                        continue
                    }

                    val nowMs = System.currentTimeMillis()
                    if (frameCounter % 25L == 0L) {
                        externalHeadsetCached = hasExternalHeadsetConnected()
                    }
                    val activelyPlaying = pendingPlaybackChunks.get() > 0 || isWritingToTrack.get()
                    if (!externalHeadsetCached) {
                        val remainingMs = remainingTrackBufferMs(nowMs)
                        if (activelyPlaying || remainingMs > 0L) {
                            bumpSpeakerGate(remainingMs + ECHO_TAIL_GUARD_MS)
                        }
                    }
                    if (PcmAudioMath.isSpeakerEchoGateActive(nowMs, speakerGateUntilMs.get(), externalHeadsetCached)) {
                        if (activelyPlaying) {
                            consecutiveIdleGateSkips = 0
                        } else {
                            consecutiveIdleGateSkips++
                        }
                        if (consecutiveIdleGateSkips >= MAX_IDLE_GATE_SKIP_FRAMES) {
                            // Failsafe watchdog: never let a stale gate starve mic capture forever.
                            PetLogger.w("LiveAudioEngine speaker echo gate stayed active while idle for ${consecutiveIdleGateSkips * 40}ms; force-resetting gate.")
                            speakerGateUntilMs.set(0L)
                            totalOutputFramesWritten.set(0L)
                            lastOutputWriteAtMs.set(0L)
                            consecutiveIdleGateSkips = 0
                        } else {
                            speechActive = false
                            silenceFrames = 0
                            onCaptureGated()
                            continue
                        }
                    } else {
                        consecutiveIdleGateSkips = 0
                    }

                    val rms = PcmAudioMath.computeRmsNormalized(buffer, read)
                    if (rms > maxWindowRms) maxWindowRms = rms
                    frameCounter++
                    if (frameCounter == 1L || frameCounter % 50L == 0L) {
                        PetLogger.d("LiveAudioEngine mic frame #$frameCounter: bytes=$read rms=$rms peakWindow=$maxWindowRms")
                        maxWindowRms = 0f
                    }

                    if (rms == 0f) {
                        consecutiveZeroFrames++
                        if (consecutiveZeroFrames == ZERO_RMS_SILENCED_THRESHOLD_FRAMES && !reportedZeroSilence) {
                            reportedZeroSilence = true
                            PetLogger.w("LiveAudioEngine detected sustained all-zero PCM (${ZERO_RMS_SILENCED_THRESHOLD_FRAMES} frames); mic may be silenced by another app.")
                            requestVoiceAudioFocus()
                            if (isClientSilenced.compareAndSet(false, true)) {
                                onSilencedChanged(true, "Microphone silenced by another app on screen.")
                            }
                        }
                    } else {
                        consecutiveZeroFrames = 0
                        if (reportedZeroSilence || isClientSilenced.get()) {
                            reportedZeroSilence = false
                            if (isClientSilenced.compareAndSet(true, false)) {
                                onSilencedChanged(false, null)
                            }
                        }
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
                unregisterRecordingCallback()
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
            AudioTrack.Builder()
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
                .build()
        } catch (e: Exception) {
            onAudioError("Voice playback initialization failed: ${e.message}")
            return
        }

        if (track.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { track.release() }
            onAudioError("Voice playback failed to initialize AudioTrack.")
            return
        }

        routeTrackToSpeakerIfNoHeadset(track)
        totalOutputFramesWritten.set(0L)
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
                    externalHeadsetCached = hasExternalHeadsetConnected()
                    val chunkMs = PcmAudioMath.chunkDurationMs(item.pcm.size, OUTPUT_SAMPLE_RATE_HZ)
                    bumpSpeakerGate(remainingTrackBufferMs() + chunkMs + ECHO_TAIL_GUARD_MS)

                    val level = PcmAudioMath.computeRmsNormalized(item.pcm)
                    onSpeakingStateChanged(true, level)

                    var written = 0
                    while (written < item.pcm.size && isActive) {
                        if (item.generation != playbackGeneration.get()) break
                        isWritingToTrack.set(true)
                        val res = try {
                            track.write(
                                item.pcm,
                                written,
                                item.pcm.size - written,
                                AudioTrack.WRITE_BLOCKING
                            )
                        } finally {
                            isWritingToTrack.set(false)
                        }
                        if (res <= 0) break
                        written += res
                        if (item.generation == playbackGeneration.get()) {
                            lastOutputWriteAtMs.set(System.currentTimeMillis())
                            totalOutputFramesWritten.addAndGet((res / 2).toLong())
                        }
                    }
                    if (item.generation == playbackGeneration.get()) {
                        // Hold gate for any unplayed frames still buffered inside AudioTrack + room echo + AudioRecord buffer.
                        bumpSpeakerGate(remainingTrackBufferMs() + ECHO_TAIL_GUARD_MS)
                        scheduleIdleTailCheck(item.generation)
                    }
                }
            } catch (_: CancellationException) {
                // Expected on shutdown
            } catch (e: Exception) {
                PetLogger.e("LiveAudioEngine playback error", e)
            } finally {
                isWritingToTrack.set(false)
                pendingPlaybackChunks.set(0)
                totalOutputFramesWritten.set(0L)
                lastOutputWriteAtMs.set(0L)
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
        externalHeadsetCached = hasExternalHeadsetConnected()
        val chunkMs = PcmAudioMath.chunkDurationMs(decoded.size, OUTPUT_SAMPLE_RATE_HZ)
        lastOutputWriteAtMs.set(System.currentTimeMillis())
        bumpSpeakerGate(remainingTrackBufferMs() + chunkMs + ECHO_TAIL_GUARD_MS)
        val gen = playbackGeneration.get()
        pendingPlaybackChunks.incrementAndGet()
        if (!playbackQueue.trySend(QueuedAudio(gen, decoded)).isSuccess) {
            pendingPlaybackChunks.updateAndGet { c -> (c - 1).coerceAtLeast(0) }
        }
    }

    /**
     * Called on `serverContent.interrupted` or manual tap-to-interrupt to stop audio and reopen the mic immediately.
     */
    fun flushPlaybackForBargeIn() {
        val nextGen = playbackGeneration.incrementAndGet()
        speakerGateUntilMs.set(0L)
        totalOutputFramesWritten.set(0L)
        lastOutputWriteAtMs.set(0L)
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
        speakerGateUntilMs.set(0L)
        totalOutputFramesWritten.set(0L)
        lastOutputWriteAtMs.set(0L)
        isWritingToTrack.set(false)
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

    private fun remainingTrackBufferMs(nowMs: Long = System.currentTimeMillis()): Long {
        val track = audioTrack ?: return 0L
        if (track.playState != AudioTrack.PLAYSTATE_PLAYING) return 0L
        val playedFrames = runCatching { track.playbackHeadPosition.toLong() }.getOrNull() ?: return 0L
        return PcmAudioMath.safeRemainingTrackBufferMs(
            totalWrittenFrames = totalOutputFramesWritten.get(),
            playbackHeadFrames = playedFrames,
            sampleRateHz = OUTPUT_SAMPLE_RATE_HZ,
            lastWriteAtMs = lastOutputWriteAtMs.get(),
            nowMs = nowMs,
            maxDrainWindowMs = MAX_TRACK_DRAIN_WINDOW_MS
        )
    }

    private fun scheduleIdleTailCheck(gen: Long) {
        idleTailJob?.cancel()
        idleTailJob = scope.launch {
            // Wait until AudioTrack actually finishes draining queued output frames.
            var checks = 0
            while (checks < 30 && playbackGeneration.get() == gen) {
                if (pendingPlaybackChunks.get() == 0 && remainingTrackBufferMs() <= 20L) break
                delay(90.milliseconds)
                checks++
            }
            if (playbackGeneration.get() == gen && pendingPlaybackChunks.get() == 0) {
                delay(180.milliseconds)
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

    private fun hasExternalHeadsetConnected(): Boolean {
        val am = audioManager ?: return false
        val outputs = runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull()
            ?: return false
        return outputs.any { dev ->
            dev.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                dev.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                dev.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
        }
    }

    private fun routeTrackToSpeakerIfNoHeadset(track: AudioTrack) {
        if (hasExternalHeadsetConnected()) return
        val am = audioManager ?: return
        val speaker = runCatching {
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
        }.getOrNull() ?: return
        runCatching {
            track.preferredDevice = speaker
            PetLogger.d("AudioTrack preferred output set to BUILTIN_SPEAKER.")
        }
    }

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                if (isCapturing.get()) {
                    enterCommunicationAudioMode()
                    if (isClientSilenced.compareAndSet(true, false)) {
                        onSilencedChanged(false, null)
                    }
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS -> {
                PetLogger.w("LiveAudioEngine lost audio focus (code=$focusChange).")
            }
        }
    }

    private fun requestVoiceAudioFocus() {
        val am = audioManager ?: return
        if (audioFocusRequest != null) return
        runCatching {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAcceptsDelayedFocusGain(true)
                .setOnAudioFocusChangeListener(focusChangeListener, mainHandler)
                .build()
            val status = am.requestAudioFocus(req)
            audioFocusRequest = req
            PetLogger.d("AudioManager.requestAudioFocus(VOICE_COMMUNICATION) -> $status")
        }.onFailure { e ->
            PetLogger.w("requestVoiceAudioFocus failed: ${e.message}")
        }
    }

    private fun registerRecordingCallback(sessionId: Int) {
        val am = audioManager ?: return
        unregisterRecordingCallback()
        val cb = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
                val match = configs.firstOrNull { it.clientAudioSessionId == sessionId } ?: return
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val silenced = match.isClientSilenced
                    val prev = isClientSilenced.getAndSet(silenced)
                    if (silenced && !prev) {
                        PetLogger.w("AudioRecordingCallback: PetAgent mic (session=$sessionId) silenced by Android AudioPolicy!")
                        requestVoiceAudioFocus()
                        onSilencedChanged(true, "Microphone silenced by another app (e.g. Google Voice/Hotword).")
                    } else if (!silenced && prev) {
                        PetLogger.d("AudioRecordingCallback: PetAgent mic unsilenced (session=$sessionId).")
                        onSilencedChanged(false, null)
                    }
                }
            }
        }
        recordingCallback = cb
        runCatching { am.registerAudioRecordingCallback(cb, mainHandler) }
    }

    private fun unregisterRecordingCallback() {
        val am = audioManager ?: return
        val cb = recordingCallback ?: return
        recordingCallback = null
        runCatching { am.unregisterAudioRecordingCallback(cb) }
    }

    private fun enterCommunicationAudioMode() {
        val am = audioManager ?: return
        requestVoiceAudioFocus()
        runCatching {
            if (savedAudioMode == null) {
                savedAudioMode = am.mode
            }
            if (am.mode != AudioManager.MODE_IN_COMMUNICATION) {
                am.mode = AudioManager.MODE_IN_COMMUNICATION
            }
            if (!hasExternalHeadsetConnected()) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val speaker = am.availableCommunicationDevices
                        .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                    if (speaker != null) {
                        val setOk = am.setCommunicationDevice(speaker)
                        PetLogger.d("AudioManager.setCommunicationDevice(BUILTIN_SPEAKER) -> $setOk")
                    }
                }
                if (savedSpeakerphone == null) {
                    @Suppress("DEPRECATION")
                    savedSpeakerphone = am.isSpeakerphoneOn
                }
                @Suppress("DEPRECATION")
                am.isSpeakerphoneOn = true
            }
        }.onFailure { e ->
            PetLogger.w("Could not route communication audio to speaker: ${e.message}")
        }
    }

    private fun restoreCommunicationAudioMode() {
        val am = audioManager ?: return
        unregisterRecordingCallback()
        audioFocusRequest?.let { req ->
            audioFocusRequest = null
            runCatching { am.abandonAudioFocusRequest(req) }
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                am.clearCommunicationDevice()
            }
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
        private const val SPEECH_ENERGY_THRESHOLD = 0.0012f
        private const val SPEECH_END_SILENCE_FRAMES = 14 // ~560ms silence after speech
        private const val ZERO_RMS_SILENCED_THRESHOLD_FRAMES = 75 // ~3s all-zero PCM
        private const val ECHO_TAIL_GUARD_MS = 950L
        private const val LOCAL_SFX_TAIL_GUARD_MS = 550L
        private const val MAX_TRACK_DRAIN_WINDOW_MS = 2_200L
        private const val MAX_IDLE_GATE_SKIP_FRAMES = 65 // ~2.6s max continuous gate while no audio is queued/writing
    }
}
