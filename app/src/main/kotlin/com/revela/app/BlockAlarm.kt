package com.revela.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.revela.capture.Permissions
import com.revela.capture.SiteBlock

/** Says so when sites should be blocked but Android no longer lets Revela see the browser. */
class BlockAlarm(private val context: Context, private val block: SiteBlock) {

    fun check() = if (block.state.value.on && !Permissions.hasSiteAccess(context)) warn() else cancel()

    /** Known here before Android's own list says so. */
    fun onService(running: Boolean) = if (!running && block.state.value.on) warn() else cancel()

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
            .setContentText("Tap and switch Revela websites back on.")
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
    }
}

/** Runs right after an update. */
class UpdatedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        (context.applicationContext as? RevelaApp)?.container?.blockAlarm?.check()
    }
}
