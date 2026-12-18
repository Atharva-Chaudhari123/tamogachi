package com.example.tamogachi.agent.config

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * User-configurable settings for PetAgent.
 */
data class AgentSettings(
    val modelName: String = DEFAULT_MODEL_NAME,
    val liveModelName: String = DEFAULT_LIVE_MODEL_NAME,
    val liveVoiceName: String = DEFAULT_LIVE_VOICE_NAME,
    val liveAutoReconnect: Boolean = true,
    val liveScreenShareAutoStart: Boolean = false,
    val maxSteps: Int = DEFAULT_MAX_STEPS,
    val sendScreenshots: Boolean = false,
    val confirmationTimeoutSeconds: Int = DEFAULT_CONFIRMATION_TIMEOUT_SECONDS,
    val voiceOutputEnabled: Boolean = true,
    val speechSpeed: Float = DEFAULT_SPEECH_SPEED,
    val recognitionLanguage: String = DEFAULT_RECOGNITION_LANGUAGE,
    val spokenTaskUpdates: Boolean = false,
    val conversationMemoryEnabled: Boolean = true,
    val autoBlindsEnabled: Boolean = true,
    val autoBlindsTimeoutSeconds: Int = DEFAULT_AUTO_BLINDS_TIMEOUT_SECONDS,
    val lockScreenCompanionEnabled: Boolean = true,
    val lockScreenActivityFallbackEnabled: Boolean = false,
    val petSfxEnabled: Boolean = true,
    val petSfxVolume: Float = DEFAULT_SFX_VOLUME,
    val lockScreenSoundEnabled: Boolean = true,
    val lockScreenBedtimeSoundAllowed: Boolean = false,
    val hasApiKey: Boolean = false,
    val hasApprovalPin: Boolean = false
) {
    companion object {
        const val DEFAULT_MODEL_NAME = "gemini-3.8-flash"
        const val DEFAULT_LIVE_MODEL_NAME = "gemini-4-live"
        const val DEFAULT_LIVE_VOICE_NAME = "Aoede"
        val SUPPORTED_LIVE_VOICES = listOf("Aoede", "Puck", "Kore", "Charon", "Fenrir")
        const val DEFAULT_COMPRESSION_TRIGGER_TOKENS = 16_000
        const val DEFAULT_MAX_STEPS = 20
        const val MIN_STEPS = 1
        const val MAX_STEPS_CAP = 50
        const val DEFAULT_CONFIRMATION_TIMEOUT_SECONDS = 60
        const val MIN_CONFIRMATION_TIMEOUT_SECONDS = 10
        const val MAX_CONFIRMATION_TIMEOUT_SECONDS = 300
        const val DEFAULT_AUTO_BLINDS_TIMEOUT_SECONDS = 90 // 1.5 minutes
        const val MIN_AUTO_BLINDS_TIMEOUT_SECONDS = 30
        const val MAX_AUTO_BLINDS_TIMEOUT_SECONDS = 600
        const val DEFAULT_SPEECH_SPEED = 1.0f
        const val MIN_SPEECH_SPEED = 0.6f
        const val MAX_SPEECH_SPEED = 1.6f
        const val DEFAULT_SFX_VOLUME = 0.85f
        const val DEFAULT_RECOGNITION_LANGUAGE = "en-IN"
        val SUPPORTED_LANGUAGES = listOf("en-IN", "en-US", "hi-IN")
    }
}

data class OverlayPosition(
    val x: Int,
    val y: Int,
    val isSnappedRight: Boolean = true
)

/**
 * Persists non-secret agent settings and overlay position in private SharedPreferences,
 * and delegates the API key to [SecureKeyStore].
 */
