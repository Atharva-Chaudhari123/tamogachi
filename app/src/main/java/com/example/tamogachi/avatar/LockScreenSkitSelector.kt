package com.example.tamogachi.avatar

/**
 * Pure-Kotlin state snapshot & deterministic skit selector for Lock Screen Companion Mode.
 */
data class LockScreenContext(
    val isScreenOn: Boolean = false,
    val isOnLockScreen: Boolean = false,
    val isCharging: Boolean = false,
    val justPluggedIn: Boolean = false,
    val batteryPct: Int = 100,
    val hourOfDay24: Int = 12,
    val msSinceWake: Long = 0L,
    val msUntouched: Long = 0L,
    val shakeDetected: Boolean = false,
    val notificationArrived: Boolean = false,
    val justUnlocked: Boolean = false
)

object LockScreenSkitSelector {

    const val BEDTIME_START_HOUR = 22
    const val BEDTIME_END_HOUR = 7
    const val LOW_BATTERY_THRESHOLD_PCT = 20
    const val WAKE_PEEK_WINDOW_MS = 2_200L
    const val PIEN_PLEA_IDLE_THRESHOLD_MS = 6_000L

    fun isBedtimeHour(hourOfDay24: Int): Boolean {
        val h = hourOfDay24.coerceIn(0, 23)
        return h >= BEDTIME_START_HOUR || h < BEDTIME_END_HOUR
    }

    /**
     * Selects the active [LockScreenSkit], or returns `null` when screen is off or unlocked
     * (after unlock celebration finishes) so timers and sensors can suspend cleanly.
     */
    fun selectSkit(context: LockScreenContext): LockScreenSkit? {
        if (context.justUnlocked) {
            return LockScreenSkit.UNLOCK_CELEBRATION
        }
        if (!context.isScreenOn || !context.isOnLockScreen) {
            return null
        }
        if (context.shakeDetected) {
            return LockScreenSkit.SHAKE_STARTLE
        }
        if (context.justPluggedIn) {
            return LockScreenSkit.CHARGING_POWER_UP
        }
        if (context.msSinceWake in 0L until WAKE_PEEK_WINDOW_MS) {
            return LockScreenSkit.EDGE_PEEK_WAKE
        }
        if (context.notificationArrived) {
            return LockScreenSkit.NOTIFICATION_CURIOSITY
        }
        if (!context.isCharging && context.batteryPct in 0 until LOW_BATTERY_THRESHOLD_PCT) {
            return LockScreenSkit.LOW_BATTERY_DROOP
        }
        if (isBedtimeHour(context.hourOfDay24)) {
            return LockScreenSkit.BEDTIME_MODE
        }
        if (context.msUntouched >= PIEN_PLEA_IDLE_THRESHOLD_MS) {
            val cycleSec = ((context.msUntouched / 1000L) % 14L)
            return if (cycleSec < 7L) {
                LockScreenSkit.DRAMATIC_PIEN_PLEA
            } else {
                LockScreenSkit.CLOCK_PERCH
            }
        }
        return LockScreenSkit.CLOCK_PERCH
    }
}
