package dev.openchatui.models

import java.time.Instant
import java.util.UUID
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
public data class ChatConversation(
    @Serializable(with = UuidSerializer::class)
    val id: UUID = UUID.randomUUID(),
    val title: String = UNTITLED,
    val items: List<ChatItem> = emptyList(),
    @Serializable(with = InstantSerializer::class)
    val createdAt: Instant = Instant.now(),
    @Serializable(with = InstantSerializer::class)
    val updatedAt: Instant = createdAt,
    @SerialName("projectID")
    @Serializable(with = UuidSerializer::class)
    val projectId: UUID? = null,
    val isPinned: Boolean = false,
    val isUnread: Boolean = false,
    /** Incognito conversations are never written to a persistent store. */
    val isIncognito: Boolean = false,
    @SerialName("modelID")
    val modelId: String? = null,
    val reasoningEffort: ReasoningEffort? = null,
    /** Last provider response ID, used only with stateful history. */
    @SerialName("previousResponseID")
    val previousResponseId: String? = null,
    /**
     * Server-side background run still producing this conversation's latest response.
     * Set while a resumable run is in flight so the app can re-attach after a relaunch.
     */
    @SerialName("activeRunID")
    val activeRunId: String? = null,
    /** Last stream event sequence number applied from [activeRunId], used to resume without duplicates. */
    val lastEventSequence: Int? = null,
) {
    public val messages: List<MessageItem>
        get() = items.mapNotNull { it.message }

    public val isEmpty: Boolean
        get() = items.isEmpty()

    public companion object {
        public const val UNTITLED: String = "New chat"

        /** A short title derived from the first user message. */
        public fun suggestedTitle(text: String, maxLength: Int = 48): String {
            val collapsed = text.split(WHITESPACE).filter { it.isNotEmpty() }.joinToString(" ")
            if (collapsed.isEmpty()) return UNTITLED
            if (collapsed.codePointCount(0, collapsed.length) <= maxLength) return collapsed
            val prefix = collapsed.substring(0, collapsed.offsetByCodePoints(0, maxLength))
            val lastSpace = prefix.lastIndexOf(' ')
            if (lastSpace >= 0 && prefix.codePointCount(0, lastSpace) > maxLength / 2) {
                return prefix.substring(0, lastSpace) + "…"
            }
            return "$prefix…"
        }

        private val WHITESPACE = Regex("\\s+")
    }
}

@Serializable
public data class ChatProject(
    @Serializable(with = UuidSerializer::class)
    val id: UUID = UUID.randomUUID(),
    val name: String,
    /** Instructions prepended to every conversation in the project. */
    val instructions: String = "",
    val isPinned: Boolean = false,
    val isArchived: Boolean = false,
    @Serializable(with = InstantSerializer::class)
    val createdAt: Instant = Instant.now(),
    @Serializable(with = InstantSerializer::class)
    val updatedAt: Instant = createdAt,
)
