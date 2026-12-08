package org.seniorgenie.app.live

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.os.Build
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/*
 * Raw-capture engine adapted from the original CallREC recorder:
 *   callrec/android/app/src/main/java/com/fire17/callrec/Recorder.kt
 *   SHA256 be1704aeb6e7a370768fc4cad2424aab191a1c0d10de18d4399421cc337d846b
 * Reused mechanism: AudioRecord open at 48 kHz then 16 kHz mono PCM16, buffer bytes max(minimum * 4,
 * sampleRateHz), setPrivacySensitive(false) so sources share the mic, STATE_INITIALIZED/RECORDSTATE_RECORDING
 * checks (lines 162-192); read loop of 100 ms blocks with one peak per block (lines 44-66); stop() unblocks
 * a pending read and release() follows (lines 71-77); open every source at once, score after 20 s, keep the
 * winner and close the rest, falling back to the loudest when every track is dead (lines 104-131).
 * Deliberately omitted: Prefs/remembered winner, temp/recording files, Dsp, AAC/MediaMuxer, audio effects,
 * LiveSession/cloud/keys/STT, logging. Unlike the original, frames are emitted immediately from a
 * provisional source (no 20 s blackout) and the winner is never replayed from time zero.
 *
 * Contract: omer2-lab/notes/own-integration-charter.md "Fixed raw callback interface" and "Frozen capture
 * rules after review pass1". The engine never starts network, storage, playback or phone actions.
 * It claims nothing about speech, music, persons, two-sided call audio or model hearing.
 */

/** Injectable timing and thresholds; defaults are the charter values. */
internal class CaptureConfig(
    val repickMillis: Long = 20_000L,
    val noSignalMillis: Long = 3_000L,
    val noProgressMillis: Long = 2_000L,
    val queueCapacity: Int = 8,
    val tickMillis: Long = 100L,
    val zeroReadBackoffMillis: Long = 20L,
    /** The original default preference when no winner is remembered (`prefs.bestSource ?: Src.VR`). */
    val preferredSource: Int = Src.VR,
) {
    init {
        require(repickMillis > 0 && noSignalMillis > 0 && noProgressMillis > 0) { "Windows must be positive" }
        require(queueCapacity > 0 && tickMillis > 0 && zeroReadBackoffMillis > 0) { "Limits must be positive" }
    }
}

/** One opened source. Implementations must make [stop] safe from any thread and unblock a pending [read]. */
internal interface CaptureReader {
    val sourceId: Int
    val sampleRateHz: Int

    /** Monotonic elapsedRealtimeNanos captured before recording started, i.e. before the first read. */
    val originNanos: Long

    /** Blocking read: positive sample count, 0 for no data, negative for failure. */
    fun read(buffer: ShortArray, offset: Int, size: Int): Int

    /** Android's ongoing client-silenced flag for this recorder, or null when unknown. */
    fun isClientSilenced(): Boolean?

    fun stop()

    /** Called once, by the reader's own thread, after its loop has exited. */
    fun release()
}

internal sealed class OpenResult {
    class Opened(val reader: CaptureReader) : OpenResult()
    object PermissionDenied : OpenResult()
    object Unavailable : OpenResult()
}

internal interface CaptureSourceFactory {
    fun hasPermission(): Boolean
    fun unprocessedSupported(): Boolean
    fun open(sourceId: Int): OpenResult
}

internal interface CaptureRuntime {
    fun nowNanos(): Long
    fun startThread(name: String, body: () -> Unit)
    fun sleepMillis(millis: Long)
}

internal object AndroidCaptureRuntime : CaptureRuntime {
    override fun nowNanos(): Long = SystemClock.elapsedRealtimeNanos()

    override fun startThread(name: String, body: () -> Unit) {
        Thread({ body() }, name).apply { isDaemon = true }.start()
    }

    override fun sleepMillis(millis: Long) = Thread.sleep(millis)
}

