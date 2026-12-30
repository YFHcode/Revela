package com.revela.capture

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/**
 * Whether a browser may have private tabs open, going by the notification Chrome shows
 * as long as it has any. It appears with the first private tab only, so once it was
 * missed or swiped away its absence means nothing until the next one has come and gone.
 */
class PrivateTabs(
    private val mayNotify: (browser: String) -> Boolean,
    private val isShowing: (browser: String) -> Boolean?,
    private val isUnsure: (browser: String) -> Boolean,
    private val setUnsure: (browser: String, Boolean) -> Unit,
) {

    /** In doubt true. */
    fun mayBeOpen(browser: String): Boolean {
        if (!mayNotify(browser)) {
            mark(browser, true)
            return true
        }
        val showing = isShowing(browser) ?: return true
        if (showing) mark(browser, false)
        return showing || isUnsure(browser)
    }

    /** Whether the notification can be relied on. */
    fun canTell(browser: String): Boolean = mayNotify(browser) && isShowing(browser)?.let { it || !isUnsure(browser) } == true

    /** Chrome takes the notification away itself when the last private tab closes; the owner can do so any time. */
    fun onGone(browser: String, bySwiping: Boolean) = mark(browser, bySwiping)

    private fun mark(browser: String, unsure: Boolean) {
        if (isUnsure(browser) != unsure) setUnsure(browser, unsure)
    }

    companion object {
        const val CHANNEL = "incognito"

        fun of(context: Context): PrivateTabs {
            val prefs = context.getSharedPreferences("private_tabs", Context.MODE_PRIVATE)
            return PrivateTabs(
                mayNotify = {
                    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                        context.packageManager.checkPermission(Manifest.permission.POST_NOTIFICATIONS, it) == PackageManager.PERMISSION_GRANTED
                },
                isShowing = { RevelaNotificationListenerService.isShowing(it, CHANNEL) },
                isUnsure = { prefs.getBoolean(it, false) },
                setUnsure = { browser, unsure -> prefs.edit().putBoolean(browser, unsure).apply() },
            )
        }
    }
}
