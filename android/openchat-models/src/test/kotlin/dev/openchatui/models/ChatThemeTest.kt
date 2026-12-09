package dev.openchatui.models

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChatThemeTest {
    @Test
    fun defaultDarkMatchesReferencePalette() {
        val colors = ChatTheme.DefaultDark.colors
        assertEquals("#1A1918", colors.canvas.hexString)
        assertEquals("#242321", colors.surface.hexString)
        assertEquals("#212936", colors.userBubble.hexString)
        assertEquals("#F3F2EE", colors.primaryText.hexString)
        assertEquals("#9E9C96", colors.secondaryText.hexString)
        assertEquals("#787671", colors.mutedText.hexString)
        assertEquals("#D97757", colors.accent.hexString)
    }

    @Test
    fun parsesHexForms() {
        assertEquals(RgbaColor(1.0, 1.0, 1.0), RgbaColor.fromHex("#fff"))
        assertEquals("#D97757", RgbaColor.fromHex("D97757")?.hexString)
        assertEquals(0x80 / 255.0, RgbaColor.fromHex("#00000080")?.alpha)
        assertNull(RgbaColor.fromHex("#12345"))
        assertNull(RgbaColor.fromHex("#GGGGGG"))
        assertNull(RgbaColor.fromHex(""))
        assertNull(RgbaColor.fromHex("#１２３"))
    }

    @Test
    fun invalidConstantIsVisibleMagenta() {
        assertEquals("#FF00FF", RgbaColor.hex("nope").hexString)
    }

    @Test
    fun componentsAreClamped() {
        val color = RgbaColor(2.0, -1.0, Double.NaN, 5.0)
        assertEquals(RgbaColor(1.0, 0.0, 0.0, 1.0), color)
    }

    @Test
    fun mixingIsLinearAndClampsAmount() {
        val black = RgbaColor(0.0, 0.0, 0.0)
        val white = RgbaColor(1.0, 1.0, 1.0)
        assertEquals(RgbaColor(0.5, 0.5, 0.5), black.mixed(white, 0.5))
        assertEquals(black, black.mixed(white, -3.0))
        assertEquals(white, black.mixed(white, 7.0))
    }

    @Test
    fun relativeLuminanceFollowsWcag() {
        assertEquals(0.0, RgbaColor(0.0, 0.0, 0.0).relativeLuminance, 1e-12)
        assertEquals(1.0, RgbaColor(1.0, 1.0, 1.0).relativeLuminance, 1e-12)
        assertTrue(ChatTheme.DefaultDark.colors.canvas.relativeLuminance < 0.4)
        assertTrue(ChatTheme.DefaultLight.colors.canvas.relativeLuminance > 0.4)
    }

    @Test
    fun themeRoundTripsThroughJson() {
        val brand = OpenChatBrandConfig(appName = "Demo", darkTheme = ChatTheme.DefaultDark)
        val encoded = OpenChatJson.encodeToString(OpenChatBrandConfig.serializer(), brand)
        assertEquals(brand, OpenChatJson.decodeFromString(OpenChatBrandConfig.serializer(), encoded))
        assertEquals("leaf", OpenChatBrandConfig.Default.brandMarkImageName)
    }
}
