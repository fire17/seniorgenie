package org.seniorgenie.app.human

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import org.seniorgenie.app.human.audio.FrameAnalyzer
import org.seniorgenie.app.human.audio.HumanAnswerDetector

/**
 * Listens with the microphone (16 kHz mono) while the call plays on the
 * speaker, and feeds [HumanAnswerDetector]. Android does not let normal apps
 * read call audio, so this is the workaround.
 *
 * Privacy: audio is analysed in small chunks and dropped at once. Nothing is
 * stored, logged or sent anywhere. Recording stops when [stop] is called.
 *
 * The caller must check that RECORD_AUDIO is granted before [start].
 */
class MicHoldListener(
    private val config: HumanAnswerDetector.Config = HumanAnswerDetector.Config(),
) : HumanDetector {

    @Volatile
    private var thread: Thread? = null

    @SuppressLint("MissingPermission")
    override fun start(listener: HumanDetector.Listener) {
        stop()
        val detector = HumanAnswerDetector(config)
        val t = Thread({ listen(detector, listener) }, "hold-listener")
        thread = t
        t.start()
    }

    override fun stop() {
        thread?.interrupt()
        thread = null
    }

    @SuppressLint("MissingPermission")
    private fun listen(detector: HumanAnswerDetector, listener: HumanDetector.Listener) {
        val rate = FrameAnalyzer.SAMPLE_RATE
        val minBuffer = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuffer <= 0) {
            Log.w(TAG, "16 kHz mono recording is not supported here")
            return
        }
        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuffer, rate), // at least 0.5 s
            )
        } catch (e: Exception) {
            Log.w(TAG, "Cannot open the microphone: ${e.javaClass.simpleName}")
            return
        }
        try {
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                Log.w(TAG, "Microphone not available")
                return
            }
            detector.start { confidence ->
                if (!Thread.currentThread().isInterrupted) listener.onHumanDetected(confidence)
            }
            record.startRecording()
            val buffer = ShortArray(FrameAnalyzer.FRAME_SIZE * 4)
            while (!Thread.currentThread().isInterrupted && detector.state != HumanAnswerDetector.State.FIRED) {
                val n = record.read(buffer, 0, buffer.size)
                if (n < 0) {
                    Log.w(TAG, "Microphone read failed: $n")
                    break
                }
                detector.acceptPcm16(buffer, n)
            }
        } finally {
            detector.stop()
            try {
                record.stop()
            } catch (e: IllegalStateException) {
                // Never started.
            }
            record.release()
        }
    }

    private companion object {
        const val TAG = "MicHoldListener"
    }
}
