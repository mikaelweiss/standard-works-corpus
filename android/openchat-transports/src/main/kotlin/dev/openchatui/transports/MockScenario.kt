package dev.openchatui.transports

import dev.openchatui.models.ArtifactItem
import dev.openchatui.models.ArtifactKind
import dev.openchatui.models.ArtifactPayload
import dev.openchatui.models.ArtifactStorage
import dev.openchatui.models.CapabilityId
import dev.openchatui.models.ChartPayload
import dev.openchatui.models.ChatAttachment
import dev.openchatui.models.ChatConversation
import dev.openchatui.models.ChatItem
import dev.openchatui.models.ChatProject
import dev.openchatui.models.ChatStreamEvent
import dev.openchatui.models.FilePayload
import dev.openchatui.models.FinishReason
import dev.openchatui.models.GeoCoordinate
import dev.openchatui.models.ImageCarouselPayload
import dev.openchatui.models.InteractiveWidgetPayload
import dev.openchatui.models.ItemStatus
import dev.openchatui.models.JsonValue
import dev.openchatui.models.LinkPreviewPayload
import dev.openchatui.models.MapPayload
import dev.openchatui.models.MessageDraftPayload
import dev.openchatui.models.MessageItem
import dev.openchatui.models.MessagePart
import dev.openchatui.models.MessageRole
import dev.openchatui.models.PayloadCoding
import dev.openchatui.models.PlaceListPayload
import dev.openchatui.models.ProductCardPayload
import dev.openchatui.models.QuizPayload
import dev.openchatui.models.ReasoningEffort
import dev.openchatui.models.ReasoningItem
import dev.openchatui.models.RecipeIngredient
import dev.openchatui.models.RecipePayload
import dev.openchatui.models.RecipeStep
import dev.openchatui.models.RecipeUnit
import dev.openchatui.models.SportsPayload
import dev.openchatui.models.StepCardPayload
import dev.openchatui.models.TemperatureUnit
import dev.openchatui.models.ToolApprovalState
import dev.openchatui.models.ToolCallItem
import dev.openchatui.models.ToolResultItem
import dev.openchatui.models.TranslationPayload
import dev.openchatui.models.WeatherPayload
import dev.openchatui.models.jsonString
import java.time.Instant
import java.util.Base64
import java.util.UUID
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.serializer

/**
 * Deterministic fixtures for every `--scenario` in `docs/harness.md`.
 *
 * IDs and dates are fixed so screenshots and tests are reproducible.
 */
public enum class MockScenario(public val rawValue: String) {
    Empty("empty"),
    Incognito("incognito"),
    ActiveThread("active-thread"),
    CameraDrawer("camera-drawer"),
    PhotosDrawer("photos-drawer"),
    AllCards("all-cards"),
    ToolApproval("tool-approval"),
    ArtifactsAndFiles("artifacts-and-files"),
    WorkspaceShell("workspace-shell");

    public enum class ComposerDrawer(public val rawValue: String) {
        Camera("camera"),
        Photos("photos"),
    }

    public val seedConversations: List<ChatConversation>
        get() = when (this) {
            Empty, CameraDrawer, PhotosDrawer -> emptyList()
            Incognito -> listOf(Fixtures.incognitoConversation())
            ActiveThread -> listOf(Fixtures.activeThreadConversation())
            AllCards -> listOf(Fixtures.allCardsConversation())
            ToolApproval -> listOf(Fixtures.toolApprovalConversation())
            ArtifactsAndFiles -> listOf(Fixtures.artifactsConversation())
            WorkspaceShell -> Fixtures.workspaceConversations()
        }

    public val seedProjects: List<ChatProject>
        get() = if (this == WorkspaceShell) Fixtures.workspaceProjects() else emptyList()

    public val selectedConversationId: UUID?
        get() = when (this) {
            Empty, CameraDrawer, PhotosDrawer, WorkspaceShell -> null
            else -> seedConversations.firstOrNull()?.id
        }

