package dev.openchatui.core

import dev.openchatui.core.SqliteConversationStore.FtsTable
import dev.openchatui.models.ChatAttachment
import dev.openchatui.models.ChatConversation
import dev.openchatui.models.ChatError
import dev.openchatui.models.ChatProject
import dev.openchatui.models.ItemStatus
import dev.openchatui.models.MessageItem
import dev.openchatui.models.MessagePart
import dev.openchatui.models.MessageRole
import dev.openchatui.models.OpenChatJson
import dev.openchatui.models.ReasoningEffort
import dev.openchatui.models.ReasoningItem
import dev.openchatui.models.ToolApprovalState
import dev.openchatui.models.ToolCallItem
import dev.openchatui.models.ToolOrigin
import dev.openchatui.models.ToolResultItem
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

@DisplayName("SQLite conversation store")
class SqliteConversationStoreTest {
    private fun conversation(
        title: String,
        texts: List<String> = emptyList(),
        updatedAt: Long = 1_800_000_000,
        isIncognito: Boolean = false,
    ): ChatConversation {
        val date = Instant.ofEpochSecond(updatedAt)
        return ChatConversation(
            title = title,
            items = texts.mapIndexed { offset, text ->
                MessageItem(role = if (offset % 2 == 0) MessageRole.User else MessageRole.Assistant, text = text, createdAt = date)
            },
            createdAt = date,
            isIncognito = isIncognito,
        )
    }

    private fun store(dialect: FtsDialect = FtsDialect.Fts5, chunkBytes: Int = SqliteConversationStore.DEFAULT_PAYLOAD_CHUNK_BYTES): SqliteConversationStore {
        val candidates = if (dialect == FtsDialect.Fts5) FtsTable.preferred else listOf(FtsTable.fts4)
        return SqliteConversationStore(JdbcSqlConnection.inMemory(), candidates, chunkBytes)
    }

    @Test
    @DisplayName("Round-trips every conversation and project field, including background-run state")
    fun roundTrip() = runTest {
        val store = store()
        // Sub-millisecond dates catch any lossy date encoding.
        val date = Instant.ofEpochSecond(1_800_000_000, 123_456_000)
        val projectId = UUID.randomUUID()
        val original = ChatConversation(
            title = "Trip",
            items = listOf(
                MessageItem(
                    role = MessageRole.User,
                    parts = listOf(
                        MessagePart.Text("Plan it"),
                        MessagePart.Image(ChatAttachment(kind = ChatAttachment.Kind.Image, filename = "a.png", mimeType = "image/png", data = byteArrayOf(1, 2, 3))),
                    ),
                    createdAt = date,
                ),
                ReasoningItem(summary = listOf("Thinking"), encryptedContent = "blob", startedAt = date),
                ToolCallItem(callId = "c1", name = "lookup", argumentsJson = "{}", origin = ToolOrigin.Mcp("docs"), approval = ToolApprovalState.Pending),
                ToolResultItem(callId = "c1", name = "lookup", output = "ok", createdAt = date),
                MessageItem(id = "msg_1", role = MessageRole.Assistant, parts = listOf(MessagePart.Text("Partial")), status = ItemStatus.InProgress, createdAt = date),
            ),
            createdAt = date,
            projectId = projectId,
            isPinned = true,
            isUnread = true,
            modelId = "m",
            reasoningEffort = ReasoningEffort.High,
            previousResponseId = "resp_0",
            activeRunId = "resp_1",
            lastEventSequence = 42,
        )
        val projects = listOf(
            ChatProject(id = projectId, name = "Travel", instructions = "Prefer trains.", isPinned = true, createdAt = date),
            ChatProject(name = "Archive", isArchived = true, createdAt = date),
        )
        store.save(original)
        store.saveProjects(projects)

        assertEquals(listOf(original), store.loadConversations())
        val loaded = store.loadConversation(original.id)!!
        assertEquals(original, loaded)
        assertEquals("resp_1", loaded.activeRunId)
        assertEquals(42, loaded.lastEventSequence)
        assertEquals(projects, store.loadProjects())

        // Saving again replaces the row rather than adding one, and clears run state.
        val finished = original.copy(activeRunId = null, lastEventSequence = null)
        store.save(finished)
        assertEquals(listOf(finished), store.loadConversations())

        // Projects are replaced as a whole, in order.
        store.saveProjects(listOf(projects[1]))
        assertEquals(listOf(projects[1]), store.loadProjects())
    }

