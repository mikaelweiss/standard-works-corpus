package dev.openchatui.charts

import dev.openchatui.core.CapabilityContext
import dev.openchatui.models.CapabilityId
import dev.openchatui.models.ChartPayload
import dev.openchatui.models.PayloadCoding
import dev.openchatui.models.decodePayload
import dev.openchatui.models.get
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

@DisplayName("Charts capability")
class ChartsCapabilityTest {
    private val context = CapabilityContext(conversationId = UUID.randomUUID())

    private val groupedBars = """
        {"kind":"bar","title":"Visitors","subtitle":"By quarter","series":[
          {"name":"2025","points":[{"label":"Q1","y":120},{"label":"Q2","y":140}]},
          {"name":"2026","points":[{"label":"Q1","y":150},{"label":"Q2","y":90}]}
        ]}
    """.trimIndent()

    @Test
    @DisplayName("The tool schema requires kind, title, and series and lists every chart kind")
    fun schema() {
        val tool = ChartsCapability().tools.single()
        assertEquals(ChartsCapability.TOOL_NAME, tool.name)
        val parameters = tool.parameters.jsonValue
        assertEquals(JsonArray(listOf("kind", "title", "series").map(::JsonPrimitive)), parameters["required"])
        assertEquals(JsonArray(listOf("bar", "line", "area", "scatter").map(::JsonPrimitive)), parameters["properties"]?.get("kind")?.get("enum"))
    }

    @Test
    @DisplayName("Grouped bars produce one chart card whose payload round-trips")
    fun groupedBarsRoundTrip() = runTest {
        val result = ChartsCapability().execute(ChartsCapability.TOOL_NAME, groupedBars, context)
        assertFalse(result.isError)
        val artifact = result.artifacts.single()
        assertEquals(CapabilityId.CHART, artifact.capabilityId)
        val payload = artifact.decodePayload<ChartPayload>()
        assertEquals(listOf("2025", "2026"), payload.series.map { it.name })
        assertEquals(PayloadCoding.decode<ChartPayload>(groupedBars), payload)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "{",
            """{"kind":"pie","title":"Nope","series":[]}""",
            """{"kind":"bar","title":"Empty","series":[{"name":"A","points":[]}]}""",
        ],
    )
    @DisplayName("Malformed or empty chart data is an error, not a blank card")
    fun rejectsBadInput(json: String) = runTest {
        val result = ChartsCapability().execute(ChartsCapability.TOOL_NAME, json, context)
        assertTrue(result.isError)
        assertTrue(result.artifacts.isEmpty())
    }

    @Test
    @DisplayName("Tooltip entries list every series for a category, in series order")
    fun tooltipEntries() {
        val data = ChartData(PayloadCoding.decode<ChartPayload>(groupedBars))
        assertEquals(listOf("Q1", "Q2"), data.categories)
        assertEquals(listOf(ChartData.Entry("2025", 140.0), ChartData.Entry("2026", 90.0)), data.entries("Q2"))
        assertTrue(data.entries("Q9").isEmpty())
    }

    @Test
    @DisplayName("Non-finite values, duplicate series names, and blank names are cleaned up")
    fun cleansData() {
        val payload = ChartPayload(
            kind = ChartPayload.Kind.Line,
            title = "T",
            series = listOf(
                ChartPayload.Series(" ", listOf(ChartPayload.Point("a", y = Double.NaN), ChartPayload.Point("b", y = 2.0))),
                ChartPayload.Series("Series 1", listOf(ChartPayload.Point("a", y = 1.0))),
                ChartPayload.Series("Other", listOf(ChartPayload.Point("c", y = Double.POSITIVE_INFINITY))),
            ),
        )
        val data = ChartData(payload)
        assertEquals(listOf("Series 1", "Other"), data.seriesNames)
        assertEquals(listOf(ChartPayload.Point("b", y = 2.0)), data.payload.series[0].points)
        assertTrue(data.payload.series[1].points.isEmpty())
    }

    @Test
    @DisplayName("Scatter charts use a numeric axis only when every point has an x value")
    fun numericAxis() {
        val numeric = ChartData(
            ChartPayload(
                kind = ChartPayload.Kind.Scatter,
                title = "T",
                series = listOf(ChartPayload.Series("A", listOf(ChartPayload.Point("1", 1.0, 2.0), ChartPayload.Point("4", 4.0, 3.0)))),
            ),
        )
        assertTrue(numeric.usesNumericXAxis)
        assertEquals(3.0, numeric.nearestPoint(3.2)?.point?.y)

        val mixed = ChartData(
            ChartPayload(
                kind = ChartPayload.Kind.Scatter,
                title = "T",
                series = listOf(ChartPayload.Series("A", listOf(ChartPayload.Point("1", 1.0, 2.0), ChartPayload.Point("b", y = 3.0)))),
            ),
        )
        assertFalse(mixed.usesNumericXAxis)
    }

    @Test
    @DisplayName("Series beyond the limit are dropped")
    fun seriesLimit() {
        val series = (1..12).map { ChartPayload.Series("S$it", listOf(ChartPayload.Point("a", y = it.toDouble()))) }
        val data = ChartData(ChartPayload(kind = ChartPayload.Kind.Bar, title = "T", series = series))
        assertEquals(ChartData.MAXIMUM_SERIES, data.seriesNames.size)
    }

    @Test
    @DisplayName("Axis ticks are round numbers that cover every value, and bars start at zero")
    fun axisTicks() {
        val axis = ChartScale.axis(3.0, 97.0)
        assertTrue(axis.minimum <= 3.0 && axis.maximum >= 97.0)
        assertEquals(listOf(0.0, 25.0, 50.0, 75.0, 100.0), axis.ticks)

        val bars = ChartScale.axis(40.0, 60.0, includeZero = true)
        assertEquals(0.0, bars.minimum)

        val negative = ChartScale.axis(-12.0, 8.0)
        assertTrue(negative.ticks.contains(0.0))
        assertTrue(negative.minimum <= -12.0 && negative.maximum >= 8.0)
    }

    @Test
    @DisplayName("A single value or non-finite range never produces a zero-height axis")
    fun degenerateAxis() {
        val single = ChartScale.axis(5.0, 5.0)
        assertTrue(single.maximum > single.minimum)
        val zero = ChartScale.axis(0.0, 0.0)
        assertTrue(zero.maximum > zero.minimum)
        val broken = ChartScale.axis(Double.NaN, 1.0)
        assertTrue(broken.maximum > broken.minimum)
    }

    @Test
    @DisplayName("Tooltip values keep up to two decimals")
    fun formatting() {
        assertEquals("1,234.5", ChartData.format(1234.5, Locale.US))
        assertEquals("0.33", ChartData.format(1.0 / 3.0, Locale.US))
        assertEquals("12", ChartData.format(12.0, Locale.US))
    }
}
