package dev.openchatui.voice

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

@DisplayName("Microphone level")
class MicrophoneLevelTest {
    @ParameterizedTest
    @CsvSource("-160, 0.0", "-50, 0.0", "-25, 0.5", "0, 1.0", "6, 1.0")
    @DisplayName("Recorder levels map to 0...1 with -50 dB and below as silence")
    fun recorderLevels(decibels: Double, expected: Double) {
        assertEquals(expected, SystemAudioRecorder.normalizedLevel(decibels), 1e-9)
    }

    @ParameterizedTest
    @CsvSource("-2.12, 0.0", "-2, 0.0", "4, 0.5", "10, 1.0", "14, 1.0")
    @DisplayName("Speech recognizer RMS maps to 0...1")
    fun recognizerLevels(rms: Float, expected: Double) {
        assertEquals(expected, rmsLevel(rms), 1e-6)
    }
}
