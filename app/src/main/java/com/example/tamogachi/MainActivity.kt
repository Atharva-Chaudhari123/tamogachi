package com.example.tamogachi

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.example.tamogachi.agent.AgentRuntime
import com.example.tamogachi.ui.PetAgentConsoleScreen
import com.example.tamogachi.ui.theme.TamogachiTheme

class MainActivity : ComponentActivity() {
    private var requestMicTrigger by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AgentRuntime.ensureInitialized(applicationContext)
        handleIncomingIntent(intent)
        enableEdgeToEdge()
        setContent {
            TamogachiTheme {
                PetAgentConsoleScreen(requestMicTrigger = requestMicTrigger)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(AgentRuntime.EXTRA_REQUEST_MIC, false) == true) {
            intent.removeExtra(AgentRuntime.EXTRA_REQUEST_MIC)
            requestMicTrigger++
        }
    }
}
