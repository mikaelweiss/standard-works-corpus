package dev.openchatui.core

import dev.openchatui.models.ApprovalDecision
import dev.openchatui.models.ArtifactItem
import dev.openchatui.models.ArtifactKind
import dev.openchatui.models.ArtifactStorage
import dev.openchatui.models.ApprovalPolicy
import dev.openchatui.models.ChatConversation
import dev.openchatui.models.ChatError
import dev.openchatui.models.ChatSkill
import dev.openchatui.models.ChatStreamEvent
import dev.openchatui.models.Citation
import dev.openchatui.models.FinishReason
import dev.openchatui.models.ItemStatus
import dev.openchatui.models.MessageFeedback
import dev.openchatui.models.MessageRole
import dev.openchatui.models.ReasoningEffort
import dev.openchatui.models.ReasoningItem
import dev.openchatui.models.TokenUsage
import dev.openchatui.models.ToolApprovalState
import dev.openchatui.models.get
import dev.openchatui.models.message
import dev.openchatui.models.parseJsonValue
import dev.openchatui.models.reasoning
import dev.openchatui.models.stringValue
import dev.openchatui.models.toolCall
import dev.openchatui.models.toolResult
import dev.openchatui.transports.ChatRequest
import dev.openchatui.transports.ChatTransport
import dev.openchatui.transports.HistoryMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatSessionTest {
    private val ChatSession.current: ChatConversation get() = conversation.value

    private fun errorCode(output: String): String? = parseJsonValue(output)?.get("error")?.stringValue

    @Test
    fun `sending a message appends the user and assistant items, titles the chat, and saves it`() = runTest {
        val store = InMemoryConversationStore()
        val (session, transport) = makeSession(listOf(reply("Hello there.")), store = store)

        session.perform(ChatSessionCommand.SendMessage("  Plan a trip to Lisbon  "))

        val messages = session.current.messages
        assertEquals(listOf(MessageRole.User, MessageRole.Assistant), messages.map { it.role })
        assertEquals("Plan a trip to Lisbon", messages[0].text)
        assertEquals("Hello there.", messages[1].text)
        assertEquals(ItemStatus.Completed, messages[1].status)
        assertEquals(FinishReason.Stop, messages[1].finishReason)
        assertEquals("Plan a trip to Lisbon", session.current.title)
        assertFalse(session.isGenerating.value)
        assertEquals(1, transport.requests.size)
        assertEquals("test-model", transport.requests[0].model)

        val saved = store.loadConversations()
        assertEquals(2, saved.first().messages.size)
    }

    @Test
    fun `blank messages are ignored`() = runTest {
        val (session, transport) = makeSession(emptyList())
        session.perform(ChatSessionCommand.SendMessage("   \n "))
        assertTrue(session.current.items.isEmpty())
        assertTrue(transport.requests.isEmpty())
    }

    @Test
    fun `instructions combine base, project, and enabled skills only`() = runTest {
        val configuration = ChatSessionConfiguration(
            model = "m",
            baseInstructions = "Be brief.",
            projectInstructions = "Project: garden.",
            skills = listOf(
                ChatSkill(id = "a", name = "A", summary = "", instructions = "Use metric.", isEnabled = true),
                ChatSkill(id = "b", name = "B", summary = "", instructions = "Disabled skill.", isEnabled = false),
            ),
        )
        val (session, transport) = makeSession(emptyList(), configuration = configuration)
        session.perform(ChatSessionCommand.SendMessage("Hi"))
        assertEquals("Be brief.\n\nProject: garden.\n\nUse metric.", transport.requests.first().instructions)
    }

    @Test
    fun `enabling a skill adds its instructions to the next request, and unknown skills are ignored`() = runTest {
        val configuration = ChatSessionConfiguration(
            model = "m",
            skills = listOf(ChatSkill(id = "research", name = "Deep research", summary = "", instructions = "Cite sources.")),
        )
        val (session, transport) = makeSession(emptyList(), configuration = configuration)

        session.perform(ChatSessionCommand.SetSkillEnabled("missing", true))
        session.perform(ChatSessionCommand.SetSkillEnabled("research", true))
        session.perform(ChatSessionCommand.SendMessage("Hi"))
        session.perform(ChatSessionCommand.SetSkillEnabled("research", false))
        session.perform(ChatSessionCommand.SendMessage("Again"))

        assertEquals(listOf("Cite sources.", null), transport.requests.map { it.instructions })
        assertEquals(listOf("research"), session.configuration.value.skills.map { it.id })
    }

    @Test
    fun `multi-step tool loop runs two tool rounds, then the final answer`() = runTest {
        val log = ExecutionLog()
        val capability = TestCapability("search", listOf("search", "fetch"), ApprovalPolicy.AlwaysAllow, log)
        val (session, transport) = makeSession(
            listOf(
                toolReply("search" to """{"q":"tides"}"""),
                toolReply("fetch" to """{"id":1}"""),
                reply("High tide is at 6 PM."),
            ),
            capabilities = listOf(capability),
        )

        session.perform(ChatSessionCommand.SendMessage("When is high tide?"))

        assertEquals(listOf("search", "fetch"), log.tools)
        assertEquals(3, transport.requests.size)
        val secondRequestResults = transport.requests[1].items.mapNotNull { it.toolResult }
        assertEquals(listOf("search"), secondRequestResults.map { it.name })
        assertTrue(secondRequestResults.first().output.contains(""""ok":true"""))
        val thirdRequestResults = transport.requests[2].items.mapNotNull { it.toolResult }
        assertEquals(listOf("search", "fetch"), thirdRequestResults.map { it.name })
        assertEquals("High tide is at 6 PM.", session.current.messages.last().text)
        assertTrue(transport.requests.all { request -> request.tools.map { it.name } == listOf("search", "fetch") })
    }

    @Test
    fun `the tool loop stops after the configured number of rounds`() = runTest {
        val log = ExecutionLog()
        val capability = TestCapability("loop", listOf("again"), ApprovalPolicy.AlwaysAllow, log)
        val (session, transport) = makeSession(
            List(5) { toolReply("again" to "{}") },
            capabilities = listOf(capability),
            configuration = ChatSessionConfiguration(model = "m", maxToolIterations = 2),
        )

        session.perform(ChatSessionCommand.SendMessage("Loop"))

        assertEquals(2, log.tools.size)
        assertEquals(3, transport.requests.size)
        assertFalse(session.isGenerating.value)
        // Every call must have a result so the next request is valid.
        val calls = session.current.items.mapNotNull { it.toolCall?.callId }.toSet()
        val results = session.current.items.mapNotNull { it.toolResult?.callId }.toSet()
        assertEquals(calls, results)
    }

    @Test
    fun `ask policy suspends the turn until Allow once`() = runTest {
        val log = ExecutionLog()
        val capability = TestCapability("reminders", listOf("create_reminder"), ApprovalPolicy.Ask, log)
        val (session, transport) = makeSession(
            listOf(
                toolReply("create_reminder" to """{"title":"Call mom"}"""),
                reply("Done."),
                toolReply("create_reminder" to """{"title":"Water plants"}"""),
            ),
            capabilities = listOf(capability),
        )

        session.perform(ChatSessionCommand.SendMessage("Remind me to call mom"))

        assertFalse(session.isGenerating.value)
        assertEquals(1, session.pendingApprovals.size)
        assertEquals("Run create_reminder", session.pendingApprovals.first().approvalSummary)
        assertEquals("reminders", session.pendingApprovals.first().capabilityId)
        assertTrue(log.tools.isEmpty())
        assertEquals(1, transport.requests.size)

        val callId = session.pendingApprovals[0].callId
        session.perform(ChatSessionCommand.ResolveApproval(callId, ApprovalDecision.AllowOnce))

        assertEquals(listOf("create_reminder"), log.tools)
        assertTrue(session.pendingApprovals.isEmpty())
        assertEquals(ToolApprovalState.AllowedOnce, session.current.items.firstNotNullOf { it.toolCall }.approval)
        assertEquals("Done.", session.current.messages.last().text)

        // Allow once doesn't carry over to the next call.
        session.perform(ChatSessionCommand.SendMessage("And to water plants"))
        assertEquals(1, session.pendingApprovals.size)
        assertEquals(1, log.tools.size)
    }

    @Test
    fun `always allow runs the call and later calls to the same tool without asking`() = runTest {
        val log = ExecutionLog()
        val capability = TestCapability("calendar", listOf("add_event"), ApprovalPolicy.Ask, log)
        val (session, _) = makeSession(
            listOf(
                toolReply("add_event" to """{"n":1}"""),
                reply("Added."),
                toolReply("add_event" to """{"n":2}"""),
                reply("Added again."),
            ),
            capabilities = listOf(capability),
        )

        session.perform(ChatSessionCommand.SendMessage("Add lunch"))
        val callId = session.pendingApprovals[0].callId
        session.perform(ChatSessionCommand.ResolveApproval(callId, ApprovalDecision.AllowAlways))
        assertEquals(setOf("add_event"), session.alwaysAllowedTools.value)

        session.perform(ChatSessionCommand.SendMessage("Add dinner"))
        assertTrue(session.pendingApprovals.isEmpty())
        assertEquals(listOf("add_event", "add_event"), log.tools)
        assertEquals(ToolApprovalState.AllowedAlways, session.current.items.mapNotNull { it.toolCall }.last().approval)
        assertEquals("Added again.", session.current.messages.last().text)
    }

    @Test
    fun `declining sends a refusal back to the model and appends its reply`() = runTest {
        val log = ExecutionLog()
        val capability = TestCapability("location", listOf("get_location"), ApprovalPolicy.Ask, log)
        val (session, transport) = makeSession(
            listOf(toolReply("get_location" to "{}"), reply("No problem. Which city are you in?")),
            capabilities = listOf(capability),
        )

        session.perform(ChatSessionCommand.SendMessage("Weather near me?"))
        val callId = session.pendingApprovals[0].callId
        session.perform(ChatSessionCommand.ResolveApproval(callId, ApprovalDecision.Decline))

        assertTrue(log.tools.isEmpty())
        assertEquals(ToolApprovalState.Declined, session.current.items.firstNotNullOf { it.toolCall }.approval)
        val refusal = transport.requests.last().items.firstNotNullOf { it.toolResult }
        assertEquals(callId, refusal.callId)
        assertTrue(refusal.isError)
        assertEquals("declined", errorCode(refusal.output))
        assertEquals("No problem. Which city are you in?", session.current.messages.last().text)
        assertNull(session.lastError.value)
    }

    @Test
    fun `never policy blocks the call without asking or running it`() = runTest {
        val log = ExecutionLog()
        val capability = TestCapability("health", listOf("read_steps"), ApprovalPolicy.Never, log)
        val (session, transport) = makeSession(
            listOf(toolReply("read_steps" to "{}"), reply("I can't read that.")),
            capabilities = listOf(capability),
        )

        session.perform(ChatSessionCommand.SendMessage("Steps today?"))

        assertTrue(session.pendingApprovals.isEmpty())
        assertTrue(log.tools.isEmpty())
        assertEquals(ToolApprovalState.Blocked, session.current.items.firstNotNullOf { it.toolCall }.approval)
        val result = transport.requests.last().items.firstNotNullOf { it.toolResult }
        assertEquals("blocked", errorCode(result.output))
    }

    @Test
    fun `per-tool policy override beats the capability default`() {
        val registry = CapabilityRegistry(listOf(TestCapability("x", listOf("t"), ApprovalPolicy.AlwaysAllow, ExecutionLog())))
        registry.setPolicy(ApprovalPolicy.Ask, forTool = "t")
        assertEquals(ApprovalPolicy.Ask, registry.policyForTool("t"))
        registry.setPolicy(null, forTool = "t")
        assertEquals(ApprovalPolicy.AlwaysAllow, registry.policyForTool("t"))
        assertEquals(ApprovalPolicy.Ask, registry.policyForTool("unknown"))
    }

    @Test
    fun `unknown tools get an error result instead of crashing the loop`() = runTest {
        val (session, transport) = makeSession(listOf(toolReply("missing_tool" to "{}"), reply("Sorry.")))
        // Unknown tools have no capability, so the default policy is "ask".
        session.perform(ChatSessionCommand.SendMessage("Go"))
        val callId = session.pendingApprovals.first().callId
        session.perform(ChatSessionCommand.ResolveApproval(callId, ApprovalDecision.AllowOnce))
        val result = transport.requests.last().items.firstNotNullOf { it.toolResult }
        assertTrue(result.isError)
        assertEquals("unknown_tool", errorCode(result.output))
    }

    @Test
    fun `tool artifacts are appended and listed in activity, newest first`() = runTest {
        val log = ExecutionLog()
        val capability = TestCapability("files", listOf("export"), ApprovalPolicy.AlwaysAllow, log, artifactTitle = "Export")
        val (session, _) = makeSession(
            listOf(toolReply("export" to "{}"), reply("Here is your file.")),
            capabilities = listOf(capability),
        )
        session.perform(ChatSessionCommand.SendMessage("Export"))
        assertEquals(listOf("Export"), session.activityItems.map { it.title })
        assertEquals(1, session.files.size)
        val result = session.current.items.firstNotNullOf { it.toolResult }
        assertEquals(session.activityItems.map { it.id }, result.artifactIds)
    }

    @Test
    fun `disabled capabilities' tools are stripped from requests`() = runTest {
        val log = ExecutionLog()
        val (session, transport) = makeSession(
            emptyList(),
            capabilities = listOf(
                TestCapability("on", listOf("on_tool"), ApprovalPolicy.AlwaysAllow, log),
                TestCapability("off", listOf("off_tool"), ApprovalPolicy.AlwaysAllow, log),
            ),
        )
        session.capabilities.setEnabled("off", false)
        assertNull(session.capabilities.capabilityForTool("off_tool"))

        session.perform(ChatSessionCommand.SendMessage("Hi"))
        assertEquals(listOf("on_tool"), transport.requests.first().tools.map { it.name })
    }

    @Test
    fun `stop keeps the partial answer as incomplete and shows no error`() = runTest {
        val (session, _) = makeSession(
            listOf(stall(ChatStreamEvent.ResponseStarted(null, "m"), ChatStreamEvent.TextDelta("msg_1", "Partial "))),
        )

        session.send(ChatSessionCommand.SendMessage("Write an essay"))
        runCurrent()
        assertEquals("Partial ", session.current.messages.last().text)
        assertTrue(session.isGenerating.value)

        session.perform(ChatSessionCommand.StopGeneration)

        assertFalse(session.isGenerating.value)
        assertNull(session.lastError.value)
        val last = session.current.messages.last()
        assertEquals(MessageRole.Assistant, last.role)
        assertEquals("Partial ", last.text)
        assertEquals(ItemStatus.Incomplete, last.status)
    }

    @Test
    fun `stopping before any text arrives leaves no empty assistant bubble`() = runTest {
        val (session, _) = makeSession(listOf(stall(ChatStreamEvent.ResponseStarted(null, "m"))))
        session.send(ChatSessionCommand.SendMessage("Hi"))
        runCurrent()
        assertTrue(session.isGenerating.value)
        session.perform(ChatSessionCommand.StopGeneration)
        assertFalse(session.isGenerating.value)
        assertEquals(listOf(MessageRole.User), session.current.messages.map { it.role })
    }

    @Test
    fun `regenerate replaces everything after the last user message`() = runTest {
        val (session, transport) = makeSession(listOf(reply("First answer."), reply("Second answer.")))
        session.perform(ChatSessionCommand.SendMessage("Question"))
        session.perform(ChatSessionCommand.Regenerate)

        assertEquals(listOf("Question", "Second answer."), session.current.messages.map { it.text })
        assertEquals(2, transport.requests.size)
        assertEquals(1, transport.requests[1].items.size)
    }

    @Test
    fun `edit and resend replaces the text and drops later items`() = runTest {
        val (session, transport) = makeSession(listOf(reply("About cats."), reply("About dogs.")))
        session.perform(ChatSessionCommand.SendMessage("Tell me about cats"))
        val userId = session.current.messages.first().id
        session.perform(ChatSessionCommand.EditAndResend(userId, "Tell me about dogs"))

        assertEquals(listOf("Tell me about dogs", "About dogs."), session.current.messages.map { it.text })
        assertEquals(listOf("Tell me about dogs"), transport.requests.last().items.mapNotNull { it.message }.map { it.text })
    }

    @Test
    fun `failures set a plain-language error and keep partial text`() = runTest {
        val (session, _) = makeSession(
            listOf(failure(ChatError.http(429, """{"error":"rate"}"""), ChatStreamEvent.TextDelta("m1", "Half"))),
        )
        session.perform(ChatSessionCommand.SendMessage("Hi"))

        val error = checkNotNull(session.lastError.value)
        assertEquals(ChatError.Kind.RateLimited, error.kind)
        assertFalse(error.userMessage.contains("429"))
        assertEquals("Half", session.current.messages.last().text)
        assertEquals(ItemStatus.Incomplete, session.current.messages.last().status)

        session.perform(ChatSessionCommand.DismissError)
        assertNull(session.lastError.value)
    }

    @Test
    fun `keeps the provider's reasoning item`() = runTest {
        val item = kotlinx.serialization.json.Json.parseToJsonElement("""{"id":"rs_1","type":"reasoning","signature":"sig"}""")
        val first = events(
            ChatStreamEvent.ResponseStarted(null, "m"),
            ChatStreamEvent.ReasoningTextDelta("rs_1", "Thinking."),
            ChatStreamEvent.ReasoningCompleted(ReasoningItem(id = "rs_1", content = "Thinking.", providerItem = item)),
            ChatStreamEvent.TextDelta("msg_1", "Done."),
            ChatStreamEvent.Completed(null, FinishReason.Stop),
        )
        val (session, _) = makeSession(listOf(first))
        session.perform(ChatSessionCommand.SendMessage("Hi"))
        assertEquals(item, session.current.items.mapNotNull { it.reasoning }.first().providerItem)
    }

    @Test
    fun `reasoning with nothing to show never appears in visible items`() = runTest {
        val first = events(
            ChatStreamEvent.ResponseStarted(null, "m"),
            // Whitespace-only summary and no encrypted content: dropped entirely.
            ChatStreamEvent.ReasoningSummaryDelta("rs_empty", "  \n"),
            ChatStreamEvent.ReasoningCompleted(ReasoningItem(id = "rs_empty")),
            // No visible text but encrypted content: kept for round-trip, hidden from the UI.
            ChatStreamEvent.ReasoningCompleted(ReasoningItem(id = "rs_secret", encryptedContent = "opaque")),
            // Visible summary: shown.
            ChatStreamEvent.ReasoningSummaryDelta("rs_shown", "Comparing options"),
            ChatStreamEvent.ReasoningCompleted(ReasoningItem(id = "rs_shown")),
            ChatStreamEvent.TextDelta("msg", "Answer"),
            ChatStreamEvent.Completed(null, FinishReason.Stop),
        )
        val (session, transport) = makeSession(listOf(first, reply("Next")))
        session.perform(ChatSessionCommand.SendMessage("Think"))

        assertEquals(listOf("rs_secret", "rs_shown"), session.current.items.mapNotNull { it.reasoning }.map { it.id })
        val visibleReasoning = session.visibleItems.mapNotNull { it.reasoning }
        assertEquals(listOf("rs_shown"), visibleReasoning.map { it.id })
        assertTrue(visibleReasoning.all { it.hasVisibleContent })
        assertEquals("Comparing options", session.current.items.mapNotNull { it.reasoning }.first { it.id == "rs_shown" }.summaryText)

        session.perform(ChatSessionCommand.SendMessage("More"))
        val resent = transport.requests[1].items.mapNotNull { it.reasoning }
        assertEquals("opaque", resent.first { it.id == "rs_secret" }.encryptedContent)
    }

    @Test
    fun `stateful history sends only new items with the previous response ID`() = runTest {
        val configuration = ChatSessionConfiguration(model = "m", historyMode = HistoryMode.StatefulPreviousResponseId)
        val (session, transport) = makeSession(
            listOf(reply("One", responseId = "resp_1"), reply("Two", responseId = "resp_2")),
            configuration = configuration,
        )
        session.perform(ChatSessionCommand.SendMessage("First"))
        session.perform(ChatSessionCommand.SendMessage("Second"))

        assertNull(transport.requests[0].previousResponseId)
        assertEquals(1, transport.requests[0].items.size)
        assertEquals("resp_1", transport.requests[1].previousResponseId)
        assertEquals(listOf("Second"), transport.requests[1].items.mapNotNull { it.message }.map { it.text })
        assertEquals("resp_2", session.current.previousResponseId)
    }

    @Test
    fun `usage and citations attach to the assistant message`() = runTest {
        val citation = Citation(id = "c1", title = "Source", url = "https://example.com")
        val (session, _) = makeSession(
            listOf(
                events(
                    ChatStreamEvent.TextDelta("m", "Fact."),
                    ChatStreamEvent.Citation("m", citation),
                    ChatStreamEvent.Usage(TokenUsage(inputTokens = 10, outputTokens = 5)),
                    ChatStreamEvent.Completed(null, FinishReason.Stop),
                ),
            ),
        )
        session.perform(ChatSessionCommand.SendMessage("Cite"))
        val message = session.current.messages.last()
        assertEquals(listOf(citation), message.citations)
        assertEquals(15, message.usage?.totalTokens)
    }

    @Test
    fun `feedback, model, and reasoning effort commands update state`() = runTest {
        val (session, _) = makeSession(emptyList())
        session.perform(ChatSessionCommand.SendMessage("Hi"))
        val assistantId = session.current.messages.last().id
        session.perform(ChatSessionCommand.SetFeedback(assistantId, MessageFeedback.Positive))
        session.perform(ChatSessionCommand.SetModel("other-model"))
        session.perform(ChatSessionCommand.SetReasoningEffort(ReasoningEffort.High))
        assertEquals(MessageFeedback.Positive, session.current.messages.last().feedback)
        assertEquals("other-model", session.configuration.value.model)
        assertEquals("other-model", session.current.modelId)
        assertEquals(ReasoningEffort.High, session.configuration.value.reasoningEffort)
    }

    @Test
    fun `renaming an artifact saves its trimmed title and ignores blank ones`() = runTest {
        val store = InMemoryConversationStore()
        val artifact = ArtifactItem(kind = ArtifactKind.Artifact, title = "Draft", mimeType = "text/markdown", storage = ArtifactStorage.Inline("# Hi"))
        val (session, _) = makeSession(emptyList(), store = store, conversation = ChatConversation(items = listOf(artifact)))
        session.perform(ChatSessionCommand.RenameArtifact(artifact.id, "  Trip plan "))
        session.perform(ChatSessionCommand.RenameArtifact(artifact.id, "   "))
        assertEquals("Trip plan", (session.current.items.single() as ArtifactItem).title)
        assertEquals("Trip plan", (store.loadConversations().single().items.single() as? ArtifactItem)?.title)
    }

    @Test
    fun `incognito sessions never write to the store`() = runTest {
        val store = InMemoryConversationStore()
        val (session, _) = makeSession(emptyList(), store = store, conversation = ChatConversation(isIncognito = true))
        session.perform(ChatSessionCommand.SendMessage("Secret question"))
        assertEquals(2, session.current.messages.size)
        assertTrue(store.loadConversations().isEmpty())
    }

    @Test
    fun `search is case- and diacritic-insensitive and counts matches`() = runTest {
        val (session, _) = makeSession(listOf(reply("Café culture. More CAFE talk and cafe ideas.")))
        session.perform(ChatSessionCommand.SendMessage("Tell me about cafes"))

        val matches = session.search("café")
        assertEquals(2, matches.size)
        val assistant = matches.first { it.role == MessageRole.Assistant }
        assertEquals(3, assistant.matchCount)
        assertTrue(assistant.snippet.contains("Café", ignoreCase = true))
        assertTrue(session.search("   ").isEmpty())
        assertTrue(session.search("zebra").isEmpty())
    }

    @Test
    fun `search snippets cut long text with ellipses and keep accented matches intact`() = runTest {
        val text = "x".repeat(60) + " Crème brûlée\nrecipe " + "y".repeat(60)
        val (session, _) = makeSession(listOf(reply(text)))
        session.perform(ChatSessionCommand.SendMessage("Dessert"))

        val match = session.search("BRULEE").single()
        assertTrue(match.snippet.startsWith("…"))
        assertTrue(match.snippet.endsWith("…"))
        assertTrue(match.snippet.contains("Crème brûlée recipe"))
        assertFalse(match.snippet.contains("\n"))
    }

    @Test
    fun `outline lists each prompt and the headings in answers`() = runTest {
        val reply = "# Overview\nIntro\n\n## Step **one**\nText\n\n```\n# not a heading\n```"
        val (session, _) = makeSession(listOf(reply(reply)))
        session.perform(ChatSessionCommand.SendMessage("Explain it"))

        val outline = session.outline
        assertEquals(listOf("Explain it", "Overview", "Step one"), outline.map { it.title })
        assertEquals(
            listOf(OutlineEntry.Kind.Turn, OutlineEntry.Kind.Heading(1), OutlineEntry.Kind.Heading(2)),
            outline.map { it.kind },
        )
        assertEquals(outline.size, outline.map { it.id }.toSet().size)
    }

    @Test
    fun `stopping cancels the transport flow`() = runTest {
        var cancelled = false
        val transport = object : ChatTransport {
            override fun stream(request: ChatRequest): Flow<ChatStreamEvent> = flow {
                emit(ChatStreamEvent.TextDelta("m", "Partial"))
                try {
                    awaitCancellation()
                } finally {
                    cancelled = true
                }
            }
        }
        val session = ChatSession(backgroundScope, transport = transport, configuration = ChatSessionConfiguration(model = "m"))
        session.send(ChatSessionCommand.SendMessage("Hi"))
        runCurrent()
        assertTrue(session.isGenerating.value)
        assertFalse(cancelled)

        session.perform(ChatSessionCommand.StopGeneration)

        assertTrue(cancelled)
        assertFalse(session.isGenerating.value)
        assertEquals(ItemStatus.Incomplete, session.current.messages.last().status)
    }
}
