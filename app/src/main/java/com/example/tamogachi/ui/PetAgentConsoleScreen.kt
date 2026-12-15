package com.example.tamogachi.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.net.toUri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.tamogachi.agent.AgentRuntime
import com.example.tamogachi.agent.llm.AgentEmotion
import com.example.tamogachi.agent.logging.TaskRunRecord
import com.example.tamogachi.agent.loop.AgentLoopPhase
import com.example.tamogachi.agent.loop.AgentLoopState
import com.example.tamogachi.agent.loop.AgentStepRecord
import com.example.tamogachi.agent.loop.PendingConfirmation
import com.example.tamogachi.agent.model.AgentLogEntry
import com.example.tamogachi.agent.model.ScreenSnapshot
import com.example.tamogachi.agent.pet.PetStats
import com.example.tamogachi.agent.voice.VoiceUiState
import com.example.tamogachi.avatar.AvatarExpression
import com.example.tamogachi.avatar.AvatarStateMapper
import com.example.tamogachi.avatar.TamagotchiCharacter
import com.example.tamogachi.avatar.rememberAvatarRenderParams
import com.example.tamogachi.ui.theme.TamogachiTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.time.Duration.Companion.seconds

private enum class ConsoleTab {
    AGENT_AND_RUNS,
    MANUAL_TOOLS
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PetAgentConsoleScreen(
    requestMicTrigger: Int = 0
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val isConnected by AgentRuntime.isServiceConnected.collectAsState()
    val snapshot by AgentRuntime.lastSnapshot.collectAsState()
    val logs by AgentRuntime.logs.collectAsState()
    val settings by AgentRuntime.settings.collectAsState()
    val loopState by AgentRuntime.loopState.collectAsState()
    val savedRuns by AgentRuntime.savedRuns.collectAsState()
    val isOverlayVisible by AgentRuntime.isOverlayVisible.collectAsState()
    val petStats by AgentRuntime.petStats.collectAsState()
    val previewOverride by AgentRuntime.previewOverride.collectAsState()
    val voiceState by AgentRuntime.voiceState.collectAsState()

    var showSettingsScreen by remember { mutableStateOf(false) }

    if (showSettingsScreen) {
        AgentSettingsScreen(onBack = { showSettingsScreen = false })
        return
    }

    var isEnabledInSettings by remember {
        mutableStateOf(AgentRuntime.isServiceEnabledInSystem(context))
    }
    var hasOverlayPermission by remember {
        mutableStateOf(AgentRuntime.canDrawOverlays(context))
    }

    // Refresh system settings state whenever user returns from Settings.
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                isEnabledInSettings = AgentRuntime.isServiceEnabledInSystem(context)
                hasOverlayPermission = AgentRuntime.canDrawOverlays(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    var hasMicPermission by remember {
        mutableStateOf(AgentRuntime.hasRecordAudioPermission(context))
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { /* Starting the foreground service continues either way */ }

    val micLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasMicPermission = granted
        AgentRuntime.onMicPermissionResult(context, granted)
    }

    LaunchedEffect(requestMicTrigger) {
        if (requestMicTrigger > 0) {
            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    var selectedTab by remember { mutableStateOf(ConsoleTab.AGENT_AND_RUNS) }
    var goalInput by remember { mutableStateOf("open Settings and turn on Wi-Fi") }

    // Countdown state for "Dump in 5s" and optional 5s action delay.
    var countdownSeconds by remember { mutableIntStateOf(0) }
    var countdownLabel by remember { mutableStateOf("") }
    var activeTimerJob by remember { mutableStateOf<Job?>(null) }
    var delayActionsFiveSeconds by remember { mutableStateOf(false) }

    // Manual action inputs
    var elementIndexInput by remember { mutableStateOf("0") }
    var tapXInput by remember { mutableStateOf("540") }
    var tapYInput by remember { mutableStateOf("1200") }
    var swipeStartXInput by remember { mutableStateOf("540") }
    var swipeStartYInput by remember { mutableStateOf("1500") }
    var swipeEndXInput by remember { mutableStateOf("540") }
    var swipeEndYInput by remember { mutableStateOf("600") }
    var textToTypeInput by remember { mutableStateOf("Hello from PetAgent") }
    var packageNameInput by remember { mutableStateOf("com.android.settings") }

    // Snapshot display mode: Compact vs Detailed
    var showCompactOutput by remember { mutableStateOf(true) }

    // Local sandbox inputs
    var sandboxText by remember { mutableStateOf("") }
    var sandboxPassword by remember { mutableStateOf("") }
    var sandboxClicks by remember { mutableIntStateOf(0) }

    fun launchWithOptionalDelay(
        label: String,
        forceFiveSeconds: Boolean = false,
        block: suspend () -> Unit
    ) {
        activeTimerJob?.cancel()
        val seconds = if (forceFiveSeconds || delayActionsFiveSeconds) 5 else 0
        activeTimerJob = scope.launch {
            if (seconds > 0) {
                countdownLabel = label
                for (rem in seconds downTo 1) {
                    countdownSeconds = rem
                    delay(1.seconds)
                }
                countdownSeconds = 0
                countdownLabel = ""
            }
            block()
        }
    }

    fun openAccessibilitySettings() {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            AgentRuntime.appendInfoLog(
                "SETTINGS",
                "Could not open Accessibility Settings directly: ${e.message}"
            )
        }
    }

    fun requestNotificationsIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    fun openOverlayPermissionSettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            "package:${context.packageName}".toUri()
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            val fallback = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(fallback) }
        }
    }

