package dev.openchatui.ui.conversation

import dev.openchatui.models.ArtifactItem
import dev.openchatui.models.ChatItem
import dev.openchatui.models.ItemStatus
import dev.openchatui.models.MessageItem
import dev.openchatui.models.MessageRole
import dev.openchatui.models.ReasoningItem
import dev.openchatui.models.ToolApprovalState
import dev.openchatui.models.ToolCallItem
import dev.openchatui.models.ToolResultItem
import dev.openchatui.models.stringValue
import kotlinx.serialization.json.JsonObject

/** One tool call in a step group, with its result once it arrives. */
public data class ToolStep(val call: ToolCallItem, val result: ToolResultItem? = null) {
    public val id: String get() = call.id
    public val isRunning: Boolean get() = result == null
    public val failed: Boolean get() = result?.isError ?: false
}

/** A row in the message thread. The layout is pure so it can be tested without rendering. */
public sealed interface ThreadRow {
    public data class UserMessage(val message: MessageItem) : ThreadRow
    public data class Reasoning(val reasoning: ReasoningItem) : ThreadRow
    public data class ToolSteps(val groupId: String, val steps: List<ToolStep>) : ThreadRow
    public data class Approval(val call: ToolCallItem) : ThreadRow
    public data class Declined(val call: ToolCallItem) : ThreadRow
    public data class ToolResult(val result: ToolResultItem, val capabilityId: String) : ThreadRow
    public data class Artifact(val artifact: ArtifactItem) : ThreadRow
    public data class AssistantMessage(val message: MessageItem, val showsActions: Boolean, val isFirstReply: Boolean) : ThreadRow

    /** Shown while a reply is starting and nothing visible has streamed yet. */
    public data object PendingReply : ThreadRow

    public val id: String
        get() = when (this) {
            is UserMessage -> message.id
            is Reasoning -> reasoning.id
            is ToolSteps -> groupId
            is Approval -> "approval-" + call.id
            is Declined -> "declined-" + call.id
            is ToolResult -> result.id
            is Artifact -> artifact.id
            is AssistantMessage -> message.id
            PendingReply -> "pending-reply"
        }

    /** The conversation item to scroll to for this row. */
    public val itemId: String?
        get() = when (this) {
            is UserMessage -> message.id
            is AssistantMessage -> message.id
            is Reasoning -> reasoning.id
            is Approval -> call.id
            is Declined -> call.id
            is ToolResult -> result.id
            is Artifact -> artifact.id
            is ToolSteps -> steps.firstOrNull()?.call?.id
            PendingReply -> null
        }
}

public object ThreadLayout {
    /**
     * Groups conversation items into thread rows.
     *
     * - Consecutive tool calls that ran (or are running) collapse into one step group.
     * - Pending calls become approval cards; declined or blocked calls become "Didn't run" rows.
     * - Tool results render on their own only when [rendersToolResult] returns `true` for the
     *   owning capability; otherwise they live inside the step group.
     * - Empty completed reasoning is hidden; empty in-progress reasoning shows as "Thinking...".
     * - Only the last completed assistant message of each turn gets the action bar.
     */
    public fun rows(
        items: List<ChatItem>,
        isGenerating: Boolean,
        rendersToolResult: (String) -> Boolean = { false },
    ): List<ThreadRow> {
        val resultsByCallId = mutableMapOf<String, ToolResultItem>()
        val callsByCallId = mutableMapOf<String, ToolCallItem>()
        for (item in items) {
            if (item is ToolResultItem) resultsByCallId[item.callId] = item
            if (item is ToolCallItem) callsByCallId[item.callId] = item
        }

        val rows = mutableListOf<ThreadRow>()
        val pendingSteps = mutableListOf<ToolStep>()
        var hasAssistantReply = false

        fun flushSteps() {
            val first = pendingSteps.firstOrNull() ?: return
            rows.add(ThreadRow.ToolSteps("steps-" + first.call.id, pendingSteps.toList()))
            pendingSteps.clear()
        }

        for (item in items) {
            when (item) {
                is MessageItem -> when (item.role) {
                    MessageRole.User -> {
                        flushSteps()
                        rows.add(ThreadRow.UserMessage(item))
                    }
                    MessageRole.Assistant -> {
                        val hasContent = item.text.isNotBlank() || item.attachments.isNotEmpty()
                        if (!hasContent) continue
                        flushSteps()
                        rows.add(ThreadRow.AssistantMessage(item, showsActions = false, isFirstReply = !hasAssistantReply))
                        hasAssistantReply = true
                    }
                    MessageRole.System, MessageRole.Developer -> continue
                }
                is ReasoningItem -> {
                    if (!item.hasVisibleContent && item.status != ItemStatus.InProgress) continue
                    flushSteps()
                    rows.add(ThreadRow.Reasoning(item))
                }
                is ToolCallItem -> when (item.approval) {
                    ToolApprovalState.Pending -> {
                        flushSteps()
                        rows.add(ThreadRow.Approval(item))
                    }
                    ToolApprovalState.Declined, ToolApprovalState.Blocked -> {
                        flushSteps()
                        rows.add(ThreadRow.Declined(item))
                    }
                    ToolApprovalState.NotRequired, ToolApprovalState.AllowedOnce, ToolApprovalState.AllowedAlways ->
                        pendingSteps.add(ToolStep(item, resultsByCallId[item.callId]))
                }
                is ToolResultItem -> {
                    if (item.isError) continue
                    val capabilityId = callsByCallId[item.callId]?.capabilityId ?: continue
                    if (!rendersToolResult(capabilityId)) continue
                    flushSteps()
                    rows.add(ThreadRow.ToolResult(item, capabilityId))
                }
                is ArtifactItem -> {
                    flushSteps()
                    rows.add(ThreadRow.Artifact(item))
                }
            }
        }
        flushSteps()

        markActionRows(rows, isGenerating)

        if (isGenerating && needsPendingIndicator(rows.lastOrNull())) rows.add(ThreadRow.PendingReply)
        return rows
    }

