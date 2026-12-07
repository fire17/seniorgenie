package org.seniorgenie.app.human

/**
 * Decides when a live person (not hold music or a recording) has come on the line.
 *
 * Implementations, all on-device:
 *  - [MicHoldListener]: speakerphone plus microphone, analysed by
 *    audio.HumanAnswerDetector (music / speech classifier and timing rules),
 *  - [ManualHumanDetector]: the user taps a button (no microphone permission).
 * Note: apps cannot read call audio directly; the speaker workaround must be tested per device.
 */
interface HumanDetector {

    fun interface Listener {
        /** Called once, on any thread. [confidence] is 0..1. */
        fun onHumanDetected(confidence: Float)
    }

    /** Start listening after the menu script has finished. */
    fun start(listener: Listener)

    /** Stop listening (call ended, or the alert was shown). */
    fun stop()
}

/** Detects nothing by itself; a button calls [trigger]. */
class ManualHumanDetector : HumanDetector {
    @Volatile
    private var listener: HumanDetector.Listener? = null

    val isRunning: Boolean
        get() = listener != null

    override fun start(listener: HumanDetector.Listener) {
        this.listener = listener
    }

    override fun stop() {
        listener = null
    }

    fun trigger() {
        val l = listener ?: return
        stop()
        l.onHumanDetected(1.0f)
    }
}
