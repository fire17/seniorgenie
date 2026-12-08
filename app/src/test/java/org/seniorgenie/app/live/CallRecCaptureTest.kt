package org.seniorgenie.app.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Pure JVM fakes only: no AudioRecord, microphone, network, storage or device. */
class CallRecCaptureTest {

    private val ms = 1_000_000L
    private val call = 42L

    // ------------------------------------------------------------ deterministic core ----

    private fun core(capacity: Int = 8) = CaptureCore(call, CaptureConfig(queueCapacity = capacity))

    private fun CaptureCore.drain(): List<CaptureCore.Event> = generateSequence { takeEvent() }.toList()
    private fun List<CaptureCore.Event>.frames() = filterIsInstance<CaptureCore.Event.Frame>().map { it.frame }
    private fun List<CaptureCore.Event>.statuses() = filterIsInstance<CaptureCore.Event.Status>().map { it.status }

    private fun block(rate: Int, value: Int = 1000) = ShortArray(rate / 10) { value.toShort() }

    /** Feeds one full 100 ms block at time [nowMs]. */
    private fun CaptureCore.feed(gen: Long, src: Int, nowMs: Long, value: Int = 1000, rate: Int = 16_000,
                                 silenced: Boolean? = false): Boolean {
        val pcm = block(rate, value)
        return samples(gen, src, pcm, pcm.size, nowMs * ms, silenced)
    }

    @Test
    fun startIsIdempotentWhileLiveAndEveryRestartGetsAGreaterGeneration() {
        val c = core()
        assertEquals(CaptureCore.Started(1, true), c.start(0))
        assertEquals(listOf(CaptureState.STARTING), c.drain().statuses().map { it.state })
        assertEquals(CaptureCore.Started(1, false), c.start(5 * ms))
        assertTrue(c.drain().isEmpty())
        assertEquals(1L, c.stop())
        val stopped = c.drain().statuses().single()
        assertEquals(CaptureStatus(call, 1, CaptureState.STOPPED), stopped)
        assertNull(stopped.problem)
        assertNull(c.stop())
        assertTrue(c.drain().isEmpty())
        assertEquals(CaptureCore.Started(2, true), c.start(10 * ms))
        assertEquals(CaptureStatus(call, 2, CaptureState.STARTING), c.drain().statuses().single())
    }

    @Test
    fun revokedGenerationCallbacksAreSuppressed() {
        val c = core()
        c.start(0)
        assertTrue(c.opened(1, Src.VR, 16_000, 0, 0))
        c.openingFinished(1, false)
        c.stop()
        c.drain()
        assertFalse(c.opened(1, Src.MIC, 16_000, 0, 0))
        assertFalse(c.feed(1, Src.VR, 1))
        c.readFailed(1, Src.VR)
        c.tick(1, 60_000 * ms)
        c.openingFinished(1, true)
        assertEquals(CaptureCore.Role.NONE, c.role(1, Src.VR))
        assertTrue(c.drain().isEmpty())
        c.start(100 * ms)
        c.drain()
        assertFalse(c.opened(1, Src.VR, 16_000, 0, 0))
        assertFalse(c.feed(1, Src.VR, 101))
        assertTrue(c.drain().isEmpty())
    }

    @Test
    fun stopReleasesEveryOpenCandidateAndDropsUndeliveredFrames() {
        val c = core()
        c.start(0)
        c.opened(1, Src.VR, 16_000, 0, 0)
        c.opened(1, Src.MIC, 16_000, 0, 0)
        c.feed(1, Src.VR, 0)
        c.drainReleases()
        c.stop()
        assertEquals(setOf(CaptureCore.Release(1, Src.VR), CaptureCore.Release(1, Src.MIC)), c.drainReleases().toSet())
        val events = c.drain()
        assertTrue(events.frames().isEmpty())
        assertEquals(CaptureState.STOPPED, events.last().let { (it as CaptureCore.Event.Status).status.state })
    }

