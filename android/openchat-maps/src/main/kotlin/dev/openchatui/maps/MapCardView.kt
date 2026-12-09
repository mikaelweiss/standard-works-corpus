package dev.openchatui.maps

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.openchatui.models.ChatTheme
import dev.openchatui.models.MapPayload
import dev.openchatui.ui.foundation.CapabilityCard
import dev.openchatui.ui.foundation.CapabilityPillButton
import dev.openchatui.ui.foundation.CapabilityPillStyle
import dev.openchatui.ui.foundation.CapabilityViewContext
import dev.openchatui.ui.foundation.LocalChatTheme
import dev.openchatui.ui.foundation.OpenChatLinks
import dev.openchatui.ui.foundation.accentColor
import dev.openchatui.ui.foundation.bodyStyle
import dev.openchatui.ui.foundation.canvasColor
import dev.openchatui.ui.foundation.captionStyle
import dev.openchatui.ui.foundation.capabilityCardRadius
import dev.openchatui.ui.foundation.cardFillColor
import dev.openchatui.ui.foundation.cardInsetColor
import dev.openchatui.ui.foundation.color
import dev.openchatui.ui.foundation.hairlineColor
import dev.openchatui.ui.foundation.mutedTextColor
import dev.openchatui.ui.foundation.onAccentColor
import dev.openchatui.ui.foundation.primaryTextColor
import dev.openchatui.ui.foundation.secondaryTextColor
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/** A map preview with pins, a title, and a place count. Tap to open a larger map. */
@Composable
public fun MapCardView(payload: MapPayload, context: CapabilityViewContext) {
    val theme = LocalChatTheme.current
    val androidContext = LocalContext.current
    val pins = payload.pins.filter { it.coordinate.isValid }
    val expand = {
        context.presentSheet(payload.title) { MapDetailView(payload) }
    }
    CapabilityCard(padding = 0.dp) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(190.dp)
                .clickable(role = Role.Button, onClickLabel = "Open a larger map", onClick = expand)
                .semantics { contentDescription = "Map of ${PlaceText.countLabel(pins.size)}. Open a larger map." },
        ) {
            MapCanvas(payload, Modifier.fillMaxWidth().height(190.dp), showLabels = pins.size <= 6)
        }
        Row(
            Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(payload.title, style = theme.bodyStyle.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(PlaceText.countLabel(pins.size), style = theme.captionStyle)
            }
            val single = pins.singleOrNull()
            if (single != null) {
                CapabilityPillButton(
                    "Open in Maps",
                    onClick = { OpenChatLinks.open(androidContext, PlaceText.mapsUri(single.title, single.coordinate)) },
                    icon = Icons.AutoMirrored.Filled.OpenInNew,
                    style = CapabilityPillStyle.Subtle,
                )
            } else {
                CapabilityPillButton("View map", onClick = expand, style = CapabilityPillStyle.Subtle)
            }
        }
    }
}

