package dev.openchatui.transports

import dev.openchatui.models.ApprovalDecision
import dev.openchatui.models.ChatError
import dev.openchatui.models.ChatItem
import dev.openchatui.models.ChatStreamEvent
import dev.openchatui.models.ChatToolDefinition
import dev.openchatui.models.ReasoningEffort
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
public enum class HistoryMode {
    /** The client sends the full item history every turn. Switching providers never breaks. */
    @SerialName("stateless") Stateless,

    /** The client sends only new items plus `previous_response_id`. Open Responses only. */
    @SerialName("statefulPreviousResponseID") StatefulPreviousResponseId,
}

@Serializable
public enum class WireFormat {
    @SerialName("openResponses") OpenResponses,
    @SerialName("chatCompletions") ChatCompletions,

    /** Tries Open Responses first and falls back to Chat Completions only on HTTP 404 or 405. */
    @SerialName("auto") Auto,
}

public sealed interface ToolChoice {
    public data object Auto : ToolChoice
    public data object None : ToolChoice
    public data object Required : ToolChoice
    public data class Function(val name: String) : ToolChoice
}

public data class ChatRequest(
    val model: String,
    /** Conversation history in order. In stateful mode, only the items after [previousResponseId]. */
    val items: List<ChatItem>,
    /** System-level instructions (system prompt, project instructions, enabled skills). */
    val instructions: String? = null,
    val tools: List<ChatToolDefinition> = emptyList(),
    val toolChoice: ToolChoice = ToolChoice.Auto,
    val reasoningEffort: ReasoningEffort? = null,
    val historyMode: HistoryMode = HistoryMode.Stateless,
    val previousResponseId: String? = null,
    val temperature: Double? = null,
    val maxOutputTokens: Int? = null,
    /** Whether the provider may store the response. Defaults to `false` for stateless privacy. */
    val store: Boolean = false,
    /**
     * Runs the response as a server-side background run that keeps going if the app disconnects.
     * Requires the provider to store the response, so transports that support it also send `store: true`.
     */
    val background: Boolean = false,
    val metadata: Map<String, String> = emptyMap(),
)

/**
 * Streams one model response. Cancelling the collecting coroutine cancels the network request.
 *
 * Streams fail by throwing a [ChatError]; they never surface raw transport errors.
 */
public interface ChatTransport {
    public fun stream(request: ChatRequest): Flow<ChatStreamEvent>
}

/**
 * A transport whose responses can run in the background on the server and be re-attached later,
 * for example after the app was suspended or the process was restarted.
 *
 * `runId` is the provider's response ID, delivered as [ChatStreamEvent.ResponseStarted].
 */
public interface ResumableChatTransport : ChatTransport {
    /** Streams the run's events again. With [afterSequence], only events after that sequence number arrive. */
    public fun resume(runId: String, afterSequence: Int?): Flow<ChatStreamEvent>

    /** Asks the server to stop the run. */
    public suspend fun cancel(runId: String)

    /** Forwards a decision about a tool call that waits for approval on the server. */
    public suspend fun resolveApproval(runId: String, callId: String, decision: ApprovalDecision) {
        throw ChatError(
            ChatError.Kind.UnsupportedEndpoint,
            "This transport can't forward approvals for server-side tool calls",
        )
    }
}

/**
 * Builds a cold event stream whose failures are always [ChatError]s.
 *
 * Coroutine cancellation passes through untouched so structured concurrency keeps working.
 */
public fun chatEvents(body: suspend FlowCollector<ChatStreamEvent>.() -> Unit): Flow<ChatStreamEvent> =
    flow(body).catch { error ->
        if (error is CancellationException) throw error
        throw ChatError.wrap(error)
    }
