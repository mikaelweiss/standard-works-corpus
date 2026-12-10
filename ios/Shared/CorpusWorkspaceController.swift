import Foundation
import Observation
import OpenChatArtifacts
import OpenChatCharts
import OpenChatCore
import OpenChatMCP
import OpenChatMaps
import OpenChatModels
import OpenChatTransports
import OpenChatUI
import OpenChatVoice

@MainActor
@Observable
final class CorpusWorkspaceController {
    let attestClient: AppAttestClient
    let gateState: AppGateState

    var configuration: OpenChatConfiguration
    var workspace: ChatWorkspace
    var isSettingsPresented = false

    private let store: any ConversationStore
    private let proxyHTTPClient: ProxyHTTPClient
    private var mcpConnected = false
    private var isConnectingMCP = false

    init(
        attestClient: AppAttestClient = AppAttestClient(),
        gateState: AppGateState = AppGateState()
    ) {
        self.attestClient = attestClient
        self.gateState = gateState
        self.store = Self.makeStore()

        let httpClient = ProxyHTTPClient(
            onUpgradeRequired: { message, url in
                await MainActor.run {
                    gateState.handleUpgradeRequired(message: message, url: url)
                }
            },
            onChatCompleted: {
                await gateState.refreshUsage(attestClient: attestClient)
            },
            onUnauthorized: {
                await attestClient.invalidateCachedToken()
            }
        )
        self.proxyHTTPClient = httpClient

        let initialConfig = Self.makeConfiguration(
            attestClient: attestClient,
            httpClient: httpClient,
            store: store,
            mcpCapability: nil,
            onOpenSettings: {}
        )
        self.configuration = initialConfig
        self.workspace = initialConfig.makeWorkspace()

        self.configuration.onOpenSettings = { [weak self] in
            self?.isSettingsPresented = true
        }
    }

    func startup() async {
        async let configTask: Void = gateState.refreshConfig()
        async let mcpTask: Void = connectMCP()
        async let usageTask: Void = gateState.refreshUsage(attestClient: attestClient)
        _ = await (configTask, mcpTask, usageTask)

        #if DEBUG
        let env = ProcessInfo.processInfo.environment
        if let prompt = env["SWC_DEBUG_PROMPT"], !prompt.isEmpty {
            await workspace.activeSession?.perform(.sendMessage(text: prompt, attachments: []))
        }
        if env["SWC_DEBUG_OPEN_SETTINGS"] == "1" {
            isSettingsPresented = true
        }
        #endif
    }

    func connectMCP() async {
        guard !mcpConnected, !isConnectingMCP else { return }
        isConnectingMCP = true
        defer { isConnectingMCP = false }

        let policies = Dictionary(
            uniqueKeysWithValues: AppConfig.corpusToolNames.map { name in
                (MCPConnectorCapability.namespacedName(serverID: AppConfig.mcpServerID, toolName: name), ApprovalPolicy.alwaysAllow)
            }
        )

        let client = MCPClient(
            serverURL: AppConfig.mcpURL,
            auth: ChatAuth.none,
            clientName: "StandardWorksCorpus",
            clientVersion: AppConfig.appVersion
        )

        do {
            let capability = try await MCPConnectorCapability.connect(
                serverID: AppConfig.mcpServerID,
                displayName: AppConfig.mcpDisplayName,
                client: client,
                policies: policies
            )
            mcpConnected = true
            let updatedConfig = Self.makeConfiguration(
                attestClient: attestClient,
                httpClient: proxyHTTPClient,
                store: store,
                mcpCapability: capability,
                onOpenSettings: { [weak self] in
                    self?.isSettingsPresented = true
                }
            )
            configuration = updatedConfig
            // Sessions keep the tools they started with, so rebuild and reopen the chat that was open.
            let open = workspace.activeSession
            guard open?.isGenerating != true else { return }
            let reopen = open.flatMap { $0.conversation.isEmpty ? nil : $0.conversation.id }
            workspace = updatedConfig.makeWorkspace()
            await workspace.load()
            if let reopen {
                await workspace.perform(.selectSession(reopen))
            }
            if workspace.activeSession == nil {
                await workspace.perform(.newSession())
            }
        } catch {
            // Keep chatting available; retry on next foreground activation.
        }
    }

    private static func makeStore() -> any ConversationStore {
        do {
            let support = try FileManager.default.url(
                for: .applicationSupportDirectory,
                in: .userDomainMask,
                appropriateFor: nil,
                create: true
            )
            let dir = support.appending(path: "StandardWorksCorpus", directoryHint: .isDirectory)
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            return try SQLiteConversationStore(url: dir.appending(path: "conversations.sqlite"))
        } catch {
            return InMemoryConversationStore()
        }
    }

    private static func makeConfiguration(
        attestClient: AppAttestClient,
        httpClient: ProxyHTTPClient,
        store: any ConversationStore,
        mcpCapability: MCPConnectorCapability?,
        onOpenSettings: @escaping @MainActor () -> Void
    ) -> OpenChatConfiguration {
        let registry = CapabilityViewRegistry()
        var capabilities: [any ChatCapability] = []
        capabilities += registry.registerCharts()
        capabilities += registry.registerMaps()
        capabilities += registry.registerArtifacts()
        capabilities += registry.registerMCPApps()
        registry.registerVoiceHandlers(VoiceController(configuration: .onDevice))
        if let mcpCapability {
            capabilities.append(mcpCapability)
        }

        let endpoint = ChatEndpoint.proxy(
            baseURL: AppConfig.chatBaseURL,
            auth: .bearerToken { try await attestClient.validBearerToken() },
            model: AppConfig.modelID
        )
        let transport = OpenResponsesTransport(endpoint: endpoint, httpClient: httpClient)

        return OpenChatConfiguration(
            endpoint: endpoint,
            transport: transport,
            brand: AppConfig.brand,
            capabilities: capabilities,
            registry: registry,
            store: store,
            models: [
                ModelDescriptor(
                    id: AppConfig.modelID,
                    displayName: "Haiku 5.5",
                    supportsReasoning: true,
                    reasoningEfforts: [.low, .medium, .high, .xhigh, .max]
                )
            ],
            connectors: mcpCapability.map { [$0.connectorDescriptor] } ?? [],
            composerOptions: [.modelPicker, .dictation, .liveVoice],
            messageActions: .full,
            onOpenSettings: onOpenSettings,
            sharing: CorpusSharing(attestClient: attestClient),
            sendConsent: AppConfig.sendConsent
        )
    }
}

extension VoiceController: @retroactive VoiceInteractionProvider {}
