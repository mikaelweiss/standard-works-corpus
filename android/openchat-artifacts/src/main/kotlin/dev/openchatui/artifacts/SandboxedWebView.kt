package dev.openchatui.artifacts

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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import dev.openchatui.models.OpenChatLog
import java.io.ByteArrayInputStream

/**
 * An Android `WebView` locked down for untrusted HTML.
 *
 * - No file or content access, no geolocation, no DOM storage, no pop-up windows, no cookies.
 * - The page is served from a placeholder HTTPS address with a `Content-Security-Policy` response
 *   header, and the same policy is also injected as the first tag in the document.
 * - Every other request is answered locally with an empty 403 unless the policy names its host.
 * - Only the initial document load is allowed; every other navigation is canceled. Links open
 *   outside the app only when the person taps them, and only for `http` and `https`.
 * - Pages talk to the app only through `window.openChatUI` (`resize`, `sendFollowUp`, `copy`),
 *   and every message is validated by [WidgetBridgeMessage] before it reaches [onMessage].
 */
@Composable
public fun SandboxedWebView(
    html: String,
    modifier: Modifier = Modifier,
    policy: SandboxCspPolicy = SandboxCspPolicy.Strict,
    isScrollEnabled: Boolean = false,
    onMessage: (WidgetBridgeMessage) -> Unit = {},
    onOpenExternalUrl: (String) -> Unit = {},
) {
    val currentOnMessage = rememberUpdatedState(onMessage)
    val currentOnOpen = rememberUpdatedState(onOpenExternalUrl)
    val holder = remember { SandboxHolder() }
    AndroidView(
        modifier = modifier,
        factory = { context ->
            createSandboxedWebView(context, holder, { currentOnMessage.value(it) }, { currentOnOpen.value(it) }).also { holder.webView = it }
        },
        update = { webView ->
            webView.isVerticalScrollBarEnabled = isScrollEnabled
            webView.isHorizontalScrollBarEnabled = isScrollEnabled
            holder.isScrollEnabled = isScrollEnabled
            holder.load(webView, html, policy)
        },
    )
    DisposableEffect(holder) {
        onDispose {
            holder.webView?.let { webView ->
                webView.stopLoading()
                webView.removeJavascriptInterface(WidgetBridgeScript.INTERFACE_NAME)
                webView.destroy()
            }
            holder.webView = null
        }
    }
}

/** The placeholder origin the sandboxed document is served from. It never reaches the network. */
internal const val SANDBOX_DOCUMENT_URL: String = "https://sandbox.openchat.invalid/index.html"

private class SandboxHolder {
    var webView: WebView? = null
    var isScrollEnabled: Boolean = false
    var loadedHtml: String? = null
    var loadedPolicy: SandboxCspPolicy? = null

    @Volatile var document: String = ""

    @Volatile var policy: SandboxCspPolicy = SandboxCspPolicy.Strict

    @Volatile var isAwaitingInitialLoad: Boolean = false

    fun load(webView: WebView, html: String, policy: SandboxCspPolicy) {
        if (loadedHtml == html && loadedPolicy == policy) return
        loadedHtml = html
        loadedPolicy = policy
        this.policy = policy
        document = SandboxedHtml.prepare(html, policy)
        isAwaitingInitialLoad = true
        webView.loadUrl(SANDBOX_DOCUMENT_URL)
    }
}

private val log = OpenChatLog("Artifacts.WebView")

