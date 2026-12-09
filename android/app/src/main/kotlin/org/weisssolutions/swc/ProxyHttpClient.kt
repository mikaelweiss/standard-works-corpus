package org.weisssolutions.swc

import dev.openchatui.transports.HttpClient
import dev.openchatui.transports.HttpRequest
import dev.openchatui.transports.HttpResponse
import dev.openchatui.transports.HttpStreamResponse
import dev.openchatui.transports.UrlConnectionHttpClient
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

class ProxyHttpClient(
    private val base: HttpClient = UrlConnectionHttpClient(),
    private val onUpgradeRequired: (message: String?, updateUrl: String?) -> Unit,
    private val onChatCompleted: () -> Unit,
    private val onUnauthorized: suspend () -> Unit,
) : HttpClient {
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun data(request: HttpRequest): HttpResponse {
        val response = base.data(decorate(request))
        handleStatus(response.head.statusCode, response.body)
        return response
    }

    override suspend fun stream(request: HttpRequest): HttpStreamResponse {
        val response = base.stream(decorate(request))
        if (response.head.statusCode == 426) {
            val collected = ByteArrayOutputStream()
            response.body.collect { chunk ->
                if (collected.size() < 8_192) collected.write(chunk)
            }
            val bytes = collected.toByteArray()
            handleStatus(426, bytes)
            return HttpStreamResponse(response.head, flow { emit(bytes) })
        }
        if (response.head.statusCode == 401) {
            onUnauthorized()
            return response
        }
        if (response.head.isSuccess) {
            val tracked = response.body.onCompletion { onChatCompleted() }
            return HttpStreamResponse(response.head, tracked)
        }
        return response
    }

    private fun decorate(request: HttpRequest): HttpRequest {
        val headers = request.headers.toMutableMap()
        headers["X-App-Version"] = BuildConfig.VERSION_NAME
        headers["X-App-Platform"] = "android"
        return HttpRequest(
            url = request.url,
            method = request.method,
            headers = headers,
            body = request.body,
        )
    }

    private suspend fun handleStatus(statusCode: Int, body: ByteArray) {
        if (statusCode == 426) {
            val parsed = runCatching {
                json.decodeFromString<UpgradeEnvelope>(String(body, Charsets.UTF_8))
            }.getOrNull()
            onUpgradeRequired(parsed?.error?.message, parsed?.error?.updateUrl)
        } else if (statusCode == 401) {
            onUnauthorized()
        }
    }

    @Serializable
    private data class UpgradeEnvelope(val error: ErrorBody) {
        @Serializable
        data class ErrorBody(
            val message: String? = null,
            @SerialName("update_url") val updateUrl: String? = null,
        )
    }
}
