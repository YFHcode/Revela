package com.revela.app.ui

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

fun formatDuration(seconds: Double): String {
    val minutes = (seconds / 60).roundToInt()
    return when {
        minutes >= 60 && minutes % 60 == 0 -> "${minutes / 60}h"
        minutes >= 60 -> "${minutes / 60}h ${minutes % 60}m"
        minutes > 0 || seconds < 1 -> "${minutes}m"
        else -> "<1m"
    }
}

private val TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm")

// The interface is English, so dates are too, whatever the phone's language.
private val DAY_FORMAT = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ENGLISH)

fun formatClockTime(ts: Long?): String =
    ts?.let { TIME_FORMAT.format(Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault())) } ?: "–"

private val DAY_TIME_FORMAT = DateTimeFormatter.ofPattern("EEEE d MMMM, HH:mm", Locale.ENGLISH)

fun formatDayTime(ts: Long): String = DAY_TIME_FORMAT.format(Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault()))

fun formatDay(dayKey: String): String = DAY_FORMAT.format(LocalDate.parse(dayKey))

fun formatHour(hour: Int): String = "%02d:00".format(Locale.US, hour % 24)

fun weekdayShort(date: LocalDate): String = date.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)

/** Starts with a capital, unless that would misspell a website. */
fun String.asSentence(): String = if ('.' in substringBefore(' ').trimEnd('.', ',')) this else replaceFirstChar { it.uppercase() }
