package dev.openchatui.core

import dev.openchatui.models.ChatConversation
import dev.openchatui.models.ChatError
import dev.openchatui.models.ChatProject
import dev.openchatui.models.OpenChatLog
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

public sealed interface ChatWorkspaceCommand {
    public data class NewSession(val projectId: UUID? = null) : ChatWorkspaceCommand

    public data class SelectSession(val id: UUID) : ChatWorkspaceCommand

    public data object EnterIncognito : ChatWorkspaceCommand

    public data object ExitIncognito : ChatWorkspaceCommand

    public data class TogglePin(val id: UUID) : ChatWorkspaceCommand

    public data class DeleteSession(val id: UUID) : ChatWorkspaceCommand

    public data class MarkUnread(val id: UUID, val unread: Boolean) : ChatWorkspaceCommand

    public data class RenameSession(val id: UUID, val title: String) : ChatWorkspaceCommand

    public data class CreateProject(val name: String, val instructions: String) : ChatWorkspaceCommand

    public data class UpdateProject(val project: ChatProject) : ChatWorkspaceCommand

    public data class ArchiveProject(val id: UUID, val archived: Boolean) : ChatWorkspaceCommand

    public data class AssignProject(val conversationId: UUID, val projectId: UUID?) : ChatWorkspaceCommand

    public data class SearchSessions(val query: String) : ChatWorkspaceCommand

    /** Reloads from the store and re-attaches the active chat's background run. Use when the app returns to the foreground. */
    public data object Refresh : ChatWorkspaceCommand

    /** Opens a saved chat, for example from a push notification tap. */
    public data class OpenConversation(val id: UUID) : ChatWorkspaceCommand
}

/**
 * Headless state for the sidebar and chat switching: conversation list, projects, Incognito, search.
 *
 * Like [ChatSession], all state changes run on [scope]'s dispatcher, which must run one coroutine at a time.
 *
 * @param sessionFactory Builds a session for a conversation, wiring the scope, transport,
 *   capabilities, and store the host app uses.
 */
