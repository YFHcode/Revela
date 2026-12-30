package com.revela.capture

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.revela.core.model.AppPackages
import com.revela.core.model.Sites
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Looks at the browser's address bar, and at nothing else: not at the page, not at
 * what is being typed. Only the name of the site leaves this class.
 */
class SiteService : AccessibilityService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val main = Handler(Looper.getMainLooper())
    private val nextLook = Runnable { look() }
    private var lookingAt = 0L
    private var retries = MAX_RETRIES

    override fun onServiceConnected() {
        connected = this
        lookIn(EVENT_DELAY_MS) // the browser may be open already, and a page at rest reports nothing
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        retries = MAX_RETRIES
        lookIn(EVENT_DELAY_MS)
    }

    /** Pages report changes all the time; one look answers all that came before it. */
    private fun lookIn(delayMs: Long) {
        val at = SystemClock.uptimeMillis() + delayMs
        if (lookingAt in 1..at) return
        main.removeCallbacks(nextLook)
        lookingAt = at
        main.postAtTime(nextLook, at)
    }

    private fun look() {
        lookingAt = 0
        val tracker = tracker()?.takeIf { it.isEnabled() } ?: return
        val root = rootInActiveWindow
        if (root == null) { // too busy to answer
            if (retries-- > 0) lookIn(RETRY_MS)
            return
        }
        val browser = root.packageName?.toString()?.takeIf { it in AppPackages.READABLE_BROWSERS } ?: return
        val reading = read(root, browser)
        val now = System.currentTimeMillis()
        scope.launch { if (tracker.onReading(reading, now)) main.post { lookIn(SiteTracker.SETTLE_MS + 200) } }
    }

    private fun read(root: AccessibilityNodeInfo, browser: String): SiteReading? {
        fun find(id: String) = root.findAccessibilityNodeInfosByViewId("$browser:id/$id").firstOrNull()
        val bar = find("url_bar") ?: return null
        if (bar.isFocused) return null // the owner is typing
        val host = Sites.fromAddress(bar.text?.toString().orEmpty()).orEmpty()
        return SiteReading(browser, host, host.isNotEmpty() && isPrivate(browser) { find("location_bar_incognito_badge")?.isVisibleToUser == true })
    }

    /**
     * Chrome marks private tabs with a badge up to version 159. Newer ones only say whether any private
     * tab is open, in a notification. In doubt a site counts as private.
     */
    private fun isPrivate(browser: String, hasBadge: () -> Boolean): Boolean = when {
        hasBadge() -> true
        alwaysHasBadge(this, browser) -> false
        !mayNotify(this, browser) -> true // the notification would be missing whatever is open
        else -> RevelaNotificationListenerService.isShowing(browser, "incognito") ?: true
    }

    private fun tracker() = (applicationContext as? Phase2GraphOwner)?.phase2Graph?.siteTracker

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        connected = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        main.removeCallbacks(nextLook)
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val EVENT_DELAY_MS = 400L
        private const val RETRY_MS = 3_000L
        private const val MAX_RETRIES = 3
        private const val LAST_WITH_BADGE = 159

        @Volatile
        private var connected: SiteService? = null

        private fun alwaysHasBadge(context: Context, browser: String): Boolean = browser == "com.android.chrome" && runCatching {
            context.packageManager.getPackageInfo(browser, 0).versionName!!.substringBefore('.').toInt() <= LAST_WITH_BADGE
        }.getOrDefault(false)

        private fun mayNotify(context: Context, browser: String): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            context.packageManager.checkPermission(Manifest.permission.POST_NOTIFICATIONS, browser) == PackageManager.PERMISSION_GRANTED

        /** Whether private tabs can be told from others in Chrome; if not, every site counts as private. */
        fun canTellPrivate(context: Context): Boolean = "com.android.chrome".let {
            alwaysHasBadge(context, it) || mayNotify(context, it) && Permissions.hasNotificationAccess(context)
        }

        /** Gives the permission back to Android. */
        fun turnOff() {
            connected?.disableSelf()
        }
    }
}
