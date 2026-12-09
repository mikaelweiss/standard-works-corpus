package dev.openchatui.core

import dev.openchatui.models.ChatConversation
import dev.openchatui.models.ChatProject
import dev.openchatui.models.MessageItem
import dev.openchatui.models.MessageRole
import dev.openchatui.models.ReasoningItem
import dev.openchatui.models.ToolApprovalState
import dev.openchatui.models.ToolCallItem
import dev.openchatui.models.ToolOrigin
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

@DisplayName("Conversation stores")
class ConversationStoreTest {
    @Test
    @DisplayName("In-memory store refuses Incognito conversations")
    fun inMemoryIncognito() = runTest {
        val store = InMemoryConversationStore(conversations = listOf(ChatConversation(title = "Seeded secret", isIncognito = true)))
        store.save(ChatConversation(title = "Secret", isIncognito = true))
        store.save(ChatConversation(title = "Normal"))
        assertEquals(listOf("Normal"), store.loadConversations().map { it.title })
    }

    @Test
    @DisplayName("Default search ignores case and accents, skips Incognito, and sorts newest first")
    fun defaultSearch() = runTest {
        val older = ChatConversation(title = "Résumé tips", items = listOf(MessageItem(role = MessageRole.User, text = "help")), createdAt = Instant.ofEpochSecond(100))
        val newer = ChatConversation(title = "Dinner", items = listOf(MessageItem(role = MessageRole.User, text = "A RESUME question")), createdAt = Instant.ofEpochSecond(200))
        val other = ChatConversation(title = "Other", items = listOf(MessageItem(role = MessageRole.User, text = "nothing")))
        val store = InMemoryConversationStore(listOf(older, newer, other))
        assertEquals(listOf(newer.id, older.id), store.searchConversations("resume").map { it.id })
        assertTrue(store.searchConversations("   ").isEmpty())
        assertEquals(newer, store.loadConversation(newer.id))
    }

    @Test
    @DisplayName("JSON file store round-trips conversations and projects")
    fun jsonRoundTrip() = runTest {
        withTemporaryDirectory { directory ->
            val store = JsonFileConversationStore(directory)
            val date = Instant.ofEpochSecond(1_800_000_000, 123_456_789)
            val conversation = ChatConversation(
                title = "Trip",
                items = listOf(
                    MessageItem(role = MessageRole.User, text = "Plan it", createdAt = date),
                    ReasoningItem(summary = listOf("Thinking"), encryptedContent = "blob", startedAt = date),
                    ToolCallItem(callId = "c1", name = "search", argumentsJson = "{}", origin = ToolOrigin.Mcp("srv"), approval = ToolApprovalState.AllowedOnce),
                ),
                createdAt = date,
                isPinned = true,
            )
            val project = ChatProject(name = "Travel", instructions = "Prefer trains.", createdAt = date)
            store.save(conversation)
            store.saveProjects(listOf(project))

            val reopened = JsonFileConversationStore(directory)
            val loaded = reopened.loadConversations()
            assertEquals(listOf(conversation), loaded)
            assertEquals(listOf(project), reopened.loadProjects())

            reopened.deleteConversation(conversation.id)
            assertTrue(reopened.loadConversations().isEmpty())
        }
    }

    @Test
    @DisplayName("JSON file store never writes Incognito conversations to disk")
    fun jsonIncognito() = runTest {
        withTemporaryDirectory { directory ->
            val store = JsonFileConversationStore(File(directory, "nested"))
            store.save(ChatConversation(title = "Secret", items = listOf(MessageItem(role = MessageRole.User, text = "hidden")), isIncognito = true))
            assertTrue(!File(directory, "nested").exists() || File(directory, "nested").list().isNullOrEmpty())
            assertTrue(store.loadConversations().isEmpty())
        }
    }

    @Test
    @DisplayName("Corrupt files are skipped without hiding valid conversations")
    fun corruptFileSkipped() = runTest {
        withTemporaryDirectory { directory ->
            val store = JsonFileConversationStore(directory)
            store.save(ChatConversation(title = "Good"))
            File(directory, "conversation-${UUID.randomUUID()}.json").writeText("{ not json")
            File(directory, "projects.json").writeBytes(byteArrayOf(0xFF.toByte(), 0x00, 0xFE.toByte()))

            assertEquals(listOf("Good"), store.loadConversations().map { it.title })
            assertTrue(store.loadProjects().isEmpty())
        }
    }

    @Test
    @DisplayName("Atomic writes leave no temporary files behind and replace the previous version")
    fun atomicWrites() = runTest {
        withTemporaryDirectory { directory ->
            val store = JsonFileConversationStore(directory)
            val conversation = ChatConversation(title = "First")
            store.save(conversation)
            store.save(conversation.copy(title = "Second"))
            store.saveProjects(listOf(ChatProject(name = "P")))

            val names = directory.list()!!.sorted()
            assertEquals(listOf("conversation-${conversation.id.toString().uppercase()}.json", "projects.json"), names)
            assertEquals(listOf("Second"), store.loadConversations().map { it.title })
        }
    }

    @Test
    @DisplayName("Concurrent saves are serialized and none are lost")
    fun concurrentSaves() = runTest {
        withTemporaryDirectory { directory ->
            val store = JsonFileConversationStore(directory)
            val conversations = (1..20).map { ChatConversation(title = "Chat $it", createdAt = Instant.ofEpochSecond(it.toLong())) }
            conversations.map { async { store.save(it) } }.awaitAll()
            assertEquals(conversations.reversed().map { it.id }, store.loadConversations().map { it.id })
        }
    }
}
