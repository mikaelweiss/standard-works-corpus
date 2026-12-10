package dev.openchatui.transports

import dev.openchatui.models.ArtifactItem
import dev.openchatui.models.ChatError
import dev.openchatui.models.ChatItem
import dev.openchatui.models.ChatStreamEvent
import dev.openchatui.models.Citation
import dev.openchatui.models.FinishReason
import dev.openchatui.models.ItemStatus
import dev.openchatui.models.JsonValue
import dev.openchatui.models.MessageItem
import dev.openchatui.models.MessagePart
import dev.openchatui.models.MessageRole
import dev.openchatui.models.ReasoningEffort
import dev.openchatui.models.ReasoningItem
import dev.openchatui.models.ToolApprovalState
import dev.openchatui.models.ToolCallItem
import dev.openchatui.models.ToolOrigin
import dev.openchatui.models.ToolResultItem
import dev.openchatui.models.arrayValue
import dev.openchatui.models.get
import dev.openchatui.models.intValue
import dev.openchatui.models.jsonString
import dev.openchatui.models.newItemId
import dev.openchatui.models.objectValue
import dev.openchatui.models.parseJsonValue
import dev.openchatui.models.serverToolCallIds
import dev.openchatui.models.stringValue
import java.net.URI
import java.net.URISyntaxException
import java.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Open Responses wire format: `POST /responses` with semantic SSE events.
 *
 * Background runs ([ChatRequest.background]) can be re-attached with [resume]
 * (`GET /responses/{id}?stream=true`) and stopped with [cancel] (`POST /responses/{id}/cancel`).
 */
