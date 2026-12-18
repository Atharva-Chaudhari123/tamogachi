package com.example.tamogachi.overlay

import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.tamogachi.agent.loop.AgentLoopPhase
import com.example.tamogachi.agent.loop.AgentLoopState
import com.example.tamogachi.agent.pet.PetStats
import com.example.tamogachi.agent.voice.LiveSessionPhase
import com.example.tamogachi.agent.voice.VoiceUiState
import com.example.tamogachi.avatar.AvatarExpression
import com.example.tamogachi.avatar.AvatarRenderParams
import com.example.tamogachi.avatar.TamagotchiCharacter
import com.example.tamogachi.avatar.rememberAvatarRenderParams
import com.example.tamogachi.ui.theme.TamogachiTheme
import kotlinx.coroutines.delay
import kotlin.math.hypot
import kotlin.time.Duration.Companion.seconds

enum class OverlayPanelMode {
    COLLAPSED,
    BLINDS,
    EXPANDED_PANEL,
    LONG_PRESS_MENU
}

/**
 * Floating Tamagotchi overlay UI:
 * - Bubble Mode (`COLLAPSED`): single tap starts/stops Gemini Live; long-press opens compact menu.
 * - Ambient Blinds Mode (`BLINDS`): full-screen pitch-black Alexa/Tamagotchi desk display with large face.
 * - Safety confirmations auto-expand an explicit physical Approve / Deny card over any app.
 */
