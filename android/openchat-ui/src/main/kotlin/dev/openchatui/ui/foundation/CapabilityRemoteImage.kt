package dev.openchatui.ui.foundation

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import dev.openchatui.models.OpenChatLog
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Loads card images from `https:`/`http:` URLs or inline `data:image/...;base64,` URLs and decodes
 * them with `BitmapFactory`, downsampled for display. No third-party image library.
 */
public object CapabilityImageLoader {
    /** Larger downloads are abandoned rather than held in memory. */
    public const val MAXIMUM_BYTES: Int = 12 * 1_024 * 1_024

    private val log = OpenChatLog("UI.Images")
    private val cache = object : LruCache<String, ImageBitmap>(48 * 1_024 * 1_024) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = value.width * value.height * 4
    }

    /** The decoded image, or `null` when the URL isn't an image link or the image can't be read. */
    public suspend fun load(url: String, maxEdgePx: Int = 1_024): ImageBitmap? {
        val key = "$maxEdgePx|$url"
        synchronized(cache) { cache.get(key) }?.let { return it }
        val bytes = withContext(Dispatchers.IO) { bytes(url) } ?: return null
        val bitmap = withContext(Dispatchers.Default) { decodeThumbnail(bytes, maxEdgePx) } ?: return null
        synchronized(cache) { cache.put(key, bitmap) }
        return bitmap
    }

    private fun bytes(url: String): ByteArray? {
        val trimmed = url.trim()
        if (trimmed.startsWith("data:", ignoreCase = true)) return decodeDataUrl(trimmed)
        val scheme = trimmed.substringBefore(':', "").lowercase()
        if (scheme != "https" && scheme != "http") return null
        var connection: HttpURLConnection? = null
        return try {
            connection = URI(trimmed).toURL().openConnection() as? HttpURLConnection ?: return null
            connection.connectTimeout = 15_000
            connection.readTimeout = 20_000
            connection.instanceFollowRedirects = true
            if (connection.responseCode !in 200..299) {
                log.error("Image request failed with status ${connection.responseCode}")
                return null
            }
            connection.inputStream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(32 * 1_024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    if (output.size() > MAXIMUM_BYTES) return null
                }
                output.toByteArray()
            }
        } catch (error: IOException) {
            log.error("Image download failed: $error")
            null
        } catch (error: IllegalArgumentException) {
            log.error("Image URL was invalid: $error")
            null
        } catch (error: java.net.URISyntaxException) {
            log.error("Image URL was invalid: $error")
            null
        } finally {
            connection?.disconnect()
        }
    }

    /** Bytes from a `data:image/...;base64,` URL, or `null` for anything else. */
    public fun decodeDataUrl(url: String): ByteArray? {
        val comma = url.indexOf(',')
        if (comma < 0) return null
        val header = url.substring(5, comma).lowercase()
        if (!header.startsWith("image/") || !header.endsWith(";base64")) return null
        return try {
            Base64.getMimeDecoder().decode(url.substring(comma + 1))
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}

/** A remote or inline card image with a quiet placeholder while it loads or when it can't be shown. */
@Composable
public fun CapabilityRemoteImage(
    url: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    placeholderIcon: ImageVector = OpenChatIcons.Image,
    contentDescription: String? = null,
    maxEdgePx: Int = 1_024,
) {
    val theme = LocalChatTheme.current
    var bitmap by remember(url) { mutableStateOf<ImageBitmap?>(null) }
    var isLoading by remember(url) { mutableStateOf(url != null) }
    LaunchedEffect(url, maxEdgePx) {
        if (url == null) return@LaunchedEffect
        bitmap = CapabilityImageLoader.load(url, maxEdgePx)
        isLoading = false
    }
    val loaded = bitmap
    if (loaded != null) {
        Image(loaded, contentDescription = contentDescription, contentScale = contentScale, modifier = modifier)
    } else {
        Box(modifier.background(theme.cardInsetColor), contentAlignment = Alignment.Center) {
            if (isLoading) {
                CircularProgressIndicator(color = theme.mutedTextColor, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
            } else {
                Icon(placeholderIcon, contentDescription = null, tint = theme.mutedTextColor, modifier = Modifier.size(22.dp))
            }
        }
    }
}

/** Opens links in the app that handles them (browser, maps, mail) without crashing when none does. */
public object OpenChatLinks {
    private val log = OpenChatLog("UI.Links")

    /** Returns `false` when no installed app can open [url]. */
    public fun open(context: Context, url: String): Boolean = start(context, Intent(Intent.ACTION_VIEW, Uri.parse(url)))

    /** Starts [intent] from any context. Returns `false` when no installed app can handle it. */
    public fun start(context: Context, intent: Intent): Boolean = try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (error: ActivityNotFoundException) {
        log.error("No app could open the link: $error")
        false
    } catch (error: SecurityException) {
        log.error("Opening the link was blocked: $error")
        false
    }
}
