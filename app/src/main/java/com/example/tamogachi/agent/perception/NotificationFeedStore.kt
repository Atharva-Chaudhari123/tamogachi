package com.example.tamogachi.agent.perception

/**
 * Pure-Kotlin representation of an Android status-bar notification captured by
 * [com.example.tamogachi.service.PetNotificationListenerService].
 */
data class CapturedNotification(
    val key: String,
    val packageName: String,
    val appName: String,
    val title: String?,
    val text: String?,
    val subText: String?,
    val category: String?,
    val postTimeMs: Long,
    val isOngoing: Boolean,
    val isClearable: Boolean
)

/**
 * Thread-safe bounded snapshot store for active & recent device notifications.
 */
class NotificationFeedStore(private val maxEntries: Int = 40) {

    private val lock = Any()
    private val activeByKey = linkedMapOf<String, CapturedNotification>()

    fun replaceAll(items: List<CapturedNotification>) {
        synchronized(lock) {
            activeByKey.clear()
            items.sortedByDescending { it.postTimeMs }
                .take(maxEntries)
                .forEach { activeByKey[it.key] = it }
        }
    }

    fun upsert(item: CapturedNotification) {
        synchronized(lock) {
            activeByKey.remove(item.key)
            activeByKey[item.key] = item
            trimIfNeededLocked()
        }
    }

    fun remove(key: String) {
        synchronized(lock) {
            activeByKey.remove(key)
        }
    }

    fun query(
        limit: Int = 15,
        filter: String? = null,
        includeOngoing: Boolean = false
    ): List<CapturedNotification> {
        val cleanFilter = filter?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val boundedLimit = limit.coerceIn(1, maxEntries)
        val snapshot = synchronized(lock) {
            activeByKey.values.toList()
        }
        return snapshot
            .asSequence()
            .filter { includeOngoing || !it.isOngoing }
            .filter { item ->
                if (cleanFilter == null) {
                    true
                } else {
                    item.appName.lowercase().contains(cleanFilter) ||
                        item.packageName.lowercase().contains(cleanFilter) ||
                        item.title.orEmpty().lowercase().contains(cleanFilter) ||
                        item.text.orEmpty().lowercase().contains(cleanFilter)
                }
            }
            .sortedByDescending { it.postTimeMs }
            .take(boundedLimit)
            .toList()
    }

    fun findBestKeyForDismiss(keyOrApp: String): CapturedNotification? {
        val clean = keyOrApp.trim()
        if (clean.isEmpty()) return null
        val snapshot = synchronized(lock) { activeByKey.values.toList() }
        snapshot.firstOrNull { it.key == clean }?.let { return it }

        val q = clean.lowercase()
        return snapshot
            .sortedByDescending { it.postTimeMs }
            .firstOrNull { item ->
                item.isClearable && (
                    item.appName.lowercase().contains(q) ||
                        item.packageName.lowercase().contains(q) ||
                        item.title.orEmpty().lowercase().contains(q)
                    )
            }
    }

    private fun trimIfNeededLocked() {
        while (activeByKey.size > maxEntries) {
            val oldestKey = activeByKey.values.minByOrNull { it.postTimeMs }?.key ?: break
            activeByKey.remove(oldestKey)
        }
    }
}
