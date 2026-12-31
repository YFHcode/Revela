package com.revela.insights

import com.revela.analysis.AppDayRow
import com.revela.analysis.CheckInKind
import com.revela.analysis.CommsEngine
import com.revela.analysis.ContactDay
import com.revela.analysis.ContactRef
import com.revela.analysis.DayBook
import com.revela.analysis.DayRow
import com.revela.analysis.EarlyEngine
import com.revela.analysis.Episodes
import com.revela.analysis.HabitEngine
import com.revela.analysis.HourRow
import com.revela.analysis.InsightDraft
import com.revela.analysis.InsightTypes
import com.revela.analysis.MapEngine
import com.revela.analysis.Night
import com.revela.analysis.Nights
import com.revela.analysis.PlaceDay
import com.revela.analysis.PlaceEngine
import com.revela.analysis.PlaceRef
import com.revela.analysis.SeriesBuilder
import com.revela.analysis.SessionRow
import com.revela.analysis.SiteHistory
import com.revela.analysis.Stay
import com.revela.analysis.TestAction
import com.revela.analysis.WhyEngine
import com.revela.core.db.DaySignal
import com.revela.core.db.EntityKind
import com.revela.core.db.RevelaDatabase
import com.revela.core.db.Verdict
import com.revela.core.db.WatermarkEntity
import com.revela.core.model.AppPackages
import com.revela.core.model.DayKeys
import com.revela.core.model.Sites
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Reads rollup summaries, runs the insight engines (statistics only) and makes
 * the feed match their output. Of the raw log it reads only notification times and
 * the owner's answers; it never touches the network.
 */