    public val isIncognito: Boolean
        get() = this == Incognito

    public val isSidebarOpen: Boolean
        get() = this == WorkspaceShell

    public val openDrawer: ComposerDrawer?
        get() = when (this) {
            CameraDrawer -> ComposerDrawer.Camera
            PhotosDrawer -> ComposerDrawer.Photos
            else -> null
        }

    public val draftAttachments: List<ChatAttachment>
        get() {
            if (this != PhotosDrawer) return emptyList()
            return listOf(
                ChatAttachment(Fixtures.uuid(901), ChatAttachment.Kind.Image, "Photo 1.png", "image/png", Fixtures.tinyPng()),
                ChatAttachment(Fixtures.uuid(902), ChatAttachment.Kind.Image, "Photo 2.png", "image/png", Fixtures.tinyPng()),
            )
        }

    /** Replies the mock transport plays back for the next messages sent in this scenario. */
    public val replySteps: List<MockTransport.Step>
        get() = when (this) {
            Empty, CameraDrawer, PhotosDrawer, WorkspaceShell -> listOf(
                MockTransport.Step.Events(
                    MockTransport.textReply("Sure. Tell me a bit more about what you have in mind, and I'll help you get started."),
                ),
            )
            Incognito -> listOf(MockTransport.Step.Events(MockTransport.textReply("Got it. This chat won't be saved to your history.")))
            ActiveThread -> listOf(
                MockTransport.Step.Events(
                    MockTransport.reasoningReply(
                        summary = "The person wants a follow-up example, so I'll keep it short and reuse the merge function.",
                        text = "You can call it like this:\n\n```swift\nlet sorted = mergeSort([5, 2, 9, 1])\nprint(sorted) // [1, 2, 5, 9]\n```\n",
                    ),
                ),
            )
            AllCards -> {
                val events = mutableListOf<ChatStreamEvent>(ChatStreamEvent.ResponseStarted(null, "mock"))
                MockTransport.chunked("Here's the weather card again with the latest numbers.")
                    .forEach { events.add(ChatStreamEvent.TextDelta("msg_cards_reply", it)) }
                Fixtures.cardArtifacts().firstOrNull { it.capabilityId == CapabilityId.WEATHER }?.let { weather ->
                    events.add(ChatStreamEvent.Artifact(weather.copy(id = "art_weather_refresh")))
                }
                events.add(ChatStreamEvent.Completed(null, FinishReason.Stop))
                listOf(MockTransport.Step.Events(events))
            }
            ToolApproval -> listOf(
                MockTransport.Step.Events(
                    MockTransport.toolCallReply(
                        listOf("delete_reminder" to """{"title":"Call the dentist"}"""),
                        preamble = "I'll delete that reminder for you.",
                    ),
                ),
                MockTransport.Step.Events(MockTransport.textReply("Done. I deleted the reminder \"Call the dentist.\"")),
            )
            ArtifactsAndFiles -> {
                val events = mutableListOf<ChatStreamEvent>(ChatStreamEvent.ResponseStarted(null, "mock"))
                MockTransport.chunked("I updated the streak calculator.")
                    .forEach { events.add(ChatStreamEvent.TextDelta("msg_widget_reply", it)) }
                events.add(ChatStreamEvent.Artifact(Fixtures.widgetArtifact().copy(id = "art_widget_refresh")))
                events.add(ChatStreamEvent.Completed(null, FinishReason.Stop))
                listOf(MockTransport.Step.Events(events))
            }
        }

    public companion object {
        /** The scenario for a `--scenario` launch argument, or `null` if none matches. */
        public fun fromRawValue(raw: String): MockScenario? = entries.firstOrNull { it.rawValue == raw }
    }
}

internal object Fixtures {
    fun uuid(value: Int): UUID = UUID.fromString("0C0FFEE0-0000-4000-8000-" + value.toString(16).padStart(12, '0'))

