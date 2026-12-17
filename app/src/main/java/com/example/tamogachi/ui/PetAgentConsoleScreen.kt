package com.example.tamogachi.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.tamogachi.agent.AgentRuntime
import com.example.tamogachi.agent.logging.TaskRunRecord
import com.example.tamogachi.agent.loop.AgentLoopPhase
import com.example.tamogachi.agent.loop.AgentLoopState
import com.example.tamogachi.agent.loop.PendingConfirmation
import com.example.tamogachi.agent.pet.PetStats
import com.example.tamogachi.agent.voice.ChatMessage
import com.example.tamogachi.agent.voice.LiveSessionPhase
import com.example.tamogachi.agent.voice.VoiceUiState
import com.example.tamogachi.avatar.AvatarStateMapper
import com.example.tamogachi.avatar.TamagotchiCharacter
import com.example.tamogachi.avatar.rememberAvatarRenderParams
import com.example.tamogachi.ui.theme.TamogachiTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PetAgentConsoleScreen(
    requestMicTrigger: Int = 0,
    requestScreenShareTrigger: Int = 0,
    onPermissionPromptFinished: () -> Unit = {}
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val isConnected by AgentRuntime.isServiceConnected.collectAsState()
    val settings by AgentRuntime.settings.collectAsState()
    val loopState by AgentRuntime.loopState.collectAsState()
    val savedRuns by AgentRuntime.savedRuns.collectAsState()
    val isOverlayVisible by AgentRuntime.isOverlayVisible.collectAsState()
    val isBlindsActive by AgentRuntime.isBlindsActive.collectAsState()
    val petStats by AgentRuntime.petStats.collectAsState()
    val voiceState by AgentRuntime.voiceState.collectAsState()

    var showSettingsScreen by remember { mutableStateOf(false) }
    var composerInput by remember { mutableStateOf("") }
    var showRecentTasks by remember { mutableStateOf(false) }

    var isEnabledInSettings by remember {
        mutableStateOf(AgentRuntime.isServiceEnabledInSystem(context))
    }
    var hasOverlayPermission by remember {
        mutableStateOf(AgentRuntime.canDrawOverlays(context))
    }
    var hasMicPermission by remember {
        mutableStateOf(AgentRuntime.hasRecordAudioPermission(context))
    }
    var hasNotificationAccess by remember {
        mutableStateOf(AgentRuntime.isNotificationAccessEnabled(context))
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { /* Foreground service continues either way */ }

    val micLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasMicPermission = granted
        AgentRuntime.onMicPermissionResult(context, granted)
        onPermissionPromptFinished()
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

    val screenShareLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        AgentRuntime.onScreenSharePermissionResult(context, result.resultCode, result.data)
        onPermissionPromptFinished()
    }

    fun launchScreenShareConsent() {
        val mgr = context.getSystemService(MediaProjectionManager::class.java)
        if (mgr != null) {
            requestNotificationsIfNeeded()
            screenShareLauncher.launch(mgr.createScreenCaptureIntent())
        }
    }

    LaunchedEffect(requestMicTrigger) {
        if (requestMicTrigger > 0) {
            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    LaunchedEffect(requestScreenShareTrigger) {
        if (requestScreenShareTrigger > 0) {
            launchScreenShareConsent()
        }
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                isEnabledInSettings = AgentRuntime.isServiceEnabledInSystem(context)
                hasOverlayPermission = AgentRuntime.canDrawOverlays(context)
                hasMicPermission = AgentRuntime.hasRecordAudioPermission(context)
                hasNotificationAccess = AgentRuntime.isNotificationAccessEnabled(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (showSettingsScreen) {
        AgentSettingsScreen(onBack = { showSettingsScreen = false })
        return
    }

    fun openAccessibilitySettings() {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
            .onFailure { e: Throwable ->
                if (e !is ActivityNotFoundException) {
                    AgentRuntime.appendInfoLog("SETTINGS", "Unable to open Accessibility Settings.")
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
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                )
            }
        }
    }

    val micReady = AgentRuntime.hasRecordAudioPermission(context) || hasMicPermission
    val setupComplete = isConnected && hasOverlayPermission && micReady && settings.hasApiKey && hasNotificationAccess

    Scaffold(
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                ),
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        voiceState.isLiveSessionActive -> MaterialTheme.colorScheme.primary
                                        setupComplete -> MaterialTheme.colorScheme.tertiary
                                        else -> MaterialTheme.colorScheme.error
                                    }
                                )
                        )
                        Column {
                            Text(
                                text = "PetAgent",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = when {
                                    loopState.isRunning -> "Running task • Step ${loopState.currentStep}/${loopState.maxSteps}"
                                    voiceState.isLiveSessionActive -> "Gemini Live • ${voiceState.livePhase.label}"
                                    setupComplete -> "Companion ready"
                                    else -> "Setup required"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                actions = {
                    FilledTonalButton(onClick = { showSettingsScreen = true }) {
                        Text(if (settings.hasApiKey) "Settings" else "Set Key")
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
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Active task / safety controls pinned at top
            AnimatedVisibility(visible = loopState.isRunning) {
                ActiveTaskBanner(
                    loopState = loopState,
                    onStop = { AgentRuntime.stopAutonomousTask(context) }
                )
            }

            loopState.pendingConfirmation?.let { pending ->
                ConfirmationGateCard(
                    pending = pending,
                    hasApprovalPin = settings.hasApprovalPin,
                    onApprove = { AgentRuntime.resolveConfirmation(approved = true) },
                    onDeny = { AgentRuntime.resolveConfirmation(approved = false) }
                )
            }

            // Setup checklist card hides automatically once every permission & key is configured
            AnimatedVisibility(visible = !setupComplete) {
                SetupChecklistCard(
                    isAccessibilityConnected = isConnected,
                    isEnabledInSettings = isEnabledInSettings,
                    hasOverlayPermission = hasOverlayPermission,
                    hasMicPermission = micReady,
                    hasNotificationAccess = hasNotificationAccess,
                    hasApiKey = settings.hasApiKey,
                    onFixAccessibility = ::openAccessibilitySettings,
                    onFixOverlay = ::openOverlayPermissionSettings,
                    onFixMic = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                    onFixNotifications = { AgentRuntime.openNotificationAccessSettings(context) },
                    onOpenSettings = { showSettingsScreen = true }
                )
            }

            // Main Tamagotchi Hero + Live Voice Card
            CompanionHeroCard(
                loopState = loopState,
                voiceState = voiceState,
                petStats = petStats,
                hasOverlayPermission = hasOverlayPermission,
                isOverlayVisible = isOverlayVisible,
                isBlindsActive = isBlindsActive,
                hasMicPermission = micReady,
                onGrantOverlay = ::openOverlayPermissionSettings,
                onToggleOverlay = { enabled ->
                    if (enabled) {
                        requestNotificationsIfNeeded()
                        AgentRuntime.showOverlay(context)
                    } else {
                        AgentRuntime.hideOverlay(context)
                    }
                },
                onToggleBlinds = {
                    if (isBlindsActive) {
                        AgentRuntime.exitBlindsMode(context)
                    } else {
                        requestNotificationsIfNeeded()
                        AgentRuntime.enterBlindsMode(context)
                    }
                },
                onPetTap = {
                    AgentRuntime.stopSpeaking()
                    AgentRuntime.recordPetInteraction()
                },
                onRequestMic = { micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
                onStartLive = {
                    requestNotificationsIfNeeded()
                    AgentRuntime.startVoiceListening(context)
                },
                onToggleMute = { AgentRuntime.toggleLiveMicMute() },
                onStopLive = { AgentRuntime.stopLiveVoice(context) },
                onToggleScreenShare = {
                    if (voiceState.isScreenSharing) {
                        AgentRuntime.stopScreenShare(context)
                    } else if (!AgentRuntime.tryStartAccessibilityScreenShare(context)) {
                        launchScreenShareConsent()
                    }
                },
                onInterrupt = { AgentRuntime.stopSpeaking() },
                onCancelPendingTask = { AgentRuntime.cancelPendingSpokenTask() }
            )

            // Conversation Transcript + Unified Message / Task Composer
            ConversationAndComposerCard(
                voiceState = voiceState,
                loopState = loopState,
                composerInput = composerInput,
                onComposerChange = { composerInput = it },
                onSendChatOrLive = {
                    val clean = composerInput.trim()
                    if (clean.isNotEmpty()) {
                        composerInput = ""
                        requestNotificationsIfNeeded()
                        AgentRuntime.submitSpokenOrChatText(context, clean)
                    }
                },
                onRunTaskDirectly = {
                    val clean = composerInput.trim()
                    if (clean.isNotEmpty()) {
                        composerInput = ""
                        requestNotificationsIfNeeded()
                        AgentRuntime.startAutonomousTask(context, clean)
                    }
                },
                onClearChat = { AgentRuntime.clearConversationMemory() }
            )

            // Recent Task Runs (compact collapsible footer)
            if (savedRuns.isNotEmpty() || loopState.steps.isNotEmpty()) {
                RecentTasksFooterCard(
                    loopState = loopState,
                    savedRuns = savedRuns,
                    expanded = showRecentTasks,
                    onToggleExpanded = { showRecentTasks = !showRecentTasks },
                    onClearRuns = { AgentRuntime.clearSavedRuns() }
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SetupChecklistCard(
    isAccessibilityConnected: Boolean,
    isEnabledInSettings: Boolean,
    hasOverlayPermission: Boolean,
    hasMicPermission: Boolean,
    hasNotificationAccess: Boolean,
    hasApiKey: Boolean,
    onFixAccessibility: () -> Unit,
    onFixOverlay: () -> Unit,
    onFixMic: () -> Unit,
    onFixNotifications: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f)
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Finish Setup",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "Grant these items once to unlock hands-free voice, notifications, and phone control:",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!hasApiKey) {
                    Button(onClick = onOpenSettings) {
                        Text("Add Gemini Key")
                    }
                }
                if (!hasMicPermission) {
                    FilledTonalButton(onClick = onFixMic) {
                        Text("Allow Mic")
                    }
                }
                if (!isAccessibilityConnected) {
                    FilledTonalButton(onClick = onFixAccessibility) {
                        Text(
                            if (isEnabledInSettings) "Re-enable Accessibility" else "Enable Accessibility"
                        )
                    }
                }
                if (!hasOverlayPermission) {
                    OutlinedButton(onClick = onFixOverlay) {
                        Text("Allow Overlay")
                    }
                }
                if (!hasNotificationAccess) {
                    OutlinedButton(onClick = onFixNotifications) {
                        Text("Notification Access")
                    }
                }
            }
        }
    }
}

@Composable
private fun ActiveTaskBanner(
    loopState: AgentLoopState,
    onStop: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer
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
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Phone Task Active (${loopState.currentStep}/${loopState.maxSteps})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                    Text(
                        text = loopState.statusMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Button(
                    onClick = onStop,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text("STOP", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun ConfirmationGateCard(
    pending: PendingConfirmation,
    hasApprovalPin: Boolean,
    onApprove: () -> Unit,
    onDeny: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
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
                text = "Approval Needed",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = pending.actionSummary,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = buildString {
                    append(pending.reason)
                    append(
                        if (hasApprovalPin) {
                            " Say your Approval PIN or tap Approve."
                        } else {
                            " Tap Approve to continue."
                        }
                    )
                },
                style = MaterialTheme.typography.bodySmall
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(onClick = onApprove, modifier = Modifier.weight(1f)) {
                    Text("Approve")
                }
                OutlinedButton(onClick = onDeny, modifier = Modifier.weight(1f)) {
                    Text("Deny")
                }
            }
        }
    }
}

@Composable
private fun CompanionHeroCard(
    loopState: AgentLoopState,
    voiceState: VoiceUiState,
    petStats: PetStats,
    hasOverlayPermission: Boolean,
    isOverlayVisible: Boolean,
    isBlindsActive: Boolean,
    hasMicPermission: Boolean,
    onGrantOverlay: () -> Unit,
    onToggleOverlay: (Boolean) -> Unit,
    onToggleBlinds: () -> Unit,
    onPetTap: () -> Unit,
    onRequestMic: () -> Unit,
    onStartLive: () -> Unit,
    onToggleMute: () -> Unit,
    onStopLive: () -> Unit,
    onToggleScreenShare: () -> Unit,
    onInterrupt: () -> Unit,
    onCancelPendingTask: () -> Unit
) {
    val activeExpression = AvatarStateMapper.resolveExpression(
        loopState = loopState,
        isSleeping = false,
        postTaskHoldActive = loopState.phase == AgentLoopPhase.DONE || loopState.phase == AgentLoopPhase.FAILED,
        isSpeaking = voiceState.isSpeaking,
        isListening = voiceState.isListening,
        isRouting = voiceState.isRouting ||
            voiceState.livePhase == LiveSessionPhase.CONNECTING ||
            voiceState.livePhase == LiveSessionPhase.THINKING ||
            voiceState.livePhase == LiveSessionPhase.RECONNECTING,
        isExecutingLiveTool = voiceState.activeToolName != null,
        hasVoiceError = !voiceState.voiceError.isNullOrBlank(),
        chatEmotion = voiceState.lastChatEmotion,
        previewOverride = null
    )
    val renderParams = rememberAvatarRenderParams(
        expression = activeExpression,
        petStats = petStats,
        speechWordPulse = voiceState.speechWordPulse,
        speechAudioLevel = voiceState.speechAudioLevel
    )

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Top bar inside card: status chip + floating bubble toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (voiceState.isLiveSessionActive) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHighest
                    }
                ) {
                    Text(
                        text = when {
                            voiceState.activeToolName != null -> "Action: ${voiceState.activeToolName}"
                            voiceState.isLiveSessionActive -> "Live: ${voiceState.livePhase.label}"
                            else -> "${AvatarStateMapper.moodLabel(petStats)} • ${activeExpression.label}"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }

                if (hasOverlayPermission) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "Floating Pet",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Switch(
                            checked = isOverlayVisible,
                            onCheckedChange = onToggleOverlay
                        )
                    }
                } else {
                    TextButton(onClick = onGrantOverlay) {
                        Text("Enable Overlay")
                    }
                }
            }

            // Center Stage Tamagotchi Character
            Box(
                modifier = Modifier
                    .size(132.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.7f))
                    .clickable { onPetTap() },
                contentAlignment = Alignment.Center
            ) {
                TamagotchiCharacter(
                    params = renderParams,
                    modifier = Modifier.size(112.dp)
                )
            }

            // Subtle compact pet stats bars
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = "Mood ${petStats.mood}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    LinearProgressIndicator(
                        progress = { petStats.mood / 100f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp))
                    )
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = "Energy ${petStats.energy}%",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    LinearProgressIndicator(
                        progress = { petStats.energy / 100f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp))
                    )
                }
            }

            // Real-time Mic Audio Level Meter when Live Voice is connected
            if (voiceState.isLiveSessionActive && !voiceState.isMicMuted) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = if (voiceState.isSpeaking) "Pet speaking (speak anytime to interrupt)" else "Listening to microphone...",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    LinearProgressIndicator(
                        progress = { voiceState.micAudioLevel.coerceIn(0.02f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(3.dp))
                    )
                }
            }

            voiceState.voiceError?.let { err ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.errorContainer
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
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Starting in ${pending.secondsRemaining}s",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = pending.goal,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        TextButton(onClick = onCancelPendingTask) {
                            Text("Cancel")
                        }
                    }
                }
            }

            // Primary Voice Controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                when {
                    !hasMicPermission -> {
                        Button(
                            onClick = onRequestMic,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                        ) {
                            Text("Allow Microphone")
                        }
                    }

                    voiceState.isLiveSessionActive -> {
                        FilledTonalButton(
                            onClick = onToggleMute,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                        ) {
                            Text(if (voiceState.isMicMuted) "Resume Mic" else "Done / Mute")
                        }
                        if (voiceState.isSpeaking) {
                            OutlinedButton(
                                onClick = onInterrupt,
                                modifier = Modifier.height(48.dp)
                            ) {
                                Text("Stop Talk")
                            }
                        }
                        Button(
                            onClick = onStopLive,
                            modifier = Modifier
                                .weight(0.85f)
                                .height(48.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError
                            )
                        ) {
                            Text("End Live")
                        }
                    }

                    else -> {
                        val connecting = voiceState.livePhase == LiveSessionPhase.CONNECTING ||
                            voiceState.livePhase == LiveSessionPhase.RECONNECTING
                        Button(
                            onClick = if (connecting) onStopLive else onStartLive,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                        ) {
                            Text(
                                text = if (connecting) "Connecting... (Tap to Cancel)" else "Talk to Pet (Gemini Live)",
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }

            // Unobtrusive Live Screen Share toggle (available during or for Live session)
            if (hasMicPermission) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = when {
                                voiceState.screenSharePausedReason != null ->
                                    voiceState.screenSharePausedReason
                                voiceState.isScreenSharing ->
                                    "Live Vision active (~1 FPS adaptive screen share)"
                                voiceState.isLiveSessionActive ->
                                    "Share screen so Pet can see and act faster"
                                else ->
                                    "Live Vision screen share (pairs with Gemini Live)"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (voiceState.screenSharePausedReason != null) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                    if (voiceState.isScreenSharing) {
                        OutlinedButton(onClick = onToggleScreenShare) {
                            Text("Stop Share")
                        }
                    } else {
                        FilledTonalButton(
                            onClick = onToggleScreenShare,
                            enabled = voiceState.isLiveSessionActive
                        ) {
                            Text("Share Screen")
                        }
                    }
                }
            }

            if (hasOverlayPermission) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (isBlindsActive) {
                            "Desk Blinds active (tap screen for Alexa Live)"
                        } else {
                            "Desk Blinds mode (black OLED showpiece face)"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    if (isBlindsActive) {
                        OutlinedButton(onClick = onToggleBlinds) {
                            Text("Bubble Mode")
                        }
                    } else {
                        FilledTonalButton(onClick = onToggleBlinds) {
                            Text("Put Blinds")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConversationAndComposerCard(
    voiceState: VoiceUiState,
    loopState: AgentLoopState,
    composerInput: String,
    onComposerChange: (String) -> Unit,
    onSendChatOrLive: () -> Unit,
    onRunTaskDirectly: () -> Unit,
    onClearChat: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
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
                    text = "Conversation",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                if (voiceState.transcriptHistory.isNotEmpty()) {
                    TextButton(onClick = onClearChat) {
                        Text("Clear")
                    }
                }
            }

            if (voiceState.transcriptHistory.isEmpty()) {
                Text(
                    text = "Tap Talk to Pet for live voice chat, or type below to ask a question or run a phone task.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 220.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    voiceState.transcriptHistory.forEach { msg ->
                        ChatBubble(msg = msg)
                    }
                }
            }

            OutlinedTextField(
                value = composerInput,
                onValueChange = onComposerChange,
                placeholder = { Text("Ask something or say \"open Settings and turn on Wi-Fi\"") },
                maxLines = 3,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = onSendChatOrLive,
                    enabled = composerInput.isNotBlank(),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(if (voiceState.isLiveSessionActive) "Send to Live" else "Ask Pet")
                }
                Button(
                    onClick = onRunTaskDirectly,
                    enabled = composerInput.isNotBlank() && !loopState.isRunning,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Run Phone Task")
                }
            }
        }
    }
}

