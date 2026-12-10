package dev.openchatui.models

import java.util.Locale
import kotlin.math.pow
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * An sRGB color token stored as components so it can live below the UI layer.
 * Every component is clamped to `0..1`; non-finite values become `0`.
 */
@Serializable(with = RgbaColorSerializer::class)
public class RgbaColor(red: Double, green: Double, blue: Double, alpha: Double = 1.0) {
    public val red: Double = clamp(red)
    public val green: Double = clamp(green)
    public val blue: Double = clamp(blue)
    public val alpha: Double = clamp(alpha)

    public val hexString: String
        get() {
            val text = StringBuilder("#")
            for (component in listOf(red, green, blue)) {
                text.append(String.format(Locale.ROOT, "%02X", Math.round(component * 255).toInt()))
            }
            if (alpha < 1) {
                text.append(String.format(Locale.ROOT, "%02X", Math.round(alpha * 255).toInt()))
            }
            return text.toString()
        }

    public fun withAlpha(alpha: Double): RgbaColor = RgbaColor(red, green, blue, alpha)

    /** Linear blend toward [other]. [amount] 0 keeps this color, 1 returns [other]. */
    public fun mixed(other: RgbaColor, amount: Double): RgbaColor {
        val t = amount.coerceIn(0.0, 1.0)
        return RgbaColor(
            red = red + (other.red - red) * t,
            green = green + (other.green - green) * t,
            blue = blue + (other.blue - blue) * t,
            alpha = alpha + (other.alpha - alpha) * t,
        )
    }

    /** Relative luminance per WCAG, used to pick a light or dark system appearance. */
    public val relativeLuminance: Double
        get() {
            fun channel(value: Double): Double =
                if (value <= 0.03928) value / 12.92 else ((value + 0.055) / 1.055).pow(2.4)
            return 0.2126 * channel(red) + 0.7152 * channel(green) + 0.0722 * channel(blue)
        }

    override fun equals(other: Any?): Boolean =
        other is RgbaColor && red == other.red && green == other.green && blue == other.blue && alpha == other.alpha

    override fun hashCode(): Int {
        var result = red.hashCode()
        result = 31 * result + green.hashCode()
        result = 31 * result + blue.hashCode()
        result = 31 * result + alpha.hashCode()
        return result
    }

    override fun toString(): String = "RgbaColor($hexString)"

    public companion object {
        /** Parses `#RGB`, `#RRGGBB`, or `#RRGGBBAA`, with or without the leading `#`. Returns `null` otherwise. */
        public fun fromHex(hex: String): RgbaColor? {
            var text = hex.trim().removePrefix("#")
            if (text.isEmpty() || !text.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
            if (text.length == 3) {
                text = text.map { "$it$it" }.joinToString("")
            }
            if (text.length != 6 && text.length != 8) return null
            val value = text.toLong(16)
            return if (text.length == 6) {
                RgbaColor(
                    red = ((value shr 16) and 0xFF) / 255.0,
                    green = ((value shr 8) and 0xFF) / 255.0,
                    blue = (value and 0xFF) / 255.0,
                )
            } else {
                RgbaColor(
                    red = ((value shr 24) and 0xFF) / 255.0,
                    green = ((value shr 16) and 0xFF) / 255.0,
                    blue = ((value shr 8) and 0xFF) / 255.0,
                    alpha = (value and 0xFF) / 255.0,
                )
            }
        }

        /** Non-failing parser for constants. Invalid input yields magenta so mistakes are visible. */
        public fun hex(hex: String): RgbaColor = fromHex(hex) ?: RgbaColor(1.0, 0.0, 1.0)

        private fun clamp(value: Double): Double = if (!value.isFinite()) 0.0 else value.coerceIn(0.0, 1.0)
    }
}

@Serializable
@SerialName("RGBAColor")
private data class RgbaColorSurrogate(val red: Double, val green: Double, val blue: Double, val alpha: Double)

internal object RgbaColorSerializer : KSerializer<RgbaColor> {
    override val descriptor: SerialDescriptor = RgbaColorSurrogate.serializer().descriptor

    override fun serialize(encoder: Encoder, value: RgbaColor) {
        encoder.encodeSerializableValue(
            RgbaColorSurrogate.serializer(),
            RgbaColorSurrogate(value.red, value.green, value.blue, value.alpha),
        )
    }