/**
 * One raw-capture owner for one call session ([callSessionId] = CallSession.monitorSessionId read on main
 * when the caller starts; the caller must not start for a null/ended session).
 *
 * [start] returns immediately with the new generation (or the live one) and opens sources asynchronously;
 * it never means hardware is ready. [stop] revokes the live generation and unblocks/releases every source
 * on other threads, without joins. Listener calls arrive serially on one capture-dispatch worker, never
 * the main thread; the listener must not block.
 */
class CallRecCapture internal constructor(
    val callSessionId: Long,
    private val listener: Listener,
    private val sources: CaptureSourceFactory,
    private val runtime: CaptureRuntime,
    private val config: CaptureConfig,
) {
    interface Listener {
        fun onFrame(frame: CaptureFrame)
        fun onStatus(status: CaptureStatus)
    }

    constructor(context: Context, callSessionId: Long, listener: Listener) : this(
        callSessionId, listener,
        AudioRecordSourceFactory(context.applicationContext) { SystemClock.elapsedRealtimeNanos() },
        AndroidCaptureRuntime, CaptureConfig(),
    )

    private val lock = ReentrantLock()
    private val wake = lock.newCondition()
    private val core = CaptureCore(callSessionId, config) { GENERATIONS.incrementAndGet() }
    private val readers = HashMap<Long, HashMap<Int, CaptureReader>>()
    private var dispatching = false

    fun start(): Long {
        var newDispatcher = false
        val started = locked {
            this.start(runtime.nowNanos()).also {
                if (it.isNew && !dispatching) {
                    dispatching = true
                    newDispatcher = true
                }
            }
        }
        if (newDispatcher) runtime.startThread("capture-dispatch") { dispatch() }
        if (started.isNew) {
            val generation = started.generation
            runtime.startThread("capture-open-$generation") { openSources(generation) }
            runtime.startThread("capture-watch-$generation") { watch(generation) }
        }
        return started.generation
    }

    fun stop() {
        locked { this.stop() }
    }

    // Parameters are named `gen` so they never shadow CaptureCore.generation inside `locked` blocks.
    private fun openSources(gen: Long) {
        if (!safely { sources.hasPermission() }) {
            locked { openingFinished(gen, permissionDenied = true) }
            return
        }
        var denied = false
        for (sourceId in Src.all(safely { sources.unprocessedSupported() })) {
            if (!locked { isCurrent(gen) }) return
            val result = try {
                sources.open(sourceId)
            } catch (_: SecurityException) {
                OpenResult.PermissionDenied
            } catch (_: Exception) {
                OpenResult.Unavailable
            }
            when (result) {
                is OpenResult.PermissionDenied -> denied = true
                is OpenResult.Unavailable -> Unit
                is OpenResult.Opened -> {
                    val reader = result.reader
                    val accepted = locked {
                        val ok = opened(gen, reader.sourceId, reader.sampleRateHz, reader.originNanos,
                            runtime.nowNanos())
                        if (ok) readers.getOrPut(gen) { HashMap() }.put(reader.sourceId, reader)
                        ok
                    }
                    if (accepted) {
                        runtime.startThread("capture-read-${reader.sourceId}-$gen") { readLoop(gen, reader) }
                    } else {
                        quietly { reader.stop() }
                        quietly { reader.release() }
                    }
                }
            }
        }
        locked { openingFinished(gen, denied) }
    }

    private fun readLoop(gen: Long, reader: CaptureReader) {
        val buffer = ShortArray(CaptureFormat.maxSamples(reader.sampleRateHz))
        try {
            while (true) {
                val role = locked { role(gen, reader.sourceId) }
                if (role == CaptureCore.Role.NONE) break
                val count = try {
                    reader.read(buffer, 0, buffer.size)
                } catch (_: Exception) {
                    -1
                }
                val now = runtime.nowNanos()
                if (count == 0) {
                    // No tight loop; zero progress is judged by the NO_PROGRESS watchdog.
                    runtime.sleepMillis(config.zeroReadBackoffMillis)
                    continue
                }
                val silenced = if (count > 0) {
                    try { reader.isClientSilenced() } catch (_: Exception) { null }
                } else null
                val keep = locked {
                    if (count < 0) { readFailed(gen, reader.sourceId); false }
                    else samples(gen, reader.sourceId, buffer, count, now, silenced)
                }
                if (!keep) break
            }
        } finally {
            quietly { reader.stop() }
            quietly { reader.release() }
            lock.withLock { readers[gen]?.remove(reader.sourceId) }
        }
    }

    private fun watch(gen: Long) {
        while (true) {
            runtime.sleepMillis(config.tickMillis)
            val alive = locked {
                tick(gen, runtime.nowNanos())
                isCurrent(gen)
            }
            if (!alive) return
        }
    }

    private fun dispatch() {
        while (true) {
            lock.lock()
            try {
                var event = core.takeEvent()
                while (event == null) {
                    if (!core.live) {
                        dispatching = false
                        return
                    }
                    wake.await()
                    event = core.takeEvent()
                }
                // The brief, nonblocking listener invocation shares the ownership lock: stop cannot
                // revoke an event between dequeue and callback. The listener may re-enter start/stop.
                try {
                    when (event) {
                        is CaptureCore.Event.Frame -> listener.onFrame(event.frame)
                        is CaptureCore.Event.Status -> listener.onStatus(event.status)
                    }
                } catch (_: Exception) {
                    // A failing listener must not stop capture ownership or terminal delivery.
                }
            } finally {
                lock.unlock()
            }
        }
    }

    /** Runs [block] on the core under the lock, wakes the dispatcher, then unblocks released readers off-lock. */
    private fun <T> locked(block: CaptureCore.() -> T): T {
        var released: List<CaptureReader> = emptyList()
        val result = lock.withLock {
            val value = core.block()
            released = core.drainReleases().mapNotNull { readers[it.generation]?.remove(it.sourceId) }
            readers.values.removeAll { it.isEmpty() }
            wake.signalAll()
            value
        }
        if (released.isNotEmpty()) {
            runtime.startThread("capture-release") { released.forEach { reader -> quietly { reader.stop() } } }
        }
        return result
    }

    private inline fun quietly(block: () -> Unit) {
        try { block() } catch (_: Exception) { }
    }

    private inline fun safely(block: () -> Boolean): Boolean =
        try { block() } catch (_: Exception) { false }

    companion object {
        // No per-call map/state leak; also prevents collisions if a caller replaces an engine in one call.
        private val GENERATIONS = AtomicLong(0L)
    }
}

