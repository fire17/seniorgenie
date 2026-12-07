package org.seniorgenie.app.script

/** Where DTMF tones go. On a device this wraps android.telecom.Call. */
interface DtmfSink {
    fun startTone(key: Char)
    fun stopTone()
}

/** Abstracted so tests run instantly. Must throw InterruptedException when interrupted. */
fun interface Sleeper {
    @Throws(InterruptedException::class)
    fun sleep(millis: Long)
}

/** Asks the user for a value during the call. Blocking; returns null if the user cancels. */
fun interface Prompter {
    @Throws(InterruptedException::class)
    fun ask(label: String): String?
}

/** Tone length and the pause after each tone. Most IVRs accept 100-300 ms tones. */
data class DtmfTiming(val toneMillis: Long = 200, val gapMillis: Long = 250)

/**
 * Runs a planned script step by step. Blocking: call [run] on a worker thread.
 * [cancel] (or interrupting the thread) stops it between or during actions.
 */
class ScriptRunner(
    private val sink: DtmfSink,
    private val sleeper: Sleeper = Sleeper { Thread.sleep(it) },
    private val timing: DtmfTiming = DtmfTiming(),
    private val prompter: Prompter = Prompter { null },
) {
    enum class Result { COMPLETED, CANCELLED }

    interface Listener {
        fun onStepStarted(index: Int, total: Int, label: String) {}
        fun onFinished(result: Result) {}
    }

    @Volatile
    private var cancelled = false

    fun cancel() {
        cancelled = true
    }

    fun run(plan: List<PlannedStep>, listener: Listener? = null): Result {
        val result = try {
            execute(plan, listener)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            Result.CANCELLED
        }
        listener?.onFinished(result)
        return result
    }

    private fun execute(plan: List<PlannedStep>, listener: Listener?): Result {
        plan.forEachIndexed { index, step ->
            if (cancelled) return Result.CANCELLED
            listener?.onStepStarted(index, plan.size, step.label)
            for (action in step.actions) {
                if (cancelled) return Result.CANCELLED
                when (action) {
                    is Action.Pause -> sleeper.sleep(action.millis)
                    is Action.Key -> sendKey(action.key)
                    is Action.Ask -> {
                        // A cancelled or invalid answer stops the script: guessing would press wrong keys.
                        val value = prompter.ask(action.label)?.trim()
                        if (value.isNullOrEmpty() || !ScriptPlanner.isValidValue(value)) return Result.CANCELLED
                        if (cancelled) return Result.CANCELLED
                        value.forEach { sendKey(it) }
                    }
                }
            }
        }
        return if (cancelled) Result.CANCELLED else Result.COMPLETED
    }

    private fun sendKey(key: Char) {
        sink.startTone(key)
        try {
            sleeper.sleep(timing.toneMillis)
        } finally {
            sink.stopTone()
        }
        sleeper.sleep(timing.gapMillis)
    }
}