@SuppressLint("SetJavaScriptEnabled")
private fun createSandboxedWebView(
    context: Context,
    holder: SandboxHolder,
    onMessage: (WidgetBridgeMessage) -> Unit,
    onOpenExternalUrl: (String) -> Unit,
): WebView {
    val webView = object : WebView(context) {
        // Inline widgets sit inside the chat's scrolling list, so they never scroll on their own.
        override fun overScrollBy(
            deltaX: Int, deltaY: Int, scrollX: Int, scrollY: Int, scrollRangeX: Int, scrollRangeY: Int,
            maxOverScrollX: Int, maxOverScrollY: Int, isTouchEvent: Boolean,
        ): Boolean = if (holder.isScrollEnabled) {
            super.overScrollBy(deltaX, deltaY, scrollX, scrollY, scrollRangeX, scrollRangeY, maxOverScrollX, maxOverScrollY, isTouchEvent)
        } else {
            false
        }

        override fun scrollTo(x: Int, y: Int) {
            if (holder.isScrollEnabled) super.scrollTo(x, y)
        }
    }
    webView.setBackgroundColor(Color.TRANSPARENT)
    webView.overScrollMode = View.OVER_SCROLL_NEVER
    webView.isLongClickable = false
    with(webView.settings) {
        javaScriptEnabled = true
        allowFileAccess = false
        allowContentAccess = false
        domStorageEnabled = false
        setGeolocationEnabled(false)
        javaScriptCanOpenWindowsAutomatically = false
        setSupportMultipleWindows(false)
        mediaPlaybackRequiresUserGesture = true
        cacheMode = WebSettings.LOAD_NO_CACHE
        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        safeBrowsingEnabled = true
        setSupportZoom(false)
        builtInZoomControls = false
        displayZoomControls = false
    }
    CookieManager.getInstance().setAcceptThirdPartyCookies(webView, false)
    val mainThread = Handler(Looper.getMainLooper())
    val throttle = FollowUpThrottle()
    webView.addJavascriptInterface(
        object {
            /** Called on a WebView background thread with the JSON the page passed to `postMessage`. */
            @JavascriptInterface
            fun postMessage(json: String?) {
                val message = WidgetBridgeMessage.parse(json)
                if (message == null) {
                    log.debug("Ignored a bridge message with an unexpected shape")
                    return
                }
                mainThread.post {
                    if (message is WidgetBridgeMessage.SendFollowUp && !throttle.allow()) return@post
                    onMessage(message)
                }
            }
        },
        WidgetBridgeScript.INTERFACE_NAME,
    )
    webView.webViewClient = object : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
            val url = request.url.toString()
            if (url == SANDBOX_DOCUMENT_URL && request.isForMainFrame) {
                return WebResourceResponse(
                    "text/html",
                    "utf-8",
                    200,
                    "OK",
                    mapOf("Content-Security-Policy" to holder.policy.headerValue, "Cache-Control" to "no-store"),
                    ByteArrayInputStream(holder.document.toByteArray(Charsets.UTF_8)),
                )
            }
            if (holder.policy.allowsNetworkRequest(url)) return fetchAllowed(url)
            log.debug("Blocked a request from sandboxed content")
            return WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0)))
        }

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url
            val scheme = url.scheme?.lowercase()
            if (request.isForMainFrame && holder.isAwaitingInitialLoad && url.toString() == SANDBOX_DOCUMENT_URL) {
                holder.isAwaitingInitialLoad = false
                return false
            }
            if (request.hasGesture() && (scheme == "http" || scheme == "https") && url.toString() != SANDBOX_DOCUMENT_URL) {
                onOpenExternalUrl(url.toString())
            } else {
                log.debug("Blocked a navigation from sandboxed content")
            }
            return true
        }

        override fun onPageFinished(view: WebView, url: String?) {
            holder.isAwaitingInitialLoad = false
        }
    }
    return webView
}

/**
 * Fetches a resource the policy allows. Runs on the WebView's I/O thread, so blocking is fine; no
 * cookies or credentials are sent.
 */
private fun fetchAllowed(url: String): WebResourceResponse {
    val failure = WebResourceResponse("text/plain", "utf-8", 502, "Bad Gateway", emptyMap(), ByteArrayInputStream(ByteArray(0)))
    var connection: java.net.HttpURLConnection? = null
    return try {
        connection = java.net.URI(url).toURL().openConnection() as? java.net.HttpURLConnection ?: return failure
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 15_000
        connection.readTimeout = 20_000
        val status = connection.responseCode
        if (status !in 200..299) return failure
        val type = connection.contentType ?: "application/octet-stream"
        val mime = type.substringBefore(';').trim()
        val charset = type.substringAfter("charset=", "").trim().ifEmpty { null }
        val body = connection.inputStream.use { it.readBytes() }
        WebResourceResponse(mime, charset, status, "OK", emptyMap(), ByteArrayInputStream(body))
    } catch (error: java.io.IOException) {
        log.error("Allowed sandbox request failed: $error")
        failure
    } catch (error: IllegalArgumentException) {
        log.error("Allowed sandbox request failed: $error")
        failure
    } catch (error: java.net.URISyntaxException) {
        log.error("Allowed sandbox request failed: $error")
        failure
    } finally {
        connection?.disconnect()
    }
}
