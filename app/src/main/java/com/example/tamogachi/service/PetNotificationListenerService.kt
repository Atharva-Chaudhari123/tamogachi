package com.example.tamogachi.service

import android.app.Notification
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.example.tamogachi.agent.perception.CapturedNotification
import com.example.tamogachi.agent.perception.NotificationFeedStore
import com.example.tamogachi.agent.util.PetLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference

/**
 * Android [NotificationListenerService] allowing PetAgent to read and optionally dismiss
 * status-bar notifications once the user grants Notification Access in System Settings.
 */
class PetNotificationListenerService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        serviceRef = WeakReference(this)
        _isConnected.value = true
        refreshFromSystem()
        PetLogger.d("PetNotificationListenerService connected.")
    }

    override fun onListenerDisconnected() {
        serviceRef.clear()
        _isConnected.value = false
        PetLogger.w("PetNotificationListenerService disconnected.")
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        serviceRef.clear()
        _isConnected.value = false
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null || sbn.packageName == packageName) return
        store.upsert(toCapturedNotification(sbn))
        _notificationArrivalPulse.value = _notificationArrivalPulse.value + 1
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn == null) return
        store.remove(sbn.key)
    }

    private fun refreshFromSystem() {
        val active = runCatching { activeNotifications?.toList().orEmpty() }.getOrDefault(emptyList())
        val mapped = active
            .filter { it.packageName != packageName }
            .map { toCapturedNotification(it) }
        store.replaceAll(mapped)
    }

    private fun toCapturedNotification(sbn: StatusBarNotification): CapturedNotification {
        val n = sbn.notification
        val extras = n?.extras
        val isSecret = n?.visibility == Notification.VISIBILITY_SECRET
        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            ?.trim()?.takeIf { it.isNotEmpty() }
        val bigText = if (isSecret) {
            null
        } else {
            extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
                ?.trim()?.takeIf { it.isNotEmpty() }
        }
        val bodyText = if (isSecret) {
            "[Hidden notification content]"
        } else {
            bigText ?: extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                ?.trim()?.takeIf { it.isNotEmpty() }
        }
        val subText = if (isSecret) {
            null
        } else {
            extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()
                ?.trim()?.takeIf { it.isNotEmpty() }
        }

        val appLabel = runCatching {
            val appInfo = packageManager.getApplicationInfo(sbn.packageName, 0)
            packageManager.getApplicationLabel(appInfo).toString()
        }.getOrElse { sbn.packageName }

        return CapturedNotification(
            key = sbn.key,
            packageName = sbn.packageName,
            appName = appLabel,
            title = title,
            text = bodyText,
            subText = subText,
            category = n?.category,
            postTimeMs = sbn.postTime,
            isOngoing = sbn.isOngoing,
            isClearable = sbn.isClearable
        )
    }

    companion object {
        private var serviceRef = WeakReference<PetNotificationListenerService>(null)
        private val store = NotificationFeedStore(maxEntries = 40)

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        private val _notificationArrivalPulse = MutableStateFlow(0)
        val notificationArrivalPulse: StateFlow<Int> = _notificationArrivalPulse.asStateFlow()

        fun isEnabledInSystem(context: Context): Boolean {
            if (_isConnected.value && serviceRef.get() != null) return true
            val enabled = runCatching {
                Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
            }.getOrNull().orEmpty()
            val flat = ComponentName(context, PetNotificationListenerService::class.java).flattenToString()
            return enabled.split(':').any { it.equals(flat, ignoreCase = true) }
        }

        fun openSettings(context: Context) {
            val targetIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).apply {
                    putExtra(
                        Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                        ComponentName(context, PetNotificationListenerService::class.java).flattenToString()
                    )
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            } else {
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            try {
                context.startActivity(targetIntent)
            } catch (_: ActivityNotFoundException) {
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                    )
                }
            }
        }

        fun readNotifications(
            limit: Int = 15,
            filter: String? = null,
            includeOngoing: Boolean = false
        ): List<CapturedNotification> {
            serviceRef.get()?.refreshFromSystem()
            return store.query(limit = limit, filter = filter, includeOngoing = includeOngoing)
        }

        fun dismissNotification(keyOrApp: String): Pair<Boolean, String> {
            val svc = serviceRef.get()
                ?: return false to "Notification access is not connected."
            svc.refreshFromSystem()
            val match = store.findBestKeyForDismiss(keyOrApp)
                ?: return false to "No clearable notification matching '$keyOrApp' found."
            return try {
                svc.cancelNotification(match.key)
                store.remove(match.key)
                true to "Dismissed notification from ${match.appName}${match.title?.let { " ('$it')" }.orEmpty()}."
            } catch (e: Exception) {
                false to "Failed to dismiss notification: ${e.message}"
            }
        }
    }
}