/**
 * Deterministic, single-threaded capture state. [CallRecCapture] serialises every call under one lock.
 * Kept free of threads, clocks and Android so every rule is unit-testable.
 */
internal class CaptureCore(
    private val callSessionId: Long,
    private val config: CaptureConfig,
    private val allocateGeneration: (() -> Long)? = null,
) {

    sealed class Event {
        abstract val generation: Long

        class Frame(val frame: CaptureFrame) : Event() {
            override val generation: Long get() = frame.captureGeneration
        }

        class Status(val status: CaptureStatus) : Event() {
            override val generation: Long get() = status.captureGeneration
        }
    }

    data class Release(val generation: Long, val sourceId: Int)
    data class Started(val generation: Long, val isNew: Boolean)
    enum class Role { NONE, CANDIDATE, EMITTER }

    private class Candidate(
        val sourceId: Int,
        val sampleRateHz: Int,
        val order: Int,
        val originNanos: Long,
        openedAtNanos: Long,
        scoreCapacity: Int,
    ) {
        var cursor = 0L
        var lastProgressNanos = openedAtNanos
        var hasRead = false
        var usable = true
        val peaks = IntArray(scoreCapacity)
        var peakCount = 0
        private val blockSize = CaptureFormat.maxSamples(sampleRateHz)
        private var blockPeak = 0
        private var blockFill = 0

        /** One peak per full 100 ms block, as the original Track.loop; bounded to the scoring window. */
        fun observe(pcm: ShortArray, count: Int) {
            for (i in 0 until count) {
                val v = pcm[i].toInt()
                val a = if (v < 0) -v else v
                if (a > blockPeak) blockPeak = a
                if (++blockFill == blockSize) {
                    if (peakCount < peaks.size) peaks[peakCount++] = blockPeak
                    blockPeak = 0
                    blockFill = 0
                }
            }
        }

        fun score() = Scorer.score(sourceId, peaks, peakCount)
        fun loudest() = (0 until peakCount).maxOfOrNull { peaks[it] } ?: 0
    }

    var generation = 0L
        private set
    var live = false
        private set

    /** Frames dropped by the full queue in the current generation; drops never consume sequence numbers. */
    var droppedFrames = 0L
        private set

    private val scoreCapacity = maxOf(1L, (config.repickMillis + 99) / 100).toInt()
    private var startNanos = 0L
    private val candidates = ArrayList<Candidate>()
    private var emitter: Candidate? = null
        set(value) {
            field = value
            if (value != null) lastEmitter = value
        }

    /** The most recent emitter, so a terminal status still names the source that ended. */
    private var lastEmitter: Candidate? = null
    private var openingDone = false
    private var repicked = false
    private var lastProblem: CaptureProblem? = null
    private var nextSequence = 0L
    private var delivered = false
    private var lastSourceId = 0
    private var lastRateHz = 0
    private var lastEndNanos = 0L
    private var pendingDiscontinuity = false
    private var dropBeforeNextDelivery = false
    private var observed = false
    private var observedSourceId = 0
    private var observedRateHz = 0
    private var observedEndNanos = 0L
    private var quietStartNanos: Long? = null
    private var lastStatus: CaptureStatus? = null
    private val queue = ArrayDeque<Event>()
    private var queuedFrames = 0
    private val releases = ArrayList<Release>()

    fun start(nowNanos: Long): Started {
        if (live) return Started(generation, false)
        val next = allocateGeneration?.invoke() ?: Math.addExact(generation, 1L)
        check(next > generation) { "Capture generation exhausted" }
        generation = next
        live = true
        startNanos = nowNanos
        candidates.clear()
        emitter = null
        lastEmitter = null
        openingDone = false
        repicked = false
        lastProblem = null
        nextSequence = 0L
        delivered = false
        observed = false
        pendingDiscontinuity = generation > 1L // restart after an earlier generation
        dropBeforeNextDelivery = false
        quietStartNanos = null
        lastStatus = null
        droppedFrames = 0L
        status(CaptureState.STARTING, null, null)
        return Started(generation, true)
    }

    /** Caller stop: STOPPED with no problem. Null (and no emission) when nothing is live. */
    fun stop(): Long? {
        if (!live) return null
        terminal(CaptureState.STOPPED, null)
        return generation
    }

    fun isCurrent(generation: Long) = live && generation == this.generation

    fun role(generation: Long, sourceId: Int): Role {
        val c = usable(generation, sourceId) ?: return Role.NONE
        return if (c === emitter) Role.EMITTER else Role.CANDIDATE
    }

    /** Registers an opened source. False means the caller must release it (stale, duplicate, late). */
    fun opened(generation: Long, sourceId: Int, sampleRateHz: Int, originNanos: Long, nowNanos: Long): Boolean {
        if (!isCurrent(generation) || originNanos < 0 || sampleRateHz !in CaptureFormat.RATES) return false
        val order = SOURCE_ORDER.indexOf(sourceId)
        if (order < 0 || candidates.any { it.sourceId == sourceId }) return false
        if (repicked && emitter != null) return false
        val candidate = Candidate(sourceId, sampleRateHz, order, originNanos, nowNanos, scoreCapacity)
        val at = candidates.indexOfFirst { it.order > order }
        candidates.add(if (at < 0) candidates.size else at, candidate)
        if (emitter == null) {
            emitter = candidate
            quietStartNanos = null
        }
        return true
    }

    fun openingFinished(generation: Long, permissionDenied: Boolean) {
        if (!isCurrent(generation)) return
        openingDone = true
        if (candidates.none { it.usable }) {
            terminal(CaptureState.ERROR, lastProblem
                ?: if (permissionDenied) CaptureProblem.PERMISSION_DENIED else CaptureProblem.NO_SOURCE)
        }
    }

    /** A positive read. Returns false when the reader should stop (not owned, or failed). */
    fun samples(
        generation: Long, sourceId: Int, buffer: ShortArray, count: Int, nowNanos: Long, silenced: Boolean?,
    ): Boolean {
        val c = usable(generation, sourceId) ?: return false
        if (count <= 0 || count > buffer.size || count > CaptureFormat.maxSamples(c.sampleRateHz)) {
            fail(c, CaptureProblem.READ_FAILED)
            return false
        }
        if (nowNanos - c.lastProgressNanos >= config.noProgressMillis * NANOS_PER_MILLI) {
            fail(c, CaptureProblem.NO_PROGRESS)
            return false // a late positive read cannot erase a completed no-progress interval
        }
        val firstSampleTimeNanos = CaptureFormat.sampleTimeNanos(c.originNanos, c.cursor, c.sampleRateHz)
        val durationNanos = CaptureFormat.sampleTimeNanos(0L, count.toLong(), c.sampleRateHz)
        val inputGap = nowNanos < c.lastProgressNanos ||
            (c.hasRead && nowNanos - c.lastProgressNanos - durationNanos > durationNanos / 2)
        c.cursor += count
        c.lastProgressNanos = nowNanos
        c.hasRead = true
        if (!repicked) c.observe(buffer, count)
        if (c === emitter) {
            if (inputGap) {
                pendingDiscontinuity = true
                quietStartNanos = null
            }
            emit(c, buffer, count, firstSampleTimeNanos, silenced)
        }
        return true
    }

    fun readFailed(generation: Long, sourceId: Int) {
        usable(generation, sourceId)?.let { fail(it, CaptureProblem.READ_FAILED) }
    }

    fun tick(generation: Long, nowNanos: Long) {
        if (!isCurrent(generation)) return
        val limit = config.noProgressMillis * NANOS_PER_MILLI
        if (emitter == null && !openingDone && nowNanos - startNanos >= limit) {
            terminal(CaptureState.ERROR, lastProblem ?: CaptureProblem.NO_PROGRESS)
            return // also bounds an opener stuck before producing any source
        }
        for (c in candidates.toList()) {
            if (c.usable && nowNanos - c.lastProgressNanos >= limit) {
                fail(c, CaptureProblem.NO_PROGRESS)
                if (!live) return
            }
        }
        if (!repicked && nowNanos - startNanos >= config.repickMillis * NANOS_PER_MILLI) repick()
    }

    fun takeEvent(): Event? {
        val event = queue.removeFirstOrNull() ?: return null
        if (event !is Event.Frame) return event
        queuedFrames--
        val f = event.frame
        // Sequence is assigned ONLY at delivery, never consumed by queue drops or revoked frames.
        val delivered = CaptureFrame(f.callSessionId, f.captureGeneration, nextSequence++,
            f.firstSampleTimeNanos, f.sampleRateHz, f.sourceId, f.pcm16,
            f.discontinuity || dropBeforeNextDelivery)
        dropBeforeNextDelivery = false
        return Event.Frame(delivered)
    }

    fun drainReleases(): List<Release> {
        val out = releases.toList()
        releases.clear()
        return out
    }

    private fun usable(generation: Long, sourceId: Int): Candidate? =
        if (isCurrent(generation)) candidates.firstOrNull { it.sourceId == sourceId && it.usable } else null

    private fun emit(c: Candidate, buffer: ShortArray, count: Int, firstSampleTimeNanos: Long, silenced: Boolean?) {
        val pcm = buffer.copyOf(count)
        val durationNanos = CaptureFormat.sampleTimeNanos(0L, count.toLong(), c.sampleRateHz)
        val endNanos = firstSampleTimeNanos + durationNanos
        // Source continuity (what the reader produced) drives NO_SIGNAL; delivery continuity drives the flag.
        if (observed && breaks(c, firstSampleTimeNanos, durationNanos, observedSourceId, observedRateHz, observedEndNanos)) {
            quietStartNanos = null
        }
        observed = true
        observedSourceId = c.sourceId
        observedRateHz = c.sampleRateHz
        observedEndNanos = endNanos
        val discontinuity = pendingDiscontinuity ||
            (delivered && breaks(c, firstSampleTimeNanos, durationNanos, lastSourceId, lastRateHz, lastEndNanos))
        var peak = 0
        for (s in pcm) {
            val v = s.toInt()
            val a = if (v < 0) -v else v
            if (a > peak) peak = a
        }
        if (silenced != false) {
            quietStartNanos = null // silenced/unknown intervals cannot establish non-silenced NO_SIGNAL
        } else if (peak < Scorer.DEAD_MAX) {
            if (quietStartNanos == null) quietStartNanos = firstSampleTimeNanos
        } else {
            quietStartNanos = null
        }
        val quietSince = quietStartNanos
        val state = when {
            silenced == true -> CaptureState.SILENCED
            quietSince != null && endNanos - quietSince >= config.noSignalMillis * NANOS_PER_MILLI -> CaptureState.NO_SIGNAL
            else -> CaptureState.CAPTURING
        }
        status(state, c.sourceId, c.sampleRateHz)
        if (queuedFrames >= config.queueCapacity) {
            droppedFrames++ // drop the newest; the next delivered frame is marked
            pendingDiscontinuity = true
            dropBeforeNextDelivery = true
            return
        }
        queue.addLast(Event.Frame(CaptureFrame(callSessionId, generation, 0L, firstSampleTimeNanos,
            c.sampleRateHz, c.sourceId, pcm, discontinuity)))
        queuedFrames++
        pendingDiscontinuity = false
        delivered = true
        lastSourceId = c.sourceId
        lastRateHz = c.sampleRateHz
        lastEndNanos = endNanos
    }

    /** Source/rate switch, or a gap/overlap/non-monotonic step beyond half a frame duration. */
    private fun breaks(
        c: Candidate, firstSampleTimeNanos: Long, durationNanos: Long, sourceId: Int, rateHz: Int, endNanos: Long,
    ): Boolean = c.sourceId != sourceId || c.sampleRateHz != rateHz ||
        Math.abs(firstSampleTimeNanos - endNanos) > durationNanos / 2

    private fun fail(c: Candidate, problem: CaptureProblem) {
        c.usable = false
        releases += Release(generation, c.sourceId)
        if (c !== emitter) return
        pendingDiscontinuity = true
        quietStartNanos = null
        val next = candidates.firstOrNull { it.usable } // original order: candidates stay sorted
        emitter = next
        if (next == null) {
            lastProblem = problem
            if (openingDone || problem == CaptureProblem.NO_PROGRESS) terminal(CaptureState.ERROR, problem)
        }
    }

    private fun repick() {
        repicked = true
        val open = candidates.filter { it.usable }
        if (open.isEmpty()) return
        val winner = if (open.size < 2) {
            open.first()
        } else {
            val best = Scorer.pick(open.map { it.score() }, config.preferredSource)?.source
            open.firstOrNull { it.sourceId == best } ?: open.maxByOrNull { it.loudest() }!!
        }
        if (winner !== emitter) {
            emitter = winner
            pendingDiscontinuity = true
            quietStartNanos = null
        }
        for (c in open) {
            if (c !== winner) {
                c.usable = false
                releases += Release(generation, c.sourceId)
            }
        }
    }

    private fun terminal(state: CaptureState, problem: CaptureProblem?) {
        val last = emitter ?: lastEmitter
        for (c in candidates) {
            if (c.usable) {
                c.usable = false
                releases += Release(generation, c.sourceId)
            }
        }
        emitter = null
        live = false
        // Discard revoked frames, but preserve already-accepted statuses in order (rule 7).
        // The live/generation guards reject all newly arriving callbacks after this terminal.
        queue.removeAll { it is Event.Frame && it.generation == generation }
        queuedFrames = queue.count { it is Event.Frame }
        val done = CaptureStatus(callSessionId, generation, state, last?.sourceId, last?.sampleRateHz, problem)
        lastStatus = done
        queue.addLast(Event.Status(done))
    }

    private fun status(state: CaptureState, sourceId: Int?, sampleRateHz: Int?) {
        val next = CaptureStatus(callSessionId, generation, state, sourceId, sampleRateHz)
        if (next == lastStatus) return
        lastStatus = next
        // At most the latest nonterminal status is coalesced; frames are never reordered.
        val tail = queue.lastOrNull()
        if (tail is Event.Status && tail.generation == generation && tail.status.state !in TERMINAL) {
            queue.removeAt(queue.lastIndex)
        }
        queue.addLast(Event.Status(next))
    }

    companion object {
        private const val NANOS_PER_MILLI = 1_000_000L
        private val SOURCE_ORDER = Src.all(unprocessed = true)
        private val TERMINAL = setOf(CaptureState.STOPPED, CaptureState.ERROR)
    }
}

