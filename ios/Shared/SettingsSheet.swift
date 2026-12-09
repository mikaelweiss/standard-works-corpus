import SwiftUI

struct SettingsSheet: View {
    let gateState: AppGateState
    let attestClient: AppAttestClient

    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            Form {
                Section("Daily Allowance") {
                    if let usage = gateState.usage {
                        VStack(alignment: .leading, spacing: 10) {
                            HStack(alignment: .firstTextBaseline) {
                                Text(formatUSD(usage.usedUSD))
                                    .font(.title2.weight(.semibold).monospacedDigit())
                                Text("of \(formatUSD(usage.limitUSD)) used today")
                                    .font(.subheadline)
                                    .foregroundStyle(.secondary)
                            }

                            ProgressView(value: usage.progressFraction)
                                .tint(usage.progressFraction >= 0.9 ? .red : .accentColor)

                            HStack {
                                Text("\(formatUSD(usage.remainingUSD)) remaining")
                                    .font(.footnote.weight(.medium))
                                Spacer()
                                if let resetsAt = usage.resetsAt {
                                    Text("Resets \(resetsAt, format: .dateTime.hour().minute())")
                                        .font(.footnote)
                                        .foregroundStyle(.secondary)
                                }
                            }
                        }
                        .padding(.vertical, 4)

                        LabeledContent("Requests today", value: "\(usage.requestCount)")
                    } else if gateState.isLoadingUsage {
                        HStack(spacing: 10) {
                            ProgressView()
                            Text("Checking daily allowance...")
                                .foregroundStyle(.secondary)
                        }
                    } else if let error = gateState.usageError {
                        Text(error)
                            .foregroundStyle(.secondary)
                    }

                    Button("Refresh") {
                        Task { await gateState.refreshUsage(attestClient: attestClient) }
                    }
                    .disabled(gateState.isLoadingUsage)
                }

                Section("About") {
                    LabeledContent("App", value: "Standard Works Corpus")
                    LabeledContent("Version", value: AppConfig.appVersion)
                    Link("Visit standardworkscorpus.org", destination: AppConfig.siteURL)
                }
            }
            .formStyle(.grouped)
            .navigationTitle("Settings")
            #if os(iOS)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("Done") { dismiss() }
                }
            }
            .task {
                await gateState.refreshUsage(attestClient: attestClient)
            }
        }
        #if os(macOS)
        .frame(minWidth: 420, minHeight: 340)
        #endif
    }

    private func formatUSD(_ value: Double) -> String {
        value.formatted(.currency(code: "USD").precision(.fractionLength(2...4)))
    }
}
