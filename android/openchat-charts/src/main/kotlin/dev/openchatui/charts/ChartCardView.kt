package dev.openchatui.charts

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.openchatui.models.ChartPayload
import dev.openchatui.models.ChatTheme
import dev.openchatui.models.RgbaColor
import dev.openchatui.ui.foundation.CapabilityCard
import dev.openchatui.ui.foundation.CapabilityCardHeader
import dev.openchatui.ui.foundation.LocalChatTheme
import dev.openchatui.ui.foundation.accentColor
import dev.openchatui.ui.foundation.captionStyle
import dev.openchatui.ui.foundation.color
import dev.openchatui.ui.foundation.elevatedSurfaceColor
import dev.openchatui.ui.foundation.hairlineColor
import dev.openchatui.ui.foundation.mutedTextColor
import dev.openchatui.ui.foundation.primaryTextColor
import dev.openchatui.ui.foundation.secondaryTextColor
import dev.openchatui.ui.foundation.successColor
import kotlin.math.ceil

/** Series colors derived from theme tokens: blue first, then the accent, then supporting hues. */
internal object ChartPalette {
    fun colors(theme: ChatTheme): List<Color> {
        val tokens = theme.colors
        val blue = tokens.userBubble.mixed(RgbaColor(0.36, 0.6, 0.98), 0.9)
        val violet = tokens.userBubble.mixed(RgbaColor(0.62, 0.5, 0.95), 0.85)
        val sand = tokens.accent.mixed(tokens.primaryText, 0.5)
        return listOf(
            blue.color,
            theme.accentColor,
            theme.successColor,
            violet.color,
            sand.color,
            theme.secondaryTextColor,
            blue.mixed(tokens.primaryText, 0.45).color,
            tokens.accent.mixed(tokens.canvas, 0.35).color,
        )
    }
}

/** What the person is touching: a category on a categorical axis, or an x value on a numeric one. */
private sealed interface ChartSelection {
    data class Category(val index: Int) : ChartSelection

    data class NumericX(val x: Double) : ChartSelection
}

/** A chart card: title, canvas plot with grouped series, legend dots, and a tap or drag tooltip. */
@Composable
public fun ChartCardView(payload: ChartPayload, modifier: Modifier = Modifier) {
    val theme = LocalChatTheme.current
    val data = remember(payload) { ChartData(payload) }
    val palette = ChartPalette.colors(theme)
    val colors = data.seriesNames.indices.map { palette[it % palette.size] }
    CapabilityCard(modifier.semantics { contentDescription = data.payload.title }) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            CapabilityCardHeader(title = data.payload.title, subtitle = data.payload.subtitle)
            if (data.isEmpty) {
                Text("There's no data to show.", style = theme.captionStyle.copy(color = theme.mutedTextColor))
            } else {
                data.payload.yAxisLabel?.trim()?.takeIf { it.isNotEmpty() }?.let {
                    Text(it, style = theme.captionStyle.copy(color = theme.mutedTextColor))
                }
                ChartCanvas(data, colors, theme)
                data.payload.xAxisLabel?.trim()?.takeIf { it.isNotEmpty() }?.let {
                    Text(it, style = theme.captionStyle.copy(color = theme.mutedTextColor), modifier = Modifier.align(Alignment.CenterHorizontally))
                }
                if (data.seriesNames.size > 1) Legend(data.seriesNames, colors)
            }
        }
    }
}

@Composable
private fun Legend(names: List<String>, colors: List<Color>) {
    val theme = LocalChatTheme.current
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        names.forEachIndexed { index, name ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(colors[index]))
                Text(name, style = theme.captionStyle.copy(color = theme.secondaryTextColor), maxLines = 1)
            }
        }
    }
}

