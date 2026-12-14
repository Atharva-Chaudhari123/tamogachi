package com.example.tamogachi.agent.perception

import com.example.tamogachi.agent.model.ScreenSnapshot

/**
 * Abstraction for reading what is currently displayed on the device screen.
 *
 * Future components (LLM loop, proactive observer, etc.) depend only on this
 * interface rather than Android's AccessibilityService directly.
 */
interface ScreenPerceiver {
    /**
     * Captures the current active screen into structured detailed and compact
     * representations, handling edge cases without throwing.
     */
    fun captureScreen(): ScreenSnapshot

    /**
     * Returns the most recently captured snapshot, if any.
     */
    fun latestSnapshot(): ScreenSnapshot?
}
