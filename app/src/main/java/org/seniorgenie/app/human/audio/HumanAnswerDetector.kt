package org.seniorgenie.app.human.audio

import org.seniorgenie.app.human.HumanDetector
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Decides that a person answered from a stream of hold audio.
 *
 * Recorded menu prompts are speech too, so this must only be started after the
 * script has sent its last key. It then needs a hold stretch (music, silence or
 * tones, no speech) first, and only fires on enough speech AFTER that hold:
 *
 *   WAITING_FOR_HOLD --(holdSeconds of non-speech)--> ON_HOLD
 *   ON_HOLD --(speechSeconds of speech, short gaps allowed)--> FIRED
 *
 * With [Config.lenient] (the diagnostic build) it also fires on
 * [Config.lenientSpeechSeconds] of unbroken speech at any point after start,
 * with or without a hold stretch first.
 *
 * Feed audio with [acceptPcm16] or [acceptSamples] (16 kHz mono) from one
 * thread; [start] and [stop] may be called from any thread. The listener is
 * called once, on the feeding thread. Audio is analysed and dropped at once;
 * nothing is stored.
 */
class HumanAnswerDetector(
    config: Config = Config(),
    private val classifier: SoundClassifier = SoundClassifier(),
    /** Called on the feeding thread with the class of every window (for the diagnostic meter). */
    private val onWindowClassified: ((SoundClass) -> Unit)? = null,
) : HumanDetector {

    data class Config(
        /** Non-speech audio needed before a person can be detected. */
        val holdSeconds: Double = 5.0,
        /** Speech needed after the hold to decide that a person answered. */
        val speechSeconds: Double = 2.5,
        /** Non-speech allowed inside that speech (people pause) before it starts over. */
        val gapToleranceSeconds: Double = 1.0,
        /** When true, also fire on [lenientSpeechSeconds] of unbroken speech, hold or not. */
        val lenient: Boolean = false,
        /** Unbroken speech that fires in lenient mode. */
        val lenientSpeechSeconds: Double = 1.5,
    ) {
        init {
            require(holdSeconds >= 0 && speechSeconds > 0 && gapToleranceSeconds >= 0 && lenientSpeechSeconds > 0) {
                "Invalid detector config"
            }
        }
    }

    companion object {
        /** The diagnostic build uses the lenient rule; set to false for the stricter rule only. */
        const val DIAGNOSTIC_MODE = true

        /** The config the app uses: strict and lenient thresholds side by side. */
        fun appConfig(): Config = Config(lenient = DIAGNOSTIC_MODE)
    }

    enum class State { IDLE, WAITING_FOR_HOLD, ON_HOLD, FIRED }

    private val holdWindows = ceil(config.holdSeconds / SoundClassifier.WINDOW_SECONDS).toInt()
    private val speechWindows = ceil(config.speechSeconds / SoundClassifier.WINDOW_SECONDS).toInt()
    private val gapWindows = floor(config.gapToleranceSeconds / SoundClassifier.WINDOW_SECONDS).toInt()
    private val lenient = config.lenient
    private val lenientWindows = ceil(config.lenientSpeechSeconds / SoundClassifier.WINDOW_SECONDS).toInt()

    private val lock = Any()
    private var listener: HumanDetector.Listener? = null
    private var holdRun = 0
    private var speechRun = 0
    private var gapRun = 0
    private var runGaps = 0
    private var unbrokenSpeech = 0

    @Volatile
    var state: State = State.IDLE
        private set

    // Audio buffers: touched only by the feeding thread.
    private val analyzer = FrameAnalyzer()
    private val frame = DoubleArray(FrameAnalyzer.FRAME_SIZE)
    private var frameFill = 0
    private val frames = ArrayList<FrameFeatures>(SoundClassifier.FRAMES_PER_WINDOW)

    override fun start(listener: HumanDetector.Listener) {
        synchronized(lock) {
            this.listener = listener
            holdRun = 0
            speechRun = 0
            gapRun = 0
            runGaps = 0
            unbrokenSpeech = 0
            state = State.WAITING_FOR_HOLD
        }
    }

    override fun stop() {
        synchronized(lock) {
            listener = null
            if (state != State.FIRED) state = State.IDLE
        }
    }

    /** 16-bit PCM, as read from AudioRecord. */
    fun acceptPcm16(samples: ShortArray, count: Int = samples.size) {
        if (!listening()) return
        for (i in 0 until count) push(samples[i] / 32768.0)
    }

    /** Samples in -1..1. */
    fun acceptSamples(samples: DoubleArray) {
        if (!listening()) return
        for (x in samples) push(x)
    }

    private fun listening() = state == State.WAITING_FOR_HOLD || state == State.ON_HOLD

    private fun push(x: Double) {
        frame[frameFill++] = x
        if (frameFill < frame.size) return
        frameFill = 0
        frames += analyzer.analyze(frame)
        if (frames.size < SoundClassifier.FRAMES_PER_WINDOW) return
        val sound = classifier.classify(frames)
        frames.clear()
        onWindowClassified?.invoke(sound)
        onWindow(sound)
    }

    /** Advances the state machine by one classified window. */
    fun onWindow(sound: SoundClass) {
        var fire: HumanDetector.Listener? = null
        var confidence = 0f
        synchronized(lock) {
            val speech = sound == SoundClass.SPEECH
            if (state == State.WAITING_FOR_HOLD || state == State.ON_HOLD) {
                unbrokenSpeech = if (speech) unbrokenSpeech + 1 else 0
            }
            when (state) {
                State.WAITING_FOR_HOLD -> {
                    holdRun = if (speech) 0 else holdRun + 1
                    if (holdRun >= holdWindows) state = State.ON_HOLD
                }
                State.ON_HOLD -> when {
                    speech -> {
                        speechRun++
                        gapRun = 0
                        if (speechRun >= speechWindows) {
                            confidence = speechRun.toFloat() / (speechRun + runGaps)
                            fire = listener
                            listener = null
                            state = State.FIRED
                        }
                    }
                    speechRun > 0 -> {
                        gapRun++
                        runGaps++
                        if (gapRun > gapWindows) {
                            speechRun = 0
                            gapRun = 0
                            runGaps = 0
                        }
                    }
                }
                State.IDLE, State.FIRED -> Unit
            }
            if (lenient && state != State.FIRED && state != State.IDLE && unbrokenSpeech >= lenientWindows) {
                confidence = 0.5f
                fire = listener
                listener = null
                state = State.FIRED
            }
        }
        fire?.onHumanDetected(confidence)
    }
}
