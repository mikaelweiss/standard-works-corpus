package dev.openchatui.core

import dev.openchatui.models.GeoCoordinate
import dev.openchatui.models.LinkPreviewPayload
import dev.openchatui.models.SportsPayload
import dev.openchatui.models.TemperatureUnit
import dev.openchatui.models.WeatherPayload
import java.time.Instant

public data class WeatherQuery(
    /** Display name for the location, for example "Lisbon". */
    val locationName: String,
    val coordinate: GeoCoordinate? = null,
    val unit: TemperatureUnit = TemperatureUnit.Celsius,
    val hourCount: Int = 12,
    val dayCount: Int = 7,
)

/** Supplies live weather to the weather card. */
public interface WeatherDataProvider {
    public suspend fun weather(query: WeatherQuery): WeatherPayload
}

public data class SportsQuery(
    val kind: SportsPayload.Kind,
    val league: String,
    val team: String? = null,
    val date: Instant? = null,
)

/** Supplies scores, schedules, and standings to the sports card. */
public interface SportsDataProvider {
    public suspend fun sports(query: SportsQuery): SportsPayload
}

/** Supplies web results for link previews and citations. */
public interface WebSearchProvider {
    public suspend fun search(query: String, limit: Int): List<LinkPreviewPayload>
}
