package dev.openchatui.transports

import dev.openchatui.models.ArtifactItem
import dev.openchatui.models.ChatStreamEvent
import dev.openchatui.models.FinishReason
import dev.openchatui.models.ItemStatus
import dev.openchatui.models.JsonValue
import dev.openchatui.models.MessageItem
import dev.openchatui.models.MessagePart
import dev.openchatui.models.MessageRole
import dev.openchatui.models.ReasoningItem
import dev.openchatui.models.ToolCallItem
import dev.openchatui.models.ToolOrigin
import dev.openchatui.models.ToolResultItem
import dev.openchatui.models.arrayValue
import dev.openchatui.models.attachment
import dev.openchatui.models.get
import dev.openchatui.models.intValue
import dev.openchatui.models.newItemId
import dev.openchatui.models.objectValue
import dev.openchatui.models.parseJsonValue
import dev.openchatui.models.serverToolCallIds
import dev.openchatui.models.stringValue
import java.time.Instant
import java.util.Base64
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** Chat Completions wire format: `POST /chat/completions`, the universal fallback. */
public class ChatCompletionsTransport(
    public val baseUrl: String,
    public val auth: AuthProvider,
    public val extraHeaders: Map<String, String> = emptyMap(),
    private val httpClient: HttpClient = UrlConnectionHttpClient(),
) : ChatTransport {
    public constructor(endpoint: ChatEndpoint, httpClient: HttpClient = UrlConnectionHttpClient()) :
        this(endpoint.baseUrl, endpoint.auth, endpoint.extraHeaders, httpClient)

    public val url: String
        get() = baseUrl.appendingEndpointPath("chat/completions")

    override fun stream(request: ChatRequest): Flow<ChatStreamEvent> = chatEvents {
        val httpRequest = WireSupport.makeStreamingRequest(url, requestBody(request), extraHeaders, auth)
        val body = httpClient.checkedStream(httpRequest)
        val parser = ChatCompletionsEventParser()
        body.serverSentEvents().collect { event ->
            for (output in parser.handle(event)) emit(output)
        }
        for (output in parser.finish()) emit(output)
    }

    public companion object {
        public fun requestBody(request: ChatRequest): JsonObject = buildJsonObject {
            put("model", request.model)
            put("messages", JsonArray(messages(request)))
            put("stream", true)
            putJsonObject("stream_options") { put("include_usage", true) }
            if (request.tools.isNotEmpty()) {
                putJsonArray("tools") {
                    for (tool in request.tools) {
                        addJsonObject {
                            put("type", "function")
                            putJsonObject("function") {
                                put("name", tool.name)
                                put("description", tool.description)
                                put("parameters", tool.parameters.jsonValue)
                            }
                        }
                    }
                }
                when (val choice = request.toolChoice) {
                    ToolChoice.Auto -> put("tool_choice", "auto")
                    ToolChoice.None -> put("tool_choice", "none")
                    ToolChoice.Required -> put("tool_choice", "required")
                    is ToolChoice.Function -> putJsonObject("tool_choice") {
                        put("type", "function")
                        putJsonObject("function") { put("name", choice.name) }
                    }
                }
            }
            request.reasoningEffort?.let { put("reasoning_effort", it.rawValue) }
            request.temperature?.let { put("temperature", it) }
            request.maxOutputTokens?.let { put("max_tokens", it) }
        }

        internal fun messages(request: ChatRequest): List<JsonObject> {
            val messages = mutableListOf<MutableMap<String, JsonElement>>()
            request.instructions?.takeIf { it.isNotEmpty() }?.let {
                messages.add(linkedMapOf("role" to JsonPrimitive("system"), "content" to JsonPrimitive(it)))
            }
            // Index of the assistant message that tool calls in the current turn attach to.
            var openAssistant: Int? = null
            val serverCallIds = request.items.serverToolCallIds
            for (item in request.items) {
                when (item) {
                    is MessageItem -> when (item.role) {
                        MessageRole.Assistant -> {
                            messages.add(linkedMapOf("role" to JsonPrimitive("assistant"), "content" to JsonPrimitive(item.text)))
                            openAssistant = messages.lastIndex
                        }
                        MessageRole.User, MessageRole.System, MessageRole.Developer -> {
                            messages.add(linkedMapOf("role" to JsonPrimitive(item.role.rawValue), "content" to userContent(item)))
                            openAssistant = null
                        }
                    }
                    is ToolCallItem -> {
                        if (item.origin.isServerSide) continue
                        val index = openAssistant ?: run {
                            messages.add(linkedMapOf("role" to JsonPrimitive("assistant"), "content" to JsonNull))
                            messages.lastIndex.also { openAssistant = it }
                        }
                        val calls = messages[index]["tool_calls"]?.arrayValue.orEmpty() + buildJsonObject {
                            put("id", item.callId)
                            put("type", "function")
                            putJsonObject("function") {
                                put("name", item.name)
                                put("arguments", item.argumentsJson)
                            }
                        }
                        messages[index]["tool_calls"] = JsonArray(calls)
                        if (messages[index]["content"]?.stringValue == "") messages[index]["content"] = JsonNull
                    }
                    is ToolResultItem -> {
                        if (item.callId in serverCallIds) continue
                        messages.add(
                            linkedMapOf(
                                "role" to JsonPrimitive("tool"),
                                "tool_call_id" to JsonPrimitive(item.callId),
                                "content" to JsonPrimitive(item.output),
                            ),
                        )
                        openAssistant = null
                    }
                    is ReasoningItem, is ArtifactItem -> continue
                }
            }
            // Drop assistant turns that ended up with neither text nor tool calls, such as a cancelled reply.
            return messages.filter { message ->
                if (message["role"]?.stringValue != "assistant") return@filter true
                message["tool_calls"] != null || !(message["content"]?.stringValue ?: "").isEmpty()
            }.map(::JsonObject)
        }

        internal fun userContent(message: MessageItem): JsonElement {
            val hasAttachments = message.parts.any { it.attachment != null }
            if (!hasAttachments) return JsonPrimitive(message.text)
            val parts = message.parts.mapNotNull { part ->
                when (part) {
                    is MessagePart.Text -> buildJsonObject {
                        put("type", "text")
                        put("text", part.text)
                    }
                    is MessagePart.Image -> (part.attachment.dataUrl ?: part.attachment.url)?.let { url ->
                        buildJsonObject {
                            put("type", "image_url")
                            putJsonObject("image_url") { put("url", url) }
                        }
                    }
                    is MessagePart.File -> {
                        val dataUrl = part.attachment.dataUrl
                        if (dataUrl == null) {
                            WireSupport.log.info("Skipping file attachment without inline data for Chat Completions")
                            null
                        } else {
                            buildJsonObject {
                                put("type", "file")
                                putJsonObject("file") {
                                    put("filename", part.attachment.filename)
                                    put("file_data", dataUrl)
                                }
                            }
                        }
                    }
                    is MessagePart.Audio -> part.attachment.data?.let { data ->
                        val mime = part.attachment.mimeType
                        val format = if (mime.contains("mpeg") || mime.contains("mp3")) "mp3" else "wav"
                        buildJsonObject {
                            put("type", "input_audio")
                            putJsonObject("input_audio") {
                                put("data", Base64.getEncoder().encodeToString(data))
                                put("format", format)
                            }
                        }
                    }
                    is MessagePart.Citation -> null
                }
            }
            return JsonArray(parts)
        }
    }
}

