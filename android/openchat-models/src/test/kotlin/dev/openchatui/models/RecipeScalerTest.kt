package dev.openchatui.models

import kotlin.math.abs
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RecipeScalerTest {
    private fun pancakes() = RecipePayload(
        title = "Pancakes",
        servings = 4,
        ingredients = listOf(
            RecipeIngredient(id = "flour", name = "flour", quantity = 2.0, unit = RecipeUnit.Cup),
            RecipeIngredient(id = "eggs", name = "eggs", quantity = 2.0),
            RecipeIngredient(id = "salt", name = "salt", note = "to taste"),
            RecipeIngredient(id = "butter", name = "butter", quantity = 60.0, unit = RecipeUnit.Gram),
        ),
        steps = listOf(RecipeStep(id = "mix", text = "Mix and cook.", timerSeconds = 120)),
    )

    @Test
    fun scalesEveryQuantityByServingsRatio() {
        val scaled = RecipeScaler.scale(pancakes(), 6)
        assertEquals(6, scaled.servings)
        assertEquals(3.0, scaled.ingredients[0].quantity)
        assertEquals(3.0, scaled.ingredients[1].quantity)
        assertNull(scaled.ingredients[2].quantity)
        assertEquals(90.0, scaled.ingredients[3].quantity)
        assertEquals(pancakes().steps, scaled.steps)
    }

    @Test
    fun scalingDownAndBackRestoresOriginal() {
        val original = pancakes()
        val roundTrip = RecipeScaler.scale(RecipeScaler.scale(original, 1), 4)
        for ((lhs, rhs) in roundTrip.ingredients.zip(original.ingredients)) {
            assertTrue(abs((lhs.quantity ?: 0.0) - (rhs.quantity ?: 0.0)) < 1e-9)
        }
    }

    @Test
    fun clampsServingsToSupportedRange() {
        assertEquals(RecipeScaler.MINIMUM_SERVINGS, RecipeScaler.scale(pancakes(), 0).servings)
        assertEquals(0.5, RecipeScaler.scale(pancakes(), -3).ingredients[0].quantity)
        assertEquals(RecipeScaler.MAXIMUM_SERVINGS, RecipeScaler.scale(pancakes(), 10_000).servings)
    }

    @Test
    fun zeroServingRecipeDoesNotDivideByZero() {
        val scaled = RecipeScaler.scale(pancakes().copy(servings = 0), 2)
        assertEquals(4.0, scaled.ingredients[0].quantity)
        assertTrue(scaled.ingredients.all { it.quantity?.isFinite() ?: true })
    }

    @Test
    fun convertsUsVolumeToMetric() {
        val converted = RecipeScaler.convert(RecipeIngredient(name = "milk", quantity = 2.0, unit = RecipeUnit.Cup), MeasurementSystem.Metric)
        assertEquals(RecipeUnit.Milliliter, converted.unit)
        assertTrue(abs((converted.quantity ?: 0.0) - 473.176) < 0.01)
        assertEquals("473 mL milk", RecipeScaler.displayText(converted))
    }

    @Test
    fun largeMetricAmountsUseLitersAndKilograms() {
        val stock = RecipeScaler.convert(RecipeIngredient(name = "stock", quantity = 2.0, unit = RecipeUnit.Quart), MeasurementSystem.Metric)
        assertEquals(RecipeUnit.Liter, stock.unit)
        assertEquals("1.89", RecipeScaler.formatQuantity(stock.quantity ?: 0.0, stock.unit))

        val flour = RecipeScaler.convert(RecipeIngredient(name = "flour", quantity = 3.0, unit = RecipeUnit.Pound), MeasurementSystem.Metric)
        assertEquals(RecipeUnit.Kilogram, flour.unit)
        assertEquals("1.36", RecipeScaler.formatQuantity(flour.quantity ?: 0.0, flour.unit))
    }

    @Test
    fun convertsMetricToReadableUsUnits() {
        val butter = RecipeScaler.convert(RecipeIngredient(name = "butter", quantity = 500.0, unit = RecipeUnit.Gram), MeasurementSystem.Us)
        assertEquals(RecipeUnit.Pound, butter.unit)
        assertEquals("1 1/8 lb butter", RecipeScaler.displayText(butter))

        val yeast = RecipeScaler.convert(RecipeIngredient(name = "yeast", quantity = 7.0, unit = RecipeUnit.Gram), MeasurementSystem.Us)
        assertEquals(RecipeUnit.Ounce, yeast.unit)
        assertEquals("1/4", RecipeScaler.formatQuantity(yeast.quantity ?: 0.0, yeast.unit))

        val vanilla = RecipeScaler.convert(RecipeIngredient(name = "vanilla", quantity = 5.0, unit = RecipeUnit.Milliliter), MeasurementSystem.Us)
        assertEquals(RecipeUnit.Teaspoon, vanilla.unit)
        assertEquals("1", RecipeScaler.formatQuantity(vanilla.quantity ?: 0.0, vanilla.unit))

        val oil = RecipeScaler.convert(RecipeIngredient(name = "oil", quantity = 30.0, unit = RecipeUnit.Milliliter), MeasurementSystem.Us)
        assertEquals(RecipeUnit.Tablespoon, oil.unit)
        assertEquals("2", RecipeScaler.formatQuantity(oil.quantity ?: 0.0, oil.unit))

        val water = RecipeScaler.convert(RecipeIngredient(name = "water", quantity = 250.0, unit = RecipeUnit.Milliliter), MeasurementSystem.Us)
        assertEquals(RecipeUnit.Cup, water.unit)
        assertEquals("1", RecipeScaler.formatQuantity(water.quantity ?: 0.0, water.unit))
    }

    @Test
    fun conversionRoundTripPreservesAmount() {
        for (unit in RecipeUnit.entries) {
            val original = RecipeIngredient(name = "x", quantity = 3.0, unit = unit)
            val other = if (unit.system == MeasurementSystem.Us) MeasurementSystem.Metric else MeasurementSystem.Us
            val back = RecipeScaler.convert(RecipeScaler.convert(original, other), unit.system)
            val originalBase = 3 * unit.baseFactor
            val backBase = (back.quantity ?: 0.0) * (back.unit?.baseFactor ?: 0.0)
            assertTrue(abs(originalBase - backBase) < 1e-6, "Round trip changed the amount for $unit")
            assertEquals(unit.dimension, back.unit?.dimension)
        }
    }

    @Test
    fun leavesCountedAndSameSystemIngredientsUnchanged() {
        val eggs = RecipeIngredient(name = "eggs", quantity = 2.0)
        assertEquals(eggs, RecipeScaler.convert(eggs, MeasurementSystem.Metric))
        val flour = RecipeIngredient(name = "flour", quantity = 2.0, unit = RecipeUnit.Cup)
        assertEquals(flour, RecipeScaler.convert(flour, MeasurementSystem.Us))
        val salt = RecipeIngredient(name = "salt", unit = RecipeUnit.Teaspoon)
        assertEquals(salt, RecipeScaler.convert(salt, MeasurementSystem.Metric))
    }

    @Test
    fun formatsKitchenFractions() {
        assertEquals("1 1/2", RecipeScaler.formatQuantity(1.5, RecipeUnit.Cup))
        assertEquals("3/8", RecipeScaler.formatQuantity(0.33, RecipeUnit.Cup))
        assertEquals("1/4", RecipeScaler.formatQuantity(0.25, null))
        assertEquals("3", RecipeScaler.formatQuantity(2.97, RecipeUnit.Cup))
        assertEquals("1/8", RecipeScaler.formatQuantity(0.01, RecipeUnit.Teaspoon))
        assertEquals("3", RecipeScaler.formatQuantity(3.0, null))
        // Halves round away from zero like Swift, not to even: 2.0625 is 2 + 0.5/8.
        assertEquals("2 1/8", RecipeScaler.formatQuantity(2.0625, null))
    }

    @Test
    fun formatsMetricWithoutFalsePrecision() {
        assertEquals("237", RecipeScaler.formatQuantity(236.588, RecipeUnit.Milliliter))
        assertEquals("5", RecipeScaler.formatQuantity(4.93, RecipeUnit.Milliliter))
        assertEquals("2", RecipeScaler.formatQuantity(2.2, RecipeUnit.Gram))
        assertEquals("0.5", RecipeScaler.formatQuantity(0.1, RecipeUnit.Gram))
        assertEquals("1.5", RecipeScaler.formatQuantity(1.5, RecipeUnit.Liter))
    }

    @Test
    fun rejectsNonFiniteAndNonPositiveQuantities() {
        assertEquals("0", RecipeScaler.formatQuantity(Double.NaN, RecipeUnit.Cup))
        assertEquals("0", RecipeScaler.formatQuantity(Double.POSITIVE_INFINITY, RecipeUnit.Gram))
        assertEquals("0", RecipeScaler.formatQuantity(-1.0, null))
    }

    @Test
    fun displayTextIncludesNote() {
        val ingredient = RecipeIngredient(name = "flour", quantity = 1.5, unit = RecipeUnit.Cup, note = "sifted")
        assertEquals("1 1/2 cup flour (sifted)", RecipeScaler.displayText(ingredient))
        assertEquals("salt (to taste)", RecipeScaler.displayText(RecipeIngredient(name = "salt", note = "to taste")))
    }
}