    @Test
    fun typedTerminalErrorsAreDistinctAndOnlyOnce() {
        fun terminal(setup: CaptureCore.() -> Unit): CaptureStatus {
            val c = core()
            c.start(0)
            c.setup()
            val statuses = c.drain().statuses()
            val done = statuses.last()
            assertEquals(1, statuses.count { it.state == CaptureState.ERROR || it.state == CaptureState.STOPPED })
            assertNull(c.stop()) // stop after ERROR emits nothing
            assertTrue(c.drain().isEmpty())
            return done
        }
        assertEquals(CaptureProblem.PERMISSION_DENIED, terminal { openingFinished(1, true) }.problem)
        assertEquals(CaptureProblem.NO_SOURCE, terminal { openingFinished(1, false) }.problem)
        val failed = terminal {
            opened(1, Src.VR, 48_000, 0, 0)
            openingFinished(1, false)
            readFailed(1, Src.VR)
            readFailed(1, Src.VR)
        }
        assertEquals(CaptureStatus(call, 1, CaptureState.ERROR, Src.VR, 48_000, CaptureProblem.READ_FAILED), failed)
        val oversized = terminal {
            opened(1, Src.VR, 16_000, 0, 0)
            openingFinished(1, false)
            val tooMany = ShortArray(2_000)
            samples(1, Src.VR, tooMany, tooMany.size, 0, false)
        }
        assertEquals(CaptureProblem.READ_FAILED, oversized.problem)
    }

    @Test
    fun noProgressIsTerminalAfterTheIntervalIncludingAnOpeningOrBlockedReader() {
        val c = core()
        c.start(0)
        c.opened(1, Src.VR, 16_000, 0, 0)
        c.openingFinished(1, false)
        c.feed(1, Src.VR, 500)
        c.drain()
        c.tick(1, 2_499 * ms)
        assertTrue(c.drain().isEmpty())
        c.tick(1, 2_500 * ms)
        assertEquals(CaptureProblem.NO_PROGRESS, c.drain().statuses().single().problem)

        val pending = core()
        pending.start(0)
        pending.opened(1, Src.VR, 16_000, 0, 0)
        pending.tick(1, 2_000 * ms)
        val pendingStatuses = pending.drain().statuses()
        assertEquals(listOf(CaptureState.STARTING, CaptureState.ERROR), pendingStatuses.map { it.state })
        assertEquals(CaptureProblem.NO_PROGRESS, pendingStatuses.last().problem)
        pending.openingFinished(1, false)
        assertTrue(pending.drain().isEmpty())

        val opening = core() // factory has not even returned an opened source
        opening.start(0)
        opening.tick(1, 2_000 * ms)
        val openingStatuses = opening.drain().statuses()
        assertEquals(listOf(CaptureState.STARTING, CaptureState.ERROR), openingStatuses.map { it.state })
        assertEquals(CaptureProblem.NO_PROGRESS, openingStatuses.last().problem)
        assertFalse(opening.opened(1, Src.VR, 16_000, 0, 2_001 * ms)) // late open must be released
    }

    @Test
    fun noSignalAfterThreeContinuousQuietSecondsAndSilencedWinsRegardlessOfEnergy() {
        val c = core(capacity = 1_000)
        c.start(0)
        c.opened(1, Src.VR, 16_000, 0, 0)
        c.drain()
        val states = mutableListOf<CaptureState>()
        for (i in 0 until 30) {
            c.feed(1, Src.VR, i.toLong() * 100, value = 29) // below DEAD_MAX 30
            states += c.drain().statuses().map { it.state }
        }
        // Frame 29 ends at 3,000 ms of quiet samples.
        assertEquals(listOf(CaptureState.CAPTURING, CaptureState.NO_SIGNAL), states)
        c.feed(1, Src.VR, 3_000, value = 30)
        assertEquals(listOf(CaptureState.CAPTURING), c.drain().statuses().map { it.state })
        c.feed(1, Src.VR, 3_100, value = 30_000, silenced = true)
        assertEquals(listOf(CaptureState.SILENCED), c.drain().statuses().map { it.state })
        c.feed(1, Src.VR, 3_200, value = 0, silenced = true)
        assertTrue(c.drain().statuses().isEmpty()) // unchanged SILENCED is not re-emitted
        c.feed(1, Src.VR, 3_300, value = 0, silenced = null)
        assertEquals(listOf(CaptureState.CAPTURING), c.drain().statuses().map { it.state })
        val last = c.drain()
        assertTrue(last.isEmpty())
    }

