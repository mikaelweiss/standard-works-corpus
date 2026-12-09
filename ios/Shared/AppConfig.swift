import Foundation
import OpenChatModels

enum AppConfig {
    static let modelID = "accounts/fireworks/models/glm-5p3-flash"
    static let mcpServerID = "swc"
    static let mcpDisplayName = "Standard Works Corpus"

    static let corpusToolNames: [String] = [
        "search_verses",
        "read_passage",
        "get_verse_details",
        "search_original_words",
        "search_notes",
        "search_entities",
        "get_entity",
        "get_guide",
        "query"
    ]

    static var apiBaseURL: URL {
        #if DEBUG
        if let override = ProcessInfo.processInfo.environment["SWC_API_BASE_URL"],
           let url = URL(string: override) {
            return url
        }
        #endif
        return URL(string: "https://api.standardworkscorpus.org")!
    }

    static var chatBaseURL: URL {
        apiBaseURL.appending(path: "v1")
    }

    static var mcpURL: URL {
        apiBaseURL.appending(path: "mcp")
    }

    static var siteURL: URL {
        URL(string: "https://standardworkscorpus.org")!
    }

    static var appVersion: String {
        Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "1.0.0"
    }

    static var platformName: String {
        #if os(macOS)
        return "macos"
        #else
        return "ios"
        #endif
    }

    static var brand: OpenChatBrandConfig {
        var dark = ChatTheme.defaultDark
        dark.colors.accent = RGBAColor(hex: "#E84A2D") ?? dark.colors.accent
        dark.colors.canvas = RGBAColor(hex: "#141312") ?? dark.colors.canvas
        dark.colors.surface = RGBAColor(hex: "#1C1A18") ?? dark.colors.surface
        dark.colors.elevatedSurface = RGBAColor(hex: "#262320") ?? dark.colors.elevatedSurface
        dark.colors.userBubble = RGBAColor(hex: "#2E2723") ?? dark.colors.userBubble

        var light = ChatTheme.defaultLight
        light.colors.accent = RGBAColor(hex: "#C8361B") ?? light.colors.accent
        light.colors.canvas = RGBAColor(hex: "#FAF9F6") ?? light.colors.canvas
        light.colors.surface = RGBAColor(hex: "#F2EFE9") ?? light.colors.surface
        light.colors.elevatedSurface = RGBAColor(hex: "#FFFFFF") ?? light.colors.elevatedSurface
        light.colors.userBubble = RGBAColor(hex: "#EDE8DF") ?? light.colors.userBubble

        return OpenChatBrandConfig(
            appName: "Standard Works Corpus",
            assistantName: "Scripture Study",
            brandMarkImageName: "asset:BrandMark",
            greeting: "What would you like to study?",
            composerPlaceholder: "Ask about the scriptures",
            darkTheme: dark,
            lightTheme: light
        )
    }
}