public class OpenResponsesTransport(
    public val baseUrl: String,
    public val auth: AuthProvider,
    public val extraHeaders: Map<String, String> = emptyMap(),
    private val httpClient: HttpClient = UrlConnectionHttpClient(),
) : ResumableChatTransport {
    public constructor(endpoint: ChatEndpoint, httpClient: HttpClient = UrlConnectionHttpClient()) :
        this(endpoint.baseUrl, endpoint.auth, endpoint.extraHeaders, httpClient)

    public val url: String
        get() = baseUrl.appendingEndpointPath("responses")

    override fun stream(request: ChatRequest): Flow<ChatStreamEvent> = chatEvents {
        val httpRequest = WireSupport.makeStreamingRequest(url, requestBody(request), extraHeaders, auth)
        val body = httpClient.checkedStream(httpRequest)
        val parser = OpenResponsesEventParser()
        body.serverSentEvents().collect { event ->
            for (output in parser.handle(event)) emit(output)
        }
        for (output in parser.finish()) emit(output)
    }

    override fun resume(runId: String, afterSequence: Int?): Flow<ChatStreamEvent> = chatEvents {
        val url = resumeUrl(baseUrl, runId, afterSequence)
        val httpRequest = auth.authorize(
            HttpRequest(url, "GET").withHeader("Accept", "text/event-stream").withHeaders(extraHeaders),
            AuthScheme.Bearer,
        )
        val body = httpClient.checkedStream(httpRequest)
        val parser = OpenResponsesEventParser(skippingThrough = afterSequence)
        body.serverSentEvents().collect { event ->
            for (output in parser.handle(event)) emit(output)
        }
        for (output in parser.finish()) emit(output)
    }

    override suspend fun cancel(runId: String) {
        val httpRequest = auth.authorize(
            HttpRequest(runUrl(baseUrl, runId, "cancel"), "POST")
                .withHeader("Accept", "application/json")
                .withHeaders(extraHeaders),
            AuthScheme.Bearer,
        )
        httpClient.checkedData(httpRequest)
    }

    public companion object {
        private const val RUN_ID_ALLOWED = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_~"

        /** Percent-encodes everything but unreserved ASCII, so an ID can never add path segments, `..`, or a query. */
        private fun encodeRunId(runId: String): String = buildString {
            for (byte in runId.toByteArray(Charsets.UTF_8)) {
                val char = (byte.toInt() and 0xFF).toChar()
                if (char in RUN_ID_ALLOWED) {
                    append(char)
                } else {
                    append('%').append("%02X".format(byte.toInt() and 0xFF))
                }
            }
        }

        /** `{baseUrl}/responses/{runId}` plus an optional action segment such as `cancel`. */
        internal fun runUrl(baseUrl: String, runId: String, action: String? = null): String {
            if (runId.isEmpty()) throw ChatError(ChatError.Kind.InvalidRequest, "Invalid background run ID")
            val responses = baseUrl.appendingEndpointPath("responses")
            try {
                URI(responses)
            } catch (error: URISyntaxException) {
                throw ChatError(ChatError.Kind.InvalidRequest, "Couldn't build the URL for a background run: $error")
            }
            val path = StringBuilder(responses)
            if (!responses.endsWith("/")) path.append('/')
            path.append(encodeRunId(runId))
            if (action != null) path.append('/').append(action)
            return path.toString()
        }

        /** `{baseUrl}/responses/{runId}?stream=true[&starting_after=N]`. */
        internal fun resumeUrl(baseUrl: String, runId: String, afterSequence: Int?): String {
            val query = StringBuilder("stream=true")
            if (afterSequence != null) query.append("&starting_after=").append(afterSequence)
            return runUrl(baseUrl, runId) + "?" + query
        }

        public fun requestBody(request: ChatRequest): JsonObject {
            // Background runs only work with stored responses.
            val store = request.store || request.background
            return buildJsonObject {
                put("model", request.model)
                put("input", JsonArray(inputItems(request.items)))
                put("stream", true)
                put("store", store)
                if (request.background) put("background", true)
                request.instructions?.takeIf { it.isNotEmpty() }?.let { put("instructions", it) }
                if (request.tools.isNotEmpty()) {
                    putJsonArray("tools") {
                        for (tool in request.tools) {
                            addJsonObject {
                                put("type", "function")
                                put("name", tool.name)
                                put("description", tool.description)
                                put("parameters", tool.parameters.jsonValue)
                                put("strict", tool.strict)
                            }
                        }
                    }
                    put("tool_choice", toolChoice(request.toolChoice))
                }
                request.reasoningEffort?.let { effort ->
                    putJsonObject("reasoning") {
                        put("effort", effort.rawValue)
                        if (effort != ReasoningEffort.None) put("summary", "auto")
                    }
                }
                when (request.historyMode) {
                    HistoryMode.Stateless ->
                        if (!store) putJsonArray("include") { add("reasoning.encrypted_content") }
                    HistoryMode.StatefulPreviousResponseId ->
                        request.previousResponseId?.let { put("previous_response_id", it) }
                }
                request.temperature?.let { put("temperature", it) }
                request.maxOutputTokens?.let { put("max_output_tokens", it) }
                if (request.metadata.isNotEmpty()) {
                    put("metadata", JsonObject(request.metadata.mapValues { JsonPrimitive(it.value) }))
                }
            }
        }

        internal fun toolChoice(choice: ToolChoice): JsonElement = when (choice) {
            ToolChoice.Auto -> JsonPrimitive("auto")
            ToolChoice.None -> JsonPrimitive("none")
            ToolChoice.Required -> JsonPrimitive("required")
            is ToolChoice.Function -> buildJsonObject {
                put("type", "function")
                put("name", choice.name)
            }
        }

        internal fun inputItems(items: List<ChatItem>): List<JsonElement> {
            // Server-side calls and their outputs live on the server, so neither is sent back.
            val serverCallIds = items.serverToolCallIds
            return items.mapNotNull { item ->
                when (item) {
                    is MessageItem -> messageItem(item)
                    is ReasoningItem -> item.providerItem ?: item.encryptedContent?.let { encrypted ->
                        buildJsonObject {
                            put("type", "reasoning")
                            put("id", item.id)
                            putJsonArray("summary") {
                                for (text in item.summary) {
                                    addJsonObject {
                                        put("type", "summary_text")
                                        put("text", text)
                                    }
                                }
                            }
                            put("encrypted_content", encrypted)
                        }
                    }
                    is ToolCallItem -> if (item.origin.isServerSide) {
                        null
                    } else {
                        buildJsonObject {
                            put("type", "function_call")
                            put("call_id", item.callId)
                            put("name", item.name)
                            put("arguments", item.argumentsJson)
                        }
                    }
                    is ToolResultItem -> if (item.callId in serverCallIds) {
                        null
                    } else {
                        buildJsonObject {
                            put("type", "function_call_output")
                            put("call_id", item.callId)
                            put("output", item.output)
                        }
                    }
                    is ArtifactItem -> null
                }
            }
        }

        internal fun messageItem(message: MessageItem): JsonElement? = when (message.role) {
            MessageRole.Assistant -> {
                val text = message.text
                if (text.isEmpty()) {
                    null
                } else {
                    buildJsonObject {
                        put("type", "message")
                        put("role", "assistant")
                        putJsonArray("content") {
                            addJsonObject {
                                put("type", "output_text")
                                put("text", text)
                            }
                        }
                    }
                }
            }
            MessageRole.User, MessageRole.System, MessageRole.Developer -> {
                val content = inputContent(message)
                if (content.isEmpty()) {
                    null
                } else {
                    buildJsonObject {
                        put("type", "message")
                        put("role", message.role.rawValue)
                        put("content", JsonArray(content))
                    }
                }
            }
        }

        internal fun inputContent(message: MessageItem): List<JsonElement> = message.parts.mapNotNull { part ->
            when (part) {
                is MessagePart.Text -> buildJsonObject {
                    put("type", "input_text")
                    put("text", part.text)
                }
                is MessagePart.Image -> (part.attachment.dataUrl ?: part.attachment.url)?.let { url ->
                    buildJsonObject {
                        put("type", "input_image")
                        put("image_url", url)
                    }
                }
                is MessagePart.File -> {
                    val attachment = part.attachment
                    val dataUrl = attachment.dataUrl
                    val url = attachment.url
                    when {
                        dataUrl != null -> buildJsonObject {
                            put("type", "input_file")
                            put("filename", attachment.filename)
                            put("file_data", dataUrl)
                        }
                        url != null -> buildJsonObject {
                            put("type", "input_file")
                            put("file_url", url)
                        }
                        else -> null
                    }
                }
                is MessagePart.Audio -> {
                    WireSupport.log.info("Skipping audio attachment: Open Responses input does not accept audio parts")
                    null
                }
                is MessagePart.Citation -> null
            }
        }
    }
}

