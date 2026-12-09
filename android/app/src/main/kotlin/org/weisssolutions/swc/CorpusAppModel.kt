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
import dev.openchatui.transports.ChatAuth
import dev.openchatui.transports.ChatCompletionsTransport
import dev.openchatui.transports.ChatEndpoint
import dev.openchatui.transports.WireFormat
import dev.openchatui.ui.foundation.CapabilityViewRegistry
import dev.openchatui.ui.foundation.ComposerOptions
import dev.openchatui.ui.foundation.MessageActionOptions
import dev.openchatui.ui.foundation.OpenChatConfiguration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class CorpusAppModel(
    private val appContext: Context,
    private val apiBaseUrl: String = AppConfig.API_BASE_URL,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val auth = AndroidDeviceAuth(appContext, baseUrl = apiBaseUrl)
    val gateState = AppGateState(baseUrl = apiBaseUrl)

    var isSettingsOpen by mutableStateOf(false)

    private var store: ConversationStore = InMemoryConversationStore()
    private var mcpConnected = false
    private var isConnectingMcp = false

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

    private suspend fun connectMcp() {
        if (mcpConnected || isConnectingMcp) return
        isConnectingMcp = true
        try {
            val policies = AppConfig.corpusToolNames.associate { name ->
                McpConnectorCapability.namespacedName(AppConfig.MCP_SERVER_ID, name) to ApprovalPolicy.AlwaysAllow
            }
            val client = McpClient(
                serverUrl = "$apiBaseUrl/mcp",
                auth = ChatAuth.None,
                clientName = "StandardWorksCorpus",
                clientVersion = BuildConfig.VERSION_NAME,
            )
            runCatching {
                val capability = McpConnectorCapability.connect(
                    serverId = AppConfig.MCP_SERVER_ID,
                    displayName = AppConfig.MCP_DISPLAY_NAME,
                    client = client,
                    policies = policies,
                )
                mcpConnected = true
                if (workspace.activeSession.value?.conversation?.value?.isEmpty != false) {
                    rebuildWorkspace(capability)
                }
            }
        } finally {
            isConnectingMcp = false
        }
    }

    private suspend fun rebuildWorkspace(mcpCapability: McpConnectorCapability?) {
        val nextConfig = buildConfiguration(store, mcpCapability)
        val nextWorkspace = nextConfig.makeWorkspace(scope)
        nextWorkspace.load()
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
        if (mcpCapability != null) {
            capabilities += mcpCapability
        }

        val endpoint = ChatEndpoint.proxy(
            baseUrl = "$apiBaseUrl/v1",
            wireFormat = WireFormat.ChatCompletions,
            auth = ChatAuth.BearerToken { auth.validBearerToken() },
            model = AppConfig.MODEL_ID,
        )
        val transport = ChatCompletionsTransport(endpoint = endpoint, httpClient = proxyHttpClient)

        return OpenChatConfiguration(
            endpoint = endpoint,
            transport = transport,
            brand = AppConfig.brand,
            capabilities = capabilities,
            registry = registry,
            store = store,
            models = listOf(ModelDescriptor(id = AppConfig.MODEL_ID, displayName = "GLM 5.3 Flash", supportsReasoning = true)),
            connectors = listOfNotNull(mcpCapability?.connectorDescriptor),
            composerOptions = ComposerOptions.Minimal,
            messageActions = MessageActionOptions(copy = true, readAloud = false, regenerate = true, feedback = false),
            onOpenSettings = { isSettingsOpen = true },
        )
    }
}
