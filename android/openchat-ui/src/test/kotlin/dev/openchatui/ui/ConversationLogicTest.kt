package dev.openchatui.ui

import dev.openchatui.core.SessionSearchMatch
import dev.openchatui.models.ArtifactItem
import dev.openchatui.models.ArtifactKind
import dev.openchatui.models.ArtifactStorage
import dev.openchatui.models.ChatConversation
import dev.openchatui.models.ChatSkill
import dev.openchatui.models.ItemStatus
import dev.openchatui.models.MessageItem
import dev.openchatui.models.MessageRole
import dev.openchatui.models.ReasoningItem
import dev.openchatui.ui.composer.PhotoSelection
import dev.openchatui.ui.conversation.FindInSessionState
import dev.openchatui.ui.conversation.HighlightRanges
import dev.openchatui.ui.conversation.MarkdownPlainText
import dev.openchatui.ui.conversation.SessionTranscript
import dev.openchatui.ui.conversation.ShellBottomBarRules
import dev.openchatui.ui.conversation.SkillMatcher
import dev.openchatui.ui.conversation.collapsedTitle
import dev.openchatui.ui.conversation.reasoningSteps
import dev.openchatui.ui.conversation.slug
import dev.openchatui.ui.sheets.ArtifactExport
import dev.openchatui.ui.sheets.ConnectorPolicyText
import dev.openchatui.ui.workspace.WorkspaceTab
import dev.openchatui.ui.workspace.artifactEntries
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

class ConversationLogicTest {
    @Nested
    inner class FindInSession {
        @Test
        fun stepsThroughEveryMatchAcrossMessagesAndWraps() {
            var state = FindInSessionState().updated(
                listOf(SessionSearchMatch("a", MessageRole.User, "", 2), SessionSearchMatch("b", MessageRole.Assistant, "", 1)),
            )
            assertEquals(3, state.total)
            assertEquals("1 of 3", state.label)
            assertEquals("a", state.currentItemId)
            state = state.next()
            assertEquals("a", state.currentItemId)
            state = state.next()
            assertEquals("3 of 3", state.label)
            assertEquals("b", state.currentItemId)
            state = state.next()
            assertEquals("1 of 3", state.label)
            state = state.previous()
            assertEquals("3 of 3", state.label)
        }

        @Test
        fun noMatchesIsSafeToNavigateAndReadsNoResults() {
            val state = FindInSessionState().next().previous()
            assertEquals(0, state.total)
            assertNull(state.currentItemId)
            assertEquals("No results", state.label)
        }

        @Test
        fun newResultsResetToTheFirstMatch() {
            val state = FindInSessionState(listOf(SessionSearchMatch("a", MessageRole.User, "", 3))).next()
                .updated(listOf(SessionSearchMatch("b", MessageRole.User, "", 1)))
            assertEquals("1 of 1", state.label)
            assertEquals("b", state.currentItemId)
        }
    }

    @Test
    fun slashQueriesComeFromTheLastWordOfTheDraft() {
        assertEquals("dee", SkillMatcher.slashQuery("Help me /dee"))
        assertEquals("", SkillMatcher.slashQuery("/"))
        assertNull(SkillMatcher.slashQuery("and/or"))
        assertNull(SkillMatcher.slashQuery("/deep research"))
    }

    @Test
    fun skillsMatchBySlugNameOrSummary() {
        val research = ChatSkill("1", "Deep Research", "Searches many sources", "")
        val memo = ChatSkill("2", "Write a memo", "Short internal notes", "")
        assertEquals(listOf(research), SkillMatcher.matches("deep-r", listOf(research, memo)))
        assertEquals(listOf(memo), SkillMatcher.matches("/notes", listOf(research, memo)))
        assertEquals(listOf(research, memo), SkillMatcher.matches(" ", listOf(research, memo)))
    }

