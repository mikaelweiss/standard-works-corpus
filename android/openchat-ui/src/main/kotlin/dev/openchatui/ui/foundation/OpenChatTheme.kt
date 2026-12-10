package dev.openchatui.ui.foundation

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.openchatui.core.SyntaxTokenKind
import dev.openchatui.models.ChatColorTokens
import dev.openchatui.models.ChatTheme
import dev.openchatui.models.ChatTypographyTokens
import dev.openchatui.models.OpenChatBrandConfig
import dev.openchatui.models.RgbaColor

// Colors

/** Bridges a layer-neutral color token into Compose. */
public val RgbaColor.color: Color
    get() = Color(red.toFloat(), green.toFloat(), blue.toFloat(), alpha.toFloat())

public val ChatTheme.canvasColor: Color get() = colors.canvas.color
public val ChatTheme.surfaceColor: Color get() = colors.surface.color
public val ChatTheme.elevatedSurfaceColor: Color get() = colors.elevatedSurface.color
public val ChatTheme.userBubbleColor: Color get() = colors.userBubble.color
public val ChatTheme.primaryTextColor: Color get() = colors.primaryText.color
public val ChatTheme.secondaryTextColor: Color get() = colors.secondaryText.color
public val ChatTheme.mutedTextColor: Color get() = colors.mutedText.color
public val ChatTheme.accentColor: Color get() = colors.accent.color
public val ChatTheme.onAccentColor: Color get() = colors.onAccent.color
public val ChatTheme.separatorColor: Color get() = colors.separator.color
public val ChatTheme.codeBackgroundColor: Color get() = colors.codeBackground.color
public val ChatTheme.destructiveColor: Color get() = colors.destructive.color
public val ChatTheme.warningColor: Color get() = (colors.warning ?: ChatColorTokens.DEFAULT_WARNING).color
public val ChatTheme.successColor: Color get() = colors.success.color

/** 1dp card border: primary text at 8% opacity. */
public val ChatTheme.hairlineColor: Color get() = colors.primaryText.withAlpha(0.08).color

/** Solid fill for the primary action in a group (Send, Allow once, New chat). */
public val ChatTheme.primaryActionFill: Color get() = primaryTextColor

/** Foreground on [primaryActionFill]. */
public val ChatTheme.primaryActionForeground: Color get() = canvasColor

/** Find-in-session match highlight. */
public val ChatTheme.highlightColor: Color get() = colors.accent.withAlpha(0.35).color

/** Recording indicator on the mic button. */
public val ChatTheme.recordingColor: Color get() = destructiveColor

/** Numbered selection badges in the photo grid. */
public val ChatTheme.selectionBadgeColor: Color
    get() = colors.userBubble.mixed(RgbaColor(0.2, 0.5, 1.0), 0.85).color

/** Card fill: the surface token nudged toward the canvas. */
public val ChatTheme.cardFillColor: Color get() = colors.surface.mixed(colors.canvas, 0.25).color

/** Inner rows and chips inside a card. */
public val ChatTheme.cardInsetColor: Color get() = colors.surface.mixed(colors.elevatedSurface, 0.6).color

/** Whether the canvas is dark enough that system chrome should use the dark appearance. */
public val ChatTheme.prefersDarkAppearance: Boolean get() = colors.canvas.relativeLuminance < 0.4

// Radii

public val ChatTheme.bubbleRadius: Dp get() = radii.bubble.dp
public val ChatTheme.cardRadius: Dp get() = radii.card.dp
public val ChatTheme.composerRadius: Dp get() = radii.composer.dp
public val ChatTheme.chipRadius: Dp get() = radii.chip.dp
public val ChatTheme.codeBlockRadius: Dp get() = radii.codeBlock.dp

/** Capability cards sit slightly rounder than generic cards. */
public val ChatTheme.capabilityCardRadius: Dp get() = (radii.card + 4).dp

// Typography

public val ChatTypographyTokens.Design.fontFamily: FontFamily
    get() = when (this) {
        ChatTypographyTokens.Design.Default -> FontFamily.Default
        ChatTypographyTokens.Design.Serif -> FontFamily.Serif
        ChatTypographyTokens.Design.Rounded -> FontFamily.SansSerif
        ChatTypographyTokens.Design.Monospaced -> FontFamily.Monospace
    }

