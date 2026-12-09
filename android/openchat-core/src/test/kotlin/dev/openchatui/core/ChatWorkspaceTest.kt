package dev.openchatui.core

import dev.openchatui.core.MockResumableTransport.ResumeCall
import dev.openchatui.models.ChatConversation
import dev.openchatui.models.ChatStreamEvent
import dev.openchatui.models.FinishReason
import dev.openchatui.models.ItemStatus
import dev.openchatui.models.MessageItem
import dev.openchatui.models.MessagePart
import dev.openchatui.models.MessageRole
import dev.openchatui.transports.MockTransport
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private fun userMessage(text: String) = MessageItem(role = MessageRole.User, text = text)

@OptIn(ExperimentalCoroutinesApi::class)
class ChatWorkspaceTest {
    private fun TestScope.makeWorkspace(store: InMemoryConversationStore, replies: List<String> = emptyList()): ChatWorkspace {
        val transport = MockTransport(replies.map { reply(it) })
        return ChatWorkspace(backgroundScope, store) { conversation ->
            ChatSession(backgroundScope, conversation, transport, ChatSessionConfiguration(model = "m"), store = store)
        }
    }

    private fun ChatWorkspace.conversation(id: UUID): ChatConversation? = conversations.value.firstOrNull { it.id == id }

    @Test
    fun `a new chat joins the list after its first message`() = runTest {
        val store = InMemoryConversationStore()
        val workspace = makeWorkspace(store, replies = listOf("Sure."))
        workspace.perform(ChatWorkspaceCommand.NewSession())
        assertTrue(workspace.conversations.value.isEmpty())

        val session = checkNotNull(workspace.activeSession.value)
        session.perform(ChatSessionCommand.SendMessage("Draft a toast"))
        assertEquals(listOf("Draft a toast"), workspace.conversations.value.map { it.title })
        assertEquals(session.conversation.value.id, workspace.selectedConversationId.value)
        assertEquals(1, store.loadConversations().size)
    }

    @Test
    fun `incognito chats never appear in the list or the store`() = runTest {
        val store = InMemoryConversationStore()
        val workspace = makeWorkspace(store)
        workspace.perform(ChatWorkspaceCommand.EnterIncognito)
        assertTrue(workspace.isIncognito.value)
        val session = checkNotNull(workspace.activeSession.value)
        assertTrue(session.conversation.value.isIncognito)

        session.perform(ChatSessionCommand.SendMessage("Private question"))
        assertEquals(2, session.conversation.value.messages.size)
        assertTrue(workspace.conversations.value.isEmpty())
        assertTrue(store.loadConversations().isEmpty())

        workspace.perform(ChatWorkspaceCommand.ExitIncognito)
        assertFalse(workspace.isIncognito.value)
        assertEquals(false, workspace.activeSession.value?.conversation?.value?.isIncognito)
        assertEquals(true, workspace.activeSession.value?.conversation?.value?.items?.isEmpty())
    }

    @Test
    fun `toggling incognito on an empty chat keeps the active session and its unsent draft`() = runTest {
        val store = InMemoryConversationStore()
        val workspace = makeWorkspace(store)
        workspace.perform(ChatWorkspaceCommand.NewSession())
        val original = checkNotNull(workspace.activeSession.value)
        original.draft.value = "Keep this typed text"

        workspace.perform(ChatWorkspaceCommand.EnterIncognito)
        assertTrue(workspace.isIncognito.value)
        assertSame(original, workspace.activeSession.value)
        assertTrue(original.conversation.value.isIncognito)
        assertEquals("Keep this typed text", original.draft.value)

        workspace.perform(ChatWorkspaceCommand.ExitIncognito)
        assertFalse(workspace.isIncognito.value)
        assertSame(original, workspace.activeSession.value)
        assertFalse(original.conversation.value.isIncognito)
        assertEquals("Keep this typed text", original.draft.value)
    }

