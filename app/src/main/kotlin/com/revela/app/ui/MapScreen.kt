package com.revela.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.revela.analysis.CheckInAnswer
import com.revela.analysis.TestVerdict
import com.revela.app.CheckIns
import com.revela.app.ExperimentText
import com.revela.app.Idea
import com.revela.app.Loop
import com.revela.app.MapState
import com.revela.app.Proof
import com.revela.app.R
import com.revela.core.db.InsightEntity
import com.revela.core.model.Sites
import com.revela.core.db.Verdict
import com.revela.insights.Experiment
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
    /** Shown above the map while Revela has something to ask. */
    question: @Composable (() -> Unit)? = null,
    /** Today's plan, while an experiment runs. */
    plan: @Composable (() -> Unit)? = null,
    text: ExperimentText = ExperimentText { it },
    ideas: Int = 0,
    onOpenManual: () -> Unit = {},
    onOpenExperiments: () -> Unit = {},
) {
    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item {
            TabHeader("Your map", overline = state?.loops?.maxOfOrNull { it.daysTotal }?.let(::period)) {
                IconButton(onClick = onOpenSettings) {
                    Icon(painterResource(R.drawable.ic_settings), contentDescription = "Settings")
                }
            }
            Box(Modifier.fillMaxWidth().height(2.dp)) {
                if (refreshing) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
            }
        }
        plan?.let { item(key = "plan") { it() } }
        question?.let { item(key = "question") { it() } }
        if (state == null) return@LazyColumn

        if (state.loops.isEmpty()) {
            item {
                SectionCard {
                    Text(
                        if (state.groups.isEmpty()) {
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
                    state.loops.filter { !it.isCheck }.maxByOrNull { it.daysTotal }?.let {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            "Time a week counts only stays of ${it.longSeconds / 60} minutes or more. Insights counts all use in the last four weeks.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        if (state.loops.isNotEmpty() || state.groups.isNotEmpty()) {
            item(key = "manual") {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.height(IntrinsicSize.Min)) {
                    LinkCard("Your manual", "How you work, on one page", Modifier.weight(1f).fillMaxHeight(), onOpenManual)
                    LinkCard(
                        "Experiments",
                        when {
                            plan != null -> "One is running"
                            ideas > 0 -> "$ideas ${if (ideas == 1) "idea" else "ideas"} to find out what causes what"
                            else -> "Find out what causes what"
                        },
                        Modifier.weight(1f).fillMaxHeight(), onOpenExperiments,
                    )
                }
            }
        }
        if (state.loops.isNotEmpty()) {
            state.lead?.let { lead -> item(key = "lead") { LeadCard(lead) { onVerdict(lead.finding, it) } } }
            item(key = "loops") { SectionTitle("Your strongest loops") }
            items(state.loops, key = { it.id }) { loop -> LoopCard(loop, Modifier.animateItem()) { onOpenLoop(loop) } }
        }
        if (state.loops.isEmpty()) {
            state.lead?.let { lead -> item(key = "lead") { LeadCard(lead) { onVerdict(lead.finding, it) } } }
        }
        state.groups.forEach { (title, findings) ->
            item(key = title) { SectionTitle(title) }
            items(findings, key = { it.id }) { finding ->
                val test = state.testOf(finding)
                FindingCard(
                    finding = if (test == null) finding else finding.copy(text = finding.text.replace(UNPROVEN, "")),
                    onVerdict = { onVerdict(finding, it) },
                    modifier = Modifier.animateItem(),
                    tested = test?.let { { Tested(it, text) } },
                )
            }
        }
        if (state.wrong.isNotEmpty()) {
            item(key = "wrong") { MarkedWrong(state.wrong) { onVerdict(it, null) } }
        }
    }
}

/** How far back the map looks. */
private fun period(days: Int) = "Last ${if (days < 14) "$days days" else "${(days / 7.0).roundToInt()} weeks"}"

/** Said by findings that only go together; an experiment replaces it. */
private const val UNPROVEN = " They go together; that doesn't prove one causes the other."

@Composable
private fun Tested(test: Experiment, text: ExperimentText) {
    ProofTag("Tested: ${text.verdict(test.result?.verdict).lowercase()}", test.result?.verdict == TestVerdict.CAUSE)
    Spacer(Modifier.height(6.dp))
    Text(text.headline(test.design, test.result), style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun LinkCard(title: String, detail: String, modifier: Modifier, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = modifier) {
        Column(Modifier.padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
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

@Composable
private fun LeadCard(lead: MapState.Lead, onVerdict: (Verdict?) -> Unit) {
    SectionCard("Who's leading?") {
        Row(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "You ${lead.you} percent, your phone ${lead.phone} percent" }) {
            Column(Modifier.weight(1f)) {
                Text("${lead.you}%", style = MaterialTheme.typography.headlineMedium)
                Text("You start it", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("${lead.phone}%", style = MaterialTheme.typography.headlineMedium)
                Text("Your phone does", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth().height(12.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            listOf(lead.you to MaterialTheme.colorScheme.primary, lead.phone to MaterialTheme.colorScheme.outline).filter { it.first > 0 }
                .forEach { (share, color) -> Surface(color = color, shape = RoundedCornerShape(4.dp), modifier = Modifier.weight(share.toFloat()).height(12.dp)) {} }
        }
        Spacer(Modifier.height(12.dp))
        Text(lead.finding.text.substringAfter('\n'), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(8.dp))
        VerdictRow(lead.finding.verdict, onVerdict)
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

/** What sets it off, ways in, what holds you, what it adds up to: left to right. The first column appears once it is known. */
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
    val triggers = remember(state.loops) { state.loops.sortedBy { doors.indexOf(it.entry) }.map { it.trigger }.distinct() }
    val showTriggers = triggers.any { it != null }
    val line = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
    val quiet = MaterialTheme.colorScheme.outlineVariant
    val proven = MaterialTheme.colorScheme.primary
    val disproven = MaterialTheme.colorScheme.outline
    val onProven = MaterialTheme.colorScheme.onPrimary

    Row(Modifier.fillMaxWidth()) {
        (listOfNotNull("Sets it off".takeIf { showTriggers }) + listOf("You open", "It holds you", "It adds up to"))
            .let { all -> all.mapIndexed { i, title -> title to if (showTriggers || i == 1) TextAlign.Center else if (i == 0) TextAlign.Start else TextAlign.End } }.forEach { (title, align) ->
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
        val height = ROW * maxOf(holds.size, doors.size, if (showTriggers) triggers.size else 0)
        val column = maxWidth / 4
        val node = if (showTriggers) column else NODE
        val doorX = if (showTriggers) column else 0.dp
        val middleX = if (showTriggers) column * 2 else (maxWidth - NODE) / 2
        val rightX = if (showTriggers) column * 3 else maxWidth - EFFECT
        fun y(index: Int, count: Int): Dp = height / count * index + (height / count - ROW) / 2

        Canvas(Modifier.fillMaxWidth().height(height)) {
            fun link(fromX: Dp, fromY: Dp, toX: Dp, toY: Dp, strong: Boolean, width: Dp, proof: Proof) {
                val (x1, y1, x2, y2) = listOf(fromX, fromY + ICON_CENTER, toX, toY + ICON_CENTER).map { it.toPx() }
                val path = Path().apply {
                    moveTo(x1, y1)
                    cubicTo((x1 + x2) / 2, y1, (x1 + x2) / 2, y2, x2, y2)
                }
                when (proof) {
                    Proof.SEEN -> drawPath(path, if (strong) line else quiet, style = Stroke(width.toPx(), cap = StrokeCap.Round))
                    Proof.CAUSE -> {
                        drawPath(path, proven, style = Stroke(maxOf(width, 4.dp).toPx(), cap = StrokeCap.Round))
                        check(Offset((x1 + x2) / 2, (y1 + y2) / 2), proven, onProven)
                    }
                    Proof.NOT_CAUSE -> drawPath(path, disproven, style = dashed())
                }
            }
            holds.forEachIndexed { h, hold ->
                val holdY = y(h, holds.size)
                hold.loops.forEach { loop ->
                    val doorY = y(doors.indexOf(loop.entry), doors.size)
                    val width = (2 * sqrt(loop.perWeek)).coerceIn(2.0, 12.0).dp
                    link(doorX + (node + ICON) / 2 + GAP, doorY, middleX + (node - ICON) / 2 - GAP, holdY, true, width, state.entryProof(loop))
                    if (showTriggers) {
                        link((node + ICON) / 2 + GAP, y(triggers.indexOf(loop.trigger), triggers.size), doorX + (node - ICON) / 2 - GAP, doorY, loop.trigger != null, width, state.triggerProof(loop))
                    }
                }
                link(middleX + (node + ICON) / 2 + GAP, holdY, rightX, holdY, false, 2.dp, state.effectProof(hold.app, hold.isCheck))
            }
        }
        if (showTriggers) {
            triggers.forEachIndexed { i, trigger ->
                TriggerNode(trigger, state, icon, Modifier.offset(0.dp, y(i, triggers.size)).width(node))
            }
        }
        doors.forEachIndexed { i, door ->
            val name = door?.let(state::name) ?: "Anything"
            Node(Modifier.offset(doorX, y(i, doors.size)).width(node), name) {
                if (door != null) AppIcon(door, name, icon, ICON.value.toInt()) else AnyApp()
            }
        }
        holds.forEachIndexed { i, hold ->
            val open = { onOpenLoop(hold.loops.first()) }
            val name = state.name(hold.app)
            val stay = hold.loops.maxOf { it.staySeconds }
            Node(
                Modifier.offset(middleX, y(i, holds.size)).width(node).clip(RoundedCornerShape(12.dp)).clickable(onClick = open)
                    .clearAndSetSemantics {
                        contentDescription = hold.loops.joinToString { it.finding.text.substringBefore('\n') }
                        onClick { open(); true }
                    },
                name,
                if (hold.isCheck) "on repeat" else formatDuration(stay),
            ) { AppIcon(hold.app, name, icon, ICON.value.toInt()) }
            Effect(hold, state.nightLater(hold.app, hold.loops.firstNotNullOfOrNull { it.nightLater }).takeIf { !hold.isCheck }, state.feelings[hold.app].takeIf { !hold.isCheck }, // asked after long stays only
                 Modifier.offset(rightX, y(i, holds.size)).width(if (showTriggers) column else EFFECT).height(ROW))
        }
        Spacer(Modifier.height(height))
    }
    val proofs = remember(state) {
        state.loops.flatMap { listOf(state.triggerProof(it), state.entryProof(it), state.effectProof(it.app, it.isCheck)) }.toSet()
    }
    if (proofs != setOf(Proof.SEEN)) {
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            listOf(Proof.SEEN to "Go together", Proof.CAUSE to "Cause", Proof.NOT_CAUSE to "No effect").filter { it.first in proofs }.forEach { (proof, name) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Canvas(Modifier.size(28.dp, 16.dp)) {
                        val y = size.height / 2
                        val path = Path().apply { moveTo(2.dp.toPx(), y); lineTo(size.width - 2.dp.toPx(), y) }
                        when (proof) {
                            Proof.SEEN -> drawPath(path, line, style = Stroke(4.dp.toPx(), cap = StrokeCap.Round))
                            Proof.CAUSE -> { drawPath(path, proven, style = Stroke(4.dp.toPx(), cap = StrokeCap.Round)); check(center, proven, onProven) }
                            Proof.NOT_CAUSE -> drawPath(path, disproven, style = dashed())
                        }
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(name, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

private fun DrawScope.dashed() = Stroke(2.dp.toPx(), cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 5.dp.toPx())))

/** The mark of a proven link. */
private fun DrawScope.check(at: Offset, fill: Color, ink: Color) {
    val r = 7.dp.toPx()
    drawCircle(fill, r, at)
    val tick = Path().apply { moveTo(at.x - r * 0.45f, at.y); lineTo(at.x - r * 0.1f, at.y + r * 0.38f); lineTo(at.x + r * 0.5f, at.y - r * 0.35f) }
    drawPath(tick, ink, style = Stroke(1.6.dp.toPx(), cap = StrokeCap.Round))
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
private fun TriggerNode(trigger: Loop.Trigger?, state: MapState, icon: (String) -> Bitmap?, modifier: Modifier) = when (trigger) {
    is Loop.Trigger.Message -> state.name(trigger.app).let { name ->
        Node(modifier, name, "${(trigger.share * 100).roundToInt()}% alert") { AppIcon(trigger.app, name, icon, ICON.value.toInt()) }
    }
    is Loop.Trigger.Reason -> Node(modifier, CheckIns.label(trigger.answer), "you said") { Symbol("“”") }
    Loop.Trigger.Self -> Node(modifier, "Yourself", "no alert") { Symbol("•") }
    null -> Node(modifier, "Unknown", "for now") { Symbol("?") }
}

@Composable
private fun AnyApp() = Symbol("…")

@Composable
private fun Symbol(text: String) {
    Surface(color = MaterialTheme.colorScheme.outlineVariant, shape = RoundedCornerShape(10.dp), modifier = Modifier.size(ICON)) {
        Box(contentAlignment = Alignment.Center) { Text(text, style = MaterialTheme.typography.titleMedium) }
    }
}

@Composable
private fun Effect(hold: Hold, nightLater: Double?, better: Boolean?, modifier: Modifier) {
    val night = nightLater?.takeIf { it > 0 }
    val effects = listOfNotNull(
        if (hold.isCheck) "${(hold.loops.sumOf { it.perWeek } / 7).roundToInt().coerceAtLeast(1)}× a day" to "back again"
        else formatDuration(hold.loops.maxOf { it.appWeekSeconds }) to "a week",
        night?.let { "+${formatDuration(it * 60)}" to "later nights" },
        better?.let { (if (it) "Better" else "Worse") to "how you feel" },
    )
    // Two fit; time spent is the least telling of the three.
    Column(modifier.padding(start = 8.dp, top = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        effects.takeLast(2).forEach { (value, caption) ->
            Column {
                Text(value, style = MaterialTheme.typography.titleSmall, maxLines = 1)
                Text(caption, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
    }
}

private val ROW = 100.dp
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
    text: ExperimentText = ExperimentText { it },
    ideas: List<Idea> = emptyList(),
    onOpenExperiments: () -> Unit = {},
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
        val tests = state.testsOf(loop)
        val open = ideas.filter { it.design.app in setOfNotNull((loop.trigger as? Loop.Trigger.Message)?.app, loop.entry, loop.app) }
        if (tests.isNotEmpty() || open.isNotEmpty()) {
            item {
                SectionCard("What causes it?") {
                    tests.forEach {
                        Tested(it, text)
                        Spacer(Modifier.height(16.dp))
                    }
                    if (open.isNotEmpty()) {
                        Text(open.first().design.let(text::question), style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.height(8.dp))
                    }
                    FilledTonalButton(onClick = onOpenExperiments) { Text(if (open.isEmpty()) "Open experiments" else "Find out in two weeks") }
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

private fun triggerText(loop: Loop, state: MapState): String? = when (val t = loop.trigger) {
    is Loop.Trigger.Message -> "a notification just before, ${(t.share * 100).roundToInt()}% of the time, mostly from ${state.name(t.app)}"
    is Loop.Trigger.Reason -> when (t.answer) {
        CheckInAnswer.BORED -> "boredom"
        CheckInAnswer.REPLY -> "wanting to reply"
        CheckInAnswer.NEED -> "needing something"
        else -> "nothing you could name"
    } + ", by your own answers (${t.count} of ${t.asked})"
    Loop.Trigger.Self -> "nothing on the phone: you pick it up by yourself"
    null -> null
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
            triggerText(loop, state)?.let { text ->
                val from = (loop.trigger as? Loop.Trigger.Message)?.app
                Step("What sets it off", text, from, from?.let(state::name) ?: "", icon)
            }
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
        if (!loop.isCheck) Step("What it adds up to", "${formatDuration(loop.weekSeconds)} a week ${Sites.inside(loop.app, app)} this way" +
            if (loop.appWeekSeconds >= loop.weekSeconds * 1.1) ", ${formatDuration(loop.appWeekSeconds)} with all other long stays there" else "", null, "", icon)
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
            Text(text.asSentence(), style = MaterialTheme.typography.bodyLarge)
        }
    }
}
