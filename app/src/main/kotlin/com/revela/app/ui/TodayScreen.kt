package com.revela.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.revela.app.AppTime
import com.revela.app.R
import com.revela.app.TodayState
import com.revela.core.db.InsightEntity
import com.revela.core.model.DayKeys
import com.revela.core.model.DayType
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun TodayScreen(
    state: TodayState?,
    topInsight: InsightEntity?,
    refreshing: Boolean,
    paused: Boolean,
    icon: (String) -> Bitmap?,
    onOpenSettings: () -> Unit,
    onOpenInsights: () -> Unit,
    /** Today's websites; null while they are not recorded. */
    sites: List<AppTime>? = null,
    onOpenSites: () -> Unit = {},
) {
    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item {
            TabHeader("Today", overline = state?.let { formatDay(it.dayKey) }) {
                IconButton(onClick = onOpenSettings) {
                    Icon(painterResource(R.drawable.ic_settings), contentDescription = "Settings")
                }
            }
            // Always takes its space, so numbers do not jump when a refresh ends.
            Box(Modifier.fillMaxWidth().height(2.dp)) {
                if (refreshing) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
            }
        }
        if (state == null) return@LazyColumn

        if (paused) {
            item {
                SectionCard {
                    Text("Observation is paused, so nothing new is being recorded.", style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = onOpenSettings, contentPadding = PaddingValues(0.dp)) { Text("Open settings") }
                }
            }
        }
        item { Hero(state) }
        topInsight?.let { insight ->
            item {
                Card(onClick = onOpenInsights, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        InsightText(insight)
                        Spacer(Modifier.height(10.dp))
                        Text("All insights", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
        if (state.apps.isNotEmpty()) {
            item { SectionCard("Most used today") { AppBars(state.apps, icon) } }
        }
        sites?.let {
            item {
                SectionCard("Websites today") {
                    if (it.isEmpty()) Text("None so far.", style = MaterialTheme.typography.bodyMedium)
                    AppBars(it.take(5), icon)
                    Spacer(Modifier.height(8.dp))
                    TextButton(onClick = onOpenSites, contentPadding = PaddingValues(0.dp)) { Text("All websites") }
                }
            }
        }
        item { WeekCard(state) }
    }
}

@Composable
private fun Hero(state: TodayState) {
    SectionCard {
        Text("Screen time", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(formatDuration(state.screenSeconds.toDouble()), style = MaterialTheme.typography.displayMedium)
        state.versusUsual?.let {
            Text(versusText(it, state.dayKey), style = MaterialTheme.typography.bodyMedium)
        }
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Stat("First pickup", formatClockTime(state.firstUnlock), Modifier.weight(1f))
            Stat("Pickups", state.pickups.toString(), Modifier.weight(1f))
            Stat("Under 15 sec", state.quickChecks.toString(), Modifier.weight(1f))
        }
    }
}

private fun versusText(ratio: Double, dayKey: String): String {
    val day = if (DayKeys.dayType(dayKey) == DayType.WEEKEND) "weekend day" else "weekday"
    val percent = abs((ratio - 1) * 100).roundToInt()
    return when {
        ratio >= 2 -> "More than double a usual $day by this time"
        ratio >= 1.15 -> "$percent% more than a usual $day by this time"
        ratio <= 0.85 -> "$percent% less than a usual $day by this time"
        else -> "About the same as a usual $day by this time"
    }
}

@Composable
private fun Stat(label: String, value: String, modifier: Modifier) {
    Column(modifier) {
        Text(value, style = MaterialTheme.typography.titleLarge)
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun WeekCard(state: TodayState) {
    val past = state.week.dropLast(1).mapNotNull { it.second }
    SectionCard("Past seven days") {
        BarChart(
            labels = state.week.map { (date, _) -> if (date == LocalDate.parse(state.dayKey)) "Today" else weekdayShort(date) },
            values = state.week.map { it.second?.toDouble() },
            highlight = setOf(state.week.lastIndex),
            format = ::formatDuration,
        )
        if (past.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Text(
                "${formatDuration(past.average())} a day on average before today",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