class AgentSettingsRepository(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val secureKeyStore = SecureKeyStore(context.applicationContext)

    private val _settings = MutableStateFlow(readFromDisk())
    val settings: StateFlow<AgentSettings> = _settings.asStateFlow()

    fun currentSettings(): AgentSettings = _settings.value

    fun loadApiKey(): String? = secureKeyStore.loadApiKey()

    fun saveApiKey(rawKey: String) {
        secureKeyStore.saveApiKey(rawKey)
        refresh()
    }

    fun clearApiKey() {
        secureKeyStore.clearApiKey()
        refresh()
    }

    fun saveApprovalPin(rawPin: String) {
        secureKeyStore.saveApprovalPin(rawPin)
        refresh()
    }

    fun verifyApprovalPin(candidatePin: String): Boolean =
        secureKeyStore.verifyApprovalPin(candidatePin)

    fun clearApprovalPin() {
        secureKeyStore.clearApprovalPin()
        refresh()
    }

    fun updateSettings(
        modelName: String,
        maxSteps: Int,
        sendScreenshots: Boolean,
        confirmationTimeoutSeconds: Int = currentSettings().confirmationTimeoutSeconds,
        voiceOutputEnabled: Boolean = currentSettings().voiceOutputEnabled,
        speechSpeed: Float = currentSettings().speechSpeed,
        recognitionLanguage: String = currentSettings().recognitionLanguage,
        spokenTaskUpdates: Boolean = currentSettings().spokenTaskUpdates,
        conversationMemoryEnabled: Boolean = currentSettings().conversationMemoryEnabled,
        liveModelName: String = currentSettings().liveModelName,
        liveVoiceName: String = currentSettings().liveVoiceName,
        liveAutoReconnect: Boolean = currentSettings().liveAutoReconnect,
        liveScreenShareAutoStart: Boolean = currentSettings().liveScreenShareAutoStart,
        autoBlindsEnabled: Boolean = currentSettings().autoBlindsEnabled,
        autoBlindsTimeoutSeconds: Int = currentSettings().autoBlindsTimeoutSeconds,
        lockScreenCompanionEnabled: Boolean = currentSettings().lockScreenCompanionEnabled,
        lockScreenActivityFallbackEnabled: Boolean = currentSettings().lockScreenActivityFallbackEnabled,
        petSfxEnabled: Boolean = currentSettings().petSfxEnabled,
        petSfxVolume: Float = currentSettings().petSfxVolume,
        lockScreenSoundEnabled: Boolean = currentSettings().lockScreenSoundEnabled,
        lockScreenBedtimeSoundAllowed: Boolean = currentSettings().lockScreenBedtimeSoundAllowed
    ) {
        val cleanModel = modelName.trim().ifEmpty { AgentSettings.DEFAULT_MODEL_NAME }
        val cleanLiveModel = liveModelName.trim().ifEmpty { AgentSettings.DEFAULT_LIVE_MODEL_NAME }
        val cleanLiveVoice = liveVoiceName.trim().takeIf { it in AgentSettings.SUPPORTED_LIVE_VOICES }
            ?: AgentSettings.DEFAULT_LIVE_VOICE_NAME
        val cleanMaxSteps = maxSteps.coerceIn(AgentSettings.MIN_STEPS, AgentSettings.MAX_STEPS_CAP)
        val cleanTimeout = confirmationTimeoutSeconds.coerceIn(
            AgentSettings.MIN_CONFIRMATION_TIMEOUT_SECONDS,
            AgentSettings.MAX_CONFIRMATION_TIMEOUT_SECONDS
        )
        val cleanBlindsTimeout = autoBlindsTimeoutSeconds.coerceIn(
            AgentSettings.MIN_AUTO_BLINDS_TIMEOUT_SECONDS,
            AgentSettings.MAX_AUTO_BLINDS_TIMEOUT_SECONDS
        )
        val cleanSpeed = speechSpeed.coerceIn(
            AgentSettings.MIN_SPEECH_SPEED,
            AgentSettings.MAX_SPEECH_SPEED
        )
        val cleanSfxVol = petSfxVolume.coerceIn(0f, 1f)
        val cleanLang = recognitionLanguage.takeIf { it in AgentSettings.SUPPORTED_LANGUAGES }
            ?: AgentSettings.DEFAULT_RECOGNITION_LANGUAGE

        prefs.edit()
            .putString(KEY_MODEL_NAME, cleanModel)
            .putString(KEY_LIVE_MODEL_NAME, cleanLiveModel)
            .putString(KEY_LIVE_VOICE_NAME, cleanLiveVoice)
            .putBoolean(KEY_LIVE_AUTO_RECONNECT, liveAutoReconnect)
            .putBoolean(KEY_LIVE_SCREEN_AUTO_START, liveScreenShareAutoStart)
            .putInt(KEY_MAX_STEPS, cleanMaxSteps)
            .putBoolean(KEY_SEND_SCREENSHOTS, sendScreenshots)
            .putInt(KEY_CONFIRMATION_TIMEOUT_S, cleanTimeout)
            .putBoolean(KEY_VOICE_OUTPUT_ENABLED, voiceOutputEnabled)
            .putFloat(KEY_SPEECH_SPEED, cleanSpeed)
            .putString(KEY_RECOGNITION_LANGUAGE, cleanLang)
            .putBoolean(KEY_SPOKEN_TASK_UPDATES, spokenTaskUpdates)
            .putBoolean(KEY_CONVERSATION_MEMORY_ENABLED, conversationMemoryEnabled)
            .putBoolean(KEY_AUTO_BLINDS_ENABLED, autoBlindsEnabled)
            .putInt(KEY_AUTO_BLINDS_TIMEOUT_S, cleanBlindsTimeout)
            .putBoolean(KEY_LOCK_COMPANION_ENABLED, lockScreenCompanionEnabled)
            .putBoolean(KEY_LOCK_ACTIVITY_FALLBACK, lockScreenActivityFallbackEnabled)
            .putBoolean(KEY_PET_SFX_ENABLED, petSfxEnabled)
            .putFloat(KEY_PET_SFX_VOLUME, cleanSfxVol)
            .putBoolean(KEY_LOCK_SOUND_ENABLED, lockScreenSoundEnabled)
            .putBoolean(KEY_LOCK_BEDTIME_SOUND_ALLOWED, lockScreenBedtimeSoundAllowed)
            .apply()

        refresh()
    }

    fun loadOverlayPosition(): OverlayPosition? {
        if (!prefs.contains(KEY_OVERLAY_X) || !prefs.contains(KEY_OVERLAY_Y)) return null
        return OverlayPosition(
            x = prefs.getInt(KEY_OVERLAY_X, 0),
            y = prefs.getInt(KEY_OVERLAY_Y, 240),
            isSnappedRight = prefs.getBoolean(KEY_OVERLAY_RIGHT, true)
        )
    }

    fun saveOverlayPosition(position: OverlayPosition) {
        prefs.edit()
            .putInt(KEY_OVERLAY_X, position.x)
            .putInt(KEY_OVERLAY_Y, position.y)
            .putBoolean(KEY_OVERLAY_RIGHT, position.isSnappedRight)
            .apply()
    }

    private fun refresh() {
        _settings.value = readFromDisk()
    }

    private fun readFromDisk(): AgentSettings {
        val model = prefs.getString(KEY_MODEL_NAME, null)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: AgentSettings.DEFAULT_MODEL_NAME
        val liveModel = prefs.getString(KEY_LIVE_MODEL_NAME, null)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: AgentSettings.DEFAULT_LIVE_MODEL_NAME
        val liveVoice = prefs.getString(KEY_LIVE_VOICE_NAME, AgentSettings.DEFAULT_LIVE_VOICE_NAME)
            ?.takeIf { it in AgentSettings.SUPPORTED_LIVE_VOICES }
            ?: AgentSettings.DEFAULT_LIVE_VOICE_NAME
        val liveReconnect = prefs.getBoolean(KEY_LIVE_AUTO_RECONNECT, true)
        val liveScreenAutoStart = prefs.getBoolean(KEY_LIVE_SCREEN_AUTO_START, false)
        val steps = prefs.getInt(KEY_MAX_STEPS, AgentSettings.DEFAULT_MAX_STEPS)
            .coerceIn(AgentSettings.MIN_STEPS, AgentSettings.MAX_STEPS_CAP)
        val screenshots = prefs.getBoolean(KEY_SEND_SCREENSHOTS, false)
        val timeoutSeconds = prefs.getInt(
            KEY_CONFIRMATION_TIMEOUT_S,
            AgentSettings.DEFAULT_CONFIRMATION_TIMEOUT_SECONDS
        ).coerceIn(
            AgentSettings.MIN_CONFIRMATION_TIMEOUT_SECONDS,
            AgentSettings.MAX_CONFIRMATION_TIMEOUT_SECONDS
        )
        val voiceOut = prefs.getBoolean(KEY_VOICE_OUTPUT_ENABLED, true)
        val speed = prefs.getFloat(KEY_SPEECH_SPEED, AgentSettings.DEFAULT_SPEECH_SPEED)
            .coerceIn(AgentSettings.MIN_SPEECH_SPEED, AgentSettings.MAX_SPEECH_SPEED)
        val lang = prefs.getString(KEY_RECOGNITION_LANGUAGE, AgentSettings.DEFAULT_RECOGNITION_LANGUAGE)
            ?.takeIf { it in AgentSettings.SUPPORTED_LANGUAGES }
            ?: AgentSettings.DEFAULT_RECOGNITION_LANGUAGE
        val spokenUpdates = prefs.getBoolean(KEY_SPOKEN_TASK_UPDATES, false)
        val memoryEnabled = prefs.getBoolean(KEY_CONVERSATION_MEMORY_ENABLED, true)
        val autoBlinds = prefs.getBoolean(KEY_AUTO_BLINDS_ENABLED, true)
        val blindsTimeout = prefs.getInt(
            KEY_AUTO_BLINDS_TIMEOUT_S,
            AgentSettings.DEFAULT_AUTO_BLINDS_TIMEOUT_SECONDS
        ).coerceIn(
            AgentSettings.MIN_AUTO_BLINDS_TIMEOUT_SECONDS,
            AgentSettings.MAX_AUTO_BLINDS_TIMEOUT_SECONDS
        )
        val lockCompEnabled = prefs.getBoolean(KEY_LOCK_COMPANION_ENABLED, true)
        val lockActFallback = prefs.getBoolean(KEY_LOCK_ACTIVITY_FALLBACK, false)
        val sfxEnabled = prefs.getBoolean(KEY_PET_SFX_ENABLED, true)
        val sfxVolume = prefs.getFloat(KEY_PET_SFX_VOLUME, AgentSettings.DEFAULT_SFX_VOLUME)
            .coerceIn(0f, 1f)
        val lockSoundEnabled = prefs.getBoolean(KEY_LOCK_SOUND_ENABLED, true)
        val lockBedtimeAllowed = prefs.getBoolean(KEY_LOCK_BEDTIME_SOUND_ALLOWED, false)
        val hasKey = secureKeyStore.hasApiKey()
        val hasPin = secureKeyStore.hasApprovalPin()

        return AgentSettings(
            modelName = model,
            liveModelName = liveModel,
            liveVoiceName = liveVoice,
            liveAutoReconnect = liveReconnect,
            liveScreenShareAutoStart = liveScreenAutoStart,
            maxSteps = steps,
            sendScreenshots = screenshots,
            confirmationTimeoutSeconds = timeoutSeconds,
            voiceOutputEnabled = voiceOut,
            speechSpeed = speed,
            recognitionLanguage = lang,
            spokenTaskUpdates = spokenUpdates,
            conversationMemoryEnabled = memoryEnabled,
            autoBlindsEnabled = autoBlinds,
            autoBlindsTimeoutSeconds = blindsTimeout,
            lockScreenCompanionEnabled = lockCompEnabled,
            lockScreenActivityFallbackEnabled = lockActFallback,
            petSfxEnabled = sfxEnabled,
            petSfxVolume = sfxVolume,
            lockScreenSoundEnabled = lockSoundEnabled,
            lockScreenBedtimeSoundAllowed = lockBedtimeAllowed,
            hasApiKey = hasKey,
            hasApprovalPin = hasPin
        )
    }

    private companion object {
        const val PREFS_NAME = "pet_agent_settings"
        const val KEY_MODEL_NAME = "model_name"
        const val KEY_LIVE_MODEL_NAME = "live_model_name"
        const val KEY_LIVE_VOICE_NAME = "live_voice_name"
        const val KEY_LIVE_AUTO_RECONNECT = "live_auto_reconnect"
        const val KEY_LIVE_SCREEN_AUTO_START = "live_screen_auto_start"
        const val KEY_MAX_STEPS = "max_steps"
        const val KEY_SEND_SCREENSHOTS = "send_screenshots"
        const val KEY_CONFIRMATION_TIMEOUT_S = "confirmation_timeout_seconds"
        const val KEY_VOICE_OUTPUT_ENABLED = "voice_output_enabled"
        const val KEY_SPEECH_SPEED = "speech_speed"
        const val KEY_RECOGNITION_LANGUAGE = "recognition_language"
        const val KEY_SPOKEN_TASK_UPDATES = "spoken_task_updates"
        const val KEY_CONVERSATION_MEMORY_ENABLED = "conversation_memory_enabled"
        const val KEY_AUTO_BLINDS_ENABLED = "auto_blinds_enabled"
        const val KEY_AUTO_BLINDS_TIMEOUT_S = "auto_blinds_timeout_seconds"
        const val KEY_LOCK_COMPANION_ENABLED = "lock_companion_enabled"
        const val KEY_LOCK_ACTIVITY_FALLBACK = "lock_activity_fallback"
        const val KEY_PET_SFX_ENABLED = "pet_sfx_enabled"
        const val KEY_PET_SFX_VOLUME = "pet_sfx_volume"
        const val KEY_LOCK_SOUND_ENABLED = "lock_sound_enabled"
        const val KEY_LOCK_BEDTIME_SOUND_ALLOWED = "lock_bedtime_sound_allowed"
        const val KEY_OVERLAY_X = "overlay_x"
        const val KEY_OVERLAY_Y = "overlay_y"
        const val KEY_OVERLAY_RIGHT = "overlay_snapped_right"
    }
}
