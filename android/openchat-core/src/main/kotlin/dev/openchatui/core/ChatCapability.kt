package dev.openchatui.core

import dev.openchatui.models.ApprovalPolicy
import dev.openchatui.models.ArtifactItem
import dev.openchatui.models.ChatToolDefinition
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

/** Information a capability receives when one of its tools runs. */
public data class CapabilityContext(
    val conversationId: UUID,
    val isIncognito: Boolean = false,
    val locale: Locale = Locale.getDefault(),
    val timeZone: ZoneId = ZoneId.systemDefault(),
    val now: Instant = Instant.now(),
)

/** What a tool produced: text for the model plus optional artifacts for the UI. */
public data class CapabilityResult(
    /** Output sent back to the model, usually JSON text. */
    val output: String,
    val artifacts: List<ArtifactItem> = emptyList(),
    val isError: Boolean = false,
) {
    public companion object
}

/**
 * An opt-in capability: tools the model may call and the logic that runs them.
 *
 * Capabilities are pure Kotlin. Their UI renderers register separately in the UI layer, keyed by
 * the same [id], so this layer never imports Compose or Android views.
 */
public interface ChatCapability {
    public val id: String
    public val displayName: String

    /** Symbol name the UI maps to an icon. */
    public val systemImage: String

    /** Tools injected into requests only while the capability is enabled. */
    public val tools: List<ChatToolDefinition>
    public val defaultApprovalPolicy: ApprovalPolicy

    /** Plain-language description of what a call will do, shown on the approval card. */
    public fun approvalSummary(toolName: String, argumentsJson: String): String? = null

    /** The tool's readable name, such as "Read Scripture Passage". `null` falls back to the tool name. */
    public fun toolTitle(toolName: String): String? = null

    public suspend fun execute(toolName: String, argumentsJson: String, context: CapabilityContext): CapabilityResult
}

/**
 * The set of registered capabilities, which ones are on, and per-tool approval overrides.
 *
 * Mutable, like the Swift value type's `mutating` API; use [copy] to hand out an independent snapshot.
 */
public class CapabilityRegistry(capabilities: List<ChatCapability> = emptyList(), enabled: Boolean = true) {
    private val capabilities = mutableListOf<ChatCapability>()
    private val enabledIds = mutableSetOf<String>()
    private val policyOverrides = mutableMapOf<String, ApprovalPolicy>()

    init {
        for (capability in capabilities) {
            register(capability, enabled)
        }
    }

    /** Adds or replaces a capability with the same `id`. */
    public fun register(capability: ChatCapability, enabled: Boolean = true) {
        capabilities.removeAll { it.id == capability.id }
        capabilities.add(capability)
        if (enabled) enabledIds.add(capability.id) else enabledIds.remove(capability.id)
    }

    public fun setEnabled(id: String, enabled: Boolean) {
        if (capabilities.none { it.id == id }) return
        if (enabled) enabledIds.add(id) else enabledIds.remove(id)
    }

    public fun isEnabled(id: String): Boolean = id in enabledIds

    public val all: List<ChatCapability>
        get() = capabilities.toList()

    public val enabled: List<ChatCapability>
        get() = capabilities.filter { it.id in enabledIds }

    /** Tools sent to the model. Tools of disabled capabilities are never included. */
    public val enabledTools: List<ChatToolDefinition>
        get() {
            val seen = mutableSetOf<String>()
            val tools = mutableListOf<ChatToolDefinition>()
            for (capability in enabled) {
                for (tool in capability.tools) {
                    if (seen.add(tool.name)) tools.add(tool)
                }
            }
            return tools
        }

    /** The enabled capability that owns [toolName], if any. */
    public fun capabilityForTool(toolName: String): ChatCapability? =
        enabled.firstOrNull { capability -> capability.tools.any { it.name == toolName } }

    public fun setPolicy(policy: ApprovalPolicy?, forTool: String) {
        if (policy == null) policyOverrides.remove(forTool) else policyOverrides[forTool] = policy
    }

    /** Per-tool override first, then the owning capability's default. Unknown tools ask. */
    public fun policyForTool(toolName: String): ApprovalPolicy =
        policyOverrides[toolName] ?: capabilityForTool(toolName)?.defaultApprovalPolicy ?: ApprovalPolicy.Ask

    /** An independent registry with the same capabilities, enabled set, and overrides. */
    public fun copy(): CapabilityRegistry {
        val copy = CapabilityRegistry()
        copy.capabilities.addAll(capabilities)
        copy.enabledIds.addAll(enabledIds)
        copy.policyOverrides.putAll(policyOverrides)
        return copy
    }
}
