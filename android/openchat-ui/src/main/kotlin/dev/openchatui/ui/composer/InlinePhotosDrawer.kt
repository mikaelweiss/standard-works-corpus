package dev.openchatui.ui.composer

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.openchatui.models.ChatAttachment
import dev.openchatui.ui.foundation.AttachmentImage
import dev.openchatui.ui.foundation.AttachmentLoader
import dev.openchatui.ui.foundation.LocalChatTheme
import dev.openchatui.ui.foundation.OpenChatIcons
import dev.openchatui.ui.foundation.PreviewPhotoSample
import dev.openchatui.ui.foundation.bodyStyle
import dev.openchatui.ui.foundation.button
import dev.openchatui.ui.foundation.captionStyle
import dev.openchatui.ui.foundation.chipRadius
import dev.openchatui.ui.foundation.elevatedSurfaceColor
import dev.openchatui.ui.foundation.glassSurface
import dev.openchatui.ui.foundation.hairlineColor
import dev.openchatui.ui.foundation.mutedTextColor
import dev.openchatui.ui.foundation.onAccentColor
import dev.openchatui.ui.foundation.primaryTextColor
import dev.openchatui.ui.foundation.secondaryTextColor
import dev.openchatui.ui.foundation.selectionBadgeColor
import dev.openchatui.ui.foundation.surfaceColor
import kotlinx.coroutines.launch

/**
 * Photos the person picked earlier in this app session, offered again in the drawer.
 * Kept in memory only, so nothing outside what the person chose is ever read.
 */
internal object RecentPickedPhotos {
    private const val LIMIT = 12
    private val photos = mutableStateListOf<ChatAttachment>()

    val items: List<ChatAttachment>
        get() = photos

    fun add(attachments: List<ChatAttachment>) {
        val ids = attachments.map { it.id }.toSet()
        photos.removeAll { it.id in ids }
        photos.addAll(0, attachments)
        while (photos.size > LIMIT) photos.removeAt(photos.lastIndex)
    }
}

/** Selection order for the drawer: toggling keeps numbering in pick order and respects the limit. */
internal object PhotoSelection {
    fun toggled(selection: List<String>, id: String, maxSelection: Int): List<String> = when {
        id in selection -> selection - id
        selection.size < maxSelection -> selection + id
        else -> selection
    }

    /** Initial sample selection: known IDs only, de-duplicated, capped at [maxSelection]. */
    fun initial(sampleIds: List<String>, requested: List<String>, maxSelection: Int): List<String> {
        val known = sampleIds.toSet()
        return requested.filter { it in known }.distinct().take(maxOf(maxSelection, 0))
    }
}

/**
 * Photos drawer that opens directly below the composer card.
 *
 * Uses the system photo picker, which shares only the photos the person selects and needs no
 * storage permission. Photos picked earlier in the session stay in a recent strip for quick reuse.
 * When [samples] are supplied (emulator and harness demos), it shows them in a grid instead.
 */
