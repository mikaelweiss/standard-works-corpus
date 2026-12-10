package dev.openchatui.ui.foundation

import androidx.compose.ui.graphics.luminance

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import dev.openchatui.models.ChatAttachment
import dev.openchatui.models.OpenChatLog
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Clipboard access behind one call so views never touch the platform service directly. */
public object OpenChatClipboard {
    public fun copy(context: Context, text: String) {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText("Copied text", text))
    }
}

/** Opens the system share sheet for text or a link. */
internal fun shareItem(context: Context, item: CapabilityShareItem) {
    val text = when (item) {
        is CapabilityShareItem.Text -> item.text
        is CapabilityShareItem.Url -> item.url
    }
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
    }
    val chooser = Intent.createChooser(intent, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(chooser)
}

/** Decodes image bytes downsampled so the longer edge is near [maxEdgePx]. `null` when they aren't an image. */
internal fun decodeThumbnail(data: ByteArray, maxEdgePx: Int): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxEdgePx) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeByteArray(data, 0, data.size, options)?.asImageBitmap()
}

/** Shows image bytes, or a neutral photo glyph when they can't be decoded. */
@Composable
public fun AttachmentImage(data: ByteArray?, modifier: Modifier = Modifier, contentScale: ContentScale = ContentScale.Crop, maxEdgePx: Int = 512) {
    val theme = LocalChatTheme.current
    val bitmap = remember(data, maxEdgePx) { data?.let { decodeThumbnail(it, maxEdgePx) } }
    if (bitmap != null) {
        Image(bitmap, contentDescription = null, contentScale = contentScale, modifier = modifier)
    } else {
        Box(modifier.background(theme.elevatedSurfaceColor), contentAlignment = Alignment.Center) {
            Icon(OpenChatIcons.Image, contentDescription = null, tint = theme.mutedTextColor, modifier = Modifier.size(22.dp))
        }
    }
}

/** Reads picked documents and photos into attachments off the main thread. */
public object AttachmentLoader {
    /** Files larger than this are skipped rather than loaded into memory. */
    public const val MAXIMUM_BYTES: Long = 25L * 1_024 * 1_024

    private val log = OpenChatLog("UI.Files")

    public suspend fun load(context: Context, uris: List<Uri>, imageNamePrefix: String? = null): List<ChatAttachment> =
        withContext(Dispatchers.IO) {
            uris.mapIndexedNotNull { index, uri -> loadSync(context, uri, imageNamePrefix?.let { "$it ${index + 1}" }) }
        }

    private fun loadSync(context: Context, uri: Uri, fallbackImageName: String?): ChatAttachment? {
        val resolver = context.contentResolver
        var name: String? = null
        var size: Long? = null
        try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIndex >= 0 && !cursor.isNull(nameIndex)) name = cursor.getString(nameIndex)
                    if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) size = cursor.getLong(sizeIndex)
                }
            }
        } catch (error: SecurityException) {
            log.error("Reading file details failed: $error")
            return null
        }
        if ((size ?: 0) > MAXIMUM_BYTES) return null
        val mimeType = resolver.getType(uri)
            ?: name?.substringAfterLast('.', "")?.let { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it.lowercase()) }
            ?: "application/octet-stream"
        val data = try {
            resolver.openInputStream(uri)?.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(64 * 1_024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    if (output.size() > MAXIMUM_BYTES) return null
                }
                output.toByteArray()
            }
        } catch (error: IOException) {
            log.error("Reading file failed: $error")
            null
        } catch (error: SecurityException) {
            log.error("Reading file failed: $error")
            null
        } ?: return null
        val kind = when {
            mimeType.startsWith("image/") -> ChatAttachment.Kind.Image
            mimeType.startsWith("audio/") -> ChatAttachment.Kind.Audio
            else -> ChatAttachment.Kind.File
        }
        val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType) ?: "jpg"
        val filename = name ?: fallbackImageName?.let { "$it.$extension" } ?: "File.$extension"
        return ChatAttachment(kind = kind, filename = filename, mimeType = mimeType, data = data)
    }
}

/** JPEG bytes for [bitmap]. */
internal fun jpegBytes(bitmap: Bitmap, quality: Int = 85): ByteArray {
    val output = ByteArrayOutputStream()
    bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)
    return output.toByteArray()
}

/** Matches a full-screen dialog's status and navigation bar icons to [background], since dialogs don't inherit the activity's. */
@androidx.compose.runtime.Composable
public fun DialogSystemBars(background: androidx.compose.ui.graphics.Color) {
    val view = androidx.compose.ui.platform.LocalView.current
    val isLight = background.luminance() > 0.5f
    androidx.compose.runtime.SideEffect {
        val window = (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window ?: return@SideEffect
        androidx.core.view.WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = isLight
            isAppearanceLightNavigationBars = isLight
        }
    }
}
