package dev.openchatui.maps

import dev.openchatui.core.CapabilityContext
import dev.openchatui.models.GeoCoordinate
import dev.openchatui.models.MapPayload
import dev.openchatui.models.PlaceListPayload
import dev.openchatui.models.decodePayload
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/** Returns canned places so map tools never touch the network in tests. */
private class StubPlaceSearch(private val places: List<PlaceListPayload.Place>) : PlaceSearchProvider {
    override suspend fun search(query: String, near: GeoCoordinate?, limit: Int): List<PlaceListPayload.Place> = places.take(limit)
}

@DisplayName("Maps and place lists")
class MapsCapabilityTest {
    private val context = CapabilityContext(conversationId = UUID.randomUUID())

    @Test
    @DisplayName("Pins with coordinates become a map card; invalid coordinates are dropped")
    fun pins() = runTest {
        val json = """{"title":"Coffee","pins":[{"title":"A","latitude":47.6,"longitude":-122.3},{"title":"Bad","latitude":120,"longitude":0}]}"""
        val result = MapsCapability(null).execute(MapsCapability.TOOL_NAME, json, context)
        assertFalse(result.isError)
        assertEquals(listOf("A"), result.artifacts.single().decodePayload<MapPayload>().pins.map { it.title })
    }

    @Test
    @DisplayName("A query without pins uses the search provider")
    fun searchFallback() = runTest {
        val search = StubPlaceSearch(
            listOf(
                PlaceListPayload.Place(id = "s1", name = "Harbor Roasters", coordinate = GeoCoordinate(47.6, -122.34)),
                PlaceListPayload.Place(id = "s2", name = "No Coordinates"),
            ),
        )
        val result = MapsCapability(search).execute(MapsCapability.TOOL_NAME, """{"title":"Coffee","query":"coffee"}""", context)
        assertEquals(listOf("Harbor Roasters"), result.artifacts.single().decodePayload<MapPayload>().pins.map { it.title })
    }

    @Test
    @DisplayName("A query with search turned off says so plainly")
    fun searchUnavailable() = runTest {
        val result = MapsCapability(null).execute(MapsCapability.TOOL_NAME, """{"title":"Coffee","query":"coffee"}""", context)
        assertTrue(result.isError)
        assertTrue(result.output.contains("isn't available"))
    }

    @Test
    @DisplayName("A search that throws reports a plain failure")
    fun searchFailure() = runTest {
        val failing = object : PlaceSearchProvider {
            override suspend fun search(query: String, near: GeoCoordinate?, limit: Int): List<PlaceListPayload.Place> =
                throw IllegalStateException("backend down")
        }
        val result = PlaceListCapability(failing).execute(PlaceListCapability.TOOL_NAME, """{"title":"Parks","query":"parks"}""", context)
        assertTrue(result.isError)
        assertFalse(result.output.contains("backend"))
    }

    @Test
    @DisplayName("Place lists keep highlights and drop links that aren't web links")
    fun placeList() = runTest {
        val json = """{"title":"Scenic drives","places":[{"name":"Guanella Pass","summary":"A high mountain road.",""" +
            """"highlights":["Fall colors","Seasonal road"],"websiteURL":"javascript:alert(1)","imageURL":"https://example.com/pass.jpg","rating":9}]}"""
        val result = PlaceListCapability(null).execute(PlaceListCapability.TOOL_NAME, json, context)
        val place = result.artifacts.single().decodePayload<PlaceListPayload>().places.single()
        assertNull(place.websiteUrl)
        assertEquals("https://example.com/pass.jpg", place.imageUrl)
        assertEquals(5.0, place.rating)
        assertEquals("Fall colors · Seasonal road", PlaceText.tagLine(place))
    }

