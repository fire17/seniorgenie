package org.seniorgenie.app.human.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HumanAnswerDetectorTest {

    private val config = HumanAnswerDetector.Config(holdSeconds = 4.0, speechSeconds = 2.5, gapToleranceSeconds = 1.0)

    private class Capture {
        var calls = 0
        var confidence: Float? = null
    }

    private fun started(): Pair<HumanAnswerDetector, Capture> {
        val d = HumanAnswerDetector(config)
        val c = Capture()
        d.start { conf ->
            c.calls++
            c.confidence = conf
        }
        return d to c
    }

    private fun HumanAnswerDetector.feed(vararg windows: SoundClass) = windows.forEach { onWindow(it) }

    private fun repeat(n: Int, s: SoundClass) = Array(n) { s }

    @Test
    fun firesOnSpeechAfterHoldMusic() {
        val (d, c) = started()
        d.feed(*repeat(5, SoundClass.MUSIC))
        assertEquals(HumanAnswerDetector.State.ON_HOLD, d.state)
        d.feed(SoundClass.SPEECH, SoundClass.SPEECH)
        assertEquals(0, c.calls)
        d.feed(SoundClass.SPEECH)
        assertEquals(1, c.calls)
        assertEquals(1.0f, c.confidence!!, 0.001f)
        assertEquals(HumanAnswerDetector.State.FIRED, d.state)
        d.feed(*repeat(5, SoundClass.SPEECH))
        assertEquals("fires only once", 1, c.calls)
    }

    @Test
    fun recordedPromptWithoutHoldNeverFires() {
        val (d, c) = started()
        // A menu announcement talking right away, with short gaps: never a hold stretch.
        repeat(10) { d.feed(SoundClass.SPEECH, SoundClass.SPEECH, SoundClass.SPEECH, SoundClass.SILENCE) }
        assertEquals(0, c.calls)
        assertEquals(HumanAnswerDetector.State.WAITING_FOR_HOLD, d.state)
    }

    @Test
    fun shortAnnouncementDuringHoldDoesNotFire() {
        val (d, c) = started()
        d.feed(*repeat(5, SoundClass.MUSIC))
        d.feed(SoundClass.SPEECH, SoundClass.SPEECH, SoundClass.MUSIC, SoundClass.MUSIC)
        d.feed(SoundClass.SPEECH, SoundClass.SPEECH)
        assertEquals(0, c.calls)
    }

    @Test
    fun shortPauseInsideSpeechIsTolerated() {
        val (d, c) = started()
        d.feed(*repeat(5, SoundClass.SILENCE))
        d.feed(SoundClass.SPEECH, SoundClass.SPEECH, SoundClass.SILENCE, SoundClass.SPEECH)
        assertEquals(1, c.calls)
        assertTrue(c.confidence!! < 1.0f)
    }

    @Test
    fun tonesCountAsHold() {
        val (d, c) = started()
        d.feed(*repeat(5, SoundClass.TONE))
        d.feed(*repeat(3, SoundClass.SPEECH))
        assertEquals(1, c.calls)
    }

    @Test
    fun stopPreventsFiring() {
        val (d, c) = started()
        d.feed(*repeat(5, SoundClass.MUSIC))
        d.stop()
        d.feed(*repeat(5, SoundClass.SPEECH))
        assertEquals(0, c.calls)
        assertEquals(HumanAnswerDetector.State.IDLE, d.state)
    }

    @Test
    fun endToEndOnSyntheticAudio() {
        val (d, c) = started()
        d.acceptSamples(Signals.speechLike(3.0)) // last menu prompt: ignored, no hold yet
        d.acceptSamples(Signals.music(6.0))
        assertEquals(0, c.calls)
        assertEquals(HumanAnswerDetector.State.ON_HOLD, d.state)
        d.acceptSamples(Signals.speechLike(4.0))
        assertEquals(1, c.calls)
    }

    @Test
    fun endToEndMusicAndTonesOnlyNeverFire() {
        val (d, c) = started()
        d.acceptSamples(Signals.concat(Signals.music(8.0), Signals.dtmf(1.0), Signals.silence(2.0), Signals.music(8.0)))
        assertEquals(0, c.calls)
    }

    @Test
    fun pcm16InputIsScaled() {
        val (d, c) = started()
        val pcm = Signals.concat(Signals.music(6.0), Signals.speechLike(4.0))
            .map { (it * 32767).toInt().toShort() }.toShortArray()
        d.acceptPcm16(pcm)
        assertEquals(1, c.calls)
    }

    @Test
    fun idleDetectorIgnoresAudio() {
        val d = HumanAnswerDetector(config)
        d.acceptSamples(Signals.speechLike(2.0))
        assertEquals(HumanAnswerDetector.State.IDLE, d.state)
    }

    private fun lenient(): Pair<HumanAnswerDetector, Capture> {
        val d = HumanAnswerDetector(config.copy(lenient = true, lenientSpeechSeconds = 1.5))
        val c = Capture()
        d.start { conf ->
            c.calls++
            c.confidence = conf
        }
        return d to c
    }

    @Test
    fun lenientFiresOnUnbrokenSpeechWithoutHold() {
        val (d, c) = lenient()
        d.feed(SoundClass.SPEECH)
        assertEquals(0, c.calls)
        d.feed(SoundClass.SPEECH) // 2 windows = 1.92 s >= 1.5 s
        assertEquals(1, c.calls)
        assertEquals(HumanAnswerDetector.State.FIRED, d.state)
    }

    @Test
    fun lenientNeedsUnbrokenSpeech() {
        val (d, c) = lenient()
        repeat(5) { d.feed(SoundClass.SPEECH, SoundClass.MUSIC) }
        assertEquals(0, c.calls)
    }

    @Test
    fun strictDefaultIgnoresShortSpeechWithoutHold() {
        val (d, c) = started()
        d.feed(SoundClass.SPEECH, SoundClass.SPEECH, SoundClass.SPEECH)
        assertEquals(0, c.calls)
    }

    @Test
    fun appConfigFollowsDiagnosticMode() {
        assertEquals(HumanAnswerDetector.DIAGNOSTIC_MODE, HumanAnswerDetector.appConfig().lenient)
        assertEquals(1.5, HumanAnswerDetector.appConfig().lenientSpeechSeconds, 0.0)
    }

    @Test
    fun windowCallbackSeesEveryClass() {
        val seen = mutableListOf<SoundClass>()
        val d = HumanAnswerDetector(config, onWindowClassified = { seen += it })
        d.start { }
        d.acceptSamples(Signals.silence(3.0))
        assertEquals(3, seen.size)
        assertTrue(seen.all { it == SoundClass.SILENCE })
    }
}
