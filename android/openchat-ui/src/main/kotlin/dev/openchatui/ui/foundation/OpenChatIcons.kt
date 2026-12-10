package dev.openchatui.ui.foundation

import androidx.compose.material.icons.automirrored.outlined.VolumeOff
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.MicOff
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.automirrored.outlined.FormatListBulleted
import androidx.compose.material.icons.automirrored.outlined.Notes
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.ThumbDown
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Cameraswitch
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.CheckBoxOutlineBlank
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.Eco
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.FilterNone
import androidx.compose.material.icons.outlined.FlashOn
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOff
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.MarkEmailRead
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material.icons.outlined.PanTool
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.ThumbDown
import androidx.compose.material.icons.outlined.ThumbUp
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.ui.graphics.vector.ImageVector

/** The icons OpenChatUI draws, from the Apache-licensed Material Symbols set. */
public object OpenChatIcons {
    public val Add: ImageVector get() = Icons.Filled.Add
    public val Close: ImageVector get() = Icons.Filled.Close
    public val More: ImageVector get() = Icons.Filled.MoreHoriz
    public val NewChat: ImageVector get() = Icons.Outlined.Edit
    public val Activity: ImageVector get() = Icons.Outlined.Layers
    public val Search: ImageVector get() = Icons.Filled.Search
    public val Outline: ImageVector get() = Icons.AutoMirrored.Outlined.FormatListBulleted
    public val Share: ImageVector get() = Icons.Outlined.Share
    public val Rename: ImageVector get() = Icons.Outlined.DriveFileRenameOutline
    public val Pin: ImageVector get() = Icons.Outlined.PushPin
    public val Delete: ImageVector get() = Icons.Outlined.Delete
    public val Folder: ImageVector get() = Icons.Outlined.Folder
    public val FolderRemove: ImageVector get() = Icons.Outlined.FolderOff
    public val Archive: ImageVector get() = Icons.Outlined.Archive
    public val Filter: ImageVector get() = Icons.Filled.FilterList
    public val MarkUnread: ImageVector get() = Icons.Outlined.MarkEmailUnread
    public val MarkRead: ImageVector get() = Icons.Outlined.MarkEmailRead
    public val Settings: ImageVector get() = Icons.Outlined.Settings

    public val Send: ImageVector get() = Icons.Filled.ArrowUpward
    public val Stop: ImageVector get() = Icons.Filled.Stop
    public val Voice: ImageVector get() = Icons.Filled.GraphicEq
    public val Mic: ImageVector get() = Icons.Filled.Mic
    public val Camera: ImageVector get() = Icons.Outlined.PhotoCamera
    public val Photos: ImageVector get() = Icons.Outlined.PhotoLibrary
    public val Files: ImageVector get() = Icons.Filled.AttachFile
    public val Connectors: ImageVector get() = Icons.Outlined.Hub
    public val Skills: ImageVector get() = Icons.Outlined.AutoAwesome
    public val Model: ImageVector get() = Icons.Outlined.Psychology
    public val MoreOptions: ImageVector get() = Icons.Outlined.Tune
    public val Lock: ImageVector get() = Icons.Filled.Lock
    public val FlipCamera: ImageVector get() = Icons.Outlined.Cameraswitch
    public val Flash: ImageVector get() = Icons.Outlined.FlashOn
    public val FullScreen: ImageVector get() = Icons.Filled.Fullscreen
    public val Text: ImageVector get() = Icons.AutoMirrored.Outlined.Notes

