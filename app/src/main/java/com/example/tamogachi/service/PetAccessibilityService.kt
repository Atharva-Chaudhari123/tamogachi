package com.example.tamogachi.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import com.example.tamogachi.agent.AgentRuntime

/**
 * Android AccessibilityService entry point for PetAgent.
 *
 * Lifecycle:
 * - [onServiceConnected] fires once the user turns on "PetAgent Accessibility"
 *   in Android Settings -> Accessibility and the system binds to this service.
 * - [onAccessibilityEvent] fires for window/content events matching
 *   `res/xml/pet_accessibility_service_config.xml`. Today perception is triggered
 *   on-demand via [AgentRuntime.captureScreen], so we keep event handling cheap.
 * - [onUnbind] / [onDestroy] notify [AgentRuntime] so the UI and future agent
 *   loop immediately reflect disconnection.
 */
class PetAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        AgentRuntime.onServiceConnected(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Intentionally lightweight for Stage 1 (on-demand perception).
        // Future stages can react to notifications, window transitions, or
        // proactive triggers here.
    }

    override fun onInterrupt() {
        // Called when the system interrupts feedback (no-op since we are not
        // producing audio/TTS feedback in this foundation stage).
    }

    override fun onUnbind(intent: Intent?): Boolean {
        AgentRuntime.onServiceDisconnected()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        AgentRuntime.onServiceDisconnected()
        super.onDestroy()
    }
}
