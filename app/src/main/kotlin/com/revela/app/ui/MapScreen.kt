package com.revela.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.revela.app.Loop
import com.revela.app.MapState
import com.revela.app.R
import com.revela.core.db.InsightEntity
import com.revela.core.db.Verdict
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

@Composable
fun MapScreen(
    state: MapState?,
    refreshing: Boolean,
    icon: (String) -> Bitmap?,
    onOpenLoop: (Loop) -> Unit,
    onOpenSettings: () -> Unit,
    onVerdict: (InsightEntity, Verdict?) -> Unit,
) {
    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item {
            TabHeader("Your map") {
                IconButton(onClick = onOpenSettings) {
                    Icon(painterResource(R.drawable.ic_settings), contentDescription = "Settings")
                }
            }
            Box(Modifier.fillMaxWidth().height(2.dp)) {
                if (refreshing) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
            }
        }
        if (state == null) return@LazyColumn

        if (state.loops.isEmpty()) {
            item {
                SectionCard {
                    Text(
                        if (state.findings.isEmpty()) {
                            "Your map appears after two weeks of use. Until then, Today and Insights show what is known so far."
                        } else {
                            "No loop stands out yet. One appears here when the same path keeps repeating."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        } else {
            item(key = "flow") {
                SectionCard {
                    FlowMap(state, icon, onOpenLoop)
                }
            }
            item(key = "loops") { SectionTitle("Your strongest loops") }
            items(state.loops, key = { it.id }) { loop -> LoopCard(loop, Modifier.animateItem()) { onOpenLoop(loop) } }
        }
        if (state.findings.isNotEmpty()) {
            item(key = "how") { SectionTitle("How it works") }
            items(state.findings, key = { it.id }) { finding ->
                FindingCard(finding, onVerdict = { onVerdict(finding, it) }, modifier = Modifier.animateItem())
            }
        }
        if (state.wrong.isNotEmpty()) {
            item(key = "wrong") { MarkedWrong(state.wrong) { onVerdict(it, null) } }
        }
    }
}

@Composable
private fun LoopCard(loop: Loop, modifier: Modifier, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            InsightText(loop.finding)
            val notes = listOfNotNull(
                trendText(loop.trend),
                "True for you".takeIf { loop.finding.verdict == Verdict.TRUE },
            )
            if (notes.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { notes.forEach { Tag(it) } }
            }
        }
    }
}

private fun trendText(trend: String): String? = when (trend) {
    "new" -> "New these four weeks"
    "growing" -> "Growing"
    "fading" -> "Fading"
    else -> null
}

@Composable
private fun Tag(text: String) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(6.dp)) {
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

// --- The drawing -------------------------------------------------------------

/** An app that holds the owner (or keeps calling them back), with every loop that leads to it. */
private class Hold(val app: String, val isCheck: Boolean, val loops: List<Loop>)

/** Ways in on the left, what holds you in the middle, what it adds up to on the right. */
@Composable
private fun FlowMap(state: MapState, icon: (String) -> Bitmap?, onOpenLoop: (Loop) -> Unit) {
    val holds = remember(state.loops) {
        state.loops.groupBy { it.app to it.isCheck }.map { (key, loops) -> Hold(key.first, key.second, loops) }
    }
    val doors = remember(holds) {
        // In the order of what they lead to, so lines cross as little as possible.
        holds.flatMapIndexed { i, hold -> hold.loops.map { it.entry to i } }
            .groupBy({ it.first }, { it.second }).entries.sortedBy { it.value.average() }.map { it.key }
    }
    val line = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
    val quiet = MaterialTheme.colorScheme.outlineVariant

    Row(Modifier.fillMaxWidth()) {
        listOf("You open" to TextAlign.Start, "It holds you" to TextAlign.Center, "It adds up to" to TextAlign.End).forEach { (title, align) ->
            Text(
                title,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = align,
                modifier = Modifier.weight(1f),
            )
        }
    }
    Spacer(Modifier.height(8.dp))
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val height = ROW * maxOf(holds.size, doors.size)
        val middleX = (maxWidth - NODE) / 2
        val rightX = maxWidth - EFFECT
        fun y(index: Int, count: Int): Dp = height / count * index + (height / count - ROW) / 2

        Canvas(Modifier.fillMaxWidth().height(height)) {
            fun link(fromX: Dp, fromY: Dp, toX: Dp, toY: Dp, strong: Boolean, width: Dp) {
                val (x1, y1, x2, y2) = listOf(fromX, fromY + ICON_CENTER, toX, toY + ICON_CENTER).map { it.toPx() }
                val path = Path().apply {
                    moveTo(x1, y1)
                    cubicTo((x1 + x2) / 2, y1, (x1 + x2) / 2, y2, x2, y2)
                }
                drawPath(path, if (strong) line else quiet, style = Stroke(width.toPx(), cap = StrokeCap.Round))
            }
            holds.forEachIndexed { h, hold ->
                val holdY = y(h, holds.size)
                hold.loops.forEach { loop ->
                    val doorY = y(doors.indexOf(loop.entry), doors.size)
                    val width = (2 * sqrt(loop.perWeek)).coerceIn(2.0, 12.0).dp
                    link((NODE + ICON) / 2 + GAP, doorY, middleX + (NODE - ICON) / 2 - GAP, holdY, true, width)
                }
                link(middleX + (NODE + ICON) / 2 + GAP, holdY, rightX, holdY, false, 2.dp)
            }
        }
        doors.forEachIndexed { i, door ->
            val name = door?.let(state::name) ?: "Anything"
            Node(Modifier.offset(0.dp, y(i, doors.size)).width(NODE), name) {
                if (door != null) AppIcon(door, name, icon, ICON.value.toInt()) else AnyApp()
            }
        }
        holds.forEachIndexed { i, hold ->
            val open = { onOpenLoop(hold.loops.first()) }
            val name = state.name(hold.app)
            val stay = hold.loops.maxOf { it.staySeconds }
            Node(
                Modifier.offset(middleX, y(i, holds.size)).width(NODE).clip(RoundedCornerShape(12.dp)).clickable(onClick = open)
                    .clearAndSetSemantics {
                        contentDescription = hold.loops.joinToString { it.finding.text.substringBefore('\n') }
                        onClick { open(); true }
                    },
                name,
                if (hold.isCheck) "again and again" else formatDuration(stay),
            ) { AppIcon(hold.app, name, icon, ICON.value.toInt()) }
            Effect(hold, Modifier.offset(rightX, y(i, holds.size)).width(EFFECT).height(ICON_CENTER * 2))
        }
        Spacer(Modifier.height(height))
    }
}

