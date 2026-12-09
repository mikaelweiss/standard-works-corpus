package dev.openchatui.maps

import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.os.Build
import dev.openchatui.core.CapabilityContext
import dev.openchatui.core.CapabilityResult
import dev.openchatui.core.ChatCapability
import dev.openchatui.core.ToolArguments
import dev.openchatui.core.card
import dev.openchatui.core.failure
import dev.openchatui.models.ApprovalPolicy
import dev.openchatui.models.CapabilityId
import dev.openchatui.models.ChatToolDefinition
import dev.openchatui.models.GeoCoordinate
import dev.openchatui.models.JsonSchemaValue
import dev.openchatui.models.MapPayload
import dev.openchatui.models.OpenChatLog
import dev.openchatui.models.PlaceListPayload
import dev.openchatui.ui.foundation.CapabilityViewRegistry
import java.io.IOException
import java.net.URLEncoder
import java.text.NumberFormat
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume
import kotlin.math.PI
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException

// Search

/** Finds places for a text query. [GeocoderPlaceSearch] uses the platform geocoder. */
public interface PlaceSearchProvider {
    public suspend fun search(query: String, near: GeoCoordinate?, limit: Int): List<PlaceListPayload.Place>
}

/**
 * Place search with `android.location.Geocoder`. Needs no API key or location permission. Devices
 * without a geocoder backend return no results, which the tools report in plain language.
 */
public class GeocoderPlaceSearch(private val context: Context, private val locale: Locale = Locale.getDefault()) : PlaceSearchProvider {
    override suspend fun search(query: String, near: GeoCoordinate?, limit: Int): List<PlaceListPayload.Place> {
        if (!Geocoder.isPresent()) return emptyList()
        val geocoder = Geocoder(context, locale)
        val count = limit.coerceIn(1, 25)
        val addresses: List<Address> = if (Build.VERSION.SDK_INT >= 33) {
            suspendCancellableCoroutine { continuation ->
                val listener = object : Geocoder.GeocodeListener {
                    override fun onGeocode(addresses: MutableList<Address>) {
                        continuation.resume(addresses.toList())
                    }

                    override fun onError(errorMessage: String?) {
                        log.error("Geocoder search failed: $errorMessage")
                        continuation.resume(emptyList())
                    }
                }
                if (near != null && near.isValid) {
                    val box = 0.1
                    geocoder.getFromLocationName(
                        query, count, near.latitude - box, near.longitude - box, near.latitude + box, near.longitude + box, listener,
                    )
                } else {
                    geocoder.getFromLocationName(query, count, listener)
                }
            }
        } else {
            withContext(Dispatchers.IO) { legacySearch(geocoder, query, count) }
        }
        return addresses.mapIndexed { index, address ->
            val lines = (0..address.maxAddressLineIndex).mapNotNull { address.getAddressLine(it) }
            PlaceListPayload.Place(
                id = "search_$index",
                name = address.featureName?.takeIf { it.isNotBlank() && it != address.subThoroughfare } ?: query,
                address = lines.joinToString(", ").ifEmpty { null },
                coordinate = if (address.hasLatitude() && address.hasLongitude()) GeoCoordinate(address.latitude, address.longitude) else null,
                websiteUrl = address.url,
            )
        }
    }

    @Suppress("DEPRECATION")
    private fun legacySearch(geocoder: Geocoder, query: String, count: Int): List<Address> = try {
        geocoder.getFromLocationName(query, count).orEmpty()
    } catch (error: IOException) {
        log.error("Geocoder search failed: $error")
        emptyList()
    }

    private companion object {
        val log = OpenChatLog("Maps")
    }
}

/** Text helpers shared by the map and place cards. Pure so they can be tested. */
public object PlaceText {
    /** `"1 place"`, `"3 places"`. */
    public fun countLabel(count: Int): String = if (count == 1) "1 place" else "$count places"

