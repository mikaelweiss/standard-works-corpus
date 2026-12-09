package dev.openchatui.ui

import dev.openchatui.models.ArtifactItem
import dev.openchatui.models.ArtifactKind
import dev.openchatui.models.ArtifactStorage
import dev.openchatui.models.CapabilityId
import dev.openchatui.ui.foundation.ArtifactViewRenderer
import dev.openchatui.ui.foundation.CapabilityViewRegistry
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CapabilityViewRegistryTest {
    private val widgetRenderer: ArtifactViewRenderer = { _, _ -> }
    private val fileRenderer: ArtifactViewRenderer = { _, _ -> }
    private val specificRenderer: ArtifactViewRenderer = { _, _ -> }

    private fun artifact(kind: ArtifactKind, capabilityId: String?) =
        ArtifactItem(kind = kind, title = "T", mimeType = "text/plain", storage = ArtifactStorage.Inline("{}"), capabilityId = capabilityId)

    @Test
    fun cardPayloadsAreNeverHandedToTheWebWidgetRenderer() {
        val registry = CapabilityViewRegistry()
        registry.registerArtifactRenderer(inlineWidget = widgetRenderer)
        assertNull(registry.artifactRenderer(artifact(ArtifactKind.InlineWidget, CapabilityId.WEATHER)))
        assertSame(widgetRenderer, registry.artifactRenderer(artifact(ArtifactKind.InlineWidget, CapabilityId.INTERACTIVE_WIDGET)))
        assertSame(widgetRenderer, registry.artifactRenderer(artifact(ArtifactKind.InlineWidget, null)))
    }

    @Test
    fun capabilitySpecificRenderersWinOverKindRenderers() {
        val registry = CapabilityViewRegistry()
        registry.registerArtifactRenderer(fileCard = fileRenderer)
        registry.registerArtifactView(CapabilityId.FILE, specificRenderer)
        assertSame(specificRenderer, registry.artifactRenderer(artifact(ArtifactKind.File, CapabilityId.FILE)))
    }

    @Test
    fun laterPartialRegistrationsKeepEarlierRenderers() {
        val registry = CapabilityViewRegistry()
        registry.registerArtifactRenderer(inlineWidget = widgetRenderer)
        registry.registerArtifactRenderer(fileCard = fileRenderer)
        assertNotNull(registry.artifactRenderers.inlineWidget)
        assertNotNull(registry.artifactRenderers.fileCard)
        assertNull(registry.artifactRenderers.fullScreen)
    }

    @Test
    fun unregisteredCapabilitiesFallBack() {
        val registry = CapabilityViewRegistry()
        assertNull(registry.artifactRenderer(artifact(ArtifactKind.Artifact, null)))
        assertNull(registry.toolResultRenderer(CapabilityId.WEATHER))
        registry.register(CapabilityId.WEATHER) { _, _ -> }
        assertTrue(registry.hasToolResultRenderer(CapabilityId.WEATHER))
        assertNotNull(registry.toolResultRenderer(CapabilityId.WEATHER))
    }
}