    private fun markActionRows(rows: MutableList<ThreadRow>, isGenerating: Boolean) {
        var lastAssistantIndex: Int? = null
        fun close(isFinalTurn: Boolean) {
            val index = lastAssistantIndex
            lastAssistantIndex = null
            if (index == null) return
            val row = rows[index] as? ThreadRow.AssistantMessage ?: return
            if (row.message.status == ItemStatus.InProgress || (isFinalTurn && isGenerating)) return
            rows[index] = row.copy(showsActions = true)
        }
        for (index in rows.indices) {
            when (rows[index]) {
                is ThreadRow.UserMessage -> close(isFinalTurn = false)
                is ThreadRow.AssistantMessage -> lastAssistantIndex = index
                else -> Unit
            }
        }
        close(isFinalTurn = true)
    }

    private fun needsPendingIndicator(row: ThreadRow?): Boolean = when (row) {
        is ThreadRow.AssistantMessage -> row.message.status != ItemStatus.InProgress
        is ThreadRow.Reasoning -> row.reasoning.status != ItemStatus.InProgress
        is ThreadRow.Approval, ThreadRow.PendingReply -> false
        is ThreadRow.ToolSteps -> row.steps.none { it.isRunning }
        else -> true
    }
}

/** Plain-language titles for tool rows. */
public object ToolStepFormatter {
    /** `create_reminder`, `createReminder`, and `create-reminder` all become "Create reminder". */
    public fun humanize(toolName: String): String {
        val words = mutableListOf<String>()
        val current = StringBuilder()
        for (character in toolName) {
            if (character == '_' || character == '-' || character == '.' || character == ' ') {
                if (current.isNotEmpty()) {
                    words.add(current.toString())
                    current.clear()
                }
            } else if (character.isUpperCase() && current.isNotEmpty() && current.last().isLowerCase()) {
                words.add(current.toString())
                current.clear()
                current.append(character)
            } else {
                current.append(character)
            }
        }
        if (current.isNotEmpty()) words.add(current.toString())
        if (words.isEmpty()) return "Tool"
        val sentence = words.joinToString(" ") { it.lowercase() }
        return sentence.take(1).uppercase() + sentence.drop(1)
    }

    /** The capability's name for the tool, else the humanized tool name. */
    public fun toolTitle(call: ToolCallItem): String {
        val title = call.displayTitle?.trim()
        if (!title.isNullOrEmpty()) return title
        return humanize(call.name)
    }

    public fun title(call: ToolCallItem): String {
        val summary = call.approvalSummary?.trim()
        if (!summary.isNullOrEmpty()) return summary
        return humanize(call.name)
    }

    /** Argument keys that name what a call acts on, most specific first. */
    internal val targetArgumentKeys: List<String> = listOf("title", "name", "recipient", "query")

    /** What the call acts on, such as a reminder's title, or the humanized tool name when no argument names a target. */
    public fun targetSummary(call: ToolCallItem): String {
        val arguments = call.arguments as? JsonObject
        if (arguments != null) {
            for (key in targetArgumentKeys) {
                val value = arguments[key]?.stringValue?.trim()
                if (!value.isNullOrEmpty()) return value
            }
        }
        return humanize(call.name)
    }

    /** "Create reminder" for one step, "3 steps" for several. */
    public fun groupTitle(steps: List<ToolStep>): String {
        if (steps.size == 1 || steps.isEmpty()) return steps.firstOrNull()?.let { toolTitle(it.call) } ?: "Steps"
        return "${steps.size} steps"
    }

    public fun declinedTitle(call: ToolCallItem): String = "Didn't run: " + title(call)

    public fun declinedDetail(call: ToolCallItem): String =
        if (call.approval == ToolApprovalState.Blocked) "This tool is turned off" else "This request was declined"

    /** The argument value as plain text for the approval card's details. */
    public fun displayValue(value: dev.openchatui.models.JsonValue): String = when (value) {
        is kotlinx.serialization.json.JsonNull -> "None"
        is kotlinx.serialization.json.JsonPrimitive -> when {
            value.isString -> value.content
            value.content == "true" -> "Yes"
            value.content == "false" -> "No"
            else -> {
                val number = value.content.toDoubleOrNull()
                if (number != null && Math.rint(number) == number && kotlin.math.abs(number) < 1e15) number.toLong().toString() else value.content
            }
        }
        is kotlinx.serialization.json.JsonArray -> value.joinToString(", ") { displayValue(it) }
        is JsonObject -> value.keys.sorted().joinToString(", ") { "${humanize(it)}: ${displayValue(value.getValue(it))}" }
    }

    /** Sorted, humanized argument rows for the approval card's details. */
    public fun argumentRows(call: ToolCallItem): List<Pair<String, String>> {
        val arguments = call.arguments as? JsonObject ?: return emptyList()
        return arguments.keys.sorted().mapNotNull { key -> arguments[key]?.let { humanize(key) to displayValue(it) } }
    }
}
