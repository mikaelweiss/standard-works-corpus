package dev.openchatui.mcp

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.openchatui.models.ArtifactItem
import dev.openchatui.models.ArtifactStorage
import dev.openchatui.models.JsonValue
import dev.openchatui.models.OpenChatLog
import dev.openchatui.models.decodePayload
import dev.openchatui.models.doubleValue
import dev.openchatui.models.get
import dev.openchatui.models.parseJsonValue
import dev.openchatui.models.stringValue
import dev.openchatui.ui.foundation.CapabilityCard
import dev.openchatui.ui.foundation.CapabilityCardHeader
import dev.openchatui.ui.foundation.CapabilityViewContext
import dev.openchatui.ui.foundation.CapabilityViewRegistry
import dev.openchatui.ui.foundation.OpenChatLinks
import java.io.ByteArrayInputStream
import java.util.regex.Pattern
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject

/**
 * Isolation rules for MCP App HTML. Kept separate from the artifacts module, since opt-in modules
 * can't depend on each other; the policy is the same strict default with no network access.
 */
public object McpAppSandbox {
    public const val CONTENT_SECURITY_POLICY: String = "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; img-src data:;"
    internal const val INTERFACE_NAME = "openChatUIHost"
    public const val MAXIMUM_TEXT_LENGTH: Int = 4_000
    public val HEIGHT_RANGE: ClosedFloatingPointRange<Double> = 60.0..2_000.0
    internal const val DOCUMENT_URL = "https://mcp-app.openchat.invalid/index.html"

    public sealed interface Message {
        public data class Resize(val height: Double) : Message

        public data class SendFollowUp(val text: String) : Message
    }

    // Same rules as the artifacts sandbox: start tags with well-formed attributes, no `<` or `>` in
    // quoted values, and HTML whitespace only, so the match ends where the HTML parser ends the tag,
    // and the preamble is matched as one anchored pattern. Anything unusual falls back to a new head.
    private const val WS = "[ \\t\\n\\f\\r]"
    private val HEAD_START_TAG = Pattern.compile(
        "<head(?:$WS+[^ \\t\\n\\f\\r\"'<>=/]+(?:$WS*=$WS*(?:\"[^\"<>]*\"|'[^'<>]*'|[^ \\t\\n\\f\\r\"'<>=`]+))?)*$WS*>",
        Pattern.CASE_INSENSITIVE,
    )
    private val DOCUMENT_PREAMBLE = Pattern.compile(
        "\\A(?:$WS|<!doctype[^>]*>|<html(?:$WS+[^ \\t\\n\\f\\r\"'<>=/]+(?:$WS*=$WS*(?:\"[^\"]*\"|'[^']*'|[^ \\t\\n\\f\\r\"'<>=`]+))?)*$WS*>)*\\z",
        Pattern.CASE_INSENSITIVE,
    )
    private val LEADING_DOCTYPE = Pattern.compile("^$WS*<!doctype[^>]*>", Pattern.CASE_INSENSITIVE)

    /** Places the CSP meta tag, then the bridge script, before any page content. */
    public fun inject(html: String, includeBridge: Boolean = true): String {
        val meta = "<meta http-equiv=\"Content-Security-Policy\" content=\"${CONTENT_SECURITY_POLICY.replace("'", "&#39;")}\">" +
            if (includeBridge) "<script>$bridgeScript</script>" else ""
        val head = HEAD_START_TAG.matcher(html)
        if (head.find() && DOCUMENT_PREAMBLE.matcher(html.substring(0, head.start())).matches()) {
            return html.substring(0, head.end()) + meta + html.substring(head.end())
        }
        val wrapped = "<head>$meta</head>"
        val doctype = LEADING_DOCTYPE.matcher(html)
        if (doctype.find()) return html.substring(0, doctype.end()) + wrapped + html.substring(doctype.end())
        return wrapped + html
    }