    @Test
    @DisplayName("Data survives closing and reopening the database file")
    fun persistsAcrossReopen() = runTest {
        withTemporaryDirectory { directory ->
            val file = File(directory, "chat.sqlite")
            val older = conversation("Older", listOf("one"), updatedAt = 1_000)
            val newer = conversation("Newer", listOf("two"), updatedAt = 2_000)
            SqliteConversationStore(JdbcSqlConnection.open(file)).use { store ->
                store.save(older)
                store.save(newer)
                store.saveProjects(listOf(ChatProject(name = "Garden")))
                // On-disk databases run in WAL mode, which keeps a -wal file while open.
                assertTrue(File(file.path + "-wal").exists())
            }
            assertTrue(file.exists())

            SqliteConversationStore(JdbcSqlConnection.open(file)).use { reopened ->
                assertEquals(listOf("Newer", "Older"), reopened.loadConversations().map { it.title })
                assertEquals(listOf("Garden"), reopened.loadProjects().map { it.name })
                assertEquals(listOf(newer.id), reopened.searchConversations("two").map { it.id })
            }
        }
    }

    @Test
    @DisplayName("A database from a newer schema is refused rather than misread")
    fun newerSchemaRefused() {
        withTemporaryDirectory { directory ->
            val file = File(directory, "chat.sqlite")
            JdbcSqlConnection.open(file).use { it.execute("PRAGMA user_version = ${SqliteConversationStore.SCHEMA_VERSION + 1}") }
            val error = assertThrows<ChatError> { SqliteConversationStore(JdbcSqlConnection.open(file)) }
            assertEquals(ChatError.Kind.StorageFailed, error.kind)
        }
    }

    @Test
    @DisplayName("Reopening an up-to-date database leaves the schema and data alone")
    fun migrationIsIdempotent() = runTest {
        withTemporaryDirectory { directory ->
            val file = File(directory, "chat.sqlite")
            val saved = conversation("Kept", listOf("still here"))
            SqliteConversationStore(JdbcSqlConnection.open(file)).use { it.save(saved) }
            JdbcSqlConnection.open(file).use { connection ->
                assertEquals(SqliteConversationStore.SCHEMA_VERSION, connection.userVersion())
                SqliteConversationStore.migrate(connection)
                assertEquals(1L, connection.query("SELECT count(*) FROM conversations").single().long(0))
            }
        }
    }

    @Test
    @DisplayName("Incognito conversations are never written or returned")
    fun incognitoRefused() = runTest {
        val store = store()
        val secret = conversation("Secret plan", listOf("hidden words"), isIncognito = true)
        store.save(secret)
        assertTrue(store.loadConversations().isEmpty())
        assertNull(store.loadConversation(secret.id))
        assertTrue(store.searchConversations("hidden").isEmpty())
        assertTrue(store.searchConversations("Secret").isEmpty())
    }

    @Test
    @DisplayName("An Incognito row that somehow reached the database is never returned")
    fun incognitoRowNeverReturned() = runTest {
        val connection = JdbcSqlConnection.inMemory()
        val store = SqliteConversationStore(connection)
        val secret = conversation("Secret plan", listOf("hidden words"), isIncognito = true)
        val payload = OpenChatJson.encodeToString(ChatConversation.serializer(), secret).toByteArray()
        connection.execute(
            "INSERT INTO conversations (id, title, created_at, updated_at, payload_json) VALUES (?, ?, 0, 0, ?)",
            listOf(secret.id.toString().uppercase(), secret.title, payload),
        )
        connection.execute("INSERT INTO conversations_fts (rowid, title, body) SELECT rowid, title, 'hidden words' FROM conversations")

        assertTrue(store.loadConversations().isEmpty())
        assertNull(store.loadConversation(secret.id))
        assertTrue(store.searchConversations("hidden").isEmpty())
    }

