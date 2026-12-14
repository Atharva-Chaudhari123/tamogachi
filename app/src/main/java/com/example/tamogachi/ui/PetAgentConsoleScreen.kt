package com.example.tamogachi.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.tamogachi.agent.AgentRuntime
import com.example.tamogachi.agent.model.AgentLogEntry
import com.example.tamogachi.agent.model.ScreenSnapshot
import com.example.tamogachi.ui.theme.TamogachiTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PetAgentConsoleScreen() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val isConnected by AgentRuntime.isServiceConnected.collectAsState()
    val snapshot by AgentRuntime.lastSnapshot.collectAsState()
    val logs by AgentRuntime.logs.collectAsState()

    var isEnabledInSettings by remember {
        mutableStateOf(AgentRuntime.isServiceEnabledInSystem(context))
    }

    // Refresh system settings state whenever user returns from Settings -> Accessibility.
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                isEnabledInSettings = AgentRuntime.isServiceEnabledInSystem(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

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

    // Local sandbox inputs so you can test click/type/password redaction in-app too.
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
                            text = "Stage 1: Perception & Action Foundation",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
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
            ServiceStatusCard(
                isConnected = isConnected,
                isEnabledInSettings = isEnabledInSettings,
                countdownSeconds = countdownSeconds,
                countdownLabel = countdownLabel,
                onOpenSettings = ::openAccessibilitySettings,
                onCancelCountdown = {
                    activeTimerJob?.cancel()
                    countdownSeconds = 0
                    countdownLabel = ""
                }
            )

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
                            Text(
                                text = "5s delay",
                                style = MaterialTheme.typography.labelMedium
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Switch(
                                checked = delayActionsFiveSeconds,
                                onCheckedChange = { delayActionsFiveSeconds = it }
                            )
                        }
                    }

                    // System navigation
                    Text("System Navigation", style = MaterialTheme.typography.labelLarge)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = { launchWithOptionalDelay("Back") { AgentRuntime.performBack() } },
                            modifier = Modifier.weight(1f)
                        ) { Text("Back") }
                        FilledTonalButton(
                            onClick = { launchWithOptionalDelay("Home") { AgentRuntime.performHome() } },
                            modifier = Modifier.weight(1f)
                        ) { Text("Home") }
                        FilledTonalButton(
                            onClick = { launchWithOptionalDelay("Recents") { AgentRuntime.performRecents() } },
                            modifier = Modifier.weight(1f)
                        ) { Text("Recents") }
                    }

                    HorizontalDivider()

                    // Click element by compact index
                    Text("Click Element by Compact Index", style = MaterialTheme.typography.labelLarge)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = elementIndexInput,
                            onValueChange = { elementIndexInput = it },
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
                                    launchWithOptionalDelay("Click #$idx") {
                                        AgentRuntime.clickElementByIndex(idx)
                                    }
                                }
                            }
                        ) { Text("Click Index") }
                    }

                    HorizontalDivider()

                    // Scroll
                    Text("Scroll Active Window", style = MaterialTheme.typography.labelLarge)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilledTonalButton(
                            onClick = {
                                launchWithOptionalDelay("Scroll Forward") {
                                    AgentRuntime.scrollForward()
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("Scroll Forward") }
                        FilledTonalButton(
                            onClick = {
                                launchWithOptionalDelay("Scroll Backward") {
                                    AgentRuntime.scrollBackward()
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("Scroll Backward") }
                    }

                    HorizontalDivider()

                    // Tap coordinates
                    Text("Tap Coordinates (px)", style = MaterialTheme.typography.labelLarge)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = tapXInput,
                            onValueChange = { tapXInput = it },
                            label = { Text("X") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = tapYInput,
                            onValueChange = { tapYInput = it },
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
                                    launchWithOptionalDelay("Tap ($x,$y)") {
                                        AgentRuntime.tapAt(x, y)
                                    }
                                }
                            }
                        ) { Text("Tap") }
                    }

                    HorizontalDivider()

                    // Swipe gesture
                    Text("Swipe Gesture (px)", style = MaterialTheme.typography.labelLarge)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = swipeStartXInput,
                            onValueChange = { swipeStartXInput = it },
                            label = { Text("Start X") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = swipeStartYInput,
                            onValueChange = { swipeStartYInput = it },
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
                            onValueChange = { swipeEndXInput = it },
                            label = { Text("End X") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = swipeEndYInput,
                            onValueChange = { swipeEndYInput = it },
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
                                    launchWithOptionalDelay("Swipe") {
                                        AgentRuntime.swipe(sx, sy, ex, ey)
                                    }
                                }
                            }
                        ) { Text("Swipe") }
                    }

                    HorizontalDivider()

                    // Type text into focused field
                    Text("Type into Focused Field", style = MaterialTheme.typography.labelLarge)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = textToTypeInput,
                            onValueChange = { textToTypeInput = it },
                            label = { Text("Text") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = {
                                val text = textToTypeInput
                                launchWithOptionalDelay("Type Text") {
                                    AgentRuntime.typeText(text)
                                }
                            }
                        ) { Text("Type") }
                    }

                    HorizontalDivider()

                    // Open app by package name
                    Text("Open App by Package Name", style = MaterialTheme.typography.labelLarge)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = packageNameInput,
                            onValueChange = { packageNameInput = it },
                            label = { Text("Package Name") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = {
                                val pkg = packageNameInput
                                launchWithOptionalDelay("Open App") {
                                    AgentRuntime.openApp(pkg)
                                }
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
                            OutlinedButton(
                                onClick = { packageNameInput = pkg }
                            ) {
                                Text(label, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }

            // Local sandbox targets for quick single-device verification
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
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilledTonalButton(onClick = { sandboxClicks++ }) {
                            Text("Sandbox Target (clicks: $sandboxClicks)")
                        }
                    }
                    OutlinedTextField(
                        value = sandboxText,
                        onValueChange = { sandboxText = it },
                        label = { Text("Sandbox Input (focus me, then tap Type)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = sandboxPassword,
                        onValueChange = { sandboxPassword = it },
                        label = { Text("Password Field (verify redacted in dump)") },
                        singleLine = true,
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            // In-app log viewer
            LogPanelCard(
                logs = logs,
                onClear = { AgentRuntime.clearLogs() }
            )
        }
    }
}

@Composable
private fun ServiceStatusCard(
    isConnected: Boolean,
    isEnabledInSettings: Boolean,
    countdownSeconds: Int,
    countdownLabel: String,
    onOpenSettings: () -> Unit,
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
            val statusDetail = when {
                isConnected -> "PetAgent can inspect active windows and dispatch gestures."
                isEnabledInSettings -> "Enabled in system settings; waiting for Android to bind."
                else -> "Turn on 'PetAgent Accessibility' in Settings -> Accessibility -> Installed apps."
            }
            Text(text = statusDetail, style = MaterialTheme.typography.bodySmall)

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onOpenSettings) {
                    Text("Accessibility Settings")
                }
                if (countdownSeconds > 0) {
                    OutlinedButton(onClick = onCancelCountdown) {
                        Text("$countdownLabel in ${countdownSeconds}s (Cancel)")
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
                snapshot == null -> "No screen captured yet. Tap 'Dump Now' or 'Dump in 5s' and switch apps."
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

@Preview(showBackground = true)
@Composable
private fun PetAgentConsolePreview() {
    TamogachiTheme {
        PetAgentConsoleScreen()
    }
}