    @Test
    fun `pin, rename, mark unread, and delete update the list and the store`() = runTest {
        val older = ChatConversation(title = "Older", items = listOf(userMessage("a")), createdAt = Instant.ofEpochSecond(100))
        val newer = ChatConversation(title = "Newer", items = listOf(userMessage("b")), createdAt = Instant.ofEpochSecond(200))
        val store = InMemoryConversationStore(conversations = listOf(older, newer))
        val workspace = makeWorkspace(store)
        workspace.load()
        assertEquals(listOf("Newer", "Older"), workspace.recentConversations.map { it.title })

        workspace.perform(ChatWorkspaceCommand.TogglePin(older.id))
        assertEquals(listOf("Older"), workspace.pinnedConversations.map { it.title })
        assertEquals(listOf("Newer"), workspace.recentConversations.map { it.title })

        workspace.perform(ChatWorkspaceCommand.RenameSession(newer.id, "  Renamed  "))
        workspace.perform(ChatWorkspaceCommand.RenameSession(newer.id, "   "))
        assertEquals("Renamed", workspace.conversation(newer.id)?.title)

        workspace.perform(ChatWorkspaceCommand.MarkUnread(newer.id, true))
        assertEquals(true, workspace.conversation(newer.id)?.isUnread)
        workspace.perform(ChatWorkspaceCommand.SelectSession(newer.id))
        assertEquals(false, workspace.conversation(newer.id)?.isUnread)
        assertEquals(newer.id, workspace.activeSession.value?.conversation?.value?.id)

        // Renaming the active chat must survive the session's own later saves.
        workspace.perform(ChatWorkspaceCommand.RenameSession(newer.id, "Active rename"))
        assertEquals("Active rename", workspace.activeSession.value?.conversation?.value?.title)

        workspace.perform(ChatWorkspaceCommand.DeleteSession(newer.id))
        assertEquals(listOf(older.id), workspace.conversations.value.map { it.id })
        assertNotEquals(newer.id, workspace.activeSession.value?.conversation?.value?.id)

        val stored = store.loadConversations()
        assertEquals(listOf("Older"), stored.map { it.title })
        assertEquals(true, stored.first().isPinned)
    }

    @Test
    fun `projects can be created, updated, archived, and assigned`() = runTest {
        val conversation = ChatConversation(title = "Chat", items = listOf(userMessage("x")))
        val store = InMemoryConversationStore(conversations = listOf(conversation))
        val workspace = makeWorkspace(store)
        workspace.load()

        workspace.perform(ChatWorkspaceCommand.CreateProject("  Garden  ", "Use metric."))
        workspace.perform(ChatWorkspaceCommand.CreateProject(" ", ""))
        assertEquals(listOf("Garden"), workspace.projects.value.map { it.name })
        val project = workspace.projects.value.first()

        workspace.perform(ChatWorkspaceCommand.AssignProject(conversation.id, project.id))
        assertEquals(listOf(conversation.id), workspace.conversationsInProject(project.id).map { it.id })
        workspace.perform(ChatWorkspaceCommand.AssignProject(conversation.id, UUID.randomUUID()))
        assertEquals(project.id, workspace.conversations.value.first().projectId)

        workspace.perform(ChatWorkspaceCommand.UpdateProject(project.copy(isPinned = true, name = "Backyard")))
        assertEquals(listOf("Backyard"), workspace.pinnedProjects.map { it.name })

        workspace.perform(ChatWorkspaceCommand.ArchiveProject(project.id, true))
        assertTrue(workspace.activeProjects.isEmpty())
        assertTrue(workspace.pinnedProjects.isEmpty())
        assertEquals(true, store.loadProjects().first().isArchived)
        assertEquals(project.id, store.loadConversations().first().projectId)
    }

