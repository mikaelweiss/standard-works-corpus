import OpenChatUI
import SwiftUI

struct RootView: View {
    @Bindable var controller: CorpusWorkspaceController
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.openURL) private var openURL
    @AppStorage(AIConsentView.storageKey) private var hasAgreedToAIProcessing = false

    var body: some View {
        Group {
            if controller.gateState.updateRequired {
                UpdateRequiredView(
                    message: controller.gateState.updateMessage,
                    updateURL: controller.gateState.updateURL
                ) { url in
                    openURL(url)
                }
            } else if !hasAgreedToAIProcessing {
                AIConsentView { hasAgreedToAIProcessing = true }
                    .openChatEnvironment(controller.configuration)
            } else {
                ChatWorkspaceView(
                    workspace: controller.workspace,
                    configuration: controller.configuration,
                    options: [.sidebar, .projects, .bottomBar]
                )
                .id(ObjectIdentifier(controller.workspace))
                .sheet(isPresented: $controller.isSettingsPresented) {
                    SettingsSheet(
                        gateState: controller.gateState,
                        attestClient: controller.attestClient
                    )
                    .openChatEnvironment(controller.configuration)
                    .presentationDetents([.medium, .large])
                }
            }
        }
        .task {
            await controller.startup()
        }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active {
                Task {
                    await controller.gateState.refreshConfig()
                    await controller.connectMCP()
                }
            }
        }
    }
}

private struct UpdateRequiredView: View {
    let message: String
    let updateURL: URL?
    let onUpdate: (URL) -> Void

    var body: some View {
        VStack(spacing: 20) {
            Image("BrandMark")
                .resizable()
                .scaledToFit()
                .frame(width: 72, height: 72)
                .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))

            Text("Update Required")
                .font(.title.weight(.semibold))

            Text(message)
                .font(.body)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
                .frame(maxWidth: 340)

            if let updateURL {
                Button {
                    onUpdate(updateURL)
                } label: {
                    Text("Update")
                        .font(.headline)
                        .frame(maxWidth: 220)
                }
                .buttonStyle(.borderedProminent)
                .controlSize(.large)
            }
        }
        .padding(32)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}
