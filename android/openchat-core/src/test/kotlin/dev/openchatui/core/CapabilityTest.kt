package dev.openchatui.core

import dev.openchatui.models.ApprovalPolicy
import dev.openchatui.models.ChatToolDefinition
import dev.openchatui.models.parseJsonValue
import dev.openchatui.models.stringValue
import dev.openchatui.models.get
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import kotlinx.serialization.Serializable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("Capabilities")
class CapabilityTest {
    private class FakeCapability(
        override val id: String,
        toolNames: List<String>,
        override val defaultApprovalPolicy: ApprovalPolicy = ApprovalPolicy.AlwaysAllow,
    ) : ChatCapability {
        override val displayName: String = id
        override val systemImage: String = "hammer"
        override val tools: List<ChatToolDefinition> = toolNames.map { ChatToolDefinition(name = it, description = "Tool $it") }

        override suspend fun execute(toolName: String, argumentsJson: String, context: CapabilityContext): CapabilityResult =
            CapabilityResult(output = "{}")
    }

    @Test
    @DisplayName("Disabled capabilities contribute no tools, and duplicate tool names keep the first owner")
    fun enabledTools() {
        val weather = FakeCapability("weather", listOf("get_weather", "shared"))
        val maps = FakeCapability("maps", listOf("shared", "find_place"))
        val registry = CapabilityRegistry(listOf(weather, maps))
        assertEquals(listOf("get_weather", "shared", "find_place"), registry.enabledTools.map { it.name })

        registry.setEnabled("weather", false)
        assertEquals(listOf("shared", "find_place"), registry.enabledTools.map { it.name })
        assertNull(registry.capabilityForTool("get_weather"))
        assertSame(maps, registry.capabilityForTool("shared"))

        registry.setEnabled("unknown", true)
        assertFalse(registry.isEnabled("unknown"))
    }

    @Test
    @DisplayName("Policy uses the per-tool override, then the capability default, and unknown tools ask")
    fun policies() {
        val registry = CapabilityRegistry(listOf(FakeCapability("cal", listOf("add_event"), ApprovalPolicy.Ask)))
        assertEquals(ApprovalPolicy.Ask, registry.policyForTool("add_event"))
        registry.setPolicy(ApprovalPolicy.AlwaysAllow, "add_event")
        assertEquals(ApprovalPolicy.AlwaysAllow, registry.policyForTool("add_event"))
        registry.setPolicy(null, "add_event")
        assertEquals(ApprovalPolicy.Ask, registry.policyForTool("add_event"))
        assertEquals(ApprovalPolicy.Ask, registry.policyForTool("nobody_owns_this"))
    }

    @Test
    @DisplayName("Re-registering replaces by id, and copies are independent")
    fun registrationAndCopy() {
        val registry = CapabilityRegistry(listOf(FakeCapability("a", listOf("one"))))
        registry.register(FakeCapability("a", listOf("two")), enabled = false)
        assertEquals(1, registry.all.size)
        assertTrue(registry.enabledTools.isEmpty())

        val copy = registry.copy()
        copy.setEnabled("a", true)
        assertTrue(copy.isEnabled("a"))
        assertFalse(registry.isEnabled("a"))
    }

    @Test
    @DisplayName("Tool arguments never throw on malformed JSON and coerce numeric strings")
    fun toolArguments() {
        val broken = ToolArguments("{ not json")
        assertNull(broken.string("x"))
        val args = ToolArguments("""{"name":"  Lisbon  ","blank":"  ","count":"3","ratio":0.5,"flag":true,"when":"2026-12-10"}""")
        assertEquals("Lisbon", args.string("name"))
        assertNull(args.string("blank"))
        assertEquals(3, args.int("count"))
        assertEquals(0.5, args.double("ratio"))
        assertEquals(true, args.bool("flag"))
        assertEquals(Instant.parse("2026-12-10T00:00:00Z"), args.date("when"))
    }

    @Serializable
    private data class Note(val text: String)

    @Test
    @DisplayName("Card, JSON, and failure results produce the output the model reads")
    fun results() {
        val card = CapabilityResult.card(capabilityId = "cards.note", title = "Note", payload = Note("hi"), summary = "One note")
        assertEquals("""{"status":"shown","summary":"One note","title":"Note"}""", card.output)
        assertEquals("cards.note", card.artifacts.single().capabilityId)

        val failure = CapabilityResult.failure("That city wasn't found.")
        assertTrue(failure.isError)
        assertEquals("That city wasn't found.", parseJsonValue(failure.output)?.get("error")?.stringValue)
    }

    @Test
    @DisplayName("Capability text uses plain spaces and trims long titles")
    fun capabilityText() {
        val date = Instant.parse("2026-12-10T09:00:00Z")
        assertEquals("Thursday, Dec 10 at 9:00 AM", CapabilityText.dayAndTime(date, Locale.US, ZoneOffset.UTC))
        assertEquals("Thursday, Dec 10", CapabilityText.day(date, Locale.US, ZoneOffset.UTC))
        assertEquals("\"Short\"", CapabilityText.quoted("  Short "))
        assertEquals("\"abcd…\"", CapabilityText.quoted("abcdefgh", maxLength = 5))
    }
}