    @Nested
    inner class ShellBottomBar {
        private fun shows(
            hasBottomBar: Boolean = true,
            draft: String = "",
            hasDraftAttachments: Boolean = false,
            isDrawerOpen: Boolean = false,
            isComposerFocused: Boolean = false,
            isFindActive: Boolean = false,
        ) = ShellBottomBarRules.showsBottomBar(hasBottomBar, draft, hasDraftAttachments, isDrawerOpen, isComposerFocused, isFindActive)

        @Test
        fun showsInAnyIdleChat() {
            assertTrue(shows())
        }

        @Test
        fun anyComposerActivityHidesTheBar() {
            assertFalse(shows(hasBottomBar = false))
            assertFalse(shows(draft = "h"))
            assertFalse(shows(draft = " "))
            assertFalse(shows(hasDraftAttachments = true))
            assertFalse(shows(isDrawerOpen = true))
            assertFalse(shows(isComposerFocused = true))
            assertFalse(shows(isFindActive = true))
            assertFalse(ShellBottomBarRules.showsBottomBar(true, "", false, false, false, false, isVoiceModeActive = true))
        }

        @Test
        fun tabsAreChatsProjectsArtifactsWithProjectsOptional() {
            assertEquals(listOf(WorkspaceTab.Chats, WorkspaceTab.Projects, WorkspaceTab.Artifacts), WorkspaceTab.visibleTabs(showsProjects = true))
            assertEquals(listOf(WorkspaceTab.Chats, WorkspaceTab.Artifacts), WorkspaceTab.visibleTabs(showsProjects = false))
            assertEquals(listOf("Chats", "Projects", "Artifacts"), WorkspaceTab.entries.map { it.title })
        }
    }

    @Test
    fun markdownFlattensToReadableTextWithoutMarkup() {
        val text = MarkdownPlainText.from("# Title\n\nSome **bold** and `code` with [a link](https://example.com).\n\n- one\n- two\n\n```swift\nlet x = 1\n```")
        assertEquals("Title\n\nSome bold and code with a link.\n\n• one\n• two\n\nlet x = 1", text)
    }

    @Test
    fun transcriptListsTurnsWithoutSystemMessages() {
        val conversation = ChatConversation(
            title = "Plans",
            items = listOf(
                MessageItem(role = MessageRole.System, text = "Hidden"),
                MessageItem(role = MessageRole.User, text = "Hi"),
                MessageItem(role = MessageRole.Assistant, text = "**Hello**"),
            ),
        )
        assertEquals("Plans\n\nYou:\nHi\n\nJuniper:\nHello", SessionTranscript.text(conversation, "Juniper"))
    }

    @Test
    fun highlightRangesIgnoreCaseAndAccentsAndMapBackToTheOriginalText() {
        val text = "Résumé and RESUME, then résumé."
        val ranges = HighlightRanges.find(text, "resume")
        assertEquals(listOf("Résumé", "RESUME", "résumé"), ranges.map { text.substring(it) })
        assertTrue(HighlightRanges.find(text, "   ").isEmpty())
        assertTrue(HighlightRanges.find("", "a").isEmpty())
        val emoji = "🌍 globe 🌍 Globe"
        assertEquals(listOf("globe", "Globe"), HighlightRanges.find(emoji, "GLOBE").map { emoji.substring(it) })
    }

    @Test
    fun skillSlugsAreLowercaseHyphenated() {
        assertEquals("/deep-research", ChatSkill("x", "Deep Research", "", "").slug())
        assertEquals("/write-a-memo", ChatSkill("x", "Write a memo!", "", "").slug())
        assertEquals("/fallback-id", ChatSkill("fallback-id", "  ", "", "").slug())
    }

    @Test
    fun reasoningCollapsesToItsFirstSentence() {
        val reasoning = ReasoningItem(summary = listOf("- **Check** the forecast. Then answer.\n* Second step"), status = ItemStatus.Completed)
        val steps = reasoningSteps(reasoning)
        assertEquals(listOf("**Check** the forecast. Then answer.", "Second step"), steps)
        assertEquals("Check the forecast.", collapsedTitle(steps))
        assertEquals("Summary", collapsedTitle(emptyList()))
        assertEquals(listOf("From content"), reasoningSteps(ReasoningItem(content = "From content")))
    }

