package org.seniorgenie.app.human

/**
 * Decides when a live person (not hold music or a recording) has come on the line.
 *
 * STUB. Planned real implementations, all on-device:
 *  - voice-activity detection combined with a music / speech classifier,
 *  - silence and speech timing heuristics (hold loops repeat, people pause),
 *  - optional on-device speech-to-text matching typical greetings.
 * Note: third-party apps cannot always read call audio; this must be tested per device.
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

/** Placeholder: detects nothing by itself; the "Simulate" button calls [trigger]. */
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
