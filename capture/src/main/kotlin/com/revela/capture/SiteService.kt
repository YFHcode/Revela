package com.revela.capture

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.revela.core.model.AppPackages
import com.revela.core.model.SiteRules
import com.revela.core.model.Sites
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Looks at the browser's address bar, and at nothing else: not at the page, not at
 * what is being typed. Only the name of the site leaves this class.
 *
 * While the owner blocks betting and porn sites it also leaves such pages, browsers it can't
 * check, and the two pages of Android's settings that would end the blocking without the code.
 * It works on what the phone shows, so it makes no difference how the phone is connected.
 */
class SiteService : AccessibilityService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val main = Handler(Looper.getMainLooper())
    private val nextLook = Runnable { look() }
    private val privateTabs by lazy { PrivateTabs.of(this) }
    private val block by lazy { SiteBlock.of(this) }
    private val cover by lazy { BlockCover(this) }
    private val wayOut = WayOut()

    /** Null while nothing is blocked. */
    @Volatile
    private var rules: SiteRules? = null
    private var otherBrowsers = emptySet<String>()
    private var lookingAt = 0L

    /** The browser needs a moment to leave a page; until then it looks as if nothing had happened. */
    private var leavingUntil = 0L
    private var retries = MAX_RETRIES

    private val newApps = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = listen()
    }

    override fun onServiceConnected() {
        connected = this
        graph()?.onSiteService?.invoke(true)
        registerReceiver(newApps, IntentFilter(Intent.ACTION_PACKAGE_ADDED).apply { addDataScheme("package") })
        scope.launch {
            block.state.collectLatest { state ->
                rules = if (state.on) SiteRules(null, state.own) else null // enough for most until the list is read
                main.post(::listen)
                if (state.on) rules = SiteBlock.rules(this@SiteService, state.own)
                main.post { lookIn(0) }
            }
        }
        lookIn(EVENT_DELAY_MS) // the browser may be open already, and a page at rest reports nothing
    }

    /** Android reports nothing about any app that is not named here. */
    private fun listen() {
        val info = serviceInfo ?: return
        val blocking = rules != null
        otherBrowsers = if (blocking) SiteBlock.otherBrowsers(this) else emptySet()
        info.packageNames = (AppPackages.READABLE_BROWSERS + otherBrowsers + if (blocking) SETTINGS else emptySet()).toTypedArray()
        info.notificationTimeout = if (blocking) FAST_MS else NOTIFICATION_MS
        serviceInfo = info
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        retries = MAX_RETRIES
        lookIn(if (rules != null) FAST_MS else EVENT_DELAY_MS)
    }

    /** Pages report changes all the time; one look answers all that came before it. */
    private fun lookIn(delayMs: Long) {
        val at = maxOf(SystemClock.uptimeMillis() + delayMs, leavingUntil)
        if (lookingAt in 1..at) return
        main.removeCallbacks(nextLook)
        lookingAt = at
        main.postAtTime(nextLook, at)
    }

    private fun look() {
        lookingAt = 0
        val rules = rules
        val tracker = tracker()?.takeIf { it.isEnabled() }
        if (tracker == null && rules == null) return cover.hide()
        val root = rootInActiveWindow
        if (root == null) { // too busy to answer
            if (rules != null && retries > -PATIENCE) lookIn(if (retries > 0) BUSY_MS else RETRY_MS) else if (retries > 0) lookIn(RETRY_MS)
            retries--
            return
        }
        val app = root.packageName?.toString().orEmpty()
        val address = if (app in AppPackages.READABLE_BROWSERS) address(root, app) else null
        val reason = if (rules == null) null else when {
            app in otherBrowsers -> BlockCover.Reason.BROWSER
            app in SETTINGS && isOwnSwitch(root) -> BlockCover.Reason.SETTINGS
            address != null && rules.blocks(address) -> BlockCover.Reason.SITE
            else -> null
        }
        if (reason != null) leave(root, app, reason) else if (app != packageName) cover.hide()
        if (tracker == null || app !in AppPackages.READABLE_BROWSERS) return
        val reading = if (reason != null) SiteReading(app, "", false) else address?.let { read(root, app, it) }
        val now = System.currentTimeMillis()
        scope.launch { if (tracker.onReading(reading, now)) main.post { lookIn(SiteTracker.SETTLE_MS + 200) } }
    }

    private fun AccessibilityNodeInfo.find(browser: String, id: String) = findAccessibilityNodeInfosByViewId("$browser:id/$id").firstOrNull()

    /** Null if the browser shows none, or if the owner is typing. */
    private fun address(root: AccessibilityNodeInfo, browser: String): String? =
        root.find(browser, "url_bar")?.takeUnless { it.isFocused }?.let { it.text?.toString().orEmpty() }

    private fun read(root: AccessibilityNodeInfo, browser: String, address: String): SiteReading {
        val host = Sites.fromAddress(address).orEmpty()
        return SiteReading(
            browser, host,
            host.isNotEmpty() && isPrivate(browser) { root.find(browser, "location_bar_incognito_badge")?.isVisibleToUser == true },
        )
    }

    private fun leave(root: AccessibilityNodeInfo, app: String, reason: BlockCover.Reason) {
        cover.show(reason)
        when (wayOut.next(SystemClock.uptimeMillis())) {
            WayOut.Step.HOME -> performGlobalAction(GLOBAL_ACTION_HOME)
            WayOut.Step.OTHER_PAGE -> if (reason != BlockCover.Reason.SITE || !openEmptyPage(root, app)) performGlobalAction(GLOBAL_ACTION_HOME)
            WayOut.Step.BACK -> performGlobalAction(if (reason == BlockCover.Reason.BROWSER) GLOBAL_ACTION_HOME else GLOBAL_ACTION_BACK)
        }
        leavingUntil = SystemClock.uptimeMillis() + AGAIN_MS
        main.removeCallbacks(nextLook)
        lookingAt = 0
        lookIn(AGAIN_MS)
    }

    /** For a tab in which going back leads to the same page again. */
    private fun openEmptyPage(root: AccessibilityNodeInfo, browser: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val bar = root.find(browser, "url_bar") ?: return false
        if (!bar.isEditable || !bar.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return false
        main.postDelayed({
            val typing = rootInActiveWindow?.takeIf { it.packageName == browser }?.find(browser, "url_bar") ?: return@postDelayed
            val empty = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "about:blank") }
            if (typing.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, empty)) {
                typing.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            }
        }, AGAIN_MS / 2)
        return true
    }

    /** The page that turns this service off, or the one that lets the app be removed. */
    private fun isOwnSwitch(root: AccessibilityNodeInfo): Boolean {
        fun shows(text: Int) = root.findAccessibilityNodeInfosByText(getString(text)).isNotEmpty()
        return shows(R.string.site_service_own_page) || BlockAdmin.isOn(this) && shows(R.string.block_admin_description)
    }

    /**
     * Chrome marks private tabs with a badge up to version 159. Newer ones only say whether any private
     * tab is open, in a notification. In doubt a site counts as private.
     */
    private fun isPrivate(browser: String, hasBadge: () -> Boolean): Boolean = when {
        hasBadge() -> true
        alwaysHasBadge(this, browser) -> false
        else -> privateTabs.mayBeOpen(browser)
    }

    private fun graph() = (applicationContext as? Phase2GraphOwner)?.phase2Graph

    private fun tracker() = graph()?.siteTracker

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        connected = null
        runCatching { unregisterReceiver(newApps) }
        cover.hide()
        graph()?.onSiteService?.invoke(false)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        main.removeCallbacks(nextLook)
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val EVENT_DELAY_MS = 400L
        private const val NOTIFICATION_MS = 300L
        private const val RETRY_MS = 3_000L

        /** While sites are blocked. */
        private const val FAST_MS = 100L
        private const val PATIENCE = 20
        private const val BUSY_MS = 400L
        private const val AGAIN_MS = 800L
        private const val MAX_RETRIES = 3
        private const val LAST_WITH_BADGE = 159

        /** Where Android and Xiaomi keep the switches of this service and of [BlockAdmin]. */
        private val SETTINGS = setOf("com.android.settings", "com.miui.securitycenter")

        @Volatile
        private var connected: SiteService? = null

        private fun alwaysHasBadge(context: Context, browser: String): Boolean = browser == "com.android.chrome" && runCatching {
            context.packageManager.getPackageInfo(browser, 0).versionName!!.substringBefore('.').toInt() <= LAST_WITH_BADGE
        }.getOrDefault(false)

        /** Whether private tabs can be told from others in Chrome; if not, every site counts as private. */
        fun canTellPrivate(context: Context): Boolean = "com.android.chrome".let {
            alwaysHasBadge(context, it) || PrivateTabs.of(context).canTell(it)
        }

        /** Gives the permission back to Android, unless it is needed for blocking. */
        fun turnOff() {
            connected?.takeUnless { it.block.state.value.on }?.disableSelf()
        }
    }
}
