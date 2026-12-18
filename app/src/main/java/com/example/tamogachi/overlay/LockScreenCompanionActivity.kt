package com.example.tamogachi.overlay

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.tamogachi.agent.AgentRuntime
import com.example.tamogachi.avatar.AvatarExpression
import com.example.tamogachi.avatar.LockScreenSkit
import com.example.tamogachi.avatar.TamagotchiCharacter
import com.example.tamogachi.avatar.rememberAvatarRenderParams
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.example.tamogachi.agent.pet.PetStats
import java.lang.ref.WeakReference

/**
 * Optional transparent `showWhenLocked` fallback Activity for OEM Keyguards (such as
 * strict Samsung One UI lock screens) where `TYPE_ACCESSIBILITY_OVERLAY` renders beneath
 * the Keyguard layer. Stays `FLAG_NOT_TOUCHABLE` + `FLAG_NOT_FOCUSABLE` so biometric,
 * PIN/pattern, and notification touches pass through cleanly.
 */
class LockScreenCompanionActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AgentRuntime.ensureInitialized(applicationContext)
        currentRef = WeakReference(this)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        }
        window.addFlags(
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        )
        window.setGravity(Gravity.TOP or Gravity.END)
        window.setBackgroundDrawableResource(android.R.color.transparent)

        setContent {
            val showcase = LockScreenShowcaseState(
                isVisible = true,
                activeSkit = LockScreenSkit.EDGE_PEEK_WAKE
            )
            val petStats by AgentRuntime.petStats.collectAsState()
            if (showcase.isVisible) {
                val expr = when (showcase.activeSkit) {
                    LockScreenSkit.BEDTIME_MODE -> AvatarExpression.SLEEPING
                    LockScreenSkit.CHARGING_POWER_UP,
                    LockScreenSkit.UNLOCK_CELEBRATION -> AvatarExpression.HAPPY
                    LockScreenSkit.DRAMATIC_PIEN_PLEA,
                    LockScreenSkit.LOW_BATTERY_DROOP -> AvatarExpression.SAD
                    else -> AvatarExpression.IDLE
                }
                val renderParams = rememberAvatarRenderParams(
                    expression = expr,
                    petStats = if (petStats.mood >= 0) petStats else PetStats(),
                    activeSkit = showcase.activeSkit,
                    isMotionPaused = showcase.isMotionPaused
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = 84.dp, end = 14.dp)
                ) {
                    TamagotchiCharacter(
                        params = renderParams,
                        modifier = Modifier
                            .size(112.dp)
                            .align(Alignment.TopEnd)
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        if (currentRef.get() === this) {
            currentRef.clear()
        }
        super.onDestroy()
    }

    companion object {
        private var currentRef = WeakReference<LockScreenCompanionActivity>(null)

        fun isActive(): Boolean = currentRef.get() != null

        fun launch(context: Context) {
            val intent = Intent(context, LockScreenCompanionActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
            }
            runCatching { context.startActivity(intent) }
        }

        fun closeIfShowing() {
            currentRef.get()?.let { act ->
                act.runOnUiThread {
                    act.finish()
                    @Suppress("DEPRECATION")
                    act.overridePendingTransition(0, 0)
                }
            }
        }
    }
}
