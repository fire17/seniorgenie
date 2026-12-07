package org.seniorgenie.app.human.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundClassifierTest {

    private val analyzer = FrameAnalyzer()
    private val classifier = SoundClassifier()

    /** Classifies every full window of [signal]. */
    private fun classes(signal: DoubleArray): List<SoundClass> {
        val frames = (0..signal.size - FrameAnalyzer.FRAME_SIZE step FrameAnalyzer.FRAME_SIZE)
            .map { analyzer.analyze(signal, it) }
        return frames.chunked(SoundClassifier.FRAMES_PER_WINDOW)
            .filter { it.size == SoundClassifier.FRAMES_PER_WINDOW }
            .map { classifier.classify(it) }
    }

    private fun assertAll(expected: SoundClass, signal: DoubleArray) {
        val got = classes(signal)
        assertTrue("no windows", got.isNotEmpty())
        assertEquals(got.map { expected }, got)
    }

    @Test
    fun frameFeaturesSeparateToneFromNoise() {
        val tone = analyzer.analyze(Signals.sine(0.03, 1000.0))
        val noise = analyzer.analyze(Signals.whiteNoise(0.03))
        assertTrue("tone flatness ${tone.flatness}", tone.flatness < 0.05)
        assertTrue("noise flatness ${noise.flatness}", noise.flatness > 0.3)
        assertTrue("tone peakiness ${tone.peakiness}", tone.peakiness > 0.9)
        assertTrue("noise peakiness ${noise.peakiness}", noise.peakiness < 0.5)
        assertEquals(1000.0, tone.peakBin * FrameAnalyzer.BIN_HZ, FrameAnalyzer.BIN_HZ)
        // 1000 Hz crosses zero 2000 times per second: 0.125 per sample.
        assertEquals(0.125, tone.zcr, 0.01)
        assertTrue("noise zcr ${noise.zcr}", noise.zcr > 0.4)
        assertEquals(0.3 / Math.sqrt(2.0), tone.rms, 0.01)
    }

    @Test
    fun silenceIsSilence() {
        assertAll(SoundClass.SILENCE, Signals.silence(3.0))
        assertAll(SoundClass.SILENCE, Signals.whiteNoise(3.0, amp = 0.0005))
    }

    @Test
    fun sineToneIsTone() = assertAll(SoundClass.TONE, Signals.sine(3.0, 440.0))

    @Test
    fun dtmfIsTone() = assertAll(SoundClass.TONE, Signals.dtmf(3.0))

    @Test
    fun steadyWhiteNoiseIsNotSpeech() = assertAll(SoundClass.MUSIC, Signals.whiteNoise(3.0))

    @Test
    fun chordMusicIsMusic() = assertAll(SoundClass.MUSIC, Signals.music(6.0))

    @Test
    fun modulatedNoiseIsSpeech() = assertAll(SoundClass.SPEECH, Signals.speechLike(6.0))

    @Test
    fun speechStatsShowSyllablesAndPauses() {
        val frames = (0 until SoundClassifier.FRAMES_PER_WINDOW).map {
            analyzer.analyze(Signals.speechLike(1.0), it * FrameAnalyzer.FRAME_SIZE)
        }
        val s = classifier.stats(frames)
        assertTrue("modulation ${s.modulationDb}", s.modulationDb > classifier.config.speechModulationDb)
        assertTrue("pauses ${s.pauseFraction}", s.pauseFraction > classifier.config.speechPauseFraction)
    }
}
