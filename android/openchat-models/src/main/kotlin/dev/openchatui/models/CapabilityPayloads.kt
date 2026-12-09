@file:UseSerializers(InstantSerializer::class)

package dev.openchatui.models

import java.time.Instant
import java.util.Base64
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

// Shared payloads produced by tools and rendered by opt-in capability modules.
// Keeping them in L0 lets transports, core, and renderers agree on one schema. JSON keys match
// the iOS payloads exactly (for example `imageURL`), so tool arguments work on both platforms.

@Serializable
public data class ChartPayload(
    val kind: Kind,
    val title: String,
    val subtitle: String? = null,
    val xAxisLabel: String? = null,
    val yAxisLabel: String? = null,
    val series: List<Series>,
) {
    @Serializable
    public enum class Kind {
        @SerialName("bar") Bar,
        @SerialName("line") Line,
        @SerialName("area") Area,
        @SerialName("scatter") Scatter,
    }

    @Serializable
    public data class Point(
        /** Category label, or the formatted x value for numeric axes. */
        val label: String,
        val x: Double? = null,
        val y: Double,
    )

    @Serializable
    public data class Series(val name: String, val points: List<Point>) {
        public val id: String
            get() = name
    }
}

@Serializable
public data class GeoCoordinate(val latitude: Double, val longitude: Double) {
    public val isValid: Boolean
        get() = latitude in -90.0..90.0 && longitude in -180.0..180.0
}

@Serializable
public data class MapPayload(
    val title: String,
    val center: GeoCoordinate? = null,
    /** Visible span in degrees of latitude. */
    val spanDegrees: Double? = null,
    val pins: List<Pin>,
) {
    @Serializable
    public data class Pin(
        val id: String = newItemId(),
        val title: String,
        val subtitle: String? = null,
        val coordinate: GeoCoordinate,
    )
}

@Serializable
public data class PlaceListPayload(val title: String, val places: List<Place>) {
    @Serializable
    public data class Place(
        val id: String = newItemId(),
        val name: String,
        val summary: String? = null,
        val category: String? = null,
        val address: String? = null,
        val coordinate: GeoCoordinate? = null,
        val rating: Double? = null,
        @SerialName("imageURL") val imageUrl: String? = null,
        @SerialName("websiteURL") val websiteUrl: String? = null,
        /** Short tags shown under the description, for example `["Fall colors", "Seasonal road"]`. */
        val highlights: List<String>? = null,
    )
}

@Serializable
public data class ImageCarouselPayload(val title: String? = null, val images: List<Image>) {
    @Serializable
    public data class Image(
        val id: String = newItemId(),
        val url: String,
        val caption: String? = null,
        val altText: String? = null,
        @SerialName("sourceURL") val sourceUrl: String? = null,
    )
}

@Serializable
public enum class TemperatureUnit {
    @SerialName("celsius") Celsius,
    @SerialName("fahrenheit") Fahrenheit;

    public val symbol: String
        get() = if (this == Celsius) "°C" else "°F"
}

@Serializable
public data class WeatherPayload(
    val locationName: String,
    val unit: TemperatureUnit,
    val current: Current,
    val hourly: List<Hour> = emptyList(),
    val daily: List<Day> = emptyList(),
    /** Attribution text required by some data sources. */
    val attribution: String? = null,
) {
    @Serializable
    public data class Current(
        val temperature: Double,
        val apparentTemperature: Double? = null,
        val condition: String,
        /** Symbol name for the condition (SF Symbol names, mapped to platform icons by renderers). */
        val symbolName: String,
        val high: Double? = null,
        val low: Double? = null,
        val humidity: Double? = null,
        val windSpeed: Double? = null,
    )

    @Serializable
    public data class Hour(
        val date: Instant,
        val temperature: Double,
        val symbolName: String,
        val precipitationChance: Double? = null,
    )

    @Serializable
    public data class Day(
        val date: Instant,
        val high: Double,
        val low: Double,
        val symbolName: String,
        val precipitationChance: Double? = null,
    )
}

@Serializable
public data class QuizPayload(
    val title: String,
    val defaultMode: Mode = Mode.Quiz,
    val questions: List<Question> = emptyList(),
    val flashcards: List<Flashcard> = emptyList(),
) {
    @Serializable
    public enum class Mode {
        @SerialName("quiz") Quiz,
        @SerialName("flashcards") Flashcards,
    }

    @Serializable
    public data class Question(
        val id: String = newItemId(),
        val prompt: String,
        val choices: List<String>,
        val correctIndex: Int,
        val hint: String? = null,
        val explanation: String? = null,
    ) {
        public fun isCorrect(choiceIndex: Int): Boolean = choiceIndex in choices.indices && choiceIndex == correctIndex
    }

    @Serializable
    public data class Flashcard(val id: String = newItemId(), val front: String, val back: String)

    /** Number of correct answers given a map of question ID to chosen index. */
    public fun score(selections: Map<String, Int>): Int =
        questions.count { question -> selections[question.id]?.let(question::isCorrect) == true }
}

@Serializable
public data class StepCardPayload(val title: String, val steps: List<Step>) {
    @Serializable
    public data class Step(
        val id: String = newItemId(),
        val title: String,
        val detail: String,
        @SerialName("imageURL") val imageUrl: String? = null,
    )
}