    override fun deserialize(decoder: Decoder): RgbaColor {
        val surrogate = decoder.decodeSerializableValue(RgbaColorSurrogate.serializer())
        return RgbaColor(surrogate.red, surrogate.green, surrogate.blue, surrogate.alpha)
    }
}

@Serializable
public data class ChatColorTokens(
    val canvas: RgbaColor,
    val surface: RgbaColor,
    val elevatedSurface: RgbaColor,
    val userBubble: RgbaColor,
    val primaryText: RgbaColor,
    val secondaryText: RgbaColor,
    val mutedText: RgbaColor,
    val accent: RgbaColor,
    val onAccent: RgbaColor,
    val separator: RgbaColor,
    val codeBackground: RgbaColor,
    val destructive: RgbaColor,
    val success: RgbaColor,
    /** Cautions, such as a usage warning beside an effort level. `null` uses [DEFAULT_WARNING]. */
    val warning: RgbaColor? = null,
) {
    public companion object {
        public val DEFAULT_WARNING: RgbaColor = RgbaColor.hex("#E0A040")
    }
}

@Serializable
public data class ChatTypographyTokens(
    val bodySize: Double = 17.0,
    val bodyLineSpacing: Double = 4.0,
    val captionSize: Double = 13.0,
    val headlineSize: Double = 20.0,
    val greetingSize: Double = 32.0,
    val greetingDesign: Design = Design.Serif,
    val codeSize: Double = 14.0,
) {
    @Serializable
    public enum class Design {
        @SerialName("default") Default,
        @SerialName("serif") Serif,
        @SerialName("rounded") Rounded,
        @SerialName("monospaced") Monospaced,
    }
}

@Serializable
public data class ChatRadiusTokens(
    val bubble: Double = 22.0,
    val card: Double = 16.0,
    val composer: Double = 28.0,
    val chip: Double = 12.0,
    val codeBlock: Double = 12.0,
)

/** Every color, font size, and radius used by the UI layer comes from here. */
@Serializable
public data class ChatTheme(
    val colors: ChatColorTokens,
    val typography: ChatTypographyTokens = ChatTypographyTokens(),
    val radii: ChatRadiusTokens = ChatRadiusTokens(),
) {
    public companion object {
        public val DefaultDark: ChatTheme = ChatTheme(
            colors = ChatColorTokens(
                canvas = RgbaColor.hex("#1A1918"),
                surface = RgbaColor.hex("#242321"),
                elevatedSurface = RgbaColor.hex("#2E2D2A"),
                userBubble = RgbaColor.hex("#212936"),
                primaryText = RgbaColor.hex("#F3F2EE"),
                secondaryText = RgbaColor.hex("#9E9C96"),
                mutedText = RgbaColor.hex("#787671"),
                accent = RgbaColor.hex("#D97757"),
                onAccent = RgbaColor.hex("#FFFFFF"),
                separator = RgbaColor.hex("#F3F2EE").withAlpha(0.1),
                codeBackground = RgbaColor.hex("#161514"),
                destructive = RgbaColor.hex("#E5534B"),
                success = RgbaColor.hex("#57A773"),
                warning = RgbaColor.hex("#E8A33D"),
            ),
        )

        public val DefaultLight: ChatTheme = ChatTheme(
            colors = ChatColorTokens(
                canvas = RgbaColor.hex("#FAF9F5"),
                surface = RgbaColor.hex("#FFFFFF"),
                elevatedSurface = RgbaColor.hex("#F0EEE6"),
                userBubble = RgbaColor.hex("#E8EDF5"),
                primaryText = RgbaColor.hex("#1A1918"),
                secondaryText = RgbaColor.hex("#5E5D59"),
                mutedText = RgbaColor.hex("#87867F"),
                accent = RgbaColor.hex("#C6613F"),
                onAccent = RgbaColor.hex("#FFFFFF"),
                separator = RgbaColor.hex("#1A1918").withAlpha(0.1),
                codeBackground = RgbaColor.hex("#F3F1EA"),
                destructive = RgbaColor.hex("#C9372C"),
                success = RgbaColor.hex("#2F7D4F"),
                warning = RgbaColor.hex("#A8640A"),
            ),
        )
    }
}

/** Host-app branding. Copy here is shown verbatim, so keep it plain and literal. */
@Serializable
public data class OpenChatBrandConfig(
    val appName: String = "Open Chat",
    val assistantName: String = "Assistant",
    /** Icon or drawable name for the brand mark on the empty state. Empty means greeting only. */
    val brandMarkImageName: String = "leaf",
    val greeting: String = "How can I help you today?",
    val composerPlaceholder: String = "Ask anything",
    val incognitoNotice: String = "Incognito chats aren't saved to your history.",
    /** Shown under the latest finished reply. `null` hides it. */
    val disclaimer: String? = DEFAULT_DISCLAIMER,
    val darkTheme: ChatTheme = ChatTheme.DefaultDark,
    val lightTheme: ChatTheme = ChatTheme.DefaultLight,
) {
    public companion object {
        public val Default: OpenChatBrandConfig = OpenChatBrandConfig()
        public const val DEFAULT_DISCLAIMER: String = "AI can make mistakes. Please check its work."
    }
}