    /** 2026-11-30 17:00:00 UTC. */
    val referenceDate: Instant = Instant.ofEpochSecond(1_796_058_000)

    fun date(minutesAgo: Double): Instant = referenceDate.minusMillis((minutesAgo * 60_000).toLong())

    fun tinyPng(): ByteArray = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==",
    )

    fun user(id: String, text: String, minutesAgo: Double): ChatItem =
        MessageItem(id = id, role = MessageRole.User, text = text, createdAt = date(minutesAgo))

    fun assistant(id: String, text: String, minutesAgo: Double): ChatItem = MessageItem(
        id = id,
        role = MessageRole.Assistant,
        parts = listOf(MessagePart.Text(text)),
        createdAt = date(minutesAgo),
        finishReason = FinishReason.Stop,
        modelId = "mock",
    )

    fun <T> payloadJson(serializer: SerializationStrategy<T>, payload: T): JsonValue =
        PayloadCoding.encode(serializer, payload)

    inline fun <reified T> card(id: String, capabilityId: String, title: String, payload: T, minutesAgo: Double = 1.0): ArtifactItem {
        val json = payloadJson(serializer<T>(), payload)
        return ArtifactItem(
            id = id,
            kind = ArtifactKind.InlineWidget,
            title = title,
            mimeType = "application/json",
            storage = ArtifactStorage.Inline(json.jsonString()),
            capabilityId = capabilityId,
            payload = json,
            createdAt = date(minutesAgo),
        )
    }

    // Incognito

    fun incognitoConversation(): ChatConversation = ChatConversation(
        id = uuid(1),
        title = "Gift ideas",
        items = listOf(
            user("msg_incog_user", "What's a thoughtful gift for a friend who just started running?", 2.0),
            assistant(
                "msg_incog_reply",
                "A few ideas that runners tend to appreciate:\n\n- A pair of good running socks\n- A small armband or belt for their phone\n- A gift card for a local running store\n\nIf you know their usual distance, I can narrow it down.",
                1.0,
            ),
        ),
        createdAt = date(2.0),
        updatedAt = date(1.0),
        isIncognito = true,
    )

    // Active thread

    val activeThreadReply: String = $$$"""
        Here's how the three common sorting approaches compare.

        | Algorithm | Average | Worst case | Stable |
        | :--- | :---: | :---: | :---: |
        | Merge sort | $O(n \log n)$ | $O(n \log n)$ | Yes |
        | Quicksort | $O(n \log n)$ | $O(n^2)$ | No |
        | Insertion sort | $O(n^2)$ | $O(n^2)$ | Yes |

        Merge sort splits the array in half at each step, so its running time follows

        $$T(n) = 2T\left(\frac{n}{2}\right) + O(n)$$

        which works out to $O(n \log n)$. Here's a simple version in Swift:

        ```swift
        func mergeSort<T: Comparable>(_ array: [T]) -> [T] {
            guard array.count > 1 else { return array }
            let middle = array.count / 2
            let left = mergeSort(Array(array[..<middle]))
            let right = mergeSort(Array(array[middle...]))
            return merge(left, right)
        }

        func merge<T: Comparable>(_ left: [T], _ right: [T]) -> [T] {
            var result: [T] = []
            result.reserveCapacity(left.count + right.count)
            var i = 0, j = 0
            while i < left.count && j < right.count {
                if left[i] <= right[j] {
                    result.append(left[i]); i += 1
                } else {
                    result.append(right[j]); j += 1
                }
            }
            return result + left[i...] + right[j...]
        }
        ```

        Use merge sort when you need a stable sort with predictable performance.
        """.trimIndent()

    fun activeThreadConversation(): ChatConversation = ChatConversation(
        id = uuid(2),
        title = "Comparing sorting algorithms",
        items = listOf(
            user("msg_thread_user_1", "Which sorting algorithm should I use for a list of about 10,000 items?", 12.0),
            assistant(
                "msg_thread_reply_1",
                "For 10,000 items, any \$O(n \\log n)\$ algorithm will be fast. The built-in `sorted()` is usually the best choice. Want a comparison of the common options?",
                11.0,
            ),
            user("msg_thread_user_2", "Yes, compare them and show me merge sort in Swift.", 6.0),
            ReasoningItem(
                id = "rs_thread_1",
                summary = listOf(
                    "The person wants a comparison table and a Swift example. I'll cover average and worst-case complexity, stability, and the recurrence for merge sort.",
                ),
                status = ItemStatus.Completed,
                startedAt = date(6.0),
                completedAt = date(5.8),
            ),
            assistant("msg_thread_reply_2", activeThreadReply, 5.7),
        ),
        createdAt = date(12.0),
        updatedAt = date(5.7),
        modelId = "mock",
        reasoningEffort = ReasoningEffort.Medium,
    )

    // All cards

    fun cardArtifacts(): List<ArtifactItem> = listOf(
        card(
            "art_chart", CapabilityId.CHART, "Monthly rainfall",
            ChartPayload(
                kind = ChartPayload.Kind.Bar,
                title = "Monthly rainfall",
                subtitle = "Seattle, in inches",
                xAxisLabel = "Month",
                yAxisLabel = "Inches",
                series = listOf(
                    ChartPayload.Series(
                        "2025",
                        listOf(
                            ChartPayload.Point("Jan", y = 5.6), ChartPayload.Point("Feb", y = 3.5), ChartPayload.Point("Mar", y = 3.7),
                            ChartPayload.Point("Apr", y = 2.7), ChartPayload.Point("May", y = 1.9), ChartPayload.Point("Jun", y = 1.6),
                        ),
                    ),
                ),
            ),
        ),
        card(
            "art_map", CapabilityId.MAP, "Coffee near Pike Place",
            MapPayload(
                title = "Coffee near Pike Place",
                center = GeoCoordinate(47.6097, -122.3422),
                spanDegrees = 0.01,
                pins = listOf(
                    MapPayload.Pin("pin_1", "Harbor Roasters", "Open until 6 PM", GeoCoordinate(47.6094, -122.3418)),
                    MapPayload.Pin("pin_2", "Market Street Coffee", "Open until 8 PM", GeoCoordinate(47.6102, -122.3430)),
                ),
            ),
        ),
        card(
            "art_recipe", CapabilityId.RECIPE, "Lemon garlic pasta",
            RecipePayload(
                title = "Lemon garlic pasta",
                summary = "A quick weeknight pasta with lemon, garlic, and parmesan.",
                servings = 4,
                prepMinutes = 10,
                cookMinutes = 15,
                imageUrl = "https://example.com/images/pasta.jpg",
                ingredients = listOf(
                    RecipeIngredient("ing_1", "spaghetti", 450.0, RecipeUnit.Gram),
                    RecipeIngredient("ing_2", "olive oil", 3.0, RecipeUnit.Tablespoon),
                    RecipeIngredient("ing_3", "garlic cloves", 4.0, note = "thinly sliced"),
                    RecipeIngredient("ing_4", "lemon juice", 0.25, RecipeUnit.Cup),
                    RecipeIngredient("ing_5", "grated parmesan", 1.0, RecipeUnit.Cup),
                    RecipeIngredient("ing_6", "salt", note = "to taste"),
                ),
                steps = listOf(
                    RecipeStep("step_1", "Cook the spaghetti in salted water until al dente.", 600),
                    RecipeStep("step_2", "Warm the olive oil and garlic over medium heat until fragrant.", 120),
                    RecipeStep("step_3", "Toss the pasta with the garlic oil, lemon juice, and parmesan."),
                ),
            ),
        ),
        card(
            "art_weather", CapabilityId.WEATHER, "Weather in Lisbon",
            WeatherPayload(
                locationName = "Lisbon",
                unit = TemperatureUnit.Celsius,
                current = WeatherPayload.Current(
                    temperature = 18.0, apparentTemperature = 17.0, condition = "Partly cloudy", symbolName = "cloud.sun",
                    high = 20.0, low = 13.0, humidity = 0.64, windSpeed = 14.0,
                ),
                hourly = (0 until 6).map { hour ->
                    WeatherPayload.Hour(
                        date = referenceDate.plusSeconds(hour * 3_600L),
                        temperature = 18.0 + hour % 3,
                        symbolName = if (hour < 3) "cloud.sun" else "sun.max",
                        precipitationChance = 0.1,
                    )
                },
                daily = (0 until 5).map { day ->
                    WeatherPayload.Day(
                        date = referenceDate.plusSeconds(day * 86_400L),
                        high = 20.0 - day % 2,
                        low = 13.0,
                        symbolName = "sun.max",
                        precipitationChance = 0.05,
                    )
                },
                attribution = "Sample data",
            ),
        ),
        card(
            "art_places", CapabilityId.PLACE_LIST, "Places to visit",
            PlaceListPayload(
                "Places to visit",
                listOf(
                    PlaceListPayload.Place(
                        id = "place_1", name = "Waterfront Park", summary = "Views of the bay and a short walking path.",
                        category = "Park", address = "1401 Alaskan Way", coordinate = GeoCoordinate(47.6075, -122.3425), rating = 4.6,
                        imageUrl = "https://example.com/images/park.jpg", highlights = listOf("Bay views", "Easy walk"),
                    ),
                    PlaceListPayload.Place(
                        id = "place_2", name = "City Art Museum", summary = "Rotating exhibits and a sculpture garden.",
                        category = "Museum", address = "1300 1st Ave", rating = 4.7, websiteUrl = "https://example.com/museum",
                        highlights = listOf("Sculpture garden", "Open late Thursdays"),
                    ),
                ),
            ),
        ),
        card(
            "art_images", CapabilityId.IMAGE_CAROUSEL, "Northern lights",
            ImageCarouselPayload(
                "Northern lights",
                listOf(
                    ImageCarouselPayload.Image(
                        "img_1", "https://example.com/images/aurora-1.jpg", "Green aurora over a lake",
                        "Green light across the night sky above a lake",
                    ),
                    ImageCarouselPayload.Image(
                        "img_2", "https://example.com/images/aurora-2.jpg", "Aurora above a cabin",
                        "Purple and green light above a snowy cabin",
                    ),
                ),
            ),
        ),
        card(
            "art_quiz", CapabilityId.QUIZ, "Solar system quiz",
            QuizPayload(
                title = "Solar system quiz",
                questions = listOf(
                    QuizPayload.Question(
                        "q_1", "Which planet is closest to the Sun?", listOf("Venus", "Mercury", "Mars"), 1,
                        hint = "It's also the smallest planet.", explanation = "Mercury orbits closest to the Sun.",
                    ),
                    QuizPayload.Question(
                        "q_2", "Which planet has the most known moons?", listOf("Saturn", "Jupiter", "Neptune"), 0,
                        explanation = "Saturn has the most confirmed moons.",
                    ),
                ),
                flashcards = listOf(
                    QuizPayload.Flashcard("fc_1", "Largest planet", "Jupiter"),
                    QuizPayload.Flashcard("fc_2", "Hottest planet", "Venus"),
                ),
            ),
        ),
        card(
            "art_steps", CapabilityId.STEP_CARDS, "Change a bike tire",
            StepCardPayload(
                "Change a bike tire",
                listOf(
                    StepCardPayload.Step("s_1", "Remove the wheel", "Open the brake and quick-release lever, then pull the wheel out."),
                    StepCardPayload.Step("s_2", "Take off the tire", "Use tire levers to lift one side of the tire over the rim."),
                    StepCardPayload.Step("s_3", "Replace the tube", "Insert the new tube, inflate it slightly, and seat the tire."),
                ),
            ),
        ),
        card(
            "art_link", CapabilityId.LINK_PREVIEW, "Beginner's guide to sourdough",
            LinkPreviewPayload(
                url = "https://www.example.com/sourdough-guide",
                title = "Beginner's guide to sourdough",
                snippet = "Everything you need to bake your first loaf, from starter to shaping.",
                siteName = "Example Kitchen",
            ),
        ),
        card(
            "art_draft", CapabilityId.MESSAGE_DRAFT, "Email to landlord",
            MessageDraftPayload(
                channel = MessageDraftPayload.Channel.Email,
                approach = "Polite and specific, with a clear request",
                recipients = listOf("landlord@example.com"),
                subject = "Kitchen faucet repair",
                body = "Hi Sam,\n\nThe kitchen faucet has been leaking since Monday. Could someone take a look this week? I'm home after 4 PM.\n\nThanks,\nAlex",
            ),
        ),
        card(
            "art_translation", CapabilityId.TRANSLATION, "Translation",
            TranslationPayload(
                sourceText = "Where is the train station?",
                sourceLanguage = "English",
                translatedText = "Onde fica a estação de comboios?",
                targetLanguage = "Portuguese",
                pronunciation = "ON-deh FEE-kah ah esh-tah-SOWN deh kom-BOY-oosh",
            ),
        ),
        card(
            "art_sports", CapabilityId.SPORTS, "Tonight's scores",
            SportsPayload(
                kind = SportsPayload.Kind.Scoreboard,
                league = "Sample League",
                title = "Tonight's scores",
                games = listOf(
                    SportsPayload.Game(
                        "g_1", SportsPayload.Team("Harbor City Hawks", "HCH"), SportsPayload.Team("Lakeside Lions", "LKL"),
                        102, 98, SportsPayload.Game.Status.Final, "Final",
                    ),
                    SportsPayload.Game(
                        "g_2", SportsPayload.Team("River Town Rockets", "RTR"), SportsPayload.Team("Mountain Bears", "MTB"),
                        54, 60, SportsPayload.Game.Status.Live, "3rd quarter",
                    ),
                ),
            ),
        ),
        card(
            "art_product", CapabilityId.PRODUCT_CARD, "Noise-canceling headphones",
            ProductCardPayload(
                layout = ProductCardPayload.Layout.Comparison,
                title = "Noise-canceling headphones",
                products = listOf(
                    ProductCardPayload.Product(
                        id = "p_1", name = "Quiet One", brand = "Example Audio", price = "$249", rating = 4.6, reviewCount = 1_820,
                        url = "https://example.com/products/quiet-one", highlights = listOf("30-hour battery", "Folds flat"),
                    ),
                    ProductCardPayload.Product(
                        id = "p_2", name = "Studio Air", brand = "Sample Sound", price = "$199", rating = 4.4, reviewCount = 960,
                        url = "https://example.com/products/studio-air", highlights = listOf("Lightweight", "Multipoint pairing"),
                    ),
                ),
            ),
        ),
    )

    fun allCardsConversation(): ChatConversation = ChatConversation(
        id = uuid(3),
        title = "Everything you can do",
        items = listOf(
            user("msg_cards_user", "Show me everything you can do.", 3.0),
            assistant("msg_cards_reply", "Here's a quick tour of the cards I can show in a chat.", 2.0),
        ) + cardArtifacts(),
        createdAt = date(3.0),
        updatedAt = date(1.0),
    )

    // Tool approval

    fun toolApprovalConversation(): ChatConversation = ChatConversation(
        id = uuid(4),
        title = "Reminders for this week",
        items = listOf(
            user("msg_tool_user_1", "Share my current location with Jordan.", 8.0),
            ToolCallItem(
                id = "fc_declined",
                callId = "call_declined",
                name = "share_location",
                argumentsJson = """{"recipient":"Jordan"}""",
                status = ItemStatus.Completed,
                approval = ToolApprovalState.Declined,
                capabilityId = CapabilityId.LOCATION,
                approvalSummary = "Share your current location with Jordan",
            ),
            ToolResultItem(
                id = "tr_declined",
                callId = "call_declined",
                name = "share_location",
                output = """{"error":"The user declined this action."}""",
                isError = true,
                createdAt = date(7.5),
            ),
            assistant("msg_tool_reply_1", "No problem. I won't share your location.", 7.4),
            user("msg_tool_user_2", "Delete my reminder to call the dentist.", 1.0),
            assistant("msg_tool_reply_2", "I'll delete that reminder for you.", 0.9),
            ToolCallItem(
                id = "fc_pending",
                callId = "call_pending",
                name = "delete_reminder",
                argumentsJson = """{"title":"Call the dentist"}""",
                status = ItemStatus.InProgress,
                approval = ToolApprovalState.Pending,
                capabilityId = CapabilityId.REMINDERS,
                approvalSummary = "Delete a reminder",
            ),
        ),
        createdAt = date(8.0),
        updatedAt = date(0.9),
    )

    // Artifacts and files

    val widgetHtml: String = """
        <!doctype html>
        <html>
        <head>
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <style>
          body { font: 15px -apple-system, system-ui, sans-serif; margin: 0; padding: 16px; background: transparent; color: #F3F2EE; }
          label { display: block; margin: 12px 0 4px; color: #9E9C96; }
          input[type=range] { width: 100%; }
          .result { font-size: 28px; font-weight: 600; margin-top: 16px; }
          button { margin-top: 16px; padding: 10px 16px; border: 0; border-radius: 12px; background: #D97757; color: #FFFFFF; font: inherit; }
        </style>
        </head>
        <body>
          <label for="perDay">Tasks finished per day: <span id="perDayValue">3</span></label>
          <input id="perDay" type="range" min="1" max="10" value="3">
          <label for="days">Days in a row: <span id="daysValue">14</span></label>
          <input id="days" type="range" min="1" max="60" value="14">
          <div class="result" id="result"></div>
          <button id="ask">Ask for a plan to keep this streak going</button>
          <script>
            const perDay = document.getElementById('perDay');
            const days = document.getElementById('days');
            function update() {
              document.getElementById('perDayValue').textContent = perDay.value;
              document.getElementById('daysValue').textContent = days.value;
              document.getElementById('result').textContent = (perDay.value * days.value) + ' tasks finished';
              if (window.openChatUI) { window.openChatUI.resize(document.body.scrollHeight); }
            }
            perDay.addEventListener('input', update);
            days.addEventListener('input', update);
            document.getElementById('ask').addEventListener('click', function () {
              if (window.openChatUI) {
                window.openChatUI.sendFollowUp('Help me keep a ' + days.value + '-day streak of ' + perDay.value + ' tasks a day.');
              }
            });
            update();
          </script>
        </body>
        </html>
        """.trimIndent()

    fun widgetArtifact(): ArtifactItem = card(
        "art_widget", CapabilityId.INTERACTIVE_WIDGET, "Task streak calculator",
        InteractiveWidgetPayload(title = "Task streak calculator", html = widgetHtml, initialHeight = 280.0),
    )

    const val CSV_TEXT: String = "date,tasks_finished\n2026-11-24,4\n2026-11-25,3\n2026-11-26,5\n2026-11-27,2\n2026-11-28,4\n"

    fun artifactsConversation(): ChatConversation {
        val artifactPayload = ArtifactPayload(
            title = "Weekly habit tracker",
            contentType = ArtifactPayload.ContentType.Html,
            content = "<!doctype html><html><body><h1>Weekly habit tracker</h1><p>Check off each day you finish your tasks.</p></body></html>",
        )
        val csv = CSV_TEXT.toByteArray(Charsets.UTF_8)
        val filePayload = FilePayload(filename = "task-history.csv", mimeType = "text/csv", base64Data = Base64.getEncoder().encodeToString(csv))
        val artifact = ArtifactItem(
            id = "art_tracker",
            kind = ArtifactKind.Artifact,
            title = artifactPayload.title,
            mimeType = "text/html",
            storage = ArtifactStorage.Inline(artifactPayload.content),
            capabilityId = CapabilityId.ARTIFACT,
            payload = payloadJson(ArtifactPayload.serializer(), artifactPayload),
            createdAt = date(1.0),
        )
        val file = ArtifactItem(
            id = "art_csv",
            kind = ArtifactKind.File,
            title = "Task history",
            mimeType = "text/csv",
            filename = filePayload.filename,
            storage = ArtifactStorage.Data(csv),
            capabilityId = CapabilityId.FILE,
            payload = payloadJson(FilePayload.serializer(), filePayload),
            createdAt = date(1.0),
        )
        return ChatConversation(
            id = uuid(5),
            title = "Task streak tools",
            items = listOf(
                user("msg_art_user", "Build me a streak calculator, a habit tracker page, and export my task history.", 4.0),
                assistant(
                    "msg_art_reply",
                    "Here's a calculator you can try right here, a habit tracker page, and your task history as a CSV file.",
                    2.0,
                ),
                widgetArtifact(),
                artifact,
                file,
            ),
            createdAt = date(4.0),
            updatedAt = date(1.0),
        )
    }

    // Workspace shell

    fun workspaceProjects(): List<ChatProject> = listOf(
        ChatProject(id = uuid(101), name = "Kitchen remodel", instructions = "Keep budgets in US dollars.", isPinned = true, createdAt = date(60.0 * 24 * 20)),
        ChatProject(id = uuid(102), name = "Trip to Lisbon", instructions = "We travel in March with two kids.", isPinned = true, createdAt = date(60.0 * 24 * 10)),
        ChatProject(id = uuid(103), name = "Book club", createdAt = date(60.0 * 24 * 40)),
    )

    private fun workspaceConversation(
        id: Int,
        title: String,
        question: String,
        answer: String,
        hoursAgo: Double,
        project: Int? = null,
        pinned: Boolean = false,
        unread: Boolean = false,
    ): ChatConversation {
        val minutes = hoursAgo * 60
        return ChatConversation(
            id = uuid(id),
            title = title,
            items = listOf(
                user("msg_ws_${id}_user", question, minutes),
                assistant("msg_ws_${id}_reply", answer, minutes - 1),
            ),
            createdAt = date(minutes),
            updatedAt = date(minutes - 1),
            projectId = project?.let(::uuid),
            isPinned = pinned,
            isUnread = unread,
        )
    }

    fun workspaceConversations(): List<ChatConversation> = listOf(
        workspaceConversation(201, "Weekly meal plan", "Plan five easy dinners for this week.", "Here are five dinners that each take under 30 minutes.", 30.0, pinned = true),
        workspaceConversation(202, "Cabinet colors", "What cabinet colors go with oak floors?", "Soft white, sage green, and navy all pair well with oak.", 4.0, project = 101),
        workspaceConversation(203, "Countertop budget", "Estimate the cost of quartz countertops for a small kitchen.", "For about 30 square feet, expect roughly $1,500 to $3,000 installed.", 50.0, project = 101),
        workspaceConversation(204, "Day trips from Lisbon", "What are good day trips from Lisbon with kids?", "Sintra, Cascais, and the Oceanário are all easy and kid-friendly.", 2.0, project = 102, unread = true),
        workspaceConversation(205, "Fix a squeaky door", "How do I fix a squeaky door hinge?", "Lift the hinge pin, wipe it clean, and add a little petroleum jelly.", 1.0),
        workspaceConversation(206, "Birthday message", "Write a short birthday message for my coworker.", "Happy birthday! Thanks for making the team better every day.", 26.0),
        workspaceConversation(207, "Discussion questions", "Suggest discussion questions for our next book.", "Here are six questions to get the conversation going.", 120.0, project = 103),
    )
}
