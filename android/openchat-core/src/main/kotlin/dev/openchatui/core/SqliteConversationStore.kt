package dev.openchatui.core

import android.content.Context
import dev.openchatui.models.ChatConversation
import dev.openchatui.models.ChatError
import dev.openchatui.models.ChatProject
import dev.openchatui.models.MessageRole
import dev.openchatui.models.OpenChatJson
import dev.openchatui.models.OpenChatLog
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer

/**
 * Stores conversations and projects in one SQLite database.
 *
 * Each row keeps the full conversation as JSON for lossless round-tripping, next to indexed
 * columns for sorting and background-run lookups. Titles and message text are indexed with FTS5
 * (or FTS4 where the platform SQLite lacks FTS5), so search ignores case and accents. On-disk
 * databases use WAL mode. Every write runs in one immediate transaction and rolls back on failure.
 *
 * Incognito conversations are never written, and are never returned even if one was.
 *
 * On Android, open it with [open] or [inMemory]; the platform `SQLiteDatabase` does the I/O.
 */
public class SqliteConversationStore internal constructor(
    private val connection: SqlConnection,
    ftsCandidates: List<FtsTable> = FtsTable.preferred,
    /** Payloads longer than this are read in pieces, below Android's 2 MB `CursorWindow` limit. */
    private val payloadChunkBytes: Int = DEFAULT_PAYLOAD_CHUNK_BYTES,
) : ConversationStore, Closeable {
    private val mutex = Mutex()
    private val log = OpenChatLog("SqliteConversationStore")

    /** The full-text flavor this database was created with. */
    internal val ftsDialect: FtsDialect

    init {
        migrate(connection, ftsCandidates)
        ftsDialect = detectDialect(connection)
    }

    // Conversations

    override suspend fun loadConversations(): List<ChatConversation> = io {
        decodeRows(connection.query("SELECT rowid, id, $PAYLOAD_COLUMNS FROM conversations ORDER BY updated_at DESC", listOf(payloadChunkBytes)))
    }

    override suspend fun loadConversation(id: UUID): ChatConversation? = io {
        decodeRows(connection.query("SELECT rowid, id, $PAYLOAD_COLUMNS FROM conversations WHERE id = ?", listOf(payloadChunkBytes, key(id)))).firstOrNull()
    }

    override suspend fun searchConversations(query: String): List<ChatConversation> {
        val match = FtsQuery.build(query, ftsDialect) ?: return emptyList()
        return io {
            decodeRows(
                connection.query(
                    """
                    SELECT c.rowid, c.id, ${PAYLOAD_COLUMNS.replace("payload_json", "c.payload_json")}
                    FROM conversations_fts
                    JOIN conversations AS c ON c.rowid = conversations_fts.rowid
                    WHERE conversations_fts MATCH ?
                    ORDER BY c.updated_at DESC
                    """.trimIndent(),
                    listOf(payloadChunkBytes, match),
                ),
            )
        }
    }

    override suspend fun save(conversation: ChatConversation) {
        if (conversation.isIncognito) return
        val payload = try {
            OpenChatJson.encodeToString(ChatConversation.serializer(), conversation).toByteArray(Charsets.UTF_8)
        } catch (error: SerializationException) {
            throw ChatError(ChatError.Kind.StorageFailed, "Couldn't encode conversation ${conversation.id}: $error", cause = error)
        }
        val body = searchableText(conversation)
        io {
            connection.transaction {
                connection.execute(
                    """
                    INSERT INTO conversations (
                        id, project_id, title, is_pinned, is_unread, active_run_id, last_event_sequence,
                        created_at, updated_at, payload_json
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (id) DO UPDATE SET
                        project_id = excluded.project_id,
                        title = excluded.title,
                        is_pinned = excluded.is_pinned,
                        is_unread = excluded.is_unread,
                        active_run_id = excluded.active_run_id,
                        last_event_sequence = excluded.last_event_sequence,
                        created_at = excluded.created_at,
                        updated_at = excluded.updated_at,
                        payload_json = excluded.payload_json
                    """.trimIndent(),
                    listOf(
                        key(conversation.id),
                        conversation.projectId?.let(::key),
                        conversation.title,
                        conversation.isPinned,
                        conversation.isUnread,
                        conversation.activeRunId,
                        conversation.lastEventSequence,
                        seconds(conversation.createdAt),
                        seconds(conversation.updatedAt),
                        payload,
                    ),
                )
                // The upsert keeps the row's rowid stable, so the FTS row shares it.
                val rowId = rowId(conversation.id)
                    ?: throw ChatError(ChatError.Kind.StorageFailed, "Conversation row missing after upsert")
                connection.execute("DELETE FROM conversations_fts WHERE rowid = ?", listOf(rowId))
                connection.execute(
                    "INSERT INTO conversations_fts (rowid, title, body) VALUES (?, ?, ?)",
                    listOf(rowId, conversation.title, body),
                )
            }
        }
    }

    override suspend fun deleteConversation(id: UUID): Unit = io {
        connection.transaction {
            val rowId = rowId(id) ?: return@transaction
            connection.execute("DELETE FROM conversations_fts WHERE rowid = ?", listOf(rowId))
            connection.execute("DELETE FROM conversations WHERE rowid = ?", listOf(rowId))
        }
    }

    // Projects

    override suspend fun loadProjects(): List<ChatProject> = io {
        connection.query("SELECT id, payload_json FROM projects ORDER BY sort_order").mapNotNull { row ->
            try {
                OpenChatJson.decodeFromString(ChatProject.serializer(), row.string(1) ?: "")
            } catch (error: SerializationException) {
                log.error("Skipping unreadable project ${row.string(0)}: $error")
                null
            } catch (error: IllegalArgumentException) {
                log.error("Skipping unreadable project ${row.string(0)}: $error")
                null
            }
        }
    }

    override suspend fun saveProjects(projects: List<ChatProject>) {
        val payloads = try {
            projects.map { OpenChatJson.encodeToString(ChatProject.serializer(), it).toByteArray(Charsets.UTF_8) }
        } catch (error: SerializationException) {
            throw ChatError(ChatError.Kind.StorageFailed, "Couldn't encode projects: $error", cause = error)
        }
        io {
            connection.transaction {
                connection.execute("DELETE FROM projects")
                projects.forEachIndexed { offset, project ->
                    connection.execute(
                        """
                        INSERT OR REPLACE INTO projects (id, sort_order, name, is_pinned, is_archived, created_at, updated_at, payload_json)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                        """.trimIndent(),
                        listOf(
                            key(project.id),
                            offset,
                            project.name,
                            project.isPinned,
                            project.isArchived,
                            seconds(project.createdAt),
                            seconds(project.updatedAt),
                            payloads[offset],
                        ),
                    )
                }
            }
        }
    }

    override fun close() {
        connection.close()
    }

    // Helpers

    private suspend fun <T> io(block: () -> T): T = mutex.withLock { withContext(Dispatchers.IO) { block() } }

    private fun rowId(id: UUID): Long? =
        connection.query("SELECT rowid FROM conversations WHERE id = ?", listOf(key(id))).firstOrNull()?.long(0)

    /**
     * Decodes rows shaped `rowid, id, payload_or_null, payload_length`. Payloads too large for one
     * cursor window come back `null` and are read in chunks. Unreadable and Incognito rows are skipped.
     */
    private fun decodeRows(rows: List<SqlRow>): List<ChatConversation> = rows.mapNotNull { row ->
        val rowId = row.long(0) ?: return@mapNotNull null
        val payload = row.bytes(2) ?: readPayloadInChunks(rowId, row.long(3) ?: 0)
        try {
            val conversation = OpenChatJson.decodeFromString(ChatConversation.serializer(), payload.toString(Charsets.UTF_8))
            if (conversation.isIncognito) null else conversation
        } catch (error: SerializationException) {
            log.error("Skipping unreadable conversation ${row.string(1)}: $error")
            null
        } catch (error: IllegalArgumentException) {
            log.error("Skipping unreadable conversation ${row.string(1)}: $error")
            null
        }
    }

    private fun readPayloadInChunks(rowId: Long, length: Long): ByteArray {
        val output = ByteArrayOutputStream(length.toInt().coerceAtLeast(0))
        var start = 1L
        while (start <= length) {
            val chunk = connection.query(
                "SELECT substr(payload_json, ?, ?) FROM conversations WHERE rowid = ?",
                listOf(start, payloadChunkBytes, rowId),
            ).firstOrNull()?.bytes(0) ?: break
            if (chunk.isEmpty()) break
            output.write(chunk)
            start += chunk.size
        }
        return output.toByteArray()
    }

    /** A full-text table definition, tried in order until the platform SQLite accepts one. */
    internal class FtsTable(val dialect: FtsDialect, val createSql: String) {
        companion object {
            val fts5 = FtsTable(
                FtsDialect.Fts5,
                "CREATE VIRTUAL TABLE IF NOT EXISTS conversations_fts USING fts5(title, body, tokenize = 'unicode61 remove_diacritics 2')",
            )

            /** `remove_diacritics=2` needs SQLite 3.27 (Android 11); older platforms fall back to `=1`. */
            val fts4 = FtsTable(
                FtsDialect.Fts4,
                "CREATE VIRTUAL TABLE IF NOT EXISTS conversations_fts USING fts4(title, body, tokenize=unicode61 \"remove_diacritics=2\")",
            )
            val fts4Legacy = FtsTable(
                FtsDialect.Fts4,
                "CREATE VIRTUAL TABLE IF NOT EXISTS conversations_fts USING fts4(title, body, tokenize=unicode61 \"remove_diacritics=1\")",
            )

            val preferred = listOf(fts5, fts4, fts4Legacy)
        }
    }

    public companion object {
        /** Schema version stored in `PRAGMA user_version`. */
        public const val SCHEMA_VERSION: Int = 1

        /** Default database file name inside the app's `databases` directory. */
        public const val DEFAULT_NAME: String = "chat.sqlite"

        internal const val DEFAULT_PAYLOAD_CHUNK_BYTES: Int = 1_000_000

        /** Selects the payload inline when it fits one chunk, and always its byte length. Bind the chunk size first. */
        private const val PAYLOAD_COLUMNS =
            "CASE WHEN length(payload_json) <= ?1 THEN payload_json END, length(payload_json)"

        /**
         * Opens or creates the database `name` in the app's `databases` directory, in WAL mode.
         * Does disk I/O on [Dispatchers.IO].
         */
        public suspend fun open(context: Context, name: String = DEFAULT_NAME): SqliteConversationStore =
            withContext(Dispatchers.IO) { SqliteConversationStore(AndroidSqlConnection.open(context, name)) }

        /** A private database that lives only as long as the store. Useful for tests and previews. */
        public suspend fun inMemory(context: Context): SqliteConversationStore =
            withContext(Dispatchers.IO) { SqliteConversationStore(AndroidSqlConnection.open(context, null)) }

        private fun key(id: UUID): String = id.toString().uppercase()

        private fun seconds(instant: Instant): Double = instant.epochSecond + instant.nano / 1_000_000_000.0

        /**
         * Creates the schema when `user_version` is behind. Safe to call on every open: an up-to-date
         * database is left alone, and one written by a newer release is refused.
         */
        internal fun migrate(connection: SqlConnection, ftsCandidates: List<FtsTable> = FtsTable.preferred) {
            val version = connection.userVersion()
            if (version > SCHEMA_VERSION) {
                throw ChatError(ChatError.Kind.StorageFailed, "Database schema $version is newer than supported schema $SCHEMA_VERSION")
            }
            if (version >= 1) return
            connection.transaction {
                for (statement in SCHEMA_V1) connection.execute(statement)
                createFtsTable(connection, ftsCandidates)
                connection.execute("PRAGMA user_version = 1")
            }
        }

        private fun createFtsTable(connection: SqlConnection, candidates: List<FtsTable>) {
            var lastError: ChatError? = null
            for (candidate in candidates) {
                try {
                    connection.execute(candidate.createSql)
                    return
                } catch (error: ChatError) {
                    lastError = error
                }
            }
            throw lastError ?: ChatError(ChatError.Kind.StorageFailed, "No full-text index available")
        }

        private fun detectDialect(connection: SqlConnection): FtsDialect {
            val sql = connection.query("SELECT sql FROM sqlite_master WHERE name = 'conversations_fts'").firstOrNull()?.string(0)
            return if (sql != null && sql.contains("fts4", ignoreCase = true)) FtsDialect.Fts4 else FtsDialect.Fts5
        }

        private val SCHEMA_V1 = listOf(
            """
            CREATE TABLE IF NOT EXISTS projects (
                id TEXT PRIMARY KEY NOT NULL,
                sort_order INTEGER NOT NULL,
                name TEXT NOT NULL,
                is_pinned INTEGER NOT NULL DEFAULT 0,
                is_archived INTEGER NOT NULL DEFAULT 0,
                created_at REAL NOT NULL,
                updated_at REAL NOT NULL,
                payload_json BLOB NOT NULL
            )
            """.trimIndent(),
            """
            CREATE TABLE IF NOT EXISTS conversations (
                id TEXT PRIMARY KEY NOT NULL,
                project_id TEXT,
                title TEXT NOT NULL,
                is_pinned INTEGER NOT NULL DEFAULT 0,
                is_unread INTEGER NOT NULL DEFAULT 0,
                active_run_id TEXT,
                last_event_sequence INTEGER,
                created_at REAL NOT NULL,
                updated_at REAL NOT NULL,
                payload_json BLOB NOT NULL
            )
            """.trimIndent(),
            "CREATE INDEX IF NOT EXISTS conversations_updated_at ON conversations (updated_at DESC)",
            "CREATE INDEX IF NOT EXISTS conversations_project_id ON conversations (project_id)",
            "CREATE INDEX IF NOT EXISTS conversations_pinned_unread ON conversations (is_pinned, is_unread)",
            "CREATE INDEX IF NOT EXISTS conversations_active_run_id ON conversations (active_run_id) WHERE active_run_id IS NOT NULL",
        )

        /** Title is indexed separately; the body holds every user and assistant message. */
        internal fun searchableText(conversation: ChatConversation): String = conversation.messages
            .filter { it.role == MessageRole.User || it.role == MessageRole.Assistant }
            .map { it.text }
            .filter { it.isNotEmpty() }
            .joinToString("\n")

        /** The FTS5 query iOS builds for [text]; see [FtsQuery]. */
        internal fun ftsQuery(text: String): String? = FtsQuery.build(text, FtsDialect.Fts5)
    }
}