@Composable
public fun InlinePhotosDrawer(
    onAttach: (List<ChatAttachment>) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    samples: List<PreviewPhotoSample> = emptyList(),
    height: Dp = 330.dp,
    maxSelection: Int = 10,
    initialSelectedSampleIds: List<String> = emptyList(),
) {
    val theme = LocalChatTheme.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selection by remember { mutableStateOf(PhotoSelection.initial(samples.map { it.id }, initialSelectedSampleIds, maxSelection)) }
    var isLoading by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(maxOf(maxSelection, 2))) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        isLoading = true
        scope.launch {
            val picked = AttachmentLoader.load(context, uris, imageNamePrefix = "Photo").filter { it.kind == ChatAttachment.Kind.Image }
            RecentPickedPhotos.add(picked)
            for (photo in picked) selection = PhotoSelection.toggled(selection, photo.id.toString(), maxSelection)
            isLoading = false
        }
    }

    fun attach() {
        val attachments = if (samples.isNotEmpty()) {
            selection.mapNotNull { id -> samples.firstOrNull { it.id == id }?.attachment }
        } else {
            selection.mapNotNull { id -> RecentPickedPhotos.items.firstOrNull { it.id.toString() == id } }
        }
        selection = emptyList()
        onAttach(attachments)
    }

    Box(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
            .background(theme.surfaceColor),
    ) {
        Column(Modifier.fillMaxWidth().height(height)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(OpenChatIcons.Lock, null, tint = theme.secondaryTextColor, modifier = Modifier.size(14.dp))
                Text(
                    "Photos aren't shared until you select them.",
                    style = theme.captionStyle,
                    maxLines = 2,
                    modifier = Modifier.weight(1f).padding(start = 8.dp, end = 8.dp),
                )
                Box(
                    Modifier.size(28.dp).clip(CircleShape).background(theme.hairlineColor).button("Close photos", onClick = onClose),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(OpenChatIcons.Close, null, tint = theme.primaryTextColor, modifier = Modifier.size(14.dp))
                }
            }
            if (samples.isNotEmpty()) {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    contentPadding = PaddingValues(bottom = 72.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(samples, key = { it.id }) { sample ->
                        SelectablePhoto(sample.data, sample.title, selection.indexOf(sample.id), Modifier.aspectRatio(1f)) {
                            selection = PhotoSelection.toggled(selection, sample.id, maxSelection)
                        }
                    }
                }
            } else {
                PickerContent(
                    recent = RecentPickedPhotos.items,
                    selection = selection,
                    onBrowse = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    onToggle = { id -> selection = PhotoSelection.toggled(selection, id, maxSelection) },
                )
            }
        }
        if (selection.isNotEmpty() || isLoading) {
            Row(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(16.dp)
                    .glassSurface(CircleShape)
                    .clickable(enabled = !isLoading && selection.isNotEmpty(), role = Role.Button, onClick = ::attach)
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (isLoading) CircularProgressIndicator(Modifier.size(16.dp), color = theme.primaryTextColor, strokeWidth = 2.dp)
                Text("Add (${selection.size})", style = theme.bodyStyle.copy(fontWeight = FontWeight.SemiBold))
            }
        }
    }
}

/** "Choose photos" opens the system picker; photos picked earlier in the session sit below it. */
@Composable
private fun PickerContent(recent: List<ChatAttachment>, selection: List<String>, onBrowse: () -> Unit, onToggle: (String) -> Unit) {
    val theme = LocalChatTheme.current
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(theme.chipRadius))
                .background(theme.elevatedSurfaceColor)
                .border(1.dp, theme.hairlineColor, RoundedCornerShape(theme.chipRadius))
                .clickable(role = Role.Button, onClick = onBrowse)
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(OpenChatIcons.Photos, null, tint = theme.primaryTextColor, modifier = Modifier.size(22.dp))
            Column(Modifier.weight(1f)) {
                Text("Choose photos", style = theme.bodyStyle.copy(fontWeight = FontWeight.SemiBold))
                Text("Opens the system photo picker", style = theme.captionStyle.copy(color = theme.mutedTextColor))
            }
            Icon(OpenChatIcons.ChevronRight, null, tint = theme.mutedTextColor, modifier = Modifier.size(18.dp))
        }
        Text("Recently picked", style = theme.captionStyle.copy(fontWeight = FontWeight.SemiBold))
        if (recent.isEmpty()) {
            Text("Photos you pick show up here so you can add them again.", style = theme.captionStyle.copy(color = theme.mutedTextColor))
        } else {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(end = 96.dp)) {
                items(recent, key = { it.id }) { photo ->
                    val id = photo.id.toString()
                    SelectablePhoto(photo.data, photo.filename, selection.indexOf(id), Modifier.size(96.dp).clip(RoundedCornerShape(theme.chipRadius))) {
                        onToggle(id)
                    }
                }
            }
        }
    }
}

/** A photo tile with an empty ring, or a numbered badge when selected. */
@Composable
private fun SelectablePhoto(data: ByteArray?, title: String, selectionIndex: Int, modifier: Modifier, onToggle: () -> Unit) {
    Box(
        modifier
            .clickable(role = Role.Button, onClick = onToggle)
            .semantics {
                contentDescription = title
                selected = selectionIndex >= 0
            },
    ) {
        AttachmentImage(data, Modifier.fillMaxSize())
        SelectionBadge(selectionIndex)
    }
}

@Composable
private fun BoxScope.SelectionBadge(index: Int) {
    val theme = LocalChatTheme.current
    val modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(24.dp)
    if (index >= 0) {
        Box(
            modifier.clip(CircleShape).background(theme.selectionBadgeColor).border(1.5.dp, theme.onAccentColor, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text("${index + 1}", style = theme.captionStyle.copy(color = theme.onAccentColor, fontSize = 12.sp, fontWeight = FontWeight.Bold))
        }
    } else {
        Box(modifier.border(1.5.dp, theme.onAccentColor.copy(alpha = 0.9f), CircleShape))
    }
}