    @Test
    @DisplayName("Unreadable rows are skipped without hiding valid conversations")
    fun corruptRowsSkipped() = runTest {
        val connection = JdbcSqlConnection.inMemory()
        val store = SqliteConversationStore(connection)
        val good = conversation("Good", listOf("fine"))
        store.save(good)
        connection.execute(
            "INSERT INTO conversations (id, title, created_at, updated_at, payload_json) VALUES ('bad', 'Bad', 0, 9e9, ?)",
            listOf("{ not json".toByteArray()),
        )
        connection.execute(
            "INSERT INTO projects (id, sort_order, name, created_at, updated_at, payload_json) VALUES ('bad', 0, 'Bad', 0, 0, ?)",
            listOf(byteArrayOf(0xFF.toByte(), 0x00, 0xFE.toByte())),
        )

        assertEquals(listOf(good.id), store.loadConversations().map { it.id })
        assertTrue(store.loadProjects().isEmpty())
    }

    @Test
    @DisplayName("Loading one conversation returns only that row")
    fun loadSingle() = runTest {
        val store = store()
        val first = conversation("First", listOf("a"))
        val second = conversation("Second", listOf("b"))
        store.save(first)
        store.save(second)
        assertEquals(second, store.loadConversation(second.id))
        assertNull(store.loadConversation(UUID.randomUUID()))
    }

    @Test
    @DisplayName("Saving again keeps the rowid and leaves exactly one index row")
    fun upsertKeepsRowId() = runTest {
        val connection = JdbcSqlConnection.inMemory()
        val store = SqliteConversationStore(connection)
        val original = conversation("Draft", listOf("first"))
        store.save(store.loadConversation(original.id) ?: original)
        val rowId = connection.query("SELECT rowid FROM conversations").single().long(0)
        store.save(original.copy(title = "Final", updatedAt = original.updatedAt.plusSeconds(5)))

        assertEquals(rowId, connection.query("SELECT rowid FROM conversations").single().long(0))
        assertEquals(1L, connection.query("SELECT count(*) FROM conversations_fts").single().long(0))
        assertEquals(listOf("Final"), store.searchConversations("final").map { it.title })
    }

    @Test
    @DisplayName("Payloads larger than one cursor window are read back in chunks")
    fun chunkedPayloads() = runTest {
        val store = store(chunkBytes = 64)
        val long = conversation("Long", listOf("x".repeat(5_000) + " needle", "é".repeat(1_000)))
        val short = conversation("S", updatedAt = 1)
        store.save(long)
        store.save(short)
        assertEquals(listOf(long, short), store.loadConversations())
        assertEquals(long, store.loadConversation(long.id))
        assertEquals(listOf(long), store.searchConversations("needle"))
    }

    @Test
    @DisplayName("A failed write rolls back and leaves earlier data intact")
    fun failedWriteRollsBack() = runTest {
        val connection = JdbcSqlConnection.inMemory()
        val store = SqliteConversationStore(connection)
        val kept = conversation("Kept", listOf("safe"))
        store.save(kept)
        connection.execute("DROP TABLE conversations_fts")

        assertThrows<ChatError> { store.save(conversation("Lost", listOf("gone"))) }
        assertEquals(listOf(kept.id), store.loadConversations().map { it.id })
    }

    @Test
    @DisplayName("Falls back to FTS4 when the platform SQLite lacks the preferred module")
    fun fts4Fallback() = runTest {
        val unavailable = FtsTable(FtsDialect.Fts5, "CREATE VIRTUAL TABLE conversations_fts USING no_such_module(title, body)")
        val store = SqliteConversationStore(JdbcSqlConnection.inMemory(), listOf(unavailable, FtsTable.fts4))
        assertEquals(FtsDialect.Fts4, store.ftsDialect)
        val cafe = conversation("Café", listOf("naïve"))
        store.save(cafe)
        assertEquals(listOf(cafe.id), store.searchConversations("cafe naive").map { it.id })
    }

    @Test
    @DisplayName("The index flavor is detected again when an existing file is reopened")
    fun dialectDetectedOnReopen() {
        withTemporaryDirectory { directory ->
            val file = File(directory, "chat.sqlite")
            SqliteConversationStore(JdbcSqlConnection.open(file), listOf(FtsTable.fts4)).use { assertEquals(FtsDialect.Fts4, it.ftsDialect) }
            SqliteConversationStore(JdbcSqlConnection.open(file)).use { assertEquals(FtsDialect.Fts4, it.ftsDialect) }
        }
        assertEquals(FtsDialect.Fts5, store().ftsDialect)
    }

