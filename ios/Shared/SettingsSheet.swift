import OpenChatModels
import OpenChatUI
import SwiftUI

/// Settings built from the same sheet pieces as the chat's own sheets, so it matches the rest of the app.
struct SettingsSheet: View {
    let gateState: AppGateState
    let attestClient: AppAttestClient

    @Environment(\.chatTheme) private var theme
    @Environment(\.openURL) private var openURL

    var body: some View {
        OpenChatSheet(title: "Settings") {
            OpenChatSheetSection("Daily allowance", footer: resetText) {
                allowance
                Button {
                    Task { await gateState.refreshUsage(attestClient: attestClient) }
                } label: {
                    OpenChatSheetRow(systemImage: "arrow.clockwise", title: "Refresh")
                }
                .buttonStyle(.plain)
                .disabled(gateState.isLoadingUsage)
            }

            OpenChatSheetSection("About") {
                OpenChatSheetRow(title: "App") { value("Standard Works Corpus") }
                OpenChatSheetRow(title: "Version") { value(AppConfig.appVersion) }
                link("standardworkscorpus.org", AppConfig.siteURL)
                link("Terms of Service", AppConfig.siteURL.appending(path: "terms"))
                link("Privacy Policy", AppConfig.siteURL.appending(path: "privacy"))
            }
        }
        .task {
            await gateState.refreshUsage(attestClient: attestClient)
        }
        #if os(macOS)
        .frame(minWidth: 420, minHeight: 340)
        #endif
    }

    @ViewBuilder
    private var allowance: some View {
        if let usage = gateState.usage {
            VStack(alignment: .leading, spacing: 12) {
                HStack(alignment: .firstTextBaseline, spacing: 6) {
                    Text(formatUSD(usage.usedUSD))
                        .font(theme.bodyFont(size: 24, weight: .semibold))
                        .monospacedDigit()
                        .foregroundStyle(theme.primaryTextColor)
                    Text("of \(formatUSD(usage.limitUSD)) used today")
                        .font(theme.bodyFont(size: 15))
                        .foregroundStyle(theme.secondaryTextColor)
                }
                ProgressView(value: usage.progressFraction)
                    .tint(usage.progressFraction >= 0.9 ? theme.destructiveColor : theme.accentColor)
                HStack {
                    Text("\(formatUSD(usage.remainingUSD)) remaining")
                    Spacer()
                    Text(usage.requestCount == 1 ? "1 request" : "\(usage.requestCount) requests")
                }
                .font(theme.captionFont)
                .foregroundStyle(theme.secondaryTextColor)
            }
            .padding(.vertical, 8)
        } else if gateState.isLoadingUsage {
            HStack(spacing: 10) {
                ProgressView()
                Text("Checking daily allowance...")
                    .font(theme.bodyFont)
                    .foregroundStyle(theme.secondaryTextColor)
            }
            .padding(.vertical, 8)
            .frame(maxWidth: .infinity, alignment: .leading)
        } else if let error = gateState.usageError {
            OpenChatSheetRow(title: error)
        }
    }

    private var resetText: String? {
        guard let resetsAt = gateState.usage?.resetsAt else { return nil }
        return "Resets at \(resetsAt.formatted(.dateTime.hour().minute()))."
    }

    private func link(_ title: String, _ url: URL) -> some View {
        Button {
            openURL(url)
        } label: {
            OpenChatSheetRow(title: title) {
                Image(systemName: "arrow.up.right")
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(theme.mutedTextColor)
            }
        }
        .buttonStyle(.plain)
    }

    private func value(_ text: String) -> some View {
        Text(text)
            .font(theme.bodyFont)
            .foregroundStyle(theme.mutedTextColor)
    }

    private func formatUSD(_ value: Double) -> String {
        value.formatted(.currency(code: "USD").precision(.fractionLength(2...4)))
    }
}
