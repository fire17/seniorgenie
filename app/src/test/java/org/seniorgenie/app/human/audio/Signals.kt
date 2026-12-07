package org.seniorgenie.app.human.audio

import kotlin.math.PI
import kotlin.math.sin
import java.util.Random

/** Synthetic 16 kHz test signals, samples in -1..1. Deterministic (fixed seeds). */
object Signals {
    const val RATE = FrameAnalyzer.SAMPLE_RATE

    private fun samples(seconds: Double) = (seconds * RATE).toInt()

    fun silence(seconds: Double) = DoubleArray(samples(seconds))

    fun sine(seconds: Double, hz: Double, amp: Double = 0.3) =
        DoubleArray(samples(seconds)) { amp * sin(2 * PI * hz * it / RATE) }

    /** A DTMF digit: two simultaneous tones (here "5": 770 Hz + 1336 Hz). */
    fun dtmf(seconds: Double, low: Double = 770.0, high: Double = 1336.0) =
        DoubleArray(samples(seconds)) { 0.2 * sin(2 * PI * low * it / RATE) + 0.2 * sin(2 * PI * high * it / RATE) }

    fun whiteNoise(seconds: Double, amp: Double = 0.1, seed: Long = 1) =
        Random(seed).let { r -> DoubleArray(samples(seconds)) { amp * (r.nextDouble() * 2 - 1) } }

    /**
     * Hold-music stand-in: a three-note chord with harmonics, changing every half
     * second, at a steady level, with a little noise.
     */
    fun music(seconds: Double, seed: Long = 2): DoubleArray {
        val chords = listOf(
            doubleArrayOf(261.6, 329.6, 392.0),
            doubleArrayOf(293.7, 349.2, 440.0),
            doubleArrayOf(329.6, 392.0, 493.9),
            doubleArrayOf(220.0, 261.6, 329.6),
        )
        val r = Random(seed)
        return DoubleArray(samples(seconds)) { i ->
            val chord = chords[(i / (RATE / 2)) % chords.size]
            var x = 0.0
            for (f in chord) {
                x += 0.08 * sin(2 * PI * f * i / RATE) + 0.03 * sin(2 * PI * 2 * f * i / RATE)
            }
            x + 0.005 * (r.nextDouble() * 2 - 1)
        }
    }

    /**
     * Speech stand-in: noise mixed with a gliding voiced tone, switched on and off
     * at about 4 syllables per second, with a longer pause between "words".
     */
    fun speechLike(seconds: Double, seed: Long = 3): DoubleArray {
        val r = Random(seed)
        var phase = 0.0
        return DoubleArray(samples(seconds)) { i ->
            val t = i.toDouble() / RATE
            val syllable = sin(PI * 4.5 * t).let { it * it } // 4.5 Hz bursts with deep dips
            val word = if ((t % 1.6) < 1.3) 1.0 else 0.0 // a pause every 1.6 s
            val pitch = 140.0 + 40.0 * sin(2 * PI * 0.7 * t)
            phase += 2 * PI * pitch / RATE
            val voiced = 0.25 * sin(phase) + 0.1 * sin(2 * phase) + 0.05 * sin(3 * phase)
            val unvoiced = 0.08 * (r.nextDouble() * 2 - 1)
            // Alternate voiced-heavy and noise-heavy syllables, like vowels and "s"/"f" sounds.
            val mix = if (((t * 4.5).toInt() % 2) == 0) voiced + 0.3 * unvoiced else 0.3 * voiced + unvoiced * 2.0
            syllable * word * mix
        }
    }

    fun concat(vararg parts: DoubleArray): DoubleArray {
        val out = DoubleArray(parts.sumOf { it.size })
        var pos = 0
        for (p in parts) {
            p.copyInto(out, pos)
            pos += p.size
        }
        return out
    }
}
