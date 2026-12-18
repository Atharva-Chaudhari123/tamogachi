package com.example.tamogachi.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.tamogachi.agent.AgentRuntime
import com.example.tamogachi.agent.config.AgentSettings
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AgentSettingsScreen(
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val settings by AgentRuntime.settings.collectAsState()

    var apiKeyInput by remember { mutableStateOf("") }
    var approvalPinInput by remember { mutableStateOf("") }
    var hasNotificationAccess by remember {
        mutableStateOf(AgentRuntime.isNotificationAccessEnabled(context))
    }
    var modelNameInput by remember(settings.modelName) { mutableStateOf(settings.modelName) }
    var liveModelNameInput by remember(settings.liveModelName) { mutableStateOf(settings.liveModelName) }
    var liveVoiceName by remember(settings.liveVoiceName) { mutableStateOf(settings.liveVoiceName) }
    var liveAutoReconnect by remember(settings.liveAutoReconnect) {
        mutableStateOf(settings.liveAutoReconnect)
    }
    var liveScreenShareAutoStart by remember(settings.liveScreenShareAutoStart) {
        mutableStateOf(settings.liveScreenShareAutoStart)
    }
    var maxStepsInput by remember(settings.maxSteps) { mutableStateOf(settings.maxSteps.toString()) }
    var confirmTimeoutInput by remember(settings.confirmationTimeoutSeconds) {
        mutableStateOf(settings.confirmationTimeoutSeconds.toString())
    }
    var sendScreenshots by remember(settings.sendScreenshots) { mutableStateOf(settings.sendScreenshots) }
    var voiceOutputEnabled by remember(settings.voiceOutputEnabled) {
        mutableStateOf(settings.voiceOutputEnabled)
    }
    var speechSpeed by remember(settings.speechSpeed) { mutableFloatStateOf(settings.speechSpeed) }
    var recognitionLanguage by remember(settings.recognitionLanguage) {
        mutableStateOf(settings.recognitionLanguage)
    }
    var spokenTaskUpdates by remember(settings.spokenTaskUpdates) {
        mutableStateOf(settings.spokenTaskUpdates)
    }
    var conversationMemoryEnabled by remember(settings.conversationMemoryEnabled) {
        mutableStateOf(settings.conversationMemoryEnabled)
    }
    var autoBlindsEnabled by remember(settings.autoBlindsEnabled) {
        mutableStateOf(settings.autoBlindsEnabled)
    }
    var autoBlindsTimeoutInput by remember(settings.autoBlindsTimeoutSeconds) {
        mutableStateOf(settings.autoBlindsTimeoutSeconds.toString())
    }
    var lockCompanionEnabled by remember(settings.lockScreenCompanionEnabled) {
        mutableStateOf(settings.lockScreenCompanionEnabled)
    }
    var lockActivityFallback by remember(settings.lockScreenActivityFallbackEnabled) {
        mutableStateOf(settings.lockScreenActivityFallbackEnabled)
    }
    var petSfxEnabled by remember(settings.petSfxEnabled) { mutableStateOf(settings.petSfxEnabled) }
    var petSfxVolume by remember(settings.petSfxVolume) { mutableFloatStateOf(settings.petSfxVolume) }
    var lockScreenSoundEnabled by remember(settings.lockScreenSoundEnabled) {
        mutableStateOf(settings.lockScreenSoundEnabled)
    }
    var statusBanner by remember { mutableStateOf<String?>(null) }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasNotificationAccess = AgentRuntime.isNotificationAccessEnabled(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var hasNotificationPermission by remember {
        mutableStateOf(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
        )
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasNotificationPermission = granted
        statusBanner = if (granted) {
            "Notifications allowed: Stop button will appear in the shade."
        } else {
            "Notification permission denied: in-app STOP still works, shade Stop hidden."
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Agent Settings",
                        fontWeight = FontWeight.SemiBold
                    )
                },
                navigationIcon = {
                    TextButton(onClick = onBack) {
                        Text("Back")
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
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (!statusBanner.isNullOrBlank()) {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    )
                ) {
                    Text(
                        text = statusBanner.orEmpty(),
                        modifier = Modifier.padding(12.dp),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            // API Key Card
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
                        text = "Gemini API Key",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (settings.hasApiKey) {
                            "Status: Key saved (encrypted with AndroidKeyStore AES-256-GCM)."
                        } else {
                            "Status: Not set. Paste your Google AI Studio Gemini API key below."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (settings.hasApiKey) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.error
                        }
                    )
                    OutlinedTextField(
                        value = apiKeyInput,
                        onValueChange = { apiKeyInput = it },
                        label = { Text("Paste Gemini API Key") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                val trimmed = apiKeyInput.trim()
                                if (trimmed.isEmpty()) {
                                    statusBanner = "Paste a non-empty API key first."
                                } else {
                                    AgentRuntime.saveApiKey(trimmed)
                                    apiKeyInput = ""
                                    statusBanner = "API key encrypted and saved."
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Save Key")
                        }
                        if (settings.hasApiKey) {
                            OutlinedButton(
                                onClick = {
                                    AgentRuntime.clearApiKey()
                                    statusBanner = "Stored API key cleared."
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Clear Key")
                            }
                        }
                    }
                }
            }

            // Encrypted Approval PIN Card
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
                        text = "Voice Approval PIN",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (settings.hasApprovalPin) {
                            "Status: Approval PIN saved (encrypted with AndroidKeyStore AES-256-GCM). Speak your PIN or tap Approve for sensitive actions."
                        } else {
                            "Status: Not set. Set a 4–8 digit PIN so PetAgent asks you verbally instead of requiring a screen tap."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (settings.hasApprovalPin) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                    OutlinedTextField(
                        value = approvalPinInput,
                        onValueChange = { approvalPinInput = it.filter(Char::isDigit).take(12) },
                        label = { Text("Enter 4–8 digit Approval PIN") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                val trimmed = approvalPinInput.trim()
                                if (trimmed.length < 4) {
                                    statusBanner = "Enter at least 4 digits for the Approval PIN."
                                } else {
                                    AgentRuntime.saveApprovalPin(trimmed)
                                    approvalPinInput = ""
                                    statusBanner = "Approval PIN encrypted and saved."
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Save PIN")
                        }
                        if (settings.hasApprovalPin) {
                            OutlinedButton(
                                onClick = {
                                    AgentRuntime.clearApprovalPin()
                                    statusBanner = "Stored Approval PIN cleared."
                                },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Clear PIN")
                            }
                        }
                    }
                }
            }

            // Model & Loop Settings Card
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
                        text = "Model & Loop Limits",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    OutlinedTextField(
                        value = modelNameInput,
                        onValueChange = { modelNameInput = it },
                        label = { Text("Gemini Model ID") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        listOf(
                            "gemini-3.8-flash",
                            "gemini-flash-latest",
                            "gemini-3.5-flash-lite"
                        ).forEach { preset ->
                            OutlinedButton(onClick = { modelNameInput = preset }) {
                                Text(preset, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }

                    OutlinedTextField(
                        value = maxStepsInput,
                        onValueChange = { maxStepsInput = it },
                        label = { Text("Max steps per task (${AgentSettings.MIN_STEPS}–${AgentSettings.MAX_STEPS_CAP})") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = confirmTimeoutInput,
                        onValueChange = { confirmTimeoutInput = it },
                        label = {
                            Text(
                                "Confirmation timeout (sec, ${AgentSettings.MIN_CONFIRMATION_TIMEOUT_SECONDS}–${AgentSettings.MAX_CONFIRMATION_TIMEOUT_SECONDS})"
                            )
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth()
                    )

                    HorizontalDivider()

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Send screenshots to LLM",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "Off by default to save cost/latency. Requires Android 11+ (API 30+); skipped on FLAG_SECURE screens.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = sendScreenshots,
                            onCheckedChange = { sendScreenshots = it }
                        )
                    }

                    HorizontalDivider()

                    Text(
                        text = "Gemini Live Voice & Conversation",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )

                    OutlinedTextField(
                        value = liveModelNameInput,
                        onValueChange = { liveModelNameInput = it },
                        label = { Text("Gemini Live Model (BidiGenerateContent)") },
                        placeholder = { Text(AgentSettings.DEFAULT_LIVE_MODEL_NAME) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Expressive Preset Voice (speechConfig)",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AgentSettings.SUPPORTED_LIVE_VOICES.forEach { voice ->
                                FilterChip(
                                    selected = liveVoiceName == voice,
                                    onClick = { liveVoiceName = voice },
                                    label = { Text(voice) }
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Auto-reconnect Live WebSocket",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "Recovers automatically on transient network drops or server refresh.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = liveAutoReconnect,
                            onCheckedChange = { liveAutoReconnect = it }
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Auto-request screen share on visual tasks",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "Automatically prompts for MediaProjection when starting a phone task during a Live session.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = liveScreenShareAutoStart,
                            onCheckedChange = { liveScreenShareAutoStart = it }
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Voice output (Text-to-Speech)",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "Pet speaks replies aloud and animates its mouth in sync.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = voiceOutputEnabled,
                            onCheckedChange = { voiceOutputEnabled = it }
                        )
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "Speech speed: ${String.format(Locale.US, "%.2fx", speechSpeed)}",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Slider(
                            value = speechSpeed,
                            onValueChange = {
                                speechSpeed = ((it * 20f).roundToInt() / 20f)
                            },
                            valueRange = AgentSettings.MIN_SPEECH_SPEED..AgentSettings.MAX_SPEECH_SPEED
                        )
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Recognition language",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AgentSettings.SUPPORTED_LANGUAGES.forEach { tag ->
                                val label = when (tag) {
                                    "en-IN" -> "English (India)"
                                    "en-US" -> "English (US)"
                                    "hi-IN" -> "Hindi (India)"
                                    else -> tag
                                }
                                FilterChip(
                                    selected = recognitionLanguage == tag,
                                    onClick = { recognitionLanguage = tag },
                                    label = { Text(label) }
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Spoken task updates",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "Off by default. Speaks brief progress notes while running tasks; never speaks typed text or passwords.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = spokenTaskUpdates,
                            onCheckedChange = { spokenTaskUpdates = it }
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Conversation memory (in-memory)",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "Keeps the last several chat turns in RAM for conversational context. Cleared on restart.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = conversationMemoryEnabled,
                            onCheckedChange = { conversationMemoryEnabled = it }
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Auto-put Desk Blinds on inactivity",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "Shows full-screen black Tamagotchi display when idle (tapping wakes Alexa Live mode).",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = autoBlindsEnabled,
                            onCheckedChange = { autoBlindsEnabled = it }
                        )
                    }

                    if (autoBlindsEnabled) {
                        OutlinedTextField(
                            value = autoBlindsTimeoutInput,
                            onValueChange = { autoBlindsTimeoutInput = it.filter(Char::isDigit) },
                            label = { Text("Auto-blinds idle timeout (seconds, default 90)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    HorizontalDivider()
                    Text("Companion", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    SettingToggleRow("Lock Screen Companion", "Show Weeptchi skits on the lock screen.", lockCompanionEnabled) {
                        lockCompanionEnabled = it
                    }
                    if (lockCompanionEnabled) {
                        SettingToggleRow("Show-when-locked fallback", "Use a transparent Activity on devices where the accessibility overlay is behind Keyguard.", lockActivityFallback) {
                            lockActivityFallback = it
                        }
                    }
                    SettingToggleRow("Pet Sound Effects", "Play short offline companion cues.", petSfxEnabled) {
                        petSfxEnabled = it
                    }
                    if (petSfxEnabled) {
                        Text("SFX volume: ${(petSfxVolume * 100).roundToInt()}%")
                        Slider(value = petSfxVolume, onValueChange = { petSfxVolume = it }, valueRange = 0f..1f)
                        SettingToggleRow("Lock Screen Sound", "Allow quiet companion cues on the lock screen.", lockScreenSoundEnabled) {
                            lockScreenSoundEnabled = it
                        }
                    }

                    OutlinedButton(
                        onClick = {
                            AgentRuntime.clearConversationMemory()
                            statusBanner = "Conversation memory cleared."
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Clear Conversation Memory")
                    }

                    Button(
                        onClick = {
                            val parsedSteps = maxStepsInput.trim().toIntOrNull()
                                ?: AgentSettings.DEFAULT_MAX_STEPS
                            val parsedTimeout = confirmTimeoutInput.trim().toIntOrNull()
                                ?: AgentSettings.DEFAULT_CONFIRMATION_TIMEOUT_SECONDS
                            val parsedBlindsTimeout = autoBlindsTimeoutInput.trim().toIntOrNull()
                                ?: AgentSettings.DEFAULT_AUTO_BLINDS_TIMEOUT_SECONDS
                            AgentRuntime.updateSettings(
                                modelName = modelNameInput,
                                maxSteps = parsedSteps,
                                sendScreenshots = sendScreenshots,
                                confirmationTimeoutSeconds = parsedTimeout,
                                voiceOutputEnabled = voiceOutputEnabled,
                                speechSpeed = speechSpeed,
                                recognitionLanguage = recognitionLanguage,
                                spokenTaskUpdates = spokenTaskUpdates,
                                conversationMemoryEnabled = conversationMemoryEnabled,
                                liveModelName = liveModelNameInput,
                                liveVoiceName = liveVoiceName,
                                liveAutoReconnect = liveAutoReconnect,
                                liveScreenShareAutoStart = liveScreenShareAutoStart,
                                autoBlindsEnabled = autoBlindsEnabled,
                                autoBlindsTimeoutSeconds = parsedBlindsTimeout,
                                lockScreenCompanionEnabled = lockCompanionEnabled,
                                lockScreenActivityFallbackEnabled = lockActivityFallback,
                                petSfxEnabled = petSfxEnabled,
                                petSfxVolume = petSfxVolume,
                                lockScreenSoundEnabled = lockScreenSoundEnabled
                            )
                            statusBanner = "Settings saved (live=${liveModelNameInput.trim()}, " +
                                "voice=$liveVoiceName, blinds=${parsedBlindsTimeout}s)."
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Save Model, Loop & Voice Settings")
                    }
                }
            }

            // Notification Reading Access Card (NotificationListenerService)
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
                        text = "Notification Reading & Dismiss Access",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = if (hasNotificationAccess) {
                            "Enabled: PetAgent can read and dismiss notifications on request."
                        } else {
                            "Disabled: Enable 'PetAgent Notifications' in Notification Access so PetAgent can read messages and alerts across apps."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (hasNotificationAccess) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                    FilledTonalButton(
                        onClick = { AgentRuntime.openNotificationAccessSettings(context) }
                    ) {
                        Text(if (hasNotificationAccess) "Manage Notification Access" else "Enable Notification Access")
                    }
                }
            }

            // Notification permission card (Android 13+)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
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
                            text = "Notification-Shade STOP Button",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = if (hasNotificationPermission) {
                                "Granted: Ongoing foreground notification with STOP button will show while tasks run."
                            } else {
                                "Permission not granted yet. Grant notification access so the STOP button stays visible from any app."
                            },
                            style = MaterialTheme.typography.bodySmall
                        )
                        if (!hasNotificationPermission) {
                            FilledTonalButton(
                                onClick = {
                                    notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                }
                            ) {
                                Text("Allow Notifications")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
