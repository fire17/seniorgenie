package org.seniorgenie.app.live

/*
 * Frozen raw-capture coordination contract: omer2-lab/notes/own-integration-charter.md,
 * "Fixed raw callback interface" and "Frozen capture rules after review pass1".
 * These values describe capture mechanics only. They never claim speech, music, a person,
 * two-sided call audio, or that any model heard anything.
 */

/** Capture formats and the charter's exact sample-cursor time formula. */
object CaptureFormat {
    const val RATE_48K = 48_000
    const val RATE_16K = 16_000

    /** Opened in this order, as in the original CallREC recorder. */
    val RATES: List<Int> = listOf(RATE_48K, RATE_16K)

    /** A frame holds at most 100 ms of mono samples. */
    fun maxSamples(sampleRateHz: Int): Int = sampleRateHz / 10

    /**
     * `originNanos + sampleCursor * 1_000_000_000 / sampleRateHz`, floor-exact, without Long
     * overflow for long calls.
     */
    fun sampleTimeNanos(originNanos: Long, sampleCursor: Long, sampleRateHz: Int): Long {
        require(sampleCursor >= 0) { "Negative sample cursor" }
        require(sampleRateHz > 0) { "Invalid sample rate" }
        val whole = sampleCursor / sampleRateHz
        val rest = sampleCursor % sampleRateHz
        return originNanos + whole * NANOS_PER_SECOND + rest * NANOS_PER_SECOND / sampleRateHz
    }

    private const val NANOS_PER_SECOND = 1_000_000_000L
}

/**
 * One owned block of mono signed 16-bit PCM (host order; encoders write little-endian).
 *
 * [firstSampleTimeNanos] is Android elapsedRealtimeNanos of the FIRST sample, derived from the
 * reader's monotonic sample cursor, never delivery, network or model time. [captureGeneration] is
 * unique within [callSessionId] and increases on every start; [sequence] restarts at 0 per
 * generation and increases only for delivered frames. Consumers must reject the wrong call,
 * the wrong generation, or a non-increasing sequence.
 *
 * Deliberately a regular class: identity equality, and PCM never appears in [toString].
 * The engine hands over a fresh array per frame and never touches it again.
 */
class CaptureFrame(
    val callSessionId: Long,
    val captureGeneration: Long,
    val sequence: Long,
    val firstSampleTimeNanos: Long,
    val sampleRateHz: Int,
    val sourceId: Int,
    val pcm16: ShortArray,
    val discontinuity: Boolean = false,
) {
    init {
        require(sequence >= 0) { "Negative frame sequence" }
        require(firstSampleTimeNanos >= 0) { "Negative frame time" }
        require(sampleRateHz in CaptureFormat.RATES) { "Unsupported capture sample rate" }
        require(pcm16.size in 1..CaptureFormat.maxSamples(sampleRateHz)) { "Frame must hold 1 sample to 100 ms" }
    }

    /** Duration of [pcm16] by the same floor-exact formula as [firstSampleTimeNanos]. */
    val durationNanos: Long get() = CaptureFormat.sampleTimeNanos(0L, pcm16.size.toLong(), sampleRateHz)

    override fun toString(): String =
        "CaptureFrame(callSessionId=$callSessionId, captureGeneration=$captureGeneration, sequence=$sequence, " +
            "firstSampleTimeNanos=$firstSampleTimeNanos, sampleRateHz=$sampleRateHz, sourceId=$sourceId, " +
            "samples=${pcm16.size}, discontinuity=$discontinuity)"
}

enum class CaptureState { STARTING, CAPTURING, NO_SIGNAL, SILENCED, ERROR, STOPPED }

/** Typed failures only: no identifiers, content or exception messages. Caller stop is STOPPED, not a problem. */
enum class CaptureProblem { PERMISSION_DENIED, NO_SOURCE, READ_FAILED, NO_PROGRESS }

/**
 * NO_SIGNAL and SILENCED are capture states only (quiet samples / Android client silencing),
 * never music, silence-on-the-line or no-person claims.
 */
data class CaptureStatus(
    val callSessionId: Long,
    val captureGeneration: Long,
    val state: CaptureState,
    val sourceId: Int? = null,
    val sampleRateHz: Int? = null,
    val problem: CaptureProblem? = null,
) {
    init {
        require((state == CaptureState.ERROR) == (problem != null)) { "Exactly ERROR carries one typed problem" }
    }
}
