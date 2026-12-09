package dev.openchatui.ui

import dev.openchatui.models.ChatTheme
import dev.openchatui.models.OpenChatBrandConfig
import dev.openchatui.models.RgbaColor
import dev.openchatui.transports.ChatAuth
import dev.openchatui.transports.ChatEndpoint
import dev.openchatui.ui.foundation.OpenChatBrandMarkSource
import dev.openchatui.ui.foundation.OpenChatConfiguration
import dev.openchatui.ui.foundation.OpenChatGreeting
import dev.openchatui.ui.foundation.mark
import dev.openchatui.ui.foundation.prefersDarkAppearance
import dev.openchatui.ui.foundation.resolvedComposerPlaceholder
import dev.openchatui.ui.foundation.resolvedGreeting
import dev.openchatui.ui.foundation.resolvedIncognitoNotice
import dev.openchatui.ui.foundation.theme
import dev.openchatui.ui.foundation.withMark
import java.time.ZoneOffset
import java.time.ZonedDateTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource

class BrandAndThemeTest {
    @ParameterizedTest
    @MethodSource("markSources")
    fun markSourcesRoundTripThroughTheStoredName(source: OpenChatBrandMarkSource) {
        assertEquals(source, OpenChatBrandConfig().withMark(source).mark)
    }

    @Test
    fun defaultMarkIsLeafAndBlankNamesShowNoMark() {
        assertEquals(OpenChatBrandMarkSource.Icon("leaf"), OpenChatBrandConfig().mark)
        assertEquals(OpenChatBrandMarkSource.None, OpenChatBrandMarkSource.parse("  "))
        assertEquals(OpenChatBrandMarkSource.None, OpenChatBrandMarkSource.parse("none"))
        assertEquals(OpenChatBrandMarkSource.Icon("leaf"), OpenChatBrandMarkSource.parse("leaf"))
        assertEquals(OpenChatBrandMarkSource.Drawable("logo"), OpenChatBrandMarkSource.parse("drawable:logo"))
        assertEquals(OpenChatBrandMarkSource.Icon("sparkle"), OpenChatBrandMarkSource.parse(" icon:sparkle "))
    }

    @Test
    fun defaultCopyResolvesToTimeOfDayGreetingAndAssistantName() {
        val brand = OpenChatBrandConfig(assistantName = "Juniper")
        fun at(hour: Int) = ZonedDateTime.of(2026, 12, 8, hour, 0, 0, 0, ZoneOffset.UTC)
        assertEquals("Good morning.", brand.resolvedGreeting(at(9)))
        assertEquals("Good afternoon.", brand.resolvedGreeting(at(14)))
        assertEquals("Good evening.", brand.resolvedGreeting(at(20)))
        assertEquals("Ask Juniper", brand.resolvedComposerPlaceholder)
        assertEquals("Incognito sessions stay out of your history, memory, and search.", brand.resolvedIncognitoNotice)
    }

    @Test
    fun customCopyIsShownVerbatim() {
        val brand = OpenChatBrandConfig(greeting = "Ready when you are.", composerPlaceholder = "Message the team", incognitoNotice = "Not saved.")
        assertEquals("Ready when you are.", brand.resolvedGreeting())
        assertEquals("Message the team", brand.resolvedComposerPlaceholder)
        assertEquals("Not saved.", brand.resolvedIncognitoNotice)
    }

    @ParameterizedTest
    @ValueSource(ints = [0, 4, 5, 11, 12, 16, 17, 23])
    fun greetingBoundaries(hour: Int) {
        val expected = when (hour) {
            in 5..11 -> "Good morning."
            in 12..16 -> "Good afternoon."
            else -> "Good evening."
        }
        assertEquals(expected, OpenChatGreeting.timeOfDay(hour))
    }

    @Test
    fun darkThemeAsksForDarkAppearanceAndLightDoesNot() {
        assertTrue(ChatTheme.DefaultDark.prefersDarkAppearance)
        assertFalse(ChatTheme.DefaultLight.prefersDarkAppearance)
    }

    @Test
    fun brandResolvesLightAndDarkFromSystemMode() {
        val brand = OpenChatBrandConfig(darkTheme = customDark, lightTheme = customLight)
        assertEquals(customDark, brand.theme(isSystemInDarkTheme = true))
        assertEquals(customLight, brand.theme(isSystemInDarkTheme = false))
    }

    @Test
    fun configurationFollowsSystemWhenThemeIsNullAndPinsWhenSet() {
        val endpoint = ChatEndpoint.openAI(ChatAuth.ApiKey("test"), "test-model")
        val brand = OpenChatBrandConfig(darkTheme = customDark, lightTheme = customLight)

        val adaptive = OpenChatConfiguration(endpoint = endpoint, brand = brand)
        assertNull(adaptive.theme)
        assertEquals(customDark, adaptive.resolvedTheme(isSystemInDarkTheme = true))
        assertEquals(customLight, adaptive.resolvedTheme(isSystemInDarkTheme = false))
        // A pinned outer theme wins over adaptive mode; an inherited adaptive theme still follows the system.
        assertEquals(pinned, adaptive.resolvedTheme(false, inherited = pinned, isInheritedAdaptive = false))
        assertEquals(customLight, adaptive.resolvedTheme(false, inherited = customDark, isInheritedAdaptive = true))

        val explicit = OpenChatConfiguration(endpoint = endpoint, brand = brand, theme = pinned)
        assertEquals(pinned, explicit.resolvedTheme(isSystemInDarkTheme = true))
        assertEquals(pinned, explicit.resolvedTheme(isSystemInDarkTheme = false))
        assertEquals(pinned, explicit.resolvedTheme(false, inherited = customLight, isInheritedAdaptive = false))
    }

    @Test
    fun availableModelsFallBackToTheEndpointModel() {
        val configuration = OpenChatConfiguration(endpoint = ChatEndpoint.openAI(ChatAuth.ApiKey("k"), "gpt-test"))
        assertEquals(listOf("gpt-test"), configuration.availableModels.map { it.id })
        assertTrue(configuration.availableModels.single().supportsReasoning)
        assertEquals("gpt-test", configuration.defaultModelId)
    }

    companion object {
        private fun accent(theme: ChatTheme, hex: String) = theme.copy(colors = theme.colors.copy(accent = RgbaColor.hex(hex)))

        val customDark = accent(ChatTheme.DefaultDark, "#3B82F6")
        val customLight = accent(ChatTheme.DefaultLight, "#2563EB")
        val pinned = accent(ChatTheme.DefaultDark, "#10B981")

        @JvmStatic
        fun markSources(): List<OpenChatBrandMarkSource> = listOf(
            OpenChatBrandMarkSource.None,
            OpenChatBrandMarkSource.Icon("sparkle"),
            OpenChatBrandMarkSource.Icon("leaf"),
            OpenChatBrandMarkSource.Drawable("logo"),
        )
    }
}