    fun startGoalTask() {
        requestNotificationsIfNeeded()
        AgentRuntime.startAutonomousTask(context, goalInput)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "PetAgent Console",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Phase 4: Voice, Face & Brain • ${settings.modelName}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    TextButton(onClick = { showSettingsScreen = true }) {
                        Text(if (settings.hasApiKey) "Settings" else "Set API Key")
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Big always-visible STOP control whenever a task is active
            if (loopState.isRunning) {
                Button(
                    onClick = { AgentRuntime.stopAutonomousTask(context) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text(
                        text = "STOP AGENT IMMEDIATELY",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            // Sensitive-action confirmation card
            loopState.pendingConfirmation?.let { pending ->
                ConfirmationGateCard(
                    pending = pending,
                    onApprove = { AgentRuntime.resolveConfirmation(approved = true) },
                    onDeny = { AgentRuntime.resolveConfirmation(approved = false) }
                )
            }

            ServiceStatusCard(
                isConnected = isConnected,
                isEnabledInSettings = isEnabledInSettings,
                hasApiKey = settings.hasApiKey,
                countdownSeconds = countdownSeconds,
                countdownLabel = countdownLabel,
                onOpenSettings = ::openAccessibilitySettings,
                onOpenAgentSettings = { showSettingsScreen = true },
                onCancelCountdown = {
                    activeTimerJob?.cancel()
                    countdownSeconds = 0
                    countdownLabel = ""
                }
            )

            FloatingFaceAndPetCard(
                hasOverlayPermission = hasOverlayPermission,
                isOverlayVisible = isOverlayVisible,
                loopState = loopState,
                voiceState = voiceState,
                petStats = petStats,
                previewOverride = previewOverride,
                onGrantOverlayPermission = ::openOverlayPermissionSettings,
                onShowPet = {
                    requestNotificationsIfNeeded()
                    AgentRuntime.showOverlay(context)
                },
                onHidePet = { AgentRuntime.hideOverlay(context) },
                onPetTap = {
                    AgentRuntime.stopSpeaking()
                    AgentRuntime.recordPetInteraction()
                },
                onSelectPreview = { expr -> AgentRuntime.setPreviewExpression(expr) }
            )

            VoiceCompanionCard(
                voiceState = voiceState,
                hasMicPermission = AgentRuntime.hasRecordAudioPermission(context) || hasMicPermission,
                recognitionLanguage = settings.recognitionLanguage,
                onRequestMic = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                onStartListening = { AgentRuntime.startVoiceListening(context) },
                onCancelListening = { AgentRuntime.cancelVoiceListening() },
                onStopSpeaking = { AgentRuntime.stopSpeaking() },
                onCancelPendingTask = { AgentRuntime.cancelPendingSpokenTask() },
                onSubmitText = { text -> AgentRuntime.submitSpokenOrChatText(context, text) }
            )

            // Phase 2 Autonomous Goal Runner
            AutonomousGoalCard(
                goal = goalInput,
                onGoalChange = { goalInput = it },
                loopState = loopState,
                onStart = ::startGoalTask,
                onStop = { AgentRuntime.stopAutonomousTask(context) }
            )

            // View switcher: Agent Live Steps & Runs vs Phase 1 Manual Tools
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = selectedTab == ConsoleTab.AGENT_AND_RUNS,
                    onClick = { selectedTab = ConsoleTab.AGENT_AND_RUNS },
                    label = { Text("Live Steps & Runs") }
                )
                FilterChip(
                    selected = selectedTab == ConsoleTab.MANUAL_TOOLS,
                    onClick = { selectedTab = ConsoleTab.MANUAL_TOOLS },
                    label = { Text("Manual Tools & Sandbox") }
                )
            }

            if (selectedTab == ConsoleTab.AGENT_AND_RUNS) {
                LiveStepsCard(steps = loopState.steps)
                SavedRunsCard(
                    runs = savedRuns,
                    onClear = { AgentRuntime.clearSavedRuns() }
                )
                LogPanelCard(
                    logs = logs,
                    onClear = { AgentRuntime.clearLogs() }
                )
            } else {
                PerceptionCard(
                    snapshot = snapshot,
                    showCompact = showCompactOutput,
                    onToggleMode = { showCompactOutput = it },
                    onDumpNow = {
                        launchWithOptionalDelay("Dump Screen", forceFiveSeconds = false) {
                            AgentRuntime.captureScreen()
                        }
                    },
                    onDumpInFiveSeconds = {
                        launchWithOptionalDelay("Dump Screen", forceFiveSeconds = true) {
                            AgentRuntime.captureScreen()
                        }
                    }
                )

                ManualActionTesterCard(
                    delayActionsFiveSeconds = delayActionsFiveSeconds,
                    onDelayChange = { delayActionsFiveSeconds = it },
                    elementIndexInput = elementIndexInput,
                    onElementIndexChange = { elementIndexInput = it },
                    tapXInput = tapXInput,
                    onTapXChange = { tapXInput = it },
                    tapYInput = tapYInput,
                    onTapYChange = { tapYInput = it },
                    swipeStartXInput = swipeStartXInput,
                    onSwipeStartXChange = { swipeStartXInput = it },
                    swipeStartYInput = swipeStartYInput,
                    onSwipeStartYChange = { swipeStartYInput = it },
                    swipeEndXInput = swipeEndXInput,
                    onSwipeEndXChange = { swipeEndXInput = it },
                    swipeEndYInput = swipeEndYInput,
                    onSwipeEndYChange = { swipeEndYInput = it },
                    textToTypeInput = textToTypeInput,
                    onTextToTypeChange = { textToTypeInput = it },
                    packageNameInput = packageNameInput,
                    onPackageNameChange = { packageNameInput = it },
                    onLaunchAction = { label, block ->
                        launchWithOptionalDelay(label) { block() }
                    }
                )

                LocalSandboxCard(
                    sandboxClicks = sandboxClicks,
                    onSandboxClick = { sandboxClicks++ },
                    sandboxText = sandboxText,
                    onSandboxTextChange = { sandboxText = it },
                    sandboxPassword = sandboxPassword,
                    onSandboxPasswordChange = { sandboxPassword = it }
                )

                LogPanelCard(
                    logs = logs,
                    onClear = { AgentRuntime.clearLogs() }
                )
            }
        }
    }
}

@Composable
private fun ConfirmationGateCard(
    pending: PendingConfirmation,
    onApprove: () -> Unit,
    onDeny: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Confirmation Required (Step ${pending.stepNumber})",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "App: ${pending.packageName ?: "unknown"}",
                style = MaterialTheme.typography.labelMedium
            )
            if (pending.screenContext.isNotBlank()) {
                Text(
                    text = "Screen: ${pending.screenContext}",
                    style = MaterialTheme.typography.bodySmall
                )
            }
            Text(
                text = "Action: ${pending.actionSummary}",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "Reason: ${pending.reason}",
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                text = "Agent says: ${pending.agentMessage}",
                style = MaterialTheme.typography.bodySmall
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onApprove,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Approve")
                }
                OutlinedButton(
                    onClick = onDeny,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Deny & Stop")
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AutonomousGoalCard(
    goal: String,
    onGoalChange: (String) -> Unit,
    loopState: AgentLoopState,
    onStart: () -> Unit,
    onStop: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Autonomous Goal",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                EmotionBadge(emotion = loopState.emotion, phase = loopState.phase)
            }

            OutlinedTextField(
                value = goal,
                onValueChange = onGoalChange,
                enabled = !loopState.isRunning,
                label = { Text("What should PetAgent do?") },
                placeholder = { Text("e.g. open Settings and turn on Wi-Fi") },
                minLines = 2,
                maxLines = 3,
                modifier = Modifier.fillMaxWidth()
            )

            if (!loopState.isRunning) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf(
                        "open Settings",
                        "open Settings and turn on Wi-Fi",
                        "open Chrome and search Android"
                    ).forEach { sample ->
                        OutlinedButton(onClick = { onGoalChange(sample) }) {
                            Text(sample, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onStart,
                    enabled = !loopState.isRunning && goal.isNotBlank(),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Start")
                }
                FilledTonalButton(
                    onClick = onStop,
                    enabled = loopState.isRunning,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Stop")
                }
            }

            val stepBadge = if (loopState.currentStep > 0) {
                "Step ${loopState.currentStep}/${loopState.maxSteps} • "
            } else {
                ""
            }
            Text(
                text = "$stepBadge${loopState.statusMessage}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun EmotionBadge(
    emotion: AgentEmotion,
    phase: AgentLoopPhase
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.secondaryContainer
    ) {
        Text(
            text = "${phase.name} • ${emotion.wireValue}",
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSecondaryContainer
        )
    }
}

@Composable
private fun LiveStepsCard(steps: List<AgentStepRecord>) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Live Step Feed (${steps.size})",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )

            if (steps.isEmpty()) {
                Text(
                    text = "No steps yet. Enter a goal above and tap Start.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                steps.reversed().forEach { step ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Step ${step.stepNumber} • ${step.emotion.wireValue}",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold
                            )
                            val statusText = when (step.actionSuccess) {
                                true -> "OK"
                                false -> "FAIL"
                                null -> "..."
                            }
                            Text(
                                text = statusText,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = if (step.actionSuccess == false) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.primary
                                }
                            )
                        }
                        Text(
                            text = "Saw: ${step.screenSummary}",
                            style = MaterialTheme.typography.bodySmall
                        )
                        val decided = step.decision?.let {
                            "${it.action}(${it.targetSummary()}) — \"${it.message}\""
                        } ?: "No valid decision"
                        Text(
                            text = "Decided: $decided",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium
                        )
                        val reasoningText = step.decision?.reasoning
                        if (!reasoningText.isNullOrBlank()) {
                            Text(
                                text = "Why: $reasoningText",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (!step.confirmationStatus.isNullOrBlank()) {
                            Text(
                                text = "Safety Gate: ${step.confirmationStatus} (${step.confirmationReason.orEmpty()})",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                        }
                        if (!step.actionResultMessage.isNullOrBlank()) {
                            Text(
                                text = "Result: ${step.actionResultMessage}",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SavedRunsCard(
    runs: List<TaskRunRecord>,
    onClear: () -> Unit
) {
    val timeFormat = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    var expandedRunId by remember { mutableStateOf<String?>(null) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Saved Task Runs (${runs.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                TextButton(onClick = onClear) {
                    Text("Clear")
                }
            }

            if (runs.isEmpty()) {
                Text(
                    text = "Completed runs are saved locally in app storage for debugging.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                runs.take(8).forEach { run ->
                    val expanded = expandedRunId == run.runId
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${run.finalPhase.name} • ${run.steps.size} steps • ${timeFormat.format(Date(run.startedAtMs))}",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold
                            )
                            TextButton(
                                onClick = {
                                    expandedRunId = if (expanded) null else run.runId
                                }
                            ) {
                                Text(if (expanded) "Hide" else "Details")
                            }
                        }
                        Text(
                            text = "Goal: ${run.goal}",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = run.summaryMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (expanded) {
                            HorizontalDivider()
                            Text(
                                text = "File: ${run.fileName} (${run.modelName})",
                                style = MaterialTheme.typography.labelSmall
                            )
                            run.steps.forEach { s ->
                                Text(
                                    text = "#${s.stepNumber} [${s.emotion}] ${s.action}(${s.targetSummary}) -> ${s.actionResultMessage ?: ""}",
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ServiceStatusCard(
    isConnected: Boolean,
    isEnabledInSettings: Boolean,
    hasApiKey: Boolean,
    countdownSeconds: Int,
    countdownLabel: String,
    onOpenSettings: () -> Unit,
    onOpenAgentSettings: () -> Unit,
    onCancelCountdown: () -> Unit
) {
    val containerColor = when {
        isConnected -> MaterialTheme.colorScheme.primaryContainer
        isEnabledInSettings -> MaterialTheme.colorScheme.secondaryContainer
        else -> MaterialTheme.colorScheme.errorContainer
    }
    val contentColor = when {
        isConnected -> MaterialTheme.colorScheme.onPrimaryContainer
        isEnabledInSettings -> MaterialTheme.colorScheme.onSecondaryContainer
        else -> MaterialTheme.colorScheme.onErrorContainer
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = containerColor,
            contentColor = contentColor
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val statusTitle = when {
                isConnected -> "Accessibility Service: CONNECTED"
                isEnabledInSettings -> "Accessibility Service: ENABLED (connecting...)"
                else -> "Accessibility Service: DISABLED"
            }
            Text(
                text = statusTitle,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            val keyNote = if (hasApiKey) {
                "Gemini API key saved."
            } else {
                "Gemini API key not set — tap 'Agent Settings' to paste it."
            }
            Text(text = keyNote, style = MaterialTheme.typography.bodySmall)

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onOpenSettings) {
                    Text("Accessibility")
                }
                OutlinedButton(onClick = onOpenAgentSettings) {
                    Text("Agent Settings")
                }
                if (countdownSeconds > 0) {
                    OutlinedButton(onClick = onCancelCountdown) {
                        Text("$countdownLabel ${countdownSeconds}s")
                    }
                }
            }
        }
    }
}

@Composable
private fun PerceptionCard(
    snapshot: ScreenSnapshot?,
    showCompact: Boolean,
    onToggleMode: (Boolean) -> Unit,
    onDumpNow: () -> Unit,
    onDumpInFiveSeconds: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Screen Perception",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onDumpNow,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Dump Now")
                }
                FilledTonalButton(
                    onClick = onDumpInFiveSeconds,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Dump in 5s")
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = showCompact,
                    onClick = { onToggleMode(true) },
                    label = { Text("Compact (LLM)") }
                )
                FilterChip(
                    selected = !showCompact,
                    onClick = { onToggleMode(false) },
                    label = { Text("Detailed") }
                )
            }

            val previewText = when {
                snapshot == null -> "No screen captured yet. Tap 'Dump Now' or 'Dump in 5s'."
                showCompact -> snapshot.toCompactString()
                else -> snapshot.toDetailedString()
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(210.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                    .padding(10.dp)
                    .verticalScroll(rememberScrollState())
                    .horizontalScroll(rememberScrollState())
            ) {
                Text(
                    text = previewText,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace
                    )
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ManualActionTesterCard(
    delayActionsFiveSeconds: Boolean,
    onDelayChange: (Boolean) -> Unit,
    elementIndexInput: String,
    onElementIndexChange: (String) -> Unit,
    tapXInput: String,
    onTapXChange: (String) -> Unit,
    tapYInput: String,
    onTapYChange: (String) -> Unit,
    swipeStartXInput: String,
    onSwipeStartXChange: (String) -> Unit,
    swipeStartYInput: String,
    onSwipeStartYChange: (String) -> Unit,
    swipeEndXInput: String,
    onSwipeEndXChange: (String) -> Unit,
    swipeEndYInput: String,
    onSwipeEndYChange: (String) -> Unit,
    textToTypeInput: String,
    onTextToTypeChange: (String) -> Unit,
    packageNameInput: String,
    onPackageNameChange: (String) -> Unit,
    onLaunchAction: (String, suspend () -> Unit) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Manual Action Tester",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Enable 5s delay to switch to another app before an action runs.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(text = "5s delay", style = MaterialTheme.typography.labelMedium)
                    Spacer(modifier = Modifier.width(6.dp))
                    Switch(checked = delayActionsFiveSeconds, onCheckedChange = onDelayChange)
                }
            }

            Text("System Navigation", style = MaterialTheme.typography.labelLarge)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = { onLaunchAction("Back") { AgentRuntime.performBack() } },
                    modifier = Modifier.weight(1f)
                ) { Text("Back") }
                FilledTonalButton(
                    onClick = { onLaunchAction("Home") { AgentRuntime.performHome() } },
                    modifier = Modifier.weight(1f)
                ) { Text("Home") }
                FilledTonalButton(
                    onClick = { onLaunchAction("Recents") { AgentRuntime.performRecents() } },
                    modifier = Modifier.weight(1f)
                ) { Text("Recents") }
            }

            HorizontalDivider()

            Text("Click Element by Compact Index", style = MaterialTheme.typography.labelLarge)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = elementIndexInput,
                    onValueChange = onElementIndexChange,
                    label = { Text("Index") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = {
                        val idx = elementIndexInput.trim().toIntOrNull()
                        if (idx == null) {
                            AgentRuntime.appendInfoLog("CLICK", "Enter a valid integer index.")
                        } else {
                            onLaunchAction("Click #$idx") {
                                AgentRuntime.clickElementByIndex(idx)
                            }
                        }
                    }
                ) { Text("Click Index") }
            }

            HorizontalDivider()

            Text("Scroll Active Window", style = MaterialTheme.typography.labelLarge)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = { onLaunchAction("Scroll Forward") { AgentRuntime.scrollForward() } },
                    modifier = Modifier.weight(1f)
                ) { Text("Scroll Forward") }
                FilledTonalButton(
                    onClick = { onLaunchAction("Scroll Backward") { AgentRuntime.scrollBackward() } },
                    modifier = Modifier.weight(1f)
                ) { Text("Scroll Backward") }
            }

            HorizontalDivider()

            Text("Tap Coordinates (px)", style = MaterialTheme.typography.labelLarge)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = tapXInput,
                    onValueChange = onTapXChange,
                    label = { Text("X") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = tapYInput,
                    onValueChange = onTapYChange,
                    label = { Text("Y") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = {
                        val x = tapXInput.trim().toFloatOrNull()
                        val y = tapYInput.trim().toFloatOrNull()
                        if (x == null || y == null) {
                            AgentRuntime.appendInfoLog("TAP", "Enter valid X and Y coordinates.")
                        } else {
                            onLaunchAction("Tap ($x,$y)") { AgentRuntime.tapAt(x, y) }
                        }
                    }
                ) { Text("Tap") }
            }

            HorizontalDivider()

            Text("Swipe Gesture (px)", style = MaterialTheme.typography.labelLarge)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = swipeStartXInput,
                    onValueChange = onSwipeStartXChange,
                    label = { Text("Start X") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = swipeStartYInput,
                    onValueChange = onSwipeStartYChange,
                    label = { Text("Start Y") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = swipeEndXInput,
                    onValueChange = onSwipeEndXChange,
                    label = { Text("End X") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = swipeEndYInput,
                    onValueChange = onSwipeEndYChange,
                    label = { Text("End Y") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = {
                        val sx = swipeStartXInput.trim().toFloatOrNull()
                        val sy = swipeStartYInput.trim().toFloatOrNull()
                        val ex = swipeEndXInput.trim().toFloatOrNull()
                        val ey = swipeEndYInput.trim().toFloatOrNull()
                        if (sx == null || sy == null || ex == null || ey == null) {
                            AgentRuntime.appendInfoLog("SWIPE", "Enter valid swipe coordinates.")
                        } else {
                            onLaunchAction("Swipe") { AgentRuntime.swipe(sx, sy, ex, ey) }
                        }
                    }
                ) { Text("Swipe") }
            }

            HorizontalDivider()

            Text("Type into Focused Field", style = MaterialTheme.typography.labelLarge)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = textToTypeInput,
                    onValueChange = onTextToTypeChange,
                    label = { Text("Text") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = {
                        val text = textToTypeInput
                        onLaunchAction("Type Text") { AgentRuntime.typeText(text) }
                    }
                ) { Text("Type") }
            }

            HorizontalDivider()

            Text("Open App by Package Name", style = MaterialTheme.typography.labelLarge)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = packageNameInput,
                    onValueChange = onPackageNameChange,
                    label = { Text("Package Name") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = {
                        val pkg = packageNameInput
                        onLaunchAction("Open App") { AgentRuntime.openApp(pkg) }
                    }
                ) { Text("Open") }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                listOf(
                    "Settings" to "com.android.settings",
                    "Chrome" to "com.android.chrome",
                    "Samsung Calc" to "com.sec.android.app.popupcalculator"
                ).forEach { (label, pkg) ->
                    OutlinedButton(onClick = { onPackageNameChange(pkg) }) {
                        Text(label, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun LocalSandboxCard(
    sandboxClicks: Int,
    onSandboxClick: () -> Unit,
    sandboxText: String,
    onSandboxTextChange: (String) -> Unit,
    sandboxPassword: String,
    onSandboxPasswordChange: (String) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "Local Test Sandbox",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "Use these local controls to verify click-by-index, typing, and password redaction.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FilledTonalButton(onClick = onSandboxClick) {
                Text("Sandbox Target (clicks: $sandboxClicks)")
            }
            OutlinedTextField(
                value = sandboxText,
                onValueChange = onSandboxTextChange,
                label = { Text("Sandbox Input (focus me, then tap Type)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = sandboxPassword,
                onValueChange = onSandboxPasswordChange,
                label = { Text("Password Field (verify redacted in dump)") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun LogPanelCard(
    logs: List<AgentLogEntry>,
    onClear: () -> Unit
) {
    val timeFormat = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "In-App Action Log (${logs.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                TextButton(onClick = onClear) {
                    Text("Clear")
                }
            }

            if (logs.isEmpty()) {
                Text(
                    text = "No actions or captures recorded yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    logs.take(25).forEach { entry ->
                        val time = timeFormat.format(Date(entry.timestampMs))
                        val badge = if (entry.success) "OK" else "FAIL"
                        val badgeColor = if (entry.success) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.error
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Text(
                                text = "[$time $badge]",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace
                                ),
                                color = badgeColor,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "${entry.category}: ${entry.message}",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FloatingFaceAndPetCard(
    hasOverlayPermission: Boolean,
    isOverlayVisible: Boolean,
    loopState: AgentLoopState,
    voiceState: VoiceUiState,
    petStats: PetStats,
    previewOverride: AvatarExpression?,
    onGrantOverlayPermission: () -> Unit,
    onShowPet: () -> Unit,
    onHidePet: () -> Unit,
    onPetTap: () -> Unit,
    onSelectPreview: (AvatarExpression?) -> Unit
) {
    val activeExpression = AvatarStateMapper.resolveExpression(
        loopState = loopState,
        isSleeping = false,
        postTaskHoldActive = loopState.phase == AgentLoopPhase.DONE || loopState.phase == AgentLoopPhase.FAILED,
        isSpeaking = voiceState.isSpeaking,
        isListening = voiceState.isListening,
        isRouting = voiceState.isRouting,
        hasVoiceError = !voiceState.voiceError.isNullOrBlank(),
        chatEmotion = voiceState.lastChatEmotion,
        previewOverride = previewOverride
    )
    val renderParams = rememberAvatarRenderParams(
        expression = activeExpression,
        petStats = petStats,
        speechWordPulse = voiceState.speechWordPulse
    )

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TamagotchiCharacter(
                    params = renderParams,
                    modifier = Modifier
                        .size(76.dp)
                        .clickable { onPetTap() }
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "Tamagotchi Face (${activeExpression.label})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "${AvatarStateMapper.moodLabel(petStats)} • Mood ${petStats.mood}% • Energy ${petStats.energy}%",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    LinearProgressIndicator(
                        progress = { petStats.mood / 100f },
                        modifier = Modifier.fillMaxWidth()
                    )
                    LinearProgressIndicator(
                        progress = { petStats.energy / 100f },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            if (!hasOverlayPermission) {
                Text(
                    text = "Grant 'Appear on top' permission so the floating face stays visible over any app.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
                Button(
                    onClick = onGrantOverlayPermission,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Grant Overlay Permission")
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onShowPet,
                        enabled = !isOverlayVisible,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (isOverlayVisible) "Pet Active" else "Show Pet")
                    }
                    OutlinedButton(
                        onClick = onHidePet,
                        enabled = isOverlayVisible,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Hide Pet")
                    }
                }
            }

            Text(
                text = "Preview Expression (applies to floating face too):",
                style = MaterialTheme.typography.labelMedium
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                FilterChip(
                    selected = previewOverride == null,
                    onClick = { onSelectPreview(null) },
                    label = { Text("Live") }
                )
                AvatarExpression.entries.forEach { expr ->
                    FilterChip(
                        selected = previewOverride == expr,
                        onClick = { onSelectPreview(expr) },
                        label = { Text(expr.label) }
                    )
                }
            }
        }
    }
}

@Composable
private fun VoiceCompanionCard(
    voiceState: VoiceUiState,
    hasMicPermission: Boolean,
    recognitionLanguage: String,
    onRequestMic: () -> Unit,
    onStartListening: () -> Unit,
    onCancelListening: () -> Unit,
    onStopSpeaking: () -> Unit,
    onCancelPendingTask: () -> Unit,
    onSubmitText: (String) -> Unit
) {
    var typedInput by remember { mutableStateOf("") }

    val modeLabel = when {
        voiceState.isListening -> "Listening ($recognitionLanguage)"
        voiceState.isRouting -> "Thinking"
        voiceState.pendingSpokenTask != null -> "Task Starting"
        voiceState.currentModeLabel.isNotBlank() -> "Mode: ${voiceState.currentModeLabel}"
        else -> "Mode: Chat"
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Voice & Chat Companion",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = modeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            if (!hasMicPermission) {
                Text(
                    text = "Microphone permission is off. Grant it to talk to the pet (audio stays in the system recognizer; no recordings are saved).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            voiceState.voiceError?.let { err ->
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp)
                    )
                }
            }

            voiceState.pendingSpokenTask?.let { pending ->
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Starting spoken task in ${pending.secondsRemaining}s:",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = pending.goal,
                            style = MaterialTheme.typography.bodySmall
                        )
                        OutlinedButton(
                            onClick = onCancelPendingTask,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Cancel Spoken Task")
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        when {
                            !hasMicPermission -> onRequestMic()
                            voiceState.isListening -> onCancelListening()
                            else -> onStartListening()
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        when {
                            !hasMicPermission -> "Grant Mic"
                            voiceState.isListening -> "Cancel Mic"
                            else -> "Tap to Talk"
                        }
                    )
                }
                if (voiceState.isSpeaking) {
                    OutlinedButton(
                        onClick = onStopSpeaking,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Stop Voice")
                    }
                }
            }

            if (voiceState.lastTranscript.isNotBlank()) {
                Text(
                    text = "Heard: \"${voiceState.lastTranscript}\"",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = typedInput,
                    onValueChange = { typedInput = it },
                    label = { Text("Type chat or spoken command") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                FilledTonalButton(
                    onClick = {
                        val trimmed = typedInput.trim()
                        if (trimmed.isNotEmpty()) {
                            typedInput = ""
                            onSubmitText(trimmed)
                        }
                    }
                ) {
                    Text("Send")
                }
            }

            if (voiceState.transcriptHistory.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        .verticalScroll(rememberScrollState())
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    voiceState.transcriptHistory.forEach { msg ->
                        val prefix = if (msg.isUser) "You" else "Pet"
                        Text(
                            text = "$prefix: ${msg.text}",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = if (msg.isUser) FontWeight.Medium else FontWeight.Normal,
                            color = if (msg.isUser) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            }
                        )
                    }
                }
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun PetAgentConsolePreview() {
    TamogachiTheme {
        PetAgentConsoleScreen()
    }
}