public val ChatTheme.bodyStyle: TextStyle
    get() = TextStyle(fontSize = typography.bodySize.sp, lineHeight = (typography.bodySize + typography.bodyLineSpacing + 4).sp, color = primaryTextColor)

public val ChatTheme.captionStyle: TextStyle
    get() = TextStyle(fontSize = typography.captionSize.sp, lineHeight = (typography.captionSize + 5).sp, color = secondaryTextColor)

public val ChatTheme.headlineStyle: TextStyle
    get() = TextStyle(fontSize = typography.headlineSize.sp, fontWeight = FontWeight.SemiBold, color = primaryTextColor)

/** Serif time-of-day greeting on the empty state. */
public val ChatTheme.greetingStyle: TextStyle
    get() = TextStyle(
        fontSize = (typography.headlineSize + 4).sp,
        lineHeight = (typography.headlineSize + 12).sp,
        fontFamily = typography.greetingDesign.fontFamily,
        color = primaryTextColor,
    )

/** Serif brand title in the sidebar header. */
public val ChatTheme.brandTitleStyle: TextStyle
    get() = TextStyle(fontSize = typography.headlineSize.sp, fontWeight = FontWeight.SemiBold, fontFamily = typography.greetingDesign.fontFamily, color = primaryTextColor)

public val ChatTheme.codeStyle: TextStyle
    get() = TextStyle(fontSize = typography.codeSize.sp, lineHeight = (typography.codeSize + 6).sp, fontFamily = FontFamily.Monospace, color = primaryTextColor)

public fun ChatTheme.bodyStyle(
    size: Double? = null,
    weight: FontWeight = FontWeight.Normal,
    italic: Boolean = false,
    monospaced: Boolean = false,
): TextStyle = TextStyle(
    fontSize = (size ?: typography.bodySize).sp,
    fontWeight = weight,
    fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal,
    fontFamily = if (monospaced) FontFamily.Monospace else FontFamily.Default,
    color = primaryTextColor,
)

// Syntax colors

public data class SyntaxPalette(
    val plain: Color,
    val keyword: Color,
    val string: Color,
    val comment: Color,
    val type: Color,
    val number: Color,
) {
    public fun color(kind: SyntaxTokenKind): Color = when (kind) {
        SyntaxTokenKind.Plain -> plain
        SyntaxTokenKind.Keyword -> keyword
        SyntaxTokenKind.String -> string
        SyntaxTokenKind.Comment -> comment
        SyntaxTokenKind.Type -> type
        SyntaxTokenKind.Number -> number
    }
}

/** Code colors derived from the theme tokens so host themes stay consistent. */
public val ChatTheme.syntaxPalette: SyntaxPalette
    get() = SyntaxPalette(
        plain = primaryTextColor,
        keyword = accentColor,
        string = successColor,
        comment = mutedTextColor,
        type = colors.userBubble.mixed(colors.primaryText, 0.62).color,
        number = colors.accent.mixed(colors.primaryText, 0.45).color,
    )

// Composition locals

/** Theme tokens every OpenChatUI composable reads colors, type, and radii from. */
public val LocalChatTheme: androidx.compose.runtime.ProvidableCompositionLocal<ChatTheme> =
    compositionLocalOf { ChatTheme.DefaultDark }

public val LocalChatBrand: androidx.compose.runtime.ProvidableCompositionLocal<OpenChatBrandConfig> =
    staticCompositionLocalOf { OpenChatBrandConfig.Default }

/** Renderers registered by opt-in capability modules. `null` means only fallbacks render. */
public val LocalCapabilityViewRegistry: androidx.compose.runtime.ProvidableCompositionLocal<CapabilityViewRegistry?> =
    staticCompositionLocalOf { null }

/** The theme an outer [OpenChatTheme] or [OpenChatThemeOverride] resolved, and whether it follows the system. */
internal data class InheritedChatTheme(val theme: ChatTheme, val isAdaptive: Boolean)

internal val LocalInheritedChatTheme = compositionLocalOf<InheritedChatTheme?> { null }

/**
 * Applies the theme, brand, and capability registry from [configuration] to [content].
 *
 * When `configuration.theme` is `null`, the theme follows system Light and Dark mode using
 * `brand.lightTheme` and `brand.darkTheme`. An explicit theme pins the appearance.
 */
