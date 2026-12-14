package com.example.tamogachi.agent.logging

import android.content.Context
import com.example.tamogachi.agent.loop.AgentLoopPhase
import com.example.tamogachi.agent.loop.AgentStepRecord
import com.example.tamogachi.agent.util.PetLogger
import com.example.tamogachi.agent.util.SimpleJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

data class TaskRunRecord(
    val runId: String,
    val goal: String,
    val modelName: String,
    val startedAtMs: Long,
    val endedAtMs: Long,
    val finalPhase: AgentLoopPhase,
    val summaryMessage: String,
    val steps: List<SavedStepRecord>,
    val fileName: String
)

data class SavedStepRecord(
    val stepNumber: Int,
    val packageName: String?,
    val screenSummary: String,
    val action: String,
    val targetSummary: String,
    val reasoning: String,
    val message: String,
    val emotion: String,
    val confirmationStatus: String?,
    val actionSuccess: Boolean?,
    val actionResultMessage: String?
)

/**
 * Persists every autonomous task run to `filesDir/petagent_runs/` as JSON
 * for post-run review and debugging. Never logs password values.
 */
class TaskRunLogger internal constructor(
    private val runsDir: File
) {

    constructor(context: Context) : this(
        File(context.applicationContext.filesDir, RUNS_DIR_NAME)
    )

    init {
        if (!runsDir.exists()) runsDir.mkdirs()
    }

    private val _recentRuns = MutableStateFlow(loadRecentRunsFromDisk())
    val recentRuns: StateFlow<List<TaskRunRecord>> = _recentRuns.asStateFlow()

    fun saveRun(
        runId: String,
        goal: String,
        modelName: String,
        startedAtMs: Long,
        endedAtMs: Long,
        finalPhase: AgentLoopPhase,
        summaryMessage: String,
        steps: List<AgentStepRecord>
    ) {
        try {
            val savedSteps = steps.map { step ->
                val isPasswordAction = step.confirmationReason?.contains("password", ignoreCase = true) == true
                val safeTarget = if (isPasswordAction && step.decision?.action == "type_text") {
                    "[REDACTED]"
                } else {
                    step.decision?.targetSummary().orEmpty()
                }
                SavedStepRecord(
                    stepNumber = step.stepNumber,
                    packageName = step.packageName,
                    screenSummary = step.screenSummary,
                    action = step.decision?.action ?: "error",
                    targetSummary = safeTarget,
                    reasoning = step.decision?.reasoning.orEmpty(),
                    message = step.decision?.message.orEmpty(),
                    emotion = step.emotion.wireValue,
                    confirmationStatus = step.confirmationStatus,
                    actionSuccess = step.actionSuccess,
                    actionResultMessage = step.actionResultMessage
                )
            }

            val rootMap = linkedMapOf<String, Any?>(
                "runId" to runId,
                "goal" to goal,
                "modelName" to modelName,
                "startedAtMs" to startedAtMs,
                "endedAtMs" to endedAtMs,
                "finalPhase" to finalPhase.name,
                "summaryMessage" to summaryMessage,
                "steps" to savedSteps.map { s ->
                    linkedMapOf<String, Any?>(
                        "stepNumber" to s.stepNumber,
                        "packageName" to (s.packageName ?: ""),
                        "screenSummary" to s.screenSummary,
                        "action" to s.action,
                        "targetSummary" to s.targetSummary,
                        "reasoning" to s.reasoning,
                        "message" to s.message,
                        "emotion" to s.emotion,
                        "confirmationStatus" to (s.confirmationStatus ?: ""),
                        "actionSuccess" to s.actionSuccess,
                        "actionResultMessage" to (s.actionResultMessage ?: "")
                    )
                }
            )

            val fileName = "run_${startedAtMs}_$runId.json"
            File(runsDir, fileName).writeText(SimpleJson.stringify(rootMap, indentSpaces = 2), Charsets.UTF_8)
            trimOldRuns()
            _recentRuns.value = loadRecentRunsFromDisk()
            PetLogger.d("Saved task run log: $fileName (${savedSteps.size} steps)")
        } catch (e: Exception) {
            PetLogger.e("Failed to save task run log", e)
        }
    }

    fun clearRuns() {
        runsDir.listFiles()?.forEach { it.delete() }
        _recentRuns.value = emptyList()
    }

    private fun trimOldRuns() {
        val files = runsDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
            ?.sortedByDescending { it.lastModified() }
            ?: return
        files.drop(MAX_SAVED_RUNS).forEach { it.delete() }
    }

    private fun loadRecentRunsFromDisk(): List<TaskRunRecord> {
        val files = runsDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
            ?.sortedByDescending { it.lastModified() }
            ?.take(MAX_SAVED_RUNS)
            ?: return emptyList()

        return files.mapNotNull { file ->
            runCatching {
                val obj = SimpleJson.parseObject(file.readText(Charsets.UTF_8))
                @Suppress("UNCHECKED_CAST")
                val stepsList = obj["steps"] as? List<Map<String, Any?>> ?: emptyList()
                val steps = stepsList.map { s ->
                    SavedStepRecord(
                        stepNumber = (s["stepNumber"] as? Number)?.toInt() ?: 0,
                        packageName = (s["packageName"] as? String)?.takeIf { it.isNotBlank() },
                        screenSummary = (s["screenSummary"] as? String).orEmpty(),
                        action = (s["action"] as? String).orEmpty(),
                        targetSummary = (s["targetSummary"] as? String).orEmpty(),
                        reasoning = (s["reasoning"] as? String).orEmpty(),
                        message = (s["message"] as? String).orEmpty(),
                        emotion = (s["emotion"] as? String).orEmpty(),
                        confirmationStatus = (s["confirmationStatus"] as? String)?.takeIf { it.isNotBlank() },
                        actionSuccess = s["actionSuccess"] as? Boolean,
                        actionResultMessage = (s["actionResultMessage"] as? String)?.takeIf { it.isNotBlank() }
                    )
                }
                TaskRunRecord(
                    runId = (obj["runId"] as? String).orEmpty(),
                    goal = (obj["goal"] as? String).orEmpty(),
                    modelName = (obj["modelName"] as? String).orEmpty(),
                    startedAtMs = (obj["startedAtMs"] as? Number)?.toLong() ?: 0L,
                    endedAtMs = (obj["endedAtMs"] as? Number)?.toLong() ?: 0L,
                    finalPhase = runCatching {
                        AgentLoopPhase.valueOf((obj["finalPhase"] as? String).orEmpty())
                    }.getOrDefault(AgentLoopPhase.FAILED),
                    summaryMessage = (obj["summaryMessage"] as? String).orEmpty(),
                    steps = steps,
                    fileName = file.name
                )
            }.getOrNull()
        }
    }

    private companion object {
        const val RUNS_DIR_NAME = "petagent_runs"
        const val MAX_SAVED_RUNS = 25
    }
}