    /** `"Fall colors · Seasonal road"` from highlights, or the category and rating when there are none. */
    public fun tagLine(place: PlaceListPayload.Place, locale: Locale = Locale.getDefault()): String? {
        val parts = place.highlights.orEmpty().map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
        if (parts.isEmpty()) {
            place.category?.takeIf { it.isNotEmpty() }?.let(parts::add)
            val rating = place.rating
            if (rating != null && rating.isFinite() && rating > 0) {
                val formatter = NumberFormat.getNumberInstance(locale).apply {
                    minimumFractionDigits = 1
                    maximumFractionDigits = 1
                }
                parts.add("${formatter.format(rating)} stars")
            }
        }
        return if (parts.isEmpty()) null else parts.joinToString(" · ")
    }

    /** Turns `MKPOICategoryNationalPark` or `NationalPark` into `"National park"`. */
    public fun categoryName(rawValue: String): String {
        val trimmed = rawValue.removePrefix("MKPOICategory")
        val words = mutableListOf<String>()
        val current = StringBuilder()
        for (character in trimmed) {
            if (character.isUpperCase() && current.isNotEmpty()) {
                words.add(current.toString())
                current.clear()
            }
            current.append(character)
        }
        if (current.isNotEmpty()) words.add(current.toString())
        val sentence = words.joinToString(" ") { it.lowercase() }
        return sentence.replaceFirstChar { it.uppercase() }
    }

    /**
     * A `geo:` link that opens the system maps app with a pin, for example
     * `geo:47.6,-122.3?q=47.6,-122.3(Harbor%20Roasters)`. Falls back to a search by address or name.
     */
    public fun mapsUri(name: String, coordinate: GeoCoordinate?, address: String? = null): String {
        if (coordinate != null && coordinate.isValid) {
            val point = "${coordinate.latitude},${coordinate.longitude}"
            val label = name.replace("(", "").replace(")", "").trim()
            return if (label.isEmpty()) "geo:$point?q=$point" else "geo:$point?q=$point(${encode(label)})"
        }
        val query = address?.takeIf { it.isNotBlank() } ?: name
        return "geo:0,0?q=${encode(query)}"
    }

    private fun encode(text: String): String = URLEncoder.encode(text, Charsets.UTF_8.name()).replace("+", "%20")
}

/** The visible region for a map card: the payload's center and span, or one that fits every pin. */
public object MapRegionMath {
    public const val MINIMUM_SPAN: Double = 0.005
    public const val DEFAULT_SPAN: Double = 0.05

    public data class Region(val center: GeoCoordinate, val spanDegrees: Double)

    public fun region(payload: MapPayload): Region? {
        val pins = payload.pins.map { it.coordinate }.filter { it.isValid }
        val requestedSpan = payload.spanDegrees?.takeIf { it.isFinite() && it > 0 }
        val center = payload.center
        if (center != null && center.isValid) {
            val span = requestedSpan ?: fittedSpan(pins) ?: DEFAULT_SPAN
            return Region(center, max(span, MINIMUM_SPAN))
        }
        if (pins.isEmpty()) return null
        val latitudes = pins.map { it.latitude }
        val longitudes = pins.map { it.longitude }
        val fitted = GeoCoordinate((latitudes.min() + latitudes.max()) / 2, (longitudes.min() + longitudes.max()) / 2)
        val span = requestedSpan ?: fittedSpan(pins) ?: DEFAULT_SPAN
        return Region(fitted, max(span, MINIMUM_SPAN))
    }

    internal fun fittedSpan(pins: List<GeoCoordinate>): Double? {
        if (pins.size <= 1) return null
        val latitudeRange = pins.maxOf { it.latitude } - pins.minOf { it.latitude }
        val longitudeRange = pins.maxOf { it.longitude } - pins.minOf { it.longitude }
        return min(max(latitudeRange, longitudeRange) * 1.6, 90.0)
    }
}

/**
 * Web Mercator projection for the native map preview. Positions are fractions of the viewport,
 * so `(0.5, 0.5)` is the center and values outside 0...1 are off screen.
 */
public class MapProjection(region: MapRegionMath.Region, private val aspectRatio: Double) {
    private val centerX = mercatorX(region.center.longitude)
    private val centerY = mercatorY(region.center.latitude)

