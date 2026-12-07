package org.seniorgenie.app.human.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/** What a window (about 1 s) of hold audio sounds like. */
enum class SoundClass {
    /** Nothing, or only very faint noise. */
    SILENCE,

    /** Sustained non-speech sound: hold music, steady noise. */
    MUSIC,

    /** Syllable-like energy changes with pauses: a person, or a recorded voice. */
    SPEECH,

    /** Narrowband, stable pitch: DTMF, beeps, ringback. */
    TONE,
}

/** Thresholds. Defaults were tuned on synthetic signals only; real phones need tuning. */
data class ClassifierConfig(
    /** A window whose loud frames are below this level is SILENCE. */
    val silenceDb: Double = -50.0,
    /** Frames this far below the window's loud level count as pauses. */
    val pauseBelowPeakDb: Double = 20.0,
    /** Frames within this distance of the loud level count as active. */
    val activeBelowPeakDb: Double = 15.0,
    /** A frame is narrowband when its two peaks hold at least this share of the energy. */
    val narrowPeakiness: Double = 0.85,
    /** TONE needs at least this share of narrowband active frames ... */
    val toneFraction: Double = 0.8,
    /** ... and no more than this many distinct pitches (DTMF has two). */
    val maxTonePitches: Int = 2,
    /** SPEECH needs this much 3-8 Hz energy modulation (RMS, in dB) ... */
    val speechModulationDb: Double = 4.0,
    /** ... plus either this share of pause frames ... */
    val speechPauseFraction: Double = 0.1,
    /** ... or this much zero-crossing-rate spread (voiced vs. unvoiced sounds). */
    val speechZcrStd: Double = 0.05,
)

/** Summary numbers for one window; exposed for tests and tuning. */
data class WindowStats(
    val loudDb: Double,
    val pauseFraction: Double,
    val narrowFraction: Double,
    val pitchClusters: Int,
    val zcrStd: Double,
    val modulationDb: Double,
)

/** Rule-based classifier over a window of consecutive frames. Pure Kotlin, no ML. */
class SoundClassifier(val config: ClassifierConfig = ClassifierConfig()) {

    companion object {
        /** 32 frames of 30 ms = 0.96 s per window. */
        const val FRAMES_PER_WINDOW = 32
        const val WINDOW_SECONDS = FRAMES_PER_WINDOW * FrameAnalyzer.FRAME_SECONDS
        private const val MOD_LOW_HZ = 3.0
        private const val MOD_HIGH_HZ = 8.0
    }

    fun classify(frames: List<FrameFeatures>): SoundClass = classify(stats(frames))

    fun classify(s: WindowStats): SoundClass = when {
        s.loudDb < config.silenceDb -> SoundClass.SILENCE
        s.narrowFraction >= config.toneFraction && s.pitchClusters <= config.maxTonePitches -> SoundClass.TONE
        s.modulationDb >= config.speechModulationDb &&
            (s.pauseFraction >= config.speechPauseFraction || s.zcrStd >= config.speechZcrStd) -> SoundClass.SPEECH
        else -> SoundClass.MUSIC
    }

    fun stats(frames: List<FrameFeatures>): WindowStats {
        require(frames.isNotEmpty()) { "No frames" }
        val n = frames.size
        val db = DoubleArray(n) { frames[it].rmsDb }
        val sorted = db.sorted()
        val loud = sorted[((n - 1) * 0.9).toInt()]

        val active = frames.filterIndexed { i, _ -> db[i] >= loud - config.activeBelowPeakDb && db[i] >= config.silenceDb }
        val pauses = db.count { it < loud - config.pauseBelowPeakDb || it < config.silenceDb }

        val narrow = active.filter { it.peakiness >= config.narrowPeakiness }
        val narrowFraction = if (active.isEmpty()) 0.0 else narrow.size.toDouble() / active.size

        return WindowStats(
            loudDb = loud,
            pauseFraction = pauses.toDouble() / n,
            narrowFraction = narrowFraction,
            pitchClusters = clusters(narrow.map { it.peakBin }),
            zcrStd = std(active.map { it.zcr }),
            modulationDb = syllabicModulation(db, max(config.silenceDb - 10.0, loud - 40.0)),
        )
    }

    /** Number of groups of peak bins, where neighbouring bins (+/- 1) belong to one group. */
    private fun clusters(bins: List<Int>): Int {
        val distinct = bins.distinct().sorted()
        if (distinct.isEmpty()) return 0
        return 1 + distinct.zipWithNext().count { (a, b) -> b - a > 1 }
    }

    private fun std(values: List<Double>): Double {
        if (values.size < 2) return 0.0
        val mean = values.average()
        return sqrt(values.sumOf { (it - mean) * (it - mean) } / values.size)
    }

    /**
     * RMS (in dB) of the 3-8 Hz part of the level envelope: the syllable rate
     * of speech. Levels are clamped at [floorDb] so digital silence does not dominate.
     */
    private fun syllabicModulation(db: DoubleArray, floorDb: Double): Double {
        val n = db.size
        val env = DoubleArray(n) { max(db[it], floorDb) }
        val mean = env.average()
        for (i in env.indices) env[i] -= mean
        val duration = n * FrameAnalyzer.FRAME_SECONDS
        var power = 0.0
        for (k in 1 until n / 2) {
            val hz = k / duration
            if (hz < MOD_LOW_HZ || hz > MOD_HIGH_HZ) continue
            var re = 0.0
            var im = 0.0
            for (i in 0 until n) {
                val a = 2.0 * PI * k * i / n
                re += env[i] * cos(a)
                im -= env[i] * sin(a)
            }
            power += 2.0 * (re * re + im * im)
        }
        return sqrt(power) / n
    }
}