    @Test
    fun timestampsFollowTheSampleCursorFormulaNotDeliveryTime() {
        // origin + cursor * 1e9 / rate, hand values.
        assertEquals(1_000L, CaptureFormat.sampleTimeNanos(1_000, 0, 48_000))
        assertEquals(1_000L + 20_833L, CaptureFormat.sampleTimeNanos(1_000, 1, 48_000)) // 1e9/48000 = 20833.33
        assertEquals(100_000_000L, CaptureFormat.sampleTimeNanos(0, 1_600, 16_000))
        val yearOfSamples = 48_000L * 31_536_000L
        assertEquals(31_536_000L * 1_000_000_000L, CaptureFormat.sampleTimeNanos(0, yearOfSamples, 48_000))

        val c = core()
        c.start(0)
        c.opened(1, Src.VR, 16_000, 7_000, 0)
        c.drain()
        val partial = ShortArray(800) { 500 }
        c.samples(1, Src.VR, partial, partial.size, 900 * ms, false) // buffered delivery, not the origin
        c.feed(1, Src.VR, 950)
        val frames = c.drain().frames()
        assertEquals(listOf(0L, 1L), frames.map { it.sequence })
        assertEquals(listOf(7_000L, 7_000L + 50_000_000L), frames.map { it.firstSampleTimeNanos })
        assertEquals(listOf(false, false), frames.map { it.discontinuity })
        assertEquals(listOf(800, 1_600), frames.map { it.pcm16.size })
        assertTrue(frames.all { it.callSessionId == call && it.captureGeneration == 1L && it.sampleRateHz == 16_000 })
    }

    @Test
    fun fullQueueDropsNewestWithoutConsumingSequenceAndMarksNextDelivery() {
        val c = core(capacity = 8)
        c.start(0)
        c.opened(1, Src.VR, 16_000, 0, 0)
        c.drain()
        repeat(10) { c.feed(1, Src.VR, it.toLong() * 100) }
        assertEquals(2L, c.droppedFrames)
        val first = c.drain().frames()
        assertEquals((0L..7L).toList(), first.map { it.sequence })
        assertTrue(first.first().discontinuity) // next DELIVERY after any drop is explicitly marked
        assertTrue(first.drop(1).none { it.discontinuity })
        c.feed(1, Src.VR, 1_000)
        c.feed(1, Src.VR, 1_100)
        val next = c.drain().frames()
        assertEquals(listOf(8L, 9L), next.map { it.sequence })
        assertEquals(listOf(true, false), next.map { it.discontinuity })
        assertEquals(1_000 * ms, next[0].firstSampleTimeNanos) // the cursor still advanced over dropped samples
    }

    @Test
    fun provisionalEmitterThenRepickAtTwentySecondsSwitchesWithDiscontinuityAndReleasesLosers() {
        val c = core(capacity = 1_000)
        c.start(0)
        assertTrue(c.opened(1, Src.VR, 16_000, 0, 0))
        assertTrue(c.opened(1, Src.MIC, 16_000, 0, 0))
        assertTrue(c.opened(1, Src.COMM, 16_000, 0, 0))
        assertFalse(c.opened(1, Src.MIC, 16_000, 0, 0)) // duplicate source
        c.openingFinished(1, false)
        assertEquals(CaptureCore.Role.EMITTER, c.role(1, Src.VR))
        assertEquals(CaptureCore.Role.CANDIDATE, c.role(1, Src.MIC))
        for (i in 0 until 200) {
            val t = i.toLong() * 100
            c.feed(1, Src.VR, t, value = 0)                                   // dead track
            c.feed(1, Src.MIC, t, value = if (i % 5 == 4) 3_277 else 100)     // golden score 35.0004
            c.feed(1, Src.COMM, t, value = 100)                               // live, score 0
        }
        val before = c.drain().frames()
        assertEquals(200, before.size)
        assertTrue(before.all { it.sourceId == Src.VR }) // immediate provisional frames, no 20 s blackout
        c.drainReleases()
        c.tick(1, 19_999 * ms)
        assertEquals(CaptureCore.Role.EMITTER, c.role(1, Src.VR))
        c.tick(1, 20_000 * ms)
        assertEquals(CaptureCore.Role.EMITTER, c.role(1, Src.MIC))
        assertEquals(setOf(CaptureCore.Release(1, Src.VR), CaptureCore.Release(1, Src.COMM)), c.drainReleases().toSet())
        assertFalse(c.feed(1, Src.VR, 20_000))
        assertFalse(c.opened(1, Src.CAMCORDER, 16_000, 0, 20_000 * ms)) // late open after re-pick
        assertTrue(c.feed(1, Src.MIC, 20_000))
        assertTrue(c.feed(1, Src.MIC, 20_100))
        val after = c.drain().frames()
        assertEquals(listOf(200L, 201L), after.map { it.sequence })
        assertEquals(listOf(Src.MIC, Src.MIC), after.map { it.sourceId })
        assertEquals(listOf(true, false), after.map { it.discontinuity })
        assertEquals(20_000 * ms, after[0].firstSampleTimeNanos) // no replay from time zero
    }