    /** Normalized Mercator units visible vertically and horizontally. */
    public val visibleHeight: Double
    public val visibleWidth: Double

    init {
        val halfSpan = region.spanDegrees / 2
        val top = mercatorY((region.center.latitude + halfSpan).coerceAtMost(MAX_LATITUDE))
        val bottom = mercatorY((region.center.latitude - halfSpan).coerceAtLeast(-MAX_LATITUDE))
        val height = max(bottom - top, 1e-9)
        // Wide spans of longitude must also fit across, so the span covers whichever is larger.
        val widthFromSpan = region.spanDegrees / 360.0
        val safeAspect = if (aspectRatio.isFinite() && aspectRatio > 0) aspectRatio else 1.0
        visibleHeight = max(height, widthFromSpan / safeAspect)
        visibleWidth = visibleHeight * safeAspect
    }

    public data class Point(val x: Double, val y: Double) {
        public val isVisible: Boolean
            get() = x in 0.0..1.0 && y in 0.0..1.0
    }

    public fun project(coordinate: GeoCoordinate): Point = Point(
        x = 0.5 + (mercatorX(coordinate.longitude) - centerX) / visibleWidth,
        y = 0.5 + (mercatorY(coordinate.latitude) - centerY) / visibleHeight,
    )

    /** Latitude at a vertical viewport fraction, for drawing graticule lines. */
    public fun latitude(y: Double): Double {
        val mercator = centerY + (y - 0.5) * visibleHeight
        val radians = kotlin.math.atan(kotlin.math.sinh(PI * (1 - 2 * mercator)))
        return Math.toDegrees(radians)
    }

    public fun longitude(x: Double): Double = (centerX + (x - 0.5) * visibleWidth) * 360.0 - 180.0

    public companion object {
        public const val MAX_LATITUDE: Double = 85.051_128

        public fun mercatorX(longitude: Double): Double = (longitude + 180.0) / 360.0

        public fun mercatorY(latitude: Double): Double {
            val clamped = latitude.coerceIn(-MAX_LATITUDE, MAX_LATITUDE)
            val radians = Math.toRadians(clamped)
            return (1 - ln(tan(radians) + 1 / kotlin.math.cos(radians)) / PI) / 2
        }
    }
}

// Arguments

/** What the model sends. Flat coordinates and optional IDs are easier for models than the stored payloads. */
@Serializable
internal data class MapToolArguments(
    val title: String? = null,
    val query: String? = null,
    val near: GeoCoordinate? = null,
    val spanDegrees: Double? = null,
    val pins: List<Pin>? = null,
) {
    @Serializable
    data class Pin(val title: String, val subtitle: String? = null, val latitude: Double, val longitude: Double)
}

@Serializable
internal data class PlaceToolArguments(
    val title: String? = null,
    val query: String? = null,
    val near: GeoCoordinate? = null,
    val places: List<Place>? = null,
) {
    @Serializable
    data class Place(
        val name: String,
        val summary: String? = null,
        val category: String? = null,
        val address: String? = null,
        val latitude: Double? = null,
        val longitude: Double? = null,
        val rating: Double? = null,
        val imageURL: String? = null,
        val websiteURL: String? = null,
        val highlights: List<String>? = null,
    )
}

internal object MapsArguments {
    fun webUrl(text: String?): String? {
        val trimmed = text?.trim() ?: return null
        val scheme = trimmed.substringBefore("://", "").lowercase()
        if (scheme != "http" && scheme != "https") return null
        val host = trimmed.substringAfter("://").substringBefore('/').substringBefore('?')
        return if (host.isEmpty()) null else trimmed
    }

    fun coordinate(latitude: Double?, longitude: Double?): GeoCoordinate? {
        if (latitude == null || longitude == null) return null
        val coordinate = GeoCoordinate(latitude, longitude)
        return if (coordinate.isValid) coordinate else null
    }

    val nearSchema: JsonSchemaValue = JsonSchemaValue.Object(
        properties = mapOf("latitude" to JsonSchemaValue.Number(), "longitude" to JsonSchemaValue.Number()),
        required = listOf("latitude", "longitude"),
        description = "Search around this point.",
    )