/** Plot geometry shared by drawing and hit testing. */
private class ChartGeometry(
    val data: ChartData,
    val size: Size,
    val left: Float,
    val bottom: Float,
    val top: Float,
) {
    val yAxis: ChartScale.Axis = data.valueRange.let { range ->
        val includeZero = data.payload.kind == ChartPayload.Kind.Bar || data.payload.kind == ChartPayload.Kind.Area
        if (range == null) ChartScale.axis(0.0, 1.0) else ChartScale.axis(range.start, range.endInclusive, includeZero = includeZero)
    }
    val xAxis: ChartScale.Axis? = if (data.usesNumericXAxis) data.xRange?.let { ChartScale.axis(it.start, it.endInclusive) } else null
    val plotWidth: Float = size.width - left
    val plotHeight: Float = size.height - bottom - top
    val bandWidth: Float = plotWidth / maxOf(1, data.categories.size)

    fun y(value: Double): Float = top + plotHeight * (1f - yAxis.fraction(value).toFloat())

    fun categoryCenter(index: Int): Float = left + bandWidth * (index + 0.5f)

    fun x(point: ChartPayload.Point): Float {
        val axis = xAxis
        val pointX = point.x
        if (axis != null && pointX != null) return left + plotWidth * axis.fraction(pointX).toFloat()
        return categoryCenter(data.categories.indexOf(point.label).coerceAtLeast(0))
    }

    fun selection(offset: Offset): ChartSelection? {
        if (offset.x < left - 8f) return null
        val axis = xAxis
        if (axis != null) {
            val fraction = ((offset.x - left) / plotWidth).coerceIn(0f, 1f)
            return ChartSelection.NumericX(axis.minimum + (axis.maximum - axis.minimum) * fraction)
        }
        if (data.categories.isEmpty()) return null
        val index = ((offset.x - left) / bandWidth).toInt().coerceIn(0, data.categories.lastIndex)
        return ChartSelection.Category(index)
    }
}

