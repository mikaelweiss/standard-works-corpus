import OpenChatCore
import SwiftUI

@main
struct StandardWorksCorpusApp: App {
    @State private var controller = CorpusWorkspaceController()

    var body: some Scene {
        WindowGroup {
            RootView(controller: controller)
                #if os(macOS)
                .frame(minWidth: 680, minHeight: 520)
                #endif
        }
        #if os(macOS)
        .defaultSize(width: 960, height: 720)
        .commands {
            CommandGroup(replacing: .newItem) {
                Button("New Chat") {
                    controller.workspace.send(.newSession())
                }
                .keyboardShortcut("n", modifiers: .command)
            }
            CommandGroup(replacing: .appSettings) {
                Button("Settings...") {
                    controller.isSettingsPresented = true
                }
                .keyboardShortcut(",", modifiers: .command)
            }
        }
        #endif
    }
}
