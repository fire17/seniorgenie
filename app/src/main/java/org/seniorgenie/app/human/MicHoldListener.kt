package org.seniorgenie.app.human

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import android.util.Log
import org.seniorgenie.app.human.audio.DigitalSilenceWatch
import org.seniorgenie.app.human.audio.FrameAnalyzer
import org.seniorgenie.app.human.audio.HumanAnswerDetector
import org.seniorgenie.app.human.audio.MicLevels
import org.seniorgenie.app.human.audio.MicSourcePicker
import org.seniorgenie.app.human.audio.SoundClass
import org.seniorgenie.app.human.audio.SourceProbe
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max

/**
 * Listens with the microphone (16 kHz mono) while the call plays on the
 * speaker, and feeds [HumanAnswerDetector]. Android does not let normal apps
 * read call audio, so this is the workaround.
 *
 * Diagnostic build: tries several audio sources and keeps the first one that
 * is not digital silence, and reports every failure, the level meter and a
 * short text log to [monitor] (on the listening thread).
 *
 * Privacy: audio is analysed in small chunks and dropped at once. Nothing is
 * stored or sent anywhere; only levels and class names are reported.
 * Recording stops when [stop] is called.
 *
 * The caller must check that RECORD_AUDIO is granted before [start].
 */
class MicHoldListener(
    private val monitor: Monitor,
    private val unprocessedSupported: Boolean = false,
    /** True when [HoldHelperService] is on: VOICE_RECOGNITION is then allowed during a call. */
    private val helperOn: Boolean = false,
    private val config: HumanAnswerDetector.Config = HumanAnswerDetector.appConfig(),
) : HumanDetector {

    /** One meter update. [soundClass] is null until the first window (about 1 s) is classified. */
    class Reading(val source: String, val soundClass: SoundClass?, val db: Double, val peakDb: Double)

    /** Called on the listening thread. */
    interface Monitor {
        /** A status line for the call screen. [problem] is true for failures. */
        fun onStatus(text: String, problem: Boolean)

        /** About 4 times a second. */
        fun onMeter(reading: Reading)

        /** One classified acoustic window; never proof that a live person answered. */
        fun onSoundClassified(sound: SoundClass) {}

        /** One line for the listening log. */
        fun onLog(line: String)
    }

    @Volatile
    private var thread: Thread? = null

    @SuppressLint("MissingPermission")
    override fun start(listener: HumanDetector.Listener) {
        stop()
        val t = Thread({ listen(listener) }, "hold-listener")
        thread = t
        t.start()
    }

    override fun stop() {
        thread?.interrupt()
        thread = null
    }

    private val clock = SimpleDateFormat("HH:mm:ss", Locale.US)

    private fun stopped() = Thread.currentThread().isInterrupted

    private fun log(source: String, text: String) {
        monitor.onLog("${clock.format(Date())} $source $text")
    }

    private fun problem(source: String, text: String) {
        Log.w(TAG, "$source: $text")
        log(source, text)
        monitor.onStatus("Mic problem ($source): $text", problem = true)
    }

    private fun candidates(): List<String> {
        // With the hold helper on, Android lets VOICE_RECOGNITION hear during a call, so try it first.
        val list = if (helperOn) mutableListOf("VOICE_RECOGNITION", "VOICE_COMMUNICATION", "MIC", "CAMCORDER")
        else mutableListOf("VOICE_COMMUNICATION", "VOICE_RECOGNITION", "MIC", "CAMCORDER")
        if (unprocessedSupported) list += "UNPROCESSED"
        return list
    }

    private fun sourceId(name: String): Int = when (name) {
        "VOICE_COMMUNICATION" -> MediaRecorder.AudioSource.VOICE_COMMUNICATION
        "VOICE_RECOGNITION" -> MediaRecorder.AudioSource.VOICE_RECOGNITION
        "CAMCORDER" -> MediaRecorder.AudioSource.CAMCORDER
        "UNPROCESSED" -> MediaRecorder.AudioSource.UNPROCESSED
        else -> MediaRecorder.AudioSource.MIC
    }

    private fun release(record: AudioRecord) {
        try {
            record.stop()
        } catch (e: IllegalStateException) {
            // Never started.
        }
        record.release()
    }

    /** Opens [name], starts it and reads about 1 s. The returned recorder is still recording. */
    @SuppressLint("MissingPermission")
    private fun probe(name: String, bufferBytes: Int): SourceProbe<AudioRecord> {
        monitor.onStatus("Mic: trying $name...", problem = false)
        val record = try {
            AudioRecord(
                sourceId(name), FrameAnalyzer.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, bufferBytes,
            )
        } catch (e: Exception) {
            return SourceProbe(null, "open failed: ${e.javaClass.simpleName}")
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return SourceProbe(null, "init failed (state ${record.state})")
        }
        try {
            record.startRecording()
        } catch (e: Exception) {
            release(record)
            return SourceProbe(null, "start failed: ${e.javaClass.simpleName}")
        }
        if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            release(record)
            return SourceProbe(null, "did not start recording (state ${record.recordingState})")
        }
        val buffer = ShortArray(FrameAnalyzer.FRAME_SIZE * 4)
        var total = 0
        var reads = 0
        var silent = true
        var sumSq = 0.0
        while (total < FrameAnalyzer.SAMPLE_RATE && !stopped()) {
            val n = record.read(buffer, 0, buffer.size)
            if (n < 0) {
                release(record)
                return SourceProbe(null, "read error $n (${readError(n)})")
            }
            if (++reads > 200) {
                release(record)
                return SourceProbe(null, "no audio data")
            }
            if (!MicLevels.isDigitalSilence(buffer, n)) silent = false
            sumSq += MicLevels.sumOfSquares(buffer, n)
            total += n
        }
        log(name, "probe 1 s: ${MicLevels.format(MicLevels.dbfs(sumSq, total))}" + (if (silent) " (all zero)" else "") +
            silencedText(record))
        return SourceProbe(record, silent = silent)
    }

    @SuppressLint("MissingPermission")
    private fun listen(listener: HumanDetector.Listener) {
        val rate = FrameAnalyzer.SAMPLE_RATE
        val minBuffer = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuffer <= 0) {
            problem("-", "min buffer size error $minBuffer (${readError(minBuffer)}); 16 kHz mono not supported")
            return
        }
        val bufferBytes = maxOf(minBuffer, rate) // at least 0.5 s

        val choice = MicSourcePicker.pick(
            candidates(),
            probe = { probe(it, bufferBytes) },
            release = { release(it) },
            report = { line -> log("probe", line) },
            shouldStop = { stopped() },
        )
        if (choice == null) {
            if (!stopped()) problem("-", "no audio source could be opened")
            return
        }
        val source = choice.name
        val record = choice.handle
        if (choice.silent) {
            problem(source, "mic is returning digital silence on every source")
        } else {
            monitor.onStatus("Mic source: $source (sound OK)", problem = false)
        }
        log(source, "listening (hold helper ${if (helperOn) "ON" else "OFF"})")

        // Window accumulators (one window is about 1 s) and meter accumulators (about 250 ms).
        var lastClass: SoundClass? = null
        var winSumSq = 0.0
        var winCount = 0
        var meterSumSq = 0.0
        var meterCount = 0
        var lastMeter = SystemClock.elapsedRealtime()
        var peak = 0

        val detector = HumanAnswerDetector(config, onWindowClassified = { sound ->
            lastClass = sound
            monitor.onSoundClassified(sound)
            log(source, "$sound ${MicLevels.format(MicLevels.dbfs(winSumSq, winCount))}")
            winSumSq = 0.0
            winCount = 0
        })
        val watch = DigitalSilenceWatch(rate, seconds = 3.0)
        try {
            detector.start { confidence ->
                if (!stopped()) {
                    log(source, "SPEECH HEURISTIC ALERT (unconfirmed; score ${"%.2f".format(Locale.US, confidence)})")
                    listener.onHumanDetected(confidence)
                }
            }
            val buffer = ShortArray(FrameAnalyzer.FRAME_SIZE * 4)
            while (!stopped() && detector.state != HumanAnswerDetector.State.FIRED) {
                val n = record.read(buffer, 0, buffer.size)
                if (n < 0) {
                    problem(source, "read error $n (${readError(n)}); listening stopped")
                    break
                }
                when (watch.feed(buffer, n)) {
                    DigitalSilenceWatch.Event.SILENT ->
                        problem(source, "mic is returning digital silence (all zero for over 3 s)")
                    DigitalSilenceWatch.Event.SOUND_BACK -> {
                        log(source, "sound is back")
                        monitor.onStatus("Mic source: $source (sound is back)", problem = false)
                    }
                    DigitalSilenceWatch.Event.NONE -> Unit
                }
                val sq = MicLevels.sumOfSquares(buffer, n)
                winSumSq += sq
                winCount += n
                meterSumSq += sq
                meterCount += n
                for (i in 0 until n) peak = max(peak, abs(buffer[i].toInt()))
                detector.acceptPcm16(buffer, n)

                val now = SystemClock.elapsedRealtime()
                if (now - lastMeter >= METER_MILLIS) {
                    lastMeter = now
                    val peakDb = if (peak == 0) Double.NEGATIVE_INFINITY else 20.0 * log10(peak / 32768.0)
                    monitor.onMeter(Reading(source, lastClass, MicLevels.dbfs(meterSumSq, meterCount), peakDb))
                    meterSumSq = 0.0
                    meterCount = 0
                }
            }
        } finally {
            detector.stop()
            release(record)
            log(source, "stopped")
        }
    }

    /** Whether Android itself says it is muting this recorder (API 29+). */
    private fun silencedText(record: AudioRecord): String = try {
        when (record.activeRecordingConfiguration?.isClientSilenced) {
            true -> ", Android says: SILENCED"
            false -> ", Android says: not silenced"
            null -> ""
        }
    } catch (e: Exception) {
        ""
    }

    private companion object {
        const val TAG = "MicHoldListener"
        const val METER_MILLIS = 250L

        fun readError(code: Int): String = when (code) {
            AudioRecord.ERROR_INVALID_OPERATION -> "ERROR_INVALID_OPERATION"
            AudioRecord.ERROR_BAD_VALUE -> "ERROR_BAD_VALUE"
            AudioRecord.ERROR_DEAD_OBJECT -> "ERROR_DEAD_OBJECT"
            AudioRecord.ERROR -> "ERROR"
            else -> "unknown"
        }
    }
}
