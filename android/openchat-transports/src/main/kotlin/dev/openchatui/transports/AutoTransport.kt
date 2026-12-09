package dev.openchatui.transports

import dev.openchatui.models.ChatError
import dev.openchatui.models.ChatStreamEvent
import kotlinx.coroutines.flow.Flow

/** Remembers which base URLs have fallen back to Chat Completions. Thread-safe. */
public class WireFormatCache {
    private val formats = mutableMapOf<String, WireFormat>()

    public fun resolvedFormat(baseUrl: String): WireFormat? = synchronized(formats) { formats[key(baseUrl)] }

    public fun record(format: WireFormat, baseUrl: String) {
        synchronized(formats) { formats[key(baseUrl)] = format }
    }

    public fun reset() {
        synchronized(formats) { formats.clear() }
    }

    private fun key(url: String): String = url.trimEnd('/')

    public companion object {
        public val shared: WireFormatCache = WireFormatCache()
    }
}

/**
 * [WireFormat.Auto]: tries Open Responses once and falls back to Chat Completions only on HTTP 404 or 405.
 *
 * Authentication, rate-limit, and server errors never trigger a fallback, because switching
 * formats would hide the real problem.
 *
 * Background runs are an Open Responses feature, so [resume] and [cancel] fail with
 * [ChatError.Kind.UnsupportedEndpoint] once the base URL has fallen back to Chat Completions.
 */
public class AutoTransport(
    public val baseUrl: String,
    auth: AuthProvider,
    extraHeaders: Map<String, String> = emptyMap(),
    httpClient: HttpClient = UrlConnectionHttpClient(),
    private val cache: WireFormatCache = WireFormatCache.shared,
) : ResumableChatTransport {
    public constructor(
        endpoint: ChatEndpoint,
        httpClient: HttpClient = UrlConnectionHttpClient(),
        cache: WireFormatCache = WireFormatCache.shared,
    ) : this(endpoint.baseUrl, endpoint.auth, endpoint.extraHeaders, httpClient, cache)

    private val responses = OpenResponsesTransport(baseUrl, auth, extraHeaders, httpClient)
    private val completions = ChatCompletionsTransport(baseUrl, auth, extraHeaders, httpClient)

    override fun stream(request: ChatRequest): Flow<ChatStreamEvent> = chatEvents {
        if (cache.resolvedFormat(baseUrl) == WireFormat.ChatCompletions) {
            completions.stream(request).collect { emit(it) }
            return@chatEvents
        }
        var yieldedAny = false
        try {
            responses.stream(request).collect { event ->
                yieldedAny = true
                emit(event)
            }
        } catch (error: ChatError) {
            if (yieldedAny || !shouldFallBack(error)) throw error
            WireSupport.log.info("Open Responses unavailable at $baseUrl; falling back to Chat Completions")
            cache.record(WireFormat.ChatCompletions, baseUrl)
            val fallbackRequest = request.copy(
                historyMode = HistoryMode.Stateless,
                previousResponseId = null,
                background = false,
            )
            completions.stream(fallbackRequest).collect { emit(it) }
        }
    }

    override fun resume(runId: String, afterSequence: Int?): Flow<ChatStreamEvent> {
        if (cache.resolvedFormat(baseUrl) == WireFormat.ChatCompletions) {
            return chatEvents { throw unsupported() }
        }
        return responses.resume(runId, afterSequence)
    }

    override suspend fun cancel(runId: String) {
        if (cache.resolvedFormat(baseUrl) == WireFormat.ChatCompletions) throw unsupported()
        responses.cancel(runId)
    }

    private fun unsupported(): ChatError = ChatError(
        ChatError.Kind.UnsupportedEndpoint,
        "Background runs need Open Responses; $baseUrl fell back to Chat Completions",
    )

    internal companion object {
        fun shouldFallBack(error: Throwable): Boolean {
            val status = (error as? ChatError)?.httpStatus ?: return false
            return status == 404 || status == 405
        }
    }
}
