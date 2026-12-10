@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package dev.openchatui.ui.workspace

import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TextButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.IconButton
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.activity.compose.BackHandler
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.openchatui.core.ChatWorkspace
import dev.openchatui.core.ChatWorkspaceCommand
import dev.openchatui.models.ChatAttachment
import dev.openchatui.models.ChatError
import dev.openchatui.models.ChatProject
import dev.openchatui.models.OpenChatLog
import dev.openchatui.ui.composer.InlineCameraDrawer
import dev.openchatui.ui.conversation.MenuItem
import dev.openchatui.ui.foundation.AttachmentLoader
import dev.openchatui.ui.foundation.DisclosureChevron
import dev.openchatui.ui.foundation.LocalChatBrand
import dev.openchatui.ui.foundation.LocalChatTheme
import dev.openchatui.ui.foundation.OpenChatConfiguration
import dev.openchatui.ui.foundation.OpenChatIcons
import dev.openchatui.ui.foundation.OpenChatSheet
import dev.openchatui.ui.foundation.SheetPrimaryButton
import dev.openchatui.ui.foundation.SheetRow
import dev.openchatui.ui.foundation.SheetScaffold
import dev.openchatui.ui.foundation.SheetSection
import dev.openchatui.ui.foundation.SheetTextInput
import dev.openchatui.ui.foundation.ThemedTextField
import dev.openchatui.ui.foundation.accentColor
import dev.openchatui.ui.foundation.bodyStyle
import dev.openchatui.ui.foundation.button
import dev.openchatui.ui.foundation.captionStyle
import dev.openchatui.ui.foundation.elevatedSurfaceColor
import dev.openchatui.ui.foundation.hairlineColor
import dev.openchatui.ui.foundation.headlineStyle
import dev.openchatui.ui.foundation.mutedTextColor
import dev.openchatui.ui.foundation.primaryTextColor
import dev.openchatui.ui.foundation.secondaryTextColor
import dev.openchatui.ui.sheets.ArtifactExport
import dev.openchatui.ui.sheets.CreateProjectSheet
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val log = OpenChatLog("UI.Projects")

/** Projects: Pinned and All projects, an Active/Archived filter, and "New project". Opens a project in place. */
@Composable
internal fun ProjectsHubView(
    workspace: ChatWorkspace,
    configuration: OpenChatConfiguration,
    onOpenChat: () -> Unit,
    openSidebar: (() -> Unit)? = null,
    bottomBar: (@Composable () -> Unit)? = null,
) {
    val projects by workspace.projects.collectAsState()
    var showsArchived by rememberSaveable { mutableStateOf(false) }
    var isCreating by remember { mutableStateOf(false) }
    var filterOpen by remember { mutableStateOf(false) }
    var openProjectId by rememberSaveable { mutableStateOf<String?>(null) }

    openProjectId?.let { id ->
        ProjectDetailView(workspace, configuration, UUID.fromString(id), onOpenChat, onBack = { openProjectId = null })
        return
    }

    val archived = projects.filter { it.isArchived }.sortedByDescending { it.updatedAt }
    val active = projects.filter { !it.isArchived }.sortedByDescending { it.updatedAt }
    val pinned = projects.filter { it.isPinned && !it.isArchived }
    TabScaffold(
        title = if (showsArchived) "Archived projects" else "Projects",
        openSidebar = openSidebar,
        bottomBar = bottomBar,
        actions = {
            Box {
                IconButton(onClick = { filterOpen = true }) { Icon(OpenChatIcons.Filter, contentDescription = "Filter projects") }
                DropdownMenu(expanded = filterOpen, onDismissRequest = { filterOpen = false }) {
                    MenuItem("Active", if (!showsArchived) OpenChatIcons.Check else OpenChatIcons.Folder, onClick = {
                        showsArchived = false
                        filterOpen = false
                    })
                    MenuItem("Archived", if (showsArchived) OpenChatIcons.Check else OpenChatIcons.Archive, onClick = {
                        showsArchived = true
                        filterOpen = false
                    })
                }
            }
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                text = { Text("New project") },
                icon = { Icon(OpenChatIcons.Add, contentDescription = null) },
                onClick = { isCreating = true },
            )
        },
    ) { padding, _ ->
        val open: (ChatProject) -> Unit = { openProjectId = it.id.toString() }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding).padding(bottom = 88.dp)) {
            if (showsArchived) {
                ProjectSection(workspace, "Archived", archived, "No archived projects.", open)
            } else {
                if (pinned.isNotEmpty()) ProjectSection(workspace, "Pinned", pinned, null, open)
                ProjectSection(workspace, "All projects", active, "Projects keep related chats, files, and instructions together.", open)
            }
        }
    }

    if (isCreating) {
        OpenChatSheet(onDismiss = { isCreating = false }, fullHeight = true) {
            CreateProjectSheet(
                onCreate = { name, goal -> workspace.send(ChatWorkspaceCommand.CreateProject(name, goal)) },
                onClose = { isCreating = false },
            )
        }
    }
}

