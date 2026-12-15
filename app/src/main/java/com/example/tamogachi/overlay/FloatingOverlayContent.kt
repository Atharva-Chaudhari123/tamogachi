package com.example.tamogachi.overlay

import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.tamogachi.agent.loop.AgentLoopPhase
import com.example.tamogachi.agent.loop.AgentLoopState
import com.example.tamogachi.agent.pet.PetStats
import com.example.tamogachi.agent.voice.LiveSessionPhase
import com.example.tamogachi.agent.voice.VoiceUiState
import com.example.tamogachi.avatar.AvatarExpression
import com.example.tamogachi.avatar.AvatarStateMapper
import com.example.tamogachi.avatar.TamagotchiCharacter
import com.example.tamogachi.avatar.rememberAvatarRenderParams
import com.example.tamogachi.ui.theme.TamogachiTheme
import kotlin.math.hypot

enum class OverlayPanelMode {
    COLLAPSED,
    EXPANDED_PANEL,
    LONG_PRESS_MENU
}

/**
 * Root Compose UI hosted inside the floating WindowManager overlay.
 *
 * Sized strictly to the blob or active mini-panel (`WRAP_CONTENT`) so touches
 * everywhere else on screen pass directly to the app underneath.
 */
@Composable
fun FloatingOverlayContent(
    panelMode: OverlayPanelMode,
    expression: AvatarExpression,
    loopState: AgentLoopState,
    voiceState: VoiceUiState,
    petStats: PetStats,
    hasMicPermission: Boolean,
    confirmationSecondsRemaining: Int?,
    onBlobTap: () -> Unit,
    onBlobLongPress: () -> Unit,
    onDragStart: () -> Unit,
    onDragByRawDelta: (dx: Float, dy: Float) -> Unit,
    onDragEnd: () -> Unit,
    onStartGoal: (String) -> Unit,
    onStopTask: () -> Unit,
    onApproveConfirmation: () -> Unit,
    onDenyConfirmation: () -> Unit,
    onMicTap: () -> Unit,
    onCancelPendingSpokenTask: () -> Unit,
    onStopSpeaking: () -> Unit,
    onGrantMicPermission: () -> Unit,
    onCollapse: () -> Unit,
    onHideOverlay: () -> Unit,
    onOpenMainApp: () -> Unit
) {
    TamogachiTheme {
        val renderParams = rememberAvatarRenderParams(
            expression = expression,
            petStats = petStats,
            speechWordPulse = voiceState.speechWordPulse,
            speechAudioLevel = voiceState.speechAudioLevel
        )

        var goalText by remember { mutableStateOf("") }

        when (panelMode) {
            OverlayPanelMode.COLLAPSED -> {
                DraggableAvatarBlob(
                    onTap = onBlobTap,
                    onLongPress = onBlobLongPress,
                    onDragStart = onDragStart,
                    onDragBy = onDragByRawDelta,
                    onDragEnd = onDragEnd
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        TamagotchiCharacter(
                            params = renderParams,
                            modifier = Modifier.size(74.dp)
                        )
                        if (loopState.isRunning || voiceState.isLiveSessionActive || voiceState.isListening || voiceState.isSpeaking) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = when {
                                    loopState.phase == AgentLoopPhase.WAITING_CONFIRMATION ->
                                        MaterialTheme.colorScheme.error
                                    voiceState.isListening ->
                                        MaterialTheme.colorScheme.tertiaryContainer
                                    else ->
                                        MaterialTheme.colorScheme.primaryContainer
                                }
                            ) {
                                Text(
                                    text = when {
                                        loopState.phase == AgentLoopPhase.WAITING_CONFIRMATION -> "APPROVE?"
                                        voiceState.activeToolName != null -> "ACTION"
                                        voiceState.isSpeaking -> "SPEAKING"
                                        voiceState.isLiveSessionActive -> "LIVE"
                                        voiceState.isListening -> "MIC..."
                                        else -> "${loopState.currentStep}/${loopState.maxSteps}"
                                    },
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }

            OverlayPanelMode.LONG_PRESS_MENU -> {
                Card(
                    modifier = Modifier.width(210.dp),
                    elevation = CardDefaults.cardElevation(defaultElevation = 8.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            TamagotchiCharacter(
                                params = renderParams,
                                modifier = Modifier.size(44.dp)
                            )
                            Column {
                                Text(
                                    text = "PetAgent",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "Mood ${petStats.mood}% • Energy ${petStats.energy}%",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        FilledTonalButton(
                            onClick = onOpenMainApp,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Open Main App")
                        }
                        OutlinedButton(
                            onClick = onHideOverlay,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Hide Pet")
                        }
                        TextButton(
                            onClick = onCollapse,
                            modifier = Modifier.align(Alignment.End)
                        ) {
                            Text("Close")
                        }
                    }
                }
            }

            OverlayPanelMode.EXPANDED_PANEL -> {
                Card(
                    modifier = Modifier.width(308.dp),
                    elevation = CardDefaults.cardElevation(defaultElevation = 10.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        // Header: character + expression + current mode badge + collapse
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                TamagotchiCharacter(
                                    params = renderParams,
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clickable { onBlobTap() }
                                )
                                Column {
                                    Text(
                                        text = "${voiceState.currentModeLabel} • ${expression.label}",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${AvatarStateMapper.moodLabel(petStats)} • M:${petStats.mood}% E:${petStats.energy}%",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            TextButton(onClick = onCollapse) {
                                Text("Min")
                            }
                        }

                        // Visible voice / TTS error banner
                        if (!voiceState.voiceError.isNullOrBlank()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(MaterialTheme.colorScheme.errorContainer)
                                    .padding(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = voiceState.voiceError,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                                if (!hasMicPermission) {
                                    FilledTonalButton(onClick = onGrantMicPermission) {
                                        Text("Grant Mic in App")
                                    }
                                }
                            }
                        }

                        // Live connection / Listening banner
                        if (voiceState.isLiveSessionActive ||
                            voiceState.isListening ||
                            voiceState.livePhase == LiveSessionPhase.CONNECTING ||
                            voiceState.livePhase == LiveSessionPhase.RECONNECTING
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(MaterialTheme.colorScheme.primaryContainer)
                                    .padding(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = when {
                                        voiceState.activeToolName != null ->
                                            "Running tool: ${voiceState.activeToolName}"
                                        voiceState.isLiveSessionActive ->
                                            "Gemini Live: ${voiceState.livePhase.label}"
                                        else ->
                                            voiceState.livePhase.label
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                                if (voiceState.isLiveSessionActive && !voiceState.isMicMuted) {
                                    LinearProgressIndicator(
                                        progress = { voiceState.micAudioLevel.coerceIn(0.02f, 1f) },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(4.dp)
                                            .clip(RoundedCornerShape(2.dp))
                                    )
                                }
                                if (voiceState.partialTranscript.isNotBlank()) {
                                    Text(
                                        text = "\"${voiceState.partialTranscript}\"",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                }
                            }
                        }

                        // 3-second cancel countdown for recognized spoken task
                        val pendingSpoken = voiceState.pendingSpokenTask
                        if (pendingSpoken != null) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(MaterialTheme.colorScheme.secondaryContainer)
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = "Task recognized • Starting in ${pendingSpoken.secondsRemaining}s",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                                Text(
                                    text = "Goal: ${pendingSpoken.goal}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                                OutlinedButton(
                                    onClick = onCancelPendingSpokenTask,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Cancel Task")
                                }
                            }
                        }

                        // Scrollable recent conversation transcript
                        if (voiceState.transcriptHistory.isNotEmpty()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 108.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                                    .padding(8.dp)
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                voiceState.transcriptHistory.takeLast(6).forEach { msg ->
                                    val prefix = if (msg.isUser) {
                                        "You"
                                    } else {
                                        msg.modeLabel?.let { "Pet [$it]" } ?: "Pet"
                                    }
                                    Text(
                                        text = "$prefix: ${msg.text}",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = if (msg.isUser) FontWeight.Medium else FontWeight.Normal
                                    )
                                }
                            }
                        }

                        val pending = loopState.pendingConfirmation
                        if (pending != null) {
                            // Confirmation prompt (manual Approve tap only; never voice-approved)
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(MaterialTheme.colorScheme.tertiaryContainer)
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = buildString {
                                        append("Approval Needed (Step ${pending.stepNumber})")
                                        if (confirmationSecondsRemaining != null) {
                                            append(" • ${confirmationSecondsRemaining}s")
                                        }
                                    },
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer
                                )
                                if (pending.screenContext.isNotBlank()) {
                                    Text(
                                        text = pending.screenContext,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    text = "Action: ${pending.actionSummary}",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer
                                )
                                Text(
                                    text = pending.reason,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Button(
                                        onClick = onApproveConfirmation,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Approve")
                                    }
                                    OutlinedButton(
                                        onClick = onDenyConfirmation,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Deny")
                                    }
                                }
                            }
                        } else if (loopState.isRunning) {
                            Text(
                                text = "Step ${loopState.currentStep}/${loopState.maxSteps}: ${loopState.statusMessage}",
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FilledTonalButton(
                                    onClick = onMicTap,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(if (voiceState.isListening) "Cancel Mic" else "Mic")
                                }
                                Button(
                                    onClick = onStopTask,
                                    modifier = Modifier
                                        .weight(1.4f)
                                        .height(44.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.error,
                                        contentColor = MaterialTheme.colorScheme.onError
                                    )
                                ) {
                                    Text(
                                        text = "STOP AGENT",
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        } else {
                            // Idle / chat / finished panel: Mic + goal box + Start
                            if (loopState.statusMessage.isNotBlank() &&
                                loopState.phase != AgentLoopPhase.IDLE &&
                                voiceState.transcriptHistory.isEmpty()
                            ) {
                                Text(
                                    text = loopState.statusMessage,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            OutlinedTextField(
                                value = goalText,
                                onValueChange = { goalText = it },
                                label = { Text("Goal for PetAgent") },
                                placeholder = { Text("Type a task or tap Mic to talk") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                FilledTonalButton(
                                    onClick = if (hasMicPermission) onMicTap else onGrantMicPermission,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(
                                        when {
                                            !hasMicPermission -> "Grant Mic"
                                            voiceState.isLiveSessionActive -> "End Live"
                                            voiceState.livePhase == LiveSessionPhase.CONNECTING -> "Cancel"
                                            voiceState.isListening -> "Cancel"
                                            else -> "Live Mic"
                                        }
                                    )
                                }
                                Button(
                                    onClick = {
                                        val clean = goalText.trim()
                                        if (clean.isNotEmpty()) {
                                            onStartGoal(clean)
                                        }
                                    },
                                    enabled = goalText.isNotBlank() && pendingSpoken == null,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Start")
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (voiceState.isSpeaking) {
                                    TextButton(onClick = onStopSpeaking) {
                                        Text("Mute Speech")
                                    }
                                } else {
                                    TextButton(onClick = onOpenMainApp) {
                                        Text("Main App")
                                    }
                                }
                                TextButton(onClick = onHideOverlay) {
                                    Text("Hide Pet")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun DraggableAvatarBlob(
    onTap: () -> Unit,
    onLongPress: () -> Unit,
    onDragStart: () -> Unit,
    onDragBy: (dx: Float, dy: Float) -> Unit,
    onDragEnd: () -> Unit,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val slopPx = remember(context, density) {
        maxOf(
            ViewConfiguration.get(context).scaledTouchSlop.toFloat(),
            10f * density
        )
    }
    val longPressTimeoutMs = remember { ViewConfiguration.getLongPressTimeout().toLong() }
    val handler = remember { Handler(Looper.getMainLooper()) }

    val state = remember {
        object {
            var downRawX = 0f
            var downRawY = 0f
            var lastRawX = 0f
            var lastRawY = 0f
            var isDragging = false
            var longPressTriggered = false
            var longPressRunnable: Runnable? = null
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            state.longPressRunnable?.let { handler.removeCallbacks(it) }
        }
    }

    Box(
        modifier = Modifier
            .pointerInteropFilter { event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        state.downRawX = event.rawX
                        state.downRawY = event.rawY
                        state.lastRawX = event.rawX
                        state.lastRawY = event.rawY
                        state.isDragging = false
                        state.longPressTriggered = false

                        state.longPressRunnable?.let { handler.removeCallbacks(it) }
                        val runnable = Runnable {
                            if (!state.isDragging) {
                                state.longPressTriggered = true
                                onLongPress()
                            }
                        }
                        state.longPressRunnable = runnable
                        handler.postDelayed(runnable, longPressTimeoutMs)
                        true
                    }

                    MotionEvent.ACTION_MOVE -> {
                        val totalDist = hypot(
                            (event.rawX - state.downRawX).toDouble(),
                            (event.rawY - state.downRawY).toDouble()
                        ).toFloat()

                        if (!state.isDragging && !state.longPressTriggered && totalDist > slopPx) {
                            state.longPressRunnable?.let { handler.removeCallbacks(it) }
                            state.isDragging = true
                            onDragStart()
                        }

                        if (state.isDragging) {
                            val dx = event.rawX - state.lastRawX
                            val dy = event.rawY - state.lastRawY
                            state.lastRawX = event.rawX
                            state.lastRawY = event.rawY
                            onDragBy(dx, dy)
                        }
                        true
                    }

                    MotionEvent.ACTION_UP -> {
                        state.longPressRunnable?.let { handler.removeCallbacks(it) }
                        if (state.isDragging) {
                            state.isDragging = false
                            onDragEnd()
                        } else if (!state.longPressTriggered) {
                            onTap()
                        }
                        true
                    }

                    MotionEvent.ACTION_CANCEL -> {
                        state.longPressRunnable?.let { handler.removeCallbacks(it) }
                        if (state.isDragging) {
                            state.isDragging = false
                            onDragEnd()
                        }
                        true
                    }

                    else -> false
                }
            }
    ) {
        content()
    }
}