class AnalysisRunner(
    private val db: RevelaDatabase,
    private val appLabel: (String) -> String,
    /** Whether the owner can open an app at all; parts of the phone and of other apps have no icon to tap. */
    private val canOpen: (String) -> Boolean = { true },
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
) {

    private val mutex = Mutex()

    /** Skips the work if the feed was refreshed recently by the current rules. */
    suspend fun runIfStale(now: Long = System.currentTimeMillis()) {
        val last = db.watermarkDao().value(LAST_RUN_KEY) ?: 0
        val current = db.watermarkDao().value(VERSION_KEY) == RULES_VERSION
        if (current && now - last in 0 until STALE_AFTER_MS) return
        runOnce(now)
    }

    suspend fun runOnce(now: Long = System.currentTimeMillis()) = mutex.withLock {
        val summaries = db.daySummaryDao().all()
        if (summaries.isEmpty()) return@withLock
        val zoneId = zone()
        val todayKey = DayKeys.dayKey(now, zoneId)
        val days = summaries.map {
            DayRow(it.date, it.totalScreenTimeS, it.pickupCount, it.reflexCheckCount)
        }
        val appDays = db.usageDailyDao().all().map { AppDayRow(it.date, it.appPkg, it.totalSeconds) }

        val drafts = if (days.count { it.dayKey < todayKey } < HabitEngine.MIN_DAYS) {
            val firstUnlocks = summaries.mapNotNull { day ->
                day.firstUnlock?.let { DayKeys.dayType(day.date) to minuteOfDay(it, zoneId) }
            }
            EarlyEngine().generate(SeriesBuilder.build(days, appDays, appLabel), firstUnlocks, todayKey, now)
        } else {
            val today = LocalDate.parse(todayKey)
            val seen = db.sessionDao().since(today.minusDays(NIGHTS_DAYS).toString())
                .filterNot { AppPackages.isAlarmClock(it.appPkg) }
                .map { SessionRow(it.appPkg, it.startTs, it.endTs) }
            val nights = Nights.find(seen, zoneId)
            val passing = seen.map { it.appPkg }.toSet().filterNot(canOpen).toSet()
            // What flashes by on the way from one app to the next is no stop of its own.
            val sessions = seen.filterNot {
                it.appPkg in AppPackages.SYSTEM_UI || it.appPkg in passing && it.endTs - it.startTs < Episodes.JOIN_MS
            }
            val signals = whyInput(sessions, nights, today, now, zoneId)
            val why = WhyEngine(appLabel, signals)
            val confirmed = db.insightDao().keysWith(Verdict.TRUE).toSet()
            val rejected = db.insightDao().keysWith(Verdict.WRONG).toSet()
            fun map(sessions: List<SessionRow>, nights: List<Night>) = MapEngine(appLabel)
                .generate(MapEngine.Input(sessions, nights, todayKey, now, zoneId, confirmed, rejected, why::triggerOf))
            HabitEngine(appLabel).generate(
                HabitEngine.Input(
                    days = days,
                    appDays = appDays,
                    hours = db.usageHourlyDao().since(today.minusDays(28).toString()).first()
                        .map { HourRow(it.date, it.hour, it.appPkg, it.totalSeconds) },
                    nights = nights,
                    todayKey = todayKey,
                    now = now,
                ),
            ) + withSites(map(sessions, nights) + why.generate(), sessions, nights, signals, ::map)
        }

        InsightWriter(db).replaceFeed(drafts + peopleAndPlaces(todayKey, now), now)
        db.watermarkDao().upsert(WatermarkEntity(LAST_RUN_KEY, now))
        db.watermarkDao().upsert(WatermarkEntity(VERSION_KEY, RULES_VERSION))
    }

    /**
     * Adds what is known about websites. They are looked at on their own, over the days on which
     * they were recorded only: earlier days would all look like days without them.
     */
    private suspend fun withSites(
        apps: List<InsightDraft>,
        sessions: List<SessionRow>,
        nights: List<Night>,
        signals: WhyEngine.Input,
        map: (List<SessionRow>, List<Night>) -> List<InsightDraft>,
    ): List<InsightDraft> {
        val from = sessions.firstOrNull()?.startTs ?: return apps
        val history = SiteHistory(db.siteDao().since(from).map { it.toVisit() }, sessions, signals.zone)
        if (history.firstDay == null) return apps
        val split = history.split(sessions).filter { history.covers(DayKeys.dayKey(it.startTs, signals.zone)) }
        val episodes = Episodes.build(split, signals.zone).filter { it.dayKey < signals.todayKey }
        val byStart = episodes.associateBy { it.startTs }
        val siteSignals = signals.copy(
            episodes = episodes,
            // The question named the browser; the answer is about the site that filled it.
            checkIns = signals.checkIns.map { answer ->
                val site = byStart[answer.aboutTs]?.takeIf { answer.kind == CheckInKind.MOOD && answer.app in AppPackages.READABLE_BROWSERS }
                    ?.let { e -> e.visits.filter { Sites.isSite(it.appPkg) }.maxByOrNull { it.seconds } }
                if (site == null) answer else answer.copy(app = site.appPkg)
            },
        )
        fun names(draft: InsightDraft, key: String) = key in draft.dedupeKey
        val sites = (map(split, nights.filter { history.covers(it.morning.minusDays(1).toString()) }) + WhyEngine(appLabel, siteSignals).generate())
            .filter { names(it, Sites.key("")) || names(it, Sites.PRIVATE_BROWSING) }
        val loops = sites.filter { it.type == InsightTypes.LOOP }.sortedByDescending { it.confidence }.take(MAX_SITE_LOOPS)
        val found = sites.filter { it.type != InsightTypes.LOOP } + loops
        // Once the sites are known, "the browser" no longer says anything, unless most of the time there is still open.
        val shown = loops.map { JSONObject(it.statPayload).getString("app") }.toSet()
        val inBrowser = Episodes.build(sessions, signals.zone).filter { it.dayKey < signals.todayKey && history.covers(it.dayKey) }
            .map { e -> AppPackages.READABLE_BROWSERS.sumOf { e.secondsIn(it) } }.filter { it >= DayBook.SHORT_S }.sum()
        val onShown = episodes.map { e -> shown.sumOf { e.secondsIn(it) } }.filter { it >= DayBook.SHORT_S }.sum()
        val explained = found.map { it.type }.toSet() - setOfNotNull(InsightTypes.LOOP.takeIf { onShown * 2 < inBrowser })
        return apps.filterNot { it.type in explained && AppPackages.READABLE_BROWSERS.any { browser -> names(it, browser) } } + found
    }

    private suspend fun whyInput(sessions: List<SessionRow>, nights: List<Night>, today: LocalDate, now: Long, zoneId: ZoneId): WhyEngine.Input {
        val from = today.minusDays(NIGHTS_DAYS)
        val fromTs = from.atStartOfDay(zoneId).toInstant().toEpochMilli()
        val contacts = db.trackedEntityDao().byKind(EntityKind.CONTACT).associate { it.id to it.displayName }
        val signals = SignalReader(db)
        // "3 messages from 2 chats" notifications are titled with the app itself.
        val notices = signals.notices(fromTs).map { n ->
            if (n.contactId != null && contacts[n.contactId] == appLabel(n.appPkg)) n.copy(contactId = null) else n
        }
        val days = db.daySignalDao().since(from.toString()).groupBy({ it.kind }, { it.date to it.value })
        return WhyEngine.Input(
            episodes = Episodes.build(sessions, zoneId).filter { it.dayKey < today.toString() },
            todayKey = today.toString(),
            now = now,
            zone = zoneId,
            nights = nights,
            notices = notices,
            contacts = contacts,
            checkIns = signals.checkIns(),
            stays = db.placeVisitDao().since(fromTs).map { Stay(it.placeId, it.startTs, it.endTs) },
            places = db.trackedEntityDao().byKind(EntityKind.PLACE).associate { it.id to it.displayName },
            busyMinutes = days[DaySignal.BUSY_MINUTES].orEmpty().toMap(),
            steps = days[DaySignal.STEPS].orEmpty().toMap(),
        )
    }

    private suspend fun peopleAndPlaces(todayKey: String, now: Long): List<InsightDraft> {
        val contacts = db.trackedEntityDao().byKind(EntityKind.CONTACT)
            .associate { it.id to ContactRef(it.id, it.displayName) }
        val places = db.trackedEntityDao().byKind(EntityKind.PLACE).associate {
            it.id to PlaceRef(
                placeId = it.id,
                label = it.displayName,
                isHomeOrWork = it.placeLabel == "HOME" || it.placeLabel == "WORK",
            )
        }
        // One row per contact and day: the same person may write in several apps.
        val contactDays = db.commsDailyDao().all()
            .filter { AppPackages.isMessaging(it.appPkg) }
            // "3 messages from 2 chats" notifications are titled with the app itself.
            .filter { contacts[it.contactId]?.label != appLabel(it.appPkg) }
            .groupBy { it.date to it.contactId }
            .map { (key, rows) ->
                val histograms = rows.map { parseHistogram(it.byHourHistogram) }
                ContactDay(
                    dayKey = key.first,
                    contactId = key.second,
                    msgCount = rows.sumOf { it.msgNotifCount },
                    byHour = IntArray(24) { h -> histograms.sumOf { it[h] } },
                )
            }
        val placeDays = db.placeDailyDao().all().map { PlaceDay(it.date, it.placeId, it.dwellSeconds) }
        val muting = db.experimentDao().all().first().map(Experiment::of)
            .filter { it.design.action == TestAction.MUTE && AppPackages.isMessaging(it.design.app) }
        val muted = muting.flatMap { it.testDays }.map { it.toString() }.toSet()
        // Someone who keeps an app silent afterwards still hears from everyone; Revela just can't see it.
        val seen = db.commsDailyDao().all().groupBy({ it.appPkg }, { it.date }).mapValues { it.value.max() }
        val silent = muting.map { it.design.app }.filter { app -> (seen[app] ?: "") < LocalDate.parse(todayKey).minusDays(7).toString() }.toSet()
        val unseen = db.commsDailyDao().all().filter { it.appPkg in silent }.map { "drift:${it.contactId}" }.toSet()
        return CommsEngine().generate(contactDays, contacts, todayKey, now, muted).filter { it.dedupeKey !in unseen } +
            PlaceEngine().generate(placeDays, places, todayKey, now)
    }

    private fun parseHistogram(json: String): IntArray {
        val arr = runCatching { JSONArray(json) }.getOrNull() ?: return IntArray(24)
        return IntArray(24) { if (it < arr.length()) arr.optInt(it) else 0 }
    }

    private fun minuteOfDay(ts: Long, zoneId: ZoneId): Double {
        val t = Instant.ofEpochMilli(ts).atZone(zoneId)
        return (t.hour * 60 + t.minute).toDouble()
    }

    private companion object {
        /** Bump when insight rules change, so the feed is rebuilt on the next open. */
        const val RULES_VERSION = 7L
        const val VERSION_KEY = "analysis.rules_version"
        const val LAST_RUN_KEY = "analysis.last_run"
        const val STALE_AFTER_MS = 60 * 60 * 1000L
        const val NIGHTS_DAYS = 125L
        const val MAX_SITE_LOOPS = 3
    }
}
