package dev.openchatui.artifacts

import java.net.URI
import java.net.URISyntaxException
import java.util.regex.Pattern

/**
 * Content Security Policy for sandboxed widget and artifact HTML.
 *
 * The strict default allows only inline styles, inline scripts, and `data:` images:
 * `default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; img-src data:;`
 *
 * Hosts can allow specific HTTPS domains per directive. Every domain is normalized and validated,
 * so a value such as `example.com; script-src *` is dropped instead of changing the policy.
 */
public data class SandboxCspPolicy(
    /** Domains images may load from, for example `images.example.com` or `*.example.com`. */
    val imageDomains: List<String> = emptyList(),
    /** Domains stylesheets may load from. */
    val styleDomains: List<String> = emptyList(),
    /** Domains web fonts may load from. Adds a `font-src` directive when not empty. */
    val fontDomains: List<String> = emptyList(),
    /** Domains `fetch` and `XMLHttpRequest` may reach. Adds a `connect-src` directive when not empty. */
    val connectDomains: List<String> = emptyList(),
) {
    /** The policy text, suitable for a `Content-Security-Policy` header or meta tag. */
    public val headerValue: String
        get() {
            val directives = mutableListOf("default-src 'none'")
            directives.add((listOf("style-src", "'unsafe-inline'") + sources(styleDomains)).joinToString(" "))
            directives.add("script-src 'unsafe-inline'")
            directives.add((listOf("img-src", "data:") + sources(imageDomains)).joinToString(" "))
            val fonts = sources(fontDomains)
            if (fonts.isNotEmpty()) directives.add((listOf("font-src") + fonts).joinToString(" "))
            val connects = sources(connectDomains)
            if (connects.isNotEmpty()) directives.add((listOf("connect-src") + connects).joinToString(" "))
            return directives.joinToString("; ") + ";"
        }

    /** `<meta http-equiv="Content-Security-Policy" ...>` with the policy escaped for an HTML attribute. */
    public fun metaTag(): String = "<meta http-equiv=\"Content-Security-Policy\" content=\"${escapeAttribute(headerValue)}\">"

    /**
     * Returns [html] with the policy's meta tag (followed by [headContent], if any) placed before
     * any other content.
     *
     * The tag goes right after `<head>` when nothing but a doctype or `<html>` tag comes before it.
     * Otherwise a new head holding the tag is inserted at the start (after the doctype, if any),
     * so no script or resource can load before the policy applies.
     */
    public fun inject(html: String, headContent: String = ""): String {
        val meta = metaTag() + headContent
        val head = HEAD_START_TAG.matcher(html)
        if (head.find() && isDocumentPreamble(html.substring(0, head.start()))) {
            return html.substring(0, head.end()) + meta + html.substring(head.end())
        }
        val wrapped = "<head>$meta</head>"
        val doctype = LEADING_DOCTYPE.matcher(html)
        if (doctype.find()) return html.substring(0, doctype.end()) + wrapped + html.substring(doctype.end())
        return wrapped + html
    }

    /**
     * Whether the web view may fetch [url] at all. Only HTTPS hosts named in one of the policy's
     * directives qualify; the CSP then decides which kinds of resources each host may serve.
     */
    public fun allowsNetworkRequest(url: String): Boolean {
        val uri = try {
            URI(url)
        } catch (_: URISyntaxException) {
            return false
        }
        if (uri.scheme?.lowercase() != "https") return false
        val host = uri.host?.lowercase() ?: return false
        if (uri.port != -1 && uri.port != 443) return false
        val allowed = (imageDomains + styleDomains + fontDomains + connectDomains).mapNotNull(::normalizedSource)
        return allowed.any { source ->
            val pattern = source.removePrefix("https://")
            if (pattern.startsWith("*.")) host.endsWith(pattern.substring(1)) && host.length > pattern.length - 1 else host == pattern
        }
    }

    public companion object {
        /** No network access at all. */
        public val Strict: SandboxCspPolicy = SandboxCspPolicy()

        private val ALLOWED_HOST_CHARACTERS = "abcdefghijklmnopqrstuvwxyz0123456789.-".toSet()

        /**
         * An HTTPS source for a valid domain (the host, or a wildcard over its subdomains), otherwise `null`.
         *
         * Accepts an optional `http://` or `https://` prefix and ignores any path. Hosts must be
         * lowercase letters, digits, dots, and hyphens with at least two labels; ports, quotes,
         * spaces, semicolons, and keywords are rejected.
         */
        public fun normalizedSource(domain: String): String? {
            var text = domain.trim().lowercase()
            for (scheme in listOf("https://", "http://")) {
                if (text.startsWith(scheme)) text = text.removePrefix(scheme)
            }
            val slash = text.indexOf('/')
            if (slash >= 0) text = text.substring(0, slash)
            var isWildcard = false
            if (text.startsWith("*.")) {
                isWildcard = true
                text = text.substring(2)
            }
            if (text.isEmpty() || !text.all { it in ALLOWED_HOST_CHARACTERS }) return null
            val labels = text.split(".")
            if (labels.size < 2) return null
            for (label in labels) {
                if (label.isEmpty() || label.length > 63 || label.startsWith("-") || label.endsWith("-")) return null
            }
            return "https://" + (if (isWildcard) "*." else "") + text
        }

        internal fun sources(domains: List<String>): List<String> = domains.mapNotNull(::normalizedSource).distinct()

        internal fun escapeAttribute(text: String): String {
            val result = StringBuilder(text.length)
            for (character in text) {
                when (character) {
                    '&' -> result.append("&amp;")
                    '"' -> result.append("&quot;")
                    '\'' -> result.append("&#39;")
                    '<' -> result.append("&lt;")
                    '>' -> result.append("&gt;")
                    else -> result.append(character)
                }
            }
            return result.toString()
        }

        // Start tags with well-formed attributes only, so a match ends exactly where the HTML parser
        // ends the tag. Quoted values may not hold `<` or `>`, so a regex never has to decide where
        // such a tag ends. Whitespace is HTML whitespace only: `\s` would also accept characters
        // such as U+00A0, which the parser treats as text that closes the head.
        // Anything unusual doesn't match, and `inject` falls back to a new head at the start.
        private const val WS = "[ \\t\\n\\f\\r]"
        private val HEAD_START_TAG: Pattern = Pattern.compile(
            "<head(?:$WS+[^ \\t\\n\\f\\r\"'<>=/]+(?:$WS*=$WS*(?:\"[^\"<>]*\"|'[^'<>]*'|[^ \\t\\n\\f\\r\"'<>=`]+))?)*$WS*>",
            Pattern.CASE_INSENSITIVE,
        )
        private val DOCUMENT_PREAMBLE: Pattern = Pattern.compile(
            "\\A(?:$WS|<!doctype[^>]*>|<html(?:$WS+[^ \\t\\n\\f\\r\"'<>=/]+(?:$WS*=$WS*(?:\"[^\"]*\"|'[^']*'|[^ \\t\\n\\f\\r\"'<>=`]+))?)*$WS*>)*\\z",
            Pattern.CASE_INSENSITIVE,
        )
        private val LEADING_DOCTYPE: Pattern = Pattern.compile("^$WS*<!doctype[^>]*>", Pattern.CASE_INSENSITIVE)

        /**
         * Whether [text] holds only doctypes, `<html>` start tags, and HTML whitespace.
         *
         * Matched as one anchored pattern rather than by deleting tags, since deleting can join the
         * leftovers into something that looks harmless (`<ht<!doctype x>ml>`).
         */
        internal fun isDocumentPreamble(text: String): Boolean = DOCUMENT_PREAMBLE.matcher(text).matches()
    }
}