    @ParameterizedTest
    @CsvSource(
        "report.csv, report.csv",
        "../../etc/passwd, -..-etc-passwd",
        "'a:b?c', a-b-c",
        "..., File",
        "'', File",
    )
    fun filenamesLosePathSeparatorsAndReservedCharacters(input: String, expected: String) {
        assertEquals(expected, ArtifactExport.sanitizedFilename(input))
    }

    @Test
    fun inlineAndDataFilesExportWithUniqueNamesAndRemoteUrlsAreSkipped() {
        val artifacts = listOf(
            ArtifactItem(kind = ArtifactKind.File, title = "Data", mimeType = "text/csv", filename = "data.csv", storage = ArtifactStorage.Inline("a,b\n1,2")),
            ArtifactItem(kind = ArtifactKind.File, title = "Same name", mimeType = "text/csv", filename = "data.csv", storage = ArtifactStorage.Data("x".toByteArray())),
            ArtifactItem(kind = ArtifactKind.File, title = "Remote", mimeType = "text/csv", storage = ArtifactStorage.Url("https://example.com/r.csv")),
            ArtifactItem(kind = ArtifactKind.Artifact, title = "Not a file", mimeType = "text/html", storage = ArtifactStorage.Inline("<p></p>")),
        )
        val files = ArtifactExport.exportFiles(artifacts)
        assertEquals(2, files.size)
        assertEquals(2, files.map { it.name }.toSet().size)
        assertEquals("data.csv", files[0].name)
        assertEquals("a,b\n1,2", String(files[0].bytes, Charsets.UTF_8))
        assertTrue(files[1].name.endsWith("-data.csv"))
    }

    @Test
    fun artifactsLibraryListsNewestFirstWithTheirChat() {
        val old = ArtifactItem(kind = ArtifactKind.File, title = "Old", mimeType = "text/plain", storage = ArtifactStorage.Inline(""), createdAt = Instant.ofEpochSecond(1))
        val new = ArtifactItem(kind = ArtifactKind.File, title = "New", mimeType = "text/plain", storage = ArtifactStorage.Inline(""), createdAt = Instant.ofEpochSecond(2))
        val first = ChatConversation(title = "First", items = listOf(old))
        val second = ChatConversation(title = "Second", items = listOf(MessageItem(role = MessageRole.User, text = "Hi"), new))
        assertEquals(listOf("New" to "Second", "Old" to "First"), artifactEntries(listOf(first, second)).map { it.second.title to it.first.title })
    }

    @Test
    fun photoSelectionKeepsPickOrderAndRespectsTheLimit() {
        var selection = PhotoSelection.toggled(emptyList(), "a", maxSelection = 2)
        selection = PhotoSelection.toggled(selection, "b", maxSelection = 2)
        assertEquals(listOf("a", "b"), PhotoSelection.toggled(selection, "c", maxSelection = 2))
        assertEquals(listOf("b"), PhotoSelection.toggled(selection, "a", maxSelection = 2))
        assertEquals(listOf("s2", "s1"), PhotoSelection.initial(listOf("s1", "s2"), listOf("s2", "missing", "s2", "s1"), maxSelection = 10))
        assertEquals(listOf("s2"), PhotoSelection.initial(listOf("s1", "s2"), listOf("s2", "s1"), maxSelection = 1))
        assertTrue(PhotoSelection.initial(listOf("s1"), listOf("s1"), maxSelection = 0).isEmpty())
    }

    @ParameterizedTest
    @CsvSource(
        "https://example.com/mcp, true",
        "HTTPS://example.com, true",
        "http://example.com/mcp, false",
        "https://, false",
        "example.com/mcp, false",
        "'https://exa mple.com', false",
        "'', false",
    )
    fun customConnectorsAcceptOnlyHttpsAddressesWithAHost(address: String, isValid: Boolean) {
        assertEquals(isValid, ConnectorPolicyText.validatedServerUrl(address) != null)
    }
}
