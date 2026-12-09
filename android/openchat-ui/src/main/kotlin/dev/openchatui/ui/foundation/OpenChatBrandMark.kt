package dev.openchatui.ui.foundation

import android.annotation.SuppressLint
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.openchatui.models.ChatTheme
import dev.openchatui.models.OpenChatBrandConfig
import java.time.ZoneId
import java.time.ZonedDateTime

/** What the optional brand mark shows. Stored in `OpenChatBrandConfig.brandMarkImageName` so the config stays serializable. */
public sealed interface OpenChatBrandMarkSource {
    /** No brand mark; the empty state shows only the greeting. */
    public data object None : OpenChatBrandMarkSource

    /** A built-in vector icon such as `leaf`, tinted with the theme accent color. See [OpenChatIcons.named]. */
    public data class Icon(val name: String) : OpenChatBrandMarkSource

    /** A drawable resource from the host app, by resource name, drawn as is. */
    public data class Drawable(val resourceName: String) : OpenChatBrandMarkSource

    public val storedName: String
        get() = when (this) {
            None -> ""
            is Icon -> ICON_PREFIX + name
            is Drawable -> DRAWABLE_PREFIX + resourceName
        }

    public companion object {
        private const val ICON_PREFIX = "icon:"
        private const val DRAWABLE_PREFIX = "drawable:"

        /** Parses a stored name. Blank and `none` mean no mark; a bare name is a built-in icon. */
        public fun parse(storedName: String): OpenChatBrandMarkSource {
            val name = storedName.trim()
            return when {
                name.isEmpty() || name == "none" -> None
                name.startsWith(DRAWABLE_PREFIX) -> Drawable(name.removePrefix(DRAWABLE_PREFIX))
                name.startsWith(ICON_PREFIX) -> Icon(name.removePrefix(ICON_PREFIX))
                else -> Icon(name)
            }
        }
    }
}

public object OpenChatGreeting {
    public fun timeOfDay(hour: Int): String = when (hour) {
        in 5 until 12 -> "Good morning."
        in 12 until 17 -> "Good afternoon."
        else -> "Good evening."
    }
}

/** `brand.lightTheme` or `brand.darkTheme` to match the system mode. */
public fun OpenChatBrandConfig.theme(isSystemInDarkTheme: Boolean): ChatTheme = if (isSystemInDarkTheme) darkTheme else lightTheme

/** The brand mark. Defaults to the `leaf` icon. */
public val OpenChatBrandConfig.mark: OpenChatBrandMarkSource
    get() = OpenChatBrandMarkSource.parse(brandMarkImageName)

/** A copy with [mark] as the brand mark. */
public fun OpenChatBrandConfig.withMark(mark: OpenChatBrandMarkSource): OpenChatBrandConfig = copy(brandMarkImageName = mark.storedName)

/** The configured greeting, or a time-of-day greeting when the host kept the default. */
public fun OpenChatBrandConfig.resolvedGreeting(now: ZonedDateTime = ZonedDateTime.now(ZoneId.systemDefault())): String {
    if (greeting != OpenChatBrandConfig.Default.greeting) return greeting
    return OpenChatGreeting.timeOfDay(now.hour)
}

/** `Ask <Assistant>` unless the host set its own placeholder. */
public val OpenChatBrandConfig.resolvedComposerPlaceholder: String
    get() = if (composerPlaceholder != OpenChatBrandConfig.Default.composerPlaceholder) composerPlaceholder else "Ask $assistantName"

public val OpenChatBrandConfig.resolvedIncognitoNotice: String
    get() = if (incognitoNotice != OpenChatBrandConfig.Default.incognitoNotice) {
        incognitoNotice
    } else {
        "Incognito sessions stay out of your history, memory, and search."
    }

/**
 * The brand mark from `LocalChatBrand`. Draws nothing when the mark is [OpenChatBrandMarkSource.None].
 *
 * @param isAnimating Gently pulses the mark, for use as a streaming indicator.
 */
@Composable
public fun OpenChatBrandMark(modifier: Modifier = Modifier, size: Dp = 44.dp, isAnimating: Boolean = false) {
    val theme = LocalChatTheme.current
    val mark = LocalChatBrand.current.mark
    if (mark == OpenChatBrandMarkSource.None) return
    val alpha = if (isAnimating) {
        val transition = rememberInfiniteTransition(label = "brandMarkPulse")
        val value by transition.animateFloat(0.45f, 1f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "alpha")
        value
    } else {
        1f
    }
    val markModifier = modifier.size(size).alpha(alpha).clearAndSetSemantics {}
    when (mark) {
        is OpenChatBrandMarkSource.Icon ->
            Icon(OpenChatIcons.named(mark.name, OpenChatIcons.Leaf), contentDescription = null, tint = theme.accentColor, modifier = markModifier)
        is OpenChatBrandMarkSource.Drawable -> {
            val resourceId = drawableId(mark.resourceName)
            if (resourceId != 0) {
                Image(painterResource(resourceId), contentDescription = null, modifier = markModifier)
            }
        }
        OpenChatBrandMarkSource.None -> Unit
    }
}

/** Looks up a host drawable by name. Brand config stores names, not resource IDs, so it can be serialized. */
@SuppressLint("DiscouragedApi")
@Composable
private fun drawableId(name: String): Int {
    val context = LocalContext.current
    return remember(name) { context.resources.getIdentifier(name, "drawable", context.packageName) }
}
