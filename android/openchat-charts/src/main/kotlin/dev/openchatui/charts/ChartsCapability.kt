package dev.openchatui.charts

import dev.openchatui.core.CapabilityContext
import dev.openchatui.core.CapabilityResult
import dev.openchatui.core.ChatCapability
import dev.openchatui.core.ToolArguments
import dev.openchatui.core.card
import dev.openchatui.core.failure
import dev.openchatui.models.ApprovalPolicy
import dev.openchatui.models.CapabilityId
import dev.openchatui.models.ChartPayload
import dev.openchatui.models.ChatToolDefinition
import dev.openchatui.models.JsonSchemaValue
import dev.openchatui.models.OpenChatLog
import dev.openchatui.ui.foundation.CapabilityViewRegistry
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlinx.serialization.SerializationException

/** Chart data prepared for display: invalid values dropped, categories in first-seen order. */
public class ChartData(payload: ChartPayload) {
    public data class Entry(val series: String, val value: Double)

    public data class NearestPoint(val series: String, val point: ChartPayload.Point)

    public val payload: ChartPayload

    /** Category labels in the order they first appear across series. */
    public val categories: List<String>

    init {
        val seenNames = mutableSetOf<String>()
        val cleaned = payload.series.take(MAXIMUM_SERIES).mapNotNull { series ->
            val trimmed = series.name.trim()
            val name = trimmed.ifEmpty { "Series ${seenNames.size + 1}" }
            if (!seenNames.add(name)) return@mapNotNull null
            val points = series.points
                .filter { it.y.isFinite() && (it.x?.isFinite() ?: true) }
                .take(MAXIMUM_POINTS_PER_SERIES)
            ChartPayload.Series(name = name, points = points)
        }
        this.payload = payload.copy(series = cleaned)
        categories = cleaned.flatMap { it.points }.map { it.label }.distinct()
    }

    public val seriesNames: List<String>
        get() = payload.series.map { it.name }

    public val isEmpty: Boolean
        get() = payload.series.all { it.points.isEmpty() }

    /** Scatter charts with an `x` on every point plot on a numeric axis; everything else is categorical. */
    public val usesNumericXAxis: Boolean
        get() = payload.kind == ChartPayload.Kind.Scatter && !isEmpty && payload.series.all { series -> series.points.all { it.x != null } }

    /** Values for one category across every series, in series order. Used by the tap tooltip. */
    public fun entries(category: String): List<Entry> = payload.series.mapNotNull { series ->
        series.points.firstOrNull { it.label == category }?.let { Entry(series.name, it.y) }
    }

    /** The point nearest to [x] on a numeric axis, for the scatter tooltip. */
    public fun nearestPoint(x: Double): NearestPoint? {
        var best: NearestPoint? = null
        var bestDistance = Double.MAX_VALUE
        for (series in payload.series) {
            for (point in series.points) {
                val pointX = point.x ?: continue
                val distance = abs(pointX - x)
                if (distance < bestDistance) {
                    best = NearestPoint(series.name, point)
                    bestDistance = distance
                }
            }
        }
        return best
    }

    /** Smallest and largest y across every series. */
    public val valueRange: ClosedFloatingPointRange<Double>?
        get() {
            val values = payload.series.flatMap { series -> series.points.map { it.y } }
            if (values.isEmpty()) return null
            return values.min()..values.max()
        }

    /** Smallest and largest x for a numeric axis. */
    public val xRange: ClosedFloatingPointRange<Double>?
        get() {
            val values = payload.series.flatMap { series -> series.points.mapNotNull { it.x } }
            if (values.isEmpty()) return null
            return values.min()..values.max()
        }

    public companion object {
        public const val MAXIMUM_SERIES: Int = 8
        public const val MAXIMUM_POINTS_PER_SERIES: Int = 500

        /** Up to two fraction digits with locale grouping, for example `1,234.5`. */
        public fun format(value: Double, locale: Locale = Locale.getDefault()): String {
            val formatter = NumberFormat.getNumberInstance(locale)
            formatter.minimumFractionDigits = 0
            formatter.maximumFractionDigits = 2
            return formatter.format(value)
        }
    }
}

/** Evenly spaced, human-friendly axis ticks (1, 2, 2.5, or 5 times a power of ten). */
public object ChartScale {
    public data class Axis(val minimum: Double, val maximum: Double, val ticks: List<Double>) {
        /** Position of [value] between 0 (minimum) and 1 (maximum). */
        public fun fraction(value: Double): Double = if (maximum == minimum) 0.5 else (value - minimum) / (maximum - minimum)
    }

