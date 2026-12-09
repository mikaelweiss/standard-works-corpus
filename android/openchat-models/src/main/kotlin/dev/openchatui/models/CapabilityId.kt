package dev.openchatui.models

/** Stable identifiers that link artifacts and tools to the renderers registered in the UI layer. */
public object CapabilityId {
    public const val CHART: String = "charts.chart"
    public const val MAP: String = "maps.map"
    public const val PLACE_LIST: String = "maps.places"
    public const val IMAGE_CAROUSEL: String = "cards.images"
    public const val WEATHER: String = "cards.weather"
    public const val RECIPE: String = "cards.recipe"
    public const val QUIZ: String = "cards.quiz"
    public const val STEP_CARDS: String = "cards.steps"
    public const val LINK_PREVIEW: String = "cards.link"
    public const val MESSAGE_DRAFT: String = "cards.message-draft"
    public const val TRANSLATION: String = "cards.translation"
    public const val SPORTS: String = "cards.sports"
    public const val PRODUCT_CARD: String = "cards.product"
    public const val REMINDERS: String = "connectors.reminders"
    public const val CALENDAR: String = "connectors.calendar"
    public const val LOCATION: String = "connectors.location"
    public const val HEALTH: String = "connectors.health"
    public const val INTERACTIVE_WIDGET: String = "artifacts.widget"
    public const val ARTIFACT: String = "artifacts.artifact"
    public const val FILE: String = "artifacts.file"
}
