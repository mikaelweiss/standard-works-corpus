@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.openchatui.ui.composer

import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.ui.graphics.Color

import androidx.compose.foundation.verticalScroll

import dev.openchatui.ui.conversation.SkillMatcher

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.openchatui.core.ChatSession
import dev.openchatui.core.ChatSessionCommand
import dev.openchatui.models.ChatAttachment
import dev.openchatui.models.ChatSkill
import dev.openchatui.models.ReasoningEffort
import dev.openchatui.ui.conversation.ChatScreenState
import dev.openchatui.ui.conversation.ChatSheet
import dev.openchatui.ui.conversation.ComposerDrawer
import dev.openchatui.ui.conversation.MenuItem
import dev.openchatui.ui.conversation.slug
import dev.openchatui.ui.foundation.AttachmentImage
import dev.openchatui.ui.foundation.AttachmentLoader
import dev.openchatui.ui.foundation.LocalChatBrand
import dev.openchatui.ui.foundation.LocalChatTheme
import dev.openchatui.ui.foundation.OpenChatConfiguration
import dev.openchatui.ui.foundation.OpenChatIcons
import dev.openchatui.ui.foundation.PrimaryCircleButton
import dev.openchatui.ui.foundation.accentColor
import dev.openchatui.ui.foundation.bodyStyle
import dev.openchatui.ui.foundation.button
import dev.openchatui.ui.foundation.captionStyle
import dev.openchatui.ui.foundation.chipRadius
import dev.openchatui.ui.foundation.composerRadius
import dev.openchatui.ui.foundation.elevatedSurfaceColor
import dev.openchatui.ui.foundation.glassSurface
import dev.openchatui.ui.foundation.hairlineColor
import dev.openchatui.ui.foundation.mutedTextColor
import dev.openchatui.ui.foundation.onAccentColor
import dev.openchatui.ui.foundation.primaryActionFill
import dev.openchatui.ui.foundation.primaryActionForeground
import dev.openchatui.ui.foundation.primaryTextColor
import dev.openchatui.ui.foundation.recordingColor
import dev.openchatui.ui.foundation.resolvedComposerPlaceholder
import dev.openchatui.ui.foundation.secondaryTextColor
import kotlinx.coroutines.launch

/** Actions in the composer's `+` menu. */
public enum class ComposerPlusAction(public val title: String) {
    Camera("Camera"),
    Photos("Photos"),
    Files("Files"),
    Project("Project"),
    Connectors("Connectors"),
    Skills("Skills"),
    Model("Model"),
    More("More");

    public val icon: ImageVector
        get() = when (this) {
            Camera -> OpenChatIcons.Camera
            Photos -> OpenChatIcons.Photos
            Files -> OpenChatIcons.Files
            Project -> OpenChatIcons.Folder
            Connectors -> OpenChatIcons.Connectors
            Skills -> OpenChatIcons.Skills
            Model -> OpenChatIcons.Model
            More -> OpenChatIcons.MoreOptions
        }
}

/**
 * Floating composer. Idle it is one pill with a 28dp radius; focused, with text, attachments,
 * skills, or an open drawer it expands into a card with a model pill and Send or Stop.
 * The camera and photos drawers open directly below it.
 */
