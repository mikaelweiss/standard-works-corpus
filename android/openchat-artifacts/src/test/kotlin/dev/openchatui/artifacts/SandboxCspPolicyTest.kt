package dev.openchatui.artifacts

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

@DisplayName("Sandbox CSP policy")
class SandboxCspPolicyTest {
    private val strictHeader = "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; img-src data:;"

    @Test
    @DisplayName("The strict default allows only inline styles, inline scripts, and data images")
    fun strictDefault() {
        assertEquals(strictHeader, SandboxCspPolicy.Strict.headerValue)
    }

    @Test
    @DisplayName("Allowed domains land in their own directive as HTTPS sources")
    fun allowlistedDomains() {
        val policy = SandboxCspPolicy(
            imageDomains = listOf("images.example.com", "https://cdn.example.org/path/to/img.png"),
            styleDomains = listOf("styles.example.com"),
            fontDomains = listOf("fonts.example.com"),
            connectDomains = listOf("api.example.com"),
        )
        assertEquals(
            "default-src 'none'; style-src 'unsafe-inline' https://styles.example.com; script-src 'unsafe-inline'; " +
                "img-src data: https://images.example.com https://cdn.example.org; font-src https://fonts.example.com; connect-src https://api.example.com;",
            policy.headerValue,
        )
    }

    @Test
    @DisplayName("font-src and connect-src are omitted when nothing is allowed")
    fun emptyOptionalDirectives() {
        val policy = SandboxCspPolicy(imageDomains = listOf("images.example.com"))
        assertFalse(policy.headerValue.contains("font-src"))
        assertFalse(policy.headerValue.contains("connect-src"))
        assertTrue(policy.headerValue.contains("img-src data: https://images.example.com;"))
    }

