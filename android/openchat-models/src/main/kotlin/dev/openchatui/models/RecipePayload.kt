package dev.openchatui.models

import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
public enum class MeasurementSystem {
    @SerialName("us") Us,
    @SerialName("metric") Metric;

    public val displayName: String
        get() = if (this == Us) "US" else "Metric"
}

@Serializable
public enum class RecipeUnit {
    @SerialName("teaspoon") Teaspoon,
    @SerialName("tablespoon") Tablespoon,
    @SerialName("fluidOunce") FluidOunce,
    @SerialName("cup") Cup,
    @SerialName("pint") Pint,
    @SerialName("quart") Quart,
    @SerialName("gallon") Gallon,
    @SerialName("milliliter") Milliliter,
    @SerialName("liter") Liter,
    @SerialName("ounce") Ounce,
    @SerialName("pound") Pound,
    @SerialName("gram") Gram,
    @SerialName("kilogram") Kilogram;

    public enum class Dimension {
        Volume,
        Mass,
    }

    public val dimension: Dimension
        get() = when (this) {
            Teaspoon, Tablespoon, FluidOunce, Cup, Pint, Quart, Gallon, Milliliter, Liter -> Dimension.Volume
            Ounce, Pound, Gram, Kilogram -> Dimension.Mass
        }

    public val system: MeasurementSystem
        get() = when (this) {
            Milliliter, Liter, Gram, Kilogram -> MeasurementSystem.Metric
            else -> MeasurementSystem.Us
        }

    /** Size of one unit in milliliters (volume) or grams (mass). */
    public val baseFactor: Double
        get() = when (this) {
            Teaspoon -> 4.928_92
            Tablespoon -> 14.786_8
            FluidOunce -> 29.573_5
            Cup -> 236.588
            Pint -> 473.176
            Quart -> 946.353
            Gallon -> 3_785.41
            Milliliter -> 1.0
            Liter -> 1_000.0
            Ounce -> 28.349_5
            Pound -> 453.592
            Gram -> 1.0
            Kilogram -> 1_000.0
        }

    public val abbreviation: String
        get() = when (this) {
            Teaspoon -> "tsp"
            Tablespoon -> "tbsp"
            FluidOunce -> "fl oz"
            Cup -> "cup"
            Pint -> "pt"
            Quart -> "qt"
            Gallon -> "gal"
            Milliliter -> "mL"
            Liter -> "L"
            Ounce -> "oz"
            Pound -> "lb"
            Gram -> "g"
            Kilogram -> "kg"
        }
}

@Serializable
public data class RecipeIngredient(
    val id: String = newItemId(),
    val name: String,
    /** `null` for "to taste" style ingredients. */
    val quantity: Double? = null,
    /** `null` for counted items such as "2 eggs". */
    val unit: RecipeUnit? = null,
    val note: String? = null,
)

@Serializable
public data class RecipeStep(
    val id: String = newItemId(),
    val text: String,
    val timerSeconds: Int? = null,
)

@Serializable
public data class RecipePayload(
    val title: String,
    val summary: String? = null,
    val servings: Int,
    val prepMinutes: Int? = null,
    val cookMinutes: Int? = null,
    @SerialName("imageURL") val imageUrl: String? = null,
    val ingredients: List<RecipeIngredient>,
    val steps: List<RecipeStep>,
) {
    public val totalMinutes: Int?
        get() = if (prepMinutes == null && cookMinutes == null) null else (prepMinutes ?: 0) + (cookMinutes ?: 0)
}

/** Pure math for the "Start cooking" sheet: servings rescaling and US/Metric conversion. */
public object RecipeScaler {
    public const val MINIMUM_SERVINGS: Int = 1
    public const val MAXIMUM_SERVINGS: Int = 99

    /** Returns a copy with every quantity multiplied by `servings / recipe.servings`. */
    public fun scale(recipe: RecipePayload, toServings: Int): RecipePayload {
        val target = toServings.coerceIn(MINIMUM_SERVINGS, MAXIMUM_SERVINGS)
        val original = maxOf(recipe.servings, 1)
        val factor = target.toDouble() / original.toDouble()
        return recipe.copy(
            servings = target,
            ingredients = recipe.ingredients.map { it.copy(quantity = it.quantity?.let { quantity -> quantity * factor }) },
        )
    }

    public fun convert(recipe: RecipePayload, to: MeasurementSystem): RecipePayload =
        recipe.copy(ingredients = recipe.ingredients.map { convert(it, to) })

