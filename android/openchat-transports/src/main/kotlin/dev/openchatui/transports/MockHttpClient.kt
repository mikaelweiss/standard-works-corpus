package dev.openchatui.transports

import kotlinx.coroutines.flow.asFlow

/** A canned HTTP response, optionally split into chunks to exercise streaming parsers. */
public class MockHttpResponse(
    status: Int = 200,
    headers: Map<String, String> = emptyMap(),
    public val chunks: List<ByteArray>,
) {
    public val head: HttpResponseHead = HttpResponseHead(status, headers)

    public constructor(status: Int = 200, headers: Map<String, String> = emptyMap(), body: ByteArray) :
        this(status, headers, if (body.isEmpty()) emptyList() else listOf(body))

    public constructor(status: Int = 200, headers: Map<String, String> = emptyMap(), text: String) :
        this(status, headers, body = text.toByteArray(Charsets.UTF_8))

    public val body: ByteArray
        get() = chunks.fold(ByteArray(0)) { acc, chunk -> acc + chunk }
}

/** Records every request and answers with a deterministic handler. Intended for tests and previews. */
public class MockHttpClient(private val handler: (HttpRequest) -> MockHttpResponse) : HttpClient {
    private val recorded = mutableListOf<HttpRequest>()

    /** Always answers with the same response. */
    public constructor(response: MockHttpResponse) : this({ response })

    /** Requests received so far, in order. */
    public val requests: List<HttpRequest>
        get() = synchronized(recorded) { recorded.toList() }

    private fun record(request: HttpRequest): MockHttpResponse {
        synchronized(recorded) { recorded.add(request) }
        return handler(request)
    }

    override suspend fun data(request: HttpRequest): HttpResponse {
        val response = record(request)
        return HttpResponse(response.head, response.body)
    }

    override suspend fun stream(request: HttpRequest): HttpStreamResponse {
        val response = record(request)
        return HttpStreamResponse(response.head, response.chunks.asFlow())
    }
}
