package org.weisssolutions.swc

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.openchatui.artifacts.registerArtifacts
import dev.openchatui.charts.registerCharts
import dev.openchatui.core.ChatCapability
import dev.openchatui.core.ChatWorkspace
import dev.openchatui.core.ChatWorkspaceCommand
import dev.openchatui.core.ConversationStore
import dev.openchatui.core.InMemoryConversationStore
import dev.openchatui.core.SqliteConversationStore
import dev.openchatui.maps.registerMaps
import dev.openchatui.mcp.McpClient
import dev.openchatui.mcp.McpConnectorCapability
import dev.openchatui.mcp.registerMcpApps
import dev.openchatui.models.ApprovalPolicy
import dev.openchatui.models.ModelDescriptor
import dev.openchatui.models.ReasoningEffort
import dev.openchatui.transports.ChatAuth
import dev.openchatui.transports.ChatEndpoint
import dev.openchatui.transports.OpenResponsesTransport
import dev.openchatui.ui.foundation.CapabilityViewRegistry
import dev.openchatui.ui.foundation.ComposerOptions
import dev.openchatui.ui.foundation.MessageActionOptions
import dev.openchatui.ui.foundation.OpenChatConfiguration
import dev.openchatui.ui.foundation.RuntimePermissionRequester
import dev.openchatui.voice.AudioConfiguration
import dev.openchatui.voice.VoiceController
import dev.openchatui.voice.registerVoice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class CorpusAppModel(
    private val appContext: Context,
    private val apiBaseUrl: String = AppConfig.API_BASE_URL,
    private val permissions: RuntimePermissionRequester? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val auth = AndroidDeviceAuth(appContext, baseUrl = apiBaseUrl)
    val gateState = AppGateState(baseUrl = apiBaseUrl)
    private val sharing = CorpusSharing(auth, apiBaseUrl)
    private val voice = VoiceController.create(appContext, AudioConfiguration.onDevice(appContext, permissions), permissions)

    var isSettingsOpen by mutableStateOf(false)

    private var store: ConversationStore = InMemoryConversationStore()
    private var mcpConnected = false
    private val mcpConnecting = Mutex()

    private val proxyHttpClient = ProxyHttpClient(
        onUpgradeRequired = { message, url ->
            scope.launch { gateState.handleUpgradeRequired(message, url) }
        },
        onChatCompleted = {
            scope.launch { gateState.refreshUsage(auth) }
        },
        onUnauthorized = {
            auth.invalidateCachedToken()
        },
    )

    var configuration by mutableStateOf(buildConfiguration(InMemoryConversationStore(), null))
        private set
    var workspace by mutableStateOf(configuration.makeWorkspace(scope))
        private set

    fun start(debugPrompt: String? = null, openSettings: Boolean = false) {
        scope.launch {
            store = runCatching {
                SqliteConversationStore.open(appContext, "standard_works_corpus.db")
            }.getOrDefault(InMemoryConversationStore())
            rebuildWorkspace(null)
            launch { gateState.refreshConfig() }
            launch { gateState.refreshUsage(auth) }
            connectMcp()
            if (BuildConfig.DEBUG && !debugPrompt.isNullOrBlank()) {
                workspace.activeSession.value?.perform(
                    dev.openchatui.core.ChatSessionCommand.SendMessage(debugPrompt, emptyList()),
                )
            }
            if (BuildConfig.DEBUG && openSettings) {
                isSettingsOpen = true
            }
        }
    }

    fun onResume() {
        scope.launch {
            gateState.refreshConfig()
            connectMcp()
        }
    }

    fun close() {
        scope.cancel()
    }

    /** Waits for a connection already in progress, so a caller never sends before the tools arrive. */
    private suspend fun connectMcp() {
        mcpConnecting.withLock {
            if (mcpConnected) return
            val policies = AppConfig.corpusToolNames.associate { name ->
                McpConnectorCapability.namespacedName(AppConfig.MCP_SERVER_ID, name) to ApprovalPolicy.AlwaysAllow
            }
            val client = McpClient(
                serverUrl = "$apiBaseUrl/mcp",
                auth = ChatAuth.None,
                clientName = "StandardWorksCorpus",
                clientVersion = BuildConfig.VERSION_NAME,
            )
            val capability = runCatching {
                McpConnectorCapability.connect(
                    serverId = AppConfig.MCP_SERVER_ID,
                    displayName = AppConfig.MCP_DISPLAY_NAME,
                    client = client,
                    policies = policies,
                )
            }.getOrNull() ?: return
            mcpConnected = true
            // Sessions keep the tools they started with, so rebuild and reopen the chat that was open.
            val open = workspace.activeSession.value
            if (open?.isGenerating?.value != true) {
                rebuildWorkspace(capability, reopen = open?.conversation?.value?.takeUnless { it.isEmpty }?.id)
            }
        }
    }

    private suspend fun rebuildWorkspace(mcpCapability: McpConnectorCapability?, reopen: java.util.UUID? = null) {
        val nextConfig = buildConfiguration(store, mcpCapability)
        val nextWorkspace = nextConfig.makeWorkspace(scope)
        nextWorkspace.load()
        if (reopen != null) nextWorkspace.perform(ChatWorkspaceCommand.SelectSession(reopen))
        if (nextWorkspace.activeSession.value == null) {
            nextWorkspace.perform(ChatWorkspaceCommand.NewSession())
        }
        configuration = nextConfig
        workspace = nextWorkspace
    }

    private fun buildConfiguration(
        store: ConversationStore,
        mcpCapability: McpConnectorCapability?,
    ): OpenChatConfiguration {
        val registry = CapabilityViewRegistry()
        val capabilities = mutableListOf<ChatCapability>()
        capabilities += registry.registerCharts()
        capabilities += registry.registerMaps()
        capabilities += registry.registerArtifacts()
        registry.registerMcpApps()
        registry.registerVoice(voice)
        if (mcpCapability != null) {
            capabilities += mcpCapability
        }

        val endpoint = ChatEndpoint.proxy(
            baseUrl = "$apiBaseUrl/v1",
            auth = ChatAuth.BearerToken { auth.validBearerToken() },
            model = AppConfig.MODEL_ID,
        )
        val transport = OpenResponsesTransport(endpoint = endpoint, httpClient = proxyHttpClient)

        return OpenChatConfiguration(
            endpoint = endpoint,
            transport = transport,
            brand = AppConfig.brand,
            capabilities = capabilities,
            registry = registry,
            store = store,
            models = listOf(
                ModelDescriptor(
                    id = AppConfig.MODEL_ID,
                    displayName = "Haiku 5.5",
                    supportsReasoning = true,
                    reasoningEfforts = listOf(ReasoningEffort.Low, ReasoningEffort.Medium, ReasoningEffort.High, ReasoningEffort.XHigh, ReasoningEffort.Max),
                ),
            ),
            connectors = listOfNotNull(mcpCapability?.connectorDescriptor),
            composerOptions = ComposerOptions(plusMenu = false, modelPicker = true, dictation = true, liveVoice = true),
            messageActions = MessageActionOptions.Full,
            onOpenSettings = { isSettingsOpen = true },
            sharing = sharing,
        )
    }
}
