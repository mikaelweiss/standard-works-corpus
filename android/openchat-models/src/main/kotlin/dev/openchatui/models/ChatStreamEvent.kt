package dev.openchatui.models

import java.io.InterruptedIOException
import java.io.IOException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.SerializationException

/**
 * Canonical streaming events every transport emits, modeled on Open Responses semantic events.
 *
 * Consumers accumulate deltas by `itemId`. Completed tool calls arrive as one [ToolCallCompleted]
 * event once their arguments are final.
 */
public sealed interface ChatStreamEvent {
    public data class ResponseStarted(val responseId: String?, val model: String?) : ChatStreamEvent

    public data class TextDelta(val itemId: String, val delta: String) : ChatStreamEvent

    public data class ReasoningSummaryDelta(val itemId: String, val delta: String) : ChatStreamEvent

    public data class ReasoningTextDelta(val itemId: String, val delta: String) : ChatStreamEvent

    /** Final reasoning item, including any encrypted content to round-trip. */
    public data class ReasoningCompleted(val item: ReasoningItem) : ChatStreamEvent

    public data class ToolCallStarted(val itemId: String, val callId: String, val name: String) : ChatStreamEvent

    public data class ToolCallArgumentsDelta(val itemId: String, val delta: String) : ChatStreamEvent

    public data class ToolCallCompleted(val item: ToolCallItem) : ChatStreamEvent

    /** Output of a tool that ran on the server, such as a hosted search or MCP call. */
    public data class ToolResult(val item: ToolResultItem) : ChatStreamEvent

    public data class Citation(val itemId: String, val citation: dev.openchatui.models.Citation) : ChatStreamEvent

    public data class Artifact(val item: ArtifactItem) : ChatStreamEvent

    public data class Usage(val usage: TokenUsage) : ChatStreamEvent

    /** Position of the most recent event in a resumable run. Resuming after it skips everything already applied. */
    public data class Sequence(val value: Int) : ChatStreamEvent

    public data class Completed(val responseId: String?, val finishReason: FinishReason) : ChatStreamEvent
}

/**
 * A failure with separate plain-language copy for people and technical detail for logs.
 *
 * [message] is the plain-language [userMessage]; technical detail lives in [diagnosticMessage].
 */
