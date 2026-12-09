package dev.openchatui.maps

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.openchatui.models.PlaceListPayload
import dev.openchatui.ui.foundation.CapabilityCard
import dev.openchatui.ui.foundation.CapabilityCardHeader
import dev.openchatui.ui.foundation.CapabilityRemoteImage
import dev.openchatui.ui.foundation.CapabilityViewContext
import dev.openchatui.ui.foundation.LocalChatTheme
import dev.openchatui.ui.foundation.OpenChatLinks
import dev.openchatui.ui.foundation.bodyStyle
import dev.openchatui.ui.foundation.captionStyle
import dev.openchatui.ui.foundation.cardInsetColor
import dev.openchatui.ui.foundation.hairlineColor
import dev.openchatui.ui.foundation.mutedTextColor
import dev.openchatui.ui.foundation.secondaryTextColor

/**
 * A card listing curated places: photo, name, description, and highlights such as
 * `"Fall colors · Seasonal road"`. Tapping a place opens its website or the maps app.
 */
@Composable
public fun PlaceListCardView(payload: PlaceListPayload, @Suppress("UNUSED_PARAMETER") context: CapabilityViewContext) {
    val theme = LocalChatTheme.current
    val androidContext = LocalContext.current
    CapabilityCard(padding = 0.dp) {
        CapabilityCardHeader(
            title = payload.title,
            icon = Icons.Outlined.Place,
            subtitle = PlaceText.countLabel(payload.places.size),
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
        )
        payload.places.forEachIndexed { index, place ->
            if (index > 0) Spacer(Modifier.padding(start = 16.dp).fillMaxWidth().height(1.dp).background(theme.hairlineColor))
            PlaceRow(place, index + 1) {
                val website = place.websiteUrl
                if (website != null) {
                    OpenChatLinks.open(androidContext, website)
                } else if (place.coordinate != null || place.address != null) {
                    OpenChatLinks.open(androidContext, PlaceText.mapsUri(place.name, place.coordinate, place.address))
                }
            }
        }
        Spacer(Modifier.height(6.dp))
    }
}

@Composable
private fun PlaceRow(place: PlaceListPayload.Place, index: Int, onOpen: () -> Unit) {
    val theme = LocalChatTheme.current
    val canOpen = place.websiteUrl != null || place.coordinate != null || place.address != null
    val hint = when {
        place.websiteUrl != null -> "Open the website"
        canOpen -> "Open in Maps"
        else -> null
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = canOpen, role = Role.Button, onClickLabel = hint, onClick = onOpen)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (place.imageUrl != null) {
            CapabilityRemoteImage(
                place.imageUrl,
                Modifier.size(64.dp).clip(RoundedCornerShape(12.dp)),
                placeholderIcon = Icons.Outlined.Place,
                maxEdgePx = 256,
            )
        } else {
            Box(Modifier.size(32.dp).clip(CircleShape).background(theme.cardInsetColor), contentAlignment = Alignment.Center) {
                Text("$index", style = theme.bodyStyle.copy(fontWeight = FontWeight.SemiBold, color = theme.secondaryTextColor))
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(place.name, style = theme.bodyStyle.copy(fontWeight = FontWeight.SemiBold), maxLines = 2, overflow = TextOverflow.Ellipsis)
            place.summary?.takeIf { it.isNotEmpty() }?.let {
                Text(it, style = theme.bodyStyle(size = theme.typography.bodySize - 2).copy(color = theme.secondaryTextColor), maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            PlaceText.tagLine(place)?.let {
                Text(it, style = theme.captionStyle.copy(color = theme.mutedTextColor), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (canOpen) {
            Icon(
                if (place.websiteUrl != null) Icons.AutoMirrored.Filled.OpenInNew else Icons.Outlined.Map,
                contentDescription = null,
                tint = theme.mutedTextColor,
                modifier = Modifier.padding(top = 4.dp).size(14.dp),
            )
        }
    }
}