/** Splits inline `<think>...</think>` reasoning out of streamed content, even when a tag is split across chunks. */
public class ThinkTagSplitter {
    public sealed interface Segment {
        public data class Text(val text: String) : Segment
        public data class Reasoning(val text: String) : Segment
    }

    public var isInsideThink: Boolean = false
        private set
    private var pending = ""
    private var trimLeadingText = false

    public fun feed(chunk: String): List<Segment> {
        var buffer = pending + chunk
        pending = ""
        val segments = mutableListOf<Segment>()
        while (buffer.isNotEmpty()) {
            val tag = if (isInsideThink) CLOSE_TAG else OPEN_TAG
            val range = buffer.indexOf(tag)
            if (range >= 0) {
                emit(buffer.substring(0, range), segments)
                isInsideThink = !isInsideThink
                if (!isInsideThink) trimLeadingText = true
                buffer = buffer.substring(range + tag.length)
            } else {
                val held = partialTagSuffixLength(buffer, tag)
                emit(buffer.dropLast(held), segments)
                pending = buffer.takeLast(held)
                buffer = ""
            }
        }
        return segments
    }

    /** Flushes any held-back partial tag as ordinary content. */
    public fun finish(): List<Segment> {
        val segments = mutableListOf<Segment>()
        emit(pending, segments)
        pending = ""
        return segments
    }