@Composable
internal fun ChatComposerView(
    session: ChatSession,
    screen: ChatScreenState,
    configuration: OpenChatConfiguration,
    canUseProjects: Boolean,
) {
    val theme = LocalChatTheme.current
    val brand = LocalChatBrand.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focusRequester = remember { FocusRequester() }

    val sessionDraft by session.draft.collectAsState()
    val isGenerating by session.isGenerating.collectAsState()
    val sessionConfiguration by session.configuration.collectAsState()
    var field by remember { mutableStateOf(TextFieldValue(sessionDraft, TextRange(sessionDraft.length))) }
    var isTextFocused by remember { mutableStateOf(false) }
    var isTranscribing by remember { mutableStateOf(false) }

    // Picks up draft changes made elsewhere, such as dictation or a workspace restoring a draft.
    LaunchedEffect(sessionDraft) {
        // Only adopt the session's value if it is still current, so a late emission never undoes typing.
        if (sessionDraft != field.text && sessionDraft == session.draft.value) {
            field = TextFieldValue(sessionDraft, TextRange(sessionDraft.length))
        }
    }

    val voice = configuration.registry.voice
    val isRecording = voice?.isRecording ?: false
    val enabledSkills = sessionConfiguration.skills.filter { it.isEnabled }
    val composerOptions = configuration.composerOptions
    val showsSecondaryRow = composerOptions.plusMenu || composerOptions.modelPicker || (composerOptions.dictation && voice != null)
    val hasContent = field.text.isNotBlank() || screen.draftAttachments.isNotEmpty()
    val isExpanded = isTextFocused || screen.isComposerFocusRequested || field.text.isNotEmpty() || screen.draftAttachments.isNotEmpty() ||
        screen.drawer != null || enabledSkills.isNotEmpty() || isRecording || isTranscribing || isGenerating

    val fileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            val attachments = AttachmentLoader.load(context, uris)
            if (attachments.size < uris.size) screen.show("Some files couldn't be attached.")
            screen.attach(attachments)
        }
    }

    fun updateDraft(value: TextFieldValue) {
        field = value
        session.draft.value = value.text
    }

    fun send() {
        if (isGenerating || !hasContent) return
        val text = field.text
        val attachments = screen.draftAttachments
        updateDraft(TextFieldValue(""))
        screen.draftAttachments = emptyList()
        screen.drawer = null
        session.send(ChatSessionCommand.SendMessage(text, attachments))
        screen.scrollTarget = ChatScreenState.BOTTOM_ID
    }

    /** The app's own realtime voice screen when it has one, else the built-in turn-based voice mode. */
    fun startVoiceMode() {
        focusManager.clearFocus()
        val provider = voice
        when {
            configuration.registry.liveVoice != null -> screen.activeSheet = ChatSheet.LiveVoice
            provider != null -> {
                screen.endedVoiceChatMillis = null
                val controller = VoiceModeController(provider, session) { message ->
                    screen.voiceMode?.end()
                    screen.voiceMode = null
                    screen.show(message)
                }
                screen.voiceMode = controller
                controller.start(scope)
            }
            else -> screen.show("Voice mode isn't set up in this app.")
        }
    }

    fun endVoiceMode() {
        val controller = screen.voiceMode ?: return
        screen.endedVoiceChatMillis = controller.end()
        screen.voiceMode = null
    }

    fun toggleDictation() {
        val provider = voice ?: run {
            screen.show("Dictation isn't set up in this app.")
            return
        }
        if (provider.isRecording) {
            isTranscribing = true
            scope.launch {
                val transcript = provider.stopRecordingAndTranscribe()
                isTranscribing = false
                if (transcript.isNullOrEmpty()) {
                    screen.show("Nothing was transcribed. Try again.")
                    return@launch
                }
                val updated = if (field.text.isEmpty()) transcript else field.text + " " + transcript
                updateDraft(TextFieldValue(updated, TextRange(updated.length)))
                screen.isComposerFocusRequested = true
            }
        } else {
            scope.launch {
                provider.startRecording()
                if (!provider.isRecording) screen.show("Dictation couldn't start. Check microphone access in Settings.")
            }
        }
    }

    fun handle(action: ComposerPlusAction) {
        when (action) {
            ComposerPlusAction.Camera -> {
                focusManager.clearFocus()
                screen.drawer = ComposerDrawer.Camera
            }
            ComposerPlusAction.Photos -> {
                focusManager.clearFocus()
                screen.drawer = ComposerDrawer.Photos
            }
            ComposerPlusAction.Files -> fileLauncher.launch(arrayOf("*/*"))
            ComposerPlusAction.Project -> screen.activeSheet = ChatSheet.ProjectPicker
            ComposerPlusAction.Connectors -> screen.activeSheet = ChatSheet.Connectors
            ComposerPlusAction.Skills -> screen.activeSheet = ChatSheet.Skills
            ComposerPlusAction.Model -> screen.activeSheet = ChatSheet.Model
            ComposerPlusAction.More -> screen.activeSheet = ChatSheet.More
        }
    }

    // Hiding the keyboard with Back ends editing, so the composer collapses and the navigation bar returns.
    val isImeVisible = WindowInsets.isImeVisible
    var wasImeVisible by remember { mutableStateOf(isImeVisible) }
    LaunchedEffect(isImeVisible) {
        if (wasImeVisible && !isImeVisible && isTextFocused) focusManager.clearFocus()
        wasImeVisible = isImeVisible
    }

    LaunchedEffect(screen.isComposerFocusRequested, isExpanded) {
        if (screen.isComposerFocusRequested && isExpanded) {
            // The text field joins the layout as the card expands; it may not be attached on the first frame.
            if (focusRequester.requestFocus(FocusDirection.Enter).not()) withFrameNanos { focusRequester.requestFocus() }
            keyboard?.show()
        }
    }

    val modelName = configuration.model(sessionConfiguration.model)?.displayName ?: sessionConfiguration.model
    val effortName = sessionConfiguration.reasoningEffort?.takeIf { it != ReasoningEffort.None }?.displayName
    val modelChip: @Composable () -> Unit = {
        androidx.compose.material3.AssistChip(
            onClick = { screen.activeSheet = ChatSheet.Model },
            label = { Text(listOfNotNull(modelName, effortName).joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            trailingIcon = { Icon(OpenChatIcons.ChevronDown, contentDescription = null, modifier = Modifier.size(18.dp)) },
            modifier = Modifier.widthIn(max = 240.dp).semantics { contentDescription = "Model: " + listOfNotNull(modelName, effortName).joinToString(" ") },
        )
    }

    val slashSuggestions = SkillMatcher.slashQuery(field.text)?.let { query ->
        SkillMatcher.matches(query, sessionConfiguration.skills.filter { !it.isEnabled })
    }.orEmpty()

    Column(Modifier.fillMaxWidth()) {
        AnimatedVisibility(
            visible = slashSuggestions.isNotEmpty(),
            enter = expandVertically(expandFrom = Alignment.Bottom) + fadeIn(),
            exit = shrinkVertically(shrinkTowards = Alignment.Bottom) + fadeOut(),
        ) {
            SlashSuggestionList(slashSuggestions) { skill ->
                SkillMatcher.slashQuery(field.text)?.let { query ->
                    val trimmed = field.text.dropLast(query.length + 1)
                    updateDraft(TextFieldValue(trimmed, TextRange(trimmed.length)))
                }
                session.send(ChatSessionCommand.SetSkillEnabled(skill.id, true))
            }
        }
        val voiceMode = screen.voiceMode
        if (voiceMode != null) {
            VoiceModeBar(
                voiceMode,
                onEnd = ::endVoiceMode,
                plusMenu = { if (composerOptions.plusMenu) ComposerPlusMenu(canUseProjects, ::handle) },
                modelChip = { if (composerOptions.modelPicker) modelChip() },
            )
        } else Box(
            Modifier
                .padding(horizontal = 12.dp)
                .padding(bottom = if (screen.drawer == null) 8.dp else 10.dp)
                .fillMaxWidth()
                .glassSurface(RoundedCornerShape(theme.composerRadius))
                .animateContentSize(spring(stiffness = 900f)),
        ) {
            if (!isExpanded && showsSecondaryRow) {
                Row(Modifier.padding(6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (composerOptions.plusMenu) ComposerPlusMenu(canUseProjects, ::handle)
                    Text(
                        brand.resolvedComposerPlaceholder,
                        style = theme.bodyStyle.copy(color = theme.mutedTextColor),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 36.dp)
                            .clickable(role = Role.Button) { screen.isComposerFocusRequested = true }
                            .padding(start = if (composerOptions.plusMenu) 0.dp else 10.dp, top = 7.dp, bottom = 7.dp)
                            .semantics { contentDescription = brand.resolvedComposerPlaceholder },
                    )
                    if (composerOptions.dictation && voice != null) MicButton(isRecording, isTranscribing, ::toggleDictation)
                    if (composerOptions.liveVoice) {
                        PrimaryCircleButton(OpenChatIcons.Voice, "Start voice mode", ::startVoiceMode)
                    } else if (isGenerating) {
                        PrimaryCircleButton(OpenChatIcons.Stop, "Stop", { session.send(ChatSessionCommand.StopGeneration) })
                    } else {
                        PrimaryCircleButton(OpenChatIcons.Send, "Send", ::send, enabled = hasContent)
                    }
                }
            } else {
                Column(Modifier.padding(if (showsSecondaryRow) 10.dp else 6.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (screen.draftAttachments.isNotEmpty()) {
                        Row(
                            Modifier.horizontalScroll(rememberScrollState()).padding(top = 6.dp, end = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            for (attachment in screen.draftAttachments) {
                                AttachmentChip(attachment) { screen.removeAttachment(attachment.id) }
                            }
                        }
                    }
                    if (enabledSkills.isNotEmpty()) {
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            for (skill in enabledSkills) {
                                SkillChip(skill) { session.send(ChatSessionCommand.SetSkillEnabled(skill.id, false)) }
                            }
                        }
                    }
                    if (showsSecondaryRow) {
                        BasicTextField(
                            value = field,
                            onValueChange = ::updateDraft,
                            textStyle = theme.bodyStyle,
                            cursorBrush = SolidColor(theme.accentColor),
                            minLines = 1,
                            maxLines = 6,
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 6.dp)
                                .padding(top = 4.dp)
                                .focusRequester(focusRequester)
                                .onFocusChanged { state ->
                                    val lostFocus = isTextFocused && !state.isFocused
                                    isTextFocused = state.isFocused
                                    screen.isComposerFocused = state.isFocused
                                    if (state.isFocused) screen.drawer = null
                                    if (state.isFocused || lostFocus) screen.isComposerFocusRequested = false
                                },
                            decorationBox = { inner ->
                                Box {
                                    if (field.text.isEmpty()) Text(brand.resolvedComposerPlaceholder, style = theme.bodyStyle.copy(color = theme.mutedTextColor))
                                    inner()
                                }
                            },
                        )
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (composerOptions.plusMenu) ComposerPlusMenu(canUseProjects, ::handle)
                            if (composerOptions.modelPicker) modelChip()
                            Spacer(Modifier.weight(1f))
                            if (composerOptions.dictation && voice != null) MicButton(isRecording, isTranscribing, ::toggleDictation)
                            when {
                                isGenerating -> PrimaryCircleButton(OpenChatIcons.Stop, "Stop", { session.send(ChatSessionCommand.StopGeneration) })
                                hasContent -> PrimaryCircleButton(OpenChatIcons.Send, "Send", ::send)
                                composerOptions.liveVoice -> PrimaryCircleButton(OpenChatIcons.Voice, "Start voice mode", ::startVoiceMode)
                                else -> PrimaryCircleButton(OpenChatIcons.Send, "Send", ::send, enabled = false)
                            }
                        }
                    } else {
                        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            BasicTextField(
                                value = field,
                                onValueChange = ::updateDraft,
                                textStyle = theme.bodyStyle,
                                cursorBrush = SolidColor(theme.accentColor),
                                minLines = 1,
                                maxLines = 6,
                                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(start = 10.dp, top = 7.dp, bottom = 7.dp)
                                    .focusRequester(focusRequester)
                                    .onFocusChanged { state ->
                                        val lostFocus = isTextFocused && !state.isFocused
                                        isTextFocused = state.isFocused
                                        screen.isComposerFocused = state.isFocused
                                        if (state.isFocused) screen.drawer = null
                                        if (state.isFocused || lostFocus) screen.isComposerFocusRequested = false
                                    },
                                decorationBox = { inner ->
                                    Box {
                                        if (field.text.isEmpty()) Text(brand.resolvedComposerPlaceholder, style = theme.bodyStyle.copy(color = theme.mutedTextColor))
                                        inner()
                                    }
                                },
                            )
                            when {
                                isGenerating -> PrimaryCircleButton(OpenChatIcons.Stop, "Stop", { session.send(ChatSessionCommand.StopGeneration) })
                                hasContent -> PrimaryCircleButton(OpenChatIcons.Send, "Send", ::send)
                                composerOptions.liveVoice -> PrimaryCircleButton(OpenChatIcons.Voice, "Start voice mode", ::startVoiceMode)
                                else -> PrimaryCircleButton(OpenChatIcons.Send, "Send", ::send, enabled = false)
                            }
                        }
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = screen.drawer != null,
            enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(),
            exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut(),
        ) {
            when (screen.drawer) {
                ComposerDrawer.Camera -> InlineCameraDrawer(
                    samplePhoto = configuration.previewPhotos.firstOrNull(),
                    onCapture = { screen.attach(listOf(it)) },
                    onClose = { screen.drawer = null },
                )
                ComposerDrawer.Photos -> {
                    DisposableEffect(Unit) { onDispose { screen.initialSelectedPhotoIds = emptyList() } }
                    InlinePhotosDrawer(
                        samples = configuration.previewPhotos,
                        initialSelectedSampleIds = screen.initialSelectedPhotoIds,
                        onAttach = { attachments ->
                            screen.attach(attachments)
                            screen.drawer = null
                        },
                        onClose = { screen.drawer = null },
                    )
                }
                null -> Spacer(Modifier.height(0.dp))
            }
        }
    }
}

/** The `+` button and its menu: Camera, Photos, Files, Project, then Connectors, Skills, Model, More. */
@Composable
internal fun ComposerPlusMenu(canUseProjects: Boolean, onSelect: (ComposerPlusAction) -> Unit) {
    val theme = LocalChatTheme.current
    var isOpen by remember { mutableStateOf(false) }
    Box {
        androidx.compose.material3.FilledTonalIconButton(onClick = { isOpen = true }, modifier = Modifier.size(40.dp)) {
            Icon(OpenChatIcons.Add, contentDescription = "Add")
        }
        DropdownMenu(expanded = isOpen, onDismissRequest = { isOpen = false }) {
            for (action in listOf(ComposerPlusAction.Camera, ComposerPlusAction.Photos, ComposerPlusAction.Files, ComposerPlusAction.Project)) {
                val enabled = action != ComposerPlusAction.Project || canUseProjects
                MenuItem(action.title, action.icon, onClick = {
                    isOpen = false
                    onSelect(action)
                }, enabled = enabled)
            }
            HorizontalDivider()
            for (action in listOf(ComposerPlusAction.Connectors, ComposerPlusAction.Skills, ComposerPlusAction.Model, ComposerPlusAction.More)) {
                MenuItem(action.title, action.icon, onClick = {
                    isOpen = false
                    onSelect(action)
                })
            }
        }
    }
}

@Composable
private fun MicButton(isRecording: Boolean, isTranscribing: Boolean, onClick: () -> Unit) {
    val colors = if (isRecording) {
        androidx.compose.material3.IconButtonDefaults.filledIconButtonColors(
            containerColor = androidx.compose.material3.MaterialTheme.colorScheme.error,
            contentColor = androidx.compose.material3.MaterialTheme.colorScheme.onError,
        )
    } else {
        androidx.compose.material3.IconButtonDefaults.filledTonalIconButtonColors()
    }
    androidx.compose.material3.FilledIconButton(
        onClick = onClick,
        enabled = !isTranscribing,
        colors = colors,
        modifier = Modifier.size(40.dp).clearAndSetSemantics {
            contentDescription = if (isRecording) "Stop dictation" else "Dictate"
            role = Role.Button
        },
    ) {
        if (isTranscribing) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        } else {
            Icon(OpenChatIcons.Mic, contentDescription = null, modifier = Modifier.size(20.dp))
        }
    }
}

/** 64dp attachment thumbnail with a circular remove button. */
@Composable
internal fun AttachmentChip(attachment: ChatAttachment, onRemove: () -> Unit) {
    val theme = LocalChatTheme.current
    Box(Modifier.padding(top = 6.dp, end = 6.dp)) {
        val shape = RoundedCornerShape(theme.chipRadius)
        if (attachment.kind == ChatAttachment.Kind.Image) {
            AttachmentImage(attachment.data, Modifier.size(64.dp).clip(shape).semantics { contentDescription = attachment.filename })
        } else {
            Column(
                Modifier.size(64.dp).clip(shape).background(theme.elevatedSurfaceColor).semantics(mergeDescendants = true) { contentDescription = attachment.filename },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(if (attachment.kind == ChatAttachment.Kind.Audio) OpenChatIcons.Voice else OpenChatIcons.Document, null, tint = theme.secondaryTextColor, modifier = Modifier.size(20.dp))
                val extension = attachment.filename.substringAfterLast('.', "").uppercase().ifEmpty { "File" }
                Text(extension, style = theme.captionStyle.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold), maxLines = 1)
            }
        }
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .offset(x = 6.dp, y = (-6).dp)
                .size(20.dp)
                .clip(CircleShape)
                .background(theme.primaryActionFill)
                .button("Remove ${attachment.filename}", onClick = onRemove),
            contentAlignment = Alignment.Center,
        ) {
            Icon(OpenChatIcons.Close, null, tint = theme.primaryActionForeground, modifier = Modifier.size(12.dp))
        }
    }
}

/** Skills matching the "/query" being typed, in a tonal card above the composer. */
@Composable
private fun SlashSuggestionList(skills: List<ChatSkill>, onPick: (ChatSkill) -> Unit) {
    androidx.compose.material3.Surface(
        shape = RoundedCornerShape(20.dp),
        color = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 2.dp,
        modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 8.dp).fillMaxWidth().heightIn(max = 240.dp),
    ) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = 6.dp)) {
            for (skill in skills) {
                androidx.compose.material3.ListItem(
                    headlineContent = { Text(skill.slug(), fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, color = androidx.compose.material3.MaterialTheme.colorScheme.primary) },
                    supportingContent = { Text(skill.summary, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    colors = androidx.compose.material3.ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable(role = Role.Button) { onPick(skill) },
                )
            }
        }
    }
}

/** `/skill-name ×` chip for a skill added to the message. */
@Composable
internal fun SkillChip(skill: ChatSkill, onRemove: () -> Unit) {
    androidx.compose.material3.InputChip(
        selected = true,
        onClick = onRemove,
        label = { Text(skill.slug()) },
        trailingIcon = { Icon(OpenChatIcons.Close, contentDescription = "Remove ${skill.name}", modifier = Modifier.size(18.dp)) },
    )
}
