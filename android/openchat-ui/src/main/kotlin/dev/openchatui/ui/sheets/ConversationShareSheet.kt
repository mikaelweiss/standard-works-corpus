package dev.openchatui.ui.sheets

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import dev.openchatui.models.ChatConversation
import dev.openchatui.models.ChatError
import dev.openchatui.models.OpenChatLog
import dev.openchatui.ui.foundation.CapabilityShareItem
import dev.openchatui.ui.foundation.OpenChatIcons
import dev.openchatui.ui.foundation.OpenChatShareAccess
import dev.openchatui.ui.foundation.OpenChatSharingProvider
import dev.openchatui.ui.foundation.SelectionCheckmark
import dev.openchatui.ui.foundation.SheetDivider
import dev.openchatui.ui.foundation.SheetPrimaryButton
import dev.openchatui.ui.foundation.SheetRow
import dev.openchatui.ui.foundation.SheetScaffold
import dev.openchatui.ui.foundation.SheetSection
import dev.openchatui.ui.foundation.shareItem
import kotlinx.coroutines.launch

/**
 * "Share": who can open the chat's link, then the link handed to the system share sheet. Choosing
 * "Only you have access" turns an existing link off. Only the messages so far are shared.
 */
@Composable
internal fun ConversationShareSheet(conversation: ChatConversation, sharing: OpenChatSharingProvider, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var access by remember { mutableStateOf(OpenChatShareAccess.AnyoneWithLink) }
    var isWorking by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(conversation.id) {
        val current = sharing.currentAccess(conversation.id)
        access = if (current in sharing.supportedAccess) current else sharing.supportedAccess.firstOrNull() ?: OpenChatShareAccess.AnyoneWithLink
    }

    fun run(work: suspend () -> Unit, onFailure: () -> Unit) {
        isWorking = true
        errorText = null
        scope.launch {
            try {
                work()
            } catch (error: Throwable) {
                OpenChatLog("UI.Share").error("Changing chat sharing failed: ${ChatError.wrap(error).diagnosticMessage}")
                errorText = "That didn't work. Check your connection and try again."
                onFailure()
            } finally {
                isWorking = false
            }
        }
    }

    // Turning the link off happens right away; opening it up waits for Share link.
    fun choose(option: OpenChatShareAccess) {
        if (option == access) return
        val previous = access
        access = option
        if (option != OpenChatShareAccess.OnlyMe) return
        run({ sharing.setAccess(OpenChatShareAccess.OnlyMe, conversation) }, onFailure = { access = previous })
    }

    val footer = errorText
        ?: if (access == OpenChatShareAccess.OnlyMe) "Only you can see this chat." else "Only messages up to this point will be shared."

    SheetScaffold("Share", onClose) {
        SheetSection {
            SheetRow(title = conversation.title, icon = OpenChatIcons.Chat)
        }
        if (sharing.supportedAccess.size > 1) {
            SheetSection(title = "Who has access", footer = footer) {
                sharing.supportedAccess.forEachIndexed { index, option ->
                    if (index > 0) SheetDivider()
                    SheetRow(
                        title = if (option == OpenChatShareAccess.OnlyMe) "Only you have access" else "Anyone with the link",
                        icon = if (option == OpenChatShareAccess.OnlyMe) OpenChatIcons.Lock else OpenChatIcons.named("globe"),
                        enabled = !isWorking,
                        onClick = { choose(option) },
                    ) { SelectionCheckmark(access == option) }
                }
            }
        } else {
            SheetSection(footer = footer) {}
        }
        SheetPrimaryButton(
            title = if (isWorking) "Working..." else "Share link",
            icon = OpenChatIcons.Share,
            enabled = !isWorking && access == OpenChatShareAccess.AnyoneWithLink,
            onClick = {
                run({
                    sharing.setAccess(OpenChatShareAccess.AnyoneWithLink, conversation)?.let { url ->
                        shareItem(context, CapabilityShareItem.Url(url))
                    }
                }, onFailure = {})
            },
        )
    }
}
