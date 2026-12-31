package com.revela.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.revela.capture.Permissions
import com.revela.capture.SiteBlock
import com.revela.capture.SiteRepair
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Steps in when sites should be blocked but Android no longer runs the service that does it:
 * repairs it if the owner has allowed that, and says so if not.
 */
class BlockAlarm(
    private val context: Context,
    private val block: SiteBlock,
    private val scope: CoroutineScope,
    private val works: () -> Boolean = { Permissions.hasSiteAccess(context) },
) {
    private val one = Mutex()

    private val isDown get() = block.state.value.on && !works()

    fun check(): Job = scope.launch { checkNow() }

    suspend fun checkNow() = one.withLock {
        // Android starts the service a moment after the app, and usually brings it back by itself.
        if (staysDown(if (SiteRepair.isAllowed(context)) SOON_S else PATIENCE_S) && SiteRepair.isAllowed(context)) {
            SiteRepair.offAndOn(context)
            // Turned off with the code in the meantime? Then nothing is left to repair, and nothing gets blocked.
            staysDown(PATIENCE_S)
        }
        if (isDown) warn() else cancel()
    }

    private suspend fun staysDown(seconds: Int): Boolean {
        repeat(seconds) {
            if (!isDown) return false
            delay(1_000)
        }
        return isDown
    }

    fun onService(running: Boolean) {
        if (running) cancel() else check()
    }

    fun cancel() = NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)

    private fun warn() {
        if (!CheckIns.canNotify(context)) return // the screen says it too
        val manager = NotificationManagerCompat.from(context)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Blocked sites", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(
            context, NOTIFICATION_ID, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_map)
            .setContentTitle("Blocking has stopped working")
            .setContentText("Tap, open Revela websites, and switch it off and on again.")
            .setStyle(NotificationCompat.BigTextStyle())
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .build()
        try {
            manager.notify(NOTIFICATION_ID, notification)
        } catch (e: SecurityException) {
            Log.w("Revela", "Notifications were switched off", e)
        }
    }

    private companion object {
        const val CHANNEL = "blocking"
        const val NOTIFICATION_ID = 7
        const val PATIENCE_S = 15

        /** After an update Android may put the app to sleep ten seconds later. */
        const val SOON_S = 4
    }
}

/** Runs right after an update. */
class UpdatedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        (context.applicationContext as? RevelaApp)?.container?.blockAlarm?.check() ?: return
        // Keeps the app awake for as long as a receiver may; what takes longer goes on with the next capture.
        val result = goAsync()
        Handler(Looper.getMainLooper()).postDelayed(result::finish, 9_000)
    }
}
