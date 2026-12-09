package dev.openchatui.core

import dev.openchatui.models.ChatConversation
import dev.openchatui.models.ChatError
import dev.openchatui.models.ChatProject
import dev.openchatui.models.OpenChatJson
import dev.openchatui.models.OpenChatLog
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.Normalizer
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer

/**
 * Persists conversations and projects.
 *
 * Every implementation must refuse to persist Incognito conversations: [save] silently
 * ignores a conversation whose `isIncognito` is `true`.
 */
public interface ConversationStore {
    public suspend fun loadConversations(): List<ChatConversation>

    /**
     * One conversation, or `null` if it doesn't exist. Never returns an Incognito conversation.
     *
     * Default: loads everything and picks one. Stores with an index should override it.
     */
    public suspend fun loadConversation(id: UUID): ChatConversation? =
        loadConversations().firstOrNull { it.id == id && !it.isIncognito }

    /**
     * Conversations whose title or message text matches [query], newest first.
     *
     * Default: case- and diacritic-insensitive substring search over everything loaded.
     */
    public suspend fun searchConversations(query: String): List<ChatConversation> {
        if (query.isBlank()) return emptyList()
        return ConversationSearch.matches(query, loadConversations().filter { !it.isIncognito })
    }

    public suspend fun save(conversation: ChatConversation)
    public suspend fun deleteConversation(id: UUID)
    public suspend fun loadProjects(): List<ChatProject>
    public suspend fun saveProjects(projects: List<ChatProject>)
}

/** In-memory conversation search shared by the workspace and the default store implementation. */
public object ConversationSearch {
    private val combiningMarks = Regex("\\p{M}+")

    /** Lowercased with accents removed, so "Résumé" and "RESUME" compare equal. */
    public fun fold(text: String): String =
        combiningMarks.replace(Normalizer.normalize(text, Normalizer.Form.NFD), "").lowercase(Locale.ROOT)

    public fun matches(query: String, conversations: List<ChatConversation>): List<ChatConversation> {
        val needle = fold(query.trim())
        if (needle.isEmpty()) return emptyList()
        return conversations
            .filter { conversation ->
                fold(conversation.title).contains(needle) || conversation.messages.any { fold(it.text).contains(needle) }
            }
            .sortedByDescending { it.updatedAt }
    }
}

/** Keeps everything in memory. Useful for previews, tests, and apps without history. */
public class InMemoryConversationStore(
    conversations: List<ChatConversation> = emptyList(),
    projects: List<ChatProject> = emptyList(),
) : ConversationStore {
    private val mutex = Mutex()
    private val conversations = LinkedHashMap<UUID, ChatConversation>()
    private var projects: List<ChatProject> = projects

    init {
        for (conversation in conversations) {
            if (!conversation.isIncognito) this.conversations[conversation.id] = conversation
        }
    }

    override suspend fun loadConversations(): List<ChatConversation> = mutex.withLock {
        conversations.values.sortedByDescending { it.updatedAt }
    }

    override suspend fun save(conversation: ChatConversation) {
        if (conversation.isIncognito) return
        mutex.withLock { conversations[conversation.id] = conversation }
    }

    override suspend fun deleteConversation(id: UUID) {
        mutex.withLock { conversations.remove(id) }
    }

    override suspend fun loadProjects(): List<ChatProject> = mutex.withLock { projects }

    override suspend fun saveProjects(projects: List<ChatProject>) {
        mutex.withLock { this.projects = projects.toList() }
    }
}

/**
 * Stores one JSON file per conversation plus `projects.json` in a directory.
 *
 * Writes go to a temporary file that is synced and then atomically renamed over the target, so a
 * crash never leaves a half-written file. Files that can't be decoded are skipped and logged, so
 * one corrupt file never hides the rest of the history.
 */
public class JsonFileConversationStore(public val directory: File) : ConversationStore {
    private val mutex = Mutex()
    private val log = OpenChatLog("ConversationStore")
    private val projectsFile: File get() = File(directory, "projects.json")

    private fun conversationFile(id: UUID): File = File(directory, "conversation-${id.toString().uppercase()}.json")

    private fun ensureDirectory() {
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw ChatError(ChatError.Kind.StorageFailed, "Couldn't create ${directory.path}")
        }
    }

    override suspend fun loadConversations(): List<ChatConversation> = io {
        if (!directory.exists()) return@io emptyList()
        val files = directory.listFiles() ?: throw ChatError(ChatError.Kind.StorageFailed, "Couldn't list ${directory.path}")
        val conversations = mutableListOf<ChatConversation>()
        for (file in files) {
            if (!file.name.startsWith("conversation-") || file.extension != "json") continue
            try {
                val conversation = OpenChatJson.decodeFromString(ChatConversation.serializer(), file.readText())
                if (!conversation.isIncognito) conversations.add(conversation)
            } catch (error: SerializationException) {
                log.error("Skipping unreadable conversation file ${file.name}: $error")
            } catch (error: IllegalArgumentException) {
                log.error("Skipping unreadable conversation file ${file.name}: $error")
            } catch (error: IOException) {
                log.error("Skipping unreadable conversation file ${file.name}: $error")
            }
        }
        conversations.sortedByDescending { it.updatedAt }
    }

    override suspend fun save(conversation: ChatConversation) {
        if (conversation.isIncognito) return
        io {
            ensureDirectory()
            val text = OpenChatJson.encodeToString(ChatConversation.serializer(), conversation)
            writeAtomically(conversationFile(conversation.id), text, "conversation ${conversation.id}")
        }
    }

    override suspend fun deleteConversation(id: UUID): Unit = io {
        val file = conversationFile(id)
        if (file.exists() && !file.delete()) {
            throw ChatError(ChatError.Kind.StorageFailed, "Couldn't delete conversation $id")
        }
    }

    override suspend fun loadProjects(): List<ChatProject> = io {
        val file = projectsFile
        if (!file.exists()) return@io emptyList()
        try {
            OpenChatJson.decodeFromString(ListSerializer(ChatProject.serializer()), file.readText())
        } catch (error: SerializationException) {
            log.error("Skipping unreadable projects file: $error")
            emptyList()
        } catch (error: IllegalArgumentException) {
            log.error("Skipping unreadable projects file: $error")
            emptyList()
        } catch (error: IOException) {
            log.error("Skipping unreadable projects file: $error")
            emptyList()
        }
    }

    override suspend fun saveProjects(projects: List<ChatProject>): Unit = io {
        ensureDirectory()
        val text = OpenChatJson.encodeToString(ListSerializer(ChatProject.serializer()), projects)
        writeAtomically(projectsFile, text, "projects")
    }

    private suspend fun <T> io(block: () -> T): T = mutex.withLock { withContext(Dispatchers.IO) { block() } }

    private fun writeAtomically(target: File, text: String, what: String) {
        val temporary = File(directory, ".${target.name}.${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(temporary).use { stream ->
                stream.write(text.toByteArray(Charsets.UTF_8))
                stream.fd.sync()
            }
            try {
                Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (error: IOException) {
            temporary.delete()
            throw ChatError(ChatError.Kind.StorageFailed, "Couldn't save $what: $error", cause = error)
        }
    }

    public companion object {
        /** Default location inside the app's private files directory, for example `context.filesDir`. */
        public fun defaultDirectory(filesDir: File): File = File(filesDir, "OpenChatUI/Conversations")
    }
}
