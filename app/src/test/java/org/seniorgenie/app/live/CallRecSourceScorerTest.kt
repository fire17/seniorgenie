package org.seniorgenie.app.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Golden cases HAND-DERIVED from the original formula, not produced by running this port:
 *   callrec/android/app/src/main/java/com/fire17/callrec/SourcePick.kt
 *   SHA256 e3251c164c2300dffd5fdc4fd28a618c229980826893280df8d60b1bdbf8d613
 *   Src.all lines 14-15; Scorer constants lines 51-53; score lines 55-71; pick lines 73-75.
 * Each expected value below shows its arithmetic from those lines.
 */
class CallRecSourceScorerTest {

    private val eps = 1e-3

    private fun assertScore(expected: TrackScore, actual: TrackScore) {
        assertEquals(expected.source, actual.source)
        assertEquals(expected.score, actual.score, eps)
        assertEquals(expected.active, actual.active, eps)
        assertEquals(expected.levelDb, actual.levelDb, eps)
        assertEquals(expected.dead, actual.dead)
    }

    @Test
    fun sourceIdsAndDefaultOrderMatchOriginal() {
        // Lines 7-12: MIC=1, VOICE_CALL=4, CAMCORDER=5, VR=6, COMM=7, UNPROCESSED=9; line 15 order.
        assertEquals(listOf(6, 1, 7, 5, 4), Src.all(unprocessed = false))
        assertEquals(listOf(6, 1, 7, 5, 4, 9), Src.all(unprocessed = true))
        assertEquals(30, Scorer.DEAD_MAX) // line 52
    }

    @Test
    fun emptyAndNearZeroTracksAreDead() {
        // Line 56: n <= 0 -> (-1, 0, -90, dead).
        assertScore(TrackScore(Src.VR, -1.0, 0.0, -90.0, true), Scorer.score(Src.VR, IntArray(0)))
        // Line 58: largest of [0, 29, 10] is 29 < DEAD_MAX 30 -> dead.
        assertScore(TrackScore(Src.MIC, -1.0, 0.0, -90.0, true), Scorer.score(Src.MIC, intArrayOf(0, 29, 10)))
        // Line 55/57: only the first n entries count: [29, 29] of [29, 29, 5000] -> dead.
        assertScore(TrackScore(Src.MIC, -1.0, 0.0, -90.0, true), Scorer.score(Src.MIC, intArrayOf(29, 29, 5000), 2))
    }

    @Test
    fun activeShareAndLevelFromOriginalFormula() {
        // [100, 100, 100, 100, 3277], n = 5. Line 59: sorted[5/5 = 1] = 100, 100*3 = 300, max(300, MIN_THR 300) = 300.
        // Lines 61-64: only 3277 > 300 -> act = 1; 3277/32767 = 0.10000916, log10 = -0.99996024, * 20 = -19.99920 dB.
        // Line 66: active = 1/5 = 0.2. Line 67: level = -19.99920.
        // Line 68: ((-19.99920 + 50) / 40) = 0.750020 -> * 20 = 15.00040. Line 69: 0.2*100 + 15.00040 - 0 = 35.00040.
        assertScore(TrackScore(Src.COMM, 35.0004, 0.2, -19.9992, false),
            Scorer.score(Src.COMM, intArrayOf(100, 100, 100, 100, 3277)))
    }

    @Test
    fun clippingIsPenalisedAndNoiseFloorRaisesThreshold() {
        // Five 32767 peaks. Line 59: thr = max(32767*3, 300) = 98301, nothing above it -> act 0, level -90.
        // Line 68: (-90+50)/40 = -1 -> coerced 0 -> 0 points. Line 64: all 5 >= CLIP 32000 -> -5/5*300 = -300.
        assertScore(TrackScore(Src.VR, -300.0, 0.0, -90.0, false), Scorer.score(Src.VR, IntArray(5) { 32_767 }))
        // Eight 1000 + two 32767, n = 10. Line 59: sorted[2] = 1000 -> thr = 3000.
        // Two peaks above: 20*log10(32767/32767) = 0 each -> level 0, levelPts = (50/40 -> 1) * 20 = 20.
        // active = 0.2 -> 20; clipped 2/10*300 = 60. Score = 20 + 20 - 60 = -20.
        val amps = intArrayOf(1000, 1000, 1000, 1000, 1000, 1000, 1000, 1000, 32_767, 32_767)
        assertScore(TrackScore(Src.MIC, -20.0, 0.2, 0.0, false), Scorer.score(Src.MIC, amps))
    }

    @Test
    fun pickSkipsDeadAndAppliesPreferredBonus() {
        val dead = TrackScore(Src.VR, -1.0, 0.0, -90.0, true)
        val a = TrackScore(Src.MIC, 10.0, 0.1, -30.0, false)
        val b = TrackScore(Src.COMM, 11.0, 0.1, -30.0, false)
        // Line 75: dead filtered; MIC 10 + 2 (preferred) = 12 > COMM 11.
        assertEquals(Src.MIC, Scorer.pick(listOf(dead, a, b), preferred = Src.MIC)?.source)
        // Without preference COMM 11 > MIC 10.
        assertEquals(Src.COMM, Scorer.pick(listOf(dead, a, b))?.source)
        // A preferred dead track never wins; equal scores keep the first (maxByOrNull).
        assertEquals(Src.MIC, Scorer.pick(listOf(dead, a, a.copy(source = Src.CAMCORDER)), preferred = Src.VR)?.source)
        // Line 73 doc: null when every track is dead.
        assertNull(Scorer.pick(listOf(dead, dead.copy(source = Src.MIC))))
    }
}
