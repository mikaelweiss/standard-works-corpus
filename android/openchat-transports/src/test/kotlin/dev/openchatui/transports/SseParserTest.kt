package dev.openchatui.transports

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SseParserTest {
    private fun parse(chunks: List<ByteArray>, parser: SseParser = SseParser()): List<SseEvent> {
        val events = mutableListOf<SseEvent>()
        for (chunk in chunks) events += parser.consume(chunk)
        events += parser.finish()
        return events
    }

    private fun parse(text: String): List<SseEvent> = parse(listOf(text.toByteArray(Charsets.UTF_8)))

    @Test
    fun parsesAllFields() {
        val events = parse("event: update\nid: 42\nretry: 1500\ndata: hello\n\n")
        assertEquals(listOf(SseEvent(event = "update", data = "hello", id = "42", retry = 1500)), events)
    }

    @Test
    fun splittingAtEveryByteMatchesWholeInput() {
        val text = "event: a\r\ndata: first\r\n\r\n: comment\ndata: line one\ndata: line two\n\ndata: héllo 🌍 世界\r\rdata: [DONE]\n\n"
        val whole = parse(text)
        val bytes = text.toByteArray(Charsets.UTF_8)
        assertEquals(whole, parse(bytes.map { byteArrayOf(it) }))
        assertEquals(listOf("first", "line one\nline two", "héllo 🌍 世界", "[DONE]"), whole.map { it.data })
        for (size in 2..9) {
            assertEquals(whole, parse(TransportTestSupport.chunks(bytes, size)), "chunk size $size")
        }
    }

    @Test
    fun crlfSplitAcrossChunksIsOneLineBreak() {
        val events = parse(listOf("data: a\r", "\ndata: b\r", "\n\r", "\n").map { it.toByteArray() })
        assertEquals(listOf(SseEvent(data = "a\nb")), events)
    }

    @Test
    fun loneCarriageReturnsEndLines() {
        assertEquals(listOf("a\nb"), parse("data: a\rdata: b\r\r").map { it.data })
    }

    @Test
    fun multiByteCharacterSplitInsideSequence() {
        val bytes = "data: 🌍\n\n".toByteArray(Charsets.UTF_8)
        // The emoji is four bytes starting at offset 6; split in the middle of it.
        val events = parse(listOf(bytes.copyOfRange(0, 8), bytes.copyOfRange(8, bytes.size)))
        assertEquals(listOf("🌍"), events.map { it.data })
    }

    @Test
    fun commentsAndUnknownFieldsAreIgnored() {
        assertEquals(listOf(SseEvent(data = "x")), parse(": keep-alive\nfoo: bar\ndata: x\n:another\n\n"))
    }

    @Test
    fun onlyOneLeadingSpaceIsStripped() {
        assertEquals(listOf("x", " y"), parse("data:x\n\ndata:  y\n\n").map { it.data })
    }

    @Test
    fun fieldWithoutColonHasEmptyValue() {
        assertEquals(listOf("\nz"), parse("data\ndata: z\n\n").map { it.data })
    }

    @Test
    fun eventsWithoutDataAreNotDispatched() {
        assertTrue(parse("event: ping\n\nid: 7\n\n").isEmpty())
    }

    @Test
    fun eventTypeResetsBetweenEvents() {
        assertEquals(listOf("a", null), parse("event: a\ndata: 1\n\ndata: 2\n\n").map { it.event })
    }

    @Test
    fun idPersistsAcrossEvents() {
        assertEquals(listOf("1", "1"), parse("id: 1\ndata: a\n\ndata: b\n\n").map { it.id })
    }

    @Test
    fun doneSentinel() {
        val events = parse("data: [DONE]\n\n")
        assertEquals(1, events.size)
        assertTrue(events.single().isDone)
        assertFalse(SseEvent(data = "{\"done\":true}").isDone)
    }

    @Test
    fun leadingByteOrderMarkIsStripped() {
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "data: x\n\n".toByteArray()
        // Split the BOM itself across chunks.
        assertEquals(listOf("x"), parse(listOf(bytes.copyOfRange(0, 2), bytes.copyOfRange(2, bytes.size))).map { it.data })
    }

    @Test
    fun finishFlushesTrailingEventWithoutBlankLine() {
        val parser = SseParser()
        assertTrue(parser.consume("data: partial").isEmpty())
        assertEquals(listOf("partial"), parser.finish().map { it.data })
        assertTrue(parser.finish().isEmpty())
    }

    @Test
    fun invalidRetryIsIgnored() {
        assertNull(parse("retry: 10s\ndata: a\n\n").first().retry)
    }
}