    @Test
    fun repickKeepsLoudestWhenEveryTrackIsDeadAndKeepsTheOnlySource() {
        val c = CaptureCore(call, CaptureConfig(queueCapacity = 1_000, noProgressMillis = 60_000))
        c.start(0)
        c.opened(1, Src.VR, 16_000, 0, 0)
        c.opened(1, Src.MIC, 16_000, 0, 0)
        // Injected deadline keeps NO_PROGRESS clear; sample timestamps still come from the cursor.
        c.feed(1, Src.VR, 19_900, value = 20)
        c.feed(1, Src.MIC, 19_900, value = 25)
        c.tick(1, 20_000 * ms)
        assertEquals(CaptureCore.Role.EMITTER, c.role(1, Src.MIC))
        assertEquals(CaptureCore.Role.NONE, c.role(1, Src.VR))

        val single = CaptureCore(call, CaptureConfig(noProgressMillis = 60_000))
        single.start(0)
        single.opened(1, Src.COMM, 16_000, 0, 0)
        single.tick(1, 20_000 * ms)
        assertEquals(CaptureCore.Role.EMITTER, single.role(1, Src.COMM))
        assertTrue(single.drainReleases().isEmpty())
    }

    @Test
    fun emitterFailureFailsOverInOriginalOrderThenErrorsWhenNoneRemain() {
        val c = core()
        c.start(0)
        c.opened(1, Src.VR, 48_000, 0, 0)
        c.opened(1, Src.COMM, 16_000, 0, 0)
        c.opened(1, Src.MIC, 16_000, 0, 0)
        c.openingFinished(1, false)
        c.feed(1, Src.VR, 0, rate = 48_000)
        c.drain()
        c.drainReleases()
        c.readFailed(1, Src.VR)
        assertEquals(listOf(CaptureCore.Release(1, Src.VR)), c.drainReleases())
        assertEquals(CaptureCore.Role.EMITTER, c.role(1, Src.MIC)) // MIC precedes COMM in the original order
        c.feed(1, Src.MIC, 100)
        val switched = c.drain()
        assertEquals(listOf(true), switched.frames().map { it.discontinuity })
        assertEquals(listOf(1L), switched.frames().map { it.sequence })
        assertTrue(switched.statuses().none { it.state == CaptureState.ERROR })
        c.tick(1, 2_000 * ms) // COMM never progressed
        assertEquals(CaptureCore.Role.NONE, c.role(1, Src.COMM))
        assertEquals(CaptureCore.Role.EMITTER, c.role(1, Src.MIC))
        assertTrue(c.drain().statuses().none { it.state == CaptureState.ERROR })
        c.readFailed(1, Src.MIC)
        assertEquals(CaptureStatus(call, 1, CaptureState.ERROR, Src.MIC, 16_000, CaptureProblem.READ_FAILED),
            c.drain().statuses().single())
    }

    @Test
    fun emitterFailureDuringOpeningHandsOverToALaterSource() {
        val c = core()
        c.start(0)
        c.opened(1, Src.VR, 16_000, 0, 0)
        c.readFailed(1, Src.VR)
        assertTrue(c.drain().statuses().none { it.state == CaptureState.ERROR })
        assertTrue(c.opened(1, Src.CAMCORDER, 16_000, 0, 0))
        c.openingFinished(1, false)
        c.feed(1, Src.CAMCORDER, 0)
        val events = c.drain()
        assertEquals(listOf(Src.CAMCORDER), events.frames().map { it.sourceId })
        assertEquals(listOf(true), events.frames().map { it.discontinuity })
    }

    @Test
    fun restartMarksFirstFrameDiscontinuousAndRestartsSequence() {
        val c = core()
        c.start(0)
        c.opened(1, Src.VR, 16_000, 0, 0)
        c.feed(1, Src.VR, 0)
        c.feed(1, Src.VR, 100)
        c.stop()
        c.drain()
        c.start(1_000 * ms)
        c.opened(2, Src.VR, 16_000, 1_000 * ms, 1_000 * ms)
        c.feed(2, Src.VR, 1_000)
        c.feed(2, Src.VR, 1_100)
        val frames = c.drain().frames()
        assertEquals(listOf(2L, 2L), frames.map { it.captureGeneration })
        assertEquals(listOf(0L, 1L), frames.map { it.sequence })
        assertEquals(listOf(true, false), frames.map { it.discontinuity })
    }

