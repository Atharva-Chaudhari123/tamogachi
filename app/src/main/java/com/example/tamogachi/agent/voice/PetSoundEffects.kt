package com.example.tamogachi.agent.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.example.tamogachi.agent.util.PetLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * Tactile synthesized UI sound effects for PetAgent state transitions.
 *
 * Uses pure 24 kHz mono PCM tones with subtle pitch randomization (+/- 5%) so
 * there is zero perceived dead air before Gemini Live's audio stream arrives
 * and no external audio asset files are required.
 */
object LiveSfxSynthesizer {
    const val SAMPLE_RATE_HZ = 24000

    enum class EffectType {
        CONNECT,
        LISTENING_START,
        SPEECH_END_CHIRP,
        TASK_START,
        BARGE_IN,
        ERROR_BOOP
    }

    /**
     * Generates a short little-endian 16-bit PCM mono buffer with pitch jitter.
     */
    fun synthesize(effect: EffectType, pitchMultiplier: Float = randomPitchMultiplier()): ByteArray {
        val factor = pitchMultiplier.coerceIn(0.85f, 1.15f)
        val samples = when (effect) {
            EffectType.CONNECT -> concat(
                glideTone(580f * factor, 780f * factor, durationMs = 55, gain = 0.22f),
                silence(18),
                glideTone(780f * factor, 980f * factor, durationMs = 65, gain = 0.24f)
            )
            EffectType.LISTENING_START ->
                glideTone(520f * factor, 660f * factor, durationMs = 50, gain = 0.20f)
            EffectType.SPEECH_END_CHIRP ->
                // Soft settling chirp right when user speech ends
                glideTone(740f * factor, 560f * factor, durationMs = 55, gain = 0.16f)
            EffectType.TASK_START -> concat(
                glideTone(660f * factor, 660f * factor, durationMs = 45, gain = 0.20f),
                silence(18),
                glideTone(880f * factor, 960f * factor, durationMs = 65, gain = 0.22f)
            )
            EffectType.BARGE_IN ->
                glideTone(420f * factor, 280f * factor, durationMs = 38, gain = 0.16f)
            EffectType.ERROR_BOOP -> concat(
                glideTone(330f * factor, 260f * factor, durationMs = 70, gain = 0.20f),
                silence(15),
                glideTone(250f * factor, 210f * factor, durationMs = 80, gain = 0.18f)
            )
        }
        return shortsToLittleEndianBytes(samples)
    }

    fun randomPitchMultiplier(): Float = 0.95f + Random.nextFloat() * 0.10f

    private fun glideTone(startHz: Float, endHz: Float, durationMs: Int, gain: Float): ShortArray {
        val count = (SAMPLE_RATE_HZ * durationMs) / 1000
        if (count <= 0) return ShortArray(0)
        val out = ShortArray(count)
        var phase = 0.0
        val fadeSamples = (count * 0.18f).toInt().coerceAtLeast(1)
        for (i in 0 until count) {
            val t = i.toFloat() / count.toFloat()
            val freq = startHz + (endHz - startHz) * t
            phase += (2.0 * PI * freq) / SAMPLE_RATE_HZ
            val env = when {
                i < fadeSamples -> i.toFloat() / fadeSamples.toFloat()
                i > count - fadeSamples -> (count - i).toFloat() / fadeSamples.toFloat()
                else -> 1f
            }.coerceIn(0f, 1f)
            val sample = (sin(phase) * gain * env * Short.MAX_VALUE).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            out[i] = sample.toShort()
        }
        return out
    }

    private fun silence(durationMs: Int): ShortArray =
        ShortArray(((SAMPLE_RATE_HZ * durationMs) / 1000).coerceAtLeast(0))

    private fun concat(vararg arrays: ShortArray): ShortArray {
        val total = arrays.sumOf { it.size }
        val out = ShortArray(total)
        var offset = 0
        for (arr in arrays) {
            arr.copyInto(out, offset)
            offset += arr.size
        }
        return out
    }

