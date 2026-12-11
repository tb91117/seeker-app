package app.tailguard.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import app.tailguard.domain.ChartRange
import app.tailguard.domain.DexNames
import app.tailguard.domain.Money
import app.tailguard.domain.PriceSeries
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The risk card's price chart: one pool's OHLCV from CoinGecko, as a line, with 24H / 7D / 30D windows. */
@Composable
fun PriceChartCard(
    state: ChartState,
    range: ChartRange,
    onRange: (ChartRange) -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SectionTitle("Price")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ChartRange.entries.forEach { r ->
                    FilterChip(
                        selected = r == range,
                        onClick = { onRange(r) },
                        label = { Text(r.label) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ),
                        modifier = Modifier.semantics { contentDescription = "Show ${r.spokenSpan}" },
                    )
                }
            }
            when (state) {
                ChartState.Idle, is ChartState.Loading -> ChartBox {
                    CircularProgressIndicator(Modifier.size(28.dp).semantics { contentDescription = "Loading the price chart" })
                }
                is ChartState.Loaded -> LoadedChart(state)
                is ChartState.Empty -> ChartBox {
                    Text(
                        "Not enough trades in ${state.poolName} over the last ${state.range.spokenSpan} to draw a chart.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                ChartState.NoPool -> Text("No pool holds this token, so there is no price history to chart.", style = MaterialTheme.typography.bodyMedium)
                is ChartState.Failed -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Chart not loaded: ${state.message}.", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = onRetry) { Text("Retry") }
                }
            }
            Text("Source: CoinGecko API · GeckoTerminal", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ChartBox(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxWidth().height(CHART_HEIGHT), contentAlignment = Alignment.Center) { content() }
}

private val CHART_HEIGHT = 168.dp

@Composable
private fun LoadedChart(state: ChartState.Loaded) {
    val series = state.series
    var touchedSec by remember(series) { mutableStateOf<Long?>(null) }
    val lineColor = trendColor(good = series.changePct >= 0)
    val point = touchedSec?.let(series::nearest)

    // The headline keeps two lines in both modes, so the chart doesn't jump while scrubbing.
    if (point == null) {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(signedPct(series.changePct), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = lineColor)
            Text("over ${series.range.spokenSpan}", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 2.dp))
        }
        Text("$${Money.price(series.startPrice)} → $${Money.price(series.endPrice)}", style = MaterialTheme.typography.bodySmall)
    } else {
        Text("$" + Money.price(point.second), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        Text(timeLabel(point.first, series.range, long = true) + " UTC", style = MaterialTheme.typography.bodySmall)
    }
    PriceLine(series, lineColor, touchedSec) { touchedSec = it }
    Row(Modifier.fillMaxWidth()) {
        Text(timeLabel(series.startSec, series.range), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.weight(1f))
        Text(timeLabel(series.endSec, series.range), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Text(
        "Range $${Money.price(series.minPrice)}–$${Money.price(series.maxPrice)} · volume ${Money.usdCompact(series.volumeUsd)} in this pool",
        style = MaterialTheme.typography.bodySmall,
    )
    Text(
        "${series.poolName}${DexNames.display(series.dexId)?.let { " on $it" } ?: ""} · ${series.range.candleLabel} candles, UTC" +
            (if (state.stale) " · offline: saved data" else "") + " · touch the chart for a price",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun PriceLine(series: PriceSeries, lineColor: Color, touchedSec: Long?, onTouch: (Long?) -> Unit) {
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val measurer = rememberTextMeasurer()
    val description = series.summary()
    val currentTouch by rememberUpdatedState(touchedSec)
    val t0 = series.startSec
    val t1 = series.endSec
    fun timeAt(x: Float, width: Int): Long = t0 + ((x / width.coerceAtLeast(1)).coerceIn(0f, 1f) * (t1 - t0)).toLong()

    Canvas(
        Modifier
            .fillMaxWidth()
            .height(CHART_HEIGHT)
            .semantics { contentDescription = description }
            // Horizontal drags scrub; vertical drags still scroll the card.
            .pointerInput(series) {
                detectHorizontalDragGestures(
                    onDragStart = { onTouch(timeAt(it.x, size.width)) },
                    onDragEnd = { onTouch(null) },
                    onDragCancel = { onTouch(null) },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        onTouch(timeAt(change.position.x, size.width))
                    },
                )
            }
            .pointerInput(series) {
                detectTapGestures(onTap = { onTouch(if (currentTouch == null) timeAt(it.x, size.width) else null) })
            },
    ) {
        val labelHeight = measurer.measure("$0", labelStyle).size.height.toFloat()
        val padTop = labelHeight + 4.dp.toPx()
        val padBottom = labelHeight + 4.dp.toPx()
        val w = size.width
        val h = size.height
        val lo = series.minPrice
        val hi = series.maxPrice
        val span = (hi - lo).takeIf { it > 0 } ?: (hi * 0.02).takeIf { it > 0 } ?: 1.0
        val base = if (hi > lo) lo else lo - span / 2
        fun x(t: Long) = (t - t0).toFloat() / (t1 - t0).coerceAtLeast(1) * w
        fun y(p: Double) = (padTop + (1 - (p - base) / span) * (h - padTop - padBottom)).toFloat()

        val dash = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 6.dp.toPx()))
        drawLine(gridColor, Offset(0f, y(hi)), Offset(w, y(hi)), strokeWidth = 1.dp.toPx(), pathEffect = dash)
        drawLine(gridColor, Offset(0f, y(lo)), Offset(w, y(lo)), strokeWidth = 1.dp.toPx(), pathEffect = dash)
        drawText(measurer, "$" + Money.price(hi), Offset(0f, (y(hi) - labelHeight - 2.dp.toPx()).coerceAtLeast(0f)), labelStyle)
        drawText(measurer, "$" + Money.price(lo), Offset(0f, (y(lo) + 2.dp.toPx()).coerceAtMost(h - labelHeight)), labelStyle)

        val line = Path()
        series.points.forEachIndexed { i, (t, p) -> if (i == 0) line.moveTo(x(t), y(p)) else line.lineTo(x(t), y(p)) }
        val fill = Path().apply {
            addPath(line)
            lineTo(x(series.endSec), h - padBottom)
            lineTo(x(series.startSec), h - padBottom)
            close()
        }
        drawPath(fill, Brush.verticalGradient(listOf(lineColor.copy(alpha = 0.28f), lineColor.copy(alpha = 0.02f)), startY = padTop, endY = h - padBottom))
        drawPath(line, lineColor, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawCircle(lineColor, radius = 3.5.dp.toPx(), center = Offset(x(series.endSec), y(series.endPrice)))

        touchedSec?.let { t ->
            val (pt, pp) = series.nearest(t)
            drawLine(gridColor, Offset(x(pt), 0f), Offset(x(pt), h), strokeWidth = 1.5.dp.toPx())
            drawCircle(lineColor, radius = 5.dp.toPx(), center = Offset(x(pt), y(pp)))
        }
    }
}

private val SHORT_TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.US).withZone(ZoneOffset.UTC)
private val SHORT_DATE = DateTimeFormatter.ofPattern("MMM d", Locale.US).withZone(ZoneOffset.UTC)
private val LONG_TIME = DateTimeFormatter.ofPattern("MMM d, HH:mm", Locale.US).withZone(ZoneOffset.UTC)

private fun timeLabel(epochSec: Long, range: ChartRange, long: Boolean = false): String {
    val instant = Instant.ofEpochSecond(epochSec)
    return when {
        long -> LONG_TIME.format(instant)
        range == ChartRange.DAY -> SHORT_TIME.format(instant)
        else -> SHORT_DATE.format(instant)
    }
}
