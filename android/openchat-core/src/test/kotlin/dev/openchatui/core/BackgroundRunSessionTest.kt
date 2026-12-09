package dev.openchatui.core

import dev.openchatui.core.MockResumableTransport.ApprovalCall
import dev.openchatui.core.MockResumableTransport.ResumeCall
import dev.openchatui.models.ApprovalDecision
import dev.openchatui.models.ApprovalPolicy
import dev.openchatui.models.ChatConversation
import dev.openchatui.models.ChatError
import dev.openchatui.models.ChatStreamEvent
import dev.openchatui.models.FinishReason
import dev.openchatui.models.ItemStatus
import dev.openchatui.models.MessageItem
import dev.openchatui.models.MessagePart
import dev.openchatui.models.MessageRole
import dev.openchatui.models.ToolApprovalState
import dev.openchatui.models.ToolCallItem
import dev.openchatui.models.ToolOrigin
import dev.openchatui.models.ToolResultItem
import dev.openchatui.models.toolCall
import dev.openchatui.models.toolResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BackgroundRunSessionTest {
    private val background = ChatSessionConfiguration(model = "m", backgroundRuns = true)

    private fun TestScope.session(
        transport: MockResumableTransport,
        conversation: ChatConversation = ChatConversation(),
        store: ConversationStore? = null,
        configuration: ChatSessionConfiguration = background,
        capabilities: List<ChatCapability> = emptyList(),
    ): ChatSession = ChatSession(
        scope = backgroundScope,
        conversation = conversation,
        transport = transport,
        configuration = configuration,
        capabilities = CapabilityRegistry(capabilities),
        store = store,
    )

    /** A conversation left mid-run: one finished turn, then a partial reply to the second prompt. */
    private fun interruptedConversation(runId: String = "resp_1", sequence: Int? = 3): ChatConversation = ChatConversation(
        title = "Trip",
        items = listOf(
            MessageItem(id = "u0", role = MessageRole.User, text = "Earlier question"),
            MessageItem(id = "a0", role = MessageRole.Assistant, text = "Earlier answer"),
            MessageItem(id = "u1", role = MessageRole.User, text = "Plan Lisbon"),
            MessageItem(id = "msg_1", role = MessageRole.Assistant, parts = listOf(MessagePart.Text("Day one:")), status = ItemStatus.InProgress),
        ),
        activeRunId = runId,
        lastEventSequence = sequence,
    )

    private val ChatSession.current: ChatConversation get() = conversation.value

    private fun texts(session: ChatSession): List<String> = session.current.messages.map { it.text }

    @Test
    fun `a background run saves its run ID as soon as it starts, and detaching keeps the run`() = runTest {
        val store = InMemoryConversationStore()
        val transport = MockResumableTransport(
            sendSteps = listOf(
                stall(
                    ChatStreamEvent.ResponseStarted("resp_1", "m"),
                    ChatStreamEvent.Sequence(0),
                    ChatStreamEvent.TextDelta("msg_1", "Day one:"),
                    ChatStreamEvent.Sequence(2),
                    ChatStreamEvent.Sequence(1),
                ),
            ),
        )
        val session = session(transport, store = store)
        session.send(ChatSessionCommand.SendMessage("Plan Lisbon"))
        runCurrent()

        // Saved before the response finishes, so a force-quit right after sending can still re-attach.
        val id = session.current.id
        assertEquals("resp_1", store.loadConversation(id)?.activeRunId)
        assertEquals(true, transport.sends.requests.first().background)
        // Sequence numbers only move forward.
        assertEquals(2, session.current.lastEventSequence)

        session.draft.value = "Unsent follow-up"
        session.perform(ChatSessionCommand.Detach)

        assertFalse(session.isGenerating.value)
        assertNull(session.lastError.value)
        assertTrue(transport.cancelledRunIds.isEmpty())
        assertEquals("resp_1", session.current.activeRunId)
        assertEquals(2, session.current.lastEventSequence)
        assertEquals(ItemStatus.InProgress, session.current.messages.last().status)
        assertEquals("Day one:", session.current.messages.last().text)
        assertEquals("Unsent follow-up", session.draft.value)
        val stored = store.loadConversation(id)
        assertEquals("resp_1", stored?.activeRunId)
        assertEquals(2, stored?.lastEventSequence)
    }

    @Test
    fun `resuming continues after the last sequence without repeating text or dropping earlier turns`() = runTest {
        val store = InMemoryConversationStore()
        val transport = MockResumableTransport(
            resumeSteps = listOf(
                events(
                    ChatStreamEvent.TextDelta("msg_1", " Belém."),
                    ChatStreamEvent.Sequence(4),
                    ChatStreamEvent.Completed("resp_1", FinishReason.Stop),
                    ChatStreamEvent.Sequence(5),
                ),
            ),
        )
        val session = session(transport, conversation = interruptedConversation(), store = store)

        session.perform(ChatSessionCommand.ResumeIfNeeded)

        assertEquals(listOf(ResumeCall("resp_1", 3)), transport.resumeCalls)
        assertEquals(listOf("Earlier question", "Earlier answer", "Plan Lisbon", "Day one: Belém."), texts(session))
        assertEquals(ItemStatus.Completed, session.current.messages.last().status)
        assertEquals(FinishReason.Stop, session.current.messages.last().finishReason)
        assertNull(session.current.activeRunId)
        assertNull(session.current.lastEventSequence)
        assertNull(session.lastError.value)
        assertNull(store.loadConversation(session.current.id)?.activeRunId)

        // Nothing left to resume.
        session.perform(ChatSessionCommand.ResumeIfNeeded)
        assertEquals(1, transport.resumeCalls.size)
    }

    @Test
    fun `stop cancels the run on the server and clears it`() = runTest {
        val store = InMemoryConversationStore()
        val transport = MockResumableTransport(
            sendSteps = listOf(
                stall(ChatStreamEvent.ResponseStarted("resp_2", "m"), ChatStreamEvent.TextDelta("msg_1", "Partial"), ChatStreamEvent.Sequence(1)),
            ),
        )
        val session = session(transport, store = store)
        session.send(ChatSessionCommand.SendMessage("Long answer please"))
        runCurrent()
        assertEquals(1, session.current.lastEventSequence)

        session.perform(ChatSessionCommand.StopGeneration)

        assertEquals(listOf("resp_2"), transport.cancelledRunIds)
        assertNull(session.current.activeRunId)
        assertNull(session.current.lastEventSequence)
        assertEquals(ItemStatus.Incomplete, session.current.messages.last().status)
        assertNull(session.lastError.value)
        assertNull(store.loadConversation(session.current.id)?.activeRunId)
    }

    @Test
    fun `stop also cancels a detached run that isn't streaming here`() = runTest {
        val transport = MockResumableTransport()
        val session = session(transport, conversation = interruptedConversation(runId = "resp_9"))

        session.perform(ChatSessionCommand.StopGeneration)

        assertEquals(listOf("resp_9"), transport.cancelledRunIds)
        assertNull(session.current.activeRunId)
        assertEquals(ItemStatus.Incomplete, session.current.messages.last().status)
        assertEquals(listOf("Earlier question", "Earlier answer"), texts(session).take(2))
    }

    @Test
    fun `a dropped connection keeps the run so it can be resumed`() = runTest {
        val transport = MockResumableTransport(
            sendSteps = listOf(
                failure(
                    ChatError(ChatError.Kind.Network),
                    ChatStreamEvent.ResponseStarted("resp_3", "m"),
                    ChatStreamEvent.TextDelta("msg_1", "Hello"),
                    ChatStreamEvent.Sequence(1),
                ),
            ),
            resumeSteps = listOf(
                events(
                    ChatStreamEvent.TextDelta("msg_1", " world"),
                    ChatStreamEvent.Sequence(2),
                    ChatStreamEvent.Completed("resp_3", FinishReason.Stop),
                ),
            ),
        )
        val session = session(transport)
        session.perform(ChatSessionCommand.SendMessage("Hi"))

        assertEquals(ChatError.Kind.Network, session.lastError.value?.kind)
        assertEquals("resp_3", session.current.activeRunId)
        assertEquals(1, session.current.lastEventSequence)
        assertEquals(ItemStatus.InProgress, session.current.messages.last().status)

        session.perform(ChatSessionCommand.ResumeIfNeeded)
        assertEquals(listOf(ResumeCall("resp_3", 1)), transport.resumeCalls)
        assertEquals(listOf("Hi", "Hello world"), texts(session))
        assertNull(session.current.activeRunId)
        assertNull(session.lastError.value)
    }

    @Test
    fun `an expired run is cleared quietly, keeping what already arrived`() = runTest {
        val transport = MockResumableTransport(resumeSteps = listOf(failure(ChatError(ChatError.Kind.NotFound, httpStatus = 404))))
        val session = session(transport, conversation = interruptedConversation())

        session.perform(ChatSessionCommand.ResumeIfNeeded)

        assertNull(session.lastError.value)
        assertNull(session.current.activeRunId)
        assertNull(session.current.lastEventSequence)
        assertEquals(listOf("Earlier question", "Earlier answer", "Plan Lisbon", "Day one:"), texts(session))
        assertEquals(ItemStatus.Incomplete, session.current.messages.last().status)
    }

    @Test
    fun `an expired run is replaced by a newer stored copy when one exists`() = runTest {
        val interrupted = interruptedConversation()
        val finished = interrupted.copy(
            activeRunId = null,
            lastEventSequence = null,
            items = interrupted.items.take(3) +
                MessageItem(id = "msg_1", role = MessageRole.Assistant, text = "Day one: Alfama. Day two: Sintra."),
        )
        val store = InMemoryConversationStore(conversations = listOf(finished))
        val transport = MockResumableTransport(resumeSteps = listOf(failure(ChatError(ChatError.Kind.NotFound, httpStatus = 404))))
        val session = session(transport, conversation = interrupted, store = store)

        session.perform(ChatSessionCommand.ResumeIfNeeded)

        assertNull(session.lastError.value)
        assertEquals(finished, session.current)
    }

    @Test
    fun `without background runs, or in Incognito, no run is tracked`() = runTest {
        val off = MockResumableTransport(sendSteps = listOf(reply("Hi", responseId = "resp_a")))
        val offSession = session(off, configuration = ChatSessionConfiguration(model = "m"))
        offSession.perform(ChatSessionCommand.SendMessage("Hello"))
        assertEquals(false, off.sends.requests.first().background)
        assertNull(offSession.current.activeRunId)

        val incognito = MockResumableTransport(sendSteps = listOf(stall(ChatStreamEvent.ResponseStarted("resp_b", "m"))))
        val incognitoSession = session(incognito, conversation = ChatConversation(isIncognito = true))
        incognitoSession.send(ChatSessionCommand.SendMessage("Private"))
        runCurrent()
        assertTrue(incognitoSession.isGenerating.value)
        assertEquals(false, incognito.sends.requests.first().background)
        incognitoSession.perform(ChatSessionCommand.Detach)
        // Nothing to re-attach to, so detach leaves the stream alone.
        assertTrue(incognitoSession.isGenerating.value)
        assertNull(incognitoSession.current.activeRunId)
        incognitoSession.perform(ChatSessionCommand.StopGeneration)
        assertTrue(incognito.cancelledRunIds.isEmpty())
    }

    @Test
    fun `sending a new message cancels a detached run and settles what it left`() = runTest {
        val transport = MockResumableTransport(sendSteps = listOf(reply("New answer", responseId = "resp_new")))
        val session = session(transport, conversation = interruptedConversation(runId = "resp_old"))

        session.perform(ChatSessionCommand.SendMessage("Never mind"))

        assertEquals(listOf("resp_old"), transport.cancelledRunIds)
        assertEquals(ItemStatus.Incomplete, session.current.messages.first { it.id == "msg_1" }.status)
        assertEquals("New answer", session.current.messages.last().text)
        assertNull(session.current.activeRunId)
    }

    @Test
    fun `remote approvals stay pending, are forwarded to the server, and resume the run`() = runTest {
        val request = ToolCallItem(
            id = "apr_1",
            callId = "apr_1",
            name = "delete_contact",
            argumentsJson = """{"id":7}""",
            origin = ToolOrigin.Mcp("crm"),
            approval = ToolApprovalState.Pending,
        )
        val result = ToolResultItem(id = "out_1", callId = "apr_1", name = "delete_contact", output = "Deleted")
        val transport = MockResumableTransport(
            sendSteps = listOf(
                events(
                    ChatStreamEvent.ResponseStarted("resp_4", "m"),
                    ChatStreamEvent.ToolCallCompleted(request),
                    ChatStreamEvent.Sequence(4),
                    ChatStreamEvent.Completed("resp_4", FinishReason.Stop),
                    ChatStreamEvent.Sequence(5),
                ),
            ),
            resumeSteps = listOf(
                events(
                    ChatStreamEvent.ToolResult(result),
                    ChatStreamEvent.ToolResult(result),
                    ChatStreamEvent.TextDelta("msg_9", "Done."),
                    ChatStreamEvent.Sequence(6),
                    ChatStreamEvent.Completed("resp_4", FinishReason.Stop),
                ),
            ),
        )
        val session = session(transport)
        session.perform(ChatSessionCommand.SendMessage("Delete contact 7"))

        // The server asked for approval; the run stays open until it's answered.
        assertEquals(listOf("apr_1"), session.pendingApprovals.map { it.callId })
        assertEquals("resp_4", session.current.activeRunId)

        session.perform(ChatSessionCommand.ResolveApproval("apr_1", ApprovalDecision.AllowOnce))

        assertEquals(listOf(ApprovalCall("resp_4", "apr_1", ApprovalDecision.AllowOnce)), transport.approvalCalls)
        assertEquals(listOf(ResumeCall("resp_4", 5)), transport.resumeCalls)
        assertEquals(ToolApprovalState.AllowedOnce, session.current.items.firstNotNullOf { it.toolCall }.approval)
        assertEquals(listOf("Deleted"), session.current.items.mapNotNull { it.toolResult }.map { it.output })
        assertEquals("Done.", session.current.messages.last().text)
        assertNull(session.current.activeRunId)
        // Only the server ran the tool.
        assertEquals(1, transport.sends.requests.size)
    }

    @Test
    fun `a failed approval forward puts the call back to pending and shows an error`() = runTest {
        val request = ToolCallItem(
            id = "apr_1",
            callId = "apr_1",
            name = "delete_contact",
            argumentsJson = "{}",
            origin = ToolOrigin.Mcp("crm"),
            approval = ToolApprovalState.Pending,
        )
        val transport = MockResumableTransport(
            sendSteps = listOf(
                events(
                    ChatStreamEvent.ResponseStarted("resp_5", "m"),
                    ChatStreamEvent.ToolCallCompleted(request),
                    ChatStreamEvent.Completed("resp_5", FinishReason.Stop),
                ),
            ),
            approvalError = ChatError(ChatError.Kind.Network),
        )
        val session = session(transport)
        session.perform(ChatSessionCommand.SendMessage("Delete it"))
        session.perform(ChatSessionCommand.ResolveApproval("apr_1", ApprovalDecision.Decline))

        assertEquals(listOf("apr_1"), session.pendingApprovals.map { it.callId })
        assertEquals(ChatError.Kind.Network, session.lastError.value?.kind)
        assertTrue(transport.resumeCalls.isEmpty())
    }

    @Test
    fun `a client call the server already answered never runs on the device`() = runTest {
        val log = ExecutionLog()
        val capability = TestCapability("weather", listOf("get_weather"), ApprovalPolicy.Ask, log)
        val transport = MockResumableTransport(
            sendSteps = listOf(
                events(
                    ChatStreamEvent.ResponseStarted("resp_6", "m"),
                    ChatStreamEvent.ToolCallCompleted(ToolCallItem(id = "fc_1", callId = "call_1", name = "get_weather", argumentsJson = "{}")),
                    ChatStreamEvent.ToolResult(ToolResultItem(callId = "call_1", name = "get_weather", output = """{"temp":18}""")),
                    ChatStreamEvent.Completed("resp_6", FinishReason.ToolCalls),
                ),
            ),
        )
        val session = session(transport, capabilities = listOf(capability))

        session.perform(ChatSessionCommand.SendMessage("Weather?"))

        assertTrue(log.tools.isEmpty())
        assertTrue(session.pendingApprovals.isEmpty())
        assertEquals(1, transport.sends.requests.size)
        assertEquals(1, session.current.items.mapNotNull { it.toolResult }.size)
    }

    @Test
    fun `syncing from a newer copy keeps the unsent draft and is ignored for other chats`() = runTest {
        val original = ChatConversation(title = "Old", items = listOf(MessageItem(role = MessageRole.User, text = "a")))
        val session = session(MockResumableTransport(), conversation = original.copy(modelId = "m"))
        session.draft.value = "Half-written question"
        val observed = mutableListOf<ChatConversation>()
        session.onConversationChange = { observed.add(it) }

        val updated = original.copy(
            title = "New",
            modelId = "m",
            items = original.items + MessageItem(role = MessageRole.Assistant, text = "b"),
        )
        session.sync(from = updated)

        assertEquals(updated, session.current)
        assertEquals("Half-written question", session.draft.value)
        assertEquals(listOf(updated), observed)

        session.sync(from = ChatConversation(title = "Someone else"))
        assertEquals(updated, session.current)
    }
}
