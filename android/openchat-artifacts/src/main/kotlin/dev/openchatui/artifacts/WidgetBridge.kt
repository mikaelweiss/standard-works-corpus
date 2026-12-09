package dev.openchatui.artifacts

import dev.openchatui.models.JsonValue
import dev.openchatui.models.doubleValue
import dev.openchatui.models.get
import dev.openchatui.models.parseJsonValue
import dev.openchatui.models.stringValue
import kotlinx.serialization.json.JsonObject

/**
 * A validated message from sandboxed HTML through `window.openChatUI`.
 *
 * Anything that isn't one of these three shapes, or breaks their limits, is ignored.
 */
public sealed interface WidgetBridgeMessage {
    /** The content's height in CSS pixels (dp), clamped to [HEIGHT_RANGE]. */
    public data class Resize(val height: Double) : WidgetBridgeMessage

    /** Text to send as the person's next message. */
    public data class SendFollowUp(val text: String) : WidgetBridgeMessage

    public data class Copy(val text: String) : WidgetBridgeMessage

    public companion object {
        public const val MAXIMUM_TEXT_LENGTH: Int = 4_000
        public val HEIGHT_RANGE: ClosedFloatingPointRange<Double> = 60.0..2_000.0

        /** Parses the JSON string the page passes to the Android bridge. */
        public fun parse(text: String?): WidgetBridgeMessage? {
            if (text == null || text.length > MAXIMUM_TEXT_LENGTH * 8) return null
            return parse(parseJsonValue(text) ?: return null)
        }

        public fun parse(json: JsonValue): WidgetBridgeMessage? {
            if (json !is JsonObject) return null
            return when (json["type"]?.stringValue) {
                "resize" -> {
                    val height = json["height"]?.doubleValue ?: return null
                    if (!height.isFinite()) return null
                    Resize(height.coerceIn(HEIGHT_RANGE))
                }
                "sendFollowUp" -> validText(json["text"])?.let(::SendFollowUp)
                "copy" -> validText(json["text"])?.let(::Copy)
                else -> null
            }
        }

        private fun validText(value: JsonValue?): String? {
            val text = value?.stringValue?.trim() ?: return null
            if (text.isEmpty() || text.codePointCount(0, text.length) > MAXIMUM_TEXT_LENGTH) return null
            return text
        }
    }
}

/** The script that defines `window.openChatUI` before any page script runs. */
public object WidgetBridgeScript {
    /** Name of the `@JavascriptInterface` object the web view exposes. Pages use `window.openChatUI` instead. */
    public const val INTERFACE_NAME: String = "openChatUIHost"

    public val source: String = """
        (function () {
          if (window.openChatUI) { return; }
          var host = window.$INTERFACE_NAME;
          function post(message) {
            try { host.postMessage(JSON.stringify(message)); } catch (error) {}
          }
          var api = Object.freeze({
            resize: function (height) { post({ type: 'resize', height: Number(height) }); },
            sendFollowUp: function (text) { post({ type: 'sendFollowUp', text: String(text) }); },
            copy: function (text) { post({ type: 'copy', text: String(text) }); }
          });
          Object.defineProperty(window, 'openChatUI', { value: api, writable: false, configurable: false });
          function report() {
            var root = document.documentElement;
            var body = document.body;
            var height = Math.max(root ? root.scrollHeight : 0, body ? body.scrollHeight : 0);
            if (height > 0) { api.resize(Math.ceil(height)); }
          }
          window.addEventListener('load', report);
          document.addEventListener('DOMContentLoaded', function () {
            report();
            if (window.ResizeObserver && document.body) { new ResizeObserver(report).observe(document.body); }
          });
        })();
    """.trimIndent()

    /** An inline script tag holding [source]. The CSP allows inline scripts, so it runs first. */
    public val tag: String = "<script>$source</script>"
}

/** Builds the document a sandboxed web view loads: CSP meta tag first, then the bridge, then the page. */
public object SandboxedHtml {
    public fun prepare(html: String, policy: SandboxCspPolicy, includeBridge: Boolean = true): String =
        policy.inject(html, if (includeBridge) WidgetBridgeScript.tag else "")
}

/** Drops follow-ups that arrive closer together than [intervalMillis], so a page can't flood the chat. */
public class FollowUpThrottle(private val intervalMillis: Long = 1_500, private val clock: () -> Long = System::currentTimeMillis) {
    private var last: Long? = null

    public fun allow(): Boolean {
        val now = clock()
        val previous = last
        if (previous != null && now - previous < intervalMillis) return false
        last = now
        return true
    }
}