@Composable
private fun ChatBubble(msg: ChatMessage) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (msg.isUser) Arrangement.End else Arrangement.Start
    ) {
        Surface(
            shape = RoundedCornerShape(
                topStart = 16.dp,
                topEnd = 16.dp,
                bottomStart = if (msg.isUser) 16.dp else 4.dp,
                bottomEnd = if (msg.isUser) 4.dp else 16.dp
            ),
            color = if (msg.isUser) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerHighest
            },
            modifier = Modifier.widthIn(max = 280.dp)
        ) {
            Text(
                text = msg.text,
                style = MaterialTheme.typography.bodyMedium,
                color = if (msg.isUser) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
            )
        }
    }
}

@Composable
private fun RecentTasksFooterCard(
    loopState: AgentLoopState,
    savedRuns: List<TaskRunRecord>,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onClearRuns: () -> Unit
) {
    val timeFormat = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggleExpanded() },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Recent Tasks (${savedRuns.size})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (expanded && savedRuns.isNotEmpty()) {
                        TextButton(onClick = onClearRuns) { Text("Clear") }
                    }
                    Text(
                        text = if (expanded) "Hide" else "Show",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            if (expanded) {
                if (loopState.steps.isNotEmpty()) {
                    val last = loopState.steps.last()
                    Text(
                        text = "Latest step #${last.stepNumber}: ${last.actionResultMessage}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                savedRuns.take(4).forEach { run ->
                    HorizontalDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = run.goal,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "${run.finalPhase.name} • ${timeFormat.format(Date(run.startedAtMs))}",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (run.finalPhase == AgentLoopPhase.DONE) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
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
