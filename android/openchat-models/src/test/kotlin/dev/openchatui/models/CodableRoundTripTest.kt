package dev.openchatui.models

import java.time.Instant
import java.util.UUID
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CodableRoundTripTest {
    private val fixedDate: Instant = Instant.ofEpochSecond(1_765_000_000)

    private fun <T> roundTrip(serializer: KSerializer<T>, value: T): T =
        OpenChatJson.decodeFromString(serializer, OpenChatJson.encodeToString(serializer, value))

    @Test
    fun conversationWithEveryItemKindSurvivesPersistence() {
        val attachment = ChatAttachment(
            kind = ChatAttachment.Kind.Image,
            filename = "photo.jpg",
            mimeType = "image/jpeg",
            data = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()),
        )
        val conversation = ChatConversation(
            title = "Trip planning",
            items = listOf(
                MessageItem(id = "u1", role = MessageRole.User, parts = listOf(MessagePart.Text("Plan a trip"), MessagePart.Image(attachment)), createdAt = fixedDate),
                ReasoningItem(id = "r1", summary = listOf("Checking dates"), encryptedContent = "opaque==", startedAt = fixedDate, completedAt = fixedDate),
                ToolCallItem(id = "t1", callId = "call_1", name = "get_weather", argumentsJson = """{"city":"Lisbon"}""", origin = ToolOrigin.Mcp("srv"), approval = ToolApprovalState.AllowedOnce),
                ToolResultItem(id = "tr1", callId = "call_1", name = "get_weather", output = """{"temp":21}""", createdAt = fixedDate),
                ArtifactItem(id = "a1", kind = ArtifactKind.File, title = "Plan", mimeType = "text/csv", filename = "plan.csv", storage = ArtifactStorage.Data("a,b\n".toByteArray()), createdAt = fixedDate),
                MessageItem(
                    id = "m1",
                    role = MessageRole.Assistant,
                    parts = listOf(MessagePart.Text("Here's a plan."), MessagePart.Citation(Citation(id = "c1", title = "Guide", url = "https://example.com/guide"))),
                    createdAt = fixedDate,
                    feedback = MessageFeedback.Positive,
                    usage = TokenUsage(inputTokens = 10, outputTokens = 20, reasoningTokens = 5),
                    finishReason = FinishReason.Stop,
                ),
            ),
            createdAt = fixedDate,
            projectId = UUID.randomUUID(),
            isPinned = true,
            reasoningEffort = ReasoningEffort.High,
            previousResponseId = "resp_1",
            activeRunId = "resp_bg",
            lastEventSequence = 42,
        )
        assertEquals(conversation, roundTrip(ChatConversation.serializer(), conversation))
    }

    @Test
    fun persistedKeysMatchIosSpelling() {
        val conversation = ChatConversation(
            projectId = UUID.randomUUID(),
            previousResponseId = "r",
            activeRunId = "run",
            items = listOf(
                ToolCallItem(callId = "c", name = "n", argumentsJson = "{}", status = ItemStatus.InProgress, origin = ToolOrigin.Mcp("srv")),
            ),
        )
        val json = OpenChatJson.encodeToJsonElement(ChatConversation.serializer(), conversation).jsonObject
        assertTrue("projectID" in json && "previousResponseID" in json && "activeRunID" in json)
        val call = (json["items"] as JsonArray)[0].jsonObject
        assertEquals(JsonPrimitive("c"), call["callID"])
        assertEquals(JsonPrimitive("{}"), call["argumentsJSON"])
        assertEquals(JsonPrimitive("in_progress"), call["status"])
        assertEquals(JsonPrimitive("srv"), call["origin"]?.get("serverID"))
    }

    @Test
    fun encryptedReasoningIsPreservedVerbatim() {
        val blob = "gAAAAABn+/=="
        val decoded = roundTrip(ReasoningItem.serializer(), ReasoningItem(encryptedContent = blob, startedAt = fixedDate))
        assertEquals(blob, decoded.encryptedContent)
    }

    @Test
    fun datesKeepFractionalSecondsAndAcceptIosFormats() {
        val precise = Instant.parse("2025-12-06T05:46:40.123456789Z")
        val item = ToolResultItem(callId = "c", name = "n", output = "", createdAt = precise)
        assertEquals(precise, roundTrip(ToolResultItem.serializer(), item).createdAt)
        // Foundation's default JSONEncoder writes seconds since 2001-01-01.
        val fromReference = PayloadCoding.decode<ReminderActionPayload>("""{"action":"create","dueDate":0}""")
        assertEquals(Instant.parse("2001-01-01T00:00:00Z"), fromReference.dueDate)
        val fromPlainDate = PayloadCoding.decode<ReminderActionPayload>("""{"action":"create","dueDate":"2026-03-04"}""")
        assertEquals(Instant.parse("2026-03-04T00:00:00Z"), fromPlainDate.dueDate)
        val withOffset = PayloadCoding.parseDate(" 2026-03-04T10:00:00+02:00 ")
        assertEquals(Instant.parse("2026-03-04T08:00:00Z"), withOffset)
        assertNull(PayloadCoding.parseDate("next tuesday"))
    }

    @Test
    fun everyCapabilityPayloadRoundTrips() {
        val url = "https://example.com/a"
        fun <T> check(serializer: KSerializer<T>, value: T) =
            assertEquals(value, roundTrip(serializer, value), "Round trip failed for ${serializer.descriptor.serialName}")

        check(ChartPayload.serializer(), ChartPayload(kind = ChartPayload.Kind.Line, title = "Sales", xAxisLabel = "Month", series = listOf(ChartPayload.Series("A", listOf(ChartPayload.Point("Jan", 1.0, 2.0))))))
        check(MapPayload.serializer(), MapPayload(title = "Cafes", center = GeoCoordinate(38.7, -9.1), spanDegrees = 0.05, pins = listOf(MapPayload.Pin(id = "p", title = "Cafe", coordinate = GeoCoordinate(38.7, -9.1)))))
        check(PlaceListPayload.serializer(), PlaceListPayload(title = "Places", places = listOf(PlaceListPayload.Place(id = "1", name = "Park", rating = 4.5, imageUrl = url))))
        check(ImageCarouselPayload.serializer(), ImageCarouselPayload(images = listOf(ImageCarouselPayload.Image(id = "i", url = url, caption = "View"))))
        check(
            WeatherPayload.serializer(),
            WeatherPayload(
                locationName = "Lisbon",
                unit = TemperatureUnit.Celsius,
                current = WeatherPayload.Current(temperature = 21.0, condition = "Sunny", symbolName = "sun.max"),
                hourly = listOf(WeatherPayload.Hour(fixedDate, 20.0, "sun.max")),
                daily = listOf(WeatherPayload.Day(fixedDate, 24.0, 15.0, "sun.max")),
            ),
        )
        check(RecipePayload.serializer(), RecipePayload(title = "Soup", servings = 2, ingredients = listOf(RecipeIngredient(id = "i", name = "water", quantity = 1.0, unit = RecipeUnit.Liter)), steps = listOf(RecipeStep(id = "s", text = "Boil", timerSeconds = 60))))
        check(QuizPayload.serializer(), QuizPayload(title = "Capitals", questions = listOf(QuizPayload.Question(id = "q", prompt = "Capital of France?", choices = listOf("Paris", "Rome"), correctIndex = 0)), flashcards = listOf(QuizPayload.Flashcard("f", "A", "B"))))
        check(StepCardPayload.serializer(), StepCardPayload(title = "Setup", steps = listOf(StepCardPayload.Step(id = "s", title = "Plug in", detail = "Connect the cable."))))
        check(LinkPreviewPayload.serializer(), LinkPreviewPayload(url = url, title = "Example", snippet = "Snippet"))
        check(MessageDraftPayload.serializer(), MessageDraftPayload(channel = MessageDraftPayload.Channel.Email, approach = "Friendly", recipients = listOf("a@example.com"), subject = "Hi", body = "Hello"))
        check(TranslationPayload.serializer(), TranslationPayload("Hello", "English", "Hola", "Spanish"))
        check(SportsPayload.serializer(), SportsPayload(kind = SportsPayload.Kind.Scoreboard, league = "NBA", games = listOf(SportsPayload.Game(id = "g", home = SportsPayload.Team("Home"), away = SportsPayload.Team("Away"), homeScore = 100, awayScore = 98, status = SportsPayload.Game.Status.Final))))
        check(ProductCardPayload.serializer(), ProductCardPayload(layout = ProductCardPayload.Layout.Comparison, products = listOf(ProductCardPayload.Product(id = "p", name = "Headphones", price = "$99", highlights = listOf("Quiet")))))
        check(ReminderActionPayload.serializer(), ReminderActionPayload(action = ReminderActionPayload.Action.Create, title = "Call mom", dueDate = fixedDate))
        check(CalendarActionPayload.serializer(), CalendarActionPayload(action = CalendarActionPayload.Action.Create, title = "Lunch", startDate = fixedDate, endDate = fixedDate.plusSeconds(3_600)))
        check(InteractiveWidgetPayload.serializer(), InteractiveWidgetPayload(title = "Calculator", html = "<p>Hi</p>"))
        check(ArtifactPayload.serializer(), ArtifactPayload(title = "Page", contentType = ArtifactPayload.ContentType.Html, content = "<h1>Hi</h1>"))
        check(FilePayload.serializer(), FilePayload(filename = "data.csv", mimeType = "text/csv", base64Data = java.util.Base64.getEncoder().encodeToString("a,b".toByteArray())))
    }

    @Test
    fun cardArtifactDecodesFromPayloadOrInlineStorage() {
        val payload = TranslationPayload("Hello", "English", "Hola", "Spanish")
        val card = ArtifactItem.card(CapabilityId.TRANSLATION, "Translation", payload)
        assertEquals(ArtifactKind.InlineWidget, card.kind)
        assertEquals(CapabilityId.TRANSLATION, card.capabilityId)
        assertEquals(payload, card.decodePayload<TranslationPayload>())
        assertEquals(payload, card.copy(payload = null).decodePayload<TranslationPayload>())
    }

    @Test
    fun unknownFinishReasonDecodesInsteadOfFailing() {
        val decoded = OpenChatJson.decodeFromString(ListSerializer(FinishReason.serializer()), """["stop","something_new","tool_calls"]""")
        assertEquals(listOf(FinishReason.Stop, FinishReason.Unknown, FinishReason.ToolCalls), decoded)
    }

    @Test
    fun providerFinishReasonsMapToCanonicalCases() {
        assertEquals(FinishReason.Stop, FinishReason.fromProvider("end_turn"))
        assertEquals(FinishReason.Length, FinishReason.fromProvider("max_tokens"))
        assertEquals(FinishReason.ToolCalls, FinishReason.fromProvider("tool_use"))
        assertEquals(FinishReason.ContentFilter, FinishReason.fromProvider("SAFETY"))
        assertEquals(FinishReason.Stop, FinishReason.fromProvider(null))
        assertEquals(FinishReason.Unknown, FinishReason.fromProvider("weird"))
    }

    @Test
    fun toolSchemaEncodesAsJsonSchema() {
        val tool = ChatToolDefinition(
            name = "get_weather",
            description = "Gets the weather.",
            parameters = JsonSchemaValue.Object(
                properties = mapOf(
                    "city" to JsonSchemaValue.String(description = "City name"),
                    "unit" to JsonSchemaValue.String(enumValues = listOf("c", "f")),
                ),
                required = listOf("city"),
            ),
        )
        val schema = tool.parameters.jsonValue
        assertEquals(JsonPrimitive("object"), schema["type"])
        assertEquals(jsonArrayOf(JsonPrimitive("city")), schema["required"])
        assertEquals(jsonArrayOf(JsonPrimitive("c"), JsonPrimitive("f")), schema["properties"]?.get("unit")?.get("enum"))
        assertEquals(JsonPrimitive(false), schema["additionalProperties"])

        val decoded = roundTrip(ChatToolDefinition.serializer(), tool)
        assertEquals(schema, decoded.parameters.jsonValue)
    }

    @Test
    fun jsonValueKeepsIntegersIntegral() {
        val value = jsonObjectOf(
            "count" to jsonOf(3),
            "ratio" to jsonOf(0.5),
            "name" to jsonOf("x"),
            "flag" to jsonOf(true),
            "none" to JsonNull,
        )
        assertEquals("""{"count":3,"flag":true,"name":"x","none":null,"ratio":0.5}""", value.jsonString())
        assertEquals(value, parseJsonValue(value.jsonString()))
        assertEquals("[3,-2]", jsonArrayOf(jsonOf(3.0), jsonOf(-2.0)).jsonString())
        assertEquals("\"a/b\\\"c\"", jsonOf("a/b\"c").jsonString())
    }

    @Test
    fun jsonValueAccessorsAreTypeStrict() {
        val value = parseJsonValue("""{"s":"1","n":2.5,"b":true,"a":[1],"o":{}}""")!!
        assertEquals("1", value["s"]?.stringValue)
        assertNull(value["s"]?.doubleValue)
        assertEquals(2.5, value["n"]?.doubleValue)
        assertEquals(2, value["n"]?.intValue)
        assertNull(value["n"]?.stringValue)
        assertEquals(true, value["b"]?.boolValue)
        assertNull(value["b"]?.doubleValue)
        assertEquals(jsonOf(1), value["a"]?.get(0))
        assertNull(value["a"]?.get(5))
        assertNull(value["missing"])
        assertTrue(value["o"]?.objectValue?.isEmpty() == true)
    }

    @Test
    fun jsonValueParseRejectsMalformedInput() {
        assertNull(parseJsonValue("{\"a\":"))
        assertNull(parseJsonValue(""))
        assertNull(parseJsonValue(byteArrayOf(0xFF.toByte(), 0xFE.toByte())))
    }

    @Test
    fun serverSideOriginsAreExcludedFromReplay() {
        assertFalse(ToolOrigin.Client.isServerSide)
        assertTrue(ToolOrigin.Server.isServerSide)
        assertTrue(ToolOrigin.Mcp("srv").isServerSide)
        val items = listOf(
            ToolCallItem(callId = "client", name = "a", argumentsJson = "{}"),
            ToolCallItem(callId = "hosted", name = "web_search", argumentsJson = "{}", origin = ToolOrigin.Server),
            ToolCallItem(callId = "remote", name = "lookup", argumentsJson = "{}", origin = ToolOrigin.Mcp("srv")),
            MessageItem(role = MessageRole.User, text = "hi"),
        )
        assertEquals(setOf("hosted", "remote"), items.serverToolCallIds)
    }

    @Test
    fun emptyReasoningHasNoVisibleContent() {
        assertFalse(ReasoningItem(summary = emptyList(), content = "").hasVisibleContent)
        assertFalse(ReasoningItem(summary = listOf("  ", "\n"), content = " \n ").hasVisibleContent)
        assertFalse(ReasoningItem(encryptedContent = "opaque").hasVisibleContent)
        assertTrue(ReasoningItem(content = "Thinking").hasVisibleContent)
        assertEquals("Plan", ReasoningItem(summary = listOf("Plan"), content = "raw").displayText)
    }

    @Test
    fun appendTextMergesIntoTrailingTextPart() {
        var message = MessageItem(role = MessageRole.Assistant, parts = emptyList())
        message = message.appendingText("Hel").appendingText("lo")
        assertEquals(listOf<MessagePart>(MessagePart.Text("Hello")), message.parts)
        message = message.copy(parts = message.parts + MessagePart.Citation(Citation(title = "Source")))
        message = message.appendingText(" again")
        assertEquals(3, message.parts.size)
        assertEquals("Hello again", message.text)
    }

    @Test
    fun suggestedTitleIsShortAndCollapsesWhitespace() {
        assertEquals("Plan a trip", ChatConversation.suggestedTitle("  Plan\n\na   trip "))
        assertEquals(ChatConversation.UNTITLED, ChatConversation.suggestedTitle("   "))
        val title = ChatConversation.suggestedTitle("word ".repeat(30))
        assertTrue(title.length <= 49)
        assertTrue(title.endsWith("…"))
    }

    @Test
    fun citationAndLinkDomainsDropWww() {
        assertEquals("example.com", Citation(title = "t", url = "https://www.example.com/x").domain)
        assertNull(Citation(title = "t", url = "not a url").domain)
        assertEquals("news.example.org", LinkPreviewPayload(url = "https://news.example.org/a", title = "t").domain)
    }

    @Test
    fun filePayloadRejectsInvalidBase64() {
        assertNull(FilePayload(filename = "x.bin", mimeType = "application/octet-stream", base64Data = "%%%").data)
        assertEquals("csv", FilePayload(filename = "Data.CSV", mimeType = "text/csv").fileExtension)
        assertEquals("", FilePayload(filename = ".env", mimeType = "text/plain").fileExtension)
    }
}