public class ChatError(
    public val kind: Kind,
    /** Technical detail for logs only. Never show this in the UI. */
    public val diagnosticMessage: String = "",
    public val httpStatus: Int? = null,
    /** Seconds the server asked us to wait before retrying. */
    public val retryAfter: Double? = null,
    cause: Throwable? = null,
) : Exception(null, cause) {
    public enum class Kind {
        Offline,
        Network,
        Timeout,
        Unauthorized,
        Forbidden,
        RateLimited,
        NotFound,
        UnsupportedEndpoint,
        ServerUnavailable,
        InvalidRequest,
        ContextTooLong,
        ContentFiltered,
        InvalidResponse,
        Cancelled,
        NotConfigured,
        PermissionDenied,
        ToolFailed,
        StorageFailed,
        Unknown,
    }

    override val message: String
        get() = userMessage

    /** Fixed, plain-language copy. It never includes status codes, URLs, or payload text. */
    public val userMessage: String
        get() = when (kind) {
            Kind.Offline -> "You're offline. Check your connection and try again."
            Kind.Network -> "Couldn't reach the server. Check your connection and try again."
            Kind.Timeout -> "The server took too long to respond. Try again."
            Kind.Unauthorized -> "Your API key wasn't accepted. Check it in Settings."
            Kind.Forbidden -> "This account doesn't have access to that model."
            Kind.RateLimited -> "Too many requests right now. Wait a moment and try again."
            Kind.NotFound -> "That model or service couldn't be found. Check your settings."
            Kind.UnsupportedEndpoint -> "This server doesn't support that kind of request."
            Kind.ServerUnavailable -> "The service is having trouble right now. Try again in a moment."
            Kind.InvalidRequest -> "The request couldn't be processed. Try rephrasing or removing attachments."
            Kind.ContextTooLong -> "This conversation is too long for the model. Start a new chat to continue."
            Kind.ContentFiltered -> "The response was blocked by the provider's content filter."
            Kind.InvalidResponse -> "The response couldn't be read. Try again."
            Kind.Cancelled -> "Response stopped."
            Kind.NotConfigured -> "This feature isn't set up yet."
            Kind.PermissionDenied -> "Permission is off. You can turn it on in Settings."
            Kind.ToolFailed -> "A tool couldn't finish its work."
            Kind.StorageFailed -> "Your chats couldn't be saved on this device."
            Kind.Unknown -> "Something went wrong. Try again."
        }

    public val isRetryable: Boolean
        get() = when (kind) {
            Kind.Offline, Kind.Network, Kind.Timeout, Kind.RateLimited, Kind.ServerUnavailable,
            Kind.InvalidResponse, Kind.Unknown,
            -> true
            else -> false
        }

    override fun equals(other: Any?): Boolean =
        other is ChatError && kind == other.kind && diagnosticMessage == other.diagnosticMessage &&
            httpStatus == other.httpStatus && retryAfter == other.retryAfter

    override fun hashCode(): Int {
        var result = kind.hashCode()
        result = 31 * result + diagnosticMessage.hashCode()
        result = 31 * result + (httpStatus ?: 0)
        result = 31 * result + (retryAfter?.hashCode() ?: 0)
        return result
    }

    override fun toString(): String = "ChatError(kind=$kind, httpStatus=$httpStatus, diagnostic=$diagnosticMessage)"

    public companion object {
        private const val MAX_DIAGNOSTIC_BODY = 2_000

        /** Maps an HTTP failure to a kind. The body and status go to the diagnostic message only. */
        public fun http(status: Int, body: String = "", retryAfter: Double? = null): ChatError {
            val lowered = body.lowercase()
            val kind = when (status) {
                400, 422 ->
                    if (lowered.contains("context") &&
                        (lowered.contains("length") || lowered.contains("window") || lowered.contains("too long"))
                    ) {
                        Kind.ContextTooLong
                    } else {
                        Kind.InvalidRequest
                    }
                401 -> Kind.Unauthorized
                402, 403 -> Kind.Forbidden
                404 -> Kind.NotFound
                405, 501 -> Kind.UnsupportedEndpoint
                408, 504 -> Kind.Timeout
                413 -> Kind.ContextTooLong
                429 -> Kind.RateLimited
                in 500..599 -> Kind.ServerUnavailable
                else -> Kind.Unknown
            }
            val snippet = if (body.length > MAX_DIAGNOSTIC_BODY) body.take(MAX_DIAGNOSTIC_BODY) + "…" else body
            return ChatError(kind, diagnosticMessage = "HTTP $status: $snippet", httpStatus = status, retryAfter = retryAfter)
        }

        /**
         * Wraps any throwable, preserving a [ChatError] as is.
         *
         * Coroutine cancellation maps to [Kind.Cancelled]. Callers inside coroutines should still
         * rethrow [CancellationException] rather than swallow it.
         */
        public fun wrap(error: Throwable): ChatError {
            val description = error.toString()
            return when (error) {
                is ChatError -> error
                is CancellationException -> ChatError(Kind.Cancelled, "Task cancelled", cause = error)
                is SocketTimeoutException -> ChatError(Kind.Timeout, description, cause = error)
                is InterruptedIOException -> ChatError(Kind.Cancelled, description, cause = error)
                is UnknownHostException, is NoRouteToHostException -> ChatError(Kind.Offline, description, cause = error)
                is IOException -> ChatError(Kind.Network, description, cause = error)
                is SerializationException -> ChatError(Kind.InvalidResponse, description, cause = error)
                else -> ChatError(Kind.Unknown, description, cause = error)
            }
        }
    }
}
