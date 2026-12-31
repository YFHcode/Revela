package com.revela.capture

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.delay

/**
 * Brings [SiteService] back when Android has let go of it. After an update, a crash or a
 * clean-up Android can leave the service switched on in its settings without running it;
 * only switching it off and on again helps.
 *
 * Android lets no app do that without a permission the owner has to give from a computer.
 */
object SiteRepair {

    private const val SETTLE_MS = 3_000L

    fun isAllowed(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    /** What to run on a computer the phone is connected to. */
    fun command(context: Context): String = "adb shell pm grant ${context.packageName} ${Manifest.permission.WRITE_SECURE_SETTINGS}"

    /** Off and on again. Other apps' services stay as they are. */
    suspend fun offAndOn(context: Context) {
        val own = ComponentName(context, SiteService::class.java)
        try {
            val before = enabled(context)
            if (own in before) {
                write(context, before - own)
                delay(SETTLE_MS) // until Android has noticed, it still takes the service for a crashed one
            }
            write(context, enabled(context) + own)
        } catch (e: SecurityException) {
            Log.w("Revela", "Not allowed to switch the service on", e)
        }
    }

    private fun enabled(context: Context): Set<ComponentName> =
        Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            .split(':').mapNotNull(ComponentName::unflattenFromString).toSet()

    private fun write(context: Context, services: Set<ComponentName>) {
        val resolver = context.contentResolver
        Settings.Secure.putString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, services.joinToString(":") { it.flattenToString() })
        if (services.isNotEmpty()) Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
    }
}

/** Xiaomi starts an app again after its process ended only if the owner allows "Autostart". */
object Autostart {

    val exists: Boolean get() = listOf(Build.MANUFACTURER, Build.BRAND).any { it.lowercase() in setOf("xiaomi", "redmi", "poco") }

    /** Null if the phone doesn't say. */
    @SuppressLint("PrivateApi")
    fun isAllowed(context: Context): Boolean? = runCatching {
        val answer = Class.forName("android.miui.AppOpsUtils")
            .getMethod("getApplicationAutoStart", Context::class.java, String::class.java).invoke(null, context, context.packageName) as Int
        answer == 0
    }.getOrNull()

    val settings: Intent
        get() = Intent().setClassName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")
}
