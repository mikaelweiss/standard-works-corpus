package dev.openchatui.ui.conversation

import dev.openchatui.core.ConversationSearch
import dev.openchatui.core.MarkdownBlock
import dev.openchatui.core.MarkdownBlockParser
import dev.openchatui.core.MarkdownInlineParser
import dev.openchatui.core.MarkdownListItem
import dev.openchatui.core.SessionSearchMatch
import dev.openchatui.models.ChatConversation
import dev.openchatui.models.ChatSkill
import dev.openchatui.models.MessageRole

/**
 * Cycles through find-in-session matches. Each message can hold several matches; the position
 * steps through every individual match and wraps at both ends.
 */
public data class FindInSessionState(
    val matches: List<SessionSearchMatch> = emptyList(),
    /** Zero-based index across all individual matches. */
    val position: Int = 0,
) {
    public val total: Int
        get() = matches.sumOf { maxOf(it.matchCount, 0) }

    /** Replaces the matches and returns to the first one. */
    public fun updated(matches: List<SessionSearchMatch>): FindInSessionState = FindInSessionState(matches, 0)

    public fun next(): FindInSessionState = if (total == 0) this else copy(position = (position + 1) % total)

    public fun previous(): FindInSessionState = if (total == 0) this else copy(position = (position - 1 + total) % total)

    /** The message holding the current match. */
    public val currentItemId: String?
        get() {
            var remaining = position
            for (match in matches) {
                if (match.matchCount <= 0) continue
                if (remaining < match.matchCount) return match.itemId
                remaining -= match.matchCount
            }
            return null
        }

    /** "2 of 5", or "No results" once a query has no matches. */
    public val label: String
        get() = if (total == 0) "No results" else "${position + 1} of $total"
}

/**
 * Whether the workspace bottom bar shows under the composer of an embedded chat.
 *
 * It shows only on an empty chat, or any Incognito chat (so the way out stays in view), and only
 * while the composer is idle: no draft, no attachments, no open drawer, not focused, and not finding.
 */
public object ShellBottomBarRules {
    /** The navigation bar shows in every chat while the composer is idle, and hides the moment the person starts composing. */
    public fun showsBottomBar(
        hasBottomBar: Boolean,
        draft: String,
        hasDraftAttachments: Boolean,
        isDrawerOpen: Boolean,
        isComposerFocused: Boolean,
        isFindActive: Boolean,
        isVoiceModeActive: Boolean = false,
    ): Boolean {
        if (!hasBottomBar || isVoiceModeActive) return false
        return draft.isEmpty() && !hasDraftAttachments && !isDrawerOpen && !isComposerFocused && !isFindActive
    }
}

/** Markdown flattened to readable plain text for copying and Read Aloud. */
public object MarkdownPlainText {
    public fun from(markdown: String): String = MarkdownBlockParser().parse(markdown).joinToString("\n\n") { plain(it) }

    private fun inline(text: String): String = MarkdownInlineParser.plainText(MarkdownInlineParser().parse(text))

    private fun plain(block: MarkdownBlock): String = when (block) {
        is MarkdownBlock.Heading -> inline(block.text)
        is MarkdownBlock.Paragraph -> inline(block.text)
        is MarkdownBlock.UnorderedList -> block.items.joinToString("\n") { "• " + listItem(it) }
        is MarkdownBlock.OrderedList -> block.items.withIndex().joinToString("\n") { (offset, item) -> "${block.start + offset}. " + listItem(item) }
        is MarkdownBlock.Table -> (listOf(block.header) + block.rows).joinToString("\n") { row -> row.joinToString("\t") { inline(it) } }
        is MarkdownBlock.CodeBlock -> block.code
        is MarkdownBlock.Blockquote -> block.blocks.joinToString("\n") { plain(it) }
        is MarkdownBlock.DisplayMath -> block.latex
        MarkdownBlock.ThematicBreak -> ""
    }

    private fun listItem(item: MarkdownListItem): String {
        val children = item.children.map { plain(it) }.filter { it.isNotEmpty() }
        return (listOf(inline(item.text)) + children).joinToString("\n")
    }
}

/** Plain-text transcript for sharing a conversation. */
public object SessionTranscript {
    public fun text(conversation: ChatConversation, assistantName: String): String {
        val lines = mutableListOf(conversation.title)
        for (message in conversation.messages) {
            when (message.role) {
                MessageRole.User -> lines.add("You:\n" + message.text)
                MessageRole.Assistant -> lines.add("$assistantName:\n" + MarkdownPlainText.from(message.text))
                MessageRole.System, MessageRole.Developer -> Unit
            }
        }
        return lines.joinToString("\n\n")
    }
}

/** Find-in-session highlight ranges: case- and accent-insensitive, matching `ChatSession.search`. */
public object HighlightRanges {
    /** UTF-16 ranges in [text] that match [query]. Empty for a blank query. */
    public fun find(text: String, query: String): List<IntRange> {
        val needle = ConversationSearch.fold(query.trim())
        if (needle.isEmpty() || text.isEmpty()) return emptyList()
        val folded = StringBuilder()
        val starts = ArrayList<Int>()
        val ends = ArrayList<Int>()
        var index = 0
        while (index < text.length) {
            val next = text.offsetByCodePoints(index, 1)
            for (character in ConversationSearch.fold(text.substring(index, next))) {
                folded.append(character)
                starts.add(index)
                ends.add(next)
            }
            index = next
        }
        val ranges = mutableListOf<IntRange>()
        var searchStart = 0
        while (searchStart < folded.length) {
            val found = folded.indexOf(needle, searchStart)
            if (found < 0) break
            ranges.add(starts[found] until ends[found + needle.length - 1])
            searchStart = found + needle.length
        }
        return ranges
    }
}

/** `"Deep Research"` becomes `"/deep-research"`. */
public fun ChatSkill.slug(): String {
    val words = name.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
    return "/" + if (words.isEmpty()) id else words.joinToString("-")
}

/** Matches skills by slug, name, or description, for search and "/" suggestions. */
public object SkillMatcher {
    public fun matches(query: String, skills: List<ChatSkill>): List<ChatSkill> {
        val needle = query.trim().trim('/')
        if (needle.isEmpty()) return skills
        return skills.filter {
            it.slug().contains(needle, ignoreCase = true) || it.name.contains(needle, ignoreCase = true) || it.summary.contains(needle, ignoreCase = true)
        }
    }

    /** The "/query" being typed at the end of a draft, if any, without the slash. */
    public fun slashQuery(draft: String): String? {
        val token = draft.split(" ").last()
        if (!token.startsWith("/") || token.contains("\n")) return null
        return token.drop(1)
    }
}