    inline fun <reified T> decode(json: String): T? = try {
        ToolArguments(json).decode<T>()
    } catch (error: SerializationException) {
        log.error("Map arguments failed to decode: $error")
        null
    } catch (error: IllegalArgumentException) {
        log.error("Map arguments failed to decode: $error")
        null
    }

    val log = OpenChatLog("Maps")
}

// Capabilities

/** A map with pins, from given coordinates or a place search. */
public class MapsCapability(private val searchProvider: PlaceSearchProvider? = null) : ChatCapability {
    override val id: String = CapabilityId.MAP
    override val displayName: String = "Maps"
    override val systemImage: String = "map"
    override val defaultApprovalPolicy: ApprovalPolicy = ApprovalPolicy.AlwaysAllow

    override val tools: List<ChatToolDefinition>
        get() = listOf(
            ChatToolDefinition(
                name = TOOL_NAME,
                description = "Show a map with pins. Pass pins with coordinates, or a search query to find places.",
                parameters = JsonSchemaValue.Object(
                    properties = mapOf(
                        "title" to JsonSchemaValue.String("Short map title, for example \"Coffee near Pike Place\"."),
                        "query" to JsonSchemaValue.String("What to search for when you don't have coordinates."),
                        "near" to MapsArguments.nearSchema,
                        "spanDegrees" to JsonSchemaValue.Number("Visible height of the map in degrees of latitude."),
                        "pins" to JsonSchemaValue.Array(
                            JsonSchemaValue.Object(
                                properties = mapOf(
                                    "title" to JsonSchemaValue.String(),
                                    "subtitle" to JsonSchemaValue.String(),
                                    "latitude" to JsonSchemaValue.Number(),
                                    "longitude" to JsonSchemaValue.Number(),
                                ),
                                required = listOf("title", "latitude", "longitude"),
                            ),
                        ),
                    ),
                    required = listOf("title"),
                ),
            ),
        )

    override suspend fun execute(toolName: String, argumentsJson: String, context: CapabilityContext): CapabilityResult {
        val arguments = MapsArguments.decode<MapToolArguments>(argumentsJson)
            ?: return CapabilityResult.failure("The map details were incomplete, so no map was shown.")
        var pins = arguments.pins.orEmpty().mapIndexedNotNull { index, pin ->
            MapsArguments.coordinate(pin.latitude, pin.longitude)?.let { MapPayload.Pin("pin_$index", pin.title, pin.subtitle, it) }
        }
        val title = arguments.title ?: arguments.query ?: "Map"
        val query = arguments.query
        if (pins.isEmpty() && query != null) {
            val provider = searchProvider
                ?: return CapabilityResult.failure("Place search isn't available in this app. Send coordinates instead.")
            val places = try {
                provider.search(query, arguments.near, MAXIMUM_PINS)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                MapsArguments.log.error("Map search failed: $error")
                return CapabilityResult.failure("Place search didn't return results. Try a different search.")
            }
            pins = places.mapNotNull { place -> place.coordinate?.let { MapPayload.Pin(place.id, place.name, place.address, it) } }
        }
        if (pins.isEmpty()) return CapabilityResult.failure("No places were found to show on the map.")
        val payload = MapPayload(title, arguments.near, arguments.spanDegrees, pins.take(MAXIMUM_PINS))
        val names = payload.pins.joinToString(", ") { it.title }
        return CapabilityResult.card(id, title, payload, summary = "Showed ${PlaceText.countLabel(payload.pins.size)}: $names")
    }

    public companion object {
        public const val TOOL_NAME: String = "show_map"
        public const val MAXIMUM_PINS: Int = 25
    }
}

/** A curated list of places with descriptions and highlights. */
public class PlaceListCapability(private val searchProvider: PlaceSearchProvider? = null) : ChatCapability {
    override val id: String = CapabilityId.PLACE_LIST
    override val displayName: String = "Place lists"
    override val systemImage: String = "list.star"
    override val defaultApprovalPolicy: ApprovalPolicy = ApprovalPolicy.AlwaysAllow