/** Android AudioRecord sources (original Recorder.open/unprocessed, lines 162-196). */
internal class AudioRecordSourceFactory(
    private val context: Context,
    private val clock: () -> Long,
) : CaptureSourceFactory {

    override fun hasPermission(): Boolean =
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    override fun unprocessedSupported(): Boolean = try {
        context.getSystemService(AudioManager::class.java)
            ?.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
    } catch (_: Exception) {
        false
    }

    @SuppressLint("MissingPermission")
    override fun open(sourceId: Int): OpenResult {
        for (rate in CaptureFormat.RATES) {
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (min <= 0) continue
            val format = AudioFormat.Builder().setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
            val record: AudioRecord? = try {
                val builder = AudioRecord.Builder().setAudioSource(sourceId).setAudioFormat(format)
                    .setBufferSizeInBytes(maxOf(min * 4, rate))
                // Not privacy-sensitive: lets the sources share the mic instead of silencing each other.
                if (Build.VERSION.SDK_INT >= 30) builder.setPrivacySensitive(false)
                builder.build()
            } catch (_: SecurityException) {
                return OpenResult.PermissionDenied
            } catch (_: Exception) {
                null
            }
            if (record == null) continue
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                continue
            }
            val origin = clock() // captured before recording starts, so before the first read
            try {
                record.startRecording()
                check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "not recording" }
            } catch (_: SecurityException) {
                try { record.release() } catch (_: Exception) { }
                return OpenResult.PermissionDenied
            } catch (_: Exception) {
                try { record.release() } catch (_: Exception) { }
                return OpenResult.Unavailable // the original also gives up on this source here
            }
            return OpenResult.Opened(AudioRecordReader(sourceId, rate, origin, record))
        }
        return OpenResult.Unavailable
    }

    private class AudioRecordReader(
        override val sourceId: Int,
        override val sampleRateHz: Int,
        override val originNanos: Long,
        private val record: AudioRecord,
    ) : CaptureReader {
        override fun read(buffer: ShortArray, offset: Int, size: Int): Int = record.read(buffer, offset, size)

        override fun isClientSilenced(): Boolean? = record.activeRecordingConfiguration?.isClientSilenced

        override fun stop() {
            try { record.stop() } catch (_: Exception) { }
        }

        override fun release() {
            try { record.release() } catch (_: Exception) { }
        }
    }
}
