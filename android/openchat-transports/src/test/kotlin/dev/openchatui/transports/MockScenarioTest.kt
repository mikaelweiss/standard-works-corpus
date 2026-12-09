package dev.openchatui.transports

import dev.openchatui.models.ChatStreamEvent
import dev.openchatui.models.FinishReason
import dev.openchatui.models.ToolApprovalState
import dev.openchatui.models.ToolCallItem
import dev.openchatui.models.ToolResultItem
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

class MockScenarioTest {
    @Test
    fun rawValuesMatchHarnessLaunchArguments() {
        assertEquals(
            listOf(
                "empty", "incognito", "active-thread", "camera-drawer", "photos-drawer",
                "all-cards", "tool-approval", "artifacts-and-files", "workspace-shell",
            ),
            MockScenario.entries.map { it.rawValue },
        )
        for (scenario in MockScenario.entries) assertEquals(scenario, MockScenario.fromRawValue(scenario.rawValue))
    }

    @ParameterizedTest
    @EnumSource(MockScenario::class)
    fun fixturesAreDeterministicAndConsistent(scenario: MockScenario) {
        val conversations = scenario.seedConversations
        assertEquals(conversations, scenario.seedConversations)
        assertEquals(scenario.seedProjects, scenario.seedProjects)
        assertEquals(conversations.size, conversations.map { it.id }.toSet().size)
        for (conversation in conversations) {
            val ids = conversation.items.map { it.id }
            assertEquals(ids.size, ids.toSet().size, "duplicate item IDs in ${conversation.title}")
            assertEquals(scenario.isIncognito, conversation.isIncognito)
            assertFalse(conversation.updatedAt.isBefore(conversation.createdAt))
            conversation.projectId?.let { projectId -> assertTrue(scenario.seedProjects.any { it.id == projectId }) }
            // Every tool result answers a call in the same conversation.
            val callIds = conversation.items.filterIsInstance<ToolCallItem>().map { it.callId }.toSet()
            for (result in conversation.items.filterIsInstance<ToolResultItem>()) assertTrue(result.callId in callIds)
        }
        scenario.selectedConversationId?.let { selected -> assertTrue(conversations.any { it.id == selected }) }
    }

    @ParameterizedTest
    @EnumSource(MockScenario::class)
    fun scriptedReplyStreamsToCompletion(scenario: MockScenario) = runTest {
        val transport = MockTransport(scenario)
        val events = TransportTestSupport.collect(transport.stream(ChatRequest("mock", emptyList())))
        assertTrue(events.any { it is ChatStreamEvent.Completed })
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun chromeFlags() {
        assertTrue(MockScenario.WorkspaceShell.isSidebarOpen)
        assertEquals(MockScenario.ComposerDrawer.Camera, MockScenario.CameraDrawer.openDrawer)
        assertEquals(MockScenario.ComposerDrawer.Photos, MockScenario.PhotosDrawer.openDrawer)
        assertEquals(2, MockScenario.PhotosDrawer.draftAttachments.size)
        assertEquals(listOf(MockScenario.Incognito), MockScenario.entries.filter { it.isIncognito })
    }

    @Test
    fun toolApprovalHasOnePendingAndOneDeclinedCall() {
        val items = MockScenario.ToolApproval.seedConversations.first().items
        val calls = items.filterIsInstance<ToolCallItem>()
        assertEquals(1, calls.count { it.approval == ToolApprovalState.Pending })
        val declined = calls.first { it.approval == ToolApprovalState.Declined }
        val refusal = items.filterIsInstance<ToolResultItem>().first { it.callId == declined.callId }
        assertTrue(refusal.isError)
        assertTrue(calls.all { !it.approvalSummary.isNullOrEmpty() })
        val pending = calls.first { it.approval == ToolApprovalState.Pending }
        assertFalse(items.any { it is ToolResultItem && it.callId == pending.callId })
    }

    @Test
    fun toolApprovalReplyRequestsTheSameTool() = runTest {
        val transport = MockTransport(MockScenario.ToolApproval)
        val events = TransportTestSupport.collect(transport.stream(ChatRequest("mock", emptyList())))
        assertEquals(listOf("delete_reminder"), TransportTestSupport.completedCalls(events).map { it.name })
        assertEquals(FinishReason.ToolCalls, TransportTestSupport.finishReason(events))
    }
}
