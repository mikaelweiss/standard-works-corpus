package org.weisssolutions.swc

import dev.openchatui.models.ChatTheme
import dev.openchatui.models.OpenChatBrandConfig
import dev.openchatui.models.RgbaColor

object AppConfig {
    const val MODEL_ID = "accounts/fireworks/models/glm-5p3-flash"
    const val MCP_SERVER_ID = "swc"
    const val MCP_DISPLAY_NAME = "Standard Works Corpus"
    const val API_BASE_URL = "https://api.standardworkscorpus.org"
    const val CHAT_BASE_URL = "$API_BASE_URL/v1"
    const val MCP_URL = "$API_BASE_URL/mcp"
    const val SITE_URL = "https://standardworkscorpus.org"

    val corpusToolNames = listOf(
        "search_verses",
        "read_passage",
        "get_verse_details",
        "search_original_words",
        "search_notes",
        "search_entities",
        "get_entity",
        "get_guide",
        "query",
    )

    val brand: OpenChatBrandConfig
        get() {
            val dark = ChatTheme.DefaultDark.copy(
                colors = ChatTheme.DefaultDark.colors.copy(
                    accent = RgbaColor.hex("#E84A2D"),
                    canvas = RgbaColor.hex("#141312"),
                    surface = RgbaColor.hex("#1C1A18"),
                    elevatedSurface = RgbaColor.hex("#262320"),
                    userBubble = RgbaColor.hex("#2E2723"),
                ),
            )
            val light = ChatTheme.DefaultLight.copy(
                colors = ChatTheme.DefaultLight.colors.copy(
                    accent = RgbaColor.hex("#C8361B"),
                    canvas = RgbaColor.hex("#FAF9F6"),
                    surface = RgbaColor.hex("#F2EFE9"),
                    elevatedSurface = RgbaColor.hex("#FFFFFF"),
                    userBubble = RgbaColor.hex("#EDE8DF"),
                ),
            )
            return OpenChatBrandConfig(
                appName = "Standard Works Corpus",
                assistantName = "Scripture Study",
                brandMarkImageName = "asset:brand_mark",
                greeting = "What would you like to study?",
                composerPlaceholder = "Ask about the scriptures",
                darkTheme = dark,
                lightTheme = light,
            )
        }
}