    /** Accepts only `{type: "resize", height}` and `{type: "sendFollowUp", text}`. */
    public fun parse(json: JsonValue): Message? {
        if (json !is JsonObject) return null
        return when (json["type"]?.stringValue) {
            "resize" -> json["height"]?.doubleValue?.takeIf { it.isFinite() }?.let { Message.Resize(it.coerceIn(HEIGHT_RANGE)) }
            "sendFollowUp" -> json["text"]?.stringValue?.trim()
                ?.takeIf { it.isNotEmpty() && it.codePointCount(0, it.length) <= MAXIMUM_TEXT_LENGTH }
                ?.let(Message::SendFollowUp)
            else -> null
        }
    }

    public fun parse(text: String?): Message? = text?.takeIf { it.length <= MAXIMUM_TEXT_LENGTH * 8 }?.let(::parseJsonValue)?.let(::parse)

    internal val bridgeScript: String = """
        (function () {
          if (window.openChatUI) { return; }
          var host = window.$INTERFACE_NAME;
          function post(message) {
            try { host.postMessage(JSON.stringify(message)); } catch (error) {}
          }
          var api = Object.freeze({
            resize: function (height) { post({ type: 'resize', height: Number(height) }); },
            sendFollowUp: function (text) { post({ type: 'sendFollowUp', text: String(text) }); }
          });
          Object.defineProperty(window, 'openChatUI', { value: api, writable: false, configurable: false });
          function report() {
            var body = document.body;
            var height = Math.max(document.documentElement.scrollHeight, body ? body.scrollHeight : 0);
            if (height > 0) { api.resize(Math.ceil(height)); }
          }
          window.addEventListener('load', report);
          document.addEventListener('DOMContentLoaded', function () {
            report();
            if (window.ResizeObserver && document.body) { new ResizeObserver(report).observe(document.body); }
          });
        })();
    """.trimIndent()
}

private val log = OpenChatLog("MCP.App")

/**
 * Sandboxed web view for MCP App UI: no file, content, storage, or network access, a strict CSP
 * header and meta tag, no navigation away from the initial document, links opened outside only on
 * tap, and a bridge limited to resize and follow-ups.
 */
@Composable
public fun McpAppWebView(
    html: String,
    modifier: Modifier = Modifier,
    onResize: (Double) -> Unit = {},
    onFollowUp: (String) -> Unit = {},
    onOpenExternalUrl: (String) -> Unit = {},
) {
    val resize = rememberUpdatedState(onResize)
    val followUp = rememberUpdatedState(onFollowUp)
    val open = rememberUpdatedState(onOpenExternalUrl)
    val state = remember { AppViewState() }
    AndroidView(
        modifier = modifier,
        factory = { context -> createWebView(context, state, { resize.value(it) }, { followUp.value(it) }, { open.value(it) }).also { state.webView = it } },
        update = { webView ->
            if (state.loadedHtml != html) {
                state.loadedHtml = html
                state.document = McpAppSandbox.inject(html)
                state.isAwaitingInitialLoad = true
                webView.loadUrl(McpAppSandbox.DOCUMENT_URL)
            }
        },
    )
    DisposableEffect(state) {
        onDispose {
            state.webView?.apply {
                stopLoading()
                removeJavascriptInterface(McpAppSandbox.INTERFACE_NAME)
                destroy()
            }
            state.webView = null
        }
    }
}

private class AppViewState {
    var webView: WebView? = null
    var loadedHtml: String? = null

    @Volatile var document: String = ""

    @Volatile var isAwaitingInitialLoad: Boolean = false
}