    internal fun shortsToLittleEndianBytes(samples: ShortArray): ByteArray {
        val out = ByteArray(samples.size * 2)
        for (i in samples.indices) {
            val s = samples[i].toInt()
            out[i * 2] = (s and 0xFF).toByte()
            out[i * 2 + 1] = ((s ushr 8) and 0xFF).toByte()
        }
        return out
    }
}

/**
 * Short UI cues use preloaded SoundPool clips where available. The existing PCM
 * synthesizer remains the offline fallback for cues without a bundled clip.
 */
class PetSoundEffects(
    context: android.content.Context,
    private val isEnabledProvider: () -> Boolean = { true },
    private val volumeProvider: () -> Float = { 1f },
    private val onSoundPlaybackStarted: (durationMs: Long) -> Unit = {}
) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(android.media.AudioManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val soundPool = android.media.SoundPool.Builder()
        .setMaxStreams(4)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
        )
        .build()
    private val loadedIds = java.util.concurrent.ConcurrentHashMap<Int, Int>()
    private val readyIds = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()

    init {
        soundPool.setOnLoadCompleteListener { _, sampleId, status ->
            if (status == 0) readyIds += sampleId
        }
        externalResourceForCue().forEach { (cue, resId) ->
            loadedIds[cue.ordinal] = soundPool.load(appContext, resId, 1)
        }
    }

    fun play(effect: LiveSfxSynthesizer.EffectType) {
        if (!isEnabledProvider() || audioManager?.ringerMode == android.media.AudioManager.RINGER_MODE_SILENT) return
        // Keep the restrained tonal cues: the larger sampled pack did not fit Weeptchi's character.
        playPcmFallback(effect)
    }

    private fun playPcmFallback(effect: LiveSfxSynthesizer.EffectType) {
        scope.launch {
            val pcm = LiveSfxSynthesizer.synthesize(effect)
            if (pcm.isEmpty()) return@launch
            val durationMs = (pcm.size / 2L * 1000L) / LiveSfxSynthesizer.SAMPLE_RATE_HZ
            onSoundPlaybackStarted(durationMs)
            var track: AudioTrack? = null
            try {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                val format = AudioFormat.Builder()
                    .setSampleRate(LiveSfxSynthesizer.SAMPLE_RATE_HZ)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
                track = AudioTrack.Builder().setAudioAttributes(attrs).setAudioFormat(format)
                    .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(pcm.size).build()
                track.setVolume(volumeProvider().coerceIn(0f, 1f))
                track.write(pcm, 0, pcm.size)
                track.play()
                Thread.sleep(durationMs + 45L)
            } catch (e: Exception) {
                PetLogger.w("PetSoundEffects fallback skipped for ${effect.name}: ${e.message}")
            } finally {
                runCatching { track?.stop(); track?.release() }
            }
        }
    }

    fun release() {
        soundPool.release()
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
    }

    private fun externalResourceForCue(): Map<LiveSfxSynthesizer.EffectType, Int> = mapOf(
        LiveSfxSynthesizer.EffectType.CONNECT to com.example.tamogachi.R.raw.pet_sfx_connect,
        LiveSfxSynthesizer.EffectType.LISTENING_START to com.example.tamogachi.R.raw.pet_sfx_select,
        LiveSfxSynthesizer.EffectType.SPEECH_END_CHIRP to com.example.tamogachi.R.raw.pet_sfx_processing,
        LiveSfxSynthesizer.EffectType.TASK_START to com.example.tamogachi.R.raw.pet_sfx_level_up,
        LiveSfxSynthesizer.EffectType.BARGE_IN to com.example.tamogachi.R.raw.pet_sfx_notification,
        LiveSfxSynthesizer.EffectType.ERROR_BOOP to com.example.tamogachi.R.raw.pet_sfx_error
    )
}
