package com.example.tamogachi.agent.model

/**
 * Result returned by every action in [com.example.tamogachi.agent.action.ActionPerformer].
 */
data class ActionResult(
    val success: Boolean,
    val actionName: String,
    val message: String,
    val timestampMs: Long = System.currentTimeMillis()
)

/**
 * Entry shown in the in-app verification log panel.
 */
data class AgentLogEntry(
    val id: Long,
    val timestampMs: Long,
    val category: String,
    val success: Boolean,
    val message: String
)
