package dev.openchatui.transports

import dev.openchatui.models.ChatStreamEvent
import dev.openchatui.models.FinishReason
import dev.openchatui.models.JsonValue
import dev.openchatui.models.ToolCallItem
import dev.openchatui.models.ToolResultItem
import dev.openchatui.models.get
import dev.openchatui.models.parseJsonValue
import dev.openchatui.models.stringValue
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.toList

internal object TransportTestSupport {
    const val BASE_URL = "https://api.example.com/v1"

    suspend fun collect(flow: Flow<ChatStreamEvent>): List<ChatStreamEvent> = flow.toList()

    /** Splits data into fixed-size chunks to simulate arbitrary network boundaries. */
    fun chunks(data: ByteArray, size: Int): List<ByteArray> {
        if (size <= 0) return listOf(data)
        return (data.indices step size).map { start -> data.copyOfRange(start, minOf(start + size, data.size)) }
    }

    /** SSE body with one `data:` event per JSON payload. */
    fun sse(payloads: List<String>, eventNames: Boolean = false, done: Boolean = false): String = buildString {
        for (payload in payloads) {
            if (eventNames) {
                parseJsonValue(payload)?.get("type")?.stringValue?.let { append("event: ").append(it).append('\n') }
            }
            append("data: ").append(payload).append("\n\n")
        }
        if (done) append("data: [DONE]\n\n")
    }

    fun text(events: List<ChatStreamEvent>): String =
        events.filterIsInstance<ChatStreamEvent.TextDelta>().joinToString("") { it.delta }

    fun reasoningText(events: List<ChatStreamEvent>): String = events.mapNotNull { event ->
        when (event) {
            is ChatStreamEvent.ReasoningTextDelta -> event.delta
            is ChatStreamEvent.ReasoningSummaryDelta -> event.delta
            else -> null
        }
    }.joinToString("")

    fun completedCalls(events: List<ChatStreamEvent>): List<ToolCallItem> =
        events.filterIsInstance<ChatStreamEvent.ToolCallCompleted>().map { it.item }

    fun toolResults(events: List<ChatStreamEvent>): List<ToolResultItem> =
        events.filterIsInstance<ChatStreamEvent.ToolResult>().map { it.item }

    fun finishReason(events: List<ChatStreamEvent>): FinishReason? =
        events.filterIsInstance<ChatStreamEvent.Completed>().lastOrNull()?.finishReason

    /** Parses a JSON literal for structural comparison with request bodies. */
    fun json(text: String): JsonValue = requireNotNull(parseJsonValue(text)) { "Invalid JSON literal: $text" }
}