@Composable
public fun OpenChatTheme(configuration: OpenChatConfiguration, content: @Composable () -> Unit) {
    val isDark = isSystemInDarkTheme()
    val inherited = LocalInheritedChatTheme.current
    val theme = configuration.resolvedTheme(isDark, inherited?.theme, inherited?.isAdaptive ?: true)
    val isAdaptive = configuration.theme == null && (inherited == null || inherited.isAdaptive)
    ProvideChatTheme(theme, isAdaptive, configuration.brand, configuration.registry, content)
}

/** Pins [theme] for [content], the way a host overrides the environment theme on iOS. */
@Composable
public fun OpenChatThemeOverride(theme: ChatTheme, content: @Composable () -> Unit) {
    ProvideChatTheme(theme, isAdaptive = false, brand = LocalChatBrand.current, registry = LocalCapabilityViewRegistry.current, content = content)
}

@Composable
private fun ProvideChatTheme(
    theme: ChatTheme,
    isAdaptive: Boolean,
    brand: OpenChatBrandConfig,
    registry: CapabilityViewRegistry?,
    content: @Composable () -> Unit,
) {
    val scheme = if (theme.prefersDarkAppearance) {
        darkColorScheme(
            primary = theme.primaryActionFill,
            onPrimary = theme.primaryActionForeground,
            secondary = theme.accentColor,
            onSecondary = theme.onAccentColor,
            tertiary = theme.accentColor,
            background = theme.canvasColor,
            onBackground = theme.primaryTextColor,
            surface = theme.surfaceColor,
            onSurface = theme.primaryTextColor,
            surfaceVariant = theme.elevatedSurfaceColor,
            onSurfaceVariant = theme.secondaryTextColor,
            surfaceContainerLowest = theme.canvasColor,
            surfaceContainerLow = theme.canvasColor,
            surfaceContainer = theme.surfaceColor,
            surfaceContainerHigh = theme.surfaceColor,
            surfaceContainerHighest = theme.elevatedSurfaceColor,
            secondaryContainer = theme.elevatedSurfaceColor,
            onSecondaryContainer = theme.primaryTextColor,
            primaryContainer = theme.elevatedSurfaceColor,
            onPrimaryContainer = theme.primaryTextColor,
            inverseSurface = theme.primaryTextColor,
            inverseOnSurface = theme.canvasColor,
            outline = theme.separatorColor,
            outlineVariant = theme.hairlineColor,
            error = theme.destructiveColor,
        )
    } else {
        lightColorScheme(
            primary = theme.primaryActionFill,
            onPrimary = theme.primaryActionForeground,
            secondary = theme.accentColor,
            onSecondary = theme.onAccentColor,
            tertiary = theme.accentColor,
            background = theme.canvasColor,
            onBackground = theme.primaryTextColor,
            surface = theme.surfaceColor,
            onSurface = theme.primaryTextColor,
            surfaceVariant = theme.elevatedSurfaceColor,
            onSurfaceVariant = theme.secondaryTextColor,
            surfaceContainerLowest = theme.canvasColor,
            surfaceContainerLow = theme.canvasColor,
            surfaceContainer = theme.surfaceColor,
            surfaceContainerHigh = theme.surfaceColor,
            surfaceContainerHighest = theme.elevatedSurfaceColor,
            secondaryContainer = theme.elevatedSurfaceColor,
            onSecondaryContainer = theme.primaryTextColor,
            primaryContainer = theme.elevatedSurfaceColor,
            onPrimaryContainer = theme.primaryTextColor,
            inverseSurface = theme.primaryTextColor,
            inverseOnSurface = theme.canvasColor,
            outline = theme.separatorColor,
            outlineVariant = theme.hairlineColor,
            error = theme.destructiveColor,
        )
    }
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(
            LocalChatTheme provides theme,
            LocalInheritedChatTheme provides InheritedChatTheme(theme, isAdaptive),
            LocalChatBrand provides brand,
            LocalCapabilityViewRegistry provides registry,
            LocalTextSelectionColors provides TextSelectionColors(theme.accentColor, theme.accentColor.copy(alpha = 0.35f)),
            content = content,
        )
    }
}
