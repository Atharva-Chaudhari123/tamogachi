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
    val maxSteps: Int = DEFAULT_MAX_STEPS,
    val sendScreenshots: Boolean = false,
    val confirmationTimeoutSeconds: Int = DEFAULT_CONFIRMATION_TIMEOUT_SECONDS,
    val hasApiKey: Boolean = false
) {
    companion object {
        const val DEFAULT_MODEL_NAME = "gemini-3.8-flash"
        const val DEFAULT_MAX_STEPS = 20
        const val MIN_STEPS = 1
        const val MAX_STEPS_CAP = 50
        const val DEFAULT_CONFIRMATION_TIMEOUT_SECONDS = 60
        const val MIN_CONFIRMATION_TIMEOUT_SECONDS = 10
        const val MAX_CONFIRMATION_TIMEOUT_SECONDS = 300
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

    fun updateSettings(
        modelName: String,
        maxSteps: Int,
        sendScreenshots: Boolean,
        confirmationTimeoutSeconds: Int = currentSettings().confirmationTimeoutSeconds
    ) {
        val cleanModel = modelName.trim().ifEmpty { AgentSettings.DEFAULT_MODEL_NAME }
        val cleanMaxSteps = maxSteps.coerceIn(AgentSettings.MIN_STEPS, AgentSettings.MAX_STEPS_CAP)
        val cleanTimeout = confirmationTimeoutSeconds.coerceIn(
            AgentSettings.MIN_CONFIRMATION_TIMEOUT_SECONDS,
            AgentSettings.MAX_CONFIRMATION_TIMEOUT_SECONDS
        )

        prefs.edit()
            .putString(KEY_MODEL_NAME, cleanModel)
            .putInt(KEY_MAX_STEPS, cleanMaxSteps)
            .putBoolean(KEY_SEND_SCREENSHOTS, sendScreenshots)
            .putInt(KEY_CONFIRMATION_TIMEOUT_S, cleanTimeout)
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
        val hasKey = secureKeyStore.hasApiKey()

        return AgentSettings(
            modelName = model,
            maxSteps = steps,
            sendScreenshots = screenshots,
            confirmationTimeoutSeconds = timeoutSeconds,
            hasApiKey = hasKey
        )
    }

    private companion object {
        const val PREFS_NAME = "pet_agent_settings"
        const val KEY_MODEL_NAME = "model_name"
        const val KEY_MAX_STEPS = "max_steps"
        const val KEY_SEND_SCREENSHOTS = "send_screenshots"
        const val KEY_CONFIRMATION_TIMEOUT_S = "confirmation_timeout_seconds"
        const val KEY_OVERLAY_X = "overlay_x"
        const val KEY_OVERLAY_Y = "overlay_y"
        const val KEY_OVERLAY_RIGHT = "overlay_snapped_right"
    }
}
