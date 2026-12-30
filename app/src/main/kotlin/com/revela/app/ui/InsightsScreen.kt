package com.revela.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.revela.analysis.Chart
import com.revela.analysis.InsightTypes
import com.revela.app.AppTime
import com.revela.app.R
import com.revela.core.db.InsightEntity
import com.revela.core.db.Verdict
import org.json.JSONObject
import kotlin.math.roundToInt

private enum class Section(val title: String, val types: List<String>) {
    NOW("This week", listOf(InsightTypes.UNUSUAL_DAY, InsightTypes.WEEK_RECAP, InsightTypes.BASELINE_SNAPSHOT)),
    CHANGES("What changed", listOf(InsightTypes.SLEEP_SHIFT, InsightTypes.HABIT_SHIFT)),
    NIGHTS(
        "Nights and mornings",
        listOf(
            InsightTypes.SLEEP_WINDOW, InsightTypes.LATE_NIGHTS, InsightTypes.LAST_APP,
            InsightTypes.FIRST_APP, InsightTypes.EARLY_CHRONOTYPE,
        ),
    ),
    HABITS(
        "Your habits",
        listOf(
            InsightTypes.TOP_APPS, InsightTypes.EARLY_TOP_APPS, InsightTypes.PEAK_HOURS,
            InsightTypes.HEAVY_DAY, InsightTypes.WEEKEND_APP, InsightTypes.QUICK_CHECKS,
        ),
    ),
}

/** Feed order: pinned first, then by section. Types this version no longer produces are left out. */
private fun arrange(insights: List<InsightEntity>): List<Pair<String, List<InsightEntity>>> {
    val (pinned, rest) = insights.filter { it.type !in InsightTypes.MAP }.partition { it.pinned }
    return (listOf("Pinned" to pinned) + Section.entries.map { section ->
        section.title to rest.filter { it.type in section.types }.sortedBy { section.types.indexOf(it.type) }
    }).filter { it.second.isNotEmpty() }
}

/** The one to show on Today: something happening now, else something that changed. */
fun topInsight(insights: List<InsightEntity>): InsightEntity? =
    (Section.NOW.types + Section.CHANGES.types).firstNotNullOfOrNull { type ->
        insights.firstOrNull { it.type == type }
    }

