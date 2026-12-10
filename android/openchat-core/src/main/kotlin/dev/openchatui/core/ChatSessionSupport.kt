package dev.openchatui.core

import dev.openchatui.models.ApprovalDecision
import dev.openchatui.models.ChatAttachment
import dev.openchatui.models.ChatSkill
import dev.openchatui.models.MessageFeedback
import dev.openchatui.models.MessageRole
import dev.openchatui.models.ReasoningEffort
import dev.openchatui.models.jsonObjectOf
import dev.openchatui.models.jsonOf
import dev.openchatui.models.jsonString
import dev.openchatui.transports.HistoryMode

public data class ChatSessionConfiguration(
    val model: String,
    /** The host app's system prompt. */
    val baseInstructions: String? = null,
    val projectInstructions: String? = null,
    val skills: List<ChatSkill> = emptyList(),
    val reasoningEffort: ReasoningEffort? = null,
    val historyMode: HistoryMode = HistoryMode.Stateless,
    /** Upper bound on consecutive tool rounds in one turn, so a confused model can't loop forever. */
    val maxToolIterations: Int = 8,
    /**
     * Runs responses as server-side background runs when the transport is a `ResumableChatTransport`.
     * The run's ID is saved with the conversation, so leaving the app or relaunching it can re-attach.
     * Incognito chats never use background runs.
     */
    val backgroundRuns: Boolean = false,
) {
    /** Base instructions, project instructions, and enabled skills, separated by blank lines. */
    public val combinedInstructions: String?
        get() {
            val pieces = listOf(baseInstructions, projectInstructions) + skills.filter { it.isEnabled }.map { it.instructions }
            val text = pieces
                .mapNotNull { it?.trim() }
                .filter { it.isNotEmpty() }
                .joinToString("\n\n")
            return text.ifEmpty { null }
        }
}

public sealed interface ChatSessionCommand {
    public data class SendMessage(val text: String, val attachments: List<ChatAttachment> = emptyList()) : ChatSessionCommand

    public data object StopGeneration : ChatSessionCommand

    /** Drops everything after the last user message and asks again. */
    public data object Regenerate : ChatSessionCommand

    public data class ResolveApproval(val callId: String, val decision: ApprovalDecision) : ChatSessionCommand

    public data class SetFeedback(val messageId: String, val feedback: MessageFeedback?) : ChatSessionCommand

    /** Changes an artifact's title. Blank titles and unknown IDs are ignored. */
    public data class RenameArtifact(val id: String, val title: String) : ChatSessionCommand

    public data class SetModel(val model: String) : ChatSessionCommand

    public data class SetReasoningEffort(val effort: ReasoningEffort?) : ChatSessionCommand

    /** Replaces a user message's text, drops everything after it, and asks again. */
    public data class EditAndResend(val messageId: String, val text: String) : ChatSessionCommand

    /** Turns a configured skill on or off for the rest of the session. Unknown IDs are ignored. */
    public data class SetSkillEnabled(val id: String, val enabled: Boolean) : ChatSessionCommand

    public data object DismissError : ChatSessionCommand

    /**
     * Lets a background run keep going on the server while this device stops listening, for example
     * when the app moves to the background. Nothing is marked stopped; [ResumeIfNeeded] picks it up later.
     */
    public data object Detach : ChatSessionCommand

    /** Re-attaches to a background run that is still in progress, if there is one. */
    public data object ResumeIfNeeded : ChatSessionCommand
}

public data class SessionSearchMatch(
    val itemId: String,
    val role: MessageRole,
    /** Text around the first match, with ellipses where it was cut. */
    val snippet: String,
    val matchCount: Int,
) {
    public val id: String
        get() = itemId
}

public data class OutlineEntry(
    val id: String,
    /** Item to scroll to. */
    val itemId: String,
    val title: String,
    val kind: Kind,
) {
    public sealed interface Kind {
        /** A user prompt that starts a turn. */
        public data object Turn : Kind

        /** A heading inside an assistant response. */
        public data class Heading(val level: Int) : Kind
    }
}

/** Outputs sent back to the model when a tool doesn't run. Written for the model, not for people. */
internal object ToolRefusal {
    fun declined(toolName: String): String = refusal(
        "declined",
        "The person declined the $toolName tool call. Don't call it again unless they ask. Continue without it.",
    )

    fun blocked(toolName: String): String =
        refusal("blocked", "The $toolName tool is turned off for this chat. Continue without it.")

    fun unknown(toolName: String): String = refusal("unknown_tool", "No tool named $toolName is available.")

    fun failed(toolName: String): String = refusal("tool_failed", "The $toolName tool couldn't finish.")

    fun stopped(toolName: String): String =
        refusal("stopped", "The person stopped the response before the $toolName tool ran.")

    private fun refusal(error: String, message: String): String =
        jsonObjectOf("error" to jsonOf(error), "message" to jsonOf(message)).jsonString()
}
