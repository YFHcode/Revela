package com.revela.app

import com.revela.analysis.SessionRow
import com.revela.analysis.SiteReport
import com.revela.analysis.SiteSplitter
import com.revela.analysis.SiteStat
import com.revela.analysis.SiteVisit
import com.revela.core.model.DayKeys
import com.revela.core.model.Sites
import java.time.ZoneId

/** Everything the Websites screen shows, over the last four weeks. */
data class SitesState(
    val open: List<SiteStat>,
    /** From private tabs; their names stay hidden until the owner asks. */
    val hidden: List<SiteStat>,
    /** Today's sites, without private ones. */
    val today: List<AppTime>,
    val ignored: List<String>,
    /** Nothing was ever recorded. */
    val isEmpty: Boolean,
    private val names: Map<String, String>,
) {
    /** [key] in words, for the lines about what comes before and after a site. */
    fun name(key: String, showPrivate: Boolean): String =
        if (Sites.isPrivate(key) && !showPrivate) Sites.name(Sites.PRIVATE_BROWSING)!! else names[key] ?: key

    companion object {
        fun build(sessions: List<SessionRow>, visits: List<SiteVisit>, ignored: List<String>, now: Long, zone: ZoneId, label: (String) -> String): SitesState {
            val split = SiteSplitter(visits) { if (it.isPrivate) Sites.privateKey(it.host) else Sites.key(it.host) }.split(sessions)
            val (hidden, open) = SiteReport.build(split, zone).filter { it.seconds > 0 }.partition { Sites.isPrivate(it.key) }
            val today = DayKeys.dayKey(now, zone)
            return SitesState(
                open = open,
                hidden = hidden,
                today = SiteReport.build(split.filter { DayKeys.dayKey(it.startTs, zone) == today }, zone)
                    .filter { !Sites.isPrivate(it.key) && it.seconds >= 60 }.map { AppTime(it.key, label(it.key), it.seconds.toDouble()) },
                ignored = ignored,
                isEmpty = visits.isEmpty(),
                names = split.map { it.appPkg }.distinct().associateWith(label),
            )
        }
    }
}
