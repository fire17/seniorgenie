package org.seniorgenie.app.human.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MicDiagnosticsTest {

    @Test
    fun allZeroIsDigitalSilence() {
        assertTrue(MicLevels.isDigitalSilence(ShortArray(1600)))
    }

    @Test
    fun emptyChunkIsDigitalSilence() {
        assertTrue(MicLevels.isDigitalSilence(ShortArray(0)))
    }

    @Test
    fun oneNonZeroSampleIsNotSilence() {
        val s = ShortArray(1600)
        s[1599] = -1
        assertFalse(MicLevels.isDigitalSilence(s))
    }

    @Test
    fun onlyTheReadCountIsChecked() {
        val s = ShortArray(100)
        s[50] = 1000
        assertTrue(MicLevels.isDigitalSilence(s, 50))
        assertFalse(MicLevels.isDigitalSilence(s, 51))
    }

    @Test
    fun toleranceAllowsTinyDither() {
        val s = ShortArray(100) { if (it % 2 == 0) 1 else -1 }
        assertFalse(MicLevels.isDigitalSilence(s))
        assertTrue(MicLevels.isDigitalSilence(s, maxAbs = 1))
    }

    @Test
    fun realNoiseIsNotSilence() {
        val pcm = Signals.whiteNoise(0.2, 0.001).map { (it * 32767).toInt().toShort() }.toShortArray()
        assertFalse(MicLevels.isDigitalSilence(pcm))
    }

    @Test
    fun dbfsOfZerosIsMinusInfinity() {
        assertEquals(Double.NEGATIVE_INFINITY, MicLevels.rmsDbfs(ShortArray(480)), 0.0)
        assertEquals("-inf dBFS", MicLevels.format(MicLevels.rmsDbfs(ShortArray(480))))
        assertEquals(0, MicLevels.barPercent(Double.NEGATIVE_INFINITY))
    }

    @Test
    fun dbfsOfFullScaleSquareIsZero() {
        val s = ShortArray(480) { if (it % 2 == 0) Short.MIN_VALUE else Short.MIN_VALUE }
        assertEquals(0.0, MicLevels.rmsDbfs(s), 1e-9)
        assertEquals(100, MicLevels.barPercent(0.0))
        assertEquals(50, MicLevels.barPercent(-45.0))
        assertEquals("-45.0 dBFS", MicLevels.format(-45.0))
    }

    @Test
    fun watchReportsSilenceAfterThreeSecondsAndRecovery() {
        val w = DigitalSilenceWatch(sampleRate = 1000, seconds = 3.0)
        val zeros = ShortArray(500)
        repeat(6) { assertEquals(DigitalSilenceWatch.Event.NONE, w.feed(zeros)) } // exactly 3 s
        assertEquals(DigitalSilenceWatch.Event.SILENT, w.feed(zeros))
        assertTrue(w.silent)
        assertEquals("reported once", DigitalSilenceWatch.Event.NONE, w.feed(zeros))
        val sound = ShortArray(500) { 100 }
        assertEquals(DigitalSilenceWatch.Event.SOUND_BACK, w.feed(sound))
        assertFalse(w.silent)
    }

    @Test
    fun watchResetsOnSound() {
        val w = DigitalSilenceWatch(sampleRate = 1000, seconds = 3.0)
        val zeros = ShortArray(1000)
        w.feed(zeros)
        w.feed(zeros)
        w.feed(ShortArray(10) { 5 })
        w.feed(zeros)
        w.feed(zeros)
        assertEquals(DigitalSilenceWatch.Event.NONE, w.feed(zeros))
    }

    private class Fake(val name: String) {
        var released = false
    }

    @Test
    fun pickerKeepsFirstSourceWithSound() {
        val opened = mutableListOf<Fake>()
        val result = MicSourcePicker.pick(
            listOf("A", "B", "C", "D"),
            probe = { name ->
                when (name) {
                    "A" -> SourceProbe<Fake>(null, "init failed")
                    "B" -> Fake(name).also { opened += it }.let { SourceProbe(it, silent = true) }
                    else -> Fake(name).also { opened += it }.let { SourceProbe(it, silent = false) }
                }
            },
            release = { it.released = true },
        )
        assertEquals("C", result!!.name)
        assertFalse(result.silent)
        assertEquals(listOf("B", "C"), opened.map { it.name }) // D never tried
        assertTrue(opened[0].released)
        assertFalse(opened[1].released)
    }

    @Test
    fun pickerFallsBackToFirstSilentSource() {
        val opened = mutableListOf<Fake>()
        val lines = mutableListOf<String>()
        val result = MicSourcePicker.pick(
            listOf("A", "B"),
            probe = { name -> SourceProbe(Fake(name).also { opened += it }, silent = true) },
            release = { it.released = true },
            report = { lines += it },
        )
        assertEquals("A", result!!.name)
        assertTrue(result.silent)
        assertFalse(opened[0].released)
        assertTrue(opened[1].released)
        assertEquals(listOf("A: digital silence", "B: digital silence"), lines)
    }

    @Test
    fun pickerReturnsNullWhenNothingOpens() {
        val result = MicSourcePicker.pick<Fake>(
            listOf("A", "B"),
            probe = { SourceProbe(null, "failed") },
            release = { it.released = true },
        )
        assertNull(result)
    }
}
