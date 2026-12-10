package dev.openchatui.ui

import dev.openchatui.models.ChatItem
import dev.openchatui.models.ItemStatus
import dev.openchatui.models.MessageItem
import dev.openchatui.models.MessagePart
import dev.openchatui.models.MessageRole
import dev.openchatui.models.ReasoningItem
import dev.openchatui.models.ToolApprovalState
import dev.openchatui.models.ToolCallItem
import dev.openchatui.models.ToolResultItem
import dev.openchatui.ui.conversation.ThreadLayout
import dev.openchatui.ui.conversation.ThreadRow
import dev.openchatui.ui.conversation.ToolStep
import dev.openchatui.ui.conversation.ToolStepFormatter
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class ThreadLayoutTest {
    private fun user(id: String, text: String = "Hi"): ChatItem = MessageItem(id = id, role = MessageRole.User, text = text)

    private fun assistant(id: String, text: String = "Hello", status: ItemStatus = ItemStatus.Completed): ChatItem =
        MessageItem(id = id, role = MessageRole.Assistant, parts = listOf(MessagePart.Text(text)), status = status)

    private fun call(id: String, name: String = "search", approval: ToolApprovalState = ToolApprovalState.NotRequired, capabilityId: String? = null): ChatItem =
        ToolCallItem(id = id, callId = "call_$id", name = name, argumentsJson = "{}", approval = approval, capabilityId = capabilityId)

    private fun result(callId: String, isError: Boolean = false): ChatItem =
        ToolResultItem(id = "result_$callId", callId = "call_$callId", name = "search", output = "{}", isError = isError)

    @Test
    fun consecutiveToolCallsCollapseIntoOneStepGroupWithResults() {
        val rows = ThreadLayout.rows(listOf(user("u1"), call("a"), result("a"), call("b"), result("b", isError = true), assistant("m1")), isGenerating = false)
        assertEquals(listOf("u1", "steps-a", "m1"), rows.map { it.id })
        val steps = (rows[1] as ThreadRow.ToolSteps).steps
        assertEquals(listOf("a", "b"), steps.map { it.call.id })
        assertEquals(listOf(false, true), steps.map { it.failed })
        assertTrue(steps.none { it.isRunning })
    }

    @Test
    fun pendingCallsBecomeApprovalCardsAndDeclinedOrBlockedBecomeDeclinedRows() {
        val rows = ThreadLayout.rows(
            listOf(
                user("u1"),
                call("a", approval = ToolApprovalState.Declined),
                result("a", isError = true),
                call("b", approval = ToolApprovalState.Blocked),
                call("c", approval = ToolApprovalState.Pending),
            ),
            isGenerating = false,
        )
        assertEquals(listOf("u1", "declined-a", "declined-b", "approval-c"), rows.map { it.id })
    }

    @Test
    fun emptyCompletedReasoningIsHiddenAndEmptyInProgressReasoningIsShown() {
        val hidden = ThreadLayout.rows(listOf(user("u1"), ReasoningItem(id = "r1", status = ItemStatus.Completed)), isGenerating = false)
        assertEquals(listOf("u1"), hidden.map { it.id })
        val streaming = ThreadLayout.rows(listOf(user("u1"), ReasoningItem(id = "r1", status = ItemStatus.InProgress)), isGenerating = true)
        assertEquals(listOf("u1", "r1"), streaming.map { it.id })
    }

    @Test
    fun onlyTheLastCompletedReplyOfEachTurnGetsActionsAndNeverWhileTheFinalTurnStreams() {
        val rows = ThreadLayout.rows(
            listOf(user("u1"), assistant("m1"), assistant("m2"), user("u2"), assistant("m3", status = ItemStatus.InProgress)),
            isGenerating = true,
        )
        assertEquals(listOf("m2"), rows.filterIsInstance<ThreadRow.AssistantMessage>().filter { it.showsActions }.map { it.message.id })

        val settled = ThreadLayout.rows(listOf(user("u1"), assistant("m1")), isGenerating = false).last() as ThreadRow.AssistantMessage
        assertTrue(settled.showsActions)
        assertTrue(settled.isFirstReply)
    }

    @Test
    fun pendingIndicatorAppearsOnlyWhileWaitingForVisibleOutput() {
        assertEquals(ThreadRow.PendingReply, ThreadLayout.rows(listOf(user("u1")), isGenerating = true).last())
        assertEquals("m1", ThreadLayout.rows(listOf(user("u1"), assistant("m1", status = ItemStatus.InProgress)), isGenerating = true).last().id)
        assertEquals("approval-a", ThreadLayout.rows(listOf(user("u1"), call("a", approval = ToolApprovalState.Pending)), isGenerating = true).last().id)
        assertEquals("u1", ThreadLayout.rows(listOf(user("u1")), isGenerating = false).last().id)
        // A running tool shows its own spinner; a finished one waits for the next output.
        assertEquals("steps-a", ThreadLayout.rows(listOf(user("u1"), call("a")), isGenerating = true).last().id)
        assertEquals(ThreadRow.PendingReply, ThreadLayout.rows(listOf(user("u1"), call("a"), result("a")), isGenerating = true).last())
    }

    @Test
    fun toolResultsRenderOnTheirOwnOnlyWithARendererAndASuccessfulCall() {
        val items = listOf(
            user("u1"),
            call("a", capabilityId = "cards.weather"),
            result("a"),
            call("b", capabilityId = "cards.weather"),
            result("b", isError = true),
        )
        assertEquals(listOf("u1", "steps-a", "result_a", "steps-b"), ThreadLayout.rows(items, isGenerating = false) { it == "cards.weather" }.map { it.id })
        assertEquals(listOf("u1", "steps-a"), ThreadLayout.rows(items, isGenerating = false).map { it.id })
    }

    @Test
    fun whitespaceOnlyAssistantMessagesAndSystemMessagesProduceNoRows() {
        val rows = ThreadLayout.rows(
            listOf(MessageItem(id = "s", role = MessageRole.System, text = "Be brief."), user("u1"), assistant("m1", "  \n ")),
            isGenerating = false,
        )
        assertEquals(listOf("u1"), rows.map { it.id })
    }

    @Test
    fun rowsPointAtTheItemToScrollTo() {
        val rows = ThreadLayout.rows(listOf(user("u1"), call("a"), result("a"), call("p", approval = ToolApprovalState.Pending)), isGenerating = false)
        assertEquals(listOf("u1", "a", "p"), rows.map { it.itemId })
    }

    @ParameterizedTest
    @CsvSource(
        "create_reminder, Create reminder",
        "createReminder, Create reminder",
        "create-reminder, Create reminder",
        "weather.lookup, Weather lookup",
        "'', Tool",
        "___, Tool",
    )
    fun toolNamesBecomePlainSentences(input: String, expected: String) {
        assertEquals(expected, ToolStepFormatter.humanize(input))
    }

    @Test
    fun groupTitlesNameASingleStepAndCountSeveral() {
        val one = ToolStep(ToolCallItem(callId = "1", name = "delete_reminders", argumentsJson = "{}"))
        val two = ToolStep(ToolCallItem(callId = "2", name = "search", argumentsJson = "{}"))
        assertEquals("Delete reminders", ToolStepFormatter.groupTitle(listOf(one)))
        assertEquals("4 steps", ToolStepFormatter.groupTitle(listOf(one, two, two, two)))
    }

    @Test
    fun toolTitlesPreferTheCapabilityName() {
        val call = ToolCallItem(callId = "1", name = "swc_read_passage", argumentsJson = "{}")
        assertEquals("Swc read passage", ToolStepFormatter.toolTitle(call))
        assertEquals("Read Scripture Passage", ToolStepFormatter.toolTitle(call.copy(displayTitle = "Read Scripture Passage")))
        assertEquals("Read Scripture Passage", ToolStepFormatter.groupTitle(listOf(ToolStep(call.copy(displayTitle = "Read Scripture Passage")))))
    }

    @Test
    fun declinedRowsPreferTheApprovalSummaryAndExplainBlockedTools() {
        val declined = ToolCallItem(
            callId = "1",
            name = "share_location",
            argumentsJson = "{}",
            approval = ToolApprovalState.Declined,
            approvalSummary = "Share your location with Jordan",
        )
        assertEquals("Didn't run: Share your location with Jordan", ToolStepFormatter.declinedTitle(declined))
        assertEquals("This request was declined", ToolStepFormatter.declinedDetail(declined))
        val blocked = declined.copy(approval = ToolApprovalState.Blocked, approvalSummary = "  ")
        assertEquals("Didn't run: Share location", ToolStepFormatter.declinedTitle(blocked))
        assertEquals("This tool is turned off", ToolStepFormatter.declinedDetail(blocked))
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        value = [
            """{"title":"Call the dentist"}|Call the dentist""",
            """{"query":"coffee","name":"  Blue Bottle "}|Blue Bottle""",
            """{"recipient":"Jordan","precise":true}|Jordan""",
            """{"title":"   ","id":"r1"}|Delete reminder""",
            """{"title":42}|Delete reminder""",
            "not json|Delete reminder",
        ],
    )
    fun approvalTargetsNameWhatTheCallActsOn(argumentsJson: String, expected: String) {
        val call = ToolCallItem(callId = "1", name = "delete_reminder", argumentsJson = argumentsJson)
        assertEquals(expected, ToolStepFormatter.targetSummary(call))
    }

    @Test
    fun approvalDetailsAreSortedHumanizedAndPlain() {
        val call = ToolCallItem(
            callId = "1",
            name = "create_event",
            argumentsJson = """{"title":"Lunch","all_day":false,"attendees":["Ana","Bo"],"duration":30,"note":null}""",
        )
        assertEquals(
            listOf("All day" to "No", "Attendees" to "Ana, Bo", "Duration" to "30", "Note" to "None", "Title" to "Lunch"),
            ToolStepFormatter.argumentRows(call),
        )
        assertTrue(ToolStepFormatter.argumentRows(call.copy(argumentsJson = "[1,2]")).isEmpty())
    }
}