/** The larger map in a sheet: pinch to zoom, drag to pan, and a row per pin that opens the maps app. */
@Composable
internal fun MapDetailView(payload: MapPayload) {
    val theme = LocalChatTheme.current
    val androidContext = LocalContext.current
    val pins = payload.pins.filter { it.coordinate.isValid }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    val shape = RoundedCornerShape(theme.capabilityCardRadius)
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        MapCanvas(
            payload,
            Modifier
                .fillMaxWidth()
                .height(360.dp)
                .clip(shape)
                .border(1.dp, theme.hairlineColor, shape)
                .pointerInput(Unit) {
                    detectTransformGestures { _, panChange, zoomChange, _ ->
                        zoom = (zoom * zoomChange).coerceIn(0.25f, 32f)
                        pan += panChange
                    }
                },
            showLabels = true,
            zoom = zoom,
            pan = pan,
        )
        Column(Modifier.fillMaxWidth().clip(shape).background(theme.cardFillColor).border(1.dp, theme.hairlineColor, shape)) {
            pins.forEachIndexed { index, pin ->
                if (index > 0) Spacer(Modifier.fillMaxWidth().height(1.dp).background(theme.hairlineColor))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button, onClickLabel = "Open in Maps") {
                            OpenChatLinks.open(androidContext, PlaceText.mapsUri(pin.title, pin.coordinate))
                        }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(Icons.Filled.Place, contentDescription = null, tint = theme.accentColor, modifier = Modifier.size(22.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(pin.title, style = theme.bodyStyle)
                        pin.subtitle?.takeIf { it.isNotEmpty() }?.let { Text(it, style = theme.captionStyle) }
                    }
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, tint = theme.mutedTextColor, modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}

/**
 * A native coordinate map: a Web Mercator graticule with degree labels and teardrop pins. It needs
 * no map SDK, tiles, or API key, so it renders offline and in every host app.
 */
@Composable
internal fun MapCanvas(
    payload: MapPayload,
    modifier: Modifier,
    showLabels: Boolean,
    zoom: Float = 1f,
    pan: Offset = Offset.Zero,
) {
    val theme = LocalChatTheme.current
    val measurer = rememberTextMeasurer()
    val region = remember(payload) { MapRegionMath.region(payload) }
    val pins = payload.pins.filter { it.coordinate.isValid }
    val water = theme.colors.canvas.mixed(theme.colors.userBubble, 0.18).color
    val land = theme.cardInsetColor
    val gridColor = theme.colors.primaryText.withAlpha(0.07).color
    val pinLabelStyle = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = theme.primaryTextColor)
    val gridLabelStyle = TextStyle(fontSize = 9.sp, color = theme.mutedTextColor)
    Canvas(modifier.background(water)) {
        if (region == null) return@Canvas
        val scaled = region.copy(spanDegrees = region.spanDegrees / zoom)
        val projection = MapProjection(scaled, size.width.toDouble() / size.height.coerceAtLeast(1f))
        fun position(point: MapProjection.Point) = Offset(point.x.toFloat() * size.width + pan.x, point.y.toFloat() * size.height + pan.y)

        // A land wash over the water tint so the preview reads as a map, not a chart.
        drawRect(land.copy(alpha = 0.55f))
        drawGraticule(projection, pan, gridColor, theme, measurer, gridLabelStyle)

        val placed = pins.map { it to position(projection.project(it.coordinate)) }
        placed.forEach { (_, point) -> drawPin(point, theme.accentColor, theme.onAccentColor, 1f) }
        if (showLabels) {
            placed.forEach { (pin, point) ->
                val layout = measurer.measure(pin.title, pinLabelStyle, maxLines = 1, overflow = TextOverflow.Ellipsis, constraints = androidx.compose.ui.unit.Constraints(maxWidth = (size.width * 0.45f).toInt().coerceAtLeast(1)))
                val padding = 4.dp.toPx()
                val left = (point.x + 10.dp.toPx()).coerceAtMost(size.width - layout.size.width - padding * 2)
                val top = point.y - 22.dp.toPx() - layout.size.height / 2f
                drawRoundRect(
                    theme.colors.elevatedSurface.withAlpha(0.92).color,
                    Offset(left, top),
                    androidx.compose.ui.geometry.Size(layout.size.width + padding * 2, layout.size.height + padding),
                    androidx.compose.ui.geometry.CornerRadius(6.dp.toPx()),
                )
                drawText(layout, topLeft = Offset(left + padding, top + padding / 2))
            }
        }
    }
}

/** Latitude and longitude lines at a round degree step, with small edge labels. */
private fun DrawScope.drawGraticule(
    projection: MapProjection,
    pan: Offset,
    color: Color,
    theme: ChatTheme,
    measurer: androidx.compose.ui.text.TextMeasurer,
    labelStyle: TextStyle,
) {
    val topLatitude = projection.latitude(-pan.y.toDouble() / size.height)
    val bottomLatitude = projection.latitude((size.height - pan.y.toDouble()) / size.height)
    val leftLongitude = projection.longitude(-pan.x.toDouble() / size.width)
    val rightLongitude = projection.longitude((size.width - pan.x.toDouble()) / size.width)
    val step = graticuleStep(abs(topLatitude - bottomLatitude) / 4)
    val stroke = 1.dp.toPx()
    var latitude = floor(bottomLatitude / step) * step
    var guard = 0
    while (latitude <= topLatitude && guard < 40) {
        val y = projection.project(dev.openchatui.models.GeoCoordinate(latitude, 0.0)).y.toFloat() * size.height + pan.y
        drawLine(color, Offset(0f, y), Offset(size.width, y), stroke)
        val label = measurer.measure(degreeLabel(latitude, "N", "S"), labelStyle)
        drawText(label, topLeft = Offset(4.dp.toPx(), y - label.size.height - 1f))
        latitude += step
        guard += 1
    }
    var longitude = floor(leftLongitude / step) * step
    guard = 0
    while (longitude <= rightLongitude && guard < 40) {
        val x = projection.project(dev.openchatui.models.GeoCoordinate(0.0, longitude)).x.toFloat() * size.width + pan.x
        drawLine(color, Offset(x, 0f), Offset(x, size.height), stroke)
        longitude += step
        guard += 1
    }
    // Hairline frame so the map edge stays crisp against the card.
    drawRect(theme.colors.primaryText.withAlpha(0.06).color, style = Stroke(stroke))
}

internal fun graticuleStep(rough: Double): Double {
    if (!rough.isFinite() || rough <= 0) return 1.0
    val magnitude = 10.0.pow(floor(log10(rough)))
    val fraction = rough / magnitude
    val nice = when {
        fraction <= 1 -> 1.0
        fraction <= 2 -> 2.0
        fraction <= 5 -> 5.0
        else -> 10.0
    }
    return nice * magnitude
}

internal fun degreeLabel(value: Double, positive: String, negative: String): String {
    val magnitude = abs(value)
    val text = if (magnitude >= 1 || magnitude == 0.0) {
        String.format(java.util.Locale.ROOT, "%.0f", magnitude)
    } else {
        String.format(java.util.Locale.ROOT, "%.3f", magnitude).trimEnd('0').trimEnd('.')
    }
    return if (magnitude == 0.0) "0°" else "$text°${if (value > 0) positive else negative}"
}

/** A teardrop marker whose tip sits exactly on [tip]. */
private fun DrawScope.drawPin(tip: Offset, fill: Color, dot: Color, scale: Float) {
    val radius = 9.dp.toPx() * scale
    val center = Offset(tip.x, tip.y - radius * 2.1f)
    val path = Path().apply {
        moveTo(tip.x, tip.y)
        cubicTo(tip.x - radius * 0.35f, tip.y - radius * 0.8f, center.x - radius, center.y + radius * 0.6f, center.x - radius, center.y)
        arcTo(androidx.compose.ui.geometry.Rect(center, radius), 180f, 180f, false)
        cubicTo(center.x + radius, center.y + radius * 0.6f, tip.x + radius * 0.35f, tip.y - radius * 0.8f, tip.x, tip.y)
        close()
    }
    drawCircle(Color.Black.copy(alpha = 0.18f), radius = radius * 0.45f, center = Offset(tip.x, tip.y + 1.dp.toPx()))
    drawPath(path, fill)
    drawPath(path, Color.White.copy(alpha = 0.85f), style = Stroke(1.5.dp.toPx()))
    drawCircle(dot, radius = radius * 0.38f, center = center)
}
