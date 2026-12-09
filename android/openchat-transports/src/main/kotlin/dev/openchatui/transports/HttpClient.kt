package dev.openchatui.transports

import dev.openchatui.models.ChatError
import dev.openchatui.models.JsonValue
import dev.openchatui.models.parseJsonValue
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URISyntaxException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** An outgoing HTTP request. Header names match case-insensitively, like `URLRequest` on iOS. */
public class HttpRequest(
    public val url: String,
    public val method: String = "GET",
    public val headers: Map<String, String> = emptyMap(),
    public val body: ByteArray? = null,
) {
    /** The value of [name], ignoring case. */
    public fun header(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    /** A copy with [name] set to [value], replacing any existing header that differs only in case. */
    public fun withHeader(name: String, value: String): HttpRequest {
        val updated = LinkedHashMap<String, String>()
        for ((key, existing) in headers) {
            if (!key.equals(name, ignoreCase = true)) updated[key] = existing
        }
        updated[name] = value
        return HttpRequest(url, method, updated, body)
    }

    public fun withHeaders(extra: Map<String, String>): HttpRequest =
        extra.entries.fold(this) { request, (name, value) -> request.withHeader(name, value) }

    /** Request body parsed as JSON, for assertions in tests. */
    public val jsonBody: JsonValue?
        get() = body?.let(::parseJsonValue)

    override fun toString(): String = "HttpRequest($method $url, headers=${headers.keys})"

    public companion object {
        /** JSON POST request with the standard headers every OpenAI-compatible API expects. */
        public fun jsonPost(
            url: String,
            body: ByteArray,
            accept: String = "application/json",
            headers: Map<String, String> = emptyMap(),
        ): HttpRequest = HttpRequest(url, "POST", emptyMap(), body)
            .withHeader("Content-Type", "application/json")
            .withHeader("Accept", accept)
            .withHeaders(headers)
    }
}

public class HttpResponseHead(public val statusCode: Int, headers: Map<String, String> = emptyMap()) {
    /** Header names are lowercased. */
    public val headers: Map<String, String> = headers.mapKeys { it.key.lowercase() }

    public val isSuccess: Boolean
        get() = statusCode in 200..299

    /** Seconds from a numeric `Retry-After` header. */
    public val retryAfter: Double?
        get() = headers["retry-after"]?.trim()?.toDoubleOrNull()

    override fun equals(other: Any?): Boolean =
        other is HttpResponseHead && statusCode == other.statusCode && headers == other.headers

    override fun hashCode(): Int = 31 * statusCode + headers.hashCode()

    override fun toString(): String = "HttpResponseHead($statusCode)"
}

public class HttpResponse(public val head: HttpResponseHead, public val body: ByteArray)

/** A response whose body arrives as byte chunks. Collect [body] exactly once. */
public class HttpStreamResponse(public val head: HttpResponseHead, public val body: Flow<ByteArray>)

/** Network seam shared by every transport and voice provider, so tests can inject canned responses. */
public interface HttpClient {
    /** Sends a request and returns the full body. */
    public suspend fun data(request: HttpRequest): HttpResponse

    /** Sends a request and streams body chunks as they arrive. */
    public suspend fun stream(request: HttpRequest): HttpStreamResponse
}

private const val MAX_ERROR_BODY = 8_192

private fun errorText(bytes: ByteArray): String =
    String(bytes, 0, minOf(bytes.size, MAX_ERROR_BODY), Charsets.UTF_8)

/** Sends a request and throws a [ChatError] for any non-2xx status. */
public suspend fun HttpClient.checkedData(request: HttpRequest): ByteArray {
    val response = data(request)
    if (!response.head.isSuccess) {
        throw ChatError.http(response.head.statusCode, errorText(response.body), response.head.retryAfter)
    }
    return response.body
}

/** Streams a request and throws a [ChatError] (with the error body for diagnostics) for any non-2xx status. */
public suspend fun HttpClient.checkedStream(request: HttpRequest): Flow<ByteArray> {
    val response = stream(request)
    if (!response.head.isSuccess) {
        val collected = ByteArrayOutputStream()
        try {
            response.body.transformWhile<ByteArray, Unit> { chunk ->
                collected.write(chunk)
                collected.size() <= MAX_ERROR_BODY
            }.collect()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // The status code is what matters; a broken error body is not worth surfacing.
        }
        throw ChatError.http(response.head.statusCode, errorText(collected.toByteArray()), response.head.retryAfter)
    }
    return response.body
}

/**
 * `java.net.HttpURLConnection`-backed client. Streams line-sized chunks and disconnects as soon as
 * the calling coroutine is cancelled, so Stop closes the socket instead of waiting for the next byte.
 *
 * Blocking I/O runs on [Dispatchers.IO]. Network failures surface as [ChatError].
 */
public class UrlConnectionHttpClient(
    private val connectTimeoutMillis: Int = 30_000,
    /** Longest silence allowed between bytes. Reasoning models can pause for a while before answering. */
    private val readTimeoutMillis: Int = 300_000,
) : HttpClient {
    override suspend fun data(request: HttpRequest): HttpResponse {
        val connection = open(request)
        try {
            val head = interruptible(connection) { send(connection, request) }
            val body = interruptible(connection) { bodyStream(connection, head).use { it.readBytes() } }
            return HttpResponse(head, body)
        } finally {
            connection.disconnect()
        }
    }

    override suspend fun stream(request: HttpRequest): HttpStreamResponse {
        val connection = open(request)
        val head = try {
            interruptible(connection) { send(connection, request) }
        } catch (error: Throwable) {
            connection.disconnect()
            throw error
        }
        val body = flow {
            try {
                val input = bodyStream(connection, head).buffered()
                while (true) {
                    val chunk = interruptible(connection) { readChunk(input) } ?: break
                    emit(chunk)
                }
            } finally {
                connection.disconnect()
            }
        }
        return HttpStreamResponse(head, body)
    }

    private fun open(request: HttpRequest): HttpURLConnection {
        val url = try {
            URI(request.url).toURL()
        } catch (error: URISyntaxException) {
            throw ChatError(ChatError.Kind.InvalidRequest, "Invalid URL: $error", cause = error)
        } catch (error: IllegalArgumentException) {
            throw ChatError(ChatError.Kind.InvalidRequest, "Invalid URL: $error", cause = error)
        } catch (error: IOException) {
            throw ChatError(ChatError.Kind.InvalidRequest, "Invalid URL: $error", cause = error)
        }
        val connection = try {
            url.openConnection() as? HttpURLConnection
        } catch (error: IOException) {
            throw ChatError.wrap(error)
        } ?: throw ChatError(ChatError.Kind.InvalidRequest, "Not an HTTP URL: ${url.protocol}")
        connection.connectTimeout = connectTimeoutMillis
        connection.readTimeout = readTimeoutMillis
        connection.instanceFollowRedirects = true
        connection.useCaches = false
        connection.requestMethod = request.method
        for ((name, value) in request.headers) {
            connection.setRequestProperty(name, value)
        }
        return connection
    }

    private fun send(connection: HttpURLConnection, request: HttpRequest): HttpResponseHead {
        val body = request.body
        if (body != null) {
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(body.size)
            connection.outputStream.use { it.write(body) }
        }
        val status = connection.responseCode
        val headers = LinkedHashMap<String, String>()
        for ((name, values) in connection.headerFields) {
            if (name != null) headers[name] = values.joinToString(", ")
        }
        return HttpResponseHead(status, headers)
    }

    private fun bodyStream(connection: HttpURLConnection, head: HttpResponseHead): InputStream =
        if (head.statusCode >= 400) {
            connection.errorStream ?: InputStream.nullInputStream()
        } else {
            connection.inputStream
        }

    /** Reads up to and including the next line feed, or [MAX_CHUNK] bytes. `null` at end of stream. */
    private fun readChunk(input: InputStream): ByteArray? {
        val buffer = ByteArrayOutputStream(256)
        while (buffer.size() < MAX_CHUNK) {
            val byte = input.read()
            if (byte < 0) break
            buffer.write(byte)
            if (byte == '\n'.code) break
        }
        return if (buffer.size() == 0) null else buffer.toByteArray()
    }

    /**
     * Runs blocking connection I/O on [Dispatchers.IO]. Cancelling the caller disconnects, which makes
     * the blocked read fail immediately. I/O failures become [ChatError]s.
     */
    private suspend fun <T> interruptible(connection: HttpURLConnection, block: () -> T): T =
        withContext(Dispatchers.IO) {
            val scope = coroutineContext.job
            val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    if (scope.isCancelled) connection.disconnect()
                }
            }
            try {
                block()
            } catch (error: IOException) {
                throw ChatError.wrap(error)
            } finally {
                watcher.cancel()
            }
        }

    private companion object {
        const val MAX_CHUNK = 4_096
    }
}

/** Appends a path like `responses` or `/chat/completions` without doubling slashes. */
public fun String.appendingEndpointPath(path: String): String =
    trimEnd('/') + "/" + path.removePrefix("/")
