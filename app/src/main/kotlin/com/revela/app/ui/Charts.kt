package com.revela.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.revela.app.AppTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.DayOfWeek
import java.time.format.TextStyle
import java.util.Locale

/**
 * Vertical bars on one shared baseline. Up to eight bars show their values;
 * more than that shows the value of a tapped bar instead.
 *
 * @param values null where there is no data (drawn as "–", not as zero).
 */
@Composable
fun BarChart(
    labels: List<String>,
    values: List<Double?>,
    highlight: Set<Int>,
    format: (Double) -> String,
    modifier: Modifier = Modifier,
    /** Names a tapped bar when [labels] only marks some of them. */
    describe: (Int) -> String = { labels[it] },
) {
    val max = values.maxOf { it ?: 0.0 }.coerceAtLeast(1.0)
    val dense = values.size > 8
    var selected by remember(values) { mutableStateOf<Int?>(null) }
    val summary = values.indices.joinToString { "${describe(it)}: ${values[it]?.let(format) ?: "no data"}" }

    Column(modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = summary }) {
        if (dense) ReadoutLine(selected?.let { "${describe(it)}: ${values[it]?.let(format) ?: "no data"}" })
        Row(
            horizontalArrangement = Arrangement.spacedBy(if (dense) 2.dp else 6.dp),
            modifier = Modifier.height(if (dense) 72.dp else 112.dp),
        ) {
            values.forEachIndexed { i, value ->
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Bottom,
                    modifier = Modifier.weight(1f).fillMaxHeight().then(
                        if (dense) {
                            Modifier.clickable(remember { MutableInteractionSource() }, indication = null) {
                                selected = if (selected == i) null else i
                            }
                        } else {
                            Modifier
                        },
                    ),
                ) {
                    val strong = i in highlight
                    if (!dense) {
                        Text(
                            value?.let(format) ?: "–",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (strong) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                            softWrap = false,
                            modifier = Modifier.wrapContentWidth(unbounded = true).padding(bottom = 4.dp),
                        )
                    }
                    // The bar takes a share of what the value label leaves over, so the tallest never overflows.
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
                        if (value != null && value > 0) {
                            Box(
                                Modifier
                                    .widthIn(max = 28.dp)
                                    .fillMaxWidth()
                                    .fillMaxHeight((value / max).toFloat().coerceAtLeast(0.02f))
                                    .clip(RoundedCornerShape(topStart = if (dense) 2.dp else 4.dp, topEnd = if (dense) 2.dp else 4.dp))
                                    .background(
                                        when {
                                            i == selected -> MaterialTheme.colorScheme.onSurface
                                            strong -> MaterialTheme.colorScheme.primary
                                            else -> MaterialTheme.colorScheme.outlineVariant
                                        },
                                    ),
                            )
                        }
                    }
                }
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(if (dense) 2.dp else 6.dp),
            modifier = Modifier.padding(top = 6.dp),
        ) {
            labels.forEach { label ->
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    // Sparse labels start under their bar, so the first stays inside the card.
                    Text(
                        label,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        softWrap = false,
                        modifier = Modifier.fillMaxWidth()
                            .wrapContentWidth(if (dense) Alignment.Start else Alignment.CenterHorizontally, unbounded = true),
                    )
                }
            }
        }
    }
}

/** Ranked apps: icon, name, bar, value. */
@Composable
fun AppBars(apps: List<AppTime>, icon: ((String) -> Bitmap?)?, emphasizeFirst: Boolean = false) {
    val max = apps.maxOfOrNull { it.seconds }?.coerceAtLeast(1.0) ?: return
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        apps.forEachIndexed { i, app ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                icon?.let {
                    AppIcon(app.pkg, app.name, it)
                    Spacer(Modifier.width(12.dp))
                }
                Column(Modifier.weight(1f)) {
                    Row {
                        Text(
                            app.name,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            formatDuration(app.seconds),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(5.dp))
                    Box(
                        Modifier
                            .fillMaxWidth((app.seconds / max).toFloat().coerceAtLeast(0.02f))
                            .height(6.dp)
                            .clip(RoundedCornerShape(topEnd = 3.dp, bottomEnd = 3.dp))
                            .background(
                                if (emphasizeFirst && i > 0) MaterialTheme.colorScheme.outlineVariant else MaterialTheme.colorScheme.primary,
                            ),
                    )
                }
            }
        }
    }
}

@Composable
fun AppIcon(pkg: String, name: String, load: (String) -> Bitmap?, size: Int = 36) {
    var bitmap by remember(pkg) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(pkg) { bitmap = withContext(Dispatchers.IO) { load(pkg) } }
    val shape = RoundedCornerShape(10.dp)
    val image = bitmap
    if (image != null) {
        Image(image.asImageBitmap(), contentDescription = null, modifier = Modifier.size(size.dp).clip(shape))
    } else {
        Box(
            Modifier.size(size.dp).clip(shape).background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                name.take(1).uppercase(),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
    }
}

/** Average use per weekday and hour. Tap a cell for its value. */
@Composable
fun WeekHeatmap(heat: List<List<Double>>, modifier: Modifier = Modifier) {
    val max = heat.maxOf { it.max() }.coerceAtLeast(1.0)
    var selected by remember(heat) { mutableStateOf<Pair<Int, Int>?>(null) }
    val empty = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
    val full = MaterialTheme.colorScheme.primary
    val days = DayOfWeek.entries

    Column(modifier) {
        ReadoutLine(
            selected?.let { (d, h) ->
                "${days[d].getDisplayName(TextStyle.FULL, Locale.ENGLISH)} ${formatHour(h)}: ${formatDuration(heat[d][h])} on average"
            },
        )
        heat.forEachIndexed { d, hours ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(bottom = 2.dp),
            ) {
                Text(
                    days[d].getDisplayName(TextStyle.SHORT, Locale.ENGLISH),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    softWrap = false,
                    modifier = Modifier.width(30.dp),
                )
                hours.forEachIndexed { h, seconds ->
                    val isSelected = selected == d to h
                    Box(
                        Modifier
                            .weight(1f)
                            .height(20.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(
                                if (isSelected) MaterialTheme.colorScheme.onSurface else lerp(empty, full, (seconds / max).toFloat()),
                            )
                            .clickable { selected = if (isSelected) null else d to h },
                    )
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.padding(top = 4.dp)) {
            Spacer(Modifier.width(30.dp))
            repeat(24) { h ->
                Box(Modifier.weight(1f)) {
                    if (h % 6 == 0) {
                        Text(
                            formatHour(h),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            softWrap = false,
                            modifier = Modifier.wrapContentWidth(Alignment.Start, unbounded = true),
                        )
                    }
                }
            }
        }
    }
}

/** Fixed-height line, so selecting something does not move the chart. */
@Composable
private fun ReadoutLine(text: String?) {
    Text(
        text ?: "Tap the chart for details",
        style = MaterialTheme.typography.labelMedium,
        color = if (text != null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        modifier = Modifier.padding(bottom = 8.dp),
    )
}
