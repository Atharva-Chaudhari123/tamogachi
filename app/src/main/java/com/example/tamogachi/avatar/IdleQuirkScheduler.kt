package com.example.tamogachi.avatar

import com.example.tamogachi.agent.pet.PetStats
import kotlin.random.Random

/**
 * Pure-Kotlin weighted scheduler for Weeptchi's autonomous idle quirks.
 *
 * Rests in calm breathing for 4–10s intervals between quirks, and weights Common (~55%),
 * Playful (~35%), and Rare Easter Egg (~10%) skits dynamically based on [PetStats].
 */
object IdleQuirkScheduler {

    const val MIN_REST_INTERVAL_MS = 4_000L
    const val MAX_REST_INTERVAL_MS = 10_000L

    fun nextRestIntervalMs(
        stats: PetStats,
        random: Random = Random.Default
    ): Long {
        val base = random.nextLong(MIN_REST_INTERVAL_MS, MAX_REST_INTERVAL_MS + 1L)
        return when {
            stats.isTired -> (base * 1.15f).toLong().coerceAtMost(MAX_REST_INTERVAL_MS)
            stats.mood >= 80 -> (base * 0.85f).toLong().coerceAtLeast(MIN_REST_INTERVAL_MS)
            else -> base
        }
    }

    /**
     * Computes normalized selection weights per [IdleQuirk] for a given [PetStats] state.
     * Exposed separately so tests can verify mood/energy bias deterministically.
     */
    fun computeWeights(stats: PetStats): Map<IdleQuirk, Int> {
        val weights = LinkedHashMap<IdleQuirk, Int>(IdleQuirk.entries.size)
        for (quirk in IdleQuirk.entries) {
            var w = quirk.baseWeight
            when {
                stats.isTired -> {
                    when (quirk) {
                        IdleQuirk.YAWN_BUBBLE -> w += 18
                        IdleQuirk.SHY_BLINK_SQUEEZE, IdleQuirk.PEEK_BELOW -> w += 4
                        IdleQuirk.STAR_CHASE, IdleQuirk.MINI_SINGER, IdleQuirk.BRAVE_MARCH -> w = (w - 5).coerceAtLeast(2)
                        else -> Unit
                    }
                }
                stats.isBored -> {
                    when (quirk) {
                        IdleQuirk.YAWN_BUBBLE, IdleQuirk.PEEK_BELOW, IdleQuirk.CURIOUS_PEEK -> w += 6
                        IdleQuirk.MINI_SINGER, IdleQuirk.STAR_CHASE -> w = (w - 3).coerceAtLeast(3)
                        else -> Unit
                    }
                }
                stats.mood >= 75 -> {
                    when (quirk.tier) {
                        IdleQuirkTier.PLAYFUL -> w += 5
                        IdleQuirkTier.RARE -> w += 1
                        IdleQuirkTier.COMMON -> if (quirk == IdleQuirk.YAWN_BUBBLE) w = (w - 4).coerceAtLeast(3)
                    }
                }
            }
            weights[quirk] = w.coerceAtLeast(1)
        }
        return weights
    }

    fun pickQuirk(
        stats: PetStats,
        lastQuirk: IdleQuirk? = null,
        random: Random = Random.Default
    ): IdleQuirk {
        val weights = computeWeights(stats)
        val filtered = weights.filterKeys { it != lastQuirk }.ifEmpty { weights }
        val total = filtered.values.sum().coerceAtLeast(1)
        var target = random.nextInt(total)
        for ((quirk, weight) in filtered) {
            if (target < weight) return quirk
            target -= weight
        }
        return filtered.keys.first()
    }
}
