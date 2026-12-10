package dev.openchatui.ui.conversation

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.openchatui.core.ChatSession
import dev.openchatui.core.ChatSessionCommand
import dev.openchatui.core.ChatWorkspace
import dev.openchatui.models.ArtifactItem
import dev.openchatui.models.ChatAttachment
import dev.openchatui.models.ChatTheme
import dev.openchatui.models.JsonValue
import dev.openchatui.models.OpenChatBrandConfig
import dev.openchatui.transports.MockScenario
import dev.openchatui.ui.foundation.CapabilityShareItem
import dev.openchatui.ui.foundation.CapabilityViewContext
import dev.openchatui.ui.foundation.OpenChatClipboard
import dev.openchatui.ui.foundation.OpenChatConfiguration
import dev.openchatui.ui.foundation.shareItem
import dev.openchatui.ui.workspace.WorkspaceShellOptions
import java.util.UUID

/** Sheets `ChatView` can present. */
internal sealed interface ChatSheet {
    data object Model : ChatSheet
    data object More : ChatSheet
    data object Connectors : ChatSheet
    data object Skills : ChatSheet
    data object ProjectPicker : ChatSheet
    data object Outline : ChatSheet
    data object Activity : ChatSheet
    data object LiveVoice : ChatSheet
    data object Share : ChatSheet
    class Capability(val title: String, val content: @Composable () -> Unit) : ChatSheet
}

/** The inline drawer open below the composer. */
public enum class ComposerDrawer(public val rawValue: String) {
    Camera("camera"),
    Photos("photos");

    public companion object {
        /** Maps a harness scenario's drawer. */
        public fun from(drawer: MockScenario.ComposerDrawer): ComposerDrawer = when (drawer) {
            MockScenario.ComposerDrawer.Camera -> Camera
            MockScenario.ComposerDrawer.Photos -> Photos
        }
    }
}

/** What a workspace shell adds around an embedded `ChatView`. */
public class ChatShellChrome(
    public val workspace: ChatWorkspace,
    public val options: WorkspaceShellOptions,
    public val openSidebar: () -> Unit,
    /** Shown under the idle composer on an empty or Incognito chat, for example the bottom tab bar. */
    public val bottomBar: (@Composable () -> Unit)? = null,
)

/**
 * Presentation-only state for one `ChatView`: open sheets, drawers, draft attachments, find, and
 * scroll targets. Conversation state and every action that changes it stay in `ChatSession`.
 */
internal class ChatScreenState(
    drawer: ComposerDrawer? = null,
    draftAttachments: List<ChatAttachment> = emptyList(),
    initialSelectedPhotoIds: List<String> = emptyList(),
) {
    var activeSheet: ChatSheet? by mutableStateOf(null)
    var fullScreenArtifact: ArtifactItem? by mutableStateOf(null)
    var drawer: ComposerDrawer? by mutableStateOf(drawer)
    var draftAttachments: List<ChatAttachment> by mutableStateOf(draftAttachments)
    var isComposerFocusRequested: Boolean by mutableStateOf(false)

    /** Mirrors the composer's keyboard focus so outer chrome can step aside. */
    var isComposerFocused: Boolean by mutableStateOf(false)
    var notice: String? by mutableStateOf(null)

    var isFindActive: Boolean by mutableStateOf(false)
    var findQuery: String by mutableStateOf("")
    var find: FindInSessionState by mutableStateOf(FindInSessionState())

    /** Item to scroll to next; cleared by the thread once it scrolls. */
    var scrollTarget: String? by mutableStateOf(null)
    var isScrolledUp: Boolean by mutableStateOf(false)

    var isRenaming: Boolean by mutableStateOf(false)
    var renameText: String by mutableStateOf("")
    var isConfirmingDelete: Boolean by mutableStateOf(false)

    /** Turn-based voice mode while it runs. */
    var voiceMode: dev.openchatui.ui.composer.VoiceModeController? by mutableStateOf(null)

    /** How long the last voice chat lasted, for the "Voice chat ended" pill. */
    var endedVoiceChatMillis: Long? by mutableStateOf(null)

    /** Sample photos pre-selected the first time the photos drawer opens. Consumed once. */
    var initialSelectedPhotoIds: List<String> by mutableStateOf(initialSelectedPhotoIds)

    val activeHighlight: String?
        get() = if (isFindActive && findQuery.isNotBlank()) findQuery else null

    /** Shows a short notice above the composer. `ChatView` clears it after a few seconds. */
    fun show(notice: String) {
        this.notice = notice
    }

    fun attach(attachments: List<ChatAttachment>) {
        val existing = draftAttachments.map { it.id }.toSet()
        draftAttachments = draftAttachments + attachments.filter { it.id !in existing }
    }

    fun removeAttachment(id: UUID) {
        draftAttachments = draftAttachments.filter { it.id != id }
    }

    companion object {
        const val BOTTOM_ID: String = "thread-bottom"
    }
}

/** The [CapabilityViewContext] handed to registered capability views inside a `ChatView`. */
internal class ChatCapabilityContext(
    private val session: ChatSession,
    private val screen: ChatScreenState,
    private val configuration: OpenChatConfiguration,
    private val androidContext: Context,
) : CapabilityViewContext {
    override var theme: ChatTheme by mutableStateOf(configuration.theme ?: configuration.brand.darkTheme)
    override val brand: OpenChatBrandConfig = configuration.brand

    override val conversationId: UUID
        get() = session.conversation.value.id

    override val isIncognito: Boolean
        get() = session.conversation.value.isIncognito

    override fun sendFollowUp(text: String) {
        if (session.isGenerating.value) {
            screen.show("Wait for the current reply to finish, then try again.")
            return
        }
        session.send(ChatSessionCommand.SendMessage(text))
    }

    override fun presentSheet(title: String, content: @Composable () -> Unit) {
        screen.activeSheet = ChatSheet.Capability(title, content)
    }

    override fun openArtifact(artifact: ArtifactItem) {
        screen.fullScreenArtifact = artifact
    }

    override fun copyToClipboard(text: String) {
        OpenChatClipboard.copy(androidContext, text)
        screen.show("Copied")
    }

    override val sharesLinks: Boolean
        get() = configuration.sharing != null

    override fun renameArtifact(artifactId: String, title: String) {
        session.send(ChatSessionCommand.RenameArtifact(artifactId, title))
    }

    override suspend fun artifactShareLink(artifact: ArtifactItem): String? =
        configuration.sharing?.shareLink(artifact, conversationId)

    override fun share(item: CapabilityShareItem) {
        shareItem(androidContext, item)
    }

    override fun persistCardState(state: JsonValue, key: String) {
        configuration.cardStateStore.setState(state, key, conversationId)
    }

    override fun loadCardState(key: String): JsonValue? = configuration.cardStateStore.state(key, conversationId)
}
