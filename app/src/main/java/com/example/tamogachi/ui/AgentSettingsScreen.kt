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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import com.example.tamogachi.agent.AgentRuntime
import com.example.tamogachi.agent.config.AgentSettings

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AgentSettingsScreen(
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val settings by AgentRuntime.settings.collectAsState()

    var apiKeyInput by remember { mutableStateOf("") }
    var modelNameInput by remember(settings.modelName) { mutableStateOf(settings.modelName) }
    var maxStepsInput by remember(settings.maxSteps) { mutableStateOf(settings.maxSteps.toString()) }
    var confirmTimeoutInput by remember(settings.confirmationTimeoutSeconds) {
        mutableStateOf(settings.confirmationTimeoutSeconds.toString())
    }
    var sendScreenshots by remember(settings.sendScreenshots) { mutableStateOf(settings.sendScreenshots) }
    var statusBanner by remember { mutableStateOf<String?>(null) }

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

                    Button(
                        onClick = {
                            val parsedSteps = maxStepsInput.trim().toIntOrNull()
                                ?: AgentSettings.DEFAULT_MAX_STEPS
                            val parsedTimeout = confirmTimeoutInput.trim().toIntOrNull()
                                ?: AgentSettings.DEFAULT_CONFIRMATION_TIMEOUT_SECONDS
                            AgentRuntime.updateSettings(
                                modelName = modelNameInput,
                                maxSteps = parsedSteps,
                                sendScreenshots = sendScreenshots,
                                confirmationTimeoutSeconds = parsedTimeout
                            )
                            statusBanner = "Settings saved (model=${modelNameInput.trim()}, " +
                                "maxSteps=${parsedSteps.coerceIn(AgentSettings.MIN_STEPS, AgentSettings.MAX_STEPS_CAP)}, " +
                                "confirmTimeout=${parsedTimeout.coerceIn(AgentSettings.MIN_CONFIRMATION_TIMEOUT_SECONDS, AgentSettings.MAX_CONFIRMATION_TIMEOUT_SECONDS)}s)."
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Save Model & Loop Settings")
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
