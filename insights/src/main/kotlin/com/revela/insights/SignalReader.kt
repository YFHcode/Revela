package com.revela.insights

import com.revela.analysis.CheckIn
import com.revela.analysis.CheckInAnswer
import com.revela.analysis.CheckInKind
import com.revela.analysis.Notice
import com.revela.analysis.SiteVisit
import com.revela.core.db.EventEntity
import com.revela.core.db.RevelaDatabase
import com.revela.core.db.SiteVisitEntity
import com.revela.core.model.EventType
import org.json.JSONObject

fun SiteVisitEntity.toVisit() = SiteVisit(host, isPrivate, browser, startTs, endTs)

/** Turns logged notifications and answers into what the engines read. */
class SignalReader(private val db: RevelaDatabase) {

    suspend fun notices(fromTs: Long): List<Notice> {
        val removed = db.eventDao().ofTypeSince(EventType.NOTIFICATION_REMOVED, fromTs)
            .mapNotNull { e -> e.json()?.let { Triple(it.optString("k"), e.ts, it.optString("how")) } }
            .groupBy { it.first }
        return db.eventDao().ofTypeSince(EventType.NOTIFICATION, fromTs)
            .distinctBy { Triple(it.ts, it.appPkg, it.payload) }
            .mapNotNull { e ->
                val end = removed[e.json()?.optString("k").orEmpty()]?.firstOrNull { it.second >= e.ts }?.third
                Notice(
                    ts = e.ts,
                    appPkg = e.appPkg ?: return@mapNotNull null,
                    contactId = e.entityId,
                    // Cleared by its own app says nothing: read there, or read on a computer.
                    opened = when (end) { "tapped" -> true; "swiped" -> false; else -> null },
                )
            }
    }

    suspend fun checkIns(): List<CheckIn> = db.eventDao().ofTypeSince(EventType.CHECK_IN, 0).mapNotNull { e ->
        runCatching {
            val json = e.json()!!
            CheckIn(CheckInKind.valueOf(json.getString("q")), json.getLong("about"), e.appPkg!!, CheckInAnswer.valueOf(json.getString("a")))
        }.getOrNull()
    }

    private fun EventEntity.json(): JSONObject? = payload?.let { runCatching { JSONObject(it) }.getOrNull() }

    companion object {
        fun payload(kind: CheckInKind, answer: CheckInAnswer, aboutTs: Long): String =
            JSONObject().put("q", kind.name).put("a", answer.name).put("about", aboutTs).toString()
    }
}