    public val Copy: ImageVector get() = Icons.Outlined.ContentCopy
    public val Check: ImageVector get() = Icons.Filled.Check
    public val Play: ImageVector get() = Icons.Outlined.PlayArrow
    public val Regenerate: ImageVector get() = Icons.Filled.Refresh
    public val ThumbUp: ImageVector get() = Icons.Outlined.ThumbUp
    public val ThumbUpFilled: ImageVector get() = Icons.Filled.ThumbUp
    public val ThumbDown: ImageVector get() = Icons.Outlined.ThumbDown
    public val ThumbDownFilled: ImageVector get() = Icons.Filled.ThumbDown
    public val MicOff: ImageVector get() = Icons.Outlined.MicOff
    public val Speaker: ImageVector get() = Icons.AutoMirrored.Outlined.VolumeUp
    public val SpeakerOff: ImageVector get() = Icons.AutoMirrored.Outlined.VolumeOff
    public val ArrowDown: ImageVector get() = Icons.Filled.ArrowDownward
    public val ChevronRight: ImageVector get() = Icons.AutoMirrored.Filled.KeyboardArrowRight
    public val ChevronLeft: ImageVector get() = Icons.AutoMirrored.Filled.KeyboardArrowLeft
    public val Back: ImageVector get() = Icons.AutoMirrored.Filled.ArrowBack
    public val Menu: ImageVector get() = Icons.Filled.Menu
    public val MoreVert: ImageVector get() = Icons.Filled.MoreVert
    public val ChevronDown: ImageVector get() = Icons.Filled.KeyboardArrowDown
    public val ChevronUp: ImageVector get() = Icons.Filled.KeyboardArrowUp
    public val Minus: ImageVector get() = Icons.Filled.Remove
    public val Info: ImageVector get() = Icons.Outlined.Info
    public val Warning: ImageVector get() = Icons.Outlined.WarningAmber
    public val Tool: ImageVector get() = Icons.Outlined.Build
    public val StepRunning: ImageVector get() = Icons.Outlined.RadioButtonUnchecked
    public val StepDone: ImageVector get() = Icons.Outlined.CheckCircle
    public val StepFailed: ImageVector get() = Icons.Outlined.ErrorOutline
    public val Declined: ImageVector get() = Icons.Outlined.Block
    public val CheckboxOn: ImageVector get() = Icons.Outlined.CheckBox
    public val CheckboxOff: ImageVector get() = Icons.Outlined.CheckBoxOutlineBlank
    public val Document: ImageVector get() = Icons.Outlined.Description
    public val Widget: ImageVector get() = Icons.Outlined.GridView
    public val Artifact: ImageVector get() = Icons.Outlined.Dashboard
    public val Image: ImageVector get() = Icons.Outlined.Image
    public val Research: ImageVector get() = Icons.Outlined.TravelExplore
    public val Memory: ImageVector get() = Icons.Outlined.Psychology
    public val Permission: ImageVector get() = Icons.Outlined.PanTool
    public val Device: ImageVector get() = Icons.Outlined.PhoneAndroid
    public val Server: ImageVector get() = Icons.Outlined.Dns
    public val Chat: ImageVector get() = Icons.AutoMirrored.Outlined.Chat
    public val ChatsTab: ImageVector get() = Icons.Outlined.Forum
    public val ProjectsTab: ImageVector get() = Icons.Outlined.Folder
    public val ArtifactsTab: ImageVector get() = Icons.Outlined.FilterNone
    public val Leaf: ImageVector get() = Icons.Outlined.Eco

    private val named: Map<String, ImageVector> by lazy {
        mapOf(
            "leaf" to Leaf,
            "sparkle" to Skills,
            "sparkles" to Skills,
            "camera" to Camera,
            "photo" to Image,
            "folder" to Folder,
            "doc" to Document,
            "checklist" to Icons.Outlined.Checklist,
            "calendar" to Icons.Outlined.CalendarMonth,
            "location" to Icons.Outlined.LocationOn,
            "location.fill" to Icons.Outlined.LocationOn,
            "heart" to Icons.Outlined.FavoriteBorder,
            "map" to Icons.Outlined.Map,
            "globe" to Icons.Outlined.Language,
            "server.rack" to Server,
            "cloud.sun" to Icons.Outlined.WbSunny,
            "sun.max" to Icons.Outlined.WbSunny,
            "hammer" to Tool,
            "wrench.and.screwdriver" to Tool,
            "iphone" to Device,
            "gearshape" to Settings,
            "magnifyingglass" to Search,
            "brain" to Memory,
            "square.grid.2x2" to Widget,
            "doc.richtext" to Artifact,
        )
    }

    /**
     * The icon for a symbol name stored in capabilities, connectors, or the brand config.
     * Accepts the shared names above (which match the iOS symbol names) and falls back to [fallback].
     */
    public fun named(name: String, fallback: ImageVector = Tool): ImageVector = named[name.trim().lowercase()] ?: fallback

    /** Whether [name] maps to one of the shared icons. */
    public fun isKnown(name: String): Boolean = named.containsKey(name.trim().lowercase())
}