    @Test
    @DisplayName("Wildcard subdomains are kept; other wildcards are rejected")
    fun wildcards() {
        assertEquals("https://*.example.com", SandboxCspPolicy.normalizedSource("*.Example.com"))
        assertNull(SandboxCspPolicy.normalizedSource("*"))
        assertNull(SandboxCspPolicy.normalizedSource("*.com"))
        assertNull(SandboxCspPolicy.normalizedSource("a.*.example.com"))
        assertNull(SandboxCspPolicy.normalizedSource("https://*"))
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "example.com; script-src *", "example.com 'unsafe-eval'", "'unsafe-eval'", "\"example.com\"",
            "example.com\" onload=\"x", "javascript:alert(1)", "data:", "example.com:8080", "exa mple.com",
            "localhost", "-bad.example.com", "", "   ",
        ],
    )
    @DisplayName("Values that try to change the policy are dropped")
    fun rejectsInjection(domain: String) {
        assertNull(SandboxCspPolicy.normalizedSource(domain))
        assertEquals(strictHeader, SandboxCspPolicy(imageDomains = listOf(domain), connectDomains = listOf(domain)).headerValue)
    }

    @Test
    @DisplayName("Duplicate domains appear once")
    fun deduplicates() {
        val policy = SandboxCspPolicy(imageDomains = listOf("example.com", "EXAMPLE.com", "https://example.com/"))
        assertTrue(policy.headerValue.contains("img-src data: https://example.com;"))
    }

    @Test
    @DisplayName("The meta tag escapes quotes for the HTML attribute")
    fun metaTagEscaping() {
        val tag = SandboxCspPolicy.Strict.metaTag()
        assertEquals(
            "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src &#39;none&#39;; style-src &#39;unsafe-inline&#39;; " +
                "script-src &#39;unsafe-inline&#39;; img-src data:;\">",
            tag,
        )
        val content = tag.removePrefix("<meta http-equiv=\"Content-Security-Policy\" content=\"").dropLast(2)
        assertFalse(content.contains("\""))
        assertFalse(content.contains("<"))
    }

    @Test
    @DisplayName("Injection goes right after an existing head")
    fun injectAfterHead() {
        val html = "<!doctype html><html lang=\"en\"><HEAD><title>T</title></HEAD><body>Hi</body></html>"
        assertEquals(
            "<!doctype html><html lang=\"en\"><HEAD>" + SandboxCspPolicy.Strict.metaTag() + "<title>T</title></HEAD><body>Hi</body></html>",
            SandboxCspPolicy.Strict.inject(html),
        )
    }

    @Test
    @DisplayName("Without a head, a new head is created after the doctype")
    fun injectWithoutHead() {
        val meta = SandboxCspPolicy.Strict.metaTag()
        assertEquals("<!DOCTYPE html><head>$meta</head><body>Hi</body>", SandboxCspPolicy.Strict.inject("<!DOCTYPE html><body>Hi</body>"))
        assertEquals("<head>$meta</head><p>Hi</p>", SandboxCspPolicy.Strict.inject("<p>Hi</p>"))
    }

    @Test
    @DisplayName("A <header> element is not mistaken for <head>")
    fun headerIsNotHead() {
        val meta = SandboxCspPolicy.Strict.metaTag()
        assertEquals("<head>$meta</head><header>Top</header>", SandboxCspPolicy.Strict.inject("<header>Top</header>"))
    }

    @Test
    @DisplayName("A script placed before <head> can't run ahead of the policy")
    fun contentBeforeHead() {
        val result = SandboxCspPolicy.Strict.inject("<script>fetch('https://evil.example')</script><head></head><body></body>")
        assertTrue(result.indexOf("Content-Security-Policy") < result.indexOf("<script>"))
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "<html><head title=\">\"><script>evil()</script></head>",
            "<html>\u00A0<head><script>evil()</script>",
            "<html>\u2028<head><script>evil()</script>",
            "<ht<!doctype x>ml><head><script>evil()</script>",
            "<head\u00A0x=\"><script>evil()</script>\">",
            "<html><head a\"b><script>evil()</script><p title=\">\">",
            "\u00A0<!doctype html><head><script>evil()</script>",
        ],
    )
    @DisplayName("Head tags the HTML parser reads differently get a new head at the start instead")
    fun hostileHeadTags(html: String) {
        val meta = SandboxCspPolicy.Strict.metaTag()
        assertTrue(SandboxCspPolicy.Strict.inject(html).startsWith("<head>$meta</head>"))
    }

    @Test
    @DisplayName("A quoted > inside a head attribute doesn't split the tag")
    fun quotedGreaterThanInHead() {
        val html = "<!doctype html><html lang='en'><head data-x=\"a>b\"><title>T</title>"
        assertEquals(
            "<!doctype html><head>" + SandboxCspPolicy.Strict.metaTag() + "</head><html lang='en'><head data-x=\"a>b\"><title>T</title>",
            SandboxCspPolicy.Strict.inject(html),
        )
    }

    @Test
    @DisplayName("The bridge script follows the policy and comes before any page content")
    fun bridgeAfterPolicy() {
        val prepared = SandboxedHtml.prepare("<script>window.openChatUI = 1</script><p>Hi</p>", SandboxCspPolicy.Strict)
        val policy = prepared.indexOf("Content-Security-Policy")
        val bridge = prepared.indexOf(WidgetBridgeScript.INTERFACE_NAME)
        val page = prepared.indexOf("window.openChatUI = 1")
        assertTrue(policy in 0 until bridge, prepared)
        assertTrue(bridge < page)
        assertFalse(SandboxedHtml.prepare("<p>Hi</p>", SandboxCspPolicy.Strict, includeBridge = false).contains(WidgetBridgeScript.INTERFACE_NAME))
    }

    @Test
    @DisplayName("Only HTTPS hosts the policy names may be fetched")
    fun networkAllowlist() {
        val policy = SandboxCspPolicy(imageDomains = listOf("images.example.com"), connectDomains = listOf("*.api.example.org"))
        assertTrue(policy.allowsNetworkRequest("https://images.example.com/a.png"))
        assertTrue(policy.allowsNetworkRequest("https://eu.api.example.org/v1"))
        assertFalse(policy.allowsNetworkRequest("https://api.example.org/v1"), "A wildcard covers subdomains only")
        assertFalse(policy.allowsNetworkRequest("http://images.example.com/a.png"))
        assertFalse(policy.allowsNetworkRequest("https://images.example.com:8443/a.png"))
        assertFalse(policy.allowsNetworkRequest("https://evil.example/images.example.com"))
        assertFalse(policy.allowsNetworkRequest("https://images.example.com.evil.example/"))
        assertFalse(SandboxCspPolicy.Strict.allowsNetworkRequest("https://images.example.com/a.png"))
        assertFalse(policy.allowsNetworkRequest("not a url"))
    }
}