@Composable
private fun ProjectSection(workspace: ChatWorkspace, title: String, projects: List<ChatProject>, emptyText: String?, onOpen: (ChatProject) -> Unit) {
    val conversations by workspace.conversations.collectAsState()
    if (projects.isEmpty()) {
        if (emptyText != null) SheetSection(title = title) { SheetRow(title = emptyText) }
        return
    }
    SheetSection(title = title) {
        projects.forEachIndexed { index, project ->
            val count = conversations.count { it.projectId == project.id }
            var menuOpen by remember { mutableStateOf(false) }
            Box {
                SheetRow(
                    title = project.name,
                    icon = if (project.isPinned) OpenChatIcons.Pin else OpenChatIcons.Folder,
                    subtitle = if (count == 1) "1 chat" else "$count chats",
                    modifier = Modifier.combinedClickable(role = Role.Button, onLongClick = { menuOpen = true }) { onOpen(project) },
                ) { DisclosureChevron() }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    MenuItem(if (project.isPinned) "Unpin" else "Pin", OpenChatIcons.Pin, onClick = {
                        menuOpen = false
                        workspace.send(ChatWorkspaceCommand.UpdateProject(project.copy(isPinned = !project.isPinned)))
                    })
                    MenuItem(if (project.isArchived) "Unarchive" else "Archive", OpenChatIcons.Archive, onClick = {
                        menuOpen = false
                        workspace.send(ChatWorkspaceCommand.ArchiveProject(project.id, !project.isArchived))
                    })
                }
            }
        }
    }
}

