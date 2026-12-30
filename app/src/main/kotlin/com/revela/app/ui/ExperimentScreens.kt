package com.revela.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import com.revela.analysis.TestAction
import com.revela.analysis.TestDay
import com.revela.analysis.TestDesign
import com.revela.analysis.TestOutcome
import com.revela.analysis.TestResult
import com.revela.analysis.TestVerdict
import com.revela.app.ExperimentText
import com.revela.app.ExperimentsState
import com.revela.app.Idea
import com.revela.app.Manual
import com.revela.app.Proof
import com.revela.insights.Experiment
import com.revela.insights.ExperimentProgress
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt

/** Today's plan, at the top of the map while an experiment runs. */
@Composable
fun PlanCard(progress: ExperimentProgress, text: ExperimentText, onOpen: (() -> Unit)?, onOpenNotifications: (String) -> Unit) {
    val design = progress.experiment.design
    val day = ChronoUnit.DAYS.between(progress.round.start, progress.today) + 1
    SectionCard {
        Text(
            if (progress.isTestDay == null) "Experiment" else "Experiment · day $day of ${progress.round.plan.size}",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))
        Text(text.planTitle(progress), style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(4.dp))
        Text(text.planDetail(progress), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val switchable = design.action == TestAction.MUTE && progress.isTestDay != null
        if (switchable || onOpen != null) {
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (switchable) FilledTonalButton(onClick = { onOpenNotifications(design.app) }) { Text("Notification settings") }
                onOpen?.let { TextButton(onClick = it, contentPadding = if (switchable) ButtonDefaults.TextButtonContentPadding else PaddingValues(0.dp)) { Text("Details") } }
            }
        }
    }
}

