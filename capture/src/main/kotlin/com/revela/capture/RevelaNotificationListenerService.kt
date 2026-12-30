package com.revela.capture

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.revela.core.model.AppPackages
import com.revela.core.model.CollectorSource
import com.revela.core.model.EventType
import com.revela.core.model.RawEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.security.MessageDigest

/**
 * §5.2 — records communication TIMING metadata only. Persists package,
 * postTime, and the sender/title needed to resolve a contact. NEVER stores
 * message bodies (D7): `notification.extras` text fields are read only to get
 * the title, and only the resolved contact id + package land in the log.
 */
class RevelaNotificationListenerService : NotificationListenerService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onListenerConnected() {
        connected = this
    }

    override fun onListenerDisconnected() {
        connected = null
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val owner = applicationContext as? Phase2GraphOwner ?: return
        val graph = owner.phase2Graph

        // Skip ongoing/system notifications (music, downloads, foreground svcs).
        if (sbn.isOngoing || !graph.isEnabled()) return
        // "5 messages from 2 chats": the messages themselves arrive separately.
        if (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val pkg = sbn.packageName ?: return
        if (pkg == applicationContext.packageName) return

        val postTime = sbn.postTime
        val key = sbn.key ?: "${sbn.id}"
        if (!graph.notificationDebouncer.shouldRecord(pkg, key, postTime)) return

        // Title only — never android.text (the body).
        val title = sbn.notification?.extras
            ?.getCharSequence("android.title")?.toString()?.trim()

        scope.launch {
            val contactId = title?.let { graph.contactResolver.resolve(it) }
            graph.eventLog.appendAndAdvance(
                events = listOf(
                    RawEvent(
                        ts = postTime,
                        type = EventType.NOTIFICATION,
                        appPkg = pkg,
                        entityId = contactId,
                        payload = JSONObject().put("k", hash(key)).toString(),
                        source = CollectorSource.NOTIFICATION_LISTENER,
                    ),
                ),
                // Notifications are event-driven, not cursor-based; keep a
                // best-effort watermark of the latest postTime seen.
                cursorKey = NOTIFICATION_WATERMARK,
                cursorValue = postTime,
            )
        }
    }

    /** Whether it was opened, swiped away, or cleared by its app; nothing about what it said. */
    override fun onNotificationRemoved(sbn: StatusBarNotification, rankingMap: RankingMap?, reason: Int) {
        if (sbn.packageName in AppPackages.READABLE_BROWSERS && sbn.notification.channelId == PrivateTabs.CHANNEL) {
            // A tap closes all private tabs, and so does the browser before it takes the notification away.
            PrivateTabs.of(this).onGone(sbn.packageName, bySwiping = reason !in setOf(REASON_CLICK, REASON_APP_CANCEL, REASON_APP_CANCEL_ALL))
        }
        val how = when (reason) {
            REASON_CLICK -> "tapped"
            REASON_CANCEL, REASON_CANCEL_ALL -> "swiped"
            REASON_APP_CANCEL, REASON_APP_CANCEL_ALL -> "app"
            else -> return
        }
        val graph = (applicationContext as? Phase2GraphOwner ?: return).phase2Graph
        if (sbn.isOngoing || !graph.isEnabled() || sbn.packageName == applicationContext.packageName) return
        val now = System.currentTimeMillis()
        scope.launch {
            graph.eventLog.appendAndAdvance(
                events = listOf(
                    RawEvent(
                        ts = now,
                        type = EventType.NOTIFICATION_REMOVED,
                        appPkg = sbn.packageName,
                        payload = JSONObject().put("k", hash(sbn.key)).put("how", how).toString(),
                        source = CollectorSource.NOTIFICATION_LISTENER,
                    ),
                ),
                cursorKey = NOTIFICATION_WATERMARK,
                cursorValue = now,
            )
        }
    }

    /** Enough to match arrival and removal; the key itself can contain a phone number. */
    private fun hash(key: String): String = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
        .take(6).joinToString("") { "%02x".format(it) }

    override fun onDestroy() {
        connected = null
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val NOTIFICATION_WATERMARK = "notification.last_post"

        @Volatile
        private var connected: RevelaNotificationListenerService? = null

        /** Whether [pkg] shows a notification of this [channel] right now; null without notification access. */
        fun isShowing(pkg: String, channel: String): Boolean? = connected?.let { service ->
            runCatching { service.activeNotifications.any { it.packageName == pkg && it.notification.channelId == channel } }.getOrNull()
        }
    }
}
