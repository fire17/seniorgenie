package org.seniorgenie.app.human.audio

import java.util.Locale
import kotlin.math.log10
import kotlin.math.roundToInt

/** Level helpers for the diagnostic meter. Pure Kotlin, no android imports. */
object MicLevels {

    /**
     * True when a chunk carries no sound at all: every sample is 0 (or within
     * +/- [maxAbs]). An empty chunk counts as silence. A real microphone always
     * has some noise, so this means the system handed the app a muted stream.
     */
    fun isDigitalSilence(samples: ShortArray, count: Int = samples.size, maxAbs: Int = 0): Boolean {
        require(count in 0..samples.size) { "Bad count" }
        for (i in 0 until count) {
            val v = samples[i].toInt()
            if (v > maxAbs || v < -maxAbs) return false
        }
        return true
    }

    /** Sum of squares of samples scaled to -1..1. */
    fun sumOfSquares(samples: ShortArray, count: Int = samples.size): Double {
        var s = 0.0
        for (i in 0 until count) {
            val x = samples[i] / 32768.0
            s += x * x
        }
        return s
    }

    /** RMS level in dB relative to full scale; negative infinity for digital silence. */
    fun dbfs(sumSq: Double, count: Int): Double =
        if (count <= 0 || sumSq <= 0.0) Double.NEGATIVE_INFINITY else 10.0 * log10(sumSq / count)

    fun rmsDbfs(samples: ShortArray, count: Int = samples.size): Double = dbfs(sumOfSquares(samples, count), count)

    /** "-42.3 dBFS", or "-inf dBFS" for digital silence. */
    fun format(db: Double): String =
        if (db == Double.NEGATIVE_INFINITY || db.isNaN()) "-inf dBFS" else String.format(Locale.US, "%.1f dBFS", db)

    /** Maps [floorDb]..0 dBFS to 0..100 for a simple bar. */
    fun barPercent(db: Double, floorDb: Double = -90.0): Int {
        if (db.isNaN() || db <= floorDb) return 0
        if (db >= 0.0) return 100
        return ((db - floorDb) / -floorDb * 100.0).roundToInt().coerceIn(0, 100)
    }
}

/**
 * Notices when the microphone keeps returning digital silence (all samples
 * zero) for longer than [seconds]. Feed every chunk that was read.
 */
class DigitalSilenceWatch(sampleRate: Int, seconds: Double = 3.0) {

    enum class Event { NONE, SILENT, SOUND_BACK }

    private val limit = (sampleRate * seconds).toLong()
    private var run = 0L

    /** True after [Event.SILENT] was returned and before [Event.SOUND_BACK]. */
    var silent = false
        private set

    fun feed(samples: ShortArray, count: Int = samples.size): Event {
        if (MicLevels.isDigitalSilence(samples, count)) {
            run += count
            if (!silent && run > limit) {
                silent = true
                return Event.SILENT
            }
            return Event.NONE
        }
        run = 0
        if (silent) {
            silent = false
            return Event.SOUND_BACK
        }
        return Event.NONE
    }
}

/** Result of opening one audio source and reading about 1 s from it. */
class SourceProbe<R>(
    /** The open recorder, or null when it could not be opened or read. */
    val handle: R?,
    /** Why it failed, when [handle] is null. */
    val failure: String? = null,
    /** True when everything read was digital silence. */
    val silent: Boolean = false,
)

class SourceChoice<R>(val name: String, val handle: R, val silent: Boolean)

/**
 * Tries audio sources in order and keeps the first that is not digital
 * silence. If every source that opened was silent, keeps the first of those
 * (marked silent) so the meter still shows what happens. Returns null when
 * nothing opened or [shouldStop] said so. Every handle not returned is released.
 */
object MicSourcePicker {

    fun <R> pick(
        candidates: List<String>,
        probe: (String) -> SourceProbe<R>,
        release: (R) -> Unit,
        report: (String) -> Unit = {},
        shouldStop: () -> Boolean = { false },
    ): SourceChoice<R>? {
        var fallback: SourceChoice<R>? = null
        for (name in candidates) {
            if (shouldStop()) break
            val p = probe(name)
            val h = p.handle
            if (h == null) {
                report("$name: ${p.failure ?: "failed"}")
                continue
            }
            if (!p.silent) {
                fallback?.let { release(it.handle) }
                report("$name: sound OK")
                return SourceChoice(name, h, silent = false)
            }
            report("$name: digital silence")
            if (fallback == null) fallback = SourceChoice(name, h, silent = true) else release(h)
        }
        if (shouldStop()) {
            fallback?.let { release(it.handle) }
            return null
        }
        return fallback
    }
}