@Serializable
public data class LinkPreviewPayload(
    val url: String,
    val title: String,
    val snippet: String? = null,
    val siteName: String? = null,
    @SerialName("imageURL") val imageUrl: String? = null,
) {
    public val domain: String
        get() = hostWithoutWww(url) ?: url
}

@Serializable
public data class MessageDraftPayload(
    val channel: Channel,
    /** Short description of the tone or strategy, shown as "Approach". */
    val approach: String? = null,
    val recipients: List<String> = emptyList(),
    val subject: String? = null,
    val body: String,
) {
    @Serializable
    public enum class Channel {
        @SerialName("email") Email,
        @SerialName("textMessage") TextMessage,
    }
}

@Serializable
public data class TranslationPayload(
    val sourceText: String,
    val sourceLanguage: String,
    val translatedText: String,
    val targetLanguage: String,
    val pronunciation: String? = null,
)

@Serializable
public data class SportsPayload(
    val kind: Kind,
    val league: String,
    val title: String? = null,
    val games: List<Game> = emptyList(),
    val standings: List<Standing> = emptyList(),
) {
    @Serializable
    public enum class Kind {
        @SerialName("scoreboard") Scoreboard,
        @SerialName("schedule") Schedule,
        @SerialName("standings") Standings,
    }

    @Serializable
    public data class Team(
        val name: String,
        val abbreviation: String? = null,
        @SerialName("logoURL") val logoUrl: String? = null,
    )

    @Serializable
    public data class Game(
        val id: String = newItemId(),
        val home: Team,
        val away: Team,
        val homeScore: Int? = null,
        val awayScore: Int? = null,
        val status: Status,
        val detail: String? = null,
        val startDate: Instant? = null,
    ) {
        @Serializable
        public enum class Status {
            @SerialName("scheduled") Scheduled,
            @SerialName("live") Live,
            @SerialName("final") Final,
            @SerialName("postponed") Postponed,
        }
    }

    @Serializable
    public data class Standing(
        val team: Team,
        val rank: Int,
        val wins: Int,
        val losses: Int,
        val ties: Int? = null,
    ) {
        public val id: String
            get() = team.name
    }
}

@Serializable
public data class ProductCardPayload(
    val layout: Layout,
    val title: String? = null,
    val products: List<Product>,
) {
    @Serializable
    public enum class Layout {
        @SerialName("single") Single,
        @SerialName("comparison") Comparison,
        @SerialName("carousel") Carousel,
    }

    @Serializable
    public data class Product(
        val id: String = newItemId(),
        val name: String,
        val brand: String? = null,
        /** Display price including currency, for example "$129". */
        val price: String? = null,
        val rating: Double? = null,
        val reviewCount: Int? = null,
        @SerialName("imageURL") val imageUrl: String? = null,
        val url: String? = null,
        val highlights: List<String> = emptyList(),
    )
}

@Serializable
public data class ReminderActionPayload(
    val action: Action,
    val title: String? = null,
    val notes: String? = null,
    val dueDate: Instant? = null,
    val listName: String? = null,
    /** 0 means no priority, 1 is highest, 9 is lowest, matching EventKit. */
    val priority: Int? = null,
) {
    @Serializable
    public enum class Action {
        @SerialName("create") Create,
        @SerialName("complete") Complete,
        @SerialName("list") List,
    }
}

@Serializable
public data class CalendarActionPayload(
    val action: Action,
    val title: String? = null,
    val startDate: Instant? = null,
    val endDate: Instant? = null,
    val isAllDay: Boolean = false,
    val location: String? = null,
    val notes: String? = null,
    val calendarName: String? = null,
) {
    @Serializable
    public enum class Action {
        @SerialName("create") Create,
        @SerialName("list") List,
        @SerialName("delete") Delete,
    }
}

@Serializable
public data class InteractiveWidgetPayload(
    val title: String,
    /** Self-contained HTML rendered in a sandboxed web view. */
    val html: String,
    val initialHeight: Double = 320.0,
    val allowsFollowUp: Boolean = true,
)

@Serializable
public data class ArtifactPayload(
    val title: String,
    val contentType: ContentType,
    val content: String,
    val language: String? = null,
) {
    @Serializable
    public enum class ContentType {
        @SerialName("html") Html,
        @SerialName("markdown") Markdown,
        @SerialName("code") Code,
        @SerialName("svg") Svg,
    }
}

@Serializable
public data class FilePayload(
    val filename: String,
    val mimeType: String,
    /** Base64-encoded file contents. */
    val base64Data: String? = null,
    val url: String? = null,
) {
    /** Decoded contents, or `null` when absent or not valid Base64. */
    public val data: ByteArray?
        get() = base64Data?.let {
            try {
                Base64.getDecoder().decode(it)
            } catch (_: IllegalArgumentException) {
                null
            }
        }

    public val byteCount: Int?
        get() = data?.size

    public val fileExtension: String
        get() {
            val dot = filename.lastIndexOf('.')
            if (dot <= 0) return ""
            return filename.substring(dot + 1).lowercase()
        }
}