    @Test
    fun `new chats in a project get the project's instructions`() = runTest {
        val store = InMemoryConversationStore()
        val transport = MockTransport()
        val workspace = ChatWorkspace(backgroundScope, store) { conversation ->
            ChatSession(backgroundScope, conversation, transport, ChatSessionConfiguration(model = "m", baseInstructions = "Base."))
        }
        workspace.perform(ChatWorkspaceCommand.CreateProject("Garden", "Use metric."))
        val projectId = workspace.projects.value.first().id
        workspace.perform(ChatWorkspaceCommand.NewSession(projectId))
        workspace.activeSession.value?.perform(ChatSessionCommand.SendMessage("Hi"))
        assertEquals("Base.\n\nUse metric.", transport.requests.first().instructions)
    }

    @Test
    fun `search matches titles and message text, ignoring case and accents`() = runTest {
        val store = InMemoryConversationStore(
            conversations = listOf(
                ChatConversation(title = "Résumé tips", items = listOf(userMessage("help"))),
                ChatConversation(title = "Dinner", items = listOf(userMessage("A RESUME question"))),
                ChatConversation(title = "Other", items = listOf(userMessage("nothing"))),
            ),
        )
        val workspace = makeWorkspace(store)
        workspace.load()
        workspace.perform(ChatWorkspaceCommand.SearchSessions("resume"))
        assertEquals(setOf("Résumé tips", "Dinner"), workspace.searchResults.value.map { it.title }.toSet())
        workspace.perform(ChatWorkspaceCommand.SearchSessions(""))
        assertTrue(workspace.searchResults.value.isEmpty())
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class WorkspaceRefreshTest {
    private fun TestScope.makeWorkspace(
        store: ConversationStore,
        transport: MockResumableTransport = MockResumableTransport(),
    ): ChatWorkspace = ChatWorkspace(backgroundScope, store) { conversation ->
        ChatSession(backgroundScope, conversation, transport, ChatSessionConfiguration(model = "m", backgroundRuns = true), store = store)
    }

    @Test
    fun `refresh picks up outside changes, syncs the open chat, and keeps its draft`() = runTest {
        val first = ChatConversation(title = "First", items = listOf(userMessage("a")), createdAt = Instant.ofEpochSecond(100))
        val store = InMemoryConversationStore(conversations = listOf(first))
        val workspace = makeWorkspace(store)
        workspace.load()
        workspace.perform(ChatWorkspaceCommand.SelectSession(first.id))
        val session = checkNotNull(workspace.activeSession.value)
        session.draft.value = "Draft"

        // A server sync finishes the open chat and adds an unread one.
        val finished = first.copy(
            items = first.items + MessageItem(role = MessageRole.Assistant, text = "Finished elsewhere"),
            updatedAt = Instant.ofEpochSecond(300),
        )
        val arrived = ChatConversation(
            title = "Arrived",
            items = listOf(userMessage("b")),
            createdAt = Instant.ofEpochSecond(200),
            isUnread = true,
        )
        store.save(finished)
        store.save(arrived)

        workspace.perform(ChatWorkspaceCommand.Refresh)

        assertEquals(listOf("First", "Arrived"), workspace.recentConversations.map { it.title })
        assertEquals(true, workspace.conversations.value.first { it.id == arrived.id }.isUnread)
        assertSame(session, workspace.activeSession.value)
        assertEquals("Finished elsewhere", session.conversation.value.messages.last().text)
        assertEquals("Draft", session.draft.value)
    }

    @Test
    fun `refresh re-attaches the open chat's background run`() = runTest {
        val running = ChatConversation(
            title = "Running",
            items = listOf(
                userMessage("Go"),
                MessageItem(id = "msg_1", role = MessageRole.Assistant, parts = listOf(MessagePart.Text("Step 1")), status = ItemStatus.InProgress),
            ),
            activeRunId = "resp_7",
            lastEventSequence = 2,
        )
        val store = InMemoryConversationStore(conversations = listOf(running))
        val transport = MockResumableTransport(
            resumeSteps = listOf(events(ChatStreamEvent.TextDelta("msg_1", ", step 2"), ChatStreamEvent.Completed("resp_7", FinishReason.Stop))),
        )
        val workspace = makeWorkspace(store, transport)
        workspace.load()
        workspace.perform(ChatWorkspaceCommand.SelectSession(running.id))

        workspace.refresh()

        assertEquals(listOf(ResumeCall("resp_7", 2)), transport.resumeCalls)
        assertEquals("Step 1, step 2", workspace.activeSession.value?.conversation?.value?.messages?.last()?.text)
        assertNull(workspace.conversations.value.first().activeRunId)
        assertNull(store.loadConversation(running.id)?.activeRunId)
    }

    @Test
    fun `opening a chat from a notification leaves Incognito, selects it, marks it read, and resumes`() = runTest {
        val store = InMemoryConversationStore()
        val transport = MockResumableTransport(
            resumeSteps = listOf(events(ChatStreamEvent.TextDelta("msg_1", " done."), ChatStreamEvent.Completed("resp_8", FinishReason.Stop))),
        )
        val workspace = makeWorkspace(store, transport)
        workspace.load()
        workspace.perform(ChatWorkspaceCommand.EnterIncognito)

        // Written after launch, for example by a background sync, so the workspace hasn't seen it.
        val finished = ChatConversation(
            title = "Report",
            items = listOf(
                userMessage("Write it"),
                MessageItem(id = "msg_1", role = MessageRole.Assistant, parts = listOf(MessagePart.Text("Almost")), status = ItemStatus.InProgress),
            ),
            isUnread = true,
            activeRunId = "resp_8",
        )
        store.save(finished)

        workspace.perform(ChatWorkspaceCommand.OpenConversation(finished.id))

        assertFalse(workspace.isIncognito.value)
        assertEquals(finished.id, workspace.selectedConversationId.value)
        val session = checkNotNull(workspace.activeSession.value)
        assertEquals(finished.id, session.conversation.value.id)
        assertEquals(false, workspace.conversations.value.first { it.id == finished.id }.isUnread)
        assertFalse(session.conversation.value.isUnread)
        assertEquals(listOf(ResumeCall("resp_8", null)), transport.resumeCalls)
        assertEquals("Almost done.", session.conversation.value.messages.last().text)
        val stored = checkNotNull(store.loadConversation(finished.id))
        assertFalse(stored.isUnread)
        assertNull(stored.activeRunId)

        // Unknown IDs change nothing.
        workspace.openConversation(UUID.randomUUID())
        assertEquals(finished.id, workspace.selectedConversationId.value)
    }

    @Test
    fun `detaching the active session keeps its run for later`() = runTest {
        val store = InMemoryConversationStore()
        val transport = MockResumableTransport(
            sendSteps = listOf(stall(ChatStreamEvent.ResponseStarted("resp_10", "m"), ChatStreamEvent.Sequence(0))),
        )
        val workspace = makeWorkspace(store, transport)
        workspace.perform(ChatWorkspaceCommand.NewSession())
        val session = checkNotNull(workspace.activeSession.value)
        session.send(ChatSessionCommand.SendMessage("Think hard"))
        runCurrent()
        assertEquals(0, session.conversation.value.lastEventSequence)

        workspace.detachActiveSession()

        assertFalse(session.isGenerating.value)
        assertTrue(transport.cancelledRunIds.isEmpty())
        assertEquals("resp_10", store.loadConversation(session.conversation.value.id)?.activeRunId)
    }

    @Test
    fun `search uses the store's full-text index for chats not loaded in memory`() = runTest {
        SqliteConversationStore(JdbcSqlConnection.inMemory()).use { store ->
            val workspace = makeWorkspace(store)
            workspace.load()
            val late = ChatConversation(title = "Café notes", items = listOf(userMessage("espresso")))
            store.save(late)

            workspace.perform(ChatWorkspaceCommand.SearchSessions("cafe"))
            assertEquals(listOf(late.id), workspace.searchResults.value.map { it.id })

            workspace.perform(ChatWorkspaceCommand.SearchSessions("\"OR NEAR("))
            assertTrue(workspace.searchResults.value.isEmpty())
            assertNull(workspace.lastError.value)
        }
    }
}