@SuppressLint("SetJavaScriptEnabled")
private fun createWebView(
    context: Context,
    state: AppViewState,
    onResize: (Double) -> Unit,
    onFollowUp: (String) -> Unit,
    onOpenExternalUrl: (String) -> Unit,
): WebView {
    val webView = WebView(context)
    webView.setBackgroundColor(Color.TRANSPARENT)
    webView.overScrollMode = View.OVER_SCROLL_NEVER
    webView.isVerticalScrollBarEnabled = false
    with(webView.settings) {
        javaScriptEnabled = true
        allowFileAccess = false
        allowContentAccess = false
        domStorageEnabled = false
        setGeolocationEnabled(false)
        javaScriptCanOpenWindowsAutomatically = false
        setSupportMultipleWindows(false)
        cacheMode = WebSettings.LOAD_NO_CACHE
        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        safeBrowsingEnabled = true
    }
    CookieManager.getInstance().setAcceptThirdPartyCookies(webView, false)
    val main = Handler(Looper.getMainLooper())
    var lastFollowUp = 0L
    webView.addJavascriptInterface(
        object {
            @JavascriptInterface
            fun postMessage(json: String?) {
                val message = McpAppSandbox.parse(json) ?: return
                main.post {
                    when (message) {
                        is McpAppSandbox.Message.Resize -> onResize(message.height)
                        is McpAppSandbox.Message.SendFollowUp -> {
                            // Follow-ups closer together than 1.5 seconds are dropped, so an app can't flood the chat.
                            val now = System.currentTimeMillis()
                            if (now - lastFollowUp >= 1_500) {
                                lastFollowUp = now
                                onFollowUp(message.text)
                            }
                        }
                    }
                }
            }
        },
        McpAppSandbox.INTERFACE_NAME,
    )
    webView.webViewClient = object : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
            if (request.url.toString() == McpAppSandbox.DOCUMENT_URL && request.isForMainFrame) {
                return WebResourceResponse(
                    "text/html",
                    "utf-8",
                    200,
                    "OK",
                    mapOf("Content-Security-Policy" to McpAppSandbox.CONTENT_SECURITY_POLICY, "Cache-Control" to "no-store"),
                    ByteArrayInputStream(state.document.toByteArray(Charsets.UTF_8)),
                )
            }
            log.debug("Blocked a request from an MCP app")
            return WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0)))
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url.toString()
            if (request.isForMainFrame && state.isAwaitingInitialLoad && url == McpAppSandbox.DOCUMENT_URL) {
                state.isAwaitingInitialLoad = false
                return false
            }
            val scheme = request.url.scheme?.lowercase()
            if (request.hasGesture() && (scheme == "http" || scheme == "https")) onOpenExternalUrl(url)
            return true
        }

        override fun onPageFinished(view: WebView, url: String?) {
            state.isAwaitingInitialLoad = false
        }
    }
    return webView
}

/** An MCP App returned with a tool result, shown inline in a sandboxed web view that sizes itself to its content. */
@Composable
public fun McpAppView(artifact: ArtifactItem, context: CapabilityViewContext) {
    val payload = remember(artifact) {
        try {
            artifact.decodePayload<McpAppPayload>()
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } ?: (artifact.storage as? ArtifactStorage.Inline)?.let { McpAppPayload(artifact.title, it.text, serverId = "") }
    }
    if (payload == null) {
        dev.openchatui.ui.foundation.CapabilityUnavailableCard(title = artifact.title)
        return
    }
    val androidContext = LocalContext.current
    var height by remember(artifact.id) { mutableStateOf(320.0) }
    val animated by animateDpAsState(height.dp, tween(200), label = "mcpAppHeight")
    CapabilityCard(padding = 0.dp) {
        CapabilityCardHeader(
            title = payload.title,
            icon = Icons.Outlined.Dns,
            subtitle = payload.serverName,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 4.dp),
        )
        McpAppWebView(
            html = payload.html,
            modifier = Modifier.fillMaxWidth().height(animated).semantics { contentDescription = payload.title },
            onResize = { if (kotlin.math.abs(it - height) > 1) height = it },
            onFollowUp = { context.sendFollowUp(it) },
            onOpenExternalUrl = { OpenChatLinks.open(androidContext, it) },
        )
    }
}

/** Renders MCP App cards returned by [McpConnectorCapability] tools. */
public fun CapabilityViewRegistry.registerMcpApps() {
    registerArtifactView(McpConnectorCapability.APP_CAPABILITY_ID) { artifact, context -> McpAppView(artifact, context) }
}
