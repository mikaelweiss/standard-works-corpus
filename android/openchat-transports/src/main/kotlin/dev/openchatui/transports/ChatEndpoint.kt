package dev.openchatui.transports

/** Where and how to reach a model. Presets cover the providers in `docs/transport-parity.md`. */
public data class ChatEndpoint(
    val providerId: String,
    val displayName: String,
    /** Base URL that `responses` or `chat/completions` is appended to. */
    val baseUrl: String,
    val wireFormat: WireFormat,
    val auth: ChatAuth,
    val model: String,
    val historyMode: HistoryMode = HistoryMode.Stateless,
    val extraHeaders: Map<String, String> = emptyMap(),
    /**
     * Runs responses as server-side background runs that survive the app being suspended or closed,
     * and re-attaches to them later. Needs an Open Responses server that supports `background: true`
     * with stored responses, such as your own proxy. Off by default.
     */
    val backgroundRuns: Boolean = false,
) {
    /** Builds the transport that matches this endpoint's wire format. */
    public fun makeTransport(
        httpClient: HttpClient = UrlConnectionHttpClient(),
        cache: WireFormatCache = WireFormatCache.shared,
    ): ChatTransport = when (wireFormat) {
        WireFormat.OpenResponses -> OpenResponsesTransport(this, httpClient)
        WireFormat.ChatCompletions -> ChatCompletionsTransport(this, httpClient)
        WireFormat.Auto -> AutoTransport(this, httpClient, cache)
    }

    public companion object {
        public fun openAI(auth: ChatAuth, model: String): ChatEndpoint =
            ChatEndpoint("openai", "OpenAI", "https://api.openai.com/v1", WireFormat.OpenResponses, auth, model)

        public fun openRouter(auth: ChatAuth, model: String, appUrl: String? = null, appName: String? = null): ChatEndpoint {
            val headers = linkedMapOf<String, String>()
            appUrl?.let { headers["HTTP-Referer"] = it }
            appName?.let { headers["X-Title"] = it }
            return ChatEndpoint(
                "openrouter", "OpenRouter", "https://openrouter.ai/api/v1", WireFormat.OpenResponses, auth, model,
                extraHeaders = headers,
            )
        }

        public fun baseten(auth: ChatAuth, model: String): ChatEndpoint =
            ChatEndpoint("baseten", "Baseten", "https://inference.baseten.co/v1", WireFormat.OpenResponses, auth, model)

        /** A dedicated Baseten deployment, addressed by its model ID. */
        public fun basetenDedicated(modelId: String, auth: ChatAuth, model: String): ChatEndpoint {
            val safeId = modelId.filter { it.isLetterOrDigit() || it == '-' }
            return ChatEndpoint(
                "baseten-dedicated",
                "Baseten",
                "https://model-$safeId.api.baseten.co/environments/production/sync/v1",
                WireFormat.ChatCompletions,
                auth,
                model,
            )
        }

        public fun fireworks(auth: ChatAuth, model: String): ChatEndpoint =
            ChatEndpoint("fireworks", "Fireworks AI", "https://api.fireworks.ai/inference/v1", WireFormat.OpenResponses, auth, model)

        public fun deepInfra(auth: ChatAuth, model: String): ChatEndpoint =
            ChatEndpoint("deepinfra", "DeepInfra", "https://api.deepinfra.com/v1/openai", WireFormat.ChatCompletions, auth, model)

        public fun together(auth: ChatAuth, model: String): ChatEndpoint =
            ChatEndpoint("together", "Together AI", "https://api.together.xyz/v1", WireFormat.OpenResponses, auth, model)

        public fun groq(auth: ChatAuth, model: String): ChatEndpoint =
            ChatEndpoint("groq", "Groq", "https://api.groq.com/openai/v1", WireFormat.OpenResponses, auth, model)

        public fun cerebras(auth: ChatAuth, model: String): ChatEndpoint =
            ChatEndpoint("cerebras", "Cerebras", "https://api.cerebras.ai/v1", WireFormat.ChatCompletions, auth, model)

        public fun xAI(auth: ChatAuth, model: String): ChatEndpoint =
            ChatEndpoint("xai", "xAI", "https://api.x.ai/v1", WireFormat.OpenResponses, auth, model)

        public fun deepSeek(auth: ChatAuth, model: String): ChatEndpoint =
            ChatEndpoint("deepseek", "DeepSeek", "https://api.deepseek.com/v1", WireFormat.OpenResponses, auth, model)

        public fun mistral(auth: ChatAuth, model: String): ChatEndpoint =
            ChatEndpoint("mistral", "Mistral", "https://api.mistral.ai/v1", WireFormat.OpenResponses, auth, model)

        public fun geminiOpenAICompat(auth: ChatAuth, model: String): ChatEndpoint = ChatEndpoint(
            "gemini-openai",
            "Gemini",
            "https://generativelanguage.googleapis.com/v1beta/openai",
            WireFormat.ChatCompletions,
            auth,
            model,
        )

        /** On the Android emulator, reach the host machine's Ollama with `http://10.0.2.2:11434/v1`. */
        public fun ollama(baseUrl: String = "http://localhost:11434/v1", model: String, auth: ChatAuth = ChatAuth.None): ChatEndpoint =
            ChatEndpoint("ollama", "Ollama", baseUrl, WireFormat.OpenResponses, auth, model)

        public fun lmStudio(baseUrl: String = "http://localhost:1234/v1", model: String, auth: ChatAuth = ChatAuth.None): ChatEndpoint =
            ChatEndpoint("lmstudio", "LM Studio", baseUrl, WireFormat.OpenResponses, auth, model)

        /**
         * Your own backend or any OpenAI-compatible server. Opt into [WireFormat.Auto] to fall back on 404 or 405.
         * Set [backgroundRuns] when the server keeps responses running after the app disconnects.
         */
        public fun proxy(
            baseUrl: String,
            wireFormat: WireFormat = WireFormat.OpenResponses,
            auth: ChatAuth,
            model: String,
            backgroundRuns: Boolean = false,
        ): ChatEndpoint = ChatEndpoint(
            "proxy", "Custom server", baseUrl, wireFormat, auth, model, backgroundRuns = backgroundRuns,
        )
    }
}
