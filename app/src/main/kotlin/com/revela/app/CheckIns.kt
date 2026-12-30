package com.revela.app

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.revela.analysis.CheckInAnswer
import com.revela.analysis.CheckInKind
import com.revela.analysis.CheckInPlanner
import com.revela.analysis.CheckInQuestion
import com.revela.analysis.Episodes
import com.revela.analysis.SessionRow
import com.revela.core.db.RevelaDatabase
import com.revela.core.model.AppPackages
import com.revela.core.model.CollectorSource
import com.revela.core.model.DayKeys
import com.revela.core.model.EventLog
import com.revela.core.model.EventType
import com.revela.core.model.RawEvent
import com.revela.insights.SignalReader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.time.ZoneId
import kotlin.random.Random

/** Asks the few questions the phone cannot answer by itself, and records the answers. */
class CheckIns(
    private val context: Context,
    private val settings: SettingsStore,
    private val database: () -> RevelaDatabase,
    private val eventLog: () -> EventLog,
    private val label: (String) -> String,
) {

    private val _pending = MutableStateFlow(current(System.currentTimeMillis()))

    /** The latest question, while its moment is still fresh in memory. */
    val pending: StateFlow<CheckInQuestion?> = _pending

    fun refresh(now: Long = System.currentTimeMillis()) {
        _pending.value = current(now)
        if (_pending.value == null) NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
    }

    private fun current(now: Long) = settings.openQuestion?.takeIf { settings.questionsEnabled && now - it.askedTs in 0 until FRESH_MS }

    /** Sessions must be up to date. */
    suspend fun maybeAsk(now: Long = System.currentTimeMillis(), chance: Double = Random.nextDouble()) {
        refresh(now)
        if (!settings.questionsEnabled) return
        val zone = ZoneId.systemDefault()
        val today = DayKeys.dayKey(now, zone)
        val asked = settings.askedQuestions.filter { DayKeys.dayKey(it.askedTs, zone) == today }
        val episodes = Episodes.build(
            database().sessionDao().since(today).filterNot { AppPackages.isAlarmClock(it.appPkg) }
                .map { SessionRow(it.appPkg, it.startTs, it.endTs) },
            zone,
        )
        val question = CheckInPlanner.next(now, zone, episodes, asked, chance) ?: return
        settings.askedQuestions = asked + question
        settings.openQuestion = question
        _pending.value = question
        notify(question)
    }

    /** Records [answer] for [question]; null means it was waved away. */
    suspend fun answer(question: CheckInQuestion, answer: CheckInAnswer?, now: Long = System.currentTimeMillis()) {
        if (answer != null) {
            eventLog().appendAndAdvance(
                events = listOf(
                    RawEvent(
                        ts = now,
                        type = EventType.CHECK_IN,
                        appPkg = question.app,
                        payload = SignalReader.payload(question.kind, answer, question.aboutTs),
                        source = CollectorSource.CHECK_IN,
                    ),
                ),
                cursorKey = "check_in.last",
                cursorValue = now,
            )
        }
        if (settings.openQuestion?.aboutTs == question.aboutTs) settings.openQuestion = null
        refresh(now)
    }

    fun text(question: CheckInQuestion): String = when (question.kind) {
        CheckInKind.WHY -> "Why did you just pick up the phone?"
        CheckInKind.MOOD -> "How do you feel after ${question.seconds / 60} minutes in ${label(question.app)}?"
        CheckInKind.ENERGY -> "How is your energy this morning?"
    }

    private fun notify(question: CheckInQuestion) {
        if (!canNotify(context)) return // the map shows it instead
        val manager = NotificationManagerCompat.from(context)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Quick questions", NotificationManager.IMPORTANCE_LOW).apply {
                description = "A few one-tap questions a day, without sound"
            },
        )
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_map)
            .setContentTitle(text(question))
            .setContentIntent(open)
            .setTimeoutAfter(FRESH_MS)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
        // Android shows three buttons at most; "Don't know" is one tap further, inside Revela.
        val answers = question.kind.answers.filter { it != CheckInAnswer.UNSURE }
        if (answers.size < question.kind.answers.size) builder.setContentText("Don't know? Tap here.")
        answers.forEach { answer ->
            val intent = Intent(context, CheckInReceiver::class.java)
                .putExtra(CheckInReceiver.ANSWER, answer.name).putExtra(CheckInReceiver.ABOUT, question.aboutTs)
            builder.addAction(
                0, label(answer),
                PendingIntent.getBroadcast(context, answer.ordinal, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
            )
        }
        try {
            manager.notify(NOTIFICATION_ID, builder.build())
        } catch (e: SecurityException) {
            android.util.Log.w("Revela", "Notifications were switched off", e)
        }
    }

    companion object {
        private const val CHANNEL = "questions"
        private const val NOTIFICATION_ID = 1
        private const val FRESH_MS = 60 * 60 * 1000L

        fun canNotify(context: Context): Boolean = NotificationManagerCompat.from(context).areNotificationsEnabled() &&
            (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

        fun label(answer: CheckInAnswer): String = when (answer) {
            CheckInAnswer.REPLY -> "To reply"
            CheckInAnswer.NEED -> "Needed it"
            CheckInAnswer.BORED -> "Bored"
            CheckInAnswer.UNSURE -> "Don't know"
            CheckInAnswer.BETTER -> "Better"
            CheckInAnswer.SAME -> "Same"
            CheckInAnswer.WORSE -> "Worse"
            CheckInAnswer.LOW -> "Low"
            CheckInAnswer.OKAY -> "Okay"
            CheckInAnswer.HIGH -> "High"
        }
    }
}

/** An answer tapped in the notification. */
class CheckInReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val checkIns = (context.applicationContext as? RevelaApp)?.container?.checkIns ?: return
        val answer = CheckInAnswer.entries.firstOrNull { it.name == intent.getStringExtra(ANSWER) } ?: return
        val question = checkIns.pending.value?.takeIf { it.aboutTs == intent.getLongExtra(ABOUT, 0) && answer in it.kind.answers }
        if (question == null) {
            checkIns.refresh()
            return
        }
        val work = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                checkIns.answer(question, answer)
            } finally {
                work.finish()
            }
        }
    }

    companion object {
        const val ANSWER = "answer"
        const val ABOUT = "about"
    }
}
