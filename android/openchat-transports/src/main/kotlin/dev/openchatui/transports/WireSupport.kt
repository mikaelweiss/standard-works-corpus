package dev.openchatui.transports

import dev.openchatui.models.ChatError
import dev.openchatui.models.JsonValue
import dev.openchatui.models.OpenChatLog
import dev.openchatui.models.TokenUsage
import dev.openchatui.models.get
import dev.openchatui.models.intValue
import dev.openchatui.models.objectValue
import dev.openchatui.models.stringValue

/**
 * Maps provider error codes found inside streamed payloads onto [ChatError] kinds.
 * The provider's message only ever reaches [ChatError.diagnosticMessage].
 */
public object ProviderErrorMapping {
    public fun error(code: String?, type: String? = null, message: String?, status: Int? = null): ChatError {
        val label = code ?: type ?: "unknown"
        if (status != null && status !in 200..299) {
            val mapped = ChatError.http(status, message ?: "")
            return ChatError(
                mapped.kind,
                diagnosticMessage = "Provider error $label (HTTP $status): ${message ?: ""}",
                httpStatus = mapped.httpStatus,
                retryAfter = mapped.retryAfter,
            )
        }
        val key = listOfNotNull(code, type).joinToString(" ") { it.lowercase() }
        val kind = when {
            key.contains("rate_limit") || key.contains("insufficient_quota") || key.contains("too_many") ->
                ChatError.Kind.RateLimited
            key.contains("context_length") || key.contains("context_window") || key.contains("too_long") ->
                ChatError.Kind.ContextTooLong
            key.contains("invalid_api_key") || key.contains("authentication") || key.contains("unauthorized") ->
                ChatError.Kind.Unauthorized
            key.contains("permission") || key.contains("forbidden") -> ChatError.Kind.Forbidden
            key.contains("content_filter") || key.contains("content_policy") || key.contains("safety") ->
                ChatError.Kind.ContentFiltered
            key.contains("not_found") || key.contains("model_not_found") -> ChatError.Kind.NotFound
            key.contains("invalid") -> ChatError.Kind.InvalidRequest
            key.contains("server") || key.contains("overloaded") || key.contains("unavailable") || key.contains("timeout") ->
                ChatError.Kind.ServerUnavailable
            else -> ChatError.Kind.Unknown
        }
        return ChatError(kind, "Provider error $label: ${message ?: ""}")
    }

    /** Reads `{code, type, message}` from either the object itself or a nested `error` object. */
    public fun error(json: JsonValue): ChatError {
        val nested = json["error"]
        val source = if (nested?.objectValue != null) nested else json
        val code = source["code"]?.stringValue ?: source["code"]?.intValue?.toString()
        return error(code = code, type = source["type"]?.stringValue, message = source["message"]?.stringValue)
    }
}

internal object WireSupport {
    val log: OpenChatLog = OpenChatLog("Transports")

    fun encode(value: JsonValue): ByteArray = value.toString().toByteArray(Charsets.UTF_8)

    suspend fun makeStreamingRequest(
        url: String,
        body: JsonValue,
        extraHeaders: Map<String, String>,
        auth: AuthProvider,
    ): HttpRequest {
        val request = HttpRequest.jsonPost(url, encode(body), accept = "text/event-stream", headers = extraHeaders)
        return auth.authorize(request, AuthScheme.Bearer)
    }

    fun usage(input: JsonValue?, output: JsonValue?, cached: JsonValue?, reasoning: JsonValue?): TokenUsage = TokenUsage(
        inputTokens = input?.intValue ?: 0,
        outputTokens = output?.intValue ?: 0,
        reasoningTokens = reasoning?.intValue ?: 0,
        cachedInputTokens = cached?.intValue ?: 0,
    )
}