    /**
     * Converts an ingredient to the most readable unit in the target system.
     * Ingredients without a unit or quantity, or already in the target system, are unchanged.
     */
    public fun convert(ingredient: RecipeIngredient, to: MeasurementSystem): RecipeIngredient {
        val unit = ingredient.unit ?: return ingredient
        val quantity = ingredient.quantity ?: return ingredient
        if (unit.system == to) return ingredient
        val base = quantity * unit.baseFactor
        val targetUnit = preferredUnit(base, unit.dimension, to)
        return ingredient.copy(unit = targetUnit, quantity = base / targetUnit.baseFactor)
    }

    internal fun preferredUnit(base: Double, dimension: RecipeUnit.Dimension, system: MeasurementSystem): RecipeUnit =
        when (system) {
            MeasurementSystem.Metric -> when (dimension) {
                RecipeUnit.Dimension.Volume -> if (base >= 1_000) RecipeUnit.Liter else RecipeUnit.Milliliter
                RecipeUnit.Dimension.Mass -> if (base >= 1_000) RecipeUnit.Kilogram else RecipeUnit.Gram
            }
            MeasurementSystem.Us -> when (dimension) {
                RecipeUnit.Dimension.Volume -> when {
                    base >= RecipeUnit.Gallon.baseFactor -> RecipeUnit.Gallon
                    base >= RecipeUnit.Cup.baseFactor / 4 - 0.5 -> RecipeUnit.Cup
                    base >= RecipeUnit.Tablespoon.baseFactor - 0.05 -> RecipeUnit.Tablespoon
                    else -> RecipeUnit.Teaspoon
                }
                RecipeUnit.Dimension.Mass ->
                    if (base >= RecipeUnit.Pound.baseFactor - 0.5) RecipeUnit.Pound else RecipeUnit.Ounce
            }
        }

    /** Formats a quantity for display: kitchen fractions for US and counted items, decimals for metric. */
    public fun formatQuantity(value: Double, unit: RecipeUnit?): String {
        if (!value.isFinite() || value <= 0) return "0"
        if (unit != null && unit.system == MeasurementSystem.Metric) return formatMetric(value, unit)
        return formatFraction(value)
    }

    /** Full ingredient line, for example "1 1/2 cup flour (sifted)". */
    public fun displayText(ingredient: RecipeIngredient): String {
        val pieces = mutableListOf<String>()
        ingredient.quantity?.let { pieces.add(formatQuantity(it, ingredient.unit)) }
        ingredient.unit?.let { pieces.add(it.abbreviation) }
        pieces.add(ingredient.name)
        var line = pieces.joinToString(" ")
        val note = ingredient.note
        if (!note.isNullOrEmpty()) line += " ($note)"
        return line
    }

    internal fun formatFraction(value: Double): String {
        var whole = floor(value).toInt()
        var eighths = roundHalfAwayFromZero((value - whole) * 8).toInt()
        if (eighths == 8) {
            whole += 1
            eighths = 0
        }
        if (whole == 0 && eighths == 0) eighths = 1
        val fraction = when (eighths) {
            1 -> "1/8"
            2 -> "1/4"
            3 -> "3/8"
            4 -> "1/2"
            5 -> "5/8"
            6 -> "3/4"
            7 -> "7/8"
            else -> ""
        }
        if (whole == 0) return fraction
        return if (fraction.isEmpty()) "$whole" else "$whole $fraction"
    }

    internal fun formatMetric(value: Double, unit: RecipeUnit): String = when (unit) {
        RecipeUnit.Liter, RecipeUnit.Kilogram -> trimmed(roundHalfAwayFromZero(value * 100) / 100)
        else ->
            if (value >= 10) {
                roundHalfAwayFromZero(value).toLong().toString()
            } else {
                trimmed(maxOf(0.5, roundHalfAwayFromZero(value * 2) / 2))
            }
    }

    private fun trimmed(value: Double): String {
        if (roundHalfAwayFromZero(value) == value) return value.toLong().toString()
        return String.format(Locale.ROOT, "%.2f", value).trimEnd('0').trimEnd('.')
    }

    /** Swift's default `rounded()`: halves round away from zero (Kotlin's `round` rounds halves to even). */
    private fun roundHalfAwayFromZero(value: Double): Double =
        if (value >= 0) floor(value + 0.5) else -floor(abs(value) + 0.5)
}
