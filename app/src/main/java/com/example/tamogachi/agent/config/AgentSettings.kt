package com.example.tamogachi.agent.config

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * User-configurable settings for the Phase 2 LLM agent loop.
 */
data class AgentSettings(
    val modelName: String = DEFAULT_MODEL_NAME,
    val maxSteps: Int = DEFAULT_MAX_STEPS,
    val sendScreenshots: Boolean = false,
    val hasApiKey: Boolean = false
) {
    companion object {
        const val DEFAULT_MODEL_NAME = "gemini-3.8-flash"
        const val DEFAULT_MAX_STEPS = 20
        const val MIN_STEPS = 1
        const val MAX_STEPS_CAP = 50
    }
}

/**
 * Persists non-secret agent settings in private SharedPreferences and delegates
 * the API key to [SecureKeyStore].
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
        sendScreenshots: Boolean
    ) {
        val cleanModel = modelName.trim().ifEmpty { AgentSettings.DEFAULT_MODEL_NAME }
        val cleanMaxSteps = maxSteps.coerceIn(AgentSettings.MIN_STEPS, AgentSettings.MAX_STEPS_CAP)

        prefs.edit()
            .putString(KEY_MODEL_NAME, cleanModel)
            .putInt(KEY_MAX_STEPS, cleanMaxSteps)
            .putBoolean(KEY_SEND_SCREENSHOTS, sendScreenshots)
            .apply()

        refresh()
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
        val hasKey = secureKeyStore.hasApiKey()

        return AgentSettings(
            modelName = model,
            maxSteps = steps,
            sendScreenshots = screenshots,
            hasApiKey = hasKey
        )
    }

    private companion object {
        const val PREFS_NAME = "pet_agent_settings"
        const val KEY_MODEL_NAME = "model_name"
        const val KEY_MAX_STEPS = "max_steps"
        const val KEY_SEND_SCREENSHOTS = "send_screenshots"
    }
}
