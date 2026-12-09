package dev.openchatui.transports

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Malformed and adversarial streams must never crash the parser or exceed its limits. */
class SseHostileInputTest {
    /** Deterministic linear congruential generator so failures are reproducible. */
    private class SeededGenerator(private var state: Long) {
        fun next(): Long {
            state = state * 6_364_136_223_846_793_005L + 1_442_695_040_888_963_407L
            return state
        }

        /** Uniform-enough value in `0 until bound` from the high bits. */
        fun nextInt(bound: Int): Int = ((next() ushr 33) % bound).toInt()

        fun nextBoolean(): Boolean = next() < 0
    }

    private fun run(chunks: List<ByteArray>, parser: () -> SseParser): List<SseEvent> {
        val instance = parser()
        val events = mutableListOf<SseEvent>()
        for (chunk in chunks) events += instance.consume(chunk)
        events += instance.finish()
        return events
    }

    @Test
    fun randomByteSweepIsChunkingIndependentAndBounded() {
        val rng = SeededGenerator(0x5EED)
        // Bias toward bytes that drive the state machine.
        val alphabet = "data: event:id:retry:\r\n\n:[DONE]".toByteArray() +
            byteArrayOf(0x00, 0xFF.toByte(), 0xFE.toByte(), 0xC3.toByte(), 0xA9.toByte(), 0xF0.toByte(), 0x9F.toByte(), 0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val limits = { SseParser(maxLineBytes = 128, maxEventBytes = 256) }
        repeat(300) {
            val length = rng.nextInt(1_501)
            val bytes = ByteArray(length) {
                if (rng.nextBoolean()) alphabet[rng.nextInt(alphabet.size)] else rng.nextInt(256).toByte()
            }
            val whole = run(listOf(bytes), limits)
            val chunks = mutableListOf<ByteArray>()
            var index = 0
            while (index < bytes.size) {
                val end = minOf(index + 1 + rng.nextInt(17), bytes.size)
                chunks += bytes.copyOfRange(index, end)
                index = end
            }
            assertEquals(whole, run(chunks, limits))
            for (event in whole) {
                assertTrue(event.data.toByteArray(Charsets.UTF_8).size <= 256)
            }
        }
    }

    @Test
    fun invalidUtf8IsReplacedNotFatal() {
        val bytes = "data: ".toByteArray() + byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0xC3.toByte()) + "\n\n".toByteArray()
        val events = run(listOf(bytes)) { SseParser() }
        assertEquals(1, events.size)
        assertTrue(events.single().data.contains('\uFFFD'))
    }

    @Test
    fun nulBytesDoNotBreakParsingAndPoisonIdsAreIgnored() {
        val bytes = "id: a".toByteArray() + byteArrayOf(0) + "b\ndata: x".toByteArray() + byteArrayOf(0) + "y\n\n".toByteArray() +
            "data: next\n\n".toByteArray()
        val events = run(listOf(bytes)) { SseParser() }
        assertEquals(listOf("x\u0000y", "next"), events.map { it.data })
        assertTrue(events.all { it.id == null })
    }

    @Test
    fun oversizedLineDropsOnlyThatEvent() {
        val giant = "data: " + "x".repeat(10_000) + "\n\n"
        val events = run(listOf((giant + "data: ok\n\n").toByteArray())) { SseParser(maxLineBytes = 64) }
        assertEquals(listOf("ok"), events.map { it.data })
    }

    @Test
    fun oversizedEventAcrossManyLinesIsDropped() {
        val many = "data: 0123456789\n".repeat(200) + "\n"
        val events = run(listOf((many + "data: after\n\n").toByteArray())) { SseParser(maxEventBytes = 512) }
        assertEquals(listOf("after"), events.map { it.data })
    }

    @Test
    fun endlessDataWithoutBlankLineStaysBounded() {
        val parser = SseParser(maxEventBytes = 1_024)
        repeat(5_000) { assertTrue(parser.consume("data: x\n").isEmpty()) }
        assertTrue(parser.consume("\n").isEmpty())
        assertEquals(listOf("after"), parser.consume("data: after\n\n").map { it.data })
    }

    @Test
    fun onlyLineBreaksProduceNoEvents() {
        val data = "\r".repeat(10_000).toByteArray() + "\r\n".repeat(10_000).toByteArray()
        assertTrue(run(listOf(data)) { SseParser() }.isEmpty())
    }

    @Test
    fun emptyAndColonOnlyInput() {
        assertTrue(run(listOf(ByteArray(0))) { SseParser() }.isEmpty())
        assertTrue(run(listOf(":::\n\n:\n".toByteArray())) { SseParser() }.isEmpty())
    }
}
