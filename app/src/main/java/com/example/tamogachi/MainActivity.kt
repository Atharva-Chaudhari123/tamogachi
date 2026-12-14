package com.example.tamogachi

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.tamogachi.agent.AgentRuntime
import com.example.tamogachi.ui.PetAgentConsoleScreen
import com.example.tamogachi.ui.theme.TamogachiTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AgentRuntime.ensureInitialized(applicationContext)
        enableEdgeToEdge()
        setContent {
            TamogachiTheme {
                PetAgentConsoleScreen()
            }
        }
    }
}