@Composable
private fun Node(modifier: Modifier, name: String, detail: String? = null, content: @Composable () -> Unit) {
    Column(modifier.height(ROW), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.padding(top = 6.dp)) { content() }
        Text(
            name,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp),
        )
        detail?.let {
            Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
    }
}

@Composable
private fun AnyApp() {
    Surface(color = MaterialTheme.colorScheme.outlineVariant, shape = RoundedCornerShape(10.dp), modifier = Modifier.size(ICON)) {
        Box(contentAlignment = Alignment.Center) { Text("…", style = MaterialTheme.typography.titleMedium) }
    }
}

@Composable
private fun Effect(hold: Hold, modifier: Modifier) {
    val night = hold.loops.firstNotNullOfOrNull { it.nightLater }?.takeIf { it > 0 }
    val (value, caption) = when {
        hold.isCheck -> "${(hold.loops.sumOf { it.perWeek } / 7).roundToInt().coerceAtLeast(1)}× a day" to "back again"
        night != null -> "+${formatDuration(night * 60)}" to "later nights"
        else -> formatDuration(hold.loops.sumOf { it.weekSeconds }) to "a week"
    }
    Column(modifier.padding(start = 8.dp), verticalArrangement = Arrangement.Center) {
        Text(value, style = MaterialTheme.typography.titleSmall, maxLines = 1)
        Text(caption, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

private val ROW = 96.dp
private val ICON = 44.dp
private val ICON_CENTER = 28.dp
private val NODE = 96.dp
private val EFFECT = 92.dp
private val GAP = 4.dp

// --- One loop ------------------------------------------------------------------

@Composable
fun LoopScreen(
    loop: Loop?,
    state: MapState?,
    icon: (String) -> Bitmap?,
    onBack: () -> Unit,
    onVerdict: (InsightEntity, Verdict?) -> Unit,
) {
    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item { BackHeader("Loop", onBack) }
        if (loop == null || state == null) {
            if (state != null) {
                item { SectionCard { Text("This loop is no longer on your map.", style = MaterialTheme.typography.bodyMedium) } }
            }
            return@LazyColumn
        }
        item {
            Column(Modifier.padding(horizontal = 4.dp)) {
                Text(loop.finding.text.substringBefore('\n'), style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.height(8.dp))
                Text(
                    loop.finding.text.substringAfter('\n'),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        item {
            SectionCard {
                Text("Is this true for you?", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                VerdictRow(loop.finding.verdict) { onVerdict(loop.finding, it) }
                verdictNote(loop.finding.verdict)?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        item { SectionCard("Step by step") { Steps(loop, state, icon) } }
        item {
            SectionCard("When it happens") {
                BarChart(
                    labels = List(24) { if (it % 6 == 0) formatHour(it) else "" },
                    values = loop.hours,
                    highlight = loop.peakHour?.let { p -> (0..2).map { (p + it) % 24 }.toSet() } ?: emptySet(),
                    format = { it.roundToInt().toString() },
                    describe = ::formatHour,
                )
                loop.peakHour?.let {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "${(loop.peakShare * 100).roundToInt()}% between ${formatHour(it)} and ${formatHour(it + 3)}",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
        item {
            SectionCard("Latest times") {
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    loop.examples.forEach { example ->
                        Column {
                            Text(formatDayTime(example.startTs), style = MaterialTheme.typography.titleSmall)
                            Text(path(example, state), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        item { SectionCard("How sure is Revela?") { Text(sureText(loop), style = MaterialTheme.typography.bodyMedium) } }
    }
}

private fun verdictNote(verdict: Verdict?): String? = when (verdict) {
    Verdict.TRUE -> "It stays at the top of your map, even in quieter weeks."
    Verdict.WRONG -> "It's off your map. The next strongest loop takes its place."
    null -> null
}

private fun sureText(loop: Loop): String {
    val level = when (loop.sure) {
        "very" -> "Very sure."
        "fairly" -> "Fairly sure."
        else -> "Not very sure yet."
    }
    val chance = loop.lift?.let {
        " It happens ${"%.1f".format(java.util.Locale.US, it)} times as often as your other habits at those hours would explain."
    } ?: ""
    return "$level It showed up on ${loop.daysSeen} of the last ${loop.daysTotal} days.$chance"
}

private fun path(example: Loop.Example, state: MapState): String {
    val steps = example.visits.map { (pkg, seconds) -> "${state.name(pkg)} ${formatDuration(seconds.toDouble())}" }
    return if (steps.size <= 7) steps.joinToString(" → ") else (steps.take(3) + "${steps.size - 6} more" + steps.takeLast(3)).joinToString(" → ")
}

@Composable
private fun Steps(loop: Loop, state: MapState, icon: (String) -> Bitmap?) {
    val app = state.name(loop.app)
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        if (loop.isCheck) {
            Step("You put it down", "after using $app", loop.app, app, icon)
            loop.againSeconds?.let { Step("You come back", "usually ${formatDuration(it)} later", null, "", icon) }
            Step("You look again", if (loop.staySeconds < 60) "for ${loop.staySeconds.roundToInt()} seconds" else "for ${formatDuration(loop.staySeconds)}", loop.app, app, icon)
        } else {
            when (loop.entry) {
                null -> Step("Way in", "different apps each time", null, "", icon)
                loop.app -> Step("Way in", "you open $app straight away", loop.app, app, icon)
                else -> state.name(loop.entry).let { Step("Way in", "you open $it first", loop.entry, it, icon) }
            }
            loop.middle?.let { m -> state.name(m).let { Step("On the way", "often through $it", m, it, icon) } }
            Step("It holds you", "$app, usually for ${formatDuration(loop.staySeconds)}", loop.app, app, icon)
            val here = (loop.exitHere * 100).roundToInt()
            Step(
                "Way out",
                if (loop.exitHere >= 0.5 || loop.exitApp == null) "you lock the phone straight from $app $here% of the time"
                else "you move on first, most often to ${state.name(loop.exitApp)}",
                null, "", icon,
            )
        }
        loop.returnSeconds?.let { Step("Next time", "you're back on the phone after ${formatDuration(it)}", null, "", icon) }
        if (!loop.isCheck) Step("What it adds up to", "${formatDuration(loop.weekSeconds)} a week in $app this way", null, "", icon)
        loop.nightLater?.let { later ->
            val rest = loop.nightRestLess?.takeIf { it > 0 }?.let { ", and the phone rests ${formatDuration(it * 60)} less" } ?: ""
            Step("Your night", "evenings with $app end ${formatDuration(abs(later) * 60)} ${if (later > 0) "later" else "earlier"}$rest", null, "", icon)
        }
    }
}

@Composable
private fun Step(title: String, text: String, pkg: String?, name: String, icon: (String) -> Bitmap?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
            if (pkg != null) {
                AppIcon(pkg, name, icon)
            } else {
                Surface(color = MaterialTheme.colorScheme.primary, shape = RoundedCornerShape(50), modifier = Modifier.size(10.dp)) {}
            }
        }
        Spacer(Modifier.width(14.dp))
        Column {
            Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(text.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodyLarge)
        }
    }
}