    @Test
    fun framesOwnCopiedPcmUseIdentityEqualityAndNeverPrintSamples() {
        val c = core()
        c.start(0)
        c.opened(1, Src.VR, 16_000, 0, 0)
        val buffer = ShortArray(1_600) { 12_345 }
        c.samples(1, Src.VR, buffer, 1_000, 0, false)
        buffer.fill(-7)
        c.samples(1, Src.VR, buffer, 1_600, 1, false)
        val (a, b) = c.drain().frames()
        assertEquals(1_000, a.pcm16.size)
        assertTrue(a.pcm16.all { it == 12_345.toShort() })
        assertTrue(a.pcm16 !== b.pcm16 && a.pcm16 !== buffer && b.pcm16 !== buffer)
        val twin = CaptureFrame(a.callSessionId, a.captureGeneration, a.sequence, a.firstSampleTimeNanos,
            a.sampleRateHz, a.sourceId, a.pcm16, a.discontinuity)
        assertNotEquals(a, twin)
        assertFalse(a.toString().contains("12345"))
        assertTrue(a.toString().contains("samples=1000"))
    }

    @Test
    fun gapAndNonmonotonicReadClockMarkDiscontinuityWithoutRetaggingSamples() {
        val c = core()
        c.start(0)
        c.opened(1, Src.VR, 16_000, 0, 0)
        c.feed(1, Src.VR, 100)
        c.feed(1, Src.VR, 200)
        c.feed(1, Src.VR, 500) // expected completion 300; 200 ms gap > half a 100 ms block
        c.feed(1, Src.VR, 450) // nonmonotonic input time is marked, never used as first-sample time
        val frames = c.drain().frames()
        assertEquals(listOf(0L, 100 * ms, 200 * ms, 300 * ms), frames.map { it.firstSampleTimeNanos })
        assertEquals(listOf(false, false, true, true), frames.map { it.discontinuity })
    }

    @Test
    fun failureAfterRepickErrorsBecauseLosersHaveAlreadyBeenReleased() {
        val c = CaptureCore(call, CaptureConfig(repickMillis = 100))
        c.start(0)
        c.opened(1, Src.VR, 16_000, 0, 0)
        c.opened(1, Src.MIC, 16_000, 0, 0)
        c.openingFinished(1, false)
        c.feed(1, Src.VR, 0, value = 29)
        c.feed(1, Src.MIC, 0, value = 25)
        c.tick(1, 100 * ms)
        assertEquals(listOf(CaptureCore.Release(1, Src.MIC)), c.drainReleases())
        c.drain()
        c.readFailed(1, Src.VR)
        assertEquals(CaptureProblem.READ_FAILED, c.drain().statuses().single().problem)
    }

    @Test
    fun contractTypesRejectInvalidShapes() {
        fun rejects(block: () -> Unit) {
            var rejected = false
            try { block() } catch (_: IllegalArgumentException) { rejected = true }
            assertTrue(rejected)
        }
        rejects { CaptureFrame(1, 1, 0, 0, 44_100, Src.VR, ShortArray(10)) }
        rejects { CaptureFrame(1, 1, 0, 0, 16_000, Src.VR, ShortArray(1_601)) }
        rejects { CaptureFrame(1, 1, 0, 0, 16_000, Src.VR, ShortArray(0)) }
        rejects { CaptureFrame(1, 1, -1, 0, 16_000, Src.VR, ShortArray(1)) }
        rejects { CaptureStatus(1, 1, CaptureState.ERROR) }
        rejects { CaptureStatus(1, 1, CaptureState.STOPPED, problem = CaptureProblem.READ_FAILED) }
        assertEquals(100_000_000L, CaptureFrame(1, 1, 0, 0, 48_000, Src.VR, ShortArray(4_800)).durationNanos)
    }

