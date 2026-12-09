package dev.openchatui.transports

import dev.openchatui.models.ChatError
import dev.openchatui.models.ChatStreamEvent
import dev.openchatui.models.FinishReason
import dev.openchatui.models.ReasoningItem
import dev.openchatui.models.ToolCallItem
import dev.openchatui.models.newItemId
import kotlin.time.Duration
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector

/**
 * Deterministic transport for tests, previews, and the harness app. Needs no network or API key.
 *
 * Each call to [stream] consumes the next scripted step. When the script runs out, the
 * transport replies with [fallbackText].
 */
public class MockTransport(
    steps: List<Step> = emptyList(),
    private val eventDelay: Duration = Duration.ZERO,
    public val fallbackText: String = "This is a sample response.",
) : ChatTransport {
    public sealed interface Step {
        /** Emits the events, then finishes. */
        public data class Events(val events: List<ChatStreamEvent>) : Step

        /** Emits the events, then fails with the error. */
        public data class EventsThenFailure(val events: List<ChatStreamEvent>, val error: ChatError) : Step

        /** Emits the events, then waits until the collector cancels. Used to test Stop. */
        public data class Stall(val events: List<ChatStreamEvent>) : Step
    }

    /** A transport scripted with the replies for a harness scenario. */
    public constructor(scenario: MockScenario, eventDelay: Duration = Duration.ZERO) :
        this(scenario.replySteps, eventDelay)

    private val lock = Any()
    private val steps = ArrayDeque(steps)
    private val recorded = mutableListOf<ChatRequest>()

    /** Requests received so far, in order. */
    public val requests: List<ChatRequest>
        get() = synchronized(lock) { recorded.toList() }

    public val remainingSteps: Int
        get() = synchronized(lock) { steps.size }

    public fun enqueue(step: Step) {
        synchronized(lock) { steps.addLast(step) }
    }

    override fun stream(request: ChatRequest): Flow<ChatStreamEvent> {
        val step = synchronized(lock) {
            recorded.add(request)
            steps.removeFirstOrNull() ?: Step.Events(textReply(fallbackText))
        }
        val delay = eventDelay
        return chatEvents {
            when (step) {
                is Step.Events -> emitScripted(step.events, delay)
                is Step.EventsThenFailure -> {
                    emitScripted(step.events, delay)
                    throw step.error
                }
                is Step.Stall -> {
                    emitScripted(step.events, delay)
                    awaitCancellation()
                }
            }
        }
    }

    public companion object {
        private suspend fun FlowCollector<ChatStreamEvent>.emitScripted(events: List<ChatStreamEvent>, eventDelay: Duration) {
            for (event in events) {
                if (eventDelay > Duration.ZERO) delay(eventDelay)
                emit(event)
            }
        }

        private fun shortId(): String = newItemId().take(8)

        /** A complete text reply streamed word by word. */
        public fun textReply(text: String, itemId: String = "msg_${shortId()}", responseId: String? = null): List<ChatStreamEvent> =
            buildList {
                add(ChatStreamEvent.ResponseStarted(responseId, "mock"))
                chunked(text).forEach { add(ChatStreamEvent.TextDelta(itemId, it)) }
                add(ChatStreamEvent.Completed(responseId, FinishReason.Stop))
            }

        /** A reply that first reasons, then answers. */
        public fun reasoningReply(summary: String, text: String, encryptedContent: String? = null): List<ChatStreamEvent> {
            val reasoningId = "rs_${shortId()}"
            val messageId = "msg_${shortId()}"
            return buildList {
                add(ChatStreamEvent.ResponseStarted(null, "mock"))
                chunked(summary).forEach { add(ChatStreamEvent.ReasoningSummaryDelta(reasoningId, it)) }
                add(ChatStreamEvent.ReasoningCompleted(ReasoningItem(id = reasoningId, summary = listOf(summary), encryptedContent = encryptedContent)))
                chunked(text).forEach { add(ChatStreamEvent.TextDelta(messageId, it)) }
                add(ChatStreamEvent.Completed(null, FinishReason.Stop))
            }
        }

        /** A turn that ends with one or more client tool calls, given as `name to argumentsJson`. */
        public fun toolCallReply(calls: List<Pair<String, String>>, preamble: String? = null): List<ChatStreamEvent> = buildList {
            add(ChatStreamEvent.ResponseStarted(null, "mock"))
            if (preamble != null) {
                val messageId = "msg_${shortId()}"
                chunked(preamble).forEach { add(ChatStreamEvent.TextDelta(messageId, it)) }
            }
            for ((name, arguments) in calls) {
                val itemId = "fc_${shortId()}"
                val callId = "call_${shortId()}"
                add(ChatStreamEvent.ToolCallStarted(itemId, callId, name))
                add(ChatStreamEvent.ToolCallArgumentsDelta(itemId, arguments))
                add(ChatStreamEvent.ToolCallCompleted(ToolCallItem(id = itemId, callId = callId, name = name, argumentsJson = arguments)))
            }
            add(ChatStreamEvent.Completed(null, FinishReason.ToolCalls))
        }

        /** Splits text into word-sized deltas, keeping whitespace attached so joining restores the input. */
        public fun chunked(text: String): List<String> {
            val chunks = mutableListOf<String>()
            val current = StringBuilder()
            for (character in text) {
                current.append(character)
                if (character == ' ' || character == '\n') {
                    chunks.add(current.toString())
                    current.setLength(0)
                }
            }
            if (current.isNotEmpty()) chunks.add(current.toString())
            return chunks
        }
    }
}
