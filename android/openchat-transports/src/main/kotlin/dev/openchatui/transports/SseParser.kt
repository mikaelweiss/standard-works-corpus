package dev.openchatui.transports

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

public data class SseEvent(
    val event: String? = null,
    val data: String,
    val id: String? = null,
    val retry: Int? = null,
) {
    /** The OpenAI-style end-of-stream sentinel. */
    public val isDone: Boolean
        get() = data.trim(' ', '\t') == "[DONE]"
}

/**
 * Incremental Server-Sent Events parser following the WHATWG event-stream rules.
 *
 * Works on raw bytes so chunk boundaries may fall anywhere, including inside a multi-byte UTF-8
 * sequence or between the CR and LF of a CRLF pair. Hostile input never crashes the parser:
 * invalid UTF-8 is replaced, and oversized lines or events are dropped.
 *
 * Not thread-safe; use one parser per stream.
 */
public class SseParser(
    /** Lines longer than this are discarded. */
    maxLineBytes: Int = 4 * 1_024 * 1_024,
    /** Events whose accumulated data exceed this are discarded. */
    maxEventBytes: Int = 16 * 1_024 * 1_024,
) {
    public val maxLineBytes: Int = maxOf(1, maxLineBytes)
    public val maxEventBytes: Int = maxOf(1, maxEventBytes)

    private var lineBuffer = ByteArray(256)
    private var lineLength = 0
    private var lineOverflowed = false
    private var skipNextLineFeed = false
    private var sawFirstLine = false

    private var eventType: String? = null
    private val dataLines = mutableListOf<String>()
    private var dataByteCount = 0L
    private var eventOverflowed = false
    private var lastEventId: String? = null
    private var retry: Int? = null

    public fun consume(data: ByteArray): List<SseEvent> {
        val events = mutableListOf<SseEvent>()
        for (byte in data) {
            if (skipNextLineFeed) {
                skipNextLineFeed = false
                if (byte == LF) continue
            }
            when (byte) {
                CR -> {
                    skipNextLineFeed = true
                    endLine(events)
                }
                LF -> endLine(events)
                else -> append(byte)
            }
        }
        return events
    }

    public fun consume(text: String): List<SseEvent> = consume(text.toByteArray(Charsets.UTF_8))

    /** Flushes a trailing line and event at end of stream. */
    public fun finish(): List<SseEvent> {
        val events = mutableListOf<SseEvent>()
        if (lineLength > 0 || lineOverflowed) {
            endLine(events)
        }
        dispatch(events)
        skipNextLineFeed = false
        return events
    }

    private fun append(byte: Byte) {
        if (lineLength >= maxLineBytes) {
            lineOverflowed = true
            return
        }
        if (lineLength == lineBuffer.size) {
            lineBuffer = lineBuffer.copyOf(minOf(maxOf(lineBuffer.size * 2, 256), maxLineBytes))
        }
        lineBuffer[lineLength++] = byte
    }

    private fun endLine(events: MutableList<SseEvent>) {
        try {
            if (lineOverflowed) {
                eventOverflowed = true
                return
            }
            var start = 0
            if (!sawFirstLine) {
                sawFirstLine = true
                if (lineLength >= 3 && lineBuffer[0] == BOM0 && lineBuffer[1] == BOM1 && lineBuffer[2] == BOM2) {
                    start = 3
                }
            }
            if (start == lineLength) {
                dispatch(events)
                return
            }
            if (lineBuffer[start] == COLON) return
            val line = String(lineBuffer, start, lineLength - start, Charsets.UTF_8)
            val colon = line.indexOf(':')
            val field: String
            var value: String
            if (colon >= 0) {
                field = line.substring(0, colon)
                value = line.substring(colon + 1)
                if (value.startsWith(" ")) value = value.substring(1)
            } else {
                field = line
                value = ""
            }
            when (field) {
                "event" -> eventType = value
                "data" -> {
                    dataByteCount += value.toByteArray(Charsets.UTF_8).size + 1
                    if (dataByteCount > maxEventBytes) {
                        eventOverflowed = true
                    } else {
                        dataLines.add(value)
                    }
                }
                "id" -> if (!value.contains('\u0000')) lastEventId = value
                "retry" -> if (value.isNotEmpty() && value.all { it in '0'..'9' }) retry = value.toIntOrNull()
            }
        } finally {
            lineLength = 0
            lineOverflowed = false
        }
    }

    private fun dispatch(events: MutableList<SseEvent>) {
        try {
            if (eventOverflowed || dataLines.isEmpty()) return
            val type = eventType?.takeIf { it.isNotEmpty() }
            events.add(SseEvent(type, dataLines.joinToString("\n"), lastEventId, retry))
        } finally {
            eventType = null
            dataLines.clear()
            dataByteCount = 0
            eventOverflowed = false
        }
    }

    private companion object {
        const val CR: Byte = 0x0D
        const val LF: Byte = 0x0A
        const val COLON: Byte = 0x3A
        const val BOM0: Byte = 0xEF.toByte()
        const val BOM1: Byte = 0xBB.toByte()
        const val BOM2: Byte = 0xBF.toByte()
    }
}

/** Parses a byte-chunk stream into SSE events. */
public fun Flow<ByteArray>.serverSentEvents(): Flow<SseEvent> = flow {
    val parser = SseParser()
    collect { chunk ->
        for (event in parser.consume(chunk)) emit(event)
    }
    for (event in parser.finish()) emit(event)
}