@Composable
private fun ChartCanvas(data: ChartData, colors: List<Color>, theme: ChatTheme) {
    val measurer = rememberTextMeasurer()
    var selection by remember(data) { mutableStateOf<ChartSelection?>(null) }
    // Plain holder, not state: drawing records the latest layout for hit testing without recomposing.
    val geometryRef = remember(data) { arrayOfNulls<ChartGeometry>(1) }
    val labelStyle = TextStyle(fontSize = 11.sp, color = theme.mutedTextColor)
    val tooltipTitle = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = theme.primaryTextColor)
    val tooltipBody = TextStyle(fontSize = 12.sp, color = theme.secondaryTextColor)
    val tooltipValue = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = theme.primaryTextColor)
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(220.dp)
            .pointerInput(data) {
                detectTapGestures { offset ->
                    val tapped = geometryRef[0]?.selection(offset)
                    selection = if (tapped == selection) null else tapped
                }
            }
            .pointerInput(data) {
                detectDragGestures(
                    onDragStart = { offset -> selection = geometryRef[0]?.selection(offset) },
                    onDrag = { change, _ -> selection = geometryRef[0]?.selection(change.position) },
                )
            },
    ) {
        val yPreview = ChartGeometry(data, size, 0f, 0f, 0f).yAxis
        val yLabels = yPreview.ticks.map { measurer.measure(ChartData.format(it), labelStyle) }
        val left = (yLabels.maxOfOrNull { it.size.width } ?: 0) + 8.dp.toPx()
        val bottom = 20.dp.toPx()
        val top = 6.dp.toPx()
        val chart = ChartGeometry(data, size, left, bottom, top)
        geometryRef[0] = chart

        // Grid and y labels.
        chart.yAxis.ticks.forEachIndexed { index, tick ->
            val y = chart.y(tick)
            drawLine(theme.hairlineColor, Offset(left, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
            val label = yLabels.getOrNull(index) ?: measurer.measure(ChartData.format(tick), labelStyle)
            drawText(label, topLeft = Offset(left - 6.dp.toPx() - label.size.width, y - label.size.height / 2f))
        }
        drawXLabels(chart, measurer, labelStyle)

        val selectedCategory = (selection as? ChartSelection.Category)?.index
        when (data.payload.kind) {
            ChartPayload.Kind.Bar -> drawBars(chart, colors, selectedCategory)
            ChartPayload.Kind.Line -> drawLines(chart, colors, filled = false, selectedCategory)
            ChartPayload.Kind.Area -> drawLines(chart, colors, filled = true, selectedCategory)
            ChartPayload.Kind.Scatter -> drawScatter(chart, colors, selectedCategory)
        }

        // Selection rule and tooltip.
        val current = selection ?: return@Canvas
        val colorMap = data.seriesNames.zip(colors).toMap()
        val (ruleX, title, entries) = when (current) {
            is ChartSelection.Category -> {
                val label = data.categories.getOrNull(current.index) ?: return@Canvas
                Triple(chart.categoryCenter(current.index), label, data.entries(label))
            }
            is ChartSelection.NumericX -> {
                val nearest = data.nearestPoint(current.x) ?: return@Canvas
                Triple(chart.x(nearest.point), nearest.point.label, listOf(ChartData.Entry(nearest.series, nearest.point.y)))
            }
        }
        if (entries.isEmpty()) return@Canvas
        drawLine(
            theme.mutedTextColor.copy(alpha = 0.5f),
            Offset(ruleX, top),
            Offset(ruleX, size.height - bottom),
            strokeWidth = 1.dp.toPx(),
            pathEffect = if (current is ChartSelection.NumericX) PathEffect.dashPathEffect(floatArrayOf(6f, 6f)) else null,
        )
        drawTooltip(
            ruleX,
            measurer.measure(title, tooltipTitle),
            entries.map { entry ->
                Triple(
                    colorMap[entry.series] ?: theme.secondaryTextColor,
                    if (entries.size > 1) measurer.measure(entry.series, tooltipBody) else null,
                    measurer.measure(ChartData.format(entry.value), tooltipValue),
                )
            },
            theme,
        )
    }
}

private fun DrawScope.drawXLabels(chart: ChartGeometry, measurer: TextMeasurer, style: TextStyle) {
    val axis = chart.xAxis
    val labels: List<Pair<Float, String>> = if (axis != null) {
        axis.ticks.map { chart.left + chart.plotWidth * axis.fraction(it).toFloat() to ChartData.format(it) }
    } else {
        chart.data.categories.mapIndexed { index, label -> chart.categoryCenter(index) to label }
    }
    if (labels.isEmpty()) return
    val measured = labels.map { measurer.measure(it.second, style, maxLines = 1) }
    val widest = measured.maxOf { it.size.width } + 8.dp.toPx()
    val stride = maxOf(1, ceil(widest * labels.size / chart.plotWidth).toInt())
    labels.forEachIndexed { index, (x, _) ->
        if (index % stride != 0) return@forEachIndexed
        val layout = measured[index]
        val left = (x - layout.size.width / 2f).coerceIn(chart.left, size.width - layout.size.width)
        drawText(layout, topLeft = Offset(left, size.height - chart.bottom + 4.dp.toPx()))
    }
}

private fun DrawScope.drawBars(chart: ChartGeometry, colors: List<Color>, selected: Int?) {
    val seriesCount = maxOf(1, chart.data.payload.series.size)
    val groupWidth = chart.bandWidth * 0.72f
    val gap = if (seriesCount > 1) 2.dp.toPx() else 0f
    val barWidth = ((groupWidth - gap * (seriesCount - 1)) / seriesCount).coerceAtLeast(1f)
    val baseline = chart.y(0.0.coerceIn(chart.yAxis.minimum, chart.yAxis.maximum))
    val radius = minOf(4.dp.toPx(), barWidth / 2)
    chart.data.payload.series.forEachIndexed { seriesIndex, series ->
        series.points.forEach { point ->
            val category = chart.data.categories.indexOf(point.label)
            if (category < 0) return@forEach
            val groupLeft = chart.categoryCenter(category) - groupWidth / 2
            val x = groupLeft + seriesIndex * (barWidth + gap)
            val y = chart.y(point.y)
            val topY = minOf(y, baseline)
            val height = maxOf(kotlin.math.abs(baseline - y), 1f)
            val alpha = if (selected != null && selected != category) 0.45f else 1f
            drawRoundRect(colors[seriesIndex].copy(alpha = alpha), Offset(x, topY), Size(barWidth, height), CornerRadius(radius, radius))
        }
    }
}

/** A smooth path through [points] (Catmull-Rom converted to cubic Béziers). */
private fun smoothPath(points: List<Offset>): Path {
    val path = Path()
    if (points.isEmpty()) return path
    path.moveTo(points[0].x, points[0].y)
    for (index in 0 until points.size - 1) {
        val p0 = points[maxOf(0, index - 1)]
        val p1 = points[index]
        val p2 = points[index + 1]
        val p3 = points[minOf(points.lastIndex, index + 2)]
        val c1 = Offset(p1.x + (p2.x - p0.x) / 6f, p1.y + (p2.y - p0.y) / 6f)
        val c2 = Offset(p2.x - (p3.x - p1.x) / 6f, p2.y - (p3.y - p1.y) / 6f)
        path.cubicTo(c1.x, c1.y, c2.x, c2.y, p2.x, p2.y)
    }
    return path
}

private fun DrawScope.drawLines(chart: ChartGeometry, colors: List<Color>, filled: Boolean, selected: Int?) {
    val baseline = chart.y(0.0.coerceIn(chart.yAxis.minimum, chart.yAxis.maximum))
    chart.data.payload.series.forEachIndexed { seriesIndex, series ->
        val color = colors[seriesIndex]
        val points = series.points
            .sortedBy { chart.data.categories.indexOf(it.label) }
            .map { Offset(chart.x(it), chart.y(it.y)) }
        if (points.isEmpty()) return@forEachIndexed
        val line = smoothPath(points)
        if (filled) {
            val area = smoothPath(points)
            area.lineTo(points.last().x, baseline)
            area.lineTo(points.first().x, baseline)
            area.close()
            drawPath(area, color.copy(alpha = 0.35f))
        }
        drawPath(line, color, style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        if (!filled) {
            series.points.forEach { point ->
                val category = chart.data.categories.indexOf(point.label)
                val dimmed = selected != null && selected != category
                drawCircle(color, radius = (if (dimmed) 2.5.dp else 3.5.dp).toPx(), center = Offset(chart.x(point), chart.y(point.y)))
            }
        }
    }
}

private fun DrawScope.drawScatter(chart: ChartGeometry, colors: List<Color>, selected: Int?) {
    chart.data.payload.series.forEachIndexed { seriesIndex, series ->
        series.points.forEach { point ->
            val category = chart.data.categories.indexOf(point.label)
            val dimmed = chart.xAxis == null && selected != null && selected != category
            drawCircle(colors[seriesIndex], radius = (if (dimmed) 3.dp else 4.5.dp).toPx(), center = Offset(chart.x(point), chart.y(point.y)))
        }
    }
}

/** The popover shown while touching or dragging across the chart, kept inside the plot. */
private fun DrawScope.drawTooltip(
    anchorX: Float,
    title: TextLayoutResult,
    rows: List<Triple<Color, TextLayoutResult?, TextLayoutResult>>,
    theme: ChatTheme,
) {
    val padding = 8.dp.toPx()
    val dot = 6.dp.toPx()
    val spacing = 6.dp.toPx()
    val rowHeights = rows.map { (_, name, value) -> maxOf(name?.size?.height ?: 0, value.size.height).toFloat() }
    val rowWidths = rows.map { (_, name, value) -> dot + spacing + (name?.let { it.size.width + spacing } ?: 0f) + value.size.width }
    val width = maxOf(title.size.width.toFloat(), rowWidths.maxOrNull() ?: 0f) + padding * 2
    val height = title.size.height + rowHeights.sum() + 4.dp.toPx() * rows.size + padding * 2
    val left = (anchorX - width / 2).coerceIn(0f, maxOf(0f, size.width - width))
    val top = 0f
    val radius = CornerRadius(10.dp.toPx())
    drawRoundRect(theme.elevatedSurfaceColor, Offset(left, top), Size(width, height), radius)
    drawRoundRect(theme.hairlineColor, Offset(left, top), Size(width, height), radius, style = Stroke(1.dp.toPx()))
    drawText(title, topLeft = Offset(left + padding, top + padding))
    var y = top + padding + title.size.height + 4.dp.toPx()
    rows.forEachIndexed { index, (color, name, value) ->
        val rowHeight = rowHeights[index]
        var x = left + padding
        drawCircle(color, radius = dot / 2, center = Offset(x + dot / 2, y + rowHeight / 2))
        x += dot + spacing
        if (name != null) {
            drawText(name, topLeft = Offset(x, y + (rowHeight - name.size.height) / 2))
            x += name.size.width + spacing
        }
        drawText(value, topLeft = Offset(x, y + (rowHeight - value.size.height) / 2))
        y += rowHeight + 4.dp.toPx()
    }
}
