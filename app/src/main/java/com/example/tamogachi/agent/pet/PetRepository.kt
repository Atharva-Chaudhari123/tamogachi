package com.example.tamogachi.agent.pet

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Lightweight Tamagotchi pet stats stored locally.
 * Influences idle expression (tired when energy is low, bored when mood is low).
 */
data class PetStats(
    val mood: Int = DEFAULT_MOOD,
    val energy: Int = DEFAULT_ENERGY,
    val lastInteractionMs: Long = 0L,
    val lastRecoveryCheckMs: Long = 0L
) {
    val isTired: Boolean get() = energy < TIRED_ENERGY_THRESHOLD
    val isBored: Boolean get() = mood < BORED_MOOD_THRESHOLD

    companion object {
        const val MIN_STAT = 0
        const val MAX_STAT = 100
        const val DEFAULT_MOOD = 75
        const val DEFAULT_ENERGY = 100
        const val TIRED_ENERGY_THRESHOLD = 35
        const val BORED_MOOD_THRESHOLD = 40
    }
}

/**
 * Pure state-transition rules for [PetStats], kept free of Android dependencies
 * so pet progression can be unit-tested on the JVM.
 */
object PetStatsReducer {

    private const val INTERACTION_COOLDOWN_MS = 10_000L
    private const val MS_PER_MINUTE = 60_000L
    private const val MS_PER_HOUR = 3_600_000L
    private const val NEGLECT_GRACE_MS = 2 * MS_PER_HOUR
    private const val MIN_NEGLECT_MOOD = 20

    fun onTaskSucceeded(current: PetStats, nowMs: Long): PetStats =
        current.copy(
            mood = (current.mood + 12).coerceIn(PetStats.MIN_STAT, PetStats.MAX_STAT),
            energy = (current.energy - 10).coerceIn(PetStats.MIN_STAT, PetStats.MAX_STAT),
            lastInteractionMs = nowMs,
            lastRecoveryCheckMs = nowMs
        )

    fun onTaskFailed(current: PetStats, nowMs: Long): PetStats =
        current.copy(
            mood = (current.mood - 10).coerceIn(PetStats.MIN_STAT, PetStats.MAX_STAT),
            energy = (current.energy - 8).coerceIn(PetStats.MIN_STAT, PetStats.MAX_STAT),
            lastInteractionMs = nowMs,
            lastRecoveryCheckMs = nowMs
        )

    fun onTaskStopped(current: PetStats, nowMs: Long): PetStats =
        current.copy(
            energy = (current.energy - 4).coerceIn(PetStats.MIN_STAT, PetStats.MAX_STAT),
            lastInteractionMs = nowMs,
            lastRecoveryCheckMs = nowMs
        )

    fun onUserInteraction(current: PetStats, nowMs: Long): PetStats {
        val canBoost = nowMs - current.lastInteractionMs >= INTERACTION_COOLDOWN_MS
        val nextMood = if (canBoost) {
            (current.mood + 3).coerceIn(PetStats.MIN_STAT, PetStats.MAX_STAT)
        } else {
            current.mood
        }
        return current.copy(
            mood = nextMood,
            lastInteractionMs = nowMs,
            lastRecoveryCheckMs = nowMs
        )
    }