    private fun emit(text: String, segments: MutableList<Segment>) {
        if (text.isEmpty()) return
        if (isInsideThink) {
            append(Segment.Reasoning(text), segments)
        } else {
            var visible = text
            if (trimLeadingText) {
                visible = visible.trimStart()
                if (visible.isEmpty()) return
                trimLeadingText = false
            }
            append(Segment.Text(visible), segments)
        }
    }

    private fun append(segment: Segment, segments: MutableList<Segment>) {
        val last = segments.lastOrNull()
        when {
            last is Segment.Text && segment is Segment.Text -> segments[segments.lastIndex] = Segment.Text(last.text + segment.text)
            last is Segment.Reasoning && segment is Segment.Reasoning ->
                segments[segments.lastIndex] = Segment.Reasoning(last.text + segment.text)
            else -> segments.add(segment)
        }
    }

    internal companion object {
        const val OPEN_TAG = "<think>"
        const val CLOSE_TAG = "</think>"

        fun partialTagSuffixLength(buffer: String, tag: String): Int {
            val limit = minOf(tag.length - 1, buffer.length)
            for (length in limit downTo 1) {
                if (buffer.endsWith(tag.substring(0, length))) return length
            }
            return 0
        }
    }
}

/** Turns Chat Completions SSE chunks into canonical [ChatStreamEvent]s. Not thread-safe; use one per stream. */
public class ChatCompletionsEventParser(
    public val messageId: String = "msg_${newItemId()}",
    public val reasoningId: String = "rs_${newItemId()}",
) {
    private class PendingToolCall(
        var itemId: String = "",
        var callId: String = "",
        var name: String = "",
        var arguments: String = "",
        var started: Boolean = false,
        var completed: Boolean = false,
    )

    public var responseId: String? = null
        private set

    private var started = false
    private var finished = false
    private val splitter = ThinkTagSplitter()
    private var reasoningText = ""
    private var reasoningStartedAt: Instant? = null
    private val toolCalls = sortedMapOf<Int, PendingToolCall>()
    private var finishReason: FinishReason? = null

    public fun handle(event: SseEvent): List<ChatStreamEvent> {
        if (finished || event.isDone) return emptyList()
        val json = parseJsonValue(event.data)
        if (json == null) {
            WireSupport.log.error("Ignoring malformed Chat Completions chunk: ${event.data.take(200)}")
            return emptyList()
        }
        if (json["error"] != null) {
            finished = true
            throw ProviderErrorMapping.error(json)
        }
        val events = mutableListOf<ChatStreamEvent>()
        if (!started) {
            started = true
            responseId = json["id"]?.stringValue
            events.add(ChatStreamEvent.ResponseStarted(responseId, json["model"]?.stringValue))
        }
        val choice = json["choices"]?.get(0)
        if (choice != null) {
            val delta = choice["delta"] ?: choice["message"]
            val reasoning = delta?.get("reasoning_content")?.stringValue ?: delta?.get("reasoning")?.stringValue
            if (!reasoning.isNullOrEmpty()) events.add(appendReasoning(reasoning))
            val content = delta?.get("content")?.stringValue
            if (!content.isNullOrEmpty()) {
                for (segment in splitter.feed(content)) events.add(streamEvent(segment))
            }
            delta?.get("tool_calls")?.arrayValue?.forEachIndexed { position, call ->
                events.addAll(handleToolCallDelta(call, position))
            }
            choice["finish_reason"]?.stringValue?.let { reason ->
                finishReason = FinishReason.fromProvider(reason)
                events.addAll(completeToolCalls())
            }
        }
        val usage = json["usage"]
        if (usage?.objectValue != null) {
            events.add(
                ChatStreamEvent.Usage(
                    WireSupport.usage(
                        input = usage["prompt_tokens"],
                        output = usage["completion_tokens"],
                        cached = usage["prompt_tokens_details"]?.get("cached_tokens"),
                        reasoning = usage["completion_tokens_details"]?.get("reasoning_tokens"),
                    ),
                ),
            )
        }
        return events
    }

    /** Call when the byte stream ends: flushes held text, completes reasoning and tool calls, then `Completed`. */
    public fun finish(): List<ChatStreamEvent> {
        if (finished) return emptyList()
        finished = true
        val events = splitter.finish().map(::streamEvent).toMutableList()
        if (reasoningText.isNotEmpty()) {
            events.add(
                ChatStreamEvent.ReasoningCompleted(
                    ReasoningItem(
                        id = reasoningId,
                        content = reasoningText,
                        status = ItemStatus.Completed,
                        startedAt = reasoningStartedAt ?: Instant.now(),
                        completedAt = Instant.now(),
                    ),
                ),
            )
        }
        events.addAll(completeToolCalls())
        var reason = finishReason ?: FinishReason.Stop
        if (toolCalls.isNotEmpty() && (reason == FinishReason.Stop || reason == FinishReason.Unknown)) {
            reason = FinishReason.ToolCalls
        }
        events.add(ChatStreamEvent.Completed(responseId, reason))
        return events
    }

    private fun streamEvent(segment: ThinkTagSplitter.Segment): ChatStreamEvent = when (segment) {
        is ThinkTagSplitter.Segment.Text -> ChatStreamEvent.TextDelta(messageId, segment.text)
        is ThinkTagSplitter.Segment.Reasoning -> appendReasoning(segment.text)
    }

    private fun appendReasoning(text: String): ChatStreamEvent {
        if (reasoningStartedAt == null) reasoningStartedAt = Instant.now()
        reasoningText += text
        return ChatStreamEvent.ReasoningTextDelta(reasoningId, text)
    }

    private fun generatedCallId(index: Int): String = "call_${index}_${newItemId().take(8)}"

    private fun handleToolCallDelta(call: JsonValue, fallbackIndex: Int): List<ChatStreamEvent> {
        val index = call["index"]?.intValue ?: fallbackIndex
        val pending = toolCalls.getOrPut(index) { PendingToolCall() }
        if (pending.completed) return emptyList()
        val id = call["id"]?.stringValue
        if (!id.isNullOrEmpty() && pending.callId.isEmpty()) pending.callId = id
        if (!pending.started) {
            call["function"]?.get("name")?.stringValue?.let { pending.name += it }
        }
        val events = mutableListOf<ChatStreamEvent>()
        if (!pending.started && pending.name.isNotEmpty()) {
            if (pending.callId.isEmpty()) pending.callId = generatedCallId(index)
            pending.itemId = "fc_${pending.callId}"
            pending.started = true
            events.add(ChatStreamEvent.ToolCallStarted(pending.itemId, pending.callId, pending.name))
            if (pending.arguments.isNotEmpty()) {
                events.add(ChatStreamEvent.ToolCallArgumentsDelta(pending.itemId, pending.arguments))
            }
        }
        val arguments = call["function"]?.get("arguments")?.stringValue
        if (!arguments.isNullOrEmpty()) {
            pending.arguments += arguments
            if (pending.started) events.add(ChatStreamEvent.ToolCallArgumentsDelta(pending.itemId, arguments))
        }
        return events
    }

    private fun completeToolCalls(): List<ChatStreamEvent> {
        val events = mutableListOf<ChatStreamEvent>()
        for ((index, pending) in toolCalls) {
            if (pending.completed) continue
            pending.completed = true
            if (!pending.started) {
                if (pending.callId.isEmpty()) pending.callId = generatedCallId(index)
                pending.itemId = "fc_${pending.callId}"
                pending.started = true
                events.add(ChatStreamEvent.ToolCallStarted(pending.itemId, pending.callId, pending.name))
            }
            events.add(
                ChatStreamEvent.ToolCallCompleted(
                    ToolCallItem(
                        id = pending.itemId,
                        callId = pending.callId,
                        name = pending.name,
                        argumentsJson = pending.arguments.ifEmpty { "{}" },
                        origin = ToolOrigin.Client,
                        status = ItemStatus.Completed,
                    ),
                ),
            )
        }
        return events
    }
}
