package org.seniorgenie.app.live

import kotlin.math.log10

/*
 * Source choice adapted from the original CallREC app:
 *   callrec/android/app/src/main/java/com/fire17/callrec/SourcePick.kt
 *   SHA256 e3251c164c2300dffd5fdc4fd28a618c229980826893280df8d60b1bdbf8d613
 * Copied: Src ids and default order (lines 5-15), TrackScore (line 40), Scorer.score/pick (lines 50-76),
 * with unchanged arithmetic. Omitted on purpose: on-screen/Hebrew names, the remembered-winner order
 * (it needs CallREC Prefs storage) and Plan B rotation. A score is a possible speaker-leak proxy,
 * never evidence of a two-party call, a far-end voice or a person.
 */

/** Audio-source ids (the MediaRecorder.AudioSource values, inlined so this file stays JVM-testable). */
object Src {
    const val MIC = 1
    const val VOICE_CALL = 4
    const val CAMCORDER = 5
    const val VR = 6
    const val COMM = 7
    const val UNPROCESSED = 9

    /** Every source capture tries, in default order (UNPROCESSED only where the phone reports support). */
    fun all(unprocessed: Boolean) = listOfNotNull(VR, MIC, COMM, CAMCORDER, VOICE_CALL, if (unprocessed) UNPROCESSED else null)
}

data class TrackScore(val source: Int, val score: Double, val active: Double, val levelDb: Double, val dead: Boolean)

/**
 * Scores one track from its amplitude envelope (one peak per 100 ms block, 0..32767).
 * - active: share of the timeline that stands ~10 dB above the track's own noise floor.
 * - level: loudness of the active parts (quiet-but-clean beats almost-inaudible).
 * - clipping is penalised hard; an all-zero / near-zero track is dead (silenced by the OS).
 */
object Scorer {
    private const val CLIP = 32_000
    const val DEAD_MAX = 30
    private const val MIN_THR = 300

    fun score(source: Int, amps: IntArray, n: Int = amps.size): TrackScore {
        if (n <= 0) return TrackScore(source, -1.0, 0.0, -90.0, true)
        val sorted = amps.copyOf(n).also { it.sort() }
        if (sorted[n - 1] < DEAD_MAX) return TrackScore(source, -1.0, 0.0, -90.0, true)
        val thr = maxOf(sorted[n / 5] * 3, MIN_THR)
        var act = 0; var clip = 0; var sumDb = 0.0
        for (i in 0 until n) {
            val a = amps[i]
            if (a > thr) { act++; sumDb += 20 * log10(a / 32_767.0) }
            if (a >= CLIP) clip++
        }
        val active = act.toDouble() / n
        val level = if (act > 0) sumDb / act else -90.0
        val levelPts = ((level + 50) / 40).coerceIn(0.0, 1.0) * 20      // -50 dBFS → 0 … -10 dBFS → 20
        val s = active * 100 + levelPts - clip.toDouble() / n * 300
        return TrackScore(source, s, active, level, false)
    }

    /** Best live track; the preferred source gets a small tie-break bonus. Null if every track is dead. */
    fun pick(scores: List<TrackScore>, preferred: Int? = null): TrackScore? =
        scores.filter { !it.dead }.maxByOrNull { it.score + if (it.source == preferred) 2.0 else 0.0 }
}
