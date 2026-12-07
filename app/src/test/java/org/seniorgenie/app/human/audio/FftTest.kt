package org.seniorgenie.app.human.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot

class FftTest {

    @Test
    fun cosineLandsInItsBin() {
        val n = 64
        val re = DoubleArray(n) { cos(2 * PI * 5 * it / n) }
        val im = DoubleArray(n)
        Fft.transform(re, im)
        for (k in 0 until n) {
            val expected = if (k == 5 || k == n - 5) n / 2.0 else 0.0
            assertEquals("bin $k", expected, hypot(re[k], im[k]), 1e-9)
        }
    }

    @Test
    fun impulseHasFlatSpectrum() {
        val re = DoubleArray(16).also { it[0] = 1.0 }
        val im = DoubleArray(16)
        Fft.transform(re, im)
        for (k in 0 until 16) assertEquals(1.0, hypot(re[k], im[k]), 1e-12)
    }

    @Test
    fun rejectsSizesThatAreNotPowersOfTwo() {
        assertThrows(IllegalArgumentException::class.java) { Fft.transform(DoubleArray(12), DoubleArray(12)) }
    }
}