public class ChatWorkspace(
    private val scope: CoroutineScope,
    private val store: ConversationStore,
    private val sessionFactory: (ChatConversation) -> ChatSession,
) {
    private val conversationsState = MutableStateFlow<List<ChatConversation>>(emptyList())
    public val conversations: StateFlow<List<ChatConversation>> = conversationsState.asStateFlow()

    private val projectsState = MutableStateFlow<List<ChatProject>>(emptyList())
    public val projects: StateFlow<List<ChatProject>> = projectsState.asStateFlow()

    private val selectedState = MutableStateFlow<UUID?>(null)
    public val selectedConversationId: StateFlow<UUID?> = selectedState.asStateFlow()

    private val activeSessionState = MutableStateFlow<ChatSession?>(null)
    public val activeSession: StateFlow<ChatSession?> = activeSessionState.asStateFlow()

    private val incognitoState = MutableStateFlow(false)
    public val isIncognito: StateFlow<Boolean> = incognitoState.asStateFlow()

    private val searchQueryState = MutableStateFlow("")
    public val searchQuery: StateFlow<String> = searchQueryState.asStateFlow()

    private val searchResultsState = MutableStateFlow<List<ChatConversation>>(emptyList())
    public val searchResults: StateFlow<List<ChatConversation>> = searchResultsState.asStateFlow()

    private val errorState = MutableStateFlow<ChatError?>(null)

    /** Show `lastError.value?.userMessage` only. */
    public val lastError: StateFlow<ChatError?> = errorState.asStateFlow()

    private val log = OpenChatLog("ChatWorkspace")
    private val confinement: CoroutineContext = scope.coroutineContext[ContinuationInterceptor] ?: EmptyCoroutineContext

    private var list: List<ChatConversation>
        get() = conversationsState.value
        set(value) {
            conversationsState.value = value
        }

    private val session: ChatSession?
        get() = activeSessionState.value

    // Derived lists

    public val pinnedConversations: List<ChatConversation>
        get() = list.filter { it.isPinned }.sortedByDescending { it.updatedAt }

    public val recentConversations: List<ChatConversation>
        get() = list.filter { !it.isPinned }.sortedByDescending { it.updatedAt }

    public val pinnedProjects: List<ChatProject>
        get() = projectsState.value.filter { it.isPinned && !it.isArchived }

    public val activeProjects: List<ChatProject>
        get() = projectsState.value.filter { !it.isArchived }

    public fun conversationsInProject(projectId: UUID): List<ChatConversation> =
        list.filter { it.projectId == projectId }.sortedByDescending { it.updatedAt }

    // Loading

    public suspend fun load(): Unit = withContext(confinement) {
        try {
            list = store.loadConversations().filter { !it.isIncognito }
            projectsState.value = store.loadProjects()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            fail(error, "Loading history failed")
        }
    }

    /**
     * Reloads conversations and projects from the store, so changes written elsewhere (for example
     * by a server sync) show up, then re-attaches the active chat's background run if it has one.
     *
     * Returns once any re-attached response finishes or the session detaches.
     */
    public suspend fun refresh(): Unit = withContext(confinement) {
        reloadFromStore()
        session?.resumeIfNeeded()
    }

    /**
     * Opens a saved conversation, for example when someone taps a push notification about a
     * finished background run. Leaves Incognito, marks the chat read, and re-attaches its run if needed.
     */
    public suspend fun openConversation(id: UUID): Unit = withContext(confinement) {
        reloadFromStore()
        var target = list.firstOrNull { it.id == id }
        if (target == null) {
            try {
                val loaded = store.loadConversation(id)
                if (loaded != null && !loaded.isIncognito) {
                    replace(loaded)
                    target = loaded
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                fail(error, "Loading conversation failed")
            }
        }
        var conversation = target
        if (conversation == null) {
            log.error("Can't open conversation $id: not in the store")
            return@withContext
        }
        if (incognitoState.value) {
            // The Incognito conversation is discarded, never saved.
            session?.send(ChatSessionCommand.StopGeneration)
            incognitoState.value = false
        }
        if (conversation.isUnread) {
            conversation = conversation.copy(isUnread = false)
            replace(conversation)
            save(conversation)
        }
        val active = session
        if (active != null && active.conversation.value.id == id) {
            active.sync(from = conversation)
            if (active.conversation.value.isUnread) {
                active.updateConversationMetadata { it.copy(isUnread = false) }
            }
        } else {
            activate(conversation)
        }
        selectedState.value = id
        session?.resumeIfNeeded()
    }

    /**
     * Stops listening to the active chat's background run without stopping it on the server.
     * Use when the app moves to the background.
     */
    public suspend fun detachActiveSession() {
        session?.perform(ChatSessionCommand.Detach)
    }

    private suspend fun reloadFromStore() {
        try {
            val loaded = store.loadConversations().filter { !it.isIncognito }
            projectsState.value = store.loadProjects()
            list = loaded
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            fail(error, "Refreshing history failed")
            return
        }
        val active = session
        if (active != null && !active.conversation.value.isIncognito) {
            val live = active.conversation.value
            if (active.isGenerating.value) {
                // The live copy is newer than anything stored.
                if (!live.isEmpty) replace(live)
            } else {
                val stored = list.firstOrNull { it.id == live.id }
                if (stored != null && stored.updatedAt >= live.updatedAt) active.sync(from = stored)
            }
        }
        if (searchQueryState.value.isNotEmpty()) refreshSearchResults()
    }

    // Commands

    public fun send(command: ChatWorkspaceCommand) {
        scope.launch { perform(command) }
    }

    public suspend fun perform(command: ChatWorkspaceCommand): Unit = withContext(confinement) {
        when (command) {
            is ChatWorkspaceCommand.NewSession -> {
                incognitoState.value = false
                activate(ChatConversation(projectId = command.projectId))
                selectedState.value = null
            }

            is ChatWorkspaceCommand.SelectSession -> {
                var conversation = list.firstOrNull { it.id == command.id } ?: return@withContext
                incognitoState.value = false
                if (conversation.isUnread) {
                    conversation = conversation.copy(isUnread = false)
                    replace(conversation)
                    save(conversation)
                }
                activate(conversation)
                selectedState.value = command.id
            }

            ChatWorkspaceCommand.EnterIncognito -> {
                incognitoState.value = true
                selectedState.value = null
                val active = session
                if (active != null && active.conversation.value.isEmpty && !active.isGenerating.value) {
                    active.updateConversationMetadata {
                        it.copy(
                            isIncognito = true,
                            projectId = null,
                            isPinned = false,
                            isUnread = false,
                            previousResponseId = null,
                            activeRunId = null,
                            lastEventSequence = null,
                        )
                    }
                    active.setProjectInstructions(null)
                } else {
                    val carriedDraft = active?.draft?.value.orEmpty()
                    activate(ChatConversation(isIncognito = true))
                    session?.draft?.value = carriedDraft
                }
            }

            ChatWorkspaceCommand.ExitIncognito -> {
                if (!incognitoState.value) return@withContext
                incognitoState.value = false
                selectedState.value = null
                val active = session
                if (active != null && active.conversation.value.isEmpty && !active.isGenerating.value) {
                    active.updateConversationMetadata { it.copy(isIncognito = false) }
                } else {
                    // The Incognito conversation is discarded, never saved.
                    active?.send(ChatSessionCommand.StopGeneration)
                    activate(ChatConversation())
                }
            }

            is ChatWorkspaceCommand.TogglePin -> mutateConversation(command.id) { it.copy(isPinned = !it.isPinned) }

            is ChatWorkspaceCommand.DeleteSession -> {
                list = list.filter { it.id != command.id }
                searchResultsState.value = searchResultsState.value.filter { it.id != command.id }
                try {
                    store.deleteConversation(command.id)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    fail(error, "Deleting conversation failed")
                }
                val active = session
                if (active != null && active.conversation.value.id == command.id) {
                    active.send(ChatSessionCommand.StopGeneration)
                    activate(ChatConversation())
                    selectedState.value = null
                }
            }

            is ChatWorkspaceCommand.MarkUnread -> mutateConversation(command.id) { it.copy(isUnread = command.unread) }

            is ChatWorkspaceCommand.RenameSession -> {
                val trimmed = command.title.trim()
                if (trimmed.isEmpty()) return@withContext
                mutateConversation(command.id) { it.copy(title = trimmed) }
            }

            is ChatWorkspaceCommand.CreateProject -> {
                val trimmed = command.name.trim()
                if (trimmed.isEmpty()) return@withContext
                projectsState.value = projectsState.value + ChatProject(name = trimmed, instructions = command.instructions)
                saveProjects()
            }

            is ChatWorkspaceCommand.UpdateProject -> {
                val projects = projectsState.value
                val index = projects.indexOfFirst { it.id == command.project.id }
                if (index < 0) return@withContext
                val project = command.project.copy(updatedAt = Instant.now())
                projectsState.value = projects.toMutableList().also { it[index] = project }
                saveProjects()
                val active = session
                if (active != null && active.conversation.value.projectId == project.id) {
                    active.setProjectInstructions(project.instructions)
                }
            }

            is ChatWorkspaceCommand.ArchiveProject -> {
                val projects = projectsState.value
                val index = projects.indexOfFirst { it.id == command.id }
                if (index < 0) return@withContext
                val project = projects[index].copy(isArchived = command.archived, updatedAt = Instant.now())
                projectsState.value = projects.toMutableList().also { it[index] = project }
                saveProjects()
            }

            is ChatWorkspaceCommand.AssignProject -> {
                val projectId = command.projectId
                if (projectId != null && projectsState.value.none { it.id == projectId }) return@withContext
                mutateConversation(command.conversationId) { it.copy(projectId = projectId) }
                val active = session
                if (active != null && active.conversation.value.id == command.conversationId) {
                    active.setProjectInstructions(projectInstructions(projectId))
                }
            }

            is ChatWorkspaceCommand.SearchSessions -> {
                searchQueryState.value = command.query
                searchResultsState.value = search(command.query, list)
                refreshSearchResults()
            }

            ChatWorkspaceCommand.Refresh -> refresh()

            is ChatWorkspaceCommand.OpenConversation -> openConversation(command.id)
        }
    }

    // Helpers

    /**
     * Adds the store's matches (full-text search for stores that index it) to the in-memory ones.
     * The in-memory copy of a conversation wins, since it may be newer than the stored one.
     */
    private suspend fun refreshSearchResults() {
        val query = searchQueryState.value
        if (query.isBlank()) {
            searchResultsState.value = emptyList()
            return
        }
        val stored = try {
            store.searchConversations(query)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            log.error("Store search failed; using in-memory results: ${ChatError.wrap(error).diagnosticMessage}")
            return
        }
        // The query may have changed while the store was searching.
        if (query != searchQueryState.value) return
        val merged = search(query, list).toMutableList()
        val seen = merged.mapTo(mutableSetOf()) { it.id }
        for (match in stored) {
            if (match.isIncognito || match.id in seen) continue
            merged.add(list.firstOrNull { it.id == match.id } ?: match)
            seen.add(match.id)
        }
        searchResultsState.value = merged.sortedByDescending { it.updatedAt }
    }

    private fun projectInstructions(projectId: UUID?): String? {
        if (projectId == null) return null
        return projectsState.value.firstOrNull { it.id == projectId }?.instructions
    }

    private fun activate(conversation: ChatConversation) {
        val session = sessionFactory(conversation)
        session.setProjectInstructions(projectInstructions(conversation.projectId))
        session.onConversationChange = { sync(it) }
        activeSessionState.value = session
    }

    /** Mirrors the active session's conversation into the list. Incognito and empty chats stay out. */
    private fun sync(conversation: ChatConversation) {
        if (conversation.isIncognito || conversation.isEmpty) return
        replace(conversation)
        if (session?.conversation?.value?.id == conversation.id && !incognitoState.value) {
            selectedState.value = conversation.id
        }
        val query = searchQueryState.value
        if (query.isNotEmpty()) searchResultsState.value = search(query, list)
    }

    private fun replace(conversation: ChatConversation) {
        val index = list.indexOfFirst { it.id == conversation.id }
        list = if (index >= 0) {
            list.toMutableList().also { it[index] = conversation }
        } else {
            listOf(conversation) + list
        }
    }

    private suspend fun mutateConversation(id: UUID, update: (ChatConversation) -> ChatConversation) {
        val existing = list.firstOrNull { it.id == id } ?: return
        val conversation = update(existing)
        replace(conversation)
        val active = session
        if (active != null && active.conversation.value.id == id) {
            active.updateConversationMetadata(update)
        }
        val query = searchQueryState.value
        if (query.isNotEmpty()) searchResultsState.value = search(query, list)
        save(conversation)
    }

    private suspend fun save(conversation: ChatConversation) {
        if (conversation.isIncognito) return
        try {
            store.save(conversation)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            fail(error, "Saving conversation failed")
        }
    }

    private suspend fun saveProjects() {
        try {
            store.saveProjects(projectsState.value)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            fail(error, "Saving projects failed")
        }
    }

    private fun fail(error: Throwable, context: String) {
        val chatError = ChatError.wrap(error)
        log.error("$context: ${chatError.diagnosticMessage}")
        errorState.value = if (chatError.kind == ChatError.Kind.StorageFailed) {
            chatError
        } else {
            ChatError(ChatError.Kind.StorageFailed, chatError.diagnosticMessage)
        }
    }

    internal companion object {
        fun search(query: String, conversations: List<ChatConversation>): List<ChatConversation> =
            ConversationSearch.matches(query, conversations)
    }
}
