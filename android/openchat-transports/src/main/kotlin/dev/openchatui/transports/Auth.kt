package dev.openchatui.transports

import dev.openchatui.models.ChatError

/** How a provider expects a static key to be presented. */
public sealed interface AuthScheme {
    /** `Authorization: Bearer <key>` */
    public data object Bearer : AuthScheme

    /** A named header with an optional value prefix, for example `x-api-key` or `Authorization: Token <key>`. */
    public data class Header(val name: String, val prefix: String = "") : AuthScheme

    public companion object {
        public val Anthropic: AuthScheme = Header("x-api-key")
        public val ElevenLabs: AuthScheme = Header("xi-api-key")
        public val Deepgram: AuthScheme = Header("Authorization", prefix = "Token ")
        public val Cartesia: AuthScheme = Header("X-API-Key")
        public val Gemini: AuthScheme = Header("x-goog-api-key")
    }
}

/** Adds credentials to outgoing requests. Shared by chat transports and voice providers. */
public interface AuthProvider {
    /** Returns [request] with credentials applied. [scheme] tells static keys how the provider expects them. */
    public suspend fun authorize(request: HttpRequest, scheme: AuthScheme = AuthScheme.Bearer): HttpRequest
}

/**
 * Secret storage the host app provides, such as values encrypted with an Android Keystore key.
 *
 * This module is plain Kotlin/JVM, so it never touches Android storage itself. Implementations
 * must keep secrets out of logs and backups.
 */
public interface SecureValueStore {
    /** The stored value, or `null` when nothing is stored under [key]. */
    public suspend fun read(key: String): String?
}

public sealed interface ChatAuth : AuthProvider {
    /** A key held in memory, presented using the provider's scheme. */
    public data class ApiKey(val key: String) : ChatAuth {
        override fun toString(): String = "ApiKey(***)"
    }

    /**
     * A key read from the host app's [SecureValueStore] on each request. The Android counterpart of
     * reading a Keychain item on iOS.
     */
    public data class Stored(val store: SecureValueStore, val key: String) : ChatAuth

    /** A short-lived token fetched on demand, for example from your own backend. Always sent as `Bearer`. */
    public class BearerToken(public val fetch: suspend () -> String) : ChatAuth

    /** Full control over the request, for proxies that sign requests themselves. */
    public class CustomRequestSigner(public val sign: suspend (HttpRequest) -> HttpRequest) : ChatAuth

    /** No credentials, for local servers such as Ollama or LM Studio. */
    public data object None : ChatAuth

    override suspend fun authorize(request: HttpRequest, scheme: AuthScheme): HttpRequest = when (this) {
        is ApiKey -> apply(key, scheme, request)
        is Stored -> {
            val value = store.read(key)
                ?: throw ChatError(ChatError.Kind.NotConfigured, "No stored credential for $key")
            apply(value, scheme, request)
        }
        is BearerToken -> apply(fetch(), AuthScheme.Bearer, request)
        is CustomRequestSigner -> sign(request)
        None -> request
    }

    public companion object {
        internal fun apply(key: String, scheme: AuthScheme, request: HttpRequest): HttpRequest {
            val trimmed = key.trim()
            if (trimmed.isEmpty()) {
                throw ChatError(ChatError.Kind.NotConfigured, "Empty credential")
            }
            return when (scheme) {
                AuthScheme.Bearer -> request.withHeader("Authorization", "Bearer $trimmed")
                is AuthScheme.Header -> request.withHeader(scheme.name, scheme.prefix + trimmed)
            }
        }
    }
}
