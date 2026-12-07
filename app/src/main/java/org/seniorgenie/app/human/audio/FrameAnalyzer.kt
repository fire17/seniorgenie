package org.seniorgenie.app.human.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Features of one 30 ms audio frame.
 *
 * @property rms root-mean-square level, samples in -1..1.
 * @property zcr zero-crossing rate, 0..1 (crossings per sample).
 * @property flatness spectral flatness, 0 (pure tone) .. about 0.56 (white noise) .. 1.
 * @property peakiness share of the band energy in the two strongest narrow peaks
 *   (close to 1 for a sine or a two-tone DTMF beep).
 * @property peakBin FFT bin of the strongest peak.
 */
data class FrameFeatures(
    val rms: Double,
    val zcr: Double,
    val flatness: Double,
    val peakiness: Double,
    val peakBin: Int,
) {
    /** Level in dB relative to full scale, floored at -100 dB. */
    val rmsDb: Double
        get() = 20.0 * log10(max(rms, 1e-5))
}

/** Computes [FrameFeatures] for 16 kHz mono frames. Not thread-safe (reuses buffers). */
class FrameAnalyzer {

    companion object {
        const val SAMPLE_RATE = 16_000
        const val FRAME_SIZE = 480 // 30 ms
        const val FFT_SIZE = 512
        const val FRAME_SECONDS = FRAME_SIZE.toDouble() / SAMPLE_RATE
        const val BIN_HZ = SAMPLE_RATE.toDouble() / FFT_SIZE

        /** Analysis band: telephone audio carries roughly 300-3400 Hz. */
        private const val MIN_HZ = 100.0
        private const val MAX_HZ = 4000.0
        private const val EPS = 1e-12
    }

    private val re = DoubleArray(FFT_SIZE)
    private val im = DoubleArray(FFT_SIZE)
    private val power = DoubleArray(FFT_SIZE / 2 + 1)
    private val hann = DoubleArray(FRAME_SIZE) { 0.5 - 0.5 * cos(2.0 * PI * it / (FRAME_SIZE - 1)) }
    private val lo = Math.ceil(MIN_HZ / BIN_HZ).toInt()
    private val hi = (MAX_HZ / BIN_HZ).toInt()

    /** Analyzes [FRAME_SIZE] samples of [samples] starting at [offset]. */
    fun analyze(samples: DoubleArray, offset: Int = 0): FrameFeatures {
        require(offset >= 0 && offset + FRAME_SIZE <= samples.size) { "Need $FRAME_SIZE samples" }

        var sum = 0.0
        var sumSq = 0.0
        for (i in 0 until FRAME_SIZE) {
            val x = samples[offset + i]
            sum += x
            sumSq += x * x
        }
        val mean = sum / FRAME_SIZE
        val rms = sqrt(sumSq / FRAME_SIZE)

        var crossings = 0
        var prevNegative = samples[offset] - mean < 0
        for (i in 1 until FRAME_SIZE) {
            val negative = samples[offset + i] - mean < 0
            if (negative != prevNegative) crossings++
            prevNegative = negative
        }
        val zcr = crossings.toDouble() / (FRAME_SIZE - 1)

        for (i in 0 until FFT_SIZE) {
            re[i] = if (i < FRAME_SIZE) (samples[offset + i] - mean) * hann[i] else 0.0
            im[i] = 0.0
        }
        Fft.transform(re, im)
        for (k in power.indices) power[k] = re[k] * re[k] + im[k] * im[k]

        var total = 0.0
        var logSum = 0.0
        var top = lo
        for (k in lo..hi) {
            total += power[k]
            logSum += ln(power[k] + EPS)
            if (power[k] > power[top]) top = k
        }
        val bins = hi - lo + 1
        val flatness = exp(logSum / bins) / (total / bins + EPS)

        // Second-strongest peak, away from the first one's main lobe.
        var second = -1
        for (k in lo..hi) {
            if (Math.abs(k - top) <= 3) continue
            if (second < 0 || power[k] > power[second]) second = k
        }
        val peakEnergy = lobeEnergy(top, -1) + if (second >= 0) lobeEnergy(second, top) else 0.0
        val peakiness = if (total > EPS) (peakEnergy / total).coerceIn(0.0, 1.0) else 0.0

        return FrameFeatures(rms, zcr, flatness.coerceIn(0.0, 1.0), peakiness, top)
    }

    /** Energy in [center] +/- 2 bins (the Hann main lobe), skipping bins near [exclude]. */
    private fun lobeEnergy(center: Int, exclude: Int): Double {
        var e = 0.0
        for (k in maxOf(lo, center - 2)..minOf(hi, center + 2)) {
            if (exclude >= 0 && Math.abs(k - exclude) <= 2) continue
            e += power[k]
        }
        return e
    }
}
