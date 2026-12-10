import Foundation
import OpenChatModels
import OpenChatUI

enum AppConfig {
    static let modelID = "anthropic/claude-haiku-5.5"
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

    /// App Review Guideline 5.1.2(i) requires permission before messages go to a third-party AI.
    @MainActor
    static var sendConsent: ChatSendConsent {
        let key = "hasAgreedToAIProcessing"
        return ChatSendConsent(
            title: "Replies Are Written by AI",
            message: "Your messages are sent to OpenRouter and Anthropic's Claude on Amazon Bedrock to write replies. To learn more, go to Settings and choose Privacy Policy.",
            isAccepted: { UserDefaults.standard.bool(forKey: key) },
            accept: { UserDefaults.standard.set(true, forKey: key) }
        )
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

        #if os(macOS)
        let desktopType = ChatTypographyTokens(bodySize: 15, captionSize: 12, headlineSize: 17, greetingSize: 28, codeSize: 13)
        dark.typography = desktopType
        light.typography = desktopType
        #endif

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