/** One project: Instructions, Files, Memory, and its recent chats. */
@Composable
internal fun ProjectDetailView(
    workspace: ChatWorkspace,
    configuration: OpenChatConfiguration,
    projectId: UUID,
    onOpenChat: () -> Unit,
    onBack: () -> Unit,
) {
    val theme = LocalChatTheme.current
    val brand = LocalChatBrand.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val projects by workspace.projects.collectAsState()
    val conversations by workspace.conversations.collectAsState()
    val project = projects.firstOrNull { it.id == projectId }
    var instructionsDraft by rememberSaveable { mutableStateOf("") }
    var isEditingInstructions by rememberSaveable { mutableStateOf(false) }
    var files by remember { mutableStateOf<List<ChatAttachment>>(emptyList()) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var addMenuOpen by remember { mutableStateOf(false) }
    var isTakingPhoto by remember { mutableStateOf(false) }
    var isAddingText by remember { mutableStateOf(false) }
    val provider = configuration.projectFiles

    fun reloadFiles() {
        files = provider?.files(projectId) ?: emptyList()
    }

    fun add(attachments: List<ChatAttachment>) {
        if (provider == null || attachments.isEmpty()) return
        errorText = null
        scope.launch {
            for (attachment in attachments) {
                try {
                    provider.addFile(attachment, projectId)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    log.error("Adding project file failed: ${ChatError.wrap(error).diagnosticMessage}")
                    errorText = "Some files couldn't be added."
                }
            }
            reloadFiles()
        }
    }

    fun remove(file: ChatAttachment) {
        if (provider == null) return
        scope.launch {
            try {
                provider.removeFile(file.id, projectId)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                log.error("Removing project file failed: ${ChatError.wrap(error).diagnosticMessage}")
                errorText = "That file couldn't be removed."
            }
            reloadFiles()
        }
    }

    LaunchedEffect(projectId) { reloadFiles() }
    val fileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) scope.launch { add(AttachmentLoader.load(context, uris)) }
    }
    val photoLauncher = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { uris ->
        if (uris.isNotEmpty()) scope.launch { add(AttachmentLoader.load(context, uris, imageNamePrefix = "Photo")) }
    }

    BackHandler(onBack = onBack)
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(project?.name ?: "Project", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(OpenChatIcons.Back, contentDescription = "Back") } },
            )
        },
    ) { padding ->
      Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (project == null) {
            SheetSection { SheetRow(title = "This project was deleted.") }
            return@Column
        }

        SheetSection(title = "Instructions", footer = "Added to every chat in this project.") {
            Column(Modifier.padding(horizontal = 24.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (isEditingInstructions) {
                    OutlinedTextField(
                        instructionsDraft,
                        { instructionsDraft = it },
                        placeholder = { Text("How should ${brand.assistantName} work in this project?") },
                        minLines = 3,
                        maxLines = 12,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { isEditingInstructions = false }) { Text("Cancel") }
                        TextButton(onClick = {
                            workspace.send(ChatWorkspaceCommand.UpdateProject(project.copy(instructions = instructionsDraft.trim())))
                            isEditingInstructions = false
                        }) { Text("Save") }
                    }
                } else {
                    Text(
                        project.instructions.ifEmpty { "No instructions yet." },
                        style = MaterialTheme.typography.bodyLarge,
                        color = if (project.instructions.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                    )
                    TextButton(onClick = {
                        instructionsDraft = project.instructions
                        isEditingInstructions = true
                    }, contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
                        Text(if (project.instructions.isEmpty()) "Add instructions" else "Edit instructions")
                    }
                }
            }
        }

        if (provider == null) {
            SheetSection(title = "Files") { SheetRow(title = "Project files aren't available in this app.", icon = OpenChatIcons.Document) }
        } else {
            SheetSection(title = "Files", footer = errorText) {
                files.forEachIndexed { index, file ->
                    SheetRow(title = file.filename, icon = if (file.kind == ChatAttachment.Kind.Image) OpenChatIcons.Image else OpenChatIcons.Document) {
                        IconButton(onClick = { remove(file) }) { Icon(OpenChatIcons.Delete, contentDescription = "Remove ${file.filename}") }
                    }
                }
                Box {
                    SheetRow(title = "Add files", icon = OpenChatIcons.Add, onClick = { addMenuOpen = true })
                    DropdownMenu(expanded = addMenuOpen, onDismissRequest = { addMenuOpen = false }) {
                        MenuItem("Take photo", OpenChatIcons.Camera, onClick = {
                            addMenuOpen = false
                            isTakingPhoto = true
                        })
                        MenuItem("Choose photo", OpenChatIcons.Photos, onClick = {
                            addMenuOpen = false
                            photoLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        })
                        MenuItem("Choose file", OpenChatIcons.Document, onClick = {
                            addMenuOpen = false
                            fileLauncher.launch(arrayOf("*/*"))
                        })
                        MenuItem("Add text", OpenChatIcons.Text, onClick = {
                            addMenuOpen = false
                            isAddingText = true
                        })
                    }
                }
            }
        }

        SheetSection(title = "Memory") {
            val memoryText = when {
                !configuration.features.memory -> "Memory isn't set up in this app."
                configuration.preferences.isMemoryEnabled -> "On. ${brand.assistantName} can use details from chats in this project."
                else -> "Off. Turn it on in More."
            }
            SheetRow(title = "Memory", icon = OpenChatIcons.Memory, subtitle = memoryText)
        }

        val chats = conversations.filter { it.projectId == projectId }.sortedByDescending { it.updatedAt }
        SheetSection(title = "Recents") {
            SheetRow(title = "New chat in this project", icon = OpenChatIcons.NewChat, onClick = {
                workspace.send(ChatWorkspaceCommand.NewSession(projectId))
                onOpenChat()
            })
            for (conversation in chats) {
                SheetRow(
                    title = conversation.title,
                    icon = OpenChatIcons.Chat,
                    subtitle = DateUtils.getRelativeTimeSpanString(conversation.updatedAt.toEpochMilli()).toString(),
                    onClick = {
                        workspace.send(ChatWorkspaceCommand.SelectSession(conversation.id))
                        onOpenChat()
                    },
                ) { DisclosureChevron() }
            }
        }
      }
    }

    if (isTakingPhoto) {
        OpenChatSheet(onDismiss = { isTakingPhoto = false }, fullHeight = true) {
            InlineCameraDrawer(
                onCapture = { attachment ->
                    isTakingPhoto = false
                    add(listOf(attachment))
                },
                onClose = { isTakingPhoto = false },
                samplePhoto = configuration.previewPhotos.firstOrNull(),
                height = 520.dp,
            )
        }
    }
    if (isAddingText) {
        OpenChatSheet(onDismiss = { isAddingText = false }, fullHeight = true) {
            AddProjectTextSheet(onAdd = { add(listOf(it)) }, onClose = { isAddingText = false })
        }
    }
}

/** Adds a text note to a project as a plain-text file. */
@Composable
internal fun AddProjectTextSheet(onAdd: (ChatAttachment) -> Unit, onClose: () -> Unit) {
    var title by rememberSaveable { mutableStateOf("") }
    var noteText by rememberSaveable { mutableStateOf("") }
    SheetScaffold("Add text", onClose) {
        SheetTextInput("Title", "Meeting notes", title, { title = it })
        SheetTextInput("Text", "Paste or type text", noteText, { noteText = it }, minLines = 6, maxLines = 16)
        SheetPrimaryButton("Add", enabled = noteText.isNotBlank(), onClick = {
            val name = ArtifactExport.sanitizedFilename(title.ifEmpty { "Note" })
            onAdd(ChatAttachment(kind = ChatAttachment.Kind.File, filename = "$name.txt", mimeType = "text/plain", data = noteText.toByteArray(Charsets.UTF_8)))
            onClose()
        })
    }
}