    @Test
    fun statusCoalescesOnlyTheLatestNonterminalAndTerminalIsLast() {
        val c = core()
        c.start(0)
        c.opened(1, Src.VR, 16_000, 0, 0)
        c.feed(1, Src.VR, 0, silenced = true)   // undelivered STARTING tail is coalesced into SILENCED
        c.feed(1, Src.VR, 100, silenced = false) // CAPTURING queues behind the frame: frames never reorder
        val live = c.drain()
        assertEquals(listOf(CaptureState.SILENCED, CaptureState.CAPTURING), live.statuses().map { it.state })
        assertEquals(2, live.frames().size)
        c.feed(1, Src.VR, 200, silenced = true)
        c.stop()                                   // undelivered frame discarded; terminal always last
        val end = c.drain()
        assertEquals(listOf(CaptureState.SILENCED, CaptureState.STOPPED), end.statuses().map { it.state }) // accepted status retained
        assertTrue(end.frames().isEmpty())
        assertTrue(end.last() is CaptureCore.Event.Status)
    }

    @Test
    fun stopAndErrorPreserveAcceptedStatusesDropQueuedFramesAndRejectEveryLaterCallback() {
        for (problem in listOf<CaptureProblem?>(null, CaptureProblem.READ_FAILED)) {
            val c = core()
            c.start(0)
            c.opened(1, Src.VR, 16_000, 0, 0)
            c.openingFinished(1, false)
            c.feed(1, Src.VR, 0, silenced = true)
            c.feed(1, Src.VR, 100, silenced = false)
            // Neither status/frame pair has been delivered. Existing latest-tail coalescing replaced
            // STARTING with SILENCED, but the intervening frame preserves both accepted statuses.
            if (problem == null) c.stop() else c.readFailed(1, Src.VR)
            val events = c.drain()
            val terminalState = if (problem == null) CaptureState.STOPPED else CaptureState.ERROR
            assertEquals(listOf(CaptureState.SILENCED, CaptureState.CAPTURING, terminalState),
                events.statuses().map { it.state })
            assertTrue(events.frames().isEmpty())
            assertEquals(problem, events.statuses().last().problem)
            assertEquals(1, events.statuses().count { it.state == CaptureState.STOPPED || it.state == CaptureState.ERROR })
            assertEquals(terminalState, (events.last() as CaptureCore.Event.Status).status.state)

            // Terminal status is exactly once and last for this generation. New source callbacks,
            // duplicate stop/error and late opener/watchdog callbacks cannot add anything afterward.
            assertNull(c.stop())
            c.readFailed(1, Src.VR)
            c.openingFinished(1, true)
            c.tick(1, 60_000 * ms)
            assertFalse(c.feed(1, Src.VR, 101))
            assertFalse(c.opened(1, Src.MIC, 16_000, 0, 101 * ms))
            assertTrue(c.drain().isEmpty())
        }
    }

    // ------------------------------------------------------------ threaded wrapper with fakes ----

    private class FakeReader(
        override val sourceId: Int,
        override val sampleRateHz: Int,
        private val throwOnRead: Boolean = false,
    ) : CaptureReader {
        override val originNanos = 0L
        val script = LinkedBlockingQueue<ShortArray>()
        @Volatile var stopped = false
        val released = CountDownLatch(1)
        val releaseCount = AtomicInteger()
        val readers = Collections.synchronizedSet(HashSet<String>())

        override fun read(buffer: ShortArray, offset: Int, size: Int): Int {
            readers += Thread.currentThread().name
            if (stopped) return 0
            if (throwOnRead) throw java.io.IOException("synthetic read failure")
            val next = script.poll(10, TimeUnit.MILLISECONDS) ?: return 0
            if (next.isEmpty()) return -1
            next.copyInto(buffer, offset)
            return next.size
        }

        override fun isClientSilenced(): Boolean? = null
        override fun stop() { stopped = true }
        override fun release() { releaseCount.incrementAndGet(); released.countDown() }
    }

    private class FakeSources(
        val permission: Boolean = true,
        val readers: Map<Int, FakeReader> = emptyMap(),
        val throwOn: Int? = null,
    ) : CaptureSourceFactory {
        val opens = Collections.synchronizedList(ArrayList<Int>())
        override fun hasPermission() = permission
        override fun unprocessedSupported() = false
        override fun open(sourceId: Int): OpenResult {
            opens += sourceId
            if (sourceId == throwOn) throw SecurityException("denied")
            return readers[sourceId]?.let { OpenResult.Opened(it) } ?: OpenResult.Unavailable
        }
    }

    private class FakeRuntime : CaptureRuntime {
        val clock = AtomicLong(0)
        val backoffs = AtomicInteger()
        override fun nowNanos() = clock.get()
        override fun startThread(name: String, body: () -> Unit) {
            Thread({ body() }, name).apply { isDaemon = true }.start()
        }
        override fun sleepMillis(millis: Long) {
            if (millis == 20L) backoffs.incrementAndGet()
            Thread.sleep(minOf(millis, 2))
        }
    }