    override val tools: List<ChatToolDefinition>
        get() = listOf(
            ChatToolDefinition(
                name = TOOL_NAME,
                description = "Show a list of recommended places with a short description and highlights for each. " +
                    "Pass places, or a search query to find them.",
                parameters = JsonSchemaValue.Object(
                    properties = mapOf(
                        "title" to JsonSchemaValue.String("List title, for example \"Scenic drives near Denver\"."),
                        "query" to JsonSchemaValue.String("What to search for when you don't have place details."),
                        "near" to MapsArguments.nearSchema,
                        "places" to JsonSchemaValue.Array(
                            JsonSchemaValue.Object(
                                properties = mapOf(
                                    "name" to JsonSchemaValue.String(),
                                    "summary" to JsonSchemaValue.String("One or two sentences."),
                                    "category" to JsonSchemaValue.String(),
                                    "address" to JsonSchemaValue.String(),
                                    "latitude" to JsonSchemaValue.Number(),
                                    "longitude" to JsonSchemaValue.Number(),
                                    "rating" to JsonSchemaValue.Number("0 to 5."),
                                    "imageURL" to JsonSchemaValue.String(),
                                    "websiteURL" to JsonSchemaValue.String(),
                                    "highlights" to JsonSchemaValue.Array(
                                        JsonSchemaValue.String(),
                                        "Two or three short tags, for example \"Fall colors\".",
                                    ),
                                ),
                                required = listOf("name"),
                            ),
                        ),
                    ),
                    required = listOf("title"),
                ),
            ),
        )

    override suspend fun execute(toolName: String, argumentsJson: String, context: CapabilityContext): CapabilityResult {
        val arguments = MapsArguments.decode<PlaceToolArguments>(argumentsJson)
            ?: return CapabilityResult.failure("The place details were incomplete, so no list was shown.")
        var places = arguments.places.orEmpty().mapIndexed { index, place ->
            PlaceListPayload.Place(
                id = "place_$index",
                name = place.name,
                summary = place.summary,
                category = place.category,
                address = place.address,
                coordinate = MapsArguments.coordinate(place.latitude, place.longitude),
                rating = place.rating?.takeIf { it.isFinite() }?.coerceIn(0.0, 5.0),
                imageUrl = MapsArguments.webUrl(place.imageURL),
                websiteUrl = MapsArguments.webUrl(place.websiteURL),
                highlights = place.highlights,
            )
        }
        val title = arguments.title ?: arguments.query ?: "Places"
        val query = arguments.query
        if (places.isEmpty() && query != null) {
            val provider = searchProvider
                ?: return CapabilityResult.failure("Place search isn't available in this app. Send place details instead.")
            places = try {
                provider.search(query, arguments.near, MAXIMUM_PLACES)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                MapsArguments.log.error("Place search failed: $error")
                return CapabilityResult.failure("Place search didn't return results. Try a different search.")
            }
        }
        if (places.isEmpty()) return CapabilityResult.failure("No places were found to show.")
        val payload = PlaceListPayload(title, places.take(MAXIMUM_PLACES))
        return CapabilityResult.card(id, title, payload, summary = "Showed ${PlaceText.countLabel(payload.places.size)}")
    }

    public companion object {
        public const val TOOL_NAME: String = "show_places"
        public const val MAXIMUM_PLACES: Int = 12
    }
}

/**
 * Renders map and place list cards. Pass a [PlaceSearchProvider] such as [GeocoderPlaceSearch] to
 * let the model search by name; `null` keeps the tools to coordinates the model already has.
 */
public fun CapabilityViewRegistry.registerMaps(searchProvider: PlaceSearchProvider? = null): List<ChatCapability> {
    registerCard<MapPayload>(CapabilityId.MAP) { payload, _, context -> MapCardView(payload, context) }
    registerCard<PlaceListPayload>(CapabilityId.PLACE_LIST) { payload, _, context -> PlaceListCardView(payload, context) }
    return listOf(MapsCapability(searchProvider), PlaceListCapability(searchProvider))
}
