package com.revela.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.revela.analysis.DayParts
import com.revela.app.RhythmState
import kotlin.math.roundToInt

/** What a typical weekday and weekend day look like, part by part. */
@Composable
fun RhythmScreen(state: RhythmState?, icon: (String) -> Bitmap?) {
    var weekend by rememberSaveable { mutableStateOf(false) }
    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item { TabHeader("Your typical day", overline = "Last four weeks") }
        if (state == null) return@LazyColumn
        if (state.isEmpty) {
            item {
                SectionCard {
                    Text("Your typical day appears here after about a week.", style = MaterialTheme.typography.bodyMedium)
                }
            }
            return@LazyColumn
        }
        item {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf("Weekdays", "Weekends").forEachIndexed { i, title ->
                    SegmentedButton(
                        selected = weekend == (i == 1),
                        onClick = { weekend = i == 1 },
                        shape = SegmentedButtonDefaults.itemShape(i, 2),
                    ) { Text(title) }
                }
            }
        }
        val parts = if (weekend) state.weekend else state.weekday
        if (parts.isEmpty()) {
            item { SectionCard { Text("Not enough of these days yet.", style = MaterialTheme.typography.bodyMedium) } }
        }
        items(parts, key = { it.part }) { PartCard(it, state.names, icon) }
        item { SectionCard("When you're on your phone") { WeekHeatmap(state.heat) } }
    }
}

@Composable
private fun PartCard(summary: DayParts.Summary, names: Map<String, String>, icon: (String) -> Bitmap?) {
    val title = when (summary.part) {
        DayParts.Part.MORNING -> "Morning"
        DayParts.Part.AFTERNOON -> "Afternoon"
        DayParts.Part.EVENING -> "Evening"
        DayParts.Part.NIGHT -> "After midnight"
    }
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(
                    "${formatHour(summary.part.hours.first)} to ${formatHour(summary.part.hours.last + 1)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(formatDuration(summary.secondsPerDay), style = MaterialTheme.typography.titleLarge)
        }
        val apps = summary.apps.filter { it.secondsPerDay >= 60 }
        if (apps.isEmpty()) return@SectionCard
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            apps.forEach { app ->
                val name = names[app.appPkg] ?: app.appPkg
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    AppIcon(app.appPkg, name, icon, size = 28)
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text(name, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            formatDuration(app.secondsPerDay),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            repeat(3 - apps.size) { Spacer(Modifier.weight(1f)) }
        }
        summary.signature?.let {
            Spacer(Modifier.height(12.dp))
            Text(
                "${names[it] ?: it} stands out here, with ${times(summary.signatureLift)} its usual share of your time.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun times(lift: Double): String = if (lift < 1.75) "one and a half times" else if (lift < 2.5) "twice" else "${lift.roundToInt()} times"