/** Turns Open Responses SSE events into canonical [ChatStreamEvent]s. Not thread-safe; use one per stream. */
public class OpenResponsesEventParser(
    /**
     * Ignores events whose `sequence_number` is at or below this value, for resuming a background run
     * even when the server replays from the start.
     */
    skippingThrough: Int? = null,
) {
    public var responseId: String? = null
        private set
    private var started = false
    private var finished = false
    private var sawFunctionCall = false
    private val startedToolItems = mutableSetOf<String>()
    private var lastSequence: Int? = skippingThrough

    public fun handle(event: SseEvent): List<ChatStreamEvent> {
        if (event.isDone || finished) return emptyList()
        val json = parseJsonValue(event.data)
        if (json == null) {
            WireSupport.log.error("Ignoring malformed Open Responses event: ${event.data.take(200)}")
            return emptyList()
        }
        val sequence = json["sequence_number"]?.intValue
        val last = lastSequence
        if (sequence != null && last != null && sequence <= last) return emptyList()
        val events = events(json, event.event).toMutableList()
        if (sequence != null) {
            lastSequence = sequence
            // Reported after the event's content, so a stored sequence never skips unapplied output.
            events.add(ChatStreamEvent.Sequence(sequence))
        }
        return events
    }

    private fun events(json: JsonValue, fallbackType: String?): List<ChatStreamEvent> {
        val type = json["type"]?.stringValue ?: fallbackType ?: ""
        return when (type) {
            "response.created", "response.queued", "response.in_progress" -> startIfNeeded(json["response"])
            "response.output_item.added" -> {
                val item = json["item"]
                if (item == null || item["type"]?.stringValue != "function_call") emptyList() else startToolCall(item)
            }
            "response.output_text.delta" -> delta(json) { id, delta -> ChatStreamEvent.TextDelta(id, delta) }
            "response.reasoning_summary_text.delta" ->
                delta(json) { id, delta -> ChatStreamEvent.ReasoningSummaryDelta(id, delta) }
            "response.reasoning_text.delta" -> delta(json) { id, delta -> ChatStreamEvent.ReasoningTextDelta(id, delta) }
            "response.function_call_arguments.delta" ->
                delta(json) { id, delta -> ChatStreamEvent.ToolCallArgumentsDelta(id, delta) }
            "response.output_item.done" -> json["item"]?.let(::completeItem) ?: emptyList()
            "response.output_text.annotation.added" -> citation(json)
            "response.completed" ->
                complete(json["response"], if (sawFunctionCall) FinishReason.ToolCalls else FinishReason.Stop)
            "response.incomplete" -> {
                val response = json["response"]
                val filtered = response?.get("incomplete_details")?.get("reason")?.stringValue == "content_filter"
                complete(response, if (filtered) FinishReason.ContentFilter else FinishReason.Length)
            }
            "response.cancelled" -> complete(json["response"], FinishReason.Cancelled)
            "response.failed" -> {
                finished = true
                throw ProviderErrorMapping.error(json["response"]?.get("error") ?: json)
            }
            "error" -> {
                finished = true
                throw ProviderErrorMapping.error(json)
            }
            else -> emptyList()
        }
    }

    private inline fun delta(json: JsonValue, make: (String, String) -> ChatStreamEvent): List<ChatStreamEvent> {
        val itemId = json["item_id"]?.stringValue ?: return emptyList()
        val delta = json["delta"]?.stringValue ?: return emptyList()
        return listOf(make(itemId, delta))
    }

    private fun citation(json: JsonValue): List<ChatStreamEvent> {
        val itemId = json["item_id"]?.stringValue ?: return emptyList()
        val annotation = json["annotation"] ?: return emptyList()
        if (annotation["type"]?.stringValue != "url_citation") return emptyList()
        val url = annotation["url"]?.stringValue?.takeIf(::isValidUrl)
        val title = annotation["title"]?.stringValue ?: url?.let(::hostOf) ?: "Source"
        val start = annotation["start_index"]?.intValue
        val end = annotation["end_index"]?.intValue
        val id = "$itemId-${start ?: 0}-${url ?: title}"
        return listOf(ChatStreamEvent.Citation(itemId, Citation(id = id, title = title, url = url, startIndex = start, endIndex = end)))
    }

    /** Call when the byte stream ends. Emits `Completed` if the server never sent a terminal event. */
    public fun finish(): List<ChatStreamEvent> {
        if (finished) return emptyList()
        finished = true
        return listOf(ChatStreamEvent.Completed(responseId, if (sawFunctionCall) FinishReason.ToolCalls else FinishReason.Stop))
    }

    private fun startIfNeeded(response: JsonValue?): List<ChatStreamEvent> {
        response?.get("id")?.stringValue?.let { responseId = it }
        if (started) return emptyList()
        started = true
        return listOf(ChatStreamEvent.ResponseStarted(responseId, response?.get("model")?.stringValue))
    }

    private fun startToolCall(item: JsonValue): List<ChatStreamEvent> {
        val callId = item["call_id"]?.stringValue ?: item["id"]?.stringValue ?: newItemId()
        val itemId = item["id"]?.stringValue ?: callId
        if (!startedToolItems.add(itemId)) return emptyList()
        sawFunctionCall = true
        return listOf(ChatStreamEvent.ToolCallStarted(itemId, callId, item["name"]?.stringValue ?: ""))
    }

    private fun completeItem(item: JsonValue): List<ChatStreamEvent> = when (item["type"]?.stringValue) {
        "reasoning" -> {
            val summary = item["summary"]?.arrayValue?.mapNotNull { it["text"]?.stringValue } ?: emptyList()
            val content = item["content"]?.arrayValue?.mapNotNull { it["text"]?.stringValue }?.joinToString("") ?: ""
            listOf(
                ChatStreamEvent.ReasoningCompleted(
                    ReasoningItem(
                        id = item["id"]?.stringValue ?: newItemId(),
                        summary = summary,
                        content = content,
                        encryptedContent = item["encrypted_content"]?.stringValue,
                        providerItem = item,
                        status = ItemStatus.Completed,
                        completedAt = Instant.now(),
                    ),
                ),
            )
        }
        "function_call" -> {
            val events = startToolCall(item).toMutableList()
            val callId = item["call_id"]?.stringValue ?: item["id"]?.stringValue ?: newItemId()
            val call = ToolCallItem(
                id = item["id"]?.stringValue ?: callId,
                callId = callId,
                name = item["name"]?.stringValue ?: "",
                argumentsJson = item["arguments"]?.stringValue ?: "{}",
                origin = ToolOrigin.Client,
                status = ItemStatus.Completed,
            )
            events.add(ChatStreamEvent.ToolCallCompleted(call))
            events
        }
        "function_call_output" -> {
            // A function the server ran itself; the result answers the call so the client never runs it.
            val callId = item["call_id"]?.stringValue
            if (callId == null) {
                emptyList()
            } else {
                listOf(
                    ChatStreamEvent.ToolResult(
                        ToolResultItem(
                            id = item["id"]?.stringValue ?: "${callId}_output",
                            callId = callId,
                            name = item["name"]?.stringValue ?: "",
                            output = text(item["output"]) ?: "",
                        ),
                    ),
                )
            }
        }
        "mcp_call" -> {
            val id = item["id"]?.stringValue ?: newItemId()
            val origin = ToolOrigin.Mcp(item["server_label"]?.stringValue ?: "")
            val name = item["name"]?.stringValue ?: "mcp"
            val events = mutableListOf<ChatStreamEvent>(
                ChatStreamEvent.ToolCallCompleted(serverCall(item, id, name, item["arguments"]?.stringValue ?: "{}", origin)),
            )
            val error = text(item["error"])
            val output = text(item["output"])
            if (error != null) {
                events.add(ChatStreamEvent.ToolResult(ToolResultItem(id = "${id}_output", callId = id, name = name, output = error, isError = true)))
            } else if (output != null) {
                events.add(ChatStreamEvent.ToolResult(ToolResultItem(id = "${id}_output", callId = id, name = name, output = output)))
            }
            events
        }
        "mcp_approval_request" -> {
            // The server waits for a decision before running this call.
            val id = item["id"]?.stringValue ?: newItemId()
            val call = serverCall(
                item,
                id,
                item["name"]?.stringValue ?: "mcp",
                item["arguments"]?.stringValue ?: "{}",
                ToolOrigin.Mcp(item["server_label"]?.stringValue ?: ""),
            ).copy(approval = ToolApprovalState.Pending)
            listOf(ChatStreamEvent.ToolCallCompleted(call))
        }
        "web_search_call" -> {
            val id = item["id"]?.stringValue ?: newItemId()
            val arguments = item["action"]?.jsonString() ?: "{}"
            listOf(ChatStreamEvent.ToolCallCompleted(serverCall(item, id, "web_search", arguments, ToolOrigin.Server)))
        }
        "code_interpreter_call" -> {
            val id = item["id"]?.stringValue ?: newItemId()
            val arguments = JsonObject(mapOf("code" to (item["code"] ?: JsonNull))).jsonString()
            val events = mutableListOf<ChatStreamEvent>(
                ChatStreamEvent.ToolCallCompleted(serverCall(item, id, "code_interpreter", arguments, ToolOrigin.Server)),
            )
            val outputs = item["outputs"]
            if (outputs != null && outputs.arrayValue?.isEmpty() == false) {
                events.add(ChatStreamEvent.ToolResult(ToolResultItem(id = "${id}_output", callId = id, name = "code_interpreter", output = outputs.jsonString())))
            }
            events
        }
        "file_search_call" -> {
            val id = item["id"]?.stringValue ?: newItemId()
            val arguments = JsonObject(mapOf("queries" to (item["queries"] ?: buildJsonArray {}))).jsonString()
            val events = mutableListOf<ChatStreamEvent>(
                ChatStreamEvent.ToolCallCompleted(serverCall(item, id, "file_search", arguments, ToolOrigin.Server)),
            )
            val results = item["results"]
            if (results != null && results.arrayValue != null) {
                events.add(ChatStreamEvent.ToolResult(ToolResultItem(id = "${id}_output", callId = id, name = "file_search", output = results.jsonString())))
            }
            events
        }
        else -> emptyList()
    }

    private fun complete(response: JsonValue?, reason: FinishReason): List<ChatStreamEvent> {
        val events = startIfNeeded(response).toMutableList()
        finished = true
        val usage = response?.get("usage")
        if (usage?.objectValue != null) {
            events.add(
                ChatStreamEvent.Usage(
                    WireSupport.usage(
                        input = usage["input_tokens"],
                        output = usage["output_tokens"],
                        cached = usage["input_tokens_details"]?.get("cached_tokens"),
                        reasoning = usage["output_tokens_details"]?.get("reasoning_tokens"),
                    ),
                ),
            )
        }
        events.add(ChatStreamEvent.Completed(responseId, reason))
        return events
    }

    private companion object {
        fun serverCall(item: JsonValue, id: String, name: String, arguments: String, origin: ToolOrigin): ToolCallItem {
            val raw = item["status"]?.stringValue
            val status = ItemStatus.entries.firstOrNull { it.rawValue == raw } ?: ItemStatus.Completed
            return ToolCallItem(id = id, callId = id, name = name, argumentsJson = arguments, origin = origin, status = status)
        }

        /** A string field as is, or any other JSON value as JSON text. `null` and missing fields are `null`. */
        fun text(value: JsonValue?): String? {
            if (value == null || value is JsonNull) return null
            return value.stringValue ?: value.jsonString()
        }

        fun isValidUrl(text: String): Boolean = try {
            URI(text)
            true
        } catch (_: URISyntaxException) {
            false
        }

        fun hostOf(url: String): String? = try {
            URI(url).host
        } catch (_: URISyntaxException) {
            null
        }
    }
}
