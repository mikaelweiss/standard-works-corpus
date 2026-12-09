package dev.openchatui.ui.foundation

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Translucent floating chrome: a lightly tinted elevated surface with a hairline edge and a soft
 * shadow. Use only for floating navigation, the composer, and modal controls, never inside
 * scrolling message rows.
 */
@Composable
public fun Modifier.glassSurface(shape: Shape): Modifier {
    val theme = LocalChatTheme.current
    return this
        .shadow(10.dp, shape, ambientColor = Color.Black.copy(alpha = 0.18f), spotColor = Color.Black.copy(alpha = 0.18f))
        .clip(shape)
        .background(theme.elevatedSurfaceColor.copy(alpha = 0.86f))
        .border(1.dp, theme.hairlineColor, shape)
}

/** A clickable area announced as a button with [label]. */
internal fun Modifier.button(label: String?, enabled: Boolean = true, onClick: () -> Unit): Modifier =
    this
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .then(if (label != null) Modifier.semantics { contentDescription = label } else Modifier)

/** A circular floating icon button. */
@Composable
public fun FloatingCircleButton(
    accessibilityLabel: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = modifier
            .size(size)
            .glassSurface(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .clearAndSetSemantics {
                contentDescription = accessibilityLabel
                role = Role.Button
            },
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
public fun FloatingCircleButton(
    icon: ImageVector,
    accessibilityLabel: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
) {
    val theme = LocalChatTheme.current
    FloatingCircleButton(accessibilityLabel, onClick, modifier, size) {
        Icon(icon, contentDescription = null, tint = theme.primaryTextColor, modifier = Modifier.size(size * 0.45f))
    }
}

/** The solid circle used for Send, Stop, voice mode, and New chat. */
@Composable
public fun PrimaryCircleButton(
    icon: ImageVector,
    accessibilityLabel: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    enabled: Boolean = true,
) {
    val theme = LocalChatTheme.current
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(theme.primaryActionFill.copy(alpha = if (enabled) 1f else 0.4f))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .clearAndSetSemantics {
                contentDescription = accessibilityLabel
                role = Role.Button
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = theme.primaryActionForeground, modifier = Modifier.size(size * 0.52f))
    }
}

/** Two uneven horizontal bars: the sidebar menu glyph. */
@Composable
public fun MenuBarsGlyph(modifier: Modifier = Modifier) {
    val color = LocalChatTheme.current.primaryTextColor
    Canvas(modifier.size(width = 20.dp, height = 14.dp)) {
        val bar = 2.2.dp.toPx()
        val radius = CornerRadius(bar / 2, bar / 2)
        drawRoundRect(color, topLeft = Offset(0f, 2.dp.toPx()), size = Size(18.dp.toPx(), bar), cornerRadius = radius)
        drawRoundRect(color, topLeft = Offset(0f, 2.dp.toPx() + bar + 5.dp.toPx()), size = Size(11.dp.toPx(), bar), cornerRadius = radius)
    }
}

/** An original ghost outline for the Incognito button: a domed body with a scalloped hem and two eyes. */
@Composable
public fun GhostGlyph(modifier: Modifier = Modifier) {
    val color = LocalChatTheme.current.primaryTextColor
    Canvas(modifier.size(width = 16.dp, height = 18.dp)) {
        val width = size.width
        val height = size.height
        val radius = width / 2
        val path = Path().apply {
            moveTo(0f, radius)
            quadraticTo(0f, 0f, width / 2, 0f)
            quadraticTo(width, 0f, width, radius)
            lineTo(width, height)
            val scallops = 3
            val step = width / scallops
            for (index in 0 until scallops) {
                val endX = width - step * (index + 1)
                quadraticTo(endX + step / 2, height - height * 0.2f, endX, height)
            }
            close()
        }
        drawPath(path, color, style = Stroke(width = 1.8.dp.toPx(), join = StrokeJoin.Round))
        val eyeWidth = 2.4.dp.toPx()
        val eyeHeight = 3.6.dp.toPx()
        val eyeTop = height / 2 - eyeHeight / 2 - 2.dp.toPx()
        val gap = 4.dp.toPx()
        val firstEye = width / 2 - gap / 2 - eyeWidth
        drawRoundRect(color, Offset(firstEye, eyeTop), Size(eyeWidth, eyeHeight), CornerRadius(eyeWidth / 2))
        drawRoundRect(color, Offset(width / 2 + gap / 2, eyeTop), Size(eyeWidth, eyeHeight), CornerRadius(eyeWidth / 2))
    }
}

/** A rounded card with the theme surface and a 1dp hairline border. Safe inside scrolling rows. */
@Composable
public fun ChatCard(modifier: Modifier = Modifier, padding: Dp = 14.dp, content: @Composable ColumnScope.() -> Unit) {
    val theme = LocalChatTheme.current
    val shape = RoundedCornerShape(theme.cardRadius)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(theme.surfaceColor)
            .border(1.dp, theme.hairlineColor, shape)
            .padding(padding),
        content = content,
    )
}