    @Nested
    @DisplayName("Search, run against both FTS5 and FTS4")
    internal inner class Search {
        @ParameterizedTest
        @EnumSource(FtsDialect::class)
        @DisplayName("Deleting a conversation removes it from search too")
        fun deleteRemovesFromSearch(dialect: FtsDialect) = runTest {
            val store = store(dialect)
            val doomed = conversation("Lisbon trip", listOf("tram 28"))
            val kept = conversation("Porto trip", listOf("tram museum"))
            store.save(doomed)
            store.save(kept)
            assertEquals(setOf(doomed.id, kept.id), store.searchConversations("tram").map { it.id }.toSet())

            store.deleteConversation(doomed.id)
            store.deleteConversation(UUID.randomUUID())
            assertEquals(listOf(kept.id), store.searchConversations("tram").map { it.id })
            assertTrue(store.searchConversations("Lisbon").isEmpty())
            assertNull(store.loadConversation(doomed.id))
        }

        @ParameterizedTest
        @EnumSource(FtsDialect::class)
        @DisplayName("Search ignores case and accents, matches prefixes, and follows edits")
        fun searchMatching(dialect: FtsDialect) = runTest {
            val store = store(dialect)
            val cafe = conversation("Café in São Paulo", listOf("Where's a naïve résumé template?", "Here's one."), updatedAt = 2_000)
            val other = conversation("Lisbon", listOf("Pastéis de nata"), updatedAt = 1_000)
            store.save(cafe)
            store.save(other)

            assertEquals(listOf(cafe.id), store.searchConversations("cafe").map { it.id })
            assertEquals(listOf(cafe.id), store.searchConversations("SAO paulo").map { it.id })
            assertEquals(listOf(cafe.id), store.searchConversations("naive resume").map { it.id })
            assertEquals(listOf(other.id), store.searchConversations("Lisb").map { it.id })
            assertEquals(listOf(other.id), store.searchConversations("pasteis").map { it.id })
            assertEquals(listOf(cafe.id), store.searchConversations("\"café\"").map { it.id })
            assertEquals(listOf(cafe.id), store.searchConversations("where's").map { it.id })
            // Decomposed accents (NFD input) match precomposed text.
            assertEquals(listOf(cafe.id), store.searchConversations("café").map { it.id })

            store.save(cafe.copy(title = "Coffee", items = listOf(MessageItem(role = MessageRole.User, text = "Espresso"))))
            assertTrue(store.searchConversations("paulo").isEmpty())
            assertEquals(listOf(cafe.id), store.searchConversations("espresso").map { it.id })
        }

        @ParameterizedTest
        @EnumSource(FtsDialect::class)
        @DisplayName("Results are newest first")
        fun newestFirst(dialect: FtsDialect) = runTest {
            val store = store(dialect)
            val old = conversation("Garden old", updatedAt = 1_000)
            val new = conversation("Garden new", updatedAt = 3_000)
            val middle = conversation("Garden middle", updatedAt = 2_000)
            listOf(old, new, middle).forEach { store.save(it) }
            assertEquals(listOf(new.id, middle.id, old.id), store.searchConversations("garden").map { it.id })
        }

        @ParameterizedTest
        @EnumSource(FtsDialect::class)
        @DisplayName("Punctuation, quotes, and FTS operators in queries never cause SQLite errors")
        fun hostileQueries(dialect: FtsDialect) = runTest {
            val store = store(dialect)
            val saved = conversation("Notes", listOf("c++ and don't forget the title: AND OR NOT"))
            store.save(saved)
            for (query in FtsQueryTest.HOSTILE_QUERIES) {
                store.searchConversations(query)
            }
            assertEquals(listOf(saved.id), store.loadConversations().map { it.id })
            // Operator words and punctuation-laden words are matched as plain text.
            for (query in listOf("AND", "OR NOT", "NOT", "c++", "don't", "title:", "\"forget\"", "(and)", "-forget", "^title")) {
                assertEquals(listOf(saved.id), store.searchConversations(query).map { it.id }, "query $query")
            }
        }
    }
}