    /**
     * Recovers energy (+2 per idle minute) and gently reduces mood if neglected
     * for more than 2 hours (-1 per hour after grace, down to [MIN_NEGLECT_MOOD]).
     */
    fun applyPassiveTick(current: PetStats, isAgentRunning: Boolean, nowMs: Long): PetStats {
        if (isAgentRunning) return current
        val baseline = if (current.lastRecoveryCheckMs > 0L) current.lastRecoveryCheckMs else nowMs
        val elapsedMs = (nowMs - baseline).coerceAtLeast(0L)
        val elapsedMinutes = (elapsedMs / MS_PER_MINUTE).toInt()
        if (elapsedMinutes <= 0) return current

        val energyGain = elapsedMinutes * 2
        val newEnergy = (current.energy + energyGain).coerceIn(PetStats.MIN_STAT, PetStats.MAX_STAT)

        val interactionAgeMs = if (current.lastInteractionMs > 0L) {
            (nowMs - current.lastInteractionMs).coerceAtLeast(0L)
        } else {
            0L
        }
        val neglectPenalty = if (interactionAgeMs > NEGLECT_GRACE_MS) {
            val prevAgeMs = (baseline - current.lastInteractionMs).coerceAtLeast(0L)
            val prevHours = ((prevAgeMs - NEGLECT_GRACE_MS).coerceAtLeast(0L) / MS_PER_HOUR).toInt()
            val nowHours = ((interactionAgeMs - NEGLECT_GRACE_MS).coerceAtLeast(0L) / MS_PER_HOUR).toInt()
            (nowHours - prevHours).coerceAtLeast(0)
        } else {
            0
        }

        val newMood = if (neglectPenalty > 0 && current.mood > MIN_NEGLECT_MOOD) {
            (current.mood - neglectPenalty).coerceAtLeast(MIN_NEGLECT_MOOD)
        } else {
            current.mood
        }

        return current.copy(
            mood = newMood,
            energy = newEnergy,
            lastRecoveryCheckMs = nowMs
        )
    }
}

class PetRepository(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _stats = MutableStateFlow(loadInitial())
    val stats: StateFlow<PetStats> = _stats.asStateFlow()

    fun recordTaskSucceeded(nowMs: Long = System.currentTimeMillis()) =
        update { PetStatsReducer.onTaskSucceeded(it, nowMs) }

    fun recordTaskFailed(nowMs: Long = System.currentTimeMillis()) =
        update { PetStatsReducer.onTaskFailed(it, nowMs) }

    fun recordTaskStopped(nowMs: Long = System.currentTimeMillis()) =
        update { PetStatsReducer.onTaskStopped(it, nowMs) }

    fun recordUserInteraction(nowMs: Long = System.currentTimeMillis()) =
        update { PetStatsReducer.onUserInteraction(it, nowMs) }

    fun applyPassiveTick(isAgentRunning: Boolean, nowMs: Long = System.currentTimeMillis()) =
        update { PetStatsReducer.applyPassiveTick(it, isAgentRunning, nowMs) }

    private fun update(transform: (PetStats) -> PetStats) {
        val next = transform(_stats.value)
        if (next != _stats.value) {
            _stats.value = next
            save(next)
        }
    }

    private fun loadInitial(): PetStats {
        val now = System.currentTimeMillis()
        val stored = PetStats(
            mood = prefs.getInt(KEY_MOOD, PetStats.DEFAULT_MOOD),
            energy = prefs.getInt(KEY_ENERGY, PetStats.DEFAULT_ENERGY),
            lastInteractionMs = prefs.getLong(KEY_LAST_INTERACTION_MS, now),
            lastRecoveryCheckMs = prefs.getLong(KEY_LAST_RECOVERY_MS, now)
        )
        val caughtUp = PetStatsReducer.applyPassiveTick(stored, isAgentRunning = false, nowMs = now)
        save(caughtUp)
        return caughtUp
    }

    private fun save(stats: PetStats) {
        prefs.edit()
            .putInt(KEY_MOOD, stats.mood)
            .putInt(KEY_ENERGY, stats.energy)
            .putLong(KEY_LAST_INTERACTION_MS, stats.lastInteractionMs)
            .putLong(KEY_LAST_RECOVERY_MS, stats.lastRecoveryCheckMs)
            .apply()
    }

    private companion object {
        const val PREFS_NAME = "pet_agent_pet_stats"
        const val KEY_MOOD = "mood"
        const val KEY_ENERGY = "energy"
        const val KEY_LAST_INTERACTION_MS = "last_interaction_ms"
        const val KEY_LAST_RECOVERY_MS = "last_recovery_ms"
    }
}
