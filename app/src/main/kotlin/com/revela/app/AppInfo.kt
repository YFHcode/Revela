package com.revela.app

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import androidx.core.graphics.drawable.toBitmap
import com.revela.core.model.AppPackages
import com.revela.core.model.Sites
import java.util.concurrent.ConcurrentHashMap

/** Names and icons of installed apps; the one place packages become something readable. */
class AppInfo(private val context: Context) {

    private val labels = ConcurrentHashMap<String, String>()
    private val icons = ConcurrentHashMap<String, Bitmap>()

    fun label(pkg: String): String = Sites.name(pkg) ?: labels.getOrPut(pkg) {
        runCatching {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrNull()?.takeIf { it.isNotBlank() && it != pkg } ?: AppPackages.fallbackName(pkg)
    }

    /** Slow the first time; call off the main thread. Null for uninstalled apps. */
    fun icon(pkg: String): Bitmap? = if (Sites.isSite(pkg)) null else icons[pkg] ?: runCatching {
        context.packageManager.getApplicationIcon(pkg).toBitmap(ICON_PX, ICON_PX)
    }.getOrNull()?.also { icons[pkg] = it }

    /** Whether [pkg] has an icon to tap. False for uninstalled apps too. */
    fun canOpen(pkg: String): Boolean = context.packageManager.getLaunchIntentForPackage(pkg) != null

    /** The home screen, system surfaces and Revela itself: not things you "use". */
    fun ignoredPackages(): Set<String> {
        val home = context.packageManager.resolveActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
            PackageManager.MATCH_DEFAULT_ONLY,
        )?.activityInfo?.packageName
        return AppPackages.SYSTEM_UI + setOfNotNull(home, context.packageName, OLD_PACKAGE)
    }

    private companion object {
        const val ICON_PX = 96

        /** Revela before it had a permanent signing key; still present in restored histories. */
        const val OLD_PACKAGE = "com.revela.app"
    }
}
