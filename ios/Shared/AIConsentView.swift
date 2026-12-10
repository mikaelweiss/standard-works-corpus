import OpenChatUI
import SwiftUI

/// Asks for permission to send messages to third-party AI services, which App Review Guideline 5.1.2(i) requires before any are sent.
struct AIConsentView: View {
    static let storageKey = "hasAgreedToAIProcessing"

    let onAgree: () -> Void

    @Environment(\.chatTheme) private var theme

    var body: some View {
        ScrollView {
            VStack(spacing: 20) {
                Image("BrandMark")
                    .resizable()
                    .scaledToFit()
                    .frame(width: 72, height: 72)
                    .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                    .accessibilityHidden(true)

                Text("Replies are written by AI")
                    .font(.title.weight(.semibold))
                    .foregroundStyle(theme.primaryTextColor)

                Text("Your messages are sent to OpenRouter and Anthropic's Claude on Amazon Bedrock to write replies. AI can make mistakes, so check its work.")
                    .foregroundStyle(theme.secondaryTextColor)

                Link("Privacy Policy", destination: AppConfig.siteURL.appending(path: "privacy"))
                    .foregroundStyle(theme.accentColor)
            }
            .multilineTextAlignment(.center)
            .frame(maxWidth: 360)
            .padding(32)
            .frame(maxWidth: .infinity)
        }
        .scrollBounceBehavior(.basedOnSize)
        .defaultScrollAnchor(.center, for: .alignment)
        .safeAreaInset(edge: .bottom) {
            Button(action: onAgree) {
                Text("Agree")
                    .font(.headline)
                    .frame(maxWidth: 360)
            }
            .buttonStyle(.borderedProminent)
            .controlSize(.large)
            .tint(theme.accentColor)
            .padding(24)
        }
        .background(theme.canvasColor.ignoresSafeArea())
    }
}
