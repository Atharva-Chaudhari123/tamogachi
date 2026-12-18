package com.example.tamogachi.overlay

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.example.tamogachi.agent.AgentRuntime
import com.example.tamogachi.agent.loop.AgentLoopPhase
import com.example.tamogachi.agent.voice.LiveSessionPhase
import com.example.tamogachi.avatar.AvatarStateMapper
import com.example.tamogachi.avatar.rememberAvatarRenderParams
import com.example.tamogachi.ui.theme.TamogachiTheme
import java.lang.ref.WeakReference

/**
 * Full-screen pitch-black OLED Ambient Blinds display (desk showpiece + lockscreen-capable Alexa mode).
 *
 * Uses a dedicated Activity in `singleInstance` taskAffinity so it:
 * - Truly hides Android's status bar (clock, battery %, notifications) & navigation bar in sticky immersive mode.
 * - Renders over the cutout/notch area cleanly in `#000000` black.
 * - Shows over Swipe / unlocked lockscreens (`setShowWhenLocked` + `setTurnScreenOn` + `FLAG_KEEP_SCREEN_ON`).
 * - Dismisses cleanly back to the underlying app or launcher when exiting Blinds to Bubble mode.
 */
class AmbientBlindsActivity : ComponentActivity() {

    private var blindsMenuOpen by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AgentRuntime.ensureInitialized(applicationContext)
        currentInstance = WeakReference(this)

        configureLockscreenAndFullscreenWindow()

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (blindsMenuOpen) {
                        blindsMenuOpen = false
                    } else {
                        AgentRuntime.exitBlindsMode(this@AmbientBlindsActivity)
                    }
                }
            }
        )

        setContent {
            val voice by AgentRuntime.voiceState.collectAsState()
            val loop by AgentRuntime.loopState.collectAsState()
            val pet by AgentRuntime.petStats.collectAsState()
            val sleeping by AgentRuntime.isOverlaySleeping.collectAsState()
            val overrideExpr by AgentRuntime.previewOverride.collectAsState()
            val animationRequest by AgentRuntime.petAnimationRequest.collectAsState()

            val expression = AvatarStateMapper.resolveExpression(
                loopState = loop,
                isSleeping = sleeping,
                postTaskHoldActive = loop.phase == AgentLoopPhase.DONE || loop.phase == AgentLoopPhase.FAILED,
                previewOverride = overrideExpr,
                isSpeaking = voice.isSpeaking,
                isListening = voice.isListening,
                isRouting = voice.isRouting ||
                    voice.livePhase == LiveSessionPhase.CONNECTING ||
                    voice.livePhase == LiveSessionPhase.THINKING ||
                    voice.livePhase == LiveSessionPhase.RECONNECTING,
                isExecutingLiveTool = voice.activeToolName != null,
                hasVoiceError = !voice.voiceError.isNullOrBlank(),
                chatEmotion = voice.lastChatEmotion
            )

            TamogachiTheme {
                val renderParams = rememberAvatarRenderParams(
                    expression = expression,
                    petStats = pet,
                    taskGoal = loop.goal,
                    taskActive = loop.isRunning,
                    animationRequest = animationRequest,
                    speechWordPulse = voice.speechWordPulse,
                    speechAudioLevel = voice.speechAudioLevel
                )

                AmbientBlindsSurface(
                    expression = expression,
                    renderParams = renderParams,
                    voiceState = voice,
                    petStats = pet,
                    hasMicPermission = AgentRuntime.hasRecordAudioPermission(this@AmbientBlindsActivity),
                    blindsMenuOpen = blindsMenuOpen,
                    onTapScreen = {
                        if (blindsMenuOpen) {
                            blindsMenuOpen = false
                        } else {
                            AgentRuntime.onBlindsScreenTapped(this@AmbientBlindsActivity)
                        }
                    },
                    onLongPressScreen = {
                        AgentRuntime.recordConversationActivity()
                        blindsMenuOpen = true
                    },
                    onGrantMicPermission = {
                        blindsMenuOpen = false
                        AgentRuntime.exitBlindsMode(this@AmbientBlindsActivity)
                        AgentRuntime.openAppForMicPermission(this@AmbientBlindsActivity)
                    },
                    onExitBlinds = {
                        blindsMenuOpen = false
                        AgentRuntime.exitBlindsMode(this@AmbientBlindsActivity)
                    },
                    onDismissMenu = {
                        AgentRuntime.recordConversationActivity()
                        blindsMenuOpen = false
                    },
                    onRefresh = {
                        blindsMenuOpen = false
                        AgentRuntime.refreshCompanion(this@AmbientBlindsActivity)
                    },
                    onOpenMainApp = {
                        blindsMenuOpen = false
                        AgentRuntime.exitBlindsMode(this@AmbientBlindsActivity)
                        startActivity(
                            Intent(this@AmbientBlindsActivity, com.example.tamogachi.MainActivity::class.java).apply {
                                addFlags(
                                    Intent.FLAG_ACTIVITY_NEW_TASK or
                                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                                )
                            }
                        )
                    },
                    onHideOverlay = {
                        blindsMenuOpen = false
                        AgentRuntime.hideOverlay(this@AmbientBlindsActivity)
                        finishNoAnimation()
                    }
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        currentInstance = WeakReference(this)
        AgentRuntime.onBlindsActivityVisibilityChanged(true)
        hideSystemBarsSticky()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            hideSystemBarsSticky()
        }
    }

    override fun onStop() {
        super.onStop()
        AgentRuntime.onBlindsActivityVisibilityChanged(false)
    }

    override fun onDestroy() {
        if (currentInstance?.get() === this) {
            currentInstance = null
        }
        AgentRuntime.onBlindsActivityVisibilityChanged(false)
        super.onDestroy()
    }

    private fun configureLockscreenAndFullscreenWindow() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }

        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        WindowCompat.setDecorFitsSystemWindows(window, false)
        hideSystemBarsSticky()
    }

    private fun hideSystemBarsSticky() {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    fun dismissKeyguardAndClose() {
        val km = getSystemService(KeyguardManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && km != null && km.isKeyguardLocked) {
            runCatching {
                km.requestDismissKeyguard(
                    this,
                    object : KeyguardManager.KeyguardDismissCallback() {
                        override fun onDismissSucceeded() {
                            finishNoAnimation()
                        }

                        override fun onDismissCancelled() {
                            finishNoAnimation()
                        }

                        override fun onDismissError() {
                            finishNoAnimation()
                        }
                    }
                )
            }.onFailure { finishNoAnimation() }
        } else {
            finishNoAnimation()
        }
    }

    private fun finishNoAnimation() {
        finish()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    companion object {
        @Volatile
        private var currentInstance: WeakReference<AmbientBlindsActivity>? = null

        fun isShowing(): Boolean = currentInstance?.get()?.let { !it.isFinishing && !it.isDestroyed } == true

        fun launch(context: Context) {
            val intent = Intent(context, AmbientBlindsActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION
                )
            }
            runCatching { context.startActivity(intent) }
        }

        fun closeIfShowing() {
            val act = currentInstance?.get() ?: return
            if (!act.isFinishing && !act.isDestroyed) {
                act.runOnUiThread {
                    act.dismissKeyguardAndClose()
                }
            }
        }
    }
}