    @Test
    @DisplayName("Place counts and tag lines read naturally")
    fun text() {
        assertEquals("1 place", PlaceText.countLabel(1))
        assertEquals("3 places", PlaceText.countLabel(3))
        assertEquals("Museum", PlaceText.tagLine(PlaceListPayload.Place(name = "Museum", category = "Museum")))
        assertEquals("Cafe · 4.5 stars", PlaceText.tagLine(PlaceListPayload.Place(name = "Cafe", category = "Cafe", rating = 4.5), Locale.US))
        assertNull(PlaceText.tagLine(PlaceListPayload.Place(name = "Nothing")))
        assertEquals("National park", PlaceText.categoryName("MKPOICategoryNationalPark"))
    }

    @Test
    @DisplayName("Map regions fit every pin and never collapse to zero")
    fun regions() {
        val single = MapPayload(title = "One", pins = listOf(MapPayload.Pin(title = "A", coordinate = GeoCoordinate(10.0, 20.0))))
        val singleRegion = MapRegionMath.region(single)!!
        assertEquals(GeoCoordinate(10.0, 20.0), singleRegion.center)
        assertEquals(MapRegionMath.DEFAULT_SPAN, singleRegion.spanDegrees)

        val pair = MapPayload(
            title = "Two",
            pins = listOf(
                MapPayload.Pin(title = "A", coordinate = GeoCoordinate(10.0, 20.0)),
                MapPayload.Pin(title = "B", coordinate = GeoCoordinate(12.0, 20.0)),
            ),
        )
        val pairRegion = MapRegionMath.region(pair)!!
        assertEquals(11.0, pairRegion.center.latitude)
        assertTrue(pairRegion.spanDegrees > 2)

        assertNull(MapRegionMath.region(MapPayload(title = "None", pins = emptyList())))
    }

    @Test
    @DisplayName("geo: links carry the coordinate and an encoded label, or search by address")
    fun mapsLink() {
        assertEquals(
            "geo:47.6,-122.3?q=47.6,-122.3(Harbor%20Roasters)",
            PlaceText.mapsUri("Harbor Roasters", GeoCoordinate(47.6, -122.3)),
        )
        assertEquals("geo:0,0?q=1%20Main%20St%2C%20Denver", PlaceText.mapsUri("Office", null, "1 Main St, Denver"))
        assertEquals("geo:0,0?q=Caf%C3%A9%20%26%20Bar", PlaceText.mapsUri("Café & Bar", GeoCoordinate(200.0, 0.0)))
    }

    @Test
    @DisplayName("The projection puts the region center in the middle and every fitted pin on screen")
    fun projection() {
        val payload = MapPayload(
            title = "Spread",
            pins = listOf(
                MapPayload.Pin(title = "A", coordinate = GeoCoordinate(47.5, -122.5)),
                MapPayload.Pin(title = "B", coordinate = GeoCoordinate(47.7, -122.1)),
            ),
        )
        val region = MapRegionMath.region(payload)!!
        val projection = MapProjection(region, aspectRatio = 2.0)
        val center = projection.project(region.center)
        assertEquals(0.5, center.x, 1e-9)
        assertEquals(0.5, center.y, 1e-9)
        for (pin in payload.pins) assertTrue(projection.project(pin.coordinate).isVisible, "${pin.title} is off screen")
        // North is up.
        assertTrue(projection.project(GeoCoordinate(47.7, -122.3)).y < projection.project(GeoCoordinate(47.5, -122.3)).y)
        assertEquals(47.6, projection.latitude(center.y), 1e-6)
    }

    @Test
    @DisplayName("Graticule steps are round and degree labels name the hemisphere")
    fun graticule() {
        assertEquals(0.05, graticuleStep(0.04), 1e-12)
        assertEquals(10.0, graticuleStep(7.0), 1e-12)
        assertEquals("47°N", degreeLabel(47.0, "N", "S"))
        assertEquals("0.25°S", degreeLabel(-0.25, "N", "S"))
        assertEquals("0°", degreeLabel(0.0, "N", "S"))
    }
}