    /**
     * Ticks covering [low]...[high]. Bar charts pass `includeZero` so bars grow from a zero baseline.
     * Returns a non-degenerate axis even for a single value.
     */
    public fun axis(low: Double, high: Double, targetTickCount: Int = 5, includeZero: Boolean = false): Axis {
        var minimum = if (includeZero) minOf(low, 0.0) else low
        var maximum = if (includeZero) maxOf(high, 0.0) else high
        if (!minimum.isFinite() || !maximum.isFinite()) return Axis(0.0, 1.0, listOf(0.0, 1.0))
        if (minimum == maximum) {
            val pad = if (minimum == 0.0) 1.0 else abs(minimum) * 0.5
            minimum -= pad
            maximum += pad
            if (includeZero && low >= 0) minimum = 0.0
        }
        val step = niceStep((maximum - minimum) / maxOf(1, targetTickCount - 1))
        val start = floor(minimum / step) * step
        val end = ceil(maximum / step) * step
        val ticks = mutableListOf<Double>()
        var tick = start
        var guard = 0
        while (tick <= end + step * 1e-9 && guard < 50) {
            ticks.add(if (abs(tick) < step * 1e-9) 0.0 else tick)
            tick += step
            guard += 1
        }
        return Axis(start, ticks.last(), ticks)
    }

    internal fun niceStep(rough: Double): Double {
        if (rough <= 0 || !rough.isFinite()) return 1.0
        val exponent = floor(log10(rough))
        val magnitude = 10.0.pow(exponent)
        val fraction = rough / magnitude
        val nice = when {
            fraction <= 1.0 -> 1.0
            fraction <= 2.0 -> 2.0
            fraction <= 2.5 -> 2.5
            fraction <= 5.0 -> 5.0
            else -> 10.0
        }
        return nice * magnitude
    }
}

/** Bar, line, area, and scatter charts drawn natively on a Compose canvas. */
public class ChartsCapability : ChatCapability {
    override val id: String = CapabilityId.CHART
    override val displayName: String = "Charts"
    override val systemImage: String = "chart.bar.xaxis"
    override val defaultApprovalPolicy: ApprovalPolicy = ApprovalPolicy.AlwaysAllow

    override val tools: List<ChatToolDefinition>
        get() {
            val point = JsonSchemaValue.Object(
                properties = mapOf(
                    "label" to JsonSchemaValue.String("Category label, or the formatted x value."),
                    "x" to JsonSchemaValue.Number("Numeric x value, for scatter charts only."),
                    "y" to JsonSchemaValue.Number("The value to plot."),
                ),
                required = listOf("label", "y"),
            )
            val series = JsonSchemaValue.Object(
                properties = mapOf(
                    "name" to JsonSchemaValue.String("Legend name for this series, for example \"2025\"."),
                    "points" to JsonSchemaValue.Array(point),
                ),
                required = listOf("name", "points"),
            )
            return listOf(
                ChatToolDefinition(
                    name = TOOL_NAME,
                    description = "Show data as a chart in the chat. Use several series for grouped bars or multiple lines.",
                    parameters = JsonSchemaValue.Object(
                        properties = mapOf(
                            "kind" to JsonSchemaValue.String("Chart type.", listOf("bar", "line", "area", "scatter")),
                            "title" to JsonSchemaValue.String("Short chart title."),
                            "subtitle" to JsonSchemaValue.String("Units or context, for example \"Seattle, in inches\"."),
                            "xAxisLabel" to JsonSchemaValue.String(),
                            "yAxisLabel" to JsonSchemaValue.String(),
                            "series" to JsonSchemaValue.Array(series, "Up to 8 series."),
                        ),
                        required = listOf("kind", "title", "series"),
                    ),
                ),
            )
        }

    override suspend fun execute(toolName: String, argumentsJson: String, context: CapabilityContext): CapabilityResult {
        if (toolName != TOOL_NAME) return CapabilityResult.failure("This chart tool isn't available.")
        val payload = try {
            ToolArguments(argumentsJson).decode<ChartPayload>()
        } catch (error: SerializationException) {
            log.error("Chart arguments failed to decode: $error")
            return CapabilityResult.failure("The chart data was incomplete, so no chart was shown.")
        } catch (error: IllegalArgumentException) {
            log.error("Chart arguments failed to decode: $error")
            return CapabilityResult.failure("The chart data was incomplete, so no chart was shown.")
        }
        val data = ChartData(payload)
        if (data.isEmpty) return CapabilityResult.failure("The chart had no values to plot, so no chart was shown.")
        return CapabilityResult.card(id, data.payload.title, data.payload)
    }

    public companion object {
        public const val TOOL_NAME: String = "show_chart"
        private val log = OpenChatLog("Charts")
    }
}

/** Renders chart cards and returns the charts capability. */
public fun CapabilityViewRegistry.registerCharts(): List<ChatCapability> {
    registerCard<ChartPayload>(CapabilityId.CHART) { payload, _, _ -> ChartCardView(payload) }
    return listOf(ChartsCapability())
}
