package dev.openchatui.ui

import dev.openchatui.core.CapabilityContext
import dev.openchatui.core.CapabilityRegistry
import dev.openchatui.core.CapabilityResult
import dev.openchatui.core.ChatCapability
import dev.openchatui.models.ApprovalPolicy
import dev.openchatui.models.ChatToolDefinition
import dev.openchatui.models.ConnectorDescriptor
import dev.openchatui.models.ConnectorToolPolicy
import dev.openchatui.ui.foundation.ChatPreferences
import dev.openchatui.ui.foundation.ConnectorAccess
import dev.openchatui.ui.foundation.PermissionMode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ChatPreferencesTest {
    private class PolicyCapability(
        override val id: String,
        private val toolNames: List<String>,
        override val defaultApprovalPolicy: ApprovalPolicy,
    ) : ChatCapability {
        override val displayName: String = "Test"
        override val systemImage: String = "hammer"
        override val tools: List<ChatToolDefinition>
            get() = toolNames.map { ChatToolDefinition(it, it, isReadOnly = it.startsWith("list_") || it.startsWith("read_")) }

        override suspend fun execute(toolName: String, argumentsJson: String, context: CapabilityContext): CapabilityResult =
            CapabilityResult("{}")
    }

    private val capabilities = listOf(
        PolicyCapability("connectors.reminders", listOf("create_reminder", "list_reminders"), ApprovalPolicy.Ask),
        PolicyCapability("cards.weather", listOf("get_weather"), ApprovalPolicy.AlwaysAllow),
        PolicyCapability("connectors.health", listOf("read_steps"), ApprovalPolicy.Ask),
    )

    private fun registry(
        connectors: List<ConnectorDescriptor> = emptyList(),
        policies: Map<String, ConnectorAccess> = emptyMap(),
        mode: PermissionMode = PermissionMode.Auto,
    ): CapabilityRegistry {
        val registry = CapabilityRegistry(capabilities)
        ChatPreferences.applyPolicies(registry, capabilities, connectors, policies, mode)
        return registry
    }

    private fun device(id: String) = ConnectorDescriptor(id, id, "", "checklist", ConnectorDescriptor.Kind.PlatformFramework)

    @Test
    fun autoKeepsEachCapabilitysDefault() {
        val result = registry()
        assertEquals(ApprovalPolicy.AlwaysAllow, result.policyForTool("get_weather"))
        assertEquals(ApprovalPolicy.Ask, result.policyForTool("create_reminder"))
    }

    @Test
    fun deviceConnectorAccessAppliesToEveryToolOfTheMatchingCapability() {
        val result = registry(listOf(device("connectors.reminders")), mapOf("connectors.reminders" to ConnectorAccess.all(ApprovalPolicy.AlwaysAllow)))
        assertEquals(ApprovalPolicy.AlwaysAllow, result.policyForTool("create_reminder"))
        assertEquals(ApprovalPolicy.AlwaysAllow, result.policyForTool("list_reminders"))
        assertEquals(ApprovalPolicy.Ask, result.policyForTool("read_steps"))
    }

    @Test
    fun readAndWriteAccessApplyToTheirOwnTools() {
        val result = registry(
            listOf(device("connectors.reminders")),
            mapOf("connectors.reminders" to ConnectorAccess(read = ApprovalPolicy.AlwaysAllow, write = ApprovalPolicy.Never)),
        )
        assertEquals(ApprovalPolicy.AlwaysAllow, result.policyForTool("list_reminders"))
        assertEquals(ApprovalPolicy.Never, result.policyForTool("create_reminder"))
    }

    @Test
    fun unsetAccessKeepsTheCapabilityDefault() {
        val result = registry(listOf(device("connectors.reminders")), mapOf("connectors.reminders" to ConnectorAccess(read = ApprovalPolicy.Never)))
        assertEquals(ApprovalPolicy.Never, result.policyForTool("list_reminders"))
        assertEquals(ApprovalPolicy.Ask, result.policyForTool("create_reminder"))
    }

    @Test
    fun connectorPolicyWithoutAMatchingCapabilityChangesNothing() {
        val result = registry(listOf(device("connectors.calendar")), mapOf("connectors.calendar" to ConnectorAccess.all(ApprovalPolicy.Never)))
        assertEquals(ApprovalPolicy.AlwaysAllow, result.policyForTool("get_weather"))
        assertEquals(ApprovalPolicy.Ask, result.policyForTool("create_reminder"))
    }

    @Test
    fun remoteServerToolPoliciesApplyPerTool() {
        val server = ConnectorDescriptor(
            id = "mcp.wiki",
            displayName = "Wiki",
            summary = "",
            systemImage = "server.rack",
            kind = ConnectorDescriptor.Kind.RemoteMcp,
            toolPolicies = listOf(ConnectorToolPolicy("wiki_search", "Search", ApprovalPolicy.Never)),
        )
        assertEquals(ApprovalPolicy.Never, registry(listOf(server)).policyForTool("wiki_search"))
    }

    @Test
    fun askTightensAlwaysAllowAndNeverLoosensNever() {
        val result = registry(listOf(device("connectors.health")), mapOf("connectors.health" to ConnectorAccess.all(ApprovalPolicy.Never)), PermissionMode.Ask)
        assertEquals(ApprovalPolicy.Ask, result.policyForTool("get_weather"))
        assertEquals(ApprovalPolicy.Ask, result.policyForTool("create_reminder"))
        assertEquals(ApprovalPolicy.Never, result.policyForTool("read_steps"))
    }

    @Test
    fun setToolPolicyUpdatesOnlyKnownTools() {
        val server = ConnectorDescriptor(
            id = "mcp.wiki",
            displayName = "Wiki",
            summary = "",
            systemImage = "server.rack",
            kind = ConnectorDescriptor.Kind.RemoteMcp,
            toolPolicies = listOf(ConnectorToolPolicy("wiki_search", "Search", ApprovalPolicy.Ask)),
        )
        val preferences = ChatPreferences(listOf(server))
        preferences.setToolPolicy(ApprovalPolicy.AlwaysAllow, "mcp.wiki", "wiki_search")
        preferences.setToolPolicy(ApprovalPolicy.Never, "mcp.wiki", "unknown_tool")
        preferences.setToolPolicy(ApprovalPolicy.Never, "mcp.missing", "wiki_search")
        assertEquals(listOf(ConnectorToolPolicy("wiki_search", "Search", ApprovalPolicy.AlwaysAllow)), preferences.connectors.single().toolPolicies)

        val registry = CapabilityRegistry(capabilities)
        preferences.applyPolicies(registry, capabilities)
        assertEquals(ApprovalPolicy.AlwaysAllow, registry.policyForTool("wiki_search"))
    }
}
