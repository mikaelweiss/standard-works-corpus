package dev.openchatui.ui

import dev.openchatui.ui.composer.VoiceChatDuration
import dev.openchatui.ui.composer.VoiceTurnDetector
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class VoiceModeTest {
    private fun run(vararg readings: Pair<Double, Long>): List<Boolean> {
        val detector = VoiceTurnDetector()
        return readings.map { (level, millis) -> detector.update(level, 1_000_000 + millis) }
    }

    @Test
    fun silenceBeforeAnyoneSpeaksNeverEndsTheTurn() {
        assertEquals(listOf(false, false, false), run(0.0 to 0L, 0.0 to 2_000L, 0.0 to 5_000L))
    }

    @Test
    fun aPauseAfterSpeechEndsTheTurnOnceItLastsLongEnough() {
        assertEquals(listOf(false, false, false, true), run(0.5 to 0L, 0.02 to 500L, 0.02 to 1_000L, 0.02 to 1_800L))
    }

    @Test
    fun talkingAgainResetsThePause() {
        assertEquals(
            listOf(false, false, false, false, false, true),
            run(0.5 to 0L, 0.02 to 500L, 0.5 to 1_500L, 0.02 to 2_000L, 0.02 to 2_900L, 0.02 to 3_300L),
        )
    }

    @Test
    fun aVeryLongTurnEndsOnItsOwn() {
        assertEquals(listOf(false, false, true), run(0.5 to 0L, 0.5 to 30_000L, 0.5 to 61_000L))
    }

    @Test
    fun durationsReadAsSecondsThenMinutesAndSeconds() {
        assertEquals("31s", VoiceChatDuration.text(31_400))
        assertEquals("2m 5s", VoiceChatDuration.text(125_000))
    }
}