    private class Recorder(expectedFrames: Int = 0, terminals: Int = 1) : CallRecCapture.Listener {
        val events = Collections.synchronizedList(ArrayList<Any>())
        val threads = Collections.synchronizedSet(HashSet<String>())
        val terminal = CountDownLatch(terminals)
        val frames = CountDownLatch(expectedFrames)
        val inside = AtomicInteger()
        val overlap = AtomicInteger()

        private fun enter() { if (inside.incrementAndGet() > 1) overlap.incrementAndGet(); threads += Thread.currentThread().name }
        override fun onFrame(frame: CaptureFrame) { enter(); events += frame; frames.countDown(); inside.decrementAndGet() }
        override fun onStatus(status: CaptureStatus) {
            enter(); events += status
            if (status.state == CaptureState.STOPPED || status.state == CaptureState.ERROR) terminal.countDown()
            inside.decrementAndGet()
        }
        fun statuses() = synchronized(events) { events.filterIsInstance<CaptureStatus>() }
        fun frameList() = synchronized(events) { events.filterIsInstance<CaptureFrame>() }
    }

    private fun capture(listener: Recorder, sources: FakeSources, runtime: FakeRuntime = FakeRuntime()) =
        CallRecCapture(call, listener, sources, runtime, CaptureConfig())

    @Test
    fun permissionDenialIsAsynchronousTypedAndOffTheCallerThread() {
        val listener = Recorder()
        val engine = capture(listener, FakeSources(permission = false))
        assertTrue(engine.start() > 0L)
        assertTrue(listener.terminal.await(5, TimeUnit.SECONDS))
        assertEquals(CaptureState.ERROR, listener.statuses().last().state) // terminal follows any accepted STARTING status
        assertEquals(CaptureProblem.PERMISSION_DENIED, listener.statuses().last().problem)
        assertEquals(setOf("capture-dispatch"), listener.threads)
        assertFalse(listener.threads.contains(Thread.currentThread().name))
    }

    @Test
    fun securityExceptionWhileOpeningIsPermissionDeniedAndNoSourceIsDistinct() {
        val denied = Recorder()
        capture(denied, FakeSources(throwOn = Src.VR)).start()
        assertTrue(denied.terminal.await(5, TimeUnit.SECONDS))
        assertEquals(CaptureProblem.PERMISSION_DENIED, denied.statuses().last().problem)

        val none = Recorder()
        val sources = FakeSources()
        capture(none, sources).start()
        assertTrue(none.terminal.await(5, TimeUnit.SECONDS))
        assertEquals(CaptureProblem.NO_SOURCE, none.statuses().last().problem)
        assertEquals(Src.all(unprocessed = false), sources.opens.toList()) // original order, each once
    }

    @Test
    fun framesFlowSeriallyAndStopUnblocksAndReleasesWithoutJoining() {
        val vr = FakeReader(Src.VR, 16_000)
        val mic = FakeReader(Src.MIC, 16_000)
        repeat(3) { vr.script.put(ShortArray(1_600) { 700 }) }
        val listener = Recorder(expectedFrames = 3)
        val sources = FakeSources(readers = mapOf(Src.VR to vr, Src.MIC to mic))
        val engine = capture(listener, sources)
        val generation = engine.start()
        assertEquals(generation, engine.start()) // duplicate start opens nothing
        assertTrue(listener.frames.await(5, TimeUnit.SECONDS))
        val opened = System.nanoTime() + 5_000 * ms // let the opener try every source before stopping
        while (sources.opens.size < Src.all(unprocessed = false).size && System.nanoTime() < opened) Thread.sleep(2)
        Thread.sleep(20)
        val t0 = System.nanoTime()
        engine.stop()
        engine.stop()
        assertTrue(System.nanoTime() - t0 < 1_000 * ms) // no join on the caller thread
        assertTrue(listener.terminal.await(5, TimeUnit.SECONDS))
        assertTrue(vr.released.await(5, TimeUnit.SECONDS))
        assertTrue(mic.released.await(5, TimeUnit.SECONDS))
        Thread.sleep(50)
        assertEquals(1, vr.releaseCount.get())
        assertEquals(1, mic.releaseCount.get())
        assertEquals(1, sources.opens.count { it == Src.VR })
        val frames = listener.frameList()
        assertEquals(listOf(0L, 1L, 2L), frames.map { it.sequence })
        assertTrue(frames.all { it.sourceId == Src.VR && it.captureGeneration == generation })
        assertEquals(listOf(0L, 100 * ms, 200 * ms), frames.map { it.firstSampleTimeNanos })
        val statuses = listener.statuses()
        assertEquals(CaptureStatus(call, generation, CaptureState.STOPPED, Src.VR, 16_000), statuses.last())
        assertEquals(1, statuses.count { it.state == CaptureState.STOPPED })
        assertTrue(listener.events.last() is CaptureStatus)
        assertEquals(0, listener.overlap.get())
        assertEquals(setOf("capture-dispatch"), listener.threads)
        assertTrue(vr.readers.none { it == Thread.currentThread().name })
    }