/** A short transient message shown above the composer. */
@Composable
public fun NoticeBanner(message: String, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val theme = LocalChatTheme.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .glassSurface(RoundedCornerShape(theme.chipRadius))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(OpenChatIcons.Info, contentDescription = null, tint = theme.secondaryTextColor, modifier = Modifier.size(18.dp))
        Text(message, style = theme.captionStyle.copy(color = theme.primaryTextColor), modifier = Modifier.weight(1f))
        Box(Modifier.size(24.dp).clip(CircleShape).button("Dismiss", onClick = onDismiss), contentAlignment = Alignment.Center) {
            Icon(OpenChatIcons.Close, contentDescription = null, tint = theme.secondaryTextColor, modifier = Modifier.size(14.dp))
        }
    }
}

// Capability card chrome shared by opt-in modules. L4 modules can't depend on each other, so the
// card surface, header, pills, and the unavailable card live here.

/** A card for capability content with a 1dp hairline border. Safe inside scrolling rows. */
@Composable
public fun CapabilityCard(modifier: Modifier = Modifier, padding: Dp = 16.dp, content: @Composable ColumnScope.() -> Unit) {
    val theme = LocalChatTheme.current
    val shape = RoundedCornerShape(theme.capabilityCardRadius)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(theme.cardFillColor)
            .border(1.dp, theme.hairlineColor, shape)
            .padding(padding),
        content = content,
    )
}

/** Icon, title, and optional subtitle at the top of a card. */
@Composable
public fun CapabilityCardHeader(
    title: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    subtitle: String? = null,
    trailing: @Composable () -> Unit = {},
) {
    val theme = LocalChatTheme.current
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (icon != null) {
            Box(
                Modifier.size(28.dp).clip(RoundedCornerShape(8.dp)).background(theme.cardInsetColor),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = theme.secondaryTextColor, modifier = Modifier.size(16.dp))
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = theme.bodyStyle.copy(fontWeight = FontWeight.SemiBold), maxLines = 2)
            if (!subtitle.isNullOrEmpty()) Text(subtitle, style = theme.captionStyle, maxLines = 2)
        }
        trailing()
    }
}

public enum class CapabilityPillStyle { Primary, Outline, Subtle }

/** Capsule action button used on cards: a solid primary pill, an outline pill, or a quiet tinted pill. */
@Composable
public fun CapabilityPillButton(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    style: CapabilityPillStyle = CapabilityPillStyle.Primary,
    enabled: Boolean = true,
) {
    val theme = LocalChatTheme.current
    val foreground = if (style == CapabilityPillStyle.Primary) theme.primaryActionForeground else theme.primaryTextColor
    val background = when (style) {
        CapabilityPillStyle.Primary -> theme.primaryActionFill
        CapabilityPillStyle.Outline -> Color.Transparent
        CapabilityPillStyle.Subtle -> theme.cardInsetColor
    }
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(background)
            .then(if (style == CapabilityPillStyle.Outline) Modifier.border(1.dp, theme.primaryTextColor.copy(alpha = 0.25f), CircleShape) else Modifier)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    ) {
        val alpha = if (enabled) 1f else 0.45f
        if (icon != null) Icon(icon, contentDescription = null, tint = foreground.copy(alpha = alpha), modifier = Modifier.size(16.dp))
        Text(title, style = theme.bodyStyle(size = 15.0, weight = FontWeight.SemiBold).copy(color = foreground.copy(alpha = alpha)), maxLines = 1)
    }
}

/** Plain-language card for content that can't be shown, for example a payload that failed to decode. */
@Composable
public fun CapabilityUnavailableCard(title: String, modifier: Modifier = Modifier, message: String = "This card can't be shown.") {
    CapabilityCard(modifier) {
        CapabilityCardHeader(title = title, icon = OpenChatIcons.Warning, subtitle = message)
    }
}

/** A 1dp hairline divider. */
@Composable
internal fun Hairline(modifier: Modifier = Modifier, color: Color = LocalChatTheme.current.hairlineColor) {
    Spacer(modifier.fillMaxWidth().height(1.dp).background(color))
}

/** A narrow vertical rule for blockquotes. */
@Composable
internal fun VerticalRule(modifier: Modifier = Modifier, color: Color) {
    Spacer(modifier.width(3.dp).clip(RoundedCornerShape(1.5.dp)).background(color))
}
