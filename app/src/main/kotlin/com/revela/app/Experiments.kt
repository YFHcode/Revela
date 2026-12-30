package com.revela.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.revela.analysis.TestAction
import com.revela.analysis.TestDesign
import com.revela.core.model.DayKeys
import com.revela.core.model.Sites
import com.revela.insights.ExperimentProgress
import com.revela.insights.ExperimentRunner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.time.Instant
import java.time.ZoneId

/** Everything the Experiments screen shows. */
data class ExperimentsState(
    val progress: ExperimentProgress?,
    val ideas: List<Idea>,
    val finished: List<com.revela.insights.Experiment>,
    /** Days of history still needed before a first experiment. */
    val daysToGo: Int,
)

/** Tells the owner each day's plan, keeps track of it and announces the answer. */
class Experiments(
    private val context: Context,
    private val settings: SettingsStore,
    private val runner: () -> ExperimentRunner,
    private val text: ExperimentText,
) {

    private val _progress = MutableStateFlow<ExperimentProgress?>(null)
    val progress: StateFlow<ExperimentProgress?> = _progress

    suspend fun isRunning(): Boolean = runner().running() != null

    suspend fun start(design: TestDesign, now: Long = System.currentTimeMillis()) {
        runner().start(design, now)
        update(now, visible = true)
    }

    suspend fun goOn(id: Long, now: Long = System.currentTimeMillis()) {
        runner().goOn(id, now)
        update(now, visible = true)
    }

    suspend fun stop(id: Long, now: Long = System.currentTimeMillis()) {
        runner().stop(id, now)
        update(now, visible = true)
    }

    /** Shows what is stored right away; [update] follows once the latest sessions are in. */
    suspend fun load(now: Long = System.currentTimeMillis()) {
        if (_progress.value == null) _progress.value = runner().progress(now)
    }

    /** Sessions must be up to date. [visible] means the owner has Revela open and sees the plan there. */
    suspend fun update(now: Long = System.currentTimeMillis(), visible: Boolean) {
        val finished = runner().finishIfDue(now)
        val progress = runner().progress(now)
        _progress.value = progress
        val manager = NotificationManagerCompat.from(context)
        if (visible || progress?.isTestDay == null) manager.cancel(PLAN_ID)
        if (finished != null && !visible) {
            val back = if (finished.design.action == TestAction.MUTE) " If its notifications are still off, turn them back on, or leave them off if you liked it." else ""
            if (finished.design.isPrivate) notify(RESULT_ID, "Your experiment is done", "Open Revela to see the answer.")
            else notify(RESULT_ID, "Your experiment is done: ${text.verdict(finished.result?.verdict).lowercase()}", text.headline(finished.design, finished.result) + "." + back)
        }
        if (progress?.isTestDay == null) return
        val at = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault())
        val from = if (progress.experiment.design.action == TestAction.EVENING) 17 else 5
        val day = DayKeys.dayKey(now, at.zone)
        if (at.hour !in from..23 || settings.planShownFor == day) return
        settings.planShownFor = day
        // Usual days are announced too: otherwise the reminder itself would be part of the difference.
        if (visible) return
        if (progress.experiment.design.isPrivate) notify(PLAN_ID, "Today's plan is ready", "Open Revela to see what kind of day it is.")
        else notify(PLAN_ID, text.planTitle(progress), if (progress.isTestDay == true) text.question(progress.experiment.design) else text.planDetail(progress))
    }

    /** Private browsing is not named where others may see it. */
    private val TestDesign.isPrivate get() = listOfNotNull(app, target).any(Sites::isPrivate)

    private fun notify(id: Int, title: String, body: String) {
        if (!CheckIns.canNotify(context)) return // the map shows it instead
        val manager = NotificationManagerCompat.from(context)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Experiments", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "The plan for the day, once a day while an experiment runs, and its answer"
            },
        )
        val open = PendingIntent.getActivity(
            context, id, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_map)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .build()
        try {
            manager.notify(id, notification)
        } catch (e: SecurityException) {
            android.util.Log.w("Revela", "Notifications were switched off", e)
        }
    }

    companion object {
        private const val CHANNEL = "experiments"
        private const val PLAN_ID = 2
        private const val RESULT_ID = 3

        /** Android's own page for one app's notifications; Revela cannot switch them itself. */
        fun openNotificationSettings(context: Context, pkg: String) {
            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }.onFailure { android.util.Log.w("Revela", "No notification settings for $pkg", it) }
        }
    }
}