@Composable
fun InsightsScreen(
    insights: List<InsightEntity>?,
    onDismiss: (InsightEntity) -> Unit,
    onTogglePin: (InsightEntity) -> Unit,
    onVerdict: (InsightEntity, Verdict?) -> Unit,
    wrong: List<InsightEntity> = emptyList(),
) {
    val sections = remember(insights) { insights?.let(::arrange) }
    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item { TabHeader("Insights") }
        if (sections?.isEmpty() == true) {
            item {
                SectionCard {
                    Text(
                        "The first insights appear after a full day. After two weeks Revela can " +
                            "tell your usual days, nights and apps apart from one-offs.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
        sections?.forEach { (title, items) ->
            item(key = title) { SectionTitle(title) }
            items(items, key = { it.id }) { insight ->
                FindingCard(insight, { onVerdict(insight, it) }, Modifier.animateItem()) {
                    CardMenu(insight.pinned, { onDismiss(insight) }, { onTogglePin(insight) })
                }
            }
        }
        if (wrong.isNotEmpty()) item(key = "wrong") { MarkedWrong(wrong) { onVerdict(it, null) } }
    }
}

/** Headline and detail are stored as the first line and the rest. */
@Composable
fun InsightText(insight: InsightEntity) {
    val headline = insight.text.substringBefore('\n')
    val detail = insight.text.substringAfter('\n', "")
    Text(headline, style = MaterialTheme.typography.titleMedium)
    if (detail.isNotEmpty()) {
        Spacer(Modifier.height(4.dp))
        Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** One finding with its evidence and the owner's verdict on it. */
@Composable
fun FindingCard(
    finding: InsightEntity,
    onVerdict: (Verdict?) -> Unit,
    modifier: Modifier = Modifier,
    /** What an experiment had to say about it. */
    tested: @Composable (() -> Unit)? = null,
    menu: @Composable () -> Unit = {},
) {
    val chart = remember(finding.statPayload) { parseChart(finding.statPayload) }
    val types = remember(finding.statPayload) { parseSessionTypes(finding) }
    SectionCard(modifier = modifier) {
        Row {
            Column(Modifier.weight(1f)) { InsightText(finding) }
            menu()
        }
        tested?.let {
            Spacer(Modifier.height(12.dp))
            it()
        }
        if (types.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            AppBars(types, icon = null)
            Spacer(Modifier.height(12.dp))
            Text(
                "Time per day. Quick check: under a minute. Reply: mostly messages. Search: mostly browser, search or maps. " +
                    "Wind down: the last hour before the phone rests.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        chart?.let {
            Spacer(Modifier.height(16.dp))
            if (finding.type == InsightTypes.TOP_APPS) {
                AppBars(it.labels.zip(it.values) { name, s -> AppTime(name, name, s) }, icon = null, emphasizeFirst = true)
            } else {
                InsightChart(it, finding.type)
            }
        }
        Spacer(Modifier.height(8.dp))
        VerdictRow(finding.verdict, onVerdict)
    }
}

/** Tapping the chosen answer again takes it back. */
@Composable
fun VerdictRow(verdict: Verdict?, onVerdict: (Verdict?) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(Verdict.TRUE to "True for me", Verdict.WRONG to "Wrong").forEach { (value, text) ->
            FilterChip(
                selected = verdict == value,
                onClick = { onVerdict(value.takeIf { verdict != value }) },
                label = { Text(text) },
            )
        }
    }
}

/** What the owner rejected, folded away, with a way back. */
@Composable
fun MarkedWrong(findings: List<InsightEntity>, onUndo: (InsightEntity) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column {
        TextButton(onClick = { open = !open }) { Text(if (open) "Hide what you marked wrong" else "Marked wrong (${findings.size})") }
        if (open) {
            findings.forEach { finding ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        finding.text.substringBefore('\n'),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f).padding(start = 12.dp),
                    )
                    TextButton(onClick = { onUndo(finding) }) { Text("Undo") }
                }
            }
        }
    }
}

@Composable
private fun InsightChart(chart: Chart, type: String) {
    BarChart(
        labels = chart.labels,
        values = chart.values,
        highlight = chart.highlight,
        format = {
            when (chart.unit) {
                "seconds" -> formatDuration(it)
                "percent" -> "${it.roundToInt()}%"
                else -> it.toInt().toString()
            }
        },
        describe = { i ->
            when {
                type == InsightTypes.PEAK_HOURS || type == InsightTypes.WEAK_HOURS -> formatHour(i)
                chart.labels[i].isNotEmpty() || chart.values.size <= 8 -> chart.labels[i]
                i == chart.values.lastIndex -> "Latest week"
                else -> "${chart.values.lastIndex - i} weeks ago"
            }
        },
    )
}

@Composable
private fun CardMenu(pinned: Boolean, onDismiss: () -> Unit, onTogglePin: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.offset(x = 12.dp, y = (-12).dp)) {
        IconButton(onClick = { open = true }) {
            Icon(painterResource(R.drawable.ic_more), contentDescription = "Options", tint = MaterialTheme.colorScheme.outline)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text(if (pinned) "Unpin" else "Pin to top") }, onClick = { open = false; onTogglePin() })
            DropdownMenuItem(text = { Text("Don't show again") }, onClick = { open = false; onDismiss() })
        }
    }
}

private fun parseSessionTypes(finding: InsightEntity): List<AppTime> {
    if (finding.type != InsightTypes.SESSION_TYPES) return emptyList()
    return runCatching {
        val payload = JSONObject(finding.statPayload)
        val rows = payload.getJSONArray("types")
        List(rows.length()) { i ->
            val row = rows.getJSONArray(i)
            val name = row.getString(0)
            val shown = if (name == "Long pull") "Long pull, over ${payload.getInt("longMinutes")}m" else name
            AppTime(name, "$shown · ${row.getDouble(1).roundToInt()}× a day".replace(" 0×", " <1×"), row.getDouble(2))
        }
    }.getOrDefault(emptyList())
}

private fun parseChart(payload: String): Chart? = runCatching {
    val json = JSONObject(payload).getJSONObject("chart")
    val labels = json.getJSONArray("labels")
    val values = json.getJSONArray("values")
    val highlight = json.getJSONArray("highlight")
    Chart(
        labels = List(labels.length()) { labels.getString(it) },
        values = List(values.length()) { values.getDouble(it) },
        highlight = List(highlight.length()) { highlight.getInt(it) }.toSet(),
        unit = json.getString("unit"),
    ).takeIf { it.values.isNotEmpty() }
}.getOrNull()
