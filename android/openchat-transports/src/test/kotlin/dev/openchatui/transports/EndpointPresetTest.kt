package dev.openchatui.transports

import java.net.URI
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

class EndpointPresetTest {
    @ParameterizedTest(name = "{0}")
    @MethodSource("presets")
    fun presetMatchesParityTable(name: String, endpoint: ChatEndpoint, baseUrl: String, format: WireFormat) {
        assertEquals(baseUrl, endpoint.baseUrl, name)
        assertEquals(format, endpoint.wireFormat, name)
        assertEquals("m", endpoint.model)
        assertEquals(HistoryMode.Stateless, endpoint.historyMode)
        assertEquals(false, endpoint.backgroundRuns)
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("presets")
    fun makeTransportMatchesWireFormat(name: String, endpoint: ChatEndpoint, baseUrl: String, format: WireFormat) {
        val transport = endpoint.makeTransport()
        val expected = when (format) {
            WireFormat.OpenResponses -> OpenResponsesTransport::class
            WireFormat.ChatCompletions -> ChatCompletionsTransport::class
            WireFormat.Auto -> AutoTransport::class
        }
        assertTrue(expected.isInstance(transport), "$name at $baseUrl built ${transport::class.simpleName}")
    }

    @Test
    fun providerIdsAreUnique() {
        val ids = presets().map { (it.get()[1] as ChatEndpoint).providerId }
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test
    fun openRouterSendsAttributionHeaders() = runTest {
        val endpoint = ChatEndpoint.openRouter(AUTH, "m", appUrl = "https://app.example.com", appName = "Demo App")
        assertEquals(mapOf("HTTP-Referer" to "https://app.example.com", "X-Title" to "Demo App"), endpoint.extraHeaders)
        assertTrue(ChatEndpoint.openRouter(AUTH, "m").extraHeaders.isEmpty())

        val client = MockHttpClient(MockHttpResponse(text = ""))
        TransportTestSupport.collect(endpoint.makeTransport(client).stream(ChatRequest("m", emptyList())))
        assertEquals("Demo App", client.requests.first().header("X-Title"))
    }

    @Test
    fun localPresetsNeedNoKeyAndAcceptCustomUrls() {
        val custom = ChatEndpoint.ollama(baseUrl = "http://192.168.1.20:11434/v1", model = "m")
        assertEquals("http://192.168.1.20:11434/v1", custom.baseUrl)
        assertEquals(ChatAuth.None, custom.auth)
        assertEquals(ChatAuth.None, ChatEndpoint.lmStudio(model = "m").auth)
    }

    @Test
    fun dedicatedModelIdCannotInjectIntoHost() {
        val endpoint = ChatEndpoint.basetenDedicated("abc/../evil.com?x=", AUTH, "m")
        assertEquals("model-abcevilcomx.api.baseten.co", URI(endpoint.baseUrl).host)
    }

    @Test
    fun proxyCanOptIntoBackgroundRuns() {
        val endpoint = ChatEndpoint.proxy("https://chat.example.com/api", auth = AUTH, model = "m", backgroundRuns = true)
        assertTrue(endpoint.backgroundRuns)
        assertTrue(endpoint.makeTransport() is ResumableChatTransport)
    }

    companion object {
        private val AUTH = ChatAuth.ApiKey("k")

        @JvmStatic
        fun presets(): List<Arguments> = listOf(
            Arguments.of("OpenAI", ChatEndpoint.openAI(AUTH, "m"), "https://api.openai.com/v1", WireFormat.OpenResponses),
            Arguments.of("OpenRouter", ChatEndpoint.openRouter(AUTH, "m"), "https://openrouter.ai/api/v1", WireFormat.OpenResponses),
            Arguments.of("Baseten", ChatEndpoint.baseten(AUTH, "m"), "https://inference.baseten.co/v1", WireFormat.OpenResponses),
            Arguments.of(
                "Baseten dedicated",
                ChatEndpoint.basetenDedicated("abc123", AUTH, "m"),
                "https://model-abc123.api.baseten.co/environments/production/sync/v1",
                WireFormat.ChatCompletions,
            ),
            Arguments.of("Fireworks", ChatEndpoint.fireworks(AUTH, "m"), "https://api.fireworks.ai/inference/v1", WireFormat.OpenResponses),
            Arguments.of("DeepInfra", ChatEndpoint.deepInfra(AUTH, "m"), "https://api.deepinfra.com/v1/openai", WireFormat.ChatCompletions),
            Arguments.of("Together", ChatEndpoint.together(AUTH, "m"), "https://api.together.xyz/v1", WireFormat.OpenResponses),
            Arguments.of("Groq", ChatEndpoint.groq(AUTH, "m"), "https://api.groq.com/openai/v1", WireFormat.OpenResponses),
            Arguments.of("Cerebras", ChatEndpoint.cerebras(AUTH, "m"), "https://api.cerebras.ai/v1", WireFormat.ChatCompletions),
            Arguments.of("xAI", ChatEndpoint.xAI(AUTH, "m"), "https://api.x.ai/v1", WireFormat.OpenResponses),
            Arguments.of("DeepSeek", ChatEndpoint.deepSeek(AUTH, "m"), "https://api.deepseek.com/v1", WireFormat.OpenResponses),
            Arguments.of("Mistral", ChatEndpoint.mistral(AUTH, "m"), "https://api.mistral.ai/v1", WireFormat.OpenResponses),
            Arguments.of(
                "Gemini compat",
                ChatEndpoint.geminiOpenAICompat(AUTH, "m"),
                "https://generativelanguage.googleapis.com/v1beta/openai",
                WireFormat.ChatCompletions,
            ),
            Arguments.of("Ollama", ChatEndpoint.ollama(model = "m"), "http://localhost:11434/v1", WireFormat.OpenResponses),
            Arguments.of("LM Studio", ChatEndpoint.lmStudio(model = "m"), "http://localhost:1234/v1", WireFormat.OpenResponses),
            Arguments.of(
                "Proxy",
                ChatEndpoint.proxy("https://chat.example.com/api", auth = AUTH, model = "m"),
                "https://chat.example.com/api",
                WireFormat.OpenResponses,
            ),
        )
    }
}