    @Test
    fun zeroReadsBackOffAndInjectedClockTriggersNoProgressAndRelease() {
        val vr = FakeReader(Src.VR, 16_000) // empty script returns zero, never opens hardware
        val listener = Recorder()
        val runtime = FakeRuntime()
        val engine = capture(listener, FakeSources(readers = mapOf(Src.VR to vr)), runtime)
        val generation = engine.start()
        val deadline = System.nanoTime() + 5_000 * ms
        while (runtime.backoffs.get() == 0 && System.nanoTime() < deadline) Thread.sleep(2)
        assertTrue(runtime.backoffs.get() > 0) // reader requested the injectable 20 ms backoff, not a tight loop
        runtime.clock.set(2_000 * ms)
        assertTrue(listener.terminal.await(5, TimeUnit.SECONDS))
        assertEquals(CaptureStatus(call, generation, CaptureState.ERROR, Src.VR, 16_000, CaptureProblem.NO_PROGRESS),
            listener.statuses().last())
        assertTrue(vr.released.await(5, TimeUnit.SECONDS))
        assertEquals(1, vr.releaseCount.get())
        assertTrue(listener.frameList().isEmpty())
        engine.stop()
    }

    @Test
    fun negativeReadOnOnlySourceIsReadFailedAndRestartGetsNextGeneration() {
        val vr = FakeReader(Src.VR, 48_000)
        vr.script.put(ShortArray(0)) // scripted negative read
        val listener = Recorder()
        val engine = capture(listener, FakeSources(readers = mapOf(Src.VR to vr)))
        assertTrue(engine.start() > 0L)
        assertTrue(listener.terminal.await(5, TimeUnit.SECONDS))
        assertEquals(CaptureProblem.READ_FAILED, listener.statuses().last().problem)
        assertTrue(vr.released.await(5, TimeUnit.SECONDS))
        engine.stop() // stop after ERROR emits nothing
        Thread.sleep(50)
        assertEquals(1, listener.statuses().count { it.state == CaptureState.ERROR || it.state == CaptureState.STOPPED })

        val throwing = FakeReader(Src.VR, 16_000, throwOnRead = true)
        val ioFailure = Recorder()
        capture(ioFailure, FakeSources(readers = mapOf(Src.VR to throwing))).start()
        assertTrue(ioFailure.terminal.await(5, TimeUnit.SECONDS))
        assertEquals(CaptureProblem.READ_FAILED, ioFailure.statuses().last().problem)
        assertTrue(throwing.released.await(5, TimeUnit.SECONDS))
        assertFalse(ioFailure.statuses().last().toString().contains("synthetic read failure"))

        val next = Recorder(terminals = 2)
        val again = CallRecCapture(call, next, FakeSources(permission = false), FakeRuntime(), CaptureConfig())
        val firstGeneration = again.start()
        val firstDone = System.nanoTime() + 5_000 * ms
        while (next.statuses().none { it.state == CaptureState.ERROR } && System.nanoTime() < firstDone) Thread.sleep(2)
        assertTrue(next.statuses().any { it.state == CaptureState.ERROR })
        val secondGeneration = again.start() // start after ERROR creates the next generation
        assertTrue(secondGeneration > firstGeneration)
        assertTrue(next.terminal.await(5, TimeUnit.SECONDS))
        val terminals = next.statuses().filter { it.state == CaptureState.ERROR }
        assertEquals(listOf(firstGeneration, secondGeneration), terminals.map { it.captureGeneration })
        assertTrue(terminals.all { it.problem == CaptureProblem.PERMISSION_DENIED })
    }
}