@Composable
fun ExperimentsScreen(
    state: ExperimentsState?,
    text: ExperimentText,
    onBack: () -> Unit,
    onStart: (TestDesign) -> Unit,
    onStop: (Long) -> Unit,
    onOpenResult: (Experiment) -> Unit,
    onOpenNotifications: (String) -> Unit,
) {
    var starting by remember { mutableStateOf<TestDesign?>(null) }
    var stopping by remember { mutableStateOf<Experiment?>(null) }
    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item { BackHeader("Experiments", onBack) }
        if (state == null) return@LazyColumn
        val progress = state.progress
        if (progress == null) {
            item {
                Text(
                    "Your map shows what goes together. An experiment shows what causes what: for two weeks, Revela picks " +
                        "at random on which days you do one thing differently, then compares.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        } else {
            item(key = "plan") { PlanCard(progress, text, onOpen = null, onOpenNotifications) }
            item(key = "running") {
                SectionCard(text.question(progress.experiment.design)) {
                    Days(progress.round.start, progress.round.plan.size, progress.days, progress.today)
                    Spacer(Modifier.height(12.dp))
                    Fact("On test days", text.todo(progress.experiment.design))
                    Fact("On usual days", text.usual(progress.experiment.design).replaceFirstChar { it.uppercase() })
                    Fact("Revela compares", text.measured(progress.experiment.design))
                    TextButton(onClick = { stopping = progress.experiment }, contentPadding = PaddingValues(0.dp)) { Text("Stop this experiment") }
                }
            }
        }
        if (state.finished.isNotEmpty()) {
            item(key = "answers") { SectionTitle("Answers") }
            items(state.finished, key = { it.id }) { test ->
                Card(onClick = { onOpenResult(test) }, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        VerdictTag(test.result?.verdict, text)
                        Spacer(Modifier.height(8.dp))
                        Text(text.headline(test.design, test.result), style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(4.dp))
                        Text(text.question(test.design), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        item(key = "ideas") { SectionTitle(if (progress == null) "Ideas from your map" else "Next ideas") }
        when {
            state.ideas.isEmpty() -> item {
                SectionCard {
                    Text(
                        if (state.finished.isEmpty()) "Ideas appear once your map shows a loop, a trigger or an effect on your nights."
                        else "Everything on your map that can be tested has been. New loops bring new ideas.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            state.daysToGo > 0 -> item {
                SectionCard {
                    Text(
                        "Experiments are compared with four weeks of ordinary days. ${state.daysToGo} more ${if (state.daysToGo == 1) "day" else "days"} to go.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
        if (progress != null && state.ideas.isNotEmpty()) {
            item(key = "one") {
                Text(
                    "One at a time, so you know what made the difference.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
        items(state.ideas, key = { "${it.design}" }) { idea ->
            IdeaCard(idea, text, onStart = { starting = idea.design }.takeIf { progress == null && state.daysToGo == 0 })
        }
    }

    starting?.let { design ->
        AlertDialog(
            onDismissRequest = { starting = null },
            title = { Text("Start tomorrow?") },
            text = {
                Text(
                    listOfNotNull(
                        "It takes 14 days: about half are test days. Each day Revela tells you which kind it is.",
                        text.caution(design),
                    ).joinToString("\n\n"),
                )
            },
            confirmButton = { Button(onClick = { onStart(design); starting = null }) { Text("Start") } },
            dismissButton = { TextButton(onClick = { starting = null }) { Text("Cancel") } },
        )
    }
    stopping?.let { test ->
        AlertDialog(
            onDismissRequest = { stopping = null },
            title = { Text("Stop this experiment?") },
            text = {
                Text(
                    "The days so far are too few for an answer." +
                        if (test.design.action == TestAction.MUTE) " If the notifications are off now, remember to turn them back on." else "",
                )
            },
            confirmButton = { Button(onClick = { onStop(test.id); stopping = null }) { Text("Stop") } },
            dismissButton = { TextButton(onClick = { stopping = null }) { Text("Keep going") } },
        )
    }
}

@Composable
private fun IdeaCard(idea: Idea, text: ExperimentText, onStart: (() -> Unit)?) {
    SectionCard {
        Text(text.question(idea.design), style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        Text("Your map says: ${idea.because}.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        Fact("On test days", text.todo(idea.design))
        Fact("Revela compares", text.measured(idea.design))
        onStart?.let { Button(onClick = it) { Text("Test this") } }
    }
}

@Composable
private fun Fact(name: String, value: String) {
    Column(Modifier.padding(bottom = 10.dp)) {
        Text(name, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun VerdictTag(verdict: TestVerdict?, text: ExperimentText) {
    val strong = verdict == TestVerdict.CAUSE
    ProofTag(text.verdict(verdict), strong)
}

@Composable
fun ProofTag(label: String, strong: Boolean) {
    Surface(
        color = if (strong) MaterialTheme.colorScheme.primary else Color.Transparent,
        border = if (strong) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        shape = RoundedCornerShape(6.dp),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = if (strong) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

/** Two rows of seven days. What comes next stays hidden, so that nothing can be prepared for. */
@Composable
private fun Days(start: LocalDate, count: Int, days: List<TestDay>, today: LocalDate) {
    val byDate = days.associateBy { it.date }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            repeat(7) {
                Text(
                    weekdayShort(start.plusDays(it.toLong())),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        (0 until count).chunked(7).forEach { week ->
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                week.forEach { i ->
                    val date = start.plusDays(i.toLong())
                    val day = byDate[date]
                    val mark = when {
                        day == null -> ""
                        date == today -> "now"
                        day.followed == null -> "–"
                        day.followed == true -> "✓"
                        else -> "✕"
                    }
                    val said = when {
                        day == null -> "still to come"
                        else -> (if (day.isTest) "test day" else "usual day") + when (mark) { "✓" -> ", kept"; "✕" -> ", not kept"; "–" -> ", no data"; else -> ", today" }
                    }
                    Surface(
                        color = when { day == null -> Color.Transparent; day.isTest -> MaterialTheme.colorScheme.primary; else -> MaterialTheme.colorScheme.outlineVariant },
                        border = if (day == null) BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant) else null,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.weight(1f).height(36.dp).clearAndSetSemantics { contentDescription = "${formatDay(date.toString())}: $said" },
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                mark,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (day?.isTest == true) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.padding(top = 4.dp)) {
            Key(MaterialTheme.colorScheme.primary, "Test day")
            Key(MaterialTheme.colorScheme.outlineVariant, "Usual day")
            Text("✕ not kept", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Key(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Surface(color = color, shape = RoundedCornerShape(3.dp), modifier = Modifier.size(12.dp)) {}
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

// --- One answer ------------------------------------------------------------------

@Composable
fun ResultScreen(
    test: Experiment?,
    text: ExperimentText,
    onBack: () -> Unit,
    /** Null while another experiment runs. */
    onGoOn: ((Long) -> Unit)?,
    onOpenNotifications: (String) -> Unit,
) {
    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item { BackHeader("Answer", onBack) }
        if (test == null) return@LazyColumn
        val design = test.design
        val result = test.result
        item {
            Column(Modifier.padding(horizontal = 4.dp)) {
                Text(text.question(design), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(12.dp))
                VerdictTag(result?.verdict, text)
                Spacer(Modifier.height(8.dp))
                Text(text.headline(design, result), style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.height(8.dp))
                Text(text.detail(design, result), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (test.canGoOn) {
            item {
                SectionCard("Two more weeks?") {
                    Text(
                        if (onGoOn == null) "You can go on with this one when the current experiment is done."
                        else "It would start tomorrow, and all days would count together.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    onGoOn?.let {
                        Spacer(Modifier.height(12.dp))
                        Button(onClick = { it(test.id) }) { Text("Go on") }
                    }
                }
            }
        }
        if (result == null) return@LazyColumn
        item {
            SectionCard(text.name(design.outcome, design.target)) {
                Compared(text.value(design.outcome, result.testAverage), text.value(design.outcome, result.usualAverage))
                Spacer(Modifier.height(16.dp))
                DotRows(result, design.outcome, text)
                Spacer(Modifier.height(8.dp))
                Text(
                    "Each dot is one day; the line is the average.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        item {
            SectionCard("How sure is Revela?") {
                Text(sure(result, design.outcome, text), style = MaterialTheme.typography.bodyMedium)
            }
        }
        item {
            SectionCard("Did you keep to the plan?") {
                Text(
                    "${result.followedDays} of ${result.testDays} test days." + when {
                        result.followedDays == result.testDays -> ""
                        else -> " The other test days still count as test days. Leaving them out would favour the days when it was easy."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (design.action == TestAction.MUTE) {
                    Spacer(Modifier.height(12.dp))
                    FilledTonalButton(onClick = { onOpenNotifications(design.app) }) { Text("Notification settings") }
                }
            }
        }
        if (result.others.isNotEmpty()) {
            item {
                SectionCard("What else was different") {
                    result.others.forEach { (outcome, averages) ->
                        Text(text.name(outcome), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(4.dp))
                        Compared(text.value(outcome, averages.first), text.value(outcome, averages.second), small = true)
                        Spacer(Modifier.height(16.dp))
                    }
                    Text(
                        "Only for a look: the experiment was not set up to judge these.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

private fun sure(result: TestResult, outcome: TestOutcome, text: ExperimentText): String {
    val times = (result.chance * 1000).roundToInt()
    val pretend = "To see what chance alone can do, Revela ran 2,000 pretend experiments on your earlier days, when nothing was changed. " +
        when {
            times < 1 -> "Fewer than 1 in 1,000 showed"
            times < 100 -> "About $times in 1,000 showed"
            else -> "${(result.chance * 100).roundToInt()}% showed"
        } + " a difference this large."
    return "$pretend\n\nThe real difference is probably ${text.range(outcome, result)}." +
        if (result.verdict == TestVerdict.CAUSE) "\n\nYou knew which days were test days, so expecting a change may have played a part." else ""
}

@Composable
private fun Compared(test: String, usual: String, small: Boolean = false) {
    val style = if (small) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineMedium
    Row(Modifier.fillMaxWidth()) {
        listOf(test to "Test days", usual to "Usual days").forEach { (value, caption) ->
            Column(Modifier.weight(1f)) {
                Text(value, style = style)
                Text(caption, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Every day as a dot, test days above usual days, on one scale. */
@Composable
private fun DotRows(result: TestResult, outcome: TestOutcome, text: ExperimentText) {
    val seen = result.days.filter { it.value != null }
    val low = seen.minOf { it.value!! }
    val high = seen.maxOf { it.value!! }.coerceAtLeast(low + 1)
    val rows = listOf(
        Triple(seen.filter { it.isTest }.map { it.value!! }, result.testAverage, MaterialTheme.colorScheme.primary),
        Triple(seen.filter { !it.isTest }.map { it.value!! }, result.usualAverage, MaterialTheme.colorScheme.outline),
    )
    val axis = MaterialTheme.colorScheme.outlineVariant
    val ink = MaterialTheme.colorScheme.onSurface
    val said = rows.zip(listOf("Test days", "Usual days")).joinToString(". ") { (row, name) -> "$name: ${row.first.joinToString { text.value(outcome, it) }}" }
    Column(Modifier.clearAndSetSemantics { contentDescription = said }) {
        listOf("Test days", "Usual days").forEachIndexed { r, name ->
            Text(name, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Canvas(Modifier.fillMaxWidth().height(28.dp)) {
                val (values, average, color) = rows[r]
                val edge = 6.dp.toPx()
                fun x(v: Double) = edge + ((v - low) / (high - low)).toFloat().coerceIn(0f, 1f) * (size.width - 2 * edge)
                val y = size.height / 2
                drawLine(axis, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
                values.forEach { drawCircle(color.copy(alpha = 0.7f), 5.dp.toPx(), Offset(x(it), y)) }
                drawLine(ink, Offset(x(average), 3.dp.toPx()), Offset(x(average), size.height - 3.dp.toPx()), 2.dp.toPx(), StrokeCap.Round)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf(low, high).forEach {
                Text(text.value(outcome, it), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

// --- The manual --------------------------------------------------------------------

@Composable
fun ManualScreen(manual: Manual?, onBack: () -> Unit, onOpenExperiments: () -> Unit) {
    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        item { BackHeader("Your manual", onBack) }
        if (manual == null) return@LazyColumn
        if (manual.summary.isNotEmpty()) {
            item {
                Text(manual.summary, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp))
            }
        }
        items(manual.sections, key = { it.title }) { section ->
            SectionCard(section.title) {
                if (section.lines.isEmpty()) {
                    Text(section.empty.orEmpty(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    section.lines.forEach { line ->
                        Column {
                            Text(line.text, style = MaterialTheme.typography.bodyLarge)
                            when (line.proof) {
                                Proof.CAUSE -> "Tested: cause"
                                Proof.NOT_CAUSE -> "Tested: no effect"
                                Proof.SEEN -> null
                            }?.let {
                                Spacer(Modifier.height(4.dp))
                                ProofTag(it, line.proof == Proof.CAUSE)
                            }
                        }
                    }
                }
            }
        }
        item {
            Text(
                "Lines without a mark are things that go together on your phone; an experiment can show whether one causes the other.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            TextButton(onClick = onOpenExperiments, contentPadding = PaddingValues(4.dp)) { Text("Open experiments") }
        }
    }
}