@Composable
fun FloatingOverlayContent(
    panelMode: OverlayPanelMode,
    expression: AvatarExpression,
    loopState: AgentLoopState,
    voiceState: VoiceUiState,
    petAnimationRequest: com.example.tamogachi.avatar.PetAnimationRequest? = null,
    petStats: PetStats,
    hasMicPermission: Boolean,
    confirmationSecondsRemaining: Int?,
    blindsMenuOpen: Boolean = false,
    dragVelocityX: Float = 0f,
    dragVelocityY: Float = 0f,
    edgeSnapPulse: Int = 0,
    tapCountPulse: Int = 0,
    tapEscalationCount: Int = 0,
    onIdleQuirkStarted: ((com.example.tamogachi.avatar.IdleQuirk) -> Unit)? = null,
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
    onToggleScreenShare: () -> Unit = {},
    onEnterBlinds: () -> Unit = {},
    onExitBlinds: () -> Unit = {},
    onDismissBlindsMenu: () -> Unit = {},
    onRefresh: () -> Unit = {},
    onCollapse: () -> Unit,
    onHideOverlay: () -> Unit,
    onOpenMainApp: () -> Unit
) {
    // Keep unused companion parameters referenced cleanly if callers supply them
    @Suppress("UNUSED_EXPRESSION")
    onStartGoal
    @Suppress("UNUSED_EXPRESSION")
    onCancelPendingSpokenTask

    TamogachiTheme {
        val renderParams = rememberAvatarRenderParams(
            expression = expression,
            petStats = petStats,
            taskGoal = loopState.goal,
            taskActive = loopState.isRunning,
            animationRequest = petAnimationRequest,
            speechWordPulse = voiceState.speechWordPulse,
            speechAudioLevel = voiceState.speechAudioLevel,
            dragVelocityX = dragVelocityX,
            dragVelocityY = dragVelocityY,
            edgeSnapPulse = edgeSnapPulse,
            tapCountPulse = tapCountPulse,
            tapEscalationCount = tapEscalationCount,
            onIdleQuirkStarted = onIdleQuirkStarted
        )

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
                            modifier = Modifier.size(82.dp)
                        )
                        val showBadge = loopState.isRunning ||
                            voiceState.isLiveSessionActive ||
                            voiceState.isScreenSharing ||
                            voiceState.livePhase == LiveSessionPhase.CONNECTING ||
                            voiceState.livePhase == LiveSessionPhase.RECONNECTING ||
                            voiceState.livePhase == LiveSessionPhase.ERROR ||
                            voiceState.isSpeaking
                        if (showBadge) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = when {
                                    loopState.phase == AgentLoopPhase.WAITING_CONFIRMATION ->
                                        MaterialTheme.colorScheme.error
                                    voiceState.livePhase == LiveSessionPhase.ERROR ->
                                        MaterialTheme.colorScheme.errorContainer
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
                                        voiceState.livePhase == LiveSessionPhase.CONNECTING -> "CONNECTING"
                                        voiceState.livePhase == LiveSessionPhase.RECONNECTING -> "RETRY..."
                                        voiceState.livePhase == LiveSessionPhase.ERROR -> "TAP RETRY"
                                        voiceState.isLiveSessionActive && voiceState.isScreenSharing -> "LIVE+EYE"
                                        voiceState.isScreenSharing -> "VISION"
                                        voiceState.isLiveSessionActive && voiceState.livePhase == LiveSessionPhase.THINKING -> "THINKING"
                                        voiceState.isLiveSessionActive -> "LIVE"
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

            OverlayPanelMode.BLINDS -> {
                AmbientBlindsSurface(
                    expression = expression,
                    renderParams = renderParams,
                    voiceState = voiceState,
                    petStats = petStats,
                    hasMicPermission = hasMicPermission,
                    blindsMenuOpen = blindsMenuOpen,
                    onTapScreen = onBlobTap,
                    onLongPressScreen = onBlobLongPress,
                    onGrantMicPermission = onGrantMicPermission,
                    onExitBlinds = onExitBlinds,
                    onDismissMenu = onDismissBlindsMenu,
                    onRefresh = onRefresh,
                    onOpenMainApp = onOpenMainApp,
                    onHideOverlay = onHideOverlay
                )
            }

            OverlayPanelMode.LONG_PRESS_MENU -> {
                Card(
                    modifier = Modifier.width(224.dp),
                    shape = RoundedCornerShape(20.dp),
                    elevation = CardDefaults.cardElevation(defaultElevation = 10.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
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

                        if (voiceState.isLiveSessionActive && !voiceState.isMicMuted) {
                            LinearProgressIndicator(
                                progress = { voiceState.micAudioLevel.coerceIn(0.02f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(2.dp))
                            )
                        }

                        if (!hasMicPermission) {
                            FilledTonalButton(
                                onClick = onGrantMicPermission,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Grant Mic")
                            }
                        }

                        if (loopState.isRunning) {
                            Button(
                                onClick = onStopTask,
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = MaterialTheme.colorScheme.onError
                                )
                            ) {
                                Text("STOP AGENT", fontWeight = FontWeight.Bold)
                            }
                        }

                        if (voiceState.isScreenSharing) {
                            OutlinedButton(
                                onClick = onToggleScreenShare,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Stop Screen Share")
                            }
                        }

                        FilledTonalButton(
                            onClick = onEnterBlinds,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Put Blinds (Desk Mode)")
                        }
                        FilledTonalButton(
                            onClick = onRefresh,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Refresh")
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
                // Dedicated confirmation prompt when a sensitive action awaits physical approval.
                Card(
                    modifier = Modifier.width(300.dp),
                    shape = RoundedCornerShape(20.dp),
                    elevation = CardDefaults.cardElevation(defaultElevation = 10.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val pending = loopState.pendingConfirmation
                        if (pending != null) {
                            Text(
                                text = buildString {
                                    append("Approval Needed")
                                    if (confirmationSecondsRemaining != null) {
                                        append(" • ${confirmationSecondsRemaining}s")
                                    }
                                },
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            if (pending.screenContext.isNotBlank()) {
                                Text(
                                    text = pending.screenContext,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                text = pending.actionSummary,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = pending.reason,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "Say your Approval PIN (if set) or tap Approve.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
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
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if (voiceState.isLiveSessionActive) {
                                        "Gemini Live: ${voiceState.livePhase.label}"
                                    } else {
                                        "PetAgent"
                                    },
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold
                                )
                                TextButton(onClick = onCollapse) { Text("Close") }
                            }
                            if (voiceState.isSpeaking) {
                                FilledTonalButton(
                                    onClick = onStopSpeaking,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Interrupt Speech")
                                }
                            } else {
                                FilledTonalButton(
                                    onClick = onMicTap,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(if (voiceState.isLiveSessionActive) "End Live" else "Start Live")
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
    val touchSlop = remember(context) { ViewConfiguration.get(context).scaledTouchSlop.toFloat() }
    val longPressTimeoutMs = remember { ViewConfiguration.getLongPressTimeout().toLong() }
    val handler = remember { Handler(Looper.getMainLooper()) }

    val state = remember {
        object {
            var downRawX = 0f
            var downRawY = 0f
            var lastRawX = 0f
            var lastRawY = 0f
            var dragging = false
            var longPressed = false
            var longPressRunnable: Runnable? = null
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            state.longPressRunnable?.let { handler.removeCallbacks(it) }
        }
    }

    Box(
        modifier = Modifier.pointerInteropFilter { event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    state.downRawX = event.rawX
                    state.downRawY = event.rawY
                    state.lastRawX = event.rawX
                    state.lastRawY = event.rawY
                    state.dragging = false
                    state.longPressed = false

                    state.longPressRunnable?.let { handler.removeCallbacks(it) }
                    val runnable = Runnable {
                        if (!state.dragging) {
                            state.longPressed = true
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

                    if (!state.dragging && !state.longPressed && totalDist > touchSlop) {
                        state.dragging = true
                        state.longPressRunnable?.let { handler.removeCallbacks(it) }
                        onDragStart()
                    }
                    if (state.dragging) {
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
                    when {
                        state.dragging -> onDragEnd()
                        !state.longPressed -> onTap()
                    }
                    state.dragging = false
                    true
                }

                MotionEvent.ACTION_CANCEL -> {
                    state.longPressRunnable?.let { handler.removeCallbacks(it) }
                    if (state.dragging) {
                        onDragEnd()
                    }
                    state.dragging = false
                    true
                }

                else -> false
            }
        }
    ) {
        content()
    }
}

@Composable
fun AmbientBlindsSurface(
    expression: AvatarExpression,
    renderParams: AvatarRenderParams,
    voiceState: VoiceUiState,
    petStats: PetStats,
    hasMicPermission: Boolean,
    blindsMenuOpen: Boolean,
    onTapScreen: () -> Unit,
    onLongPressScreen: () -> Unit,
    onGrantMicPermission: () -> Unit,
    onExitBlinds: () -> Unit,
    onDismissMenu: () -> Unit,
    onRefresh: () -> Unit,
    onOpenMainApp: () -> Unit,
    onHideOverlay: () -> Unit
) {
    // Gentle OLED burn-in drift over time while resting on desk
    var shiftStep by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30.seconds)
            shiftStep = (shiftStep + 1) % 4
        }
    }
    val driftX = when (shiftStep) {
        1 -> 4.dp
        2 -> 0.dp
        3 -> (-4).dp
        else -> 0.dp
    }
    val driftY = when (shiftStep) {
        0 -> 0.dp
        1 -> (-4).dp
        2 -> 4.dp
        else -> 0.dp
    }

    val auraColor = when {
        voiceState.isSpeaking -> Color(0xFF8BE9FD).copy(alpha = 0.22f)
        voiceState.isListening -> Color(0xFF50FA7B).copy(alpha = 0.20f)
        voiceState.livePhase == LiveSessionPhase.CONNECTING ||
            voiceState.livePhase == LiveSessionPhase.THINKING ||
            voiceState.livePhase == LiveSessionPhase.RECONNECTING -> Color(0xFFBD93F9).copy(alpha = 0.22f)
        voiceState.livePhase == LiveSessionPhase.ERROR -> Color(0xFFFF5555).copy(alpha = 0.20f)
        else -> Color.Transparent
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { onTapScreen() },
                    onLongPress = { onLongPressScreen() }
                )
            }
            .padding(horizontal = 24.dp, vertical = 24.dp)
    ) {
        // Large central animated Tamagotchi face floating on pure pitch-black OLED
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .offset(x = driftX, y = driftY),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(284.dp)
                    .background(
                        brush = Brush.radialGradient(
                            colors = listOf(auraColor, Color.Transparent)
                        ),
                        shape = CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                TamagotchiCharacter(
                    params = renderParams,
                    modifier = Modifier.size(240.dp)
                )
            }

            val showStatusPill = !hasMicPermission ||
                voiceState.isLiveSessionActive ||
                voiceState.livePhase == LiveSessionPhase.CONNECTING ||
                voiceState.livePhase == LiveSessionPhase.RECONNECTING ||
                voiceState.livePhase == LiveSessionPhase.ERROR ||
                voiceState.isSpeaking

            if (showStatusPill) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFF141720)
                ) {
                    Text(
                        text = when {
                            !hasMicPermission -> "Mic Permission Needed (Hold screen)"
                            voiceState.activeToolName != null -> "Action: ${voiceState.activeToolName}"
                            voiceState.isSpeaking -> "Speaking • Tap to interrupt"
                            voiceState.livePhase == LiveSessionPhase.CONNECTING -> "Connecting..."
                            voiceState.livePhase == LiveSessionPhase.RECONNECTING -> "Reconnecting..."
                            voiceState.livePhase == LiveSessionPhase.ERROR -> "Live Error • Tap to Retry"
                            voiceState.livePhase == LiveSessionPhase.THINKING -> "Thinking..."
                            voiceState.isLiveSessionActive && voiceState.isMicMuted -> "Muted • Tap to Resume"
                            else -> "Listening..."
                        },
                        color = Color.White.copy(alpha = 0.86f),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                    )
                }
            } else {
                Text(
                    text = if (expression == AvatarExpression.SLEEPING) "Zzz" else "Tap to talk",
                    color = Color.White.copy(alpha = 0.22f),
                    style = MaterialTheme.typography.labelMedium
                )
            }

            if (voiceState.isLiveSessionActive && !voiceState.isMicMuted) {
                LinearProgressIndicator(
                    progress = { voiceState.micAudioLevel.coerceIn(0.03f, 1f) },
                    modifier = Modifier
                        .width(170.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp)),
                    color = Color(0xFF8BE9FD),
                    trackColor = Color(0xFF1A1D26)
                )
            }

            val latestLine = voiceState.transcriptHistory.lastOrNull()?.text?.takeIf { it.isNotBlank() }
            if (latestLine != null && voiceState.isLiveSessionActive) {
                Text(
                    text = latestLine,
                    color = Color.White.copy(alpha = 0.58f),
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
            }
        }

        // Compact dark action menu on long-press while keeping blinds screen black
        if (blindsMenuOpen) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.72f)),
                contentAlignment = Alignment.Center
            ) {
                Card(
                    modifier = Modifier.width(248.dp),
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF1A1D26))
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Desk Blinds",
                            style = MaterialTheme.typography.titleSmall,
                            color = Color.White,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Mood ${petStats.mood}% • Energy ${petStats.energy}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.62f)
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        if (!hasMicPermission) {
                            Button(
                                onClick = onGrantMicPermission,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Grant Microphone")
                            }
                        }
                        Button(
                            onClick = onExitBlinds,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Switch to Bubble")
                        }
                        FilledTonalButton(
                            onClick = onRefresh,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Refresh Pet")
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
                            onClick = onDismissMenu,
                            modifier = Modifier.align(Alignment.End)
                        ) {
                            Text("Close")
                        }
                    }
                }
            }
        }
    }
}
